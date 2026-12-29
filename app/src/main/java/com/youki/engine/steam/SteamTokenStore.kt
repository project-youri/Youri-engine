package com.youki.engine.steam

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import top.apricityx.workshop.steam.protocol.SteamAccountSession
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the Steam refresh token (never the password), encrypted with a key that stays in the Android Keystore. */
object SteamTokenStore {
    private const val ALIAS = "youri_steam"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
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

    private fun prefs(c: Context) = c.getSharedPreferences("steam", Context.MODE_PRIVATE)

    fun save(c: Context, s: SteamAccountSession) {
        val json = JSONObject().put("name", s.accountName).put("id", s.steamId).put("token", s.refreshToken).toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.iv + cipher.doFinal(json.toByteArray())
        prefs(c).edit().putString("session", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    fun load(c: Context): SteamAccountSession? = try {
        prefs(c).getString("session", null)?.let { stored ->
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
            val o = JSONObject(String(cipher.doFinal(data, 12, data.size - 12)))
            SteamAccountSession(accountName = o.getString("name"), steamId = o.getLong("id"), refreshToken = o.getString("token"))
        }
    } catch (_: Exception) { null }

    fun clear(c: Context) { prefs(c).edit().remove("session").apply() }
}
