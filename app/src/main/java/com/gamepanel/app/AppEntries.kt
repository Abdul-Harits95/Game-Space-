package com.gamepanel.app

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable

class AppEntry(val pkg: String, val label: String, val icon: Drawable, val launch: Intent)

/** Mendeteksi otomatis semua aplikasi launcher yang terpasang (diurutkan menurut nama). */
object AppEntries {
    @Suppress("DEPRECATION")
    fun load(ctx: Context): List<AppEntry> = try {
        val pm = ctx.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launcherIntent, 0)
            .distinctBy { it.activityInfo.packageName }
            .filter { it.activityInfo.packageName != ctx.packageName }
            .mapNotNull { info ->
                val pkg = info.activityInfo.packageName
                val launch = pm.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
                AppEntry(pkg, info.loadLabel(pm).toString(), info.loadIcon(pm), launch)
            }
            .sortedBy { it.label.lowercase() }
    } catch (_: Exception) { emptyList() }
}
