package com.fahad.offlineagent.data

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Environment
import android.os.Process
import android.os.StatFs
import java.io.File

/**
 * Live resource numbers for the settings screen: how much RAM this process is
 * holding, how much disk the app's data uses, and what's left on the device.
 */
data class AppStats(
    val appRamMb: Long = 0,
    val deviceRamTotalMb: Long = 0,
    val deviceRamAvailableMb: Long = 0,
    val appDataMb: Long = 0,
    val modelMb: Long = 0,
    val deviceFreeMb: Long = 0,
)

object DeviceStats {

    fun read(context: Context): AppStats {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        val memInfo = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val appPssKb = runCatching {
            am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss ?: 0
        }.getOrDefault(0)

        val stat = StatFs(Environment.getDataDirectory().path)
        val store = ModelStore(context)

        return AppStats(
            appRamMb = appPssKb / 1024L,
            deviceRamTotalMb = memInfo.totalMem / (1024 * 1024),
            deviceRamAvailableMb = memInfo.availMem / (1024 * 1024),
            appDataMb = dirSize(File(context.applicationInfo.dataDir)) / (1024 * 1024),
            modelMb = ModelFormat.entries.sumOf { store.modelSizeBytes(it) } / (1024 * 1024),
            deviceFreeMb = stat.availableBytes / (1024 * 1024),
        )
    }

    /** Iterative walk: avoids recursion depth surprises and skips unreadable paths. */
    private fun dirSize(root: File): Long {
        if (!root.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (f in children) {
                if (f.isDirectory) stack.addLast(f) else total += f.length()
            }
        }
        return total
    }

    fun humanMb(mb: Long): String = when {
        mb >= 1024 -> "%.1f GB".format(mb / 1024.0)
        else -> "$mb MB"
    }
}
