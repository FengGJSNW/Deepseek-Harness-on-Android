package dev.deepseek.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

data class CredentialInfo(
    val id: String,
    val name: String,
    val masked: String,
    val selected: Boolean,
    val provider: ApiProvider = ApiProvider.DEEPSEEK,
    val capabilities: Set<ApiCapability> = setOf(ApiCapability.CHAT),
    val international: Boolean = false,
    val address: String = "",
    val status: String = "未测试",
    val statusAt: Long = 0,
) {
    internal fun available(now: Long = System.currentTimeMillis()): Boolean =
        when (status) {
            "鉴权失败" -> false
            "暂时限流",
            "暂时不可用" -> now - statusAt !in 0L..59_999L
            else -> true
        }
}

internal class ApiCredential(val info: CredentialInfo, val secret: String)

/** API credential encryption; neither JavaScript nor backups can read the stored key. */
class KeyStore(context: Context) {
    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("deepseek-api", null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            "deepseek-api",
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }
            .generateKey()
    }

    private fun encrypt(value: String): String {
        val cleaned = value.trim()
        require(cleaned.length in 12..512 && !cleaned.any { it.isWhitespace() }) {
            "请输入有效的 API Key"
        }
        val cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encoded =
            Base64.encodeToString(cipher.iv + cipher.doFinal(cleaned.toByteArray()), Base64.NO_WRAP)
        return encoded
    }

    private fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            }
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)))
    }

    @Synchronized
    private fun entries(): JSONArray {
        prefs.getString("entries", null)?.let {
            return JSONArray(it)
        }
        val values = JSONArray()
        prefs.getString("encrypted", null)?.let {
            val id = UUID.randomUUID().toString()
            values.put(JSONObject().put("id", id).put("name", "默认密钥").put("encrypted", it))
            check(
                prefs
                    .edit()
                    .putString("entries", values.toString())
                    .putString("selected", id)
                    .remove("encrypted")
                    .commit(),
            ) {
                "密钥迁移失败"
            }
        }
        return values
    }

    private fun selectionKey(provider: ApiProvider) =
        if (provider == ApiProvider.DEEPSEEK) "selected" else "selected.${provider.id}"

    private fun entriesList(): List<JSONObject> {
        val values = entries()
        if (prefs.contains("preferred-provider")) prefs.edit().remove("preferred-provider").apply()
        return (0 until values.length()).map(values::getJSONObject)
    }

    private fun info(item: JSONObject): CredentialInfo {
        val provider =
            if (item.has("provider")) requireNotNull(ApiProvider.find(item.getString("provider")))
            else ApiProvider.DEEPSEEK
        val id = item.getString("id")
        return CredentialInfo(
            id,
            item.getString("name"),
            item.optString("masked").ifEmpty {
                runCatching { mask(decrypt(item.getString("encrypted"))) }.getOrDefault("••••••••")
            },
            id == prefs.getString(selectionKey(provider), ""),
            provider,
            credentialCapabilities(
                if (item.has("capabilities")) item.getJSONArray("capabilities") else null,
                provider,
            ),
            item.optBoolean("international") && provider == ApiProvider.KIMI,
            item.optString("address"),
            item.optString("status", "未测试"),
            item.optLong("statusAt"),
        )
    }

    private fun mask(secret: String) = "••••••••" + secret.takeLast(4)

    @Synchronized fun list(): List<CredentialInfo> = entriesList().map(::info)

    @Synchronized
    fun save(
        value: String,
        name: String = "默认密钥",
        provider: ApiProvider = ApiProvider.DEEPSEEK,
        capabilities: Set<ApiCapability> = setOf(ApiCapability.CHAT),
        international: Boolean = false,
        address: String = "",
    ): String {
        require(provider.capabilities.containsAll(capabilities)) { "供应商不支持所选能力" }
        val encrypted = encrypt(value)
        val values = JSONArray(entriesList())
        require(values.length() < 32) { "最多保存 32 个密钥" }
        val id = UUID.randomUUID().toString()
        values.put(
            JSONObject()
                .put("id", id)
                .put("name", name.trim().ifEmpty { provider.title }.take(40))
                .put("provider", provider.id)
                .put("capabilities", capabilitiesJson(capabilities))
                .put("international", international && provider == ApiProvider.KIMI)
                .put("address", validateAddress(address))
                .put("masked", mask(value.trim()))
                .put("encrypted", encrypted),
        )
        check(
            prefs
                .edit()
                .putString("entries", values.toString())
                .commit(),
        ) {
            "密钥保存失败"
        }
        return id
    }

    @Synchronized
    fun update(id: String, name: String, capabilities: Set<ApiCapability>) {
        val values = entriesList()
        val item = values.firstOrNull { it.optString("id") == id } ?: error("密钥不存在")
        val provider = info(item).provider
        require(provider.capabilities.containsAll(capabilities)) { "供应商不支持所选能力" }
        item.put("name", name.trim().ifEmpty { provider.title }.take(40))
        item.put("capabilities", capabilitiesJson(capabilities))
        check(prefs.edit().putString("entries", JSONArray(values).toString()).commit()) {
            "密钥保存失败"
        }
    }

    private fun validateAddress(value: String): String {
        val address = value.trim().trimEnd('/')
        if (address.isEmpty()) return ""
        val uri = java.net.URI(address)
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.query == null &&
                uri.fragment == null,
        ) {
            "请输入 HTTPS API 根地址"
        }
        return address
    }

    @Synchronized
    fun editConnection(
        id: String,
        name: String,
        address: String,
        secret: String,
        provider: ApiProvider,
    ) {
        val values = entriesList()
        val item = values.single { it.getString("id") == id }
        val old = info(item)
        val next = validateAddress(address)
        val changedHost =
            provider != old.provider ||
                next.ifEmpty { provider.baseUrl(old.international) } !=
                    old.address.ifEmpty { old.provider.baseUrl(old.international) }
        val edit = prefs.edit()
        if (changedHost) {
            require(secret.isNotBlank()) { "更换供应商或接口地址时请重新输入 API Key" }
            val newId = UUID.randomUUID().toString()
            item
                .put("id", newId)
                .put("provider", provider.id)
                .put("capabilities", capabilitiesJson(provider.capabilities))
        }
        if (secret.isNotBlank())
            item
                .put("encrypted", encrypt(secret))
                .put("masked", mask(secret.trim()))
                .remove("status")
        item.put("address", next).put("name", name.trim().ifBlank { provider.title }.take(40))
        check(edit.putString("entries", JSONArray(values).toString()).commit())
    }

    @Synchronized
    fun connectionStatus(id: String, status: String) {
        val values = entriesList()
        val item = values.find { it.optString("id") == id } ?: return
        item.put("status", status).put("statusAt", System.currentTimeMillis())
        check(prefs.edit().putString("entries", JSONArray(values).toString()).commit())
    }

    @Synchronized
    internal fun forConnectionTest(id: String): ApiCredential {
        val item = entriesList().firstOrNull { it.optString("id") == id } ?: error("密钥不存在")
        return ApiCredential(info(item), decrypt(item.getString("encrypted")))
    }

    @Synchronized
    internal fun read(id: String = ""): String =
        if (id.isEmpty()) resolve(ApiProvider.DEEPSEEK, ApiCapability.CHAT)?.secret.orEmpty()
        else
            entriesList()
                .firstOrNull { it.optString("id") == id }
                ?.let { decrypt(it.getString("encrypted")) }
                .orEmpty()

    @Synchronized
    internal fun resolve(
        provider: ApiProvider,
        capability: ApiCapability,
        id: String = "",
    ): ApiCredential? {
        val values = entriesList()
        val metadata = values.map(::info)
        val info =
            if (id.isEmpty()) credentialFor(metadata, provider, capability)
            else
                metadata.firstOrNull {
                    it.id == id && it.provider == provider && capability in it.capabilities
                }
        info ?: return null
        val item = values.first { it.optString("id") == info.id }
        return ApiCredential(info, decrypt(item.getString("encrypted")))
    }

    @Synchronized
    fun select(id: String, selected: Boolean = true) {
        val info = list().firstOrNull { it.id == id } ?: error("密钥不存在")
        if (selected || info.selected)
            check(
                prefs
                    .edit()
                    .putString(selectionKey(info.provider), if (selected) id else "")
                    .commit(),
            )
    }

    @Synchronized
    fun delete(id: String) {
        val before = entriesList()
        val removed = before.firstOrNull { it.optString("id") == id } ?: return
        val after = before.filter { it !== removed }
        val edit = prefs.edit().putString("entries", JSONArray(after).toString())
        check(edit.commit())
    }

    fun configured() = list().any { ApiCapability.CHAT in it.capabilities }

    @Synchronized
    fun clear() {
        check(prefs.edit().clear().commit())
    }
}
