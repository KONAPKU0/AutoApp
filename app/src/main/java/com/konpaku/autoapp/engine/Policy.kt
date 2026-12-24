package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.ImageGroup
import com.konpaku.autoapp.data.Region
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import com.konpaku.autoapp.data.TimeoutAction
import com.konpaku.autoapp.data.checkNumberRule
import com.konpaku.autoapp.data.checkExits
import java.text.Normalizer

internal fun normalized(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).filterNot { it.isWhitespace() }.lowercase()

internal fun matchesText(value: String, target: String): Boolean {
    val text = normalized(value)
    return text.isNotEmpty() && target.split('|').any { normalized(it) == text }
}

/** Only tap targets opt into substring matching. State checks stay exact. */
internal fun matchesButton(value: String, target: String, fuzzy: Boolean, scripted: Boolean = false): Boolean {
    if (matchesText(value, target)) return true
    if (!fuzzy || (!scripted && (Safety.blocked(value) || Safety.approval(value)))) return false
    val line = normalized(value)
    return target.split('|').any {
        val term = normalized(it)
        term.isNotEmpty() && term in line && (scripted || !Safety.approval(term)) &&
            !ambiguousState.containsMatchIn(line)
    }
}

private val ambiguousState = Regex("未领取|已领取|未領取|已領取|不可领取|不可領取|受取済|受け取り済|受取不可|未受取|claimed|unavailable|disabled|キャンセル|取消")

internal object Safety {
    // OCR may put the expired-session notice and the sign-in button in separate boxes.
    // Match prompts and state changes, not a bare word like "login" on the daily rewards page.
    private val sessionWarning = Regex(
        "登[录錄入陆陸](?:信息|資訊|資料|凭证|憑證|状态|狀態|授权|授權|会话|工作階段)?(?:已經|已经|已)?(?:失效|无效|無效|过期|過期|超时|逾時)|" +
            "(?:重新|再次|请先|請先|需要|必須|必须)登[录錄入陆陸]|[请請](?:您)?重登|" +
            "(?:需要?|请|請|必须|必須)(?:您|先)?(?:完成|进行|進行|通过|通過)?(?:安全|本人|身分|账号|帳號|人机|人機)?[验驗][证證]|" +
            "(?:安全|身分|人机|人機)[验驗][证證]|[验驗][证證](?:身份|身分)|" +
            "再ログイン|ログイン(?:し直|してください)|(?:ログイン(?:情報|状態)?|セッション)(?:の有効期限)?(?:が|は)?(?:切れ|無効|失効|期限切れ)|" +
            "(?:認証|本人確認)(?:が必要|してください|を行って)|" +
            "(?:session|login|sign-?in)(?:information|credentials)?(?:has|is)?(?:expired|invalid|timedout)|" +
            "(?:log-?in|sign-?in)(?:again|required)|please(?:log-?in|sign-?in|verify)|re-?(?:login|authenticate)(?!reward|bonus)|" +
            "(?:verification|authentication)(?:is)?(?:required|needed)|(?:signed|logged)out"
    )

    private val maintenanceWarning = Regex(
        "[维維][护護]中|正在(?:[进進]行)?(?:停[机機]|例行)?[维維][护護]|(?:停[服机機]|伺服器|服务器)[维維][护護]|" +
            "大[扫掃]除中|(?:正在|[进進]行|服务器|伺服器|[游遊][戏戲]).{0,12}大[扫掃]除|大[扫掃]除.{0,16}(?:稍[后後]|[维維][护護])|" +
            "メンテナンス(?:中|を実施)|under(?:going)?(?:scheduled)?maintenance|maintenanceinprogress"
    )

    // Only stop for update/download prompts. "更新公告" and normal patch notes are not enough.
    private val updateWarning = Regex(
        "(?:需要|必[须須]|[请請]|立即|前往|强制|強制|是否)(?:[进進]行)?更新|(?:版本[过過][低舊旧]|更新至最新版本)|" +
            "下[载載](?:[资資]源|更新|[游遊][戏戲][资資]料|[数數][据據])|" +
            "(?:需要|是否|即将|即將|立即)(?:使用.{0,10})?下[载載]|[资資]源下[载載](?:[确確][认認]|提示)|" +
            "アップデート(?:が必要|してください|しますか)|更新してください|データ(?:を)?ダウンロード(?:しますか|が必要)|" +
            "update(?:is)?required|mandatoryupdate|pleaseupdate|download(?:the)?(?:update|additionaldata|resources)"
    )

