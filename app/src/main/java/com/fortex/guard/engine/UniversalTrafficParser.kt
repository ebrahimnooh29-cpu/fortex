package com.fortex.guard.engine

import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.PresenceSample
import com.fortex.guard.data.RawDeviceSample
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * محلل مخصص ودقيق لمودمات فورتكس (mobile.router / 192.168.8.1):
 * - يفصل تماماً بين عمود/حقل "الحصة" (Quota/Limit) وعمود/حقل "الاستخدام الحالي" (Used/Current Usage).
 * - يقرأ جداول المتصفح المهيكلة (DOM JSON Table) بدقة عمود بعمود دون تأثر بالتفاف الأسطر.
 * - لا يمرر أبداً استجابات JSON عشوائية (مثل wifi_mac) إلى محلل النصوص.
 * - يستخرج قائمة المتصلين حالياً (get_conn_clients_info) كبيانات حضور فقط (Presence) دون تصفير العدادات.
 */
object UniversalTrafficParser {

    private val MAC_REGEX = Regex("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")
    private val IP_REGEX = Regex("\\b192\\.168\\.\\d{1,3}\\.\\d{1,3}\\b")
    private val UNIT_SIZE_REGEX = Regex("(\\d+(?:\\.\\d+)?)\\s*(TB|GB|MB|KB|Bytes|Byte|B)\\b", RegexOption.IGNORE_CASE)

    // Quota/Limit keys that must NEVER be read as usage
    private val QUOTA_KEYS_LOWER = setOf(
        "limit", "data_limit", "limit_data", "limit_bytes", "limit_size", "limit_val",
        "limit_num", "quota", "data_quota", "max_data", "max_bytes", "threshold",
        "cap", "allow_data", "user_limit", "limit_flow", "limit_flux", "max_flow"
    )

    // Usage keys (current actual consumption)
    private val TOTAL_USAGE_KEYS = listOf(
        "used_bytes", "cur_bytes", "current_bytes", "used_data", "use_data",
        "cur_data", "current_data", "data_used", "data_usage", "cur_usage",
        "current_usage", "used_size", "cur_size", "used_flow", "cur_flow",
        "used_flux", "cur_flux", "used", "usage", "flux", "consume",
        "total_bytes", "totalBytes", "total_traffic", "TotalTraffic", "traffic", "flow", "bytes"
    )

    private val RX_KEYS = listOf(
        "rx_bytes", "rxBytes", "download_bytes", "down_bytes", "recv_bytes",
        "Download", "download", "DownloadTraffic", "rx_flow", "rx"
    )

    private val TX_KEYS = listOf(
        "tx_bytes", "txBytes", "upload_bytes", "up_bytes", "send_bytes",
        "Upload", "upload", "UploadTraffic", "tx_flow", "tx"
    )

    private val CLIENT_MAC_KEYS = listOf(
        "mac", "mac_addr", "MacAddress", "macAddress", "MAC", "hwaddr",
        "dev_mac", "sta_mac", "client_mac", "user_mac"
    )

    private val CLIENT_IP_KEYS = listOf(
        "ip", "ip_addr", "IpAddress", "ipAddress", "IP", "dev_ip", "sta_ip", "client_ip"
    )

    private val CLIENT_HOST_KEYS = listOf(
        "hostname", "HostName", "host_name", "name", "dev_name", "device_name",
        "client_name", "user_name", "Alias", "alias"
    )

    fun isSessionExpiredResponse(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return true
        if (lower.contains("login.html") || lower.contains("not login") || lower.contains("no_login") ||
            lower.contains("unauthorized") || lower.contains("need_login") || lower.contains("session_timeout")
        ) return true
        if (lower.startsWith("{") && (lower.contains("\"result\":-1") || lower.contains("\"result\": -1") || lower.contains("\"result\":401"))) {
            return true
        }
        return false
    }

