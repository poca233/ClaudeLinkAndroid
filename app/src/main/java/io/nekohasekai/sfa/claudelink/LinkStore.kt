package io.nekohasekai.sfa.claudelink

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class LinkStore(private val context: Context, filename: String = "claudelink.enc") {
    private val file = AtomicFile(File(context.noBackupFilesDir, filename))
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("claudelink-v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("claudelink-v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun load(): LinkState {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return LinkState()
        val bytes = file.openRead().use { it.readBytes() }
        require(bytes.size > 28) { "配置损坏，请保留原文件后重新导入" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return LinkState(JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)))
    }
    @Synchronized fun save(state: LinkState) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val content = cipher.iv + cipher.doFinal(state.serialize().toString().toByteArray(Charsets.UTF_8))
        val stream = file.startWrite()
        try { stream.write(content); file.finishWrite(stream) } catch (e: Exception) { file.failWrite(stream); throw e }
    }
}
