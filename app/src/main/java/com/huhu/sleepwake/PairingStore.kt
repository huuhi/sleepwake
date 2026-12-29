package com.huhu.sleepwake

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class BandPairing(val model: String, val address: String, val key: ByteArray)

/** Stores the Xiaomi auth key encrypted with an Android Keystore AES-GCM key. */
object PairingStore {
    private const val ALIAS = "sleepwake.band.pairing.v1"
    private const val FILE = "sleepwake-band-pairing.bin"
    private const val MODEL_BAND = "miwear.watch.n67cn"
    private const val MODEL_HARDWARE = "M2401B1"

    private fun keyStoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").also { it.load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, FILE)

    fun saveJson(ctx: Context, jsonText: String) {
        val parsed = parse(jsonText)
        val normalized = JSONObject()
            .put("model", parsed.model)
            .put("mac", parsed.address)
            .put("authKey", parsed.key.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
            .toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keyStoreKey())
            val out = cipher.iv + cipher.doFinal(normalized)
            val tmp = File(ctx.noBackupFilesDir, "$FILE.tmp")
            tmp.writeBytes(out)
            if (!tmp.renameTo(file(ctx))) {
                file(ctx).writeBytes(out)
                tmp.delete()
            }
        } finally {
            parsed.key.fill(0)
            normalized.fill(0)
        }
    }

    fun saveManual(ctx: Context, mac: String, authKey: String) {
        val cleanMac = mac.trim().uppercase()
        val cleanKey = authKey.trim().removePrefix("0x").removePrefix("0X")
        saveJson(ctx, JSONObject().put("model", MODEL_BAND).put("mac", cleanMac).put("authKey", cleanKey).toString())
    }

    fun load(ctx: Context): BandPairing? {
        val f = file(ctx)
        if (!f.isFile) return null
        return runCatching {
            val data = f.readBytes()
            require(data.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyStoreKey(), GCMParameterSpec(128, data, 0, 12))
            val plain = cipher.doFinal(data, 12, data.size - 12)
            try {
                parse(String(plain, Charsets.UTF_8))
            } finally {
                plain.fill(0)
            }
        }.getOrNull()
    }

    /** Returns (address, model) when a pairing is stored and decryptable. */
    fun summary(ctx: Context): Pair<String, String>? = load(ctx)?.let { pair ->
        val result = pair.address to pair.model
        pair.key.fill(0)
        result
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }

    private fun parse(text: String): BandPairing {
        val o = JSONObject(text)
        val model = o.optString("model", MODEL_BAND).ifBlank { MODEL_BAND }
        require(model == MODEL_BAND || model == MODEL_HARDWARE) { "配对文件的 model 应为 $MODEL_BAND（或 $MODEL_HARDWARE）" }
        val mac = o.getString("mac").trim().uppercase()
        require(Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}").matches(mac)) { "蓝牙地址格式应为 AA:BB:CC:DD:EE:FF" }
        val hex = o.getString("authKey").trim().removePrefix("0x").removePrefix("0X")
        require(Regex("[0-9A-Fa-f]{32}").matches(hex)) { "authKey 应为 32 位十六进制字符" }
        return BandPairing(model, mac, ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }
}