    /**
     * Parses structured table extracted from WebView DOM:
     * { "headers": ["اسم", "عنوان MAC", "الحصة", "status", "الاستخدام الحالي"], "rows": [[...], ...] }
     */
    fun parseStructuredDomTable(jsonStr: String, sourceLabel: String = "DOM"): ParsedModemSnapshot {
        val devices = mutableMapOf<String, RawDeviceSample>()
        try {
            val root = JSONObject(jsonStr)
            val headersArr = root.optJSONArray("headers") ?: JSONArray()
            val rowsArr = root.optJSONArray("rows") ?: JSONArray()

            var nameCol = -1
            var macCol = -1
            var quotaCol = -1
            var usageCol = -1

            for (i in 0 until headersArr.length()) {
                val h = headersArr.optString(i, "").trim().lowercase(Locale.US)
                if (h.contains("mac") || h.contains("ماك")) macCol = i
                else if (h.contains("الحصة") || h.contains("حصة") || h.contains("limit") || h.contains("quota")) quotaCol = i
                else if (h.contains("الاستخدام") || h.contains("استخدام") || h.contains("used") || h.contains("usage") || h.contains("current") || h.contains("الحالي")) usageCol = i
                else if (h.contains("اسم") || h.contains("name") || h.contains("host") || h.contains("جهاز")) nameCol = i
            }

            for (r in 0 until rowsArr.length()) {
                val row = rowsArr.optJSONArray(r) ?: continue
                if (row.length() < 2) continue

                val cells = (0 until row.length()).map { idx ->
                    row.optString(idx, "").trim()
                }

                // Locate MAC cell (strip spaces/newlines inside wrapped MAC like "44-C8-74- FD-36-CC")
                var detectedMacCol = macCol
                var mac = ""
                if (detectedMacCol in cells.indices) {
                    val compacted = cells[detectedMacCol].replace(Regex("\\s+"), "")
                    mac = MAC_REGEX.find(compacted)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
                }
                if (mac.isEmpty()) {
                    for (idx in cells.indices) {
                        val compacted = cells[idx].replace(Regex("\\s+"), "")
                        val m = MAC_REGEX.find(compacted)?.value
                        if (m != null) {
                            mac = m.uppercase(Locale.US).replace("-", ":")
                            detectedMacCol = idx
                            break
                        }
                    }
                }
                if (mac.isEmpty()) continue

                // Locate Usage cell (NEVER pick quotaCol!)
                var usageBytes: Long? = null
                if (usageCol in cells.indices && usageCol != quotaCol && usageCol != detectedMacCol) {
                    val compactedUsage = cells[usageCol].replace(Regex("\\s+"), "")
                    if (UNIT_SIZE_REGEX.containsMatchIn(compactedUsage)) {
                        usageBytes = parseHumanSizeToBytes(compactedUsage)
                    }
                }

                // Fallback: pick the LAST cell containing a data size unit (skipping quotaCol)
                if (usageBytes == null) {
                    for (idx in cells.indices.reversed()) {
                        if (idx == detectedMacCol || idx == quotaCol) continue
                        val compacted = cells[idx].replace(Regex("\\s+"), "")
                        if (UNIT_SIZE_REGEX.containsMatchIn(compacted)) {
                            usageBytes = parseHumanSizeToBytes(compacted)
                            break
                        }
                    }
                }

                if (usageBytes == null) continue

                // Locate Hostname cell
                var hostName = ""
                if (nameCol in cells.indices && nameCol != detectedMacCol && nameCol != usageCol && nameCol != quotaCol) {
                    hostName = cleanHostName(cells[nameCol])
                } else if (detectedMacCol > 0) {
                    hostName = cleanHostName(cells[0])
                }

                devices[mac] = RawDeviceSample(
                    key = mac,
                    mac = mac,
                    ip = "",
                    hostName = hostName,
                    rxBytes = 0L,
                    txBytes = 0L,
                    totalBytes = usageBytes,
                    hasTrafficData = true,
                    isApproximate = true,
                    isOnline = null
                )
            }
        } catch (_: Exception) {
        }

        return ParsedModemSnapshot(devices = devices.values.toList(), sourceLabel = sourceLabel)
    }

    /**
     * Parses connected clients presence list (e.g., get_conn_clients_info).
     * NEVER produces traffic numbers — strictly Online/IP/HostName metadata.
     */
    fun parsePresence(raw: String): List<PresenceSample> {
        val text = raw.trim()
        if (text.isEmpty() || (!text.startsWith("{") && !text.startsWith("["))) return emptyList()
        val out = mutableMapOf<String, PresenceSample>()
        try {
            if (text.startsWith("[")) {
                collectPresenceArray(JSONArray(text), out)
            } else {
                collectPresenceObject(JSONObject(text), out)
            }
        } catch (_: Exception) {
        }
        return out.values.toList()
    }

