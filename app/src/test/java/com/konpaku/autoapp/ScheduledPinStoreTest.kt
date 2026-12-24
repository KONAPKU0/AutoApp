package com.konpaku.autoapp

import java.io.File
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** No Android device or user credentials. Exercise the actual file protocol and JVM AES/GCM. */
class ScheduledPinStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val sample = (0..9).joinToString("") { ((it * 7 + 3) % 10).toString() }
    private var unlocked = true
    private var secret: SecretKey? = null
    private var reads = 0
    private var decryptCheck: () -> Unit = {}
    private var syncCheck: () -> Unit = {}
    private fun open() = PinVault(
        directory = { check(unlocked) { "private folder details" }; temp.root },
        key = { create ->
            if (create && secret == null) secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            if (!create) { reads++; decryptCheck() }
            checkNotNull(secret)
        },
        eraseKey = { secret = null },
        syncDirectory = { syncCheck() },
    )
    private fun file(): File = temp.root.listFiles()!!.single()

    @Test fun onlyAsciiDigitsWithinBoundsAreAcceptedAndTheRecordDoesNotRevealLength() {
        val vault = open()
        assertEquals(PinState.OFF,vault.state.value)
        assertNull(vault.arm(Any()))
        for (invalid in listOf("","123","1234 ","１２３４","٠١٢٣","123\n","0".repeat(17))) {
            assertThrows(IllegalArgumentException::class.java) { vault.enable(invalid) }
        }
        assertNull(secret)
        vault.enable("0".repeat(4))
        val size = file().length()
        vault.enable("0".repeat(16))
        assertEquals(size,file().length())
        vault.enable(sample)
        val before = file().readBytes()
        assertFalse(before.toString(Charsets.ISO_8859_1).contains(sample))
        vault.enable(sample)
        assertFalse(before.contentEquals(file().readBytes()))
        assertEquals(PinState.ENABLED,open().state.value)
    }

    @Test fun blockIsDurableBeforeDecryptionAndProcessDeathDiscardsConfirmationRights() {
        val owner = Any()
        val vault = open()
        vault.enable(sample)
        decryptCheck = { assertEquals(PinState.BLOCKED,open().state.value) }
        val pin = requireNotNull(vault.arm(owner))
        try { assertArrayEquals(sample.toCharArray(),pin) } finally { pin.fill('\u0000') }
        assertNull(vault.arm(owner))
        val restarted = open()
        restarted.confirm(owner)
        restarted.confirm(pin)
        assertEquals(PinState.BLOCKED,restarted.state.value)
        assertNull(restarted.arm(Any()))
        assertEquals(1,reads)
    }

    @Test fun staleConfirmationCannotUndoClearOrUnlockAReplacement() {
        val old = Any()
        val vault = open()
        vault.enable(sample)
        val stale = requireNotNull(vault.arm(old))
        stale.fill('\u0000')
        vault.clear()
        vault.confirm(old)
        vault.confirm(stale)
        assertNull(secret)
        assertEquals(PinState.OFF,open().state.value)
        vault.enable(sample.reversed())
        val fresh = requireNotNull(vault.arm(Any()))
        fresh.fill('\u0000')
        vault.confirm(old)
        vault.confirm(stale)
        assertEquals(PinState.BLOCKED,open().state.value)
        vault.confirm(fresh)
        assertEquals(PinState.ENABLED,open().state.value)
    }

    @Test fun exactlyOneCallerCanArmUntilConfirmed() {
        val vault = open()
        vault.enable(sample)
        val owners = List(12) { Any() }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val pending = owners.map { owner -> pool.submit<Boolean> {
                val pin = vault.arm(owner)
                pin?.fill('\u0000')
                pin != null
            } }
            val winner = owners.indices.single { pending[it].get() }
            assertEquals(1,reads)
            vault.confirm(owners[winner])
            assertEquals(PinState.ENABLED,open().state.value)
        } finally { pool.shutdownNow() }
    }

    @Test fun persistenceFailureDoesNotReleasePlaintextOrProviderDetails() {
        val vault = open()
        vault.enable(sample)
        syncCheck = { error("provider detail") }
        val error = assertThrows(IllegalStateException::class.java) { vault.arm(Any()) }
        assertFalse(error.message.orEmpty().contains("provider"))
        assertNull(error.cause)
        assertEquals(0,reads)
        assertEquals(PinState.BLOCKED,open().state.value)
    }

    @Test fun corruptCiphertextAndMissingKeysStayBlockedWithoutRetry() {
        val vault = open()
        vault.enable(sample)
        val changed = file().readBytes()
        changed[changed.lastIndex] = (changed.last().toInt() xor 1).toByte()
        file().writeBytes(changed)
        assertThrows(IllegalStateException::class.java) { vault.arm(Any()) }
        assertNull(open().arm(Any()))
        vault.enable(sample)
        secret = null
        assertThrows(IllegalStateException::class.java) { vault.arm(Any()) }
        assertNull(open().arm(Any()))
        assertEquals(2,reads)
        file().writeBytes(byteArrayOf(1))
        assertEquals(PinState.BLOCKED,open().state.value)
        open().clear()
        assertEquals(PinState.OFF,open().state.value)
    }

    @Test fun beforeFirstUnlockNoKeysOrCredentialsAreAccessible() {
        val vault = open()
        vault.enable(sample)
        unlocked = false
        assertEquals(PinState.BLOCKED,open().state.value)
        assertThrows(IllegalStateException::class.java) { vault.arm(Any()) }
        assertThrows(IllegalStateException::class.java) { vault.enable(sample) }
        assertEquals(0,reads)
    }
}
