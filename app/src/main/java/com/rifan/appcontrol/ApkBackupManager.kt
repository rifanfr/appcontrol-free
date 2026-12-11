package com.rifan.appcontrol

import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ApkBackupManager {

    fun getApkFiles(info: ApplicationInfo): List<File> {
        val list = ArrayList<File>()
        val basePath = info.publicSourceDir ?: info.sourceDir
        if (!basePath.isNullOrBlank()) {
            val f = File(basePath)
            if (f.exists()) list.add(f)
        }
        val splits = info.splitPublicSourceDirs ?: info.splitSourceDirs
        if (splits != null) {
            for (path in splits) {
                val f = File(path)
                if (f.exists()) list.add(f)
            }
        }
        return list
    }

    fun calculateTotalApkBytes(info: ApplicationInfo): Long {
        return getApkFiles(info).sumOf { it.length() }
    }

    fun backupApp(context: Context, app: AppEntry): Result<String> {
        return try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(app.packageName, 0)
            val apkFiles = getApkFiles(appInfo)
            if (apkFiles.isEmpty()) {
                return Result.failure(IllegalStateException("File APK tidak ditemukan untuk ${app.packageName}"))
            }

            val safeName = app.label.replace("[^a-zA-Z0-9._-]".toRegex(), "_").take(40)
            val safeVer = app.versionName.replace("[^a-zA-Z0-9._-]".toRegex(), "_").take(20)
            val isSplit = apkFiles.size > 1
            val fileName = if (isSplit) {
                "${safeName}_${safeVer}.apks"
            } else {
                "${safeName}_${safeVer}.apk"
            }
            val mimeType = if (isSplit) "application/zip" else "application/vnd.android.package-archive"

            val outStream = openDownloadOutputStream(context, fileName, mimeType)
                ?: return Result.failure(IllegalStateException("Gagal membuat file di folder Download/AppControlBackup"))

            outStream.use { rawOut ->
                if (!isSplit) {
                    FileInputStream(apkFiles.first()).use { input ->
                        input.copyTo(rawOut, bufferSize = 64 * 1024)
                    }
                } else {
                    ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
                        for (file in apkFiles) {
                            val entryName = file.name.ifBlank { "base.apk" }
                            zos.putNextEntry(ZipEntry(entryName))
                            FileInputStream(file).use { input ->
                                input.copyTo(zos, bufferSize = 64 * 1024)
                            }
                            zos.closeEntry()
                        }
                    }
                }
            }
            Result.success("Download/AppControlBackup/$fileName")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun openDownloadOutputStream(context: Context, fileName: String, mimeType: String): OutputStream? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AppControlBackup")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            uri?.let { context.contentResolver.openOutputStream(it) }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AppControlBackup"
            )
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, fileName))
        }
    }
}
