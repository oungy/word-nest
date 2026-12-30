package io.github.oungy.wordnest.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal data class ServiceConfig(
    val model: String = "",
    val choices: List<String> = emptyList(),
    private val catalog: List<ModelInfo> = choices.map { ModelInfo(it) },
    // A new account can offer exactly the same models. Never put the key in this snapshot.
    private val revision: String = "",
) {
    val hasKey: Boolean get() = choices.isNotEmpty()
    val selected: ModelInfo? get() = catalog.firstOrNull { it.id == model && model in choices }
    val supported: Set<Effort> get() = selected?.supported.orEmpty()
    val ready: Boolean get() = model.isNotBlank() && selected != null
}

// Cache account limits separately from the learner's preferred effort.
private fun encodeCapabilities(catalog: List<ModelInfo>): String = JSONObject().apply {
    for (model in catalog) {
        put(model.id, JSONObject().apply {
            put("efforts", JSONArray(model.supported.mapNotNull { it.wire }))
            model.maxOutputTokens?.let { put("maxOutputTokens", it) }
        })
    }
}.toString()

private fun cachedModel(id: String, data: JSONObject?): ModelInfo {
    val limit = (data?.opt("maxOutputTokens") as? Int)?.takeIf { it > 0 }
    if (data?.has("maxOutputTokens") == true && limit == null) return ModelInfo(id, setOf(Effort.Quick))
    val values = data?.optJSONArray("efforts")
    val supported = mutableSetOf(Effort.Quick)
    if (values != null) {
        val available = Effort.available(id)
        for (i in 0 until values.length()) {
            val effort = available.firstOrNull { it.wire == values.opt(i) }
                ?: return ModelInfo(id, setOf(Effort.Quick), limit)
            supported.add(effort)
        }
    }
    return ModelInfo(id, supported, limit)
}

/** Run key and account operations on IO. No API secret is ever returned to the UI. */
// The KTX edit extension does not expose commit() failure. Never report an unsaved key as verified.
@android.annotation.SuppressLint("UseKtx")
internal class ApiKeyStore(context: Context, private val alias: String = "wordnest.deepseek.v1") {
    private val prefs = context.getSharedPreferences(alias, Context.MODE_PRIVATE)
    private val preferences = context.getSharedPreferences("$alias.preferences", Context.MODE_PRIVATE)
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    // This survives account removal. A model's temporary fallback must never overwrite it.
    fun preferredEffort(): Effort {
        val saved = preferences.all["effort"] as? String
        return Effort.entries.firstOrNull { it.name == saved } ?: Effort.Quick
    }

    fun preferEffort(effort: Effort) {
        preferences.edit().putString("effort", effort.name).apply()
    }

    fun config(): ServiceConfig {
        if (!prefs.contains("payload")) return ServiceConfig()
        val choices = prefs.getString("models", "").orEmpty().split('\n').filter { it.isNotBlank() }
        val model = prefs.getString("model", "").orEmpty().takeIf { it in choices }.orEmpty()
        // 1.0.5 and earlier cached IDs only. An unreadable newer catalog must
        // not silently remove account restrictions by taking the legacy path.
        if (!prefs.contains("capabilities")) return ServiceConfig(model, choices)
        val caps = runCatching { JSONObject(prefs.getString("capabilities", "").orEmpty()) }.getOrNull()
        return ServiceConfig(model, choices, choices.map { cachedModel(it, caps?.optJSONObject(it)) },
            prefs.getString("revision", "").orEmpty())
    }

    fun choose(model: String) {
        require(model in config().choices)
        check(prefs.edit().putString("model", model).commit())
    }

    fun replace(secret: String, choices: List<String>): ServiceConfig =
        replaceCatalog(secret, choices.distinct().map { ModelInfo(it) })

    fun replaceCatalog(secret: String, catalog: List<ModelInfo>): ServiceConfig {
        val choices = catalog.map { it.id }
        require(secret.isNotBlank() && choices.isNotEmpty() && choices.distinct().size == choices.size)
        require(choices.all { it.isNotBlank() && it.none(Char::isISOControl) && secret !in it })
        require(catalog.all { it.maxOutputTokens == null || it.maxOutputTokens > 0 })
        val current = config()
        val selected = when {
            current.model in choices -> current.model
            current.hasKey -> "" // Never move an existing account to a different model implicitly.
            else -> choices.firstOrNull { it.contains("flash", ignoreCase = true) } ?: choices.first()
        }
        val key = store().getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        ).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        val payload = cipher.iv + cipher.doFinal(secret.toByteArray())
        check(cipher.iv.size == 12)
        check(prefs.edit().putString("payload", Base64.encodeToString(payload, Base64.NO_WRAP))
            .putString("capabilities", encodeCapabilities(catalog))
            .putString("revision", java.util.UUID.randomUUID().toString())
            .putString("models", choices.joinToString("\n")).putString("model", selected).commit())
        return config()
    }

    fun secret(): String {
        val bytes = Base64.decode(checkNotNull(prefs.getString("payload", null)), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(alias, null), GCMParameterSpec(128, bytes, 0, 12))
        return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }

    fun clear() {
        check(prefs.edit().clear().commit())
        store().deleteEntry(alias)
    }
}
