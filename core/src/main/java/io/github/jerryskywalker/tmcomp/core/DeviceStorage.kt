package io.github.jerryskywalker.tmcomp.core

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class DeviceStorage(context: Context) {
    val preferences = context.applicationContext.getSharedPreferences("companion_device", Context.MODE_PRIVATE)
    val installationId: String
        get() = synchronized(lock) {
            preferences.getString("installation", null) ?: UUID.randomUUID().toString().also {
                preferences.edit().putString("installation", it).commit()
            }
        }

    inline fun <reified T> read(key: String): T? = preferences.getString(key, null)?.let {
        runCatching { wireJson.decodeFromString<T>(it) }.getOrNull()
    }

    inline fun <reified T> write(key: String, value: T?) {
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putString(key, wireJson.encodeToString(value))
        editor.apply()
    }

    fun changes(key: String) = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key || changed == null) trySend(Unit)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate()

    fun hubChanges() = changes(HUB_CREDENTIAL).map { credentials() }.flowOn(Dispatchers.IO)

    fun credentials(): HubConnection? = protectedValue(HUB_CREDENTIAL, HubConnection.serializer())

    fun saveCredentials(value: HubConnection?) = saveProtected(HUB_CREDENTIAL, value, HubConnection.serializer())

    fun <T> protectedValue(name: String, serializer: kotlinx.serialization.KSerializer<T>): T? = synchronized(lock) {
        val blob = preferences.getString(name, null) ?: return null
        runCatching {
            val packed = Base64.decode(blob, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            wireJson.decodeFromString(serializer, cipher.doFinal(packed.copyOfRange(12, packed.size)).decodeToString())
        }.getOrNull()
    }

    fun <T> saveProtected(name: String, value: T?, serializer: kotlinx.serialization.KSerializer<T>) = synchronized(lock) {
        val editor = preferences.edit()
        if (value == null) {
            check(editor.remove(name).commit()) { "无法清除 Hub 配置" }
        } else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val ciphertext = cipher.doFinal(wireJson.encodeToString(serializer, value).encodeToByteArray())
            check(editor.putString(name, Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)).commit()) {
                "无法保存 Hub 配置"
            }
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "token-monitor-hub-aes"
        const val HUB_CREDENTIAL = "hub_credential"
        val lock = Any()
    }
}