    private fun collectPresenceObject(obj: JSONObject, out: MutableMap<String, PresenceSample>) {
        // Ignore router self-info objects (e.g. {"result":0,"wifi_mac":"..."})
        if (obj.has("wifi_mac") || obj.has("bssid") || obj.has("wan_mac")) return

        val macRaw = readString(obj, CLIENT_MAC_KEYS).replace(Regex("\\s+"), "")
        val ipRaw = readString(obj, CLIENT_IP_KEYS)
        val hostRaw = cleanHostName(readString(obj, CLIENT_HOST_KEYS))

        val mac = MAC_REGEX.find(macRaw)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
        val ip = IP_REGEX.find(ipRaw)?.value ?: ""
        if (mac.isNotEmpty()) {
            out[mac] = PresenceSample(key = mac, mac = mac, ip = ip, hostName = hostRaw)
            return
        }

        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            when (val v = obj.opt(k)) {
                is JSONArray -> collectPresenceArray(v, out)
                is JSONObject -> collectPresenceObject(v, out)
            }
        }
    }

    private fun collectPresenceArray(arr: JSONArray, out: MutableMap<String, PresenceSample>) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            collectPresenceObject(item, out)
        }
    }

    /**
     * Parses traffic responses (JSON or XML). NEVER falls back to plain-text regex for JSON/XML payloads!
     */
    fun parseTraffic(raw: String, sourceLabel: String = "auto"): ParsedModemSnapshot {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedModemSnapshot(emptyList(), sourceLabel = sourceLabel)

        if (text.startsWith("{") || text.startsWith("[")) {
            return parseJsonTraffic(text, sourceLabel)
        }

        if (text.startsWith("<?xml") || text.contains("<Host>") || text.contains("<host>") || text.contains("<CurrentDownload>") || text.contains("<TotalDownload>")) {
            return parseXmlTraffic(text, sourceLabel)
        }

        return ParsedModemSnapshot(emptyList(), sourceLabel = sourceLabel)
    }

    fun parseHumanSizeToBytes(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val clean = value.trim().replace(",", "").replace(Regex("\\s+"), "")
        clean.toLongOrNull()?.let { return if (it >= 0L) it else 0L }

        val match = UNIT_SIZE_REGEX.find(clean) ?: return 0L
        val num = match.groupValues[1].toDoubleOrNull() ?: return 0L
        val unit = match.groupValues[2].uppercase(Locale.US)
        val multiplier = when (unit) {
            "TB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            "GB" -> 1024.0 * 1024.0 * 1024.0
            "MB" -> 1024.0 * 1024.0
            "KB" -> 1024.0
            else -> 1.0
        }
        return (num * multiplier).toLong().coerceAtLeast(0L)
    }

    private fun parseJsonTraffic(text: String, sourceLabel: String): ParsedModemSnapshot {
        val devices = mutableMapOf<String, RawDeviceSample>()
        var globalRx: Long? = null
        var globalTx: Long? = null
        var globalTotal: Long? = null

        try {
            if (text.startsWith("[")) {
                extractTrafficFromJsonArray(JSONArray(text), devices)
            } else {
                val root = JSONObject(text)
                globalRx = readLongOrHuman(root, listOf("CurrentDownload", "TotalDownload", "realtime_rx_bytes", "monthly_rx_bytes", "wan_rx"))?.first
                globalTx = readLongOrHuman(root, listOf("CurrentUpload", "TotalUpload", "realtime_tx_bytes", "monthly_tx_bytes", "wan_tx"))?.first
                globalTotal = readLongOrHuman(root, listOf("total_bytes", "TotalTraffic", "monthly_total"))?.first
                traverseJsonTraffic(root, devices)
            }
        } catch (_: Exception) {
        }

        return ParsedModemSnapshot(
            devices = devices.values.toList(),
            globalRxBytes = globalRx,
            globalTxBytes = globalTx,
            globalTotalBytes = globalTotal,
            sourceLabel = sourceLabel
        )
    }

    private fun traverseJsonTraffic(obj: JSONObject, out: MutableMap<String, RawDeviceSample>) {
        // Never treat router self-status objects as clients
        if (obj.has("wifi_mac") || obj.has("bssid") || obj.has("wan_mac")) return

        extractTrafficFromJsonObject(obj)?.let { dev ->
            out[dev.key] = dev
            return
        }

        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            when (v) {
                is JSONArray -> extractTrafficFromJsonArray(v, out)
                is JSONObject -> traverseJsonTraffic(v, out)
                is String -> {
                    val trimmed = v.trim()
                    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                        try {
                            if (trimmed.startsWith("[")) extractTrafficFromJsonArray(JSONArray(trimmed), out)
                            else traverseJsonTraffic(JSONObject(trimmed), out)
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun extractTrafficFromJsonArray(arr: JSONArray, out: MutableMap<String, RawDeviceSample>) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            extractTrafficFromJsonObject(item)?.let { dev ->
                out[dev.key] = dev
            }
        }
    }

    private fun extractTrafficFromJsonObject(obj: JSONObject): RawDeviceSample? {
        val macRaw = readString(obj, CLIENT_MAC_KEYS).replace(Regex("\\s+"), "")
        val ipRaw = readString(obj, CLIENT_IP_KEYS)
        val host = cleanHostName(readString(obj, CLIENT_HOST_KEYS))

        val validMac = MAC_REGEX.find(macRaw)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
        val validIp = IP_REGEX.find(ipRaw)?.value ?: ""
        if (validMac.isEmpty() && validIp.isEmpty()) return null

        // Check explicit usage keys first (never touching QUOTA_KEYS_LOWER!)
        val totalPair = readLongOrHuman(obj, TOTAL_USAGE_KEYS)
        val rxPair = readLongOrHuman(obj, RX_KEYS)
        val txPair = readLongOrHuman(obj, TX_KEYS)

        // Fallback dynamic key scan for vendor-specific names like "cur_use_bytes" or "used_val" (strictly excluding quota/limit keys)
        var dynTotalPair: Pair<Long, Boolean>? = null
        if (totalPair == null && rxPair == null && txPair == null) {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val kl = k.lowercase(Locale.US)
                if (QUOTA_KEYS_LOWER.any { kl.contains(it) }) continue
                if (kl.contains("used") || kl.contains("usage") || kl.contains("cur_") || kl.contains("current_") || kl.contains("flux") || kl.contains("flow") || kl.contains("traffic") || kl.contains("byte")) {
                    val parsed = parseJsonFieldValue(obj, k)
                    if (parsed != null) {
                        dynTotalPair = parsed
                        break
                    }
                }
            }
        }

        val finalTotalPair = totalPair ?: dynTotalPair
        // CRITICAL: If this JSON object has NO traffic fields at all (e.g. get_conn_clients_info), DO NOT return 0B!
        if (finalTotalPair == null && rxPair == null && txPair == null) {
            return null
        }

        val rx = rxPair?.first ?: 0L
        val tx = txPair?.first ?: 0L
        val total = finalTotalPair?.first ?: (rx + tx)
        val approx = finalTotalPair?.second ?: (rxPair?.second ?: false) || (txPair?.second ?: false)

        val key = validMac.ifEmpty { validIp }
        return RawDeviceSample(
            key = key,
            mac = validMac,
            ip = validIp,
            hostName = host,
            rxBytes = rx,
            txBytes = tx,
            totalBytes = if (total > 0L) total else (rx + tx),
            hasTrafficData = true,
            isApproximate = approx,
            isOnline = null
        )
    }

    private fun parseXmlTraffic(xml: String, sourceLabel: String): ParsedModemSnapshot {
        val devices = mutableMapOf<String, RawDeviceSample>()

        val globalRx = extractXmlTag(xml, "TotalDownload")?.let { parseHumanSizeToBytes(it) }
            ?: extractXmlTag(xml, "CurrentDownload")?.let { parseHumanSizeToBytes(it) }
        val globalTx = extractXmlTag(xml, "TotalUpload")?.let { parseHumanSizeToBytes(it) }
            ?: extractXmlTag(xml, "CurrentUpload")?.let { parseHumanSizeToBytes(it) }

        val hostBlocks = Regex("<Host>(.*?)</Host>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(xml)

        for (match in hostBlocks) {
            val block = match.groupValues[1]
            val macRaw = extractXmlTag(block, "MacAddress") ?: extractXmlTag(block, "MAC") ?: ""
            val ipRaw = extractXmlTag(block, "IpAddress") ?: extractXmlTag(block, "IP") ?: ""
            val hostName = cleanHostName(extractXmlTag(block, "HostName") ?: extractXmlTag(block, "ActualName") ?: "")

            val mac = MAC_REGEX.find(macRaw)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
            val ip = IP_REGEX.find(ipRaw)?.value ?: ""
            if (mac.isEmpty() && ip.isEmpty()) continue

            val rxStr = extractXmlTag(block, "Download") ?: extractXmlTag(block, "RxBytes") ?: extractXmlTag(block, "RecvBytes")
            val txStr = extractXmlTag(block, "Upload") ?: extractXmlTag(block, "TxBytes") ?: extractXmlTag(block, "SendBytes")
            val totalStr = extractXmlTag(block, "TotalTraffic") ?: extractXmlTag(block, "TotalBytes") ?: extractXmlTag(block, "Usage")

            if (rxStr == null && txStr == null && totalStr == null) continue

            val rx = parseHumanSizeToBytes(rxStr)
            val tx = parseHumanSizeToBytes(txStr)
            val total = parseHumanSizeToBytes(totalStr).let { if (it > 0L) it else rx + tx }
            val key = mac.ifEmpty { ip }

            devices[key] = RawDeviceSample(
                key = key,
                mac = mac,
                ip = ip,
                hostName = hostName,
                rxBytes = rx,
                txBytes = tx,
                totalBytes = total,
                hasTrafficData = true,
                isApproximate = false,
                isOnline = true
            )
        }

        return ParsedModemSnapshot(
            devices = devices.values.toList(),
            globalRxBytes = globalRx,
            globalTxBytes = globalTx,
            globalTotalBytes = if (globalRx != null && globalTx != null) globalRx + globalTx else null,
            sourceLabel = sourceLabel
        )
    }

    private fun cleanHostName(raw: String): String {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned == "متاح" || cleaned == "غير" || cleaned == "غير متاح" || cleaned.contains("{") || cleaned.contains("\"")) {
            return ""
        }
        return cleaned
    }

    private fun extractXmlTag(xml: String, tag: String): String? {
        val m = Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(xml)
        return m?.groupValues?.get(1)?.trim()
    }

    private fun readString(obj: JSONObject, keys: List<String>): String {
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val v = obj.optString(k, "").trim()
                if (v.isNotEmpty()) return v
            }
        }
        return ""
    }

    // Returns Pair(bytes, isApproximate)
    private fun readLongOrHuman(obj: JSONObject, keys: List<String>): Pair<Long, Boolean>? {
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val parsed = parseJsonFieldValue(obj, k)
                if (parsed != null) return parsed
            }
        }
        return null
    }

    private fun parseJsonFieldValue(obj: JSONObject, key: String): Pair<Long, Boolean>? {
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Number -> {
                val numVal = raw.toDouble()
                if (numVal < 0.0) return null
                // Check if companion unit key exists (e.g. "used_unit" or "unit")
                val unitKey = listOf("${key}_unit", "used_unit", "cur_unit", "unit").firstOrNull { obj.has(it) }
                val unitStr = if (unitKey != null) obj.optString(unitKey, "").trim() else ""
                if (unitStr.isNotEmpty() && UNIT_SIZE_REGEX.containsMatchIn("1$unitStr")) {
                    Pair(parseHumanSizeToBytes("$numVal$unitStr"), true)
                } else {
                    Pair(raw.toLong().coerceAtLeast(0L), false)
                }
            }
            is String -> {
                val s = raw.trim()
                if (s.isEmpty()) return null
                s.toLongOrNull()?.let { return Pair(it.coerceAtLeast(0L), false) }
                if (UNIT_SIZE_REGEX.containsMatchIn(s)) {
                    Pair(parseHumanSizeToBytes(s), true)
                } else {
                    null
                }
            }
            else -> null
        }
    }
}
