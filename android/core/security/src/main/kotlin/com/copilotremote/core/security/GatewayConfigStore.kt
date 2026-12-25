package com.copilotremote.core.security

import android.content.Context
import android.os.Build

data class GatewayConfig(
    val baseUrl: String = "",
    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
    val isPaired: Boolean = false,
    val projectsRootConfigured: Boolean = false,
    val lastAccount: String = "",
    val lastProjectPath: String = "",
)

class GatewayConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("copilot_gateway_cfg", Context.MODE_PRIVATE)

    @Volatile
    var sessionToken: String? = null

    @Volatile
    var sessionTokenExpiresAt: Long = 0L

    fun load(): GatewayConfig = GatewayConfig(
        baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty(),
        deviceName = prefs.getString(KEY_DEVICE_NAME, defaultDeviceName()).orEmpty(),
        isPaired = prefs.getBoolean(KEY_PAIRED, false),
        projectsRootConfigured = prefs.getBoolean(KEY_PROJECTS_ROOT_CONFIGURED, false),
        lastAccount = prefs.getString(KEY_LAST_ACCOUNT, "").orEmpty(),
        lastProjectPath = prefs.getString(KEY_LAST_PROJECT, "").orEmpty(),
    )

    fun markProjectsRootConfigured() {
        prefs.edit().putBoolean(KEY_PROJECTS_ROOT_CONFIGURED, true).apply()
    }

    fun savePairing(baseUrl: String, deviceName: String) {
        prefs.edit()
            .putString(KEY_BASE_URL, normalizeBaseUrl(baseUrl))
            .putString(KEY_DEVICE_NAME, deviceName.ifBlank { defaultDeviceName() })
            .putBoolean(KEY_PAIRED, true)
            .apply()
    }

    fun updateBaseUrl(baseUrl: String) {
        prefs.edit()
            .putString(KEY_BASE_URL, normalizeBaseUrl(baseUrl))
            .apply()
        clearSessionToken()
    }

    fun updateLastAccount(account: String) {
        prefs.edit().putString(KEY_LAST_ACCOUNT, account).apply()
    }

    fun updateLastProject(path: String) {
        prefs.edit().putString(KEY_LAST_PROJECT, path).apply()
    }

    fun clearPairing() {
        clearSessionToken()
        prefs.edit()
            .putBoolean(KEY_PAIRED, false)
            .apply()
    }

    fun clearSessionToken() {
        sessionToken = null
        sessionTokenExpiresAt = 0L
    }

    private fun defaultDeviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Phone" }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_PAIRED = "is_paired"
        private const val KEY_PROJECTS_ROOT_CONFIGURED = "projects_root_configured"
        private const val KEY_LAST_ACCOUNT = "last_account"
        private const val KEY_LAST_PROJECT = "last_project"

        fun normalizeBaseUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://") && !s.startsWith("https://")) {
                s = "https://$s"
            }
            return s
        }
    }
}
