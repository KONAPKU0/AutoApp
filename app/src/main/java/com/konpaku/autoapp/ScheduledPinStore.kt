package com.konpaku.autoapp

import android.content.Context
import android.os.UserManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

internal enum class PinState { OFF, ENABLED, BLOCKED }

/** One owner per app process. No script, archive, settings or device-service storage. */
internal class ScheduledPinStore(context: Context) {
    private companion object {
        var instance: PinVault? = null
    }

    private val vault = synchronized(Companion) {
        instance ?: AndroidPinStorage(context.applicationContext).create().also { instance = it }
    }
    val state: StateFlow<PinState> get() = vault.state

    suspend fun enable(pin: String) = withContext(Dispatchers.IO) { vault.enable(pin) }
    suspend fun clear() = withContext(Dispatchers.IO) { vault.clear() }

    /** Caller must wipe the returned array even on timeout or cancellation. */
    suspend fun arm(): CharArray? {
        val owner = currentCoroutineContext().job
        var pending: CharArray? = null
        return try {
            withContext(Dispatchers.IO) { vault.arm(owner).also { pending = it } }
        } catch (e: Exception) {
            // Cancellation can discard a result while dispatching back to the caller.
            pending?.fill('\u0000')
            throw e
        }
    }

    /** Use the original attempt's coroutine, or its array identity across coroutine boundaries. */
    suspend fun confirm() {
        val owner = currentCoroutineContext().job
        withContext(Dispatchers.IO) { vault.confirm(owner) }
    }

    suspend fun confirm(armed: CharArray) = withContext(Dispatchers.IO) { vault.confirm(armed) }
}

private class AndroidPinStorage(private val app: Context) {
    private val alias = app.packageName + ".scheduled-pin.v1"

    private fun directory(): File {
        // Credential-encrypted storage is unavailable before the first unlock after reboot.
        check(!app.isDeviceProtectedStorage && app.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
        return app.noBackupFilesDir
    }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(create: Boolean): SecretKey {
        (store().getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    fun create() = PinVault(::directory,::key,{ store().deleteEntry(alias) }) { folder ->
        val fd = Os.open(folder.path,OsConstants.O_RDONLY,0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }
}

/** Single-file journal. The only durable credential is a fixed-length GCM envelope. */
internal class PinVault(
    private val directory: () -> File,
    private val key: (create: Boolean) -> SecretKey,
    private val eraseKey: () -> Unit,
    private val syncDirectory: (File) -> Unit,
) {
    private companion object {
        const val FILE = "scheduled-pin.v1"
        const val IV = 12
        const val BLOCK = 17 // length byte and up to 16 ASCII digits
        const val SIZE = 1 + IV + BLOCK + 16
        const val READY: Byte = 0x36
        const val USED: Byte = 0x69
    }

    private class Receipt(val owner: WeakReference<Any>, val result: WeakReference<CharArray>, val record: ByteArray)
    private var receipt: Receipt? = null
    private val status = MutableStateFlow(try { mode(read()) } catch (_: Exception) { PinState.BLOCKED })
    val state: StateFlow<PinState> = status.asStateFlow()

    private fun mode(bytes: ByteArray?): PinState = when {
        bytes == null -> PinState.OFF
        bytes.size == SIZE && bytes[0] == READY -> PinState.ENABLED
        else -> PinState.BLOCKED
    }

    private fun read(): ByteArray? {
        val file = File(directory(),FILE)
        if (!file.exists()) return null
        check(file.isFile && file.length() == SIZE.toLong())
        return file.readBytes().also { check(it.size == SIZE) }
    }

    private fun commit(bytes: ByteArray?) {
        val folder = directory()
        val target = File(folder,FILE)
        val temp = File(folder,"$FILE.tmp")
        if (bytes == null) {
            Files.deleteIfExists(temp.toPath())
            Files.deleteIfExists(target.toPath())
        } else {
            check(bytes.size == SIZE)
            try {
                FileOutputStream(temp).use { out -> out.write(bytes); out.fd.sync() }
                Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
        }
        syncDirectory(folder)
        status.value = mode(bytes)
    }

    // Never propagate provider, key, path or ciphertext details to reports or crash logs.
    private inline fun <T> guarded(action: () -> T): T = try {
        action()
    } catch (_: Exception) {
        receipt = null
        status.value = PinState.BLOCKED
        throw IllegalStateException("本机定时解锁不可用，请重新设置")
    }

    @Synchronized fun enable(pin: String) {
        require(pin.length in 4..16 && pin.all { it in '0'..'9' }) { "请输入 4 至 16 位数字" }
        guarded {
            directory()
            receipt = null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,key(true))
            check(cipher.iv.size == IV)
            cipher.updateAAD(FILE.toByteArray())
            val plain = ByteArray(BLOCK)
            val encrypted = try {
                plain[0] = pin.length.toByte()
                pin.forEachIndexed { index, value -> plain[index+1] = value.code.toByte() }
                cipher.doFinal(plain)
            } finally { plain.fill(0) }
            commit(byteArrayOf(READY) + cipher.iv + encrypted)
        }
    }

    @Synchronized fun clear() = guarded {
        receipt = null
        commit(null)
        eraseKey()
    }

    @Synchronized fun arm(owner: Any): CharArray? = guarded {
        if (status.value != PinState.ENABLED) return@guarded null
        val record = read()
        status.value = mode(record)
        if (record == null || status.value != PinState.ENABLED) return@guarded null
        record[0] = USED
        commit(record) // No decryption, even key lookup, before a durable block.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,record,1,IV))
        cipher.updateAAD(FILE.toByteArray())
        val plain = cipher.doFinal(record,IV+1,record.size-IV-1)
        try {
            val size = plain[0].toInt()
            check(size in 4..16 && (1..size).all { plain[it].toInt() in 48..57 })
            CharArray(size) { plain[it+1].toInt().toChar() }.also {
                receipt = Receipt(WeakReference(owner),WeakReference(it),record)
            }
        } finally { plain.fill(0) }
    }

    @Synchronized fun confirm(owner: Any) {
        val attempt = receipt ?: return
        if (attempt.owner.get() !== owner && attempt.result.get() !== owner) return
        receipt = null
        guarded {
            val saved = read()
            status.value = mode(saved)
            if (saved == null || !saved.contentEquals(attempt.record)) return@guarded
            saved[0] = READY
            commit(saved)
        }
    }
}
