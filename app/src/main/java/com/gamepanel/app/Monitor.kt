package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock

data class Metrics(
    val cpu: Int, val gpu: Int, val cpuTemp: Float, val gpuTemp: Float,
    val battTemp: Float, val battPct: Int,
    val freqs: Map<Int, Int> = emptyMap(),   // indeks core -> MHz
    val cores: Int = 0,
    val plugged: Int = 0,                    // 0 = tidak dicolok, 1 = AC, 2 = USB, 4 = nirkabel
    val full: Boolean = false,
    val etaMin: Int = -1,                    // menit sampai penuh, -1 = tidak diketahui
    val netMbps: Float = -1f,                // throughput total (unduh + unggah), -1 = belum ada
    val rssi: Int = Int.MIN_VALUE,           // dBm Wi-Fi, MIN_VALUE = tidak terhubung
    val sigPct: Int = -1
)

class Monitor(private val ctx: Context) {
    private var prevTotal = 0L
    private var prevIdle = 0L
    private var prevRx = 0L
    private var prevTx = 0L
    private var prevNetT = 0L

    private val cmd = "head -n1 /proc/stat; echo '---'; " +
        "grep -H . /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/class/kgsl/kgsl-3d0/gpubusy " +
        "/sys/class/kgsl/kgsl-3d0/gpuclk /sys/class/kgsl/kgsl-3d0/max_gpuclk; echo '---'; " +
        "grep -H . /sys/class/thermal/thermal_zone*/type /sys/class/thermal/thermal_zone*/temp; echo '---'; " +
        "cat /sys/devices/system/cpu/present"

    // Perintah ringan khusus frekuensi: utamakan frekuensi aktual (cpuinfo_cur_freq),
    // kalau tidak terbaca (SELinux/Shizuku) pakai scaling_cur_freq.
    private val freqCmd = "d=/sys/devices/system/cpu/cpu[0-9]*/cpufreq; " +
        "o=$(grep -H . \$d/cpuinfo_cur_freq); " +
        "if [ -n \"\$o\" ]; then echo \"\$o\"; else grep -H . \$d/scaling_cur_freq; fi"

    fun read(session: ShellSession?): Metrics {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bt = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val lvl = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val bp = if (lvl >= 0 && sc > 0) lvl * 100 / sc else -1
        val plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val full = status == BatteryManager.BATTERY_STATUS_FULL
        var eta = -1
        if (plugged > 0 && !full && Build.VERSION.SDK_INT >= 28) {
            val ms = (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).computeChargeTimeRemaining()
            if (ms > 0) eta = (ms / 60_000L).toInt().coerceAtLeast(1)
        }
        val mbps = readNet()
        val (rssi, sig) = readWifi()

        if (session == null) {
            return Metrics(
                -1, -1, Float.NaN, Float.NaN, bt, bp,
                cores = Runtime.getRuntime().availableProcessors(),
                plugged = plugged, full = full, etaMin = eta, netMbps = mbps, rssi = rssi, sigPct = sig
            )
        }
        val parts = session.run(cmd).split("---")
        val (ct, gt) = parseTemps(parts.getOrElse(2) { "" })
        val present = Regex("\\d+").findAll(parts.getOrElse(3) { "" }).mapNotNull { it.value.toIntOrNull() }.maxOrNull()
        val cores = if (present != null) present + 1 else Runtime.getRuntime().availableProcessors()
        return Metrics(
            parseCpu(parts.getOrElse(0) { "" }),
            parseGpu(parts.getOrElse(1) { "" }),
            ct, gt, bt, bp,
            cores = cores,
            plugged = plugged, full = full, etaMin = eta, netMbps = mbps, rssi = rssi, sigPct = sig
        )
    }

    // Throughput jaringan (Wi-Fi + data seluler) dari selisih TrafficStats antar pembacaan.
    private fun readNet(): Float {
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val now = SystemClock.elapsedRealtime()
        if (rx < 0 || tx < 0) return -1f
        var mbps = -1f
        if (prevNetT > 0 && now > prevNetT && rx >= prevRx && tx >= prevTx) {
            val bits = ((rx - prevRx) + (tx - prevTx)) * 8.0
            mbps = (bits / ((now - prevNetT) / 1000.0) / 1_000_000.0).toFloat()
        }
        prevRx = rx; prevTx = tx; prevNetT = now
        return mbps
    }

