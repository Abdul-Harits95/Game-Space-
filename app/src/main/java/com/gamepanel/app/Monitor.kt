package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

data class Metrics(val cpu: Int, val gpu: Int, val cpuTemp: Float, val battTemp: Float, val battPct: Int)

class Monitor(private val ctx: Context) {
    private var prevTotal = 0L
    private var prevIdle = 0L

    private val cmd = "head -n1 /proc/stat; echo '---'; " +
        "grep -H . /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage /sys/class/kgsl/kgsl-3d0/gpubusy; echo '---'; " +
        "grep -H . /sys/class/thermal/thermal_zone*/type /sys/class/thermal/thermal_zone*/temp"

    fun read(session: ShellSession?): Metrics {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bt = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val lvl = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val bp = if (lvl >= 0 && sc > 0) lvl * 100 / sc else -1
        if (session == null) return Metrics(-1, -1, Float.NaN, bt, bp)
        val parts = session.run(cmd).split("---")
        return Metrics(
            parseCpu(parts.getOrElse(0) { "" }),
            parseGpu(parts.getOrElse(1) { "" }),
            parseCpuTemp(parts.getOrElse(2) { "" }),
            bt, bp
        )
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
        var pct = -1
        var ratio = -1
        for (line in s.lines()) {
            val idx = line.indexOf(':')
            if (idx < 0) continue
            val name = line.substring(0, idx)
            val nums = Regex("\\d+").findAll(line.substring(idx + 1)).map { it.value.toLong() }.toList()
            if (name.endsWith("gpu_busy_percentage") && nums.isNotEmpty()) pct = nums[0].toInt()
            else if (name.endsWith("gpubusy") && nums.size >= 2 && nums[1] > 0) ratio = (nums[0] * 100 / nums[1]).toInt()
        }
        val v = if (pct >= 0) pct else ratio
        return if (v < 0) -1 else v.coerceIn(0, 100)
    }

    private fun norm(v: Float) = when {
        v > 1000f -> v / 1000f
        v > 200f -> v / 10f
        else -> v
    }

    private fun parseCpuTemp(s: String): Float {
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
        fun pick(key: String): Float? = types.filter { it.value.contains(key) }
            .mapNotNull { temps[it.key] }.filter { it in 1f..149f }.maxOrNull()
        return pick("cpu") ?: pick("soc") ?: pick("tsens") ?: Float.NaN
    }
}
