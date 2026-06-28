package com.sihiver.mqltv

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.sihiver.mqltv.repository.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object AppUpdater {

    private const val TAG = "AppUpdater"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val releaseNotes: String,
        val isForceUpdate: Boolean
    )

    suspend fun checkForUpdate(activity: Activity) {
        val updateInfo = fetchLatestUpdateInfo(activity)
        if (updateInfo != null) {
            val currentVersion = try {
                val pInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.longVersionCode.toInt()
                } else {
                    pInfo.versionCode
                }
            } catch (e: Exception) {
                0
            }
            Log.d(TAG, "Current version: $currentVersion, Latest version: ${updateInfo.versionCode}")
            if (updateInfo.versionCode > currentVersion) {
                withContext(Dispatchers.Main) {
                    showUpdateDialog(activity, updateInfo)
                }
            }
        }
    }

    private suspend fun fetchLatestUpdateInfo(context: Context): UpdateInfo? {
        return withContext(Dispatchers.IO) {
            try {
                val baseUrl = AuthRepository.getServerBaseUrl(context).trim().removeSuffix("/")
                if (baseUrl.isEmpty()) return@withContext null

                val appId = context.packageName
                val url = URL("$baseUrl/api/app-updates/latest?appId=$appId")
                
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                }

                if (connection.responseCode == 200) {
                    val text = connection.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(text)
                    return@withContext UpdateInfo(
                        versionCode = json.optInt("versionCode", 0),
                        versionName = json.optString("versionName", ""),
                        apkUrl = json.optString("apkUrl", ""),
                        releaseNotes = json.optString("releaseNotes", ""),
                        isForceUpdate = json.optBoolean("isForceUpdate", false)
                    )
                }
                null
            } catch (e: Exception) {
                Log.e(TAG, "Error checking for updates", e)
                null
            }
        }
    }

    private fun showUpdateDialog(activity: Activity, updateInfo: UpdateInfo) {
        if (activity.isFinishing || activity.isDestroyed) return

        val message = "Versi baru tersedia (${updateInfo.versionName}).\n\n${updateInfo.releaseNotes}"

        val builder = AlertDialog.Builder(activity)
            .setTitle("Update Aplikasi")
            .setMessage(message)
            .setPositiveButton("Update Sekarang") { _, _ ->
                downloadAndInstallUpdate(activity, updateInfo.apkUrl)
            }

        if (!updateInfo.isForceUpdate) {
            builder.setNegativeButton("Nanti", null)
            builder.setCancelable(true)
        } else {
            builder.setCancelable(false)
        }

        builder.show()
    }

    private fun downloadAndInstallUpdate(context: Context, apkUrl: String) {
        if (apkUrl.isBlank()) {
            Toast.makeText(context, "URL Update tidak valid", Toast.LENGTH_SHORT).show()
            return
        }

        // Resolve absolute URL
        val absoluteApkUrl = if (apkUrl.startsWith("http://") || apkUrl.startsWith("https://")) {
            apkUrl
        } else {
            val baseUrl = AuthRepository.getServerBaseUrl(context).trim().removeSuffix("/")
            "$baseUrl${if (apkUrl.startsWith("/")) apkUrl else "/$apkUrl"}"
        }

        Toast.makeText(context, "Mengunduh update...", Toast.LENGTH_SHORT).show()

        val request = DownloadManager.Request(Uri.parse(absoluteApkUrl))
        request.setTitle(context.getString(R.string.app_name) + " Update")
        request.setDescription("Mengunduh versi terbaru...")
        
        // Android TV sometimes hides notifications, but we set it anyway
        request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        // Save to external files dir (no storage permission required on API 19+)
        val fileName = "update_${System.currentTimeMillis()}.apk"
        request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)

        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadId = downloadManager.enqueue(request)

        val onComplete = object : BroadcastReceiver() {
            override fun onReceive(ctxt: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (downloadId == id) {
                    try {
                        context.unregisterReceiver(this)
                        installApk(context, fileName)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error during APK install", e)
                    }
                }
            }
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(onComplete, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(onComplete, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        }
    }

    private fun installApk(context: Context, fileName: String) {
        val file = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), fileName)
        if (!file.exists()) {
            Log.e(TAG, "Downloaded APK file not found at ${file.absolutePath}")
            return
        }

        val apkUri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.provider",
            file
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        context.startActivity(intent)
    }
}
