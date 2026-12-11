package com.rifan.appcontrol

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AppEntry(
    val label: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val lastUpdateTime: Long,
    val uid: Int,
    val apkSizeBytes: Long,
    val isSplitApk: Boolean,
    val isSystem: Boolean,
    val isEnabled: Boolean,
    val isFavorite: Boolean,
    val isNetworkBlocked: Boolean,
    val icon: Drawable?
) {
    fun formattedSize(): String {
        val mb = apkSizeBytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            val kb = apkSizeBytes / 1024.0
            String.format(Locale.US, "%.0f KB", kb)
        }
    }

    fun formattedUpdatedDate(): String {
        if (lastUpdateTime <= 0L) return "-"
        val sdf = SimpleDateFormat("yyyy.MM.dd", Locale.US)
        return "Updated ${sdf.format(Date(lastUpdateTime))}"
    }
}

class AppRepository(
    private val context: Context,
    val adb: AdbClient
) {
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences("appcontrol_prefs", Context.MODE_PRIVATE)

    fun getFavoritePackages(): Set<String> {
        return prefs.getStringSet("favorites", emptySet()) ?: emptySet()
    }

    fun toggleFavorite(packageName: String): Boolean {
        val set = getFavoritePackages().toMutableSet()
        val nowFav = if (set.contains(packageName)) {
            set.remove(packageName)
            false
        } else {
            set.add(packageName)
            true
        }
        prefs.edit().putStringSet("favorites", set).apply()
        return nowFav
    }

    suspend fun fetchNetworkBlockedUids(): Set<Int> {
        if (!adb.isConnected) return emptySet()
        val res = adb.shell("cmd netpolicy list restrict-background-blacklist")
        val text = res.getOrNull() ?: return emptySet()
        return "\\d+".toRegex().findAll(text).mapNotNull { it.value.toIntOrNull() }.toSet()
    }

    suspend fun loadApps(includeSystem: Boolean): List<AppEntry> {
        val favorites = getFavoritePackages()
        val blockedUids = fetchNetworkBlockedUids()
        val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        val installed = pm.getInstalledApplications(flags)

        return installed.mapNotNull { info ->
            if (info.packageName == context.packageName) return@mapNotNull null
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (!includeSystem && isSystem) return@mapNotNull null

            val pkgInfo = try {
                pm.getPackageInfo(info.packageName, 0)
            } catch (_: Exception) {
                null
            }
            val verCode = if (pkgInfo != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode else {
                    @Suppress("DEPRECATION")
                    pkgInfo.versionCode.toLong()
                }
            } else 0L

            val splitCount = (info.splitPublicSourceDirs ?: info.splitSourceDirs)?.size ?: 0

            AppEntry(
                label = try { info.loadLabel(pm).toString() } catch (_: Exception) { info.packageName },
                packageName = info.packageName,
                versionName = pkgInfo?.versionName ?: "1.0",
                versionCode = verCode,
                lastUpdateTime = pkgInfo?.lastUpdateTime ?: 0L,
                uid = info.uid,
                apkSizeBytes = ApkBackupManager.calculateTotalApkBytes(info),
                isSplitApk = splitCount > 0,
                isSystem = isSystem,
                isEnabled = info.enabled,
                isFavorite = favorites.contains(info.packageName),
                isNetworkBlocked = blockedUids.contains(info.uid),
                icon = try { info.loadIcon(pm) } catch (_: Exception) { null }
            )
        }
    }

    suspend fun enableApp(pkg: String): Result<String> {
        return adb.shell("pm enable $pkg").map { out ->
            if (out.contains("Exception", ignoreCase = true) || out.contains("Error", ignoreCase = true)) {
                throw RuntimeException(out)
            }
            out.ifBlank { "Enabled $pkg" }
        }
    }

    suspend fun disableApp(pkg: String): Result<String> {
        return adb.shell("pm disable-user --user 0 $pkg").map { out ->
            if (out.contains("SecurityException", ignoreCase = true) || out.contains("Exception", ignoreCase = true)) {
                throw RuntimeException("Sistem menolak disable (HyperOS/OEM kadang memblokir disable untuk paket tertentu; gunakan Uninstall).\n$out")
            }
            out.ifBlank { "Disabled $pkg" }
        }
    }

    suspend fun uninstallApp(pkg: String): Result<String> {
        return adb.shell("pm uninstall --user 0 $pkg").map { out ->
            if (!out.contains("Success", ignoreCase = true) && out.isNotBlank()) {
                throw RuntimeException(out)
            }
            "Uninstalled $pkg"
        }
    }

    suspend fun reinstallExisting(pkg: String): Result<String> {
        return adb.shell("cmd package install-existing $pkg").map { out ->
            if (out.contains("not installed", ignoreCase = true) || out.contains("Exception", ignoreCase = true)) {
                throw RuntimeException(out)
            }
            out.ifBlank { "Restored $pkg" }
        }
    }

    suspend fun setNetworkBlocked(pkg: String, uid: Int, block: Boolean): Result<String> {
        val netCmd = if (block) {
            "cmd netpolicy add restrict-background-blacklist $uid"
        } else {
            "cmd netpolicy remove restrict-background-blacklist $uid"
        }
        val bgOp = if (block) "ignore" else "allow"
        return adb.shell("$netCmd && appops set $pkg RUN_ANY_IN_BACKGROUND $bgOp").map {
            if (block) "Data latar belakang diblokir ($pkg)" else "Akses jaringan dipulihkan ($pkg)"
        }
    }

    suspend fun forceStop(pkg: String): Result<String> {
        return adb.shell("am force-stop $pkg").map { "Force stopped $pkg" }
    }
}
