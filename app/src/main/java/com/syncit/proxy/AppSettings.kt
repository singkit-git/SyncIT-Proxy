package com.syncit.proxy

import android.content.Context
import org.json.JSONObject

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("syncit_proxy_prefs", Context.MODE_PRIVATE)

    @Synchronized
    fun getInterval(): Int = prefs.getInt("interval", 10)

    @Synchronized
    fun getMultiCount(): Int = prefs.getInt("multi_count", 1)

    @Synchronized
    fun getSocksBasePort(): Int = prefs.getInt("socks_base_port", 9050)

    @Synchronized
    fun getControlBasePort(): Int = prefs.getInt("control_base_port", 15000)

    @Synchronized
    fun getApiPort(): Int = prefs.getInt("api_port", 14999)

    @Synchronized
    fun isApiPublic(): Boolean = prefs.getBoolean("api_public", false)

    @Synchronized
    fun getWebPort(): Int = prefs.getInt("web_port", 8080)

    @Synchronized
    fun isWebPublic(): Boolean = prefs.getBoolean("web_public", false)

    @Synchronized
    fun isProxyPublic(): Boolean = prefs.getBoolean("proxy_public", false)

    @Synchronized
    fun getCountry(): String = prefs.getString("country", "ANY") ?: "ANY"

    @Synchronized
    fun isStrictNodes(): Boolean = prefs.getBoolean("strict_nodes", true)

    @Synchronized
    fun isUseBridges(): Boolean = prefs.getBoolean("use_bridges", false)

    @Synchronized
    fun isUniqueIp(): Boolean = prefs.getBoolean("unique_ip", false)

    @Synchronized
    fun getBlacklistSeconds(): Int = prefs.getInt("blacklist_seconds", 3600)

    @Synchronized
    fun isBlacklistSessionOnly(): Boolean = prefs.getBoolean("blacklist_session_only", false)

    @Synchronized
    fun isAutoStart(): Boolean = prefs.getBoolean("auto_start", false)

    @Synchronized
    fun getIpCheckUrls(): String = prefs.getString(
        "ip_check_urls",
        "https://checkip.amazonaws.com/,https://api.ipify.org/,https://icanhazip.com/"
    ) ?: "https://checkip.amazonaws.com/,https://api.ipify.org/,https://icanhazip.com/"

    @Synchronized
    fun getMaxRetries(): Int = prefs.getInt("max_retries", 4)

    @Synchronized
    fun isDebug(): Boolean = prefs.getBoolean("debug", false)

    @Synchronized
    fun updateFromJson(obj: JSONObject) {
        val e = prefs.edit()
        if (obj.has("interval")) e.putInt("interval", obj.optInt("interval", 10).coerceIn(5, 86400))
        if (obj.has("multi_count")) e.putInt("multi_count", obj.optInt("multi_count", 1).coerceIn(1, 50))
        if (obj.has("socks_base_port")) e.putInt("socks_base_port", obj.optInt("socks_base_port", 9050).coerceIn(1024, 60000))
        if (obj.has("control_base_port")) e.putInt("control_base_port", obj.optInt("control_base_port", 15000).coerceIn(1024, 60000))
        if (obj.has("api_port")) e.putInt("api_port", obj.optInt("api_port", 14999).coerceIn(1024, 65535))
        if (obj.has("api_public")) e.putBoolean("api_public", obj.optBoolean("api_public", false))
        if (obj.has("web_port")) e.putInt("web_port", obj.optInt("web_port", 8080).coerceIn(1024, 65535))
        if (obj.has("web_public")) e.putBoolean("web_public", obj.optBoolean("web_public", false))
        if (obj.has("proxy_public")) e.putBoolean("proxy_public", obj.optBoolean("proxy_public", false))
        if (obj.has("country")) e.putString("country", obj.optString("country", "ANY").trim().uppercase().ifEmpty { "ANY" })
        if (obj.has("strict_nodes")) e.putBoolean("strict_nodes", obj.optBoolean("strict_nodes", true))
        if (obj.has("use_bridges")) e.putBoolean("use_bridges", obj.optBoolean("use_bridges", false))
        if (obj.has("unique_ip")) e.putBoolean("unique_ip", obj.optBoolean("unique_ip", false))
        if (obj.has("blacklist_seconds")) e.putInt("blacklist_seconds", obj.optInt("blacklist_seconds", 3600).coerceIn(0, 2592000))
        if (obj.has("blacklist_session_only")) e.putBoolean("blacklist_session_only", obj.optBoolean("blacklist_session_only", false))
        if (obj.has("auto_start")) e.putBoolean("auto_start", obj.optBoolean("auto_start", false))
        if (obj.has("ip_check_urls")) e.putString("ip_check_urls", obj.optString("ip_check_urls").trim())
        if (obj.has("max_retries")) e.putInt("max_retries", obj.optInt("max_retries", 4).coerceIn(1, 20))
        if (obj.has("debug")) e.putBoolean("debug", obj.optBoolean("debug", false))
        e.apply()
    }

    @Synchronized
    fun toJson(): JSONObject = JSONObject().apply {
        put("interval", getInterval())
        put("multi_count", getMultiCount())
        put("socks_base_port", getSocksBasePort())
        put("control_base_port", getControlBasePort())
        put("api_port", getApiPort())
        put("api_public", isApiPublic())
        put("web_port", getWebPort())
        put("web_public", isWebPublic())
        put("proxy_public", isProxyPublic())
        put("country", getCountry())
        put("strict_nodes", isStrictNodes())
        put("use_bridges", isUseBridges())
        put("unique_ip", isUniqueIp())
        put("blacklist_seconds", getBlacklistSeconds())
        put("blacklist_session_only", isBlacklistSessionOnly())
        put("auto_start", isAutoStart())
        put("ip_check_urls", getIpCheckUrls())
        put("max_retries", getMaxRetries())
        put("debug", isDebug())
    }
}
