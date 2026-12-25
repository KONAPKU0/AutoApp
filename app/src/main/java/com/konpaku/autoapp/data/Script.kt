package com.konpaku.autoapp.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class Game(
    val pkg: String,
    val name: String,
    val width: Int = 1280,
    val height: Int = 720,
    val dpi: Int = 160,
)

@Serializable
data class Script(
    val game: Game,
    val name: String,
    val steps: List<Step>,
    val id: String = UUID.randomUUID().toString(),
    val version: Int = 2,
    val recovery: Recovery = Recovery(),
    val shared: Boolean = false,
    // Only a running copy can have overrides. All asset paths still use the original ID.
    @kotlinx.serialization.Transient val runtimeSlot: String = "",
    @kotlinx.serialization.Transient val runtimeArgs: Map<String,String> = emptyMap(),
) {
    // Unparameterized positions still need distinct evidence, without changing execution identity.
    @kotlinx.serialization.Transient internal var sampleSlot: String = runtimeSlot
}

@Serializable
enum class Kind { TAP, LONG_PRESS, SWIPE, TRACE, WAIT_IMAGE, TAP_IMAGE, WAIT_TEXT, TAP_TEXT, IF, LOOP, STOP }

/** Only applies to looking up a target before dispatch. A pending action must be verified. */
@Serializable
enum class TimeoutAction(val title: String) {
    INHERIT("遵循脚本设置"),
    PAUSE("暂停等待处理"),
    SKIP_STEP("跳过当前步骤"),
    SKIP_NEXT("跳过当前及后续 N 步"),
    JUMP("跳转至指定步骤"),
    SKIP_SCRIPT("跳过当前脚本"),
    HOME_SKIP("返回主页后跳过当前脚本"),
    STOP("停止整个流程");

    val skips: Boolean get() = this == SKIP_STEP || this == SKIP_NEXT || this == JUMP ||
        this == SKIP_SCRIPT || this == HOME_SKIP
}

/** Relative time since the first DOWN in this gesture. Actions use Android DOWN/UP/MOVE. */
@Serializable
data class Point(val action: Int, val x: Int, val y: Int, val contact: Int, val atMs: Long)

@Serializable
data class Region(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** An alternate appearance of a known state. It never supplies touch coordinates. */
@Serializable
data class ImageMarker(val image: String, val region: Region, val threshold: Float = .92f)

/** A nearby OCR line is a constraint on image location and never a press target. */
@Serializable
data class WordAnchor(val text: String, val dx: Int, val dy: Int)

/** Alternate artwork for the same target. All crops share the exact size and press offset. */
@Serializable
data class ImageGroup(val box: Region, val extra: List<String> = emptyList(), val anchor: WordAnchor? = null,
    val negative: List<String> = emptyList()) {
    val assets get() = extra + negative
}

/** A destination marker. Never used to generate a touch. */
@Serializable
data class Outcome(
    val text: String = "",
    val image: String = "",
    val region: Region? = null,
    val threshold: Float = .88f,
    val alternate: ImageMarker? = null,
    val variants: List<ImageMarker> = emptyList(),
    val enhance: Enhancement = Enhancement(),
    val imageGroup: ImageGroup? = null,
    val sense: ResultSense = ResultSense.APPEARS,
    val more: List<Outcome> = emptyList(),
    val all: Boolean = false,
    val changeBox: Region? = null,
)

@Serializable
enum class ResultSense(val label: String) {
    APPEARS("出现"), DISAPPEARS("消失"), CHANGED("区域变化")
}

/**
 * Coordinates are in game display pixels. Image paths are names under this script's directory.
 * IF waits for a positive observation of either target. Absence alone never selects the no branch.
 * On TAP_IMAGE and TAP_TEXT, an otherwise target is an already-reached destination matched
 * anywhere on screen. Only an explicit match allows skipping a missing button without input.
 * Text targets are literal alternatives separated by |. An image on a text step is a fallback.
 */
@Serializable
data class Step(
    val name: String,
    val kind: Kind = Kind.TAP,
    val x: Int = 0,
    val y: Int = 0,
    val text: String = "",
    val image: String = "",
    val delayMs: Long = 0,
    val timeoutMs: Long = 15_000,
    val events: List<Point> = emptyList(),
    val before: String = "",
    val after: String = "",
    val yes: List<Step> = emptyList(),
    val no: List<Step> = emptyList(),
    val count: Int = 1,
    val otherwiseText: String = "",
    val otherwiseImage: String = "",
    val region: Region? = null,
    val threshold: Float = 0.9f,
    val durationMs: Long = 600,
    val outcome: Outcome? = null,
    val verifyResult: Boolean = true,
    // This flag can veto a retry. It never grants permission to repeat an action.
    val allowRetry: Boolean = true,
    val breakAfter: Boolean = false,
    val enabled: Boolean = true,
    // Read-only fallback for a WAIT_IMAGE, or the second condition of an IF.
    val alternate: ImageMarker? = null,
    val variants: List<ImageMarker> = emptyList(),
    // Generated observations require the same decision on two successive non-loading samples.
    val stableObservation: Boolean = false,
    val fuzzy: Boolean = true,
    val templateBox: Region? = null,
    val manual: Boolean = false,
    val frames: List<String> = emptyList(),
    val enhance: Enhancement = Enhancement(),
    val onTimeout: TimeoutAction = TimeoutAction.INHERIT,
    // Number of additional sibling positions, including disabled ones, never outside this block.
    val skipCount: Int = 1,
    // Forward distance to a sibling. Structural edits remap the original destination.
    val jumpBy: Int = 0,
    val lostJump: Boolean = false,
    // Review metadata never supplies playback actions.
    val reviewHint: ReviewHint? = null,
    val aiNote: AiNote? = null,
    val imageGroup: ImageGroup? = null,
    // A linked group plays its last published child steps, even while offline.
    val sharedGroup: SharedGroup? = null,
    // Non-zero only on a recorded LOOP. Each round has its own children and is visited once.
    val demonstratedWidth: Int = 0,
    // OCR bounds at recording time. A fallback icon can have a different crop.
    val textAnchor: Region? = null,
    // A page IF stores its immutable WAIT_IMAGE markers in yes and moved actions in no.
    // Each marker selects one action index or -1 for an explicit skip. Never execute no in order.
    val pageRoutes: List<Int> = emptyList(),
    // An editor-only association. Playback always reads this step's private snapshot.
    val targetLink: TargetLink? = null,
    // A wider region proved on this installation must continue to reject rival icons.
    val layoutVersion: Long = 0,
    val completionGuard: CompletionGuard? = null,
    val clicks: ClickPlan? = null,
    // Older IF steps share the primary region and threshold, without secondary filters.
    val secondCondition: ConditionStyle? = null,
    val listSearch: ListSearch? = null,
    val numberRule: NumberRule? = null,
    val yesExit: BranchExit = BranchExit(),
    val noExit: BranchExit = BranchExit(),
    val parameter: String = "",
    val parameterRequired: Boolean = false,
) {
    // Local-only lineage for the replay cache. Excluded from equality, serialization,
    // publication signatures and flow identity. A copy is new unless an edit retains it.
    @kotlinx.serialization.Transient
    internal var sampleOrigin: String? = null
}

internal fun Step.inheritSample(original: Step) = apply { sampleOrigin = original.sampleOrigin }

@Serializable
data class StatusAnchor(val text: String, val x: Int, val y: Int)

/** Script-local OCR facts only. Imported screenshot bytes and URIs are not retained. */
@Serializable
data class CompletionGuard(
    val action: StatusAnchor, val done: StatusAnchor, val anchors: List<StatusAnchor>,
)
