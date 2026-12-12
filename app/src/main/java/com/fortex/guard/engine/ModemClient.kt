package com.fortex.guard.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import android.webkit.CookieManager
import com.fortex.guard.data.GuardConfig
import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.PresenceSample
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class ModemClient(private val appContext: Context? = null) {

    private val syncedCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            try {
                val cm = CookieManager.getInstance()
                val origin = "${url.scheme}://${url.host}"
                for (c in cookies) {
                    cm.setCookie(origin, c.toString())
                    cm.setCookie("http://mobile.router", c.toString())
                    cm.setCookie("http://192.168.8.1", c.toString())
                }
                cm.flush()
            } catch (_: Exception) {
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val out = mutableListOf<Cookie>()
            try {
                val cm = CookieManager.getInstance()
                val raw = cm.getCookie(url.toString())
                    ?: cm.getCookie("http://mobile.router")
                    ?: cm.getCookie("http://192.168.8.1")
                    ?: return emptyList()
                for (part in raw.split(";")) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    Cookie.parse(url, trimmed)?.let { out.add(it) }
                }
            } catch (_: Exception) {
            }
            return out
        }
    }

    @Volatile
    private var cachedWifiNetwork: Network? = null

    @Volatile
    private var boundClient: OkHttpClient = buildClientForNetwork(null)

    private fun buildClientForNetwork(wifiNet: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .cookieJar(syncedCookieJar)
            .followRedirects(true)

        if (wifiNet != null) {
            builder.socketFactory(wifiNet.socketFactory)
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return try {
                        wifiNet.getAllByName(hostname).toList()
                    } catch (_: Exception) {
                        Dns.SYSTEM.lookup(hostname)
                    }
                }
            })
        }
        return builder.build()
    }

    fun getActiveWifiNetwork(): Network? {
        val ctx = appContext ?: return null
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION")
            val allNets = cm.allNetworks
            for (net in allNets) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return net
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun isWifiConnected(): Boolean {
        return getActiveWifiNetwork() != null
    }

    private fun getHttpClient(): OkHttpClient {
        val wifiNet = getActiveWifiNetwork()
        if (wifiNet != cachedWifiNetwork) {
            cachedWifiNetwork = wifiNet
            boundClient = buildClientForNetwork(wifiNet)
        }
        return boundClient
    }

    fun resetConnections() {
        cachedWifiNetwork = null
        boundClient = buildClientForNetwork(getActiveWifiNetwork())
    }

    companion object {
        const val FORTEX_DATA_LIMIT_PATH = "/api.cgi?path=statistics&method=get_user_data_limit_list&timeout=20"
        const val FORTEX_CONN_CLIENTS_PATH = "/api.cgi?path=statistics&method=get_conn_clients_info&timeout=20"
    }

    private val fallbackTrafficEndpoints = listOf(
        FORTEX_DATA_LIMIT_PATH,
        "/api/wlan/host-list",
        "/api/lan/HostInfo",
        "/goform/goform_get_cmd_process?isTest=false&cmd=station_list,lan_station_list"
    )

    private val knownGlobalEndpoints = listOf(
        "/api/monitoring/traffic-statistics",
        "/goform/goform_get_cmd_process?isTest=false&cmd=realtime_rx_bytes,realtime_tx_bytes,monthly_rx_bytes,monthly_tx_bytes"
    )

    data class FetchResult(
        val snapshot: ParsedModemSnapshot?,
        val onlineClients: List<PresenceSample>?,
        val rawBody: String,
        val endpointUsed: String,
        val wifiDisconnected: Boolean = false,
        val sessionExpired: Boolean = false,
        val autoRelogged: Boolean = false,
        val errorMessage: String? = null
    )

    fun fetchAll(cfg: GuardConfig, allowAutoRelogin: Boolean = true): FetchResult {
        if (appContext != null && !isWifiConnected()) {
            return FetchResult(
                snapshot = null,
                onlineClients = null,
                rawBody = "",
                endpointUsed = cfg.baseUrl,
                wifiDisconnected = true,
                errorMessage = "الواي فاي غير متصل — بانتظار عودة شبكة فورتكس."
            )
        }

        val baseCandidates = buildBaseCandidates(cfg.baseUrl)
        val cookieHeader = gatherAllCookies(baseCandidates, cfg.customEndpoint)

        val trafficUrls = mutableListOf<String>()
        if (cfg.customEndpoint.isNotBlank()) {
            val cleaned = stripCacheBuster(normalizeScheme(cfg.customEndpoint))
            if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
                trafficUrls.add(cleaned)
            } else {
                baseCandidates.forEach { b -> trafficUrls.add("$b/${cleaned.trimStart('/')}") }
            }
        }
        for (b in baseCandidates) {
            for (ep in fallbackTrafficEndpoints) {
                val full = "$b$ep"
                if (!trafficUrls.contains(full)) trafficUrls.add(full)
            }
        }

        var bestSnapshot: ParsedModemSnapshot? = null
        var bestRaw = ""
        var bestEndpoint = baseCandidates.first()
        var detectedSessionExpired = false
        var activeBase = baseCandidates.first()

        for (rawUrl in trafficUrls) {
            val urlWithTs = appendFreshTimestamp(rawUrl)
            val resp = tryGet(urlWithTs, cookieHeader, cfg) ?: continue
            val (code, finalUrl, body) = resp
            if (body.length < 5) continue

            if (bestRaw.isEmpty()) {
                bestRaw = body
                bestEndpoint = rawUrl
            }

            if (code == 401 || code == 403 || finalUrl.contains("login.html", true) || UniversalTrafficParser.isSessionExpiredResponse(body)) {
                detectedSessionExpired = true
                bestRaw = body
                bestEndpoint = rawUrl
                continue
            }

            val parsed = UniversalTrafficParser.parseTraffic(body, rawUrl)
            if (parsed.devices.isNotEmpty()) {
                bestSnapshot = parsed
                bestRaw = body
                bestEndpoint = rawUrl
                activeBase = extractOrigin(rawUrl) ?: activeBase
                detectedSessionExpired = false
                break
            }
        }

        // If session expired, attempt silent background auto-login once and retry immediately!
        if (bestSnapshot == null && detectedSessionExpired && allowAutoRelogin && appContext != null && cfg.autoLoginEnabled && cfg.password.isNotBlank()) {
            val relogged = HeadlessAutoLogin.tryBackgroundLogin(appContext, cfg)
            if (relogged) {
                val retry = fetchAll(cfg, allowAutoRelogin = false)
                if (retry.snapshot != null) {
                    return retry.copy(autoRelogged = true)
                }
            }
        }

        var onlineClients: List<PresenceSample>? = null
        val presenceUrl = appendFreshTimestamp("$activeBase$FORTEX_CONN_CLIENTS_PATH")
        tryGet(presenceUrl, cookieHeader, cfg)?.let { (code, finalUrl, body) ->
            if (code == 200 && !finalUrl.contains("login.html", true) && !UniversalTrafficParser.isSessionExpiredResponse(body)) {
                val presence = UniversalTrafficParser.parsePresence(body)
                if (presence.isNotEmpty() || body.trim().startsWith("{")) {
                    onlineClients = presence
                }
            }
        }

        if (bestSnapshot != null) {
            bestSnapshot = enrichWithGlobalStats(bestSnapshot, activeBase, cookieHeader, cfg)
            return FetchResult(
                snapshot = bestSnapshot,
                onlineClients = onlineClients,
                rawBody = bestRaw,
                endpointUsed = bestEndpoint,
                sessionExpired = false
            )
        }

        val errMsg = when {
            detectedSessionExpired -> "انتهت جلسة المودم! تأكد من كلمة المرور في الإعدادات أو افتح المتصفح الذكي."
            bestRaw.isNotEmpty() -> "تم الوصول للمودم لكن لم يتم التعرف على حقول الاستهلاك. افتح (سجل الدقة ← عرض الاستجابة الخام)."
            else -> "تعذر الوصول لمودم فورتكس (تأكد من الاتصال بشبكة الواي فاي الصحيحة)."
        }

        return FetchResult(
            snapshot = null,
            onlineClients = onlineClients,
            rawBody = bestRaw,
            endpointUsed = bestEndpoint,
            sessionExpired = detectedSessionExpired,
            errorMessage = errMsg
        )
    }

    private fun enrichWithGlobalStats(
        current: ParsedModemSnapshot,
        baseUrl: String,
        cookie: String,
        cfg: GuardConfig
    ): ParsedModemSnapshot {
        if (current.globalTotalBytes != null || current.globalRxBytes != null) return current
        for (ep in knownGlobalEndpoints) {
            val resp = tryGet("$baseUrl$ep", cookie, cfg) ?: continue
            val gParsed = UniversalTrafficParser.parseTraffic(resp.third, ep)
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

    private fun normalizeScheme(url: String): String {
        val t = url.trim()
        return when {
            t.startsWith("http://", ignoreCase = true) -> "http://" + t.substring(7)
            t.startsWith("https://", ignoreCase = true) -> "https://" + t.substring(8)
            else -> t
        }
    }

    private fun buildBaseCandidates(configuredBase: String): List<String> {
        val list = LinkedHashSet<String>()
        val clean = normalizeScheme(configuredBase).trimEnd('/')
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            list.add(clean)
        } else if (clean.isNotEmpty()) {
            list.add("http://$clean")
        }
        list.add("http://mobile.router")
        list.add("http://192.168.8.1")
        return list.toList()
    }

    private fun gatherAllCookies(bases: List<String>, customEndpoint: String): String {
        val cookieMap = LinkedHashMap<String, String>()
        val urls = mutableListOf<String>()
        val normCustom = normalizeScheme(customEndpoint)
        if (normCustom.startsWith("http://") || normCustom.startsWith("https://")) urls.add(normCustom)
        urls.addAll(bases)

        try {
            val cm = CookieManager.getInstance()
            for (u in urls) {
                val raw = cm.getCookie(u) ?: continue
                for (part in raw.split(";")) {
                    val trimmed = part.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq > 0) {
                        val k = trimmed.substring(0, eq).trim()
                        val v = trimmed.substring(eq + 1).trim()
                        if (k.isNotEmpty()) cookieMap[k] = v
                    }
                }
            }
        } catch (_: Exception) {
        }

        return cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun stripCacheBuster(url: String): String {
        return url.replace(Regex("([?&])_=\\d+(&?)")) { m ->
            val prefix = m.groupValues[1]
            val suffix = m.groupValues[2]
            if (prefix == "?" && suffix == "&") "?"
            else if (prefix == "&" && suffix == "&") "&"
            else ""
        }.trimEnd('?', '&')
    }

    private fun appendFreshTimestamp(url: String): String {
        val cleaned = stripCacheBuster(url)
        if (!cleaned.contains("api.cgi") && !cleaned.contains("goform")) return cleaned
        val sep = if (cleaned.contains("?")) "&" else "?"
        return "$cleaned${sep}_=${System.currentTimeMillis()}"
    }

    private fun extractOrigin(url: String): String? {
        val m = Regex("^(https?://[^/]+)").find(url)
        return m?.groupValues?.get(1)
    }

    private fun tryGet(url: String, cookie: String, cfg: GuardConfig): Triple<Int, String, String>? {
        return try {
            val origin = extractOrigin(url) ?: cfg.baseUrl
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .header("Referer", "$origin/")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Cache-Control", "no-cache")
                .apply {
                    if (cookie.isNotBlank()) header("Cookie", cookie)
                    if (cfg.username.isNotBlank() && cfg.password.isNotBlank()) {
                        val basic = Base64.encodeToString("${cfg.username}:${cfg.password}".toByteArray(), Base64.NO_WRAP)
                        header("Authorization", "Basic $basic")
                    }
                }
                .build()

            getHttpClient().newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                Triple(resp.code, resp.request.url.toString(), body)
            }
        } catch (_: Exception) {
            null
        }
    }
}
