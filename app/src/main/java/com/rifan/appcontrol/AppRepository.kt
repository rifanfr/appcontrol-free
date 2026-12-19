package com.rifan.appcontrol

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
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
    val safetyLevel: SafetyLevel,
    val isEnabled: Boolean,
    val isSuspended: Boolean,
    val isDeepStandby: Boolean,
    val isFavorite: Boolean,
    val isNetworkBlocked: Boolean,
    val icon: Drawable?
) {
    val isFrozen: Boolean
        get() = !isEnabled || isSuspended || isDeepStandby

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

data class DeletedAppRecord(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val deletedAtMs: Long
) {
    fun formattedDate(): String {
        val sdf = SimpleDateFormat("dd/MM HH:mm", Locale.US)
        return sdf.format(Date(deletedAtMs))
    }
}

class AppRepository(
    private val context: Context,
    val adb: AdbClient
) {
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences("appcontrol_prefs", Context.MODE_PRIVATE)

    fun getLanguage(): AppLang {
        return AppLang.fromCode(prefs.getString("app_lang", "ID"))
    }

    fun setLanguage(lang: AppLang) {
        prefs.edit().putString("app_lang", lang.code).apply()
    }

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

    private fun getDeepStandbyPackages(): Set<String> {
        return prefs.getStringSet("deep_standby_pkgs", emptySet()) ?: emptySet()
    }

    private fun addDeepStandby(packageName: String) {
        val set = getDeepStandbyPackages().toMutableSet()
        set.add(packageName)
        prefs.edit().putStringSet("deep_standby_pkgs", set).apply()
    }

    private fun removeDeepStandby(packageName: String) {
        val set = getDeepStandbyPackages().toMutableSet()
        if (set.remove(packageName)) {
            prefs.edit().putStringSet("deep_standby_pkgs", set).apply()
        }
    }

    fun getRecycleBin(): List<DeletedAppRecord> {
        val raw = prefs.getString("recycle_bin_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<DeletedAppRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    DeletedAppRecord(
                        packageName = obj.optString("pkg", ""),
                        label = obj.optString("label", ""),
                        isSystem = obj.optBoolean("sys", false),
                        deletedAtMs = obj.optLong("ts", 0L)
                    )
                )
            }
            list.filter { it.packageName.isNotBlank() }.sortedByDescending { it.deletedAtMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRecycleBin(items: List<DeletedAppRecord>) {
        val arr = JSONArray()
        items.take(150).forEach { rec ->
            val obj = JSONObject()
            obj.put("pkg", rec.packageName)
            obj.put("label", rec.label)
            obj.put("sys", rec.isSystem)
            obj.put("ts", rec.deletedAtMs)
            arr.put(obj)
        }
        prefs.edit().putString("recycle_bin_json", arr.toString()).apply()
    }

    fun recordDeletedApp(app: AppEntry) {
        val current = getRecycleBin().filterNot { it.packageName == app.packageName }.toMutableList()
        current.add(
            0,
            DeletedAppRecord(
                packageName = app.packageName,
                label = app.label,
                isSystem = app.isSystem,
                deletedAtMs = System.currentTimeMillis()
            )
        )
        saveRecycleBin(current)
    }

    fun removeFromRecycleBin(packageName: String) {
        val current = getRecycleBin().filterNot { it.packageName == packageName }
        saveRecycleBin(current)
    }

    fun clearRecycleBin() {
        prefs.edit().remove("recycle_bin_json").apply()
    }

    suspend fun fetchNetworkBlockedUids(): Set<Int> {
        if (!adb.isConnected) return emptySet()
        val res = adb.shell("cmd netpolicy list restrict-background-blacklist")
        val text = res.getOrNull() ?: return emptySet()
        return "\\d+".toRegex().findAll(text).mapNotNull { it.value.toIntOrNull() }.toSet()
    }

    suspend fun loadApps(includeSystem: Boolean): List<AppEntry> {
        val favorites = getFavoritePackages()
        val standbyPkgs = getDeepStandbyPackages()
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
            val safety = PackageSafety.classify(info.packageName, isSystem)
            val isSuspended = (info.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            val isStandby = standbyPkgs.contains(info.packageName)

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
                safetyLevel = safety,
                isEnabled = info.enabled,
                isSuspended = isSuspended,
                isDeepStandby = isStandby,
                isFavorite = favorites.contains(info.packageName),
                isNetworkBlocked = blockedUids.contains(info.uid),
                icon = try { info.loadIcon(pm) } catch (_: Exception) { null }
            )
        }
    }

    private fun hasAdbError(out: String): Boolean {
        return out.contains("SecurityException", ignoreCase = true) ||
            out.contains("Exception", ignoreCase = true) ||
            out.contains("Error", ignoreCase = true) ||
            out.contains("Failure", ignoreCase = true) ||
            out.contains("Unknown command", ignoreCase = true) ||
            out.contains("cannot change", ignoreCase = true)
    }

    suspend fun enableApp(app: AppEntry): Result<String> {
        val pkg = app.packageName
        if (!app.isEnabled) {
            val res = adb.shell("pm enable $pkg")
            if (res.isFailure) return res
            val out = res.getOrNull().orEmpty()
            if (hasAdbError(out)) {
                return Result.failure(RuntimeException(out))
            }
        }
        if (app.isSuspended) {
            val unRes = adb.shell("pm unsuspend --user 0 $pkg")
            if (unRes.isFailure) return unRes
            val out = unRes.getOrNull().orEmpty()
            if (hasAdbError(out)) {
                return Result.failure(RuntimeException(out))
            }
        }
        if (app.isSuspended || app.isDeepStandby) {
            val restoreCmd = buildString {
                append("am set-inactive $pkg false; ")
                append("appops set $pkg RUN_ANY_IN_BACKGROUND allow; ")
                append("appops set $pkg RUN_IN_BACKGROUND allow")
                if (app.isDeepStandby) {
                    append("; cmd netpolicy remove restrict-background-blacklist ${app.uid}")
                }
            }
            adb.shell(restoreCmd)
            removeDeepStandby(pkg)
        }
        return Result.success("Aktif kembali: ${app.label}")
    }

    suspend fun disableApp(app: AppEntry): Result<String> {
        val pkg = app.packageName
        // Tier 1: Standard pm disable-user --user 0
        val disableRes = adb.shell("pm disable-user --user 0 $pkg")
        if (disableRes.isFailure) return disableRes
        val out = disableRes.getOrNull().orEmpty()
        if (!hasAdbError(out)) {
            adb.shell("am force-stop $pkg")
            removeDeepStandby(pkg)
            return Result.success("Beku (Disable): ${app.label}")
        }

        // Tier 2: HyperOS/OEM blocked disable-user -> Auto-fallback to pm suspend + force-stop
        val suspendRes = adb.shell("pm suspend --user 0 $pkg")
        val suspendOut = suspendRes.getOrNull().orEmpty()
        val suspendOk = suspendRes.isSuccess &&
            !hasAdbError(suspendOut) &&
            (suspendOut.contains("true", ignoreCase = true) || suspendOut.isBlank())

        if (suspendOk) {
            adb.shell("am force-stop $pkg; am set-inactive $pkg true; appops set $pkg RUN_ANY_IN_BACKGROUND ignore")
            removeDeepStandby(pkg)
            return Result.success("Bypass HyperOS (Suspend): ${app.label} dibekukan!")
        }

        // Tier 3: Both disable & suspend blocked -> Brevent-style Deep Standby (Force-Stop + Inactive + AppOps + NetPolicy)
        val standbyCmd = "am force-stop $pkg; am set-inactive $pkg true; appops set $pkg RUN_ANY_IN_BACKGROUND ignore; appops set $pkg RUN_IN_BACKGROUND ignore; cmd netpolicy add restrict-background-blacklist ${app.uid}"
        val standbyRes = adb.shell(standbyCmd)
        if (standbyRes.isFailure) return standbyRes
        addDeepStandby(pkg)
        return Result.success("Bypass HyperOS (Standby Brevent): ${app.label} dibekukan!")
    }

    suspend fun uninstallApp(app: AppEntry, keepData: Boolean = false): Result<String> {
        if (PackageSafety.isUninstallLocked(app.packageName, app.isSystem)) {
            return Result.failure(IllegalStateException("Anti-Bootloop Lock: ${app.packageName}"))
        }
        val cmd = if (keepData) {
            "pm uninstall -k --user 0 ${app.packageName}"
        } else {
            "pm uninstall --user 0 ${app.packageName}"
        }
        return adb.shell(cmd).mapCatching { out ->
            if (!out.contains("Success", ignoreCase = true) && out.isNotBlank()) {
                throw RuntimeException(out)
            }
            removeDeepStandby(app.packageName)
            recordDeletedApp(app)
            "Uninstalled ${app.packageName}"
        }
    }

    suspend fun reinstallExisting(pkg: String): Result<String> {
        return adb.shell("cmd package install-existing $pkg").mapCatching { out ->
            if (out.contains("not installed", ignoreCase = true) ||
                out.contains("doesn't exist", ignoreCase = true) ||
                hasAdbError(out)
            ) {
                throw RuntimeException(out)
            }
            removeFromRecycleBin(pkg)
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
        return adb.shell("$netCmd; appops set $pkg RUN_ANY_IN_BACKGROUND $bgOp").mapCatching {
            if (block) "Blocked background data ($pkg)" else "Unblocked network ($pkg)"
        }
    }

    suspend fun forceStop(pkg: String): Result<String> {
        return adb.shell("am force-stop $pkg").mapCatching { "Force stopped $pkg" }
    }
}
