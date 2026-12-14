package com.konpaku.autoapp.engine

import com.konpaku.autoapp.data.Game
import com.konpaku.autoapp.data.Kind
import com.konpaku.autoapp.data.Point
import com.konpaku.autoapp.data.Script
import com.konpaku.autoapp.data.Step
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
    private val game = Game("com.example.game", "测试")
    private fun validate(step: Step, rounds: Int = 1, trial: Int? = null) =
        checkScript(Script(game, "测试", listOf(step)), rounds, trial)

    @Test fun exactMatchIgnoresCaseAndSpacingButNotState() {
        assertTrue(matchesText("Ｃｌａｉｍ All", "Claim All|領取"))
        assertTrue(matchesText("領 取", "Claim|領取"))
        assertFalse(matchesText("已領取", "領取"))
        assertFalse(matchesText("已领取", "领取|一键领取"))
        assertFalse(matchesText("再挑戦", "挑戦"))
        assertFalse(matchesText("任務", ".*"))
    }

    @Test fun loginAndPaymentGuards() {
        listOf("充值", "購買", "購入する", "BUY NOW", "掃蕩", "補充體力", "輸入密碼").forEach {
            assertTrue(it, Safety.blocked(it))
        }
        assertFalse(Safety.blocked("一鍵領取"))
        assertTrue(Safety.screenWarning(listOf("確認", "購買")))
        assertTrue(Safety.screenWarning(listOf("Verification Code")))
        assertTrue(Safety.screenWarning(listOf("認証コード")))
    }

    @Test fun expiredSessionsAndVerificationPromptsPauseAcrossLanguages() {
        assertTrue(Safety.screenWarning(listOf("登录状态已过期，请重新登录")))
        assertTrue(Safety.screenWarning(listOf("账户登录", "信息已失效")))
        listOf(
            "请您重新登录", "登录凭证已过期", "需要验证", "请先进行安全验证",
            "帳戶登入資訊已過期", "請重新登入", "請完成身分驗證", "需要驗證",
            "セッションが切れました", "ログイン情報の有効期限が切れました", "再ログインしてください", "認証が必要です",
            "Your session has expired", "Login information is invalid", "Sign in again", "Verification is required",
        ).forEach { assertTrue(it, Safety.screenWarning(listOf(it))) }
    }

    @Test fun inProgressMaintenancePauses() {
        listOf(
            "正在进行例行维护", "伺服器維護中", "停服维护", "遊戲維護中",
            "メンテナンス中です", "Server under maintenance", "Maintenance in progress",
        ).forEach { assertTrue(it, Safety.screenWarning(listOf(it))) }
    }

    @Test fun dailyLoginRewardsRemainActionable() {
        listOf(
            "每日登录奖励", "领取登录奖励", "每日登入獎勵", "連續登錄獎勵", "ログインボーナス", "毎日ログイン報酬",
            "Daily login rewards", "Login bonus", "Sign-in rewards",
        ).forEach {
            assertFalse(it, Safety.screenWarning(listOf("任務", it, "領取")))
            assertFalse(it, Safety.blocked(it))
        }
        assertTrue(Safety.blocked("登入"))
        assertTrue(Safety.blocked("Login"))
    }

    @Test fun requireEvidenceForBothBranches() {
        val guard = Step("奖励状态", Kind.IF, text = "領取")
        assertThrows(IllegalArgumentException::class.java) { validate(guard) }
        validate(guard.copy(otherwiseText = "已領取"))
    }

    @Test fun unknownDialogCannotReuseACommonConfirmationButton() {
        listOf("確認", "确定", "ＯＫ", "はい", "Confirm").forEach { assertTrue(Safety.approval(it)) }
        val known = listOf("提示", "是否領取全部獎勵", "確認")
        assertTrue(Safety.sameDialog(known, listOf("是否領取全部獎勵")))
        assertFalse(Safety.sameDialog(known, listOf("提示", "退出遊戲", "確認")))
        assertFalse(Safety.sameDialog(listOf("提示", "OK"), listOf("提示", "OK")))
        assertFalse(Safety.sameDialog(emptyList(), emptyList()))
        assertFalse(Safety.sameDialog(listOf("是否購買體力"), listOf("是否購買體力")))
    }

    @Test fun rejectUnboundedLoopsAndInvalidTrajectory() {
        val step = Step("点击", x = 100, y = 680)
        assertThrows(IllegalArgumentException::class.java) { validate(step, 0) }
        assertThrows(IllegalArgumentException::class.java) { validate(step, 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { validate(step.copy(y = 720)) }
        assertThrows(IllegalArgumentException::class.java) { validate(Step("循环", Kind.LOOP, yes = listOf(step), count = 10000)) }
        assertThrows(IllegalArgumentException::class.java) {
            validate(step.copy(kind = Kind.TRACE, events = listOf(Point(0, 1, 1, 0, 0))))
        }
    }
}
