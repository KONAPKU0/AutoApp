package com.konpaku.autoapp.device

import org.junit.Assert.*
import org.junit.Test

class ManualScreenTest {
    @Test fun sdkCredentialsAndPaymentsStayOutOfFrames() {
        assertTrue(manualScreen("sample.sdk.ui.FoundationActivity"))
        assertTrue(manualScreen("sample.sdk.AccountLoginActivity"))
        assertTrue(manualScreen("sample.PaymentActivity"))
        assertFalse(manualScreen("sample.MainActivity"))
        assertFalse(manualScreen("com.example.GameActivity"))
    }
}
