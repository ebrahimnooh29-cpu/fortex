package com.fortex.guard.engine

import android.util.Base64
import android.webkit.CookieManager
import com.fortex.guard.data.GuardConfig
import com.fortex.guard.data.ParsedModemSnapshot
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ModemClient {

    private val http = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val knownClientEndpoints = listOf(
        "/api/wlan/host-list",
        "/api/lan/HostInfo",
        "/goform/goform_get_cmd_process?isTest=false&cmd=station_list,lan_station_list",
        "/reqproc/proc_get?isTest=false&cmd=station_list",
        "/api/device/clients",
        "/api/dhcp/clients",
        "/cgi-bin/luci/admin/network/dhcp_leases",
        "/data/clients.json",
        "/status.json",
        "/html/home.html",
        "/"
    )

    private val knownGlobalEndpoints = listOf(
        "/api/monitoring/traffic-statistics",
        "/goform/goform_get_cmd_process?isTest=false&cmd=realtime_rx_bytes,realtime_tx_bytes,monthly_rx_bytes,monthly_tx_bytes"
    )

    data class FetchResult(
        val snapshot: ParsedModemSnapshot?,
        val rawBody: String,
        val endpointUsed: String,
        val errorMessage: String? = null
    )

    fun fetchSnapshot(cfg: GuardConfig): FetchResult {
        val baseUrl = cfg.baseUrl.trimEnd('/')
        var cookieHeader = getWebViewCookies(baseUrl)
        var csrfToken = ""

        if (cookieHeader.isBlank()) {
            val sesTok = tryGet("$baseUrl/api/webserver/SesTokInfo", "", "", cfg)
            if (sesTok != null && sesTok.contains("<SesInfo>")) {
                val ses = Regex("<SesInfo>(.*?)</SesInfo>").find(sesTok)?.groupValues?.get(1)?.trim() ?: ""
                val tok = Regex("<TokInfo>(.*?)</TokInfo>").find(sesTok)?.groupValues?.get(1)?.trim() ?: ""
                if (ses.isNotEmpty()) cookieHeader = ses
                if (tok.isNotEmpty()) csrfToken = tok
            }
        }

        if (cfg.customEndpoint.isNotBlank()) {
            val targetUrl = if (cfg.customEndpoint.startsWith("http")) cfg.customEndpoint
            else "$baseUrl/${cfg.customEndpoint.trimStart('/')}"

            val body = tryGet(targetUrl, cookieHeader, csrfToken, cfg)
                ?: return FetchResult(null, "", targetUrl, "تعذر الوصول إلى الرابط المخصص: $targetUrl")

            val parsed = UniversalTrafficParser.parse(body, targetUrl)
            val withGlobal = enrichWithGlobalStats(parsed, baseUrl, cookieHeader, csrfToken, cfg)
            return FetchResult(withGlobal, body, targetUrl)
        }

        var bestBody = ""
        var bestEndpoint = baseUrl

        for (ep in knownClientEndpoints) {
            val url = "$baseUrl$ep"
            val body = tryGet(url, cookieHeader, csrfToken, cfg) ?: continue
            if (body.length < 20) continue
            bestBody = body
            bestEndpoint = url

            val parsed = UniversalTrafficParser.parse(body, url)
            if (parsed.devices.isNotEmpty()) {
                val enriched = enrichWithGlobalStats(parsed, baseUrl, cookieHeader, csrfToken, cfg)
                return FetchResult(enriched, body, url)
            }
        }

        val globalOnly = enrichWithGlobalStats(
            ParsedModemSnapshot(emptyList(), sourceLabel = bestEndpoint),
            baseUrl, cookieHeader, csrfToken, cfg
        )
        if (globalOnly.globalTotalBytes != null || globalOnly.globalRxBytes != null) {
            return FetchResult(globalOnly, bestBody, "$baseUrl/api/monitoring/traffic-statistics")
        }

        return FetchResult(
            snapshot = null,
            rawBody = bestBody,
            endpointUsed = bestEndpoint,
            errorMessage = "تم الوصول للمودم لكن يلزم تسجيل الدخول أو التقاط رابط الأجهزة من تبويب (المتصفح الذكي)."
        )
    }

    private fun enrichWithGlobalStats(
        current: ParsedModemSnapshot,
        baseUrl: String,
        cookie: String,
        token: String,
        cfg: GuardConfig
    ): ParsedModemSnapshot {
        if (current.globalTotalBytes != null || current.globalRxBytes != null) return current
        for (ep in knownGlobalEndpoints) {
            val body = tryGet("$baseUrl$ep", cookie, token, cfg) ?: continue
            val gParsed = UniversalTrafficParser.parse(body, ep)
            if (gParsed.globalTotalBytes != null || gParsed.globalRxBytes != null) {
                return current.copy(
                    globalRxBytes = gParsed.globalRxBytes,
                    globalTxBytes = gParsed.globalTxBytes,
                    globalTotalBytes = gParsed.globalTotalBytes
                )
            }
        }
        return current
    }

    private fun tryGet(url: String, cookie: String, token: String, cfg: GuardConfig): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "*/*")
                .header("Referer", "${cfg.baseUrl}/")
                .header("X-Requested-With", "XMLHttpRequest")
                .apply {
                    if (cookie.isNotBlank()) header("Cookie", cookie)
                    if (token.isNotBlank()) header("__RequestVerificationToken", token)
                    if (cfg.username.isNotBlank() && cfg.password.isNotBlank()) {
                        val basic = Base64.encodeToString("${cfg.username}:${cfg.password}".toByteArray(), Base64.NO_WRAP)
                        header("Authorization", "Basic $basic")
                    }
                }
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun getWebViewCookies(baseUrl: String): String {
        return try {
            CookieManager.getInstance().getCookie(baseUrl) ?: ""
        } catch (_: Exception) {
            ""
        }
    }
}
