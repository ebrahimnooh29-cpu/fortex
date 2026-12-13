package com.yasser.fortexguard.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import com.yasser.fortexguard.model.UnifiedDeviceReading
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Calendar

class HotspotDataSource(private val context: Context) {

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

    fun fetchReadings(useRootPerDevice: Boolean = false): List<UnifiedDeviceReading> {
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
                isApproximate = false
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

        var totalBytes = 0L
        val networkTypes = listOf(
            ConnectivityManager.TYPE_MOBILE,
            ConnectivityManager.TYPE_WIFI
        )

        for (netType in networkTypes) {
            try {
                val stats = statsManager.querySummary(netType, null, startOfMonth, now)
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    if (bucket.uid == NetworkStats.Bucket.UID_TETHERING) {
                        totalBytes += (bucket.rxBytes + bucket.txBytes)
                    }
                }
                stats.close()
            } catch (_: Exception) {
            }
        }
        return totalBytes
    }

    private fun readPerClientViaRoot(): List<UnifiedDeviceReading> {
        val clients = mutableMapOf<String, String>()
        try {
            val neighOutput = runSuCommand("ip neigh show")
            val regex = Regex("""^(\d+\.\d+\.\d+\.\d+)\s+dev\s+\S+\s+lladdr\s+([0-9a-fA-F:]{17})""")
            neighOutput.lines().forEach { line ->
                val match = regex.find(line.trim())
                if (match != null && !line.contains("FAILED")) {
                    val ip = match.groupValues[1]
                    val mac = match.groupValues[2].uppercase()
                    clients[ip] = mac
                }
            }
            if (clients.isEmpty()) return emptyList()

            val existingRules = runSuCommand("iptables -S FORWARD")
            for (ip in clients.keys) {
                if (!existingRules.contains("-s $ip/32")) {
                    runSuCommand("iptables -I FORWARD 1 -s $ip -j RETURN")
                }
                if (!existingRules.contains("-d $ip/32")) {
                    runSuCommand("iptables -I FORWARD 1 -d $ip -j RETURN")
                }
            }

            val counters = runSuCommand("iptables -L FORWARD -v -n -x")
            val usageByIp = mutableMapOf<String, Long>()
            counters.lines().forEach { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 9) {
                    val bytes = parts[1].toLongOrNull() ?: return@forEach
                    val src = parts[7]
                    val dst = parts[8]
                    if (clients.containsKey(src)) {
                        usageByIp[src] = (usageByIp[src] ?: 0L) + bytes
                    }
                    if (clients.containsKey(dst)) {
                        usageByIp[dst] = (usageByIp[dst] ?: 0L) + bytes
                    }
                }
            }

            return clients.map { (ip, mac) ->
                UnifiedDeviceReading(
                    deviceKey = mac,
                    hostname = "جهاز ($ip)",
                    currentUsageBytes = usageByIp[ip] ?: 0L
                )
            }
        } catch (_: Exception) {
            return emptyList()
        }
    }

    private fun runSuCommand(cmd: String): String {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val output = BufferedReader(InputStreamReader(process.inputStream)).readText()
        process.waitFor()
        return output
    }
}
