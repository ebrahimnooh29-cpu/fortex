package com.fortex.guard.engine

import com.fortex.guard.data.ParsedModemSnapshot
import com.fortex.guard.data.RawDeviceSample
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object UniversalTrafficParser {

    private val MAC_REGEX = Regex("([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}")
    private val IP_REGEX = Regex("\\b192\\.168\\.\\d{1,3}\\.\\d{1,3}\\b")
    private val UNIT_SIZE_REGEX = Regex("(\\d+(?:\\.\\d+)?)\\s*(TB|GB|MB|KB|Bytes|Byte|B)\\b", RegexOption.IGNORE_CASE)

    fun parse(raw: String, sourceLabel: String = "auto"): ParsedModemSnapshot {
        val text = raw.trim()
        if (text.isEmpty()) return ParsedModemSnapshot(emptyList(), sourceLabel = sourceLabel)

        if (text.startsWith("{") || text.startsWith("[")) {
            val jsonRes = parseJson(text, sourceLabel)
            if (jsonRes.devices.isNotEmpty() || jsonRes.globalTotalBytes != null) {
                return jsonRes
            }
        }

        if (text.contains("<Host>") || text.contains("<host>") || text.contains("<CurrentDownload>") || text.contains("<TotalDownload>")) {
            val xmlRes = parseXml(text, sourceLabel)
            if (xmlRes.devices.isNotEmpty() || xmlRes.globalTotalBytes != null) {
                return xmlRes
            }
        }

        return parseHtmlOrText(text, sourceLabel)
    }

    fun parseHumanSizeToBytes(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val clean = value.trim().replace(",", "")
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

    private fun parseJson(text: String, sourceLabel: String): ParsedModemSnapshot {
        val devices = mutableMapOf<String, RawDeviceSample>()
        var globalRx: Long? = null
        var globalTx: Long? = null
        var globalTotal: Long? = null

        try {
            if (text.startsWith("[")) {
                extractDevicesFromJsonArray(JSONArray(text), devices)
            } else {
                val root = JSONObject(text)
                globalRx = readLongOrHuman(root, listOf("CurrentDownload", "TotalDownload", "realtime_rx_bytes", "monthly_rx_bytes", "rx_bytes", "wan_rx"))
                globalTx = readLongOrHuman(root, listOf("CurrentUpload", "TotalUpload", "realtime_tx_bytes", "monthly_tx_bytes", "tx_bytes", "wan_tx"))
                globalTotal = readLongOrHuman(root, listOf("total_bytes", "TotalTraffic", "monthly_total"))
                traverseJson(root, devices)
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

    private fun traverseJson(obj: JSONObject, out: MutableMap<String, RawDeviceSample>) {
        extractDeviceFromJsonObject(obj)?.let { dev ->
            out[dev.key] = dev
            return
        }

        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            when (v) {
                is JSONArray -> extractDevicesFromJsonArray(v, out)
                is JSONObject -> traverseJson(v, out)
                is String -> {
                    val trimmed = v.trim()
                    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                        try {
                            if (trimmed.startsWith("[")) extractDevicesFromJsonArray(JSONArray(trimmed), out)
                            else traverseJson(JSONObject(trimmed), out)
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun extractDevicesFromJsonArray(arr: JSONArray, out: MutableMap<String, RawDeviceSample>) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            extractDeviceFromJsonObject(item)?.let { dev ->
                out[dev.key] = dev
            }
        }
    }

    private fun extractDeviceFromJsonObject(obj: JSONObject): RawDeviceSample? {
        val mac = readString(obj, listOf("mac", "mac_addr", "MacAddress", "macAddress", "MAC", "hwaddr", "dev_mac", "sta_mac"))
            .uppercase(Locale.US).replace("-", ":")
        val ip = readString(obj, listOf("ip", "ip_addr", "IpAddress", "ipAddress", "IP", "dev_ip", "sta_ip"))
        val host = readString(obj, listOf("hostname", "HostName", "host_name", "name", "dev_name", "device_name", "Alias", "alias"))

        val validMac = MAC_REGEX.find(mac)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
        val validIp = IP_REGEX.find(ip)?.value ?: ""
        if (validMac.isEmpty() && validIp.isEmpty()) return null

        val rx = readLongOrHuman(obj, listOf("rx_bytes", "rxBytes", "download", "Download", "down_bytes", "recv_bytes", "rx", "down", "DownloadTraffic", "rx_flow")) ?: 0L
        val tx = readLongOrHuman(obj, listOf("tx_bytes", "txBytes", "upload", "Upload", "up_bytes", "send_bytes", "tx", "up", "UploadTraffic", "tx_flow")) ?: 0L
        val total = readLongOrHuman(obj, listOf("total_bytes", "totalBytes", "total", "Total", "traffic", "usage", "flow", "bytes", "data_usage")) ?: (rx + tx)

        val key = validMac.ifEmpty { validIp }
        return RawDeviceSample(
            key = key,
            mac = validMac,
            ip = validIp,
            hostName = host,
            rxBytes = rx,
            txBytes = tx,
            totalBytes = if (total > 0L) total else (rx + tx),
            isOnline = true
        )
    }

    private fun parseXml(xml: String, sourceLabel: String): ParsedModemSnapshot {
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
            val hostName = extractXmlTag(block, "HostName") ?: extractXmlTag(block, "ActualName") ?: ""

            val mac = MAC_REGEX.find(macRaw)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
            val ip = IP_REGEX.find(ipRaw)?.value ?: ""
            if (mac.isEmpty() && ip.isEmpty()) continue

            val rx = parseHumanSizeToBytes(
                extractXmlTag(block, "Download") ?: extractXmlTag(block, "RxBytes") ?: extractXmlTag(block, "RecvBytes")
            )
            val tx = parseHumanSizeToBytes(
                extractXmlTag(block, "Upload") ?: extractXmlTag(block, "TxBytes") ?: extractXmlTag(block, "SendBytes")
            )
            val total = parseHumanSizeToBytes(
                extractXmlTag(block, "TotalTraffic") ?: extractXmlTag(block, "TotalBytes") ?: extractXmlTag(block, "Usage")
            ).let { if (it > 0L) it else rx + tx }

            val key = mac.ifEmpty { ip }
            devices[key] = RawDeviceSample(
                key = key,
                mac = mac,
                ip = ip,
                hostName = hostName,
                rxBytes = rx,
                txBytes = tx,
                totalBytes = total,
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

    private fun parseHtmlOrText(text: String, sourceLabel: String): ParsedModemSnapshot {
        val devices = mutableMapOf<String, RawDeviceSample>()
        val chunks = text.split(Regex("</tr>|\\n", RegexOption.IGNORE_CASE))

        for (chunk in chunks) {
            val plain = chunk.replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").trim()
            if (plain.length < 10) continue

            val mac = MAC_REGEX.find(plain)?.value?.uppercase(Locale.US)?.replace("-", ":") ?: ""
            val ip = IP_REGEX.find(plain)?.value ?: ""
            if (mac.isEmpty() && ip.isEmpty()) continue

            val unitMatches = UNIT_SIZE_REGEX.findAll(plain)
                .map { parseHumanSizeToBytes(it.value) }
                .filter { it >= 0L }
                .toList()

            var rx = 0L
            var tx = 0L
            var total = 0L

            when {
                unitMatches.size >= 3 -> {
                    rx = unitMatches[0]
                    tx = unitMatches[1]
                    total = maxOf(unitMatches[2], rx + tx)
                }
                unitMatches.size == 2 -> {
                    rx = unitMatches[0]
                    tx = unitMatches[1]
                    total = rx + tx
                }
                unitMatches.size == 1 -> {
                    total = unitMatches[0]
                }
                else -> {
                    val stripped = plain
                        .replace(MAC_REGEX, " ")
                        .replace(IP_REGEX, " ")
                    val rawNums = Regex("\\b\\d{5,14}\\b").findAll(stripped)
                        .mapNotNull { it.value.toLongOrNull() }
                        .toList()
                    if (rawNums.size >= 2) {
                        rx = rawNums[0]
                        tx = rawNums[1]
                        total = rx + tx
                    } else if (rawNums.size == 1) {
                        total = rawNums[0]
                    }
                }
            }

            val hostCandidate = plain
                .replace(MAC_REGEX, " ")
                .replace(IP_REGEX, " ")
                .replace(UNIT_SIZE_REGEX, " ")
                .split(Regex("\\s+"))
                .firstOrNull { it.length in 2..28 && it.any { ch -> ch.isLetter() } } ?: ""

            val key = mac.ifEmpty { ip }
            devices[key] = RawDeviceSample(
                key = key,
                mac = mac,
                ip = ip,
                hostName = hostCandidate,
                rxBytes = rx,
                txBytes = tx,
                totalBytes = total,
                isOnline = true
            )
        }

        return ParsedModemSnapshot(devices = devices.values.toList(), sourceLabel = sourceLabel)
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

    private fun readLongOrHuman(obj: JSONObject, keys: List<String>): Long? {
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) {
                val raw = obj.opt(k)
                when (raw) {
                    is Number -> return raw.toLong().coerceAtLeast(0L)
                    is String -> {
                        val parsed = parseHumanSizeToBytes(raw)
                        if (parsed > 0L || raw.trim() == "0") return parsed
                    }
                }
            }
        }
        return null
    }
}