    fun requiresUpdate(words: List<String>) = updateWarning.containsMatchIn(normalized(words.joinToString("")))

    private val blockedScreen = Regex(
        "驗證碼|验证码|身份驗證|身份验证|登入驗證|登录验证|帳號登入|账号登录|請登入|请登录|輸入密碼|输入密码|" +
            "認証コード|パスワード|ログインが必要|verificationcode|captcha|enteryourpassword|signinrequired|" +
            "確認購買|确认购买|是否購買|是否购买|是否消耗|使用付費|使用付费|確認付款|确认付款|付款方式|支付方式|" +
            "確認儲值|确认充值|購買しますか|購入しますか|購入確認|confirmpurchase|confirmorder|paymentmethod"
    )

    private val blockedAction = Regex(
        "購買|购买|儲值|储值|充值|支付|付款|付費|付费|消费|消費|花費|花费|消耗|使用鑽石|使用钻石|補充體力|补充体力|" +
            "恢復體力|恢复体力|掃蕩|扫荡|抽卡|招募|刪除帳號|删除账号|登[入錄录陆陸](?!奖励|獎勵|福利)|驗證|验证|密碼|密码|" +
            "購入|課金|チャージ|有償|スタミナ回復|ガチャ|ログイン(?!ボーナス|報酬)|認証|purchase|^buy|topup|recharge|" +
            "checkout|refillstamina|^pay|spendgems|deleteaccount|^(?:log-?in|sign-?in)(?!reward|bonus)|password|verification"
    )

    fun blocked(text: String): Boolean = blockedAction.containsMatchIn(normalized(text))

    // A descriptive check of the destination is not an identity challenge. Never strip
    // words from actual OCR labels, action targets, dialog contents or screen warnings.
    fun blockedDescription(name: String): Boolean = blocked(normalized(name).replace(
        Regex("(?:验证|驗證)(?=主页|主頁|首页|首頁|页面|頁面|结果|結果|菜单|選單|狀態|状态)"), "核对"))

    fun screenWarning(words: List<String>): Boolean {
        val text = normalized(words.joinToString(""))
        return blockedScreen.containsMatchIn(text) || sessionWarning.containsMatchIn(text) ||
            maintenanceWarning.containsMatchIn(text) || updateWarning.containsMatchIn(text)
    }

    fun maintenanceOnly(words: List<String>): Boolean {
        val text = normalized(words.joinToString(""))
        return maintenanceWarning.containsMatchIn(text) && !blockedScreen.containsMatchIn(text) &&
            !sessionWarning.containsMatchIn(text) && !updateWarning.containsMatchIn(text)
    }

    fun approval(word: String) = matchesText(word, "确定|確認|确认|確定|OK|はい|同意|同意する|确认操作|確認操作|Yes|Confirm|Accept|Agree")

    /** Shared button names, boilerplate titles and empty text cannot identify a recorded dialog. */
    fun sameDialog(recorded: List<String>, current: List<String>): Boolean {
        fun body(words: List<String>) = words.map(::normalized).filterNot {
            it.isBlank() || approval(it) || matchesText(it, "取消|キャンセル|Cancel|提示|提示訊息|提示信息|通知|Notice|Warning|情報")
        }
        val content = body(recorded)
        return content.any { word -> word.count(Char::isLetter) >= 2 } &&
            content == body(current) && content.none(::blocked) && !screenWarning(content)
    }
}

internal fun checkScript(script: Script, rounds: Int, trial: Int?) {
    require(script.version == 2) { "脚本版本不兼容" }
    require(script.recovery.limit in 1..3) { "恢复次数应为 1 到 3" }
    require(script.recovery.maxMinutes >= 0) { "脚本运行时限不能为负数" }
    require(rounds in 1..999) { "运行次数应为 1 到 999" }
    require(script.steps.any { it.enabled } && (trial == null || script.steps.getOrNull(trial)?.enabled == true)) { "没有可执行的步骤" }
    val game = script.game
    require(game.width > 0 && game.height > 0 && game.pkg.isNotBlank()) { "游戏配置无效" }
    checkSiblings(game, script.steps, 0)
}

private fun checkSiblings(game: Game, steps: List<Step>, depth: Int) {
    steps.forEachIndexed { index, step ->
        if (step.onTimeout == TimeoutAction.JUMP) {
            require(step.kind != Kind.LOOP && step.kind != Kind.STOP &&
                step.jumpBy in 1..(steps.lastIndex - index) && steps[index + step.jumpBy].enabled) {
                "「${step.name}」超时跳转目标无效，请选择同层后续已启用步骤"
            }
        } else require(step.jumpBy == 0) { "无效的超时跳转距离" }
        require(!step.lostJump || step.onTimeout == TimeoutAction.PAUSE) { "跳转目标失效时应暂停" }
        checkStep(game, step, depth)
    }
}

