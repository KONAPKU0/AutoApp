package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.ImageMarker
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BranchMarkerTest {
    private val area = Region(40, 40, 200, 160)
    private val alternate = ImageMarker("secondary.png", Region(260, 40, 420, 160))
    private val tap = Step("Enable", Kind.TAP_IMAGE, image = "off.png", region = area)
    private val wait = Step("Verify", Kind.WAIT_IMAGE, image = "on.png", region = area, alternate = alternate)
    private val branch = Step(
        "Toggle if off", Kind.IF, image = tap.image, otherwiseImage = wait.image, region = area,
        yes = listOf(tap, wait), no = listOf(wait), alternate = alternate
    )
    private val script = Script(Game("example.demo", "Demo"), "Switch", listOf(branch))

    private fun reject(step: Step) {
        assertThrows(IllegalArgumentException::class.java) {
            checkScript(script.copy(steps = listOf(step)), 1, null)
        }
    }

    @Test fun aFallbackImageCannotReplaceExplicitNegativeEvidence() {
        checkScript(script, 1, null)
        reject(branch.copy(otherwiseImage = ""))
    }

    @Test fun waitFallbackSurvivesSerializationAndFeedsResultVerification() {
        val restored = Json.decodeFromString<Script>(Json.encodeToString(script))
        checkScript(restored, 1, null)
        val conditional = restored.steps.single()
        assertEquals(alternate, conditional.alternate)
        assertEquals(alternate, conditional.no.single().alternate)
        val (action, destination) = conditional.yes
        assertEquals(alternate, action.resultMarker(destination)?.alternate)
        assertNull(action.copy(breakAfter = true).resultMarker(destination))
    }

    @Test fun alternateMarkersCannotDriveTouchesOrReadOutsideTheScript() {
        reject(tap.copy(alternate = alternate))
        for (bad in listOf(
            alternate.copy(image = "../secondary.png"),
            alternate.copy(region = alternate.region.copy(top = -1)),
            alternate.copy(threshold = 0f)
        )) {
            reject(branch.copy(alternate = bad))
            reject(branch.copy(no = listOf(wait.copy(alternate = bad))))
        }
    }

    @Test fun invalidOutcomeMarkersAreRejectedEvenInInactiveBranches() {
        val outcome = requireNotNull(tap.resultMarker(wait))
        val invalid = outcome.copy(alternate = alternate.copy(image = "../bad.png"))
        reject(branch.copy(yes = listOf(tap.copy(outcome = invalid, enabled = false))))
    }
}
