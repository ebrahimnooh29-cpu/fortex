package com.yasser.fortexguard.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import com.yasser.fortexguard.model.UnifiedDeviceReading
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.NetworkInterface
import java.util.Calendar

class HotspotDataSource(
    private val context: Context,
    private val db: GuardDatabase? = null
) {
    private var lastRootDiagLogAt = 0L

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /**
     * Checks reliably whether Wi-Fi Hotspot / USB / Bluetooth tethering is currently active.
     * Prevents counting or inflating usage when the hotspot is turned OFF.
     */
    fun isHotspotEnabled(allowRootCheck: Boolean = false): Boolean {
        // 1. Check WifiManager hidden AP state via reflection (WIFI_AP_STATE_ENABLED == 13)
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val stateMethod = wm.javaClass.getDeclaredMethod("getWifiApState")
            stateMethod.isAccessible = true
            val state = stateMethod.invoke(wm) as? Int
            if (state == 13 || state == 3) return true
        } catch (_: Exception) {
        }

        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val enabledMethod = wm.javaClass.getDeclaredMethod("isWifiApEnabled")
            enabledMethod.isAccessible = true
            if (enabledMethod.invoke(wm) == true) return true
        } catch (_: Exception) {
        }

        // 2. Check active tethering network interfaces
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                if (isTetheringInterfaceName(name) && iface.inetAddresses.hasMoreElements()) {
                    return true
                }
            }
        } catch (_: Exception) {
        }

        // 3. Optional Root fallback check for AP interface state
        if (allowRootCheck) {
            val out = runSuCommand("ip -o link show up 2>/dev/null")
            val hasAp = out.lines().any { line ->
                val parts = line.split(":")
                if (parts.size >= 2) isTetheringInterfaceName(parts[1].trim().lowercase()) else false
            }
            if (hasAp) return true
        }

        return false
    }

    fun fetchReadings(useRootPerDevice: Boolean = false): List<UnifiedDeviceReading> {
        if (!isHotspotEnabled(allowRootCheck = useRootPerDevice)) {
            return emptyList()
        }

        if (useRootPerDevice) {
            val rootReadings = readPerClientViaRoot()
            if (rootReadings.isNotEmpty()) return rootReadings
        }

        val totalTetherBytes = readTotalTetheringBytes()
        return listOf(
            UnifiedDeviceReading(
                deviceKey = "HOTSPOT_TOTAL",
                hostname = "نقطة البث (الإجمالي)",
                currentUsageBytes = totalTetherBytes,
                quotaBytes = 0L,
                isApproximate = false,
                baselineStartsAtZero = true
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun readTotalTetheringBytes(): Long {
        if (!hasUsageStatsPermission()) return 0L

        val statsManager = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val startOfMonth = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val now = System.currentTimeMillis()

        // Query TYPE_MOBILE first (primary source for Mobile Hotspot tethering)
        var mobileTether = queryUidTethering(statsManager, ConnectivityManager.TYPE_MOBILE, startOfMonth, now)
        if (mobileTether > 0L) {
            return mobileTether
        }

        // Fallback to TYPE_WIFI only if mobile tethering returned 0 (e.g. Wi-Fi repeater mode)
        return queryUidTethering(statsManager, ConnectivityManager.TYPE_WIFI, startOfMonth, now)
    }

    @Suppress("DEPRECATION")
    private fun queryUidTethering(
        statsManager: NetworkStatsManager,
        networkType: Int,
        startTime: Long,
        endTime: Long
    ): Long {
        var total = 0L
        try {
            val stats = statsManager.querySummary(networkType, null, startTime, endTime)
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                if (bucket.uid == NetworkStats.Bucket.UID_TETHERING) {
                    total += (bucket.rxBytes + bucket.txBytes)
                }
            }
            stats.close()
        } catch (_: Exception) {
        }
        return total
    }

    private fun readPerClientViaRoot(): List<UnifiedDeviceReading> {
        val script = """
            echo "===IFACES==="
            ip -o link show up 2>/dev/null
            echo "===NEIGH4==="
            ip -4 neigh show 2>/dev/null
            echo "===NEIGH6==="
            ip -6 neigh show 2>/dev/null
            echo "===ARP==="
            cat /proc/net/arp 2>/dev/null
            echo "===LEASES==="
            cat /data/misc/apexdata/com.android.tethering/misc/dhcp/dnsmasq.leases 2>/dev/null
            cat /data/misc/dhcp/dnsmasq.leases 2>/dev/null
        """.trimIndent()

        val rawInfo = runSuCommand(script)
        if (rawInfo.isBlank()) {
            logRootDiag("تعذر تنفيذ أمر su — تأكد من منح صلاحية Root لتطبيق FortexGuard في Magisk/KernelSU")
            return emptyList()
        }

        val sections = parseSections(rawInfo)
        val apInterfaces = mutableSetOf<String>()
        sections["IFACES"].orEmpty().lines().forEach { line ->
            val parts = line.split(":")
            if (parts.size >= 2) {
                val name = parts[1].trim().substringBefore("@").lowercase()
                if (isTetheringInterfaceName(name)) {
                    apInterfaces.add(name)
                }
            }
        }

        // Parse DHCP leases: <timestamp> <mac> <ip> <hostname> <clientid>
        val hostnamesByMac = mutableMapOf<String, String>()
        sections["LEASES"].orEmpty().lines().forEach { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size >= 4) {
                val mac = p[1].uppercase()
                val host = p[3]
                if (mac.length == 17 && host.isNotBlank() && host != "*") {
                    hostnamesByMac[mac] = host
                }
            }
        }

        // Map IPv4 -> MAC and IPv6 -> MAC only for hotspot interfaces (or fallback if AP is wlan0)
        val ipv4ToMac = linkedMapOf<String, String>()
        val ipv6ToMac = linkedMapOf<String, String>()
        val neigh4Regex = Regex("""^(\d+\.\d+\.\d+\.\d+)\s+dev\s+(\S+)\s+lladdr\s+([0-9a-fA-F:]{17})\s*(.*)$""")
        val neigh6Regex = Regex("""^([0-9a-fA-F:]+)\s+dev\s+(\S+)\s+lladdr\s+([0-9a-fA-F:]{17})\s*(.*)$""")

        fun matchesHotspotDev(dev: String): Boolean {
            val d = dev.lowercase()
            if (apInterfaces.isNotEmpty()) return apInterfaces.contains(d)
            return isTetheringInterfaceName(d) || d.startsWith("wlan")
        }

        sections["NEIGH4"].orEmpty().lines().forEach { line ->
            val m = neigh4Regex.find(line.trim()) ?: return@forEach
            val ip = m.groupValues[1]
            val dev = m.groupValues[2]
            val mac = m.groupValues[3].uppercase()
            val state = m.groupValues[4].uppercase()
            if (matchesHotspotDev(dev) && !state.contains("FAILED")) {
                ipv4ToMac[ip] = mac
            }
        }

        if (ipv4ToMac.isEmpty()) {
            // Fallback to /proc/net/arp
            sections["ARP"].orEmpty().lines().drop(1).forEach { line ->
                val p = line.trim().split(Regex("\\s+"))
                if (p.size >= 6) {
                    val ip = p[0]
                    val flags = p[2]
                    val mac = p[3].uppercase()
                    val dev = p[5]
                    if (flags != "0x0" && mac != "00:00:00:00:00:00" && matchesHotspotDev(dev)) {
                        ipv4ToMac[ip] = mac
                    }
                }
            }
        }

        sections["NEIGH6"].orEmpty().lines().forEach { line ->
            val m = neigh6Regex.find(line.trim()) ?: return@forEach
            val ip6 = m.groupValues[1]
            val dev = m.groupValues[2]
            val mac = m.groupValues[3].uppercase()
            val state = m.groupValues[4].uppercase()
            if (!ip6.startsWith("fe80", ignoreCase = true) && matchesHotspotDev(dev) && !state.contains("FAILED")) {
                ipv6ToMac[ip6] = mac
            }
        }

        if (ipv4ToMac.isEmpty() && ipv6ToMac.isEmpty()) {
            logRootDiag("نقطة البث نشطة لكن لا توجد أجهزة متصلة حالياً في جدول الجيران (واجهات: ${apInterfaces.joinToString()})")
            return emptyList()
        }

        // Build one batched iptables + ip6tables script using a non-destructive FORTEX_ACCT chain
        val acctScript = StringBuilder()
        acctScript.appendLine("IPT=\$(command -v iptables || echo /system/bin/iptables)")
        acctScript.appendLine("IPT6=\$(command -v ip6tables || echo /system/bin/ip6tables)")
        acctScript.appendLine("\$IPT -w -N FORTEX_ACCT 2>/dev/null || true")
        acctScript.appendLine("\$IPT -w -C FORWARD -j FORTEX_ACCT 2>/dev/null || \$IPT -w -I FORWARD 1 -j FORTEX_ACCT 2>/dev/null || true")
        acctScript.appendLine("RULES4=\$(\$IPT -w -S FORTEX_ACCT 2>/dev/null)")
        for (ip in ipv4ToMac.keys) {
            acctScript.appendLine("echo \"\$RULES4\" | grep -q \"-s $ip/32\" || \$IPT -w -A FORTEX_ACCT -s $ip 2>/dev/null || true")
            acctScript.appendLine("echo \"\$RULES4\" | grep -q \"-d $ip/32\" || \$IPT -w -A FORTEX_ACCT -d $ip 2>/dev/null || true")
        }
        acctScript.appendLine("echo \"===IPT4===\"")
        acctScript.appendLine("\$IPT -w -L FORTEX_ACCT -v -n -x 2>/dev/null")

        if (ipv6ToMac.isNotEmpty()) {
            acctScript.appendLine("\$IPT6 -w -N FORTEX_ACCT 2>/dev/null || true")
            acctScript.appendLine("\$IPT6 -w -C FORWARD -j FORTEX_ACCT 2>/dev/null || \$IPT6 -w -I FORWARD 1 -j FORTEX_ACCT 2>/dev/null || true")
            acctScript.appendLine("RULES6=\$(\$IPT6 -w -S FORTEX_ACCT 2>/dev/null)")
            for (ip6 in ipv6ToMac.keys) {
                acctScript.appendLine("echo \"\$RULES6\" | grep -q \"-s $ip6/128\" || \$IPT6 -w -A FORTEX_ACCT -s $ip6 2>/dev/null || true")
                acctScript.appendLine("echo \"\$RULES6\" | grep -q \"-d $ip6/128\" || \$IPT6 -w -A FORTEX_ACCT -d $ip6 2>/dev/null || true")
            }
            acctScript.appendLine("echo \"===IPT6===\"")
            acctScript.appendLine("\$IPT6 -w -L FORTEX_ACCT -v -n -x 2>/dev/null")
        }

        val counterOut = runSuCommand(acctScript.toString())
        val counterSections = parseSections(counterOut)

        val bytesByMac = linkedMapOf<String, Long>()
        val ipByMac = mutableMapOf<String, String>()
        ipv4ToMac.forEach { (ip, mac) ->
            bytesByMac.putIfAbsent(mac, 0L)
            ipByMac[mac] = ip
        }
        ipv6ToMac.forEach { (ip6, mac) ->
            bytesByMac.putIfAbsent(mac, 0L)
            ipByMac.putIfAbsent(mac, ip6)
        }

        // Parse iptables -L FORTEX_ACCT -v -n -x: pkts bytes target prot opt in out source destination
        counterSections["IPT4"].orEmpty().lines().forEach { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size >= 8) {
                val bytes = p[1].toLongOrNull() ?: return@forEach
                val src = p[p.size - 2]
                val dst = p[p.size - 1]
                ipv4ToMac[src]?.let { mac -> bytesByMac[mac] = (bytesByMac[mac] ?: 0L) + bytes }
                ipv4ToMac[dst]?.let { mac -> bytesByMac[mac] = (bytesByMac[mac] ?: 0L) + bytes }
            }
        }

        counterSections["IPT6"].orEmpty().lines().forEach { line ->
            val p = line.trim().split(Regex("\\s+"))
            if (p.size >= 7) {
                val bytes = p[1].toLongOrNull() ?: return@forEach
                val src = p[p.size - 2].substringBefore("/")
                val dst = p[p.size - 1].substringBefore("/")
                ipv6ToMac[src]?.let { mac -> bytesByMac[mac] = (bytesByMac[mac] ?: 0L) + bytes }
                ipv6ToMac[dst]?.let { mac -> bytesByMac[mac] = (bytesByMac[mac] ?: 0L) + bytes }
            }
        }

        return bytesByMac.map { (mac, totalBytes) ->
            val ipLabel = ipByMac[mac].orEmpty()
            val resolvedName = hostnamesByMac[mac] ?: if (ipLabel.isNotBlank()) "جهاز ($ipLabel)" else mac
            UnifiedDeviceReading(
                deviceKey = mac,
                hostname = resolvedName,
                currentUsageBytes = totalBytes,
                quotaBytes = 0L,
                isApproximate = false,
                baselineStartsAtZero = false
            )
        }
    }

    private fun isTetheringInterfaceName(name: String): Boolean {
        return name.startsWith("ap") ||
            name.startsWith("swlan") ||
            name.startsWith("softap") ||
            name.startsWith("rndis") ||
            name.startsWith("usb") ||
            name.startsWith("bt-pan") ||
            name == "wlan1" ||
            name == "wlan2"
    }

    private fun parseSections(raw: String): Map<String, String> {
        val result = mutableMapOf<String, StringBuilder>()
        var currentKey = "DEFAULT"
        result[currentKey] = StringBuilder()
        val headerRegex = Regex("""^===([A-Z0-9_]+)===$""")
        raw.lines().forEach { line ->
            val m = headerRegex.find(line.trim())
            if (m != null) {
                currentKey = m.groupValues[1]
                result.putIfAbsent(currentKey, StringBuilder())
            } else {
                result[currentKey]?.appendLine(line)
            }
        }
        return result.mapValues { it.value.toString() }
    }

    private fun logRootDiag(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastRootDiagLogAt >= 60_000L) {
            lastRootDiagLogAt = now
            db?.insertLog("HOTSPOT_ROOT", msg)
        }
    }

    private fun runSuCommand(cmd: String): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val output = BufferedReader(InputStreamReader(process.inputStream)).readText()
            process.waitFor()
            output
        } catch (_: Exception) {
            ""
        }
    }
}