private fun ImageGroup.validate(game: Game, main: String, region: Region?) {
    require(extra.size <= 3 && negative.size <= 3 && (assets.isNotEmpty() || anchor != null) && assets.distinct().size == assets.size &&
        main !in assets && assets.all { it.matches(Regex("[A-Za-z0-9_-]{1,150}[.](png|jpg)")) }) { "附加模板无效，最多可添加 3 张" }
    val width = box.right - box.left
    val height = box.bottom - box.top
    require(box.left >= 0 && box.top >= 0 && box.right <= game.width && box.bottom <= game.height &&
        width in 12..game.width && height in 8..game.height && (region == null ||
        region.right - region.left >= width && region.bottom - region.top >= height)) { "搜索区域无法容纳模板" }
    anchor?.let {
        require(it.text.isNotBlank() && it.text.length <= 80 && '|' !in it.text &&
            !isLoadingLabel(it.text) &&
            it.dx in -400..400 && it.dy in -400..400) { "请选择图标附近的稳定文字" }
    }
}

private fun checkStep(game: Game, step: Step, depth: Int) {
    step.clicks?.let {
        require(step.kind.isTap()) { "仅点击步骤支持点击策略" }
        it.checkInput(step.verifyResult)
    }
    step.listSearch?.error(game,step)?.let { throw IllegalArgumentException(it) }
    step.checkNumberRule()
    step.checkExits()
    if (step.completionGuard != null) step.checkCompletionGuard(game)
    if (step.pageRoutes.isNotEmpty()) step.checkPageRoutes()
    if (step.demonstratedWidth != 0) step.validateSeries()
    step.imageGroup?.let {
        require(step.kind == Kind.WAIT_IMAGE || (step.kind == Kind.TAP_IMAGE && step.templateBox == it.box)) {
            "附加模板与识别目标不一致"
        }
        it.validate(game, step.image, step.region)
    }
    step.reviewHint?.let { hint ->
        require(step.kind.isTap() && hint.detail.isNotBlank() && hint.detail.length <= 256 &&
            hint.choices.size <= 3) { "无效的录制提示" }
        hint.choices.forEach { choice ->
            choice.validate(step)
            require(choice.area.right <= game.width && choice.area.bottom <= game.height) { "录制建议区域超出画面" }
        }
    }
    step.secondCondition?.let { style ->
        require(step.kind == Kind.IF && step.pageRoutes.isEmpty() && step.completionGuard == null &&
            style.threshold in .5f..1f) { "条件二的识别参数无效" }
        for (side in listOf(step.text, step.otherwiseText)) {
            require(side.isEmpty() || side.split('|').none(String::isBlank)) { "分支文字不能为空" }
        }
        for (image in listOf(step.image, step.otherwiseImage)) {
            require(image.isEmpty() || image.matches(Regex("[A-Za-z0-9_-]{1,150}[.](png|jpg)"))) { "无效的分支模板" }
        }
        for ((area, box) in listOf(step.region to step.templateBox, style.region to style.templateBox)) {
            if (area != null && box != null) require(area.right-area.left >= box.right-box.left &&
                area.bottom-area.top >= box.bottom-box.top) { "搜索范围小于分支模板" }
        }
    }
    require(step.skipCount in 1..999) { "超时后额外跳过的步数应为 1 到 999" }
    require(depth <= 8 && step.count in 1..999) { "循环或分支过深" }
    require(step.frames.size <= 4 && step.frames.all { it.matches(Regex("[A-Za-z0-9_-]{1,150}[.](png|jpg)")) }) { "关键帧数据无效" }
    require(step.delayMs in 0..3_600_000 && step.timeoutMs in 1..3_600_000 &&
        step.durationMs in 0..3_600_000 && step.threshold in 0.5f..1f) { "步骤参数无效" }
    require(step.alternate == null || step.kind in setOf(Kind.IF,Kind.WAIT_IMAGE)) { "备用图片只允许用于分支或等待" }
    if (step.stableObservation) {
        require(step.kind in setOf(Kind.IF, Kind.WAIT_TEXT, Kind.WAIT_IMAGE) &&
            (step.text.split('|') + step.otherwiseText.split('|')).none(::isLoadingLabel)) {
            "连续核对只能用于明确的等待与分支，加载提示不能作为完成标志"
        }
    }
    require(step.variants.isEmpty() || step.acceptsVariant()) { "备用状态不能用于操作" }
    require(step.variants.size <= 8 && step.outcome?.variants.orEmpty().size <= 8) { "每项最多保留 8 个备用状态" }
    val learned = step.variants + step.outcome?.variants.orEmpty()
    require(learned.all { it.threshold >= .9f }) { "备用状态的相似度须至少为 90%" }
    (listOfNotNull(step.alternate, step.outcome?.alternate) + learned).forEach { marker ->
        require(marker.threshold in .5f..1f && marker.image.isNotBlank() &&
            marker.image.none { it == '/' || it == '\\' } && marker.image !in listOf(".", "..")) { "无效的备用图片" }
    }
    (listOfNotNull(step.secondCondition?.region, step.secondCondition?.templateBox,
        step.textAnchor, step.templateBox, step.region, step.outcome?.region, step.alternate?.region, step.outcome?.alternate?.region) +
        learned.map { it.region }).forEach {
        require(it.left >= 0 && it.right <= game.width && it.top >= 0 && it.bottom <= game.height &&
            it.left < it.right && it.top < it.bottom) { "识别区域超出画面" }
    }
    step.outcome?.let { root ->
        require(root.more.size <= 3 && root.more.all { it.more.isEmpty() }) { "每步最多四个并列结果" }
        root.more.forEach { item ->
            checkStep(game, Step("检查条件", Kind.TAP, outcome = item), depth)
        }
    }
    step.outcome?.let { result ->
        if (result.sense == com.konpaku.autoapp.data.ResultSense.CHANGED) {
            val area = requireNotNull(result.changeBox) { "请从点击前画面框选变化区域" }
            require(area.left >= 0 && area.top >= 0 && area.right in (area.left+1)..game.width &&
                area.bottom in (area.top+1)..game.height && result.image.isNotBlank()) { "变化区域无效" }
        }
        result.imageGroup?.let {
            require(result.image.isNotBlank() && result.text.isBlank()) { "联合定位需要图片条件" }
            it.validate(game, result.image, result.region)
        }
        require(step.kind.isTap() && (result.text.isNotBlank() || result.image.isNotBlank()) &&
            result.threshold in .5f..1f) { "无效的点击结果条件" }
        require(result.text.split('|').none(::isLoadingLabel)) { "加载提示不能作为成功条件" }
        require(result.image.none { it == '/' || it == '\\' } && result.image !in listOf(".", "..")) {
            "无效的结果图片"
        }
    }
    when (step.kind) {
        Kind.WAIT_IMAGE, Kind.TAP_IMAGE -> require(step.image.isNotBlank()) { "缺少目标图片" }
        Kind.WAIT_TEXT, Kind.TAP_TEXT -> require(step.text.isNotBlank() && step.text.split('|').none(String::isBlank)) { "缺少目标文字" }
        Kind.IF -> if (step.pageRoutes.isEmpty() && step.numberRule == null) {
            require(step.text.isNotBlank() || step.image.isNotBlank()) { "缺少条件目标" }
            require(step.otherwiseText.isNotBlank() || step.otherwiseImage.isNotBlank()) { "缺少另一分支的识别目标" }
        }
        Kind.SWIPE, Kind.TRACE -> require(step.events.isNotEmpty()) { "缺少手势轨迹" }
        Kind.TAP, Kind.LONG_PRESS -> require(step.x in 0 until game.width && step.y in 0 until game.height) {
            "点击坐标超出画面"
        }
        Kind.LOOP -> require(step.yes.isNotEmpty()) { "循环内容为空" }
        Kind.STOP -> Unit
    }
    if (step.events.isNotEmpty()) {
        var time = 0L
        val down = mutableSetOf<Int>()
        for (e in step.events) {
            require(e.atMs in time..3_600_000L && e.x in 0 until game.width && e.y in 0 until game.height &&
                e.contact in 0..15) { "轨迹坐标或事件时间无效" }
            time = e.atMs
            val valid = when (e.action) {
                0 -> down.add(e.contact)
                1 -> down.remove(e.contact)
                2 -> e.contact in down
                else -> false
            }
            require(valid) { "轨迹触点顺序无效" }
        }
        require(down.isEmpty()) { "轨迹未抬起" }
    }
    checkSiblings(game, step.yes, depth + 1)
    checkSiblings(game, step.no, depth + 1)
}
