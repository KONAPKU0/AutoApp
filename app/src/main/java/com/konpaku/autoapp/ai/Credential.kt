package com.konpaku.autoapp.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class Credential(context: Context) {
    private val settings = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val alias = context.packageName + ".deepseek.v1"

    val enabled get() = settings.contains("token")

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    fun save(value: String) {
        val clean = value.trim()
        if (clean.isEmpty()) {
            check(settings.edit().remove("token").commit())
            store().deleteEntry(alias)
            return
        }
        require(clean.length in 8..256 && clean.all { it.code in 33..126 }) { "请检查 API Key 格式" }
        val key = store().getKey(alias, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val plain = clean.toByteArray()
        val encrypted = try { cipher.doFinal(plain) } finally { plain.fill(0) }
        check(cipher.iv.size == 12)
        val token = Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        check(settings.edit().putString("token", token).commit()) { "保存 API Key 失败" }
    }

    @Synchronized
    fun load(): String {
        val token = settings.getString("token", null) ?: error("请先设置 DeepSeek API Key")
        val bytes = Base64.decode(token, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(alias, null), GCMParameterSpec(128, bytes, 0, 12))
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try { String(plain, Charsets.UTF_8) } finally { plain.fill(0) }
    }
}