    @Suppress("DEPRECATION")
    private fun readWifi(): Pair<Int, Int> = try {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val info = wm.connectionInfo
        val r = info?.rssi ?: -127
        if (info == null || info.networkId == -1 || r <= -127 || r >= 0) Pair(Int.MIN_VALUE, -1)
        else Pair(r, ((r + 100) * 2).coerceIn(0, 100))
    } catch (e: Exception) { Pair(Int.MIN_VALUE, -1) }

    /** Dipanggil dari loop cepat (~400 ms), terpisah dari read() yang jalan tiap 1 detik. */
    fun readFreqs(session: ShellSession?): Map<Int, Int> =
        if (session == null) emptyMap() else parseFreqs(session.run(freqCmd))

    private fun parseFreqs(s: String): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        val re = Regex("cpu(\\d+)/cpufreq/(?:cpuinfo|scaling)_cur_freq:(\\d+)")
        for (line in s.lines()) {
            val m = re.find(line) ?: continue
            val idx = m.groupValues[1].toIntOrNull() ?: continue
            val khz = m.groupValues[2].toLongOrNull() ?: continue
            out[idx] = (khz / 1000).toInt()
        }
        return out
    }

    private fun parseCpu(s: String): Int {
        val n = s.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (n.size < 5) return -1
        val total = n.take(8).sum()
        val idle = n[3] + n[4]
        val first = prevTotal == 0L
        val dT = total - prevTotal
        val dI = idle - prevIdle
        prevTotal = total
        prevIdle = idle
        if (first || dT <= 0) return 0
        return ((dT - dI) * 100 / dT).toInt().coerceIn(0, 100)
    }

    private fun parseGpu(s: String): Int {
        var pct = -1L
        var ratio = -1L
        var clk = 0L
        var maxClk = 0L
        for (line in s.lines()) {
            val idx = line.indexOf(':')
            if (idx < 0) continue
            val name = line.substring(0, idx)
            val nums = Regex("\\d+").findAll(line.substring(idx + 1)).map { it.value.toLong() }.toList()
            if (nums.isEmpty()) continue
            when {
                name.endsWith("gpu_busy_percentage") -> pct = nums[0]
                name.endsWith("gpubusy") -> if (nums.size >= 2 && nums[1] > 0) ratio = nums[0] * 100 / nums[1]
                name.endsWith("max_gpuclk") -> maxClk = nums[0]
                name.endsWith("gpuclk") -> clk = nums[0]
            }
        }
        var busy = if (pct >= 0) pct else ratio
        if (busy < 0) return -1
        if (clk > 0 && maxClk > 0 && clk < maxClk) busy = busy * clk / maxClk
        return busy.toInt().coerceIn(0, 100)
    }

    private fun norm(v: Float) = when {
        v > 1000f -> v / 1000f
        v > 200f -> v / 10f
        else -> v
    }

    private fun parseTemps(s: String): Pair<Float, Float> {
        val types = HashMap<String, String>()
        val temps = HashMap<String, Float>()
        val re = Regex("thermal_zone(\\d+)/(type|temp):(.*)")
        for (line in s.lines()) {
            val m = re.find(line) ?: continue
            val id = m.groupValues[1]
            val v = m.groupValues[3].trim()
            if (m.groupValues[2] == "type") types[id] = v.lowercase()
            else v.toFloatOrNull()?.let { temps[id] = norm(it) }
        }
        fun pick(vararg keys: String): Float? {
            for (k in keys) {
                val r = types.filter { it.value.contains(k) }
                    .mapNotNull { temps[it.key] }.filter { it in 1f..149f }.maxOrNull()
                if (r != null) return r
            }
            return null
        }
        val cpu = pick("cpu", "soc", "tsens") ?: Float.NaN
        val gpu = pick("gpu") ?: Float.NaN
        return Pair(cpu, gpu)
    }
}
