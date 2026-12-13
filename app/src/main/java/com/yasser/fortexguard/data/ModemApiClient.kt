package com.yasser.fortexguard.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.yasser.fortexguard.model.UnifiedDeviceReading
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class ModemApiClient(
    private val context: Context,
    private val prefs: AppPrefs,
    private val db: GuardDatabase
) {
    private fun findWifiNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return network
            }
        }
        return null
    }

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)

        findWifiNetwork()?.let { wifiNet ->
            builder.socketFactory(wifiNet.socketFactory)
        }
        return builder.build()
    }

    fun fetchUserUsageList(): List<UnifiedDeviceReading> {
        val client = buildClient()
        var body = executeStatsRequest(client)

        if (body == null || !body.contains("user_list")) {
            if (attemptHeadlessLogin(client)) {
                body = executeStatsRequest(client)
            }
        }

        if (body.isNullOrBlank()) {
            db.insertLog("MODEM_API", "تعذر جلب البيانات من المودم (تحقق من الاتصال بالواي فاي أو تسجيل الدخول)")
            return emptyList()
        }

        return parseUserDataLimitJson(body)
    }

    private fun executeStatsRequest(client: OkHttpClient): String? {
        val baseUrl = prefs.apiUrl.ifBlank {
            "http://mobile.router/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20"
        }
        val sep = if (baseUrl.contains("?")) "&" else "?"
        val finalUrl = "$baseUrl${sep}_=${System.currentTimeMillis()}"

        val reqBuilder = Request.Builder()
            .url(finalUrl)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", prefs.routerBaseUrl)

        val cookie = prefs.savedCookie
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                persistSetCookies(resp.headers("Set-Cookie"))
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            db.insertLog("MODEM_API", "خطأ اتصال بالمودم: ${e.message}")
            null
        }
    }

    private fun attemptHeadlessLogin(client: OkHttpClient): Boolean {
        val password = prefs.routerPassword
        if (password.isBlank()) return false

        val loginUrl = "${prefs.routerBaseUrl.trimEnd('/')}/api.cgi?path=login&method=login"
        val jsonPayload = JSONObject().apply {
            put("username", "admin")
            put("password", password)
        }.toString()

        val req = Request.Builder()
            .url(loginUrl)
            .post(jsonPayload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", prefs.routerBaseUrl)
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                persistSetCookies(resp.headers("Set-Cookie"))
                val ok = resp.isSuccessful && prefs.savedCookie.isNotBlank()
                if (ok) {
                    db.insertLog("MODEM_API", "تم تجديد جلسة المودم تلقائياً (Headless Login)")
                }
                ok
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun persistSetCookies(setCookies: List<String>) {
        if (setCookies.isEmpty()) return
        val existingMap = linkedMapOf<String, String>()
        prefs.savedCookie.split(";").forEach { part ->
            val idx = part.indexOf("=")
            if (idx > 0) {
                existingMap[part.substring(0, idx).trim()] = part.substring(idx + 1).trim()
            }
        }
        setCookies.forEach { header ->
            val cookiePair = header.substringBefore(";").trim()
            val idx = cookiePair.indexOf("=")
            if (idx > 0) {
                existingMap[cookiePair.substring(0, idx).trim()] = cookiePair.substring(idx + 1).trim()
            }
        }
        prefs.savedCookie = existingMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    companion object {
        fun parseUserDataLimitJson(rawJson: String): List<UnifiedDeviceReading> {
            return try {
                val root = JSONObject(rawJson)
                val arr = root.optJSONArray("user_list") ?: return emptyList()
                val result = mutableListOf<UnifiedDeviceReading>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val mac = item.optString("mac", "").trim().uppercase()
                    if (mac.isEmpty()) continue
                    val hostname = item.optString("hostname", "").trim()
                    val currentUsage = item.optString("current_usage", "0").toLongOrNull()
                        ?: item.optLong("current_usage", 0L)
                    val quota = item.optString("quota", "0").toLongOrNull()
                        ?: item.optLong("quota", 0L)
                    result.add(
                        UnifiedDeviceReading(
                            deviceKey = mac,
                            hostname = hostname,
                            currentUsageBytes = currentUsage.coerceAtLeast(0L),
                            quotaBytes = quota.coerceAtLeast(0L),
                            isApproximate = false,
                            baselineStartsAtZero = false
                        )
                    )
                }
                result
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}
