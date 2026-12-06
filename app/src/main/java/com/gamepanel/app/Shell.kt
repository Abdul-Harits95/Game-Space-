package com.gamepanel.app

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

enum class Mode { ROOT, SHIZUKU, NONE }

class ShellSession(private val proc: Process) {
    private val writer = proc.outputStream.bufferedWriter()
    private val reader = proc.inputStream.bufferedReader()

    @Volatile
    var dead = false
        private set

    init { run("exec 2>/dev/null") }

    @Synchronized
    fun run(cmd: String): String {
        if (dead) return ""
        return try {
            writer.write(cmd + "\necho __END__\n")
            writer.flush()
            val sb = StringBuilder()
            while (true) {
                val line = reader.readLine()
                if (line == null) { dead = true; break }
                if (line == "__END__") break
                sb.append(line).append('\n')
            }
            sb.toString()
        } catch (e: Exception) {
            dead = true
            ""
        }
    }

    fun close() {
        try { writer.write("exit\n"); writer.flush() } catch (e: Exception) {}
        try { proc.destroy() } catch (e: Exception) {}
    }
}

object ShellProvider {
    fun openRoot(): ShellSession? = try {
        val p = ProcessBuilder("su").redirectErrorStream(true).start()
        val s = ShellSession(p)
        if (s.run("id").contains("uid=0")) s else { s.close(); null }
    } catch (e: Exception) { null }

    fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    fun openShizuku(): ShellSession? = try {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        )
        m.isAccessible = true
        ShellSession(m.invoke(null, arrayOf("sh"), null, null) as Process)
    } catch (e: Throwable) { null }
}
