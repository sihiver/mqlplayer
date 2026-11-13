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
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.LinearLayout
import android.view.Gravity
import androidx.core.net.toUri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.sihiver.mqltv.repository.AuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.milliseconds

object AppUpdater {

    private const val TAG = "AppUpdater"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val releaseNotes: String,
        val isForceUpdate: Boolean
    )

    suspend fun checkForUpdate(activity: Activity, manual: Boolean = false) {
        val updateInfo = fetchLatestUpdateInfo(activity)
        if (updateInfo != null) {
            val currentVersion = try {
                val pInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pInfo.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    pInfo.versionCode
                }
            } catch (_: Exception) {
                0
            }
            Log.d(TAG, "Current version: $currentVersion, Latest version: ${updateInfo.versionCode}")
            if (updateInfo.versionCode > currentVersion) {
                withContext(Dispatchers.Main) {
                    showUpdateDialog(activity, updateInfo)
                }
            } else if (manual) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(activity, "Aplikasi sudah versi terbaru", Toast.LENGTH_SHORT).show()
                }
            }
        } else if (manual) {
            withContext(Dispatchers.Main) {
                Toast.makeText(activity, "Gagal memeriksa pembaruan", Toast.LENGTH_SHORT).show()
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

    private fun downloadAndInstallUpdate(activity: Activity, apkUrl: String) {
        if (apkUrl.isBlank()) {
            Toast.makeText(activity, "URL Update tidak valid", Toast.LENGTH_SHORT).show()
            return
        }

        // Resolve absolute URL
        val absoluteApkUrl = if (apkUrl.startsWith("http://") || apkUrl.startsWith("https://")) {
            apkUrl
        } else {
            val baseUrl = AuthRepository.getServerBaseUrl(activity).trim().removeSuffix("/")
            "$baseUrl${if (apkUrl.startsWith("/")) apkUrl else "/$apkUrl"}"
        }

        val request = DownloadManager.Request(absoluteApkUrl.toUri())
        request.setTitle(activity.getString(R.string.app_name) + " Update")
        request.setDescription("Mengunduh versi terbaru...")
        request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        val fileName = "update_${System.currentTimeMillis()}.apk"
        request.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, fileName)

        val downloadManager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadId = downloadManager.enqueue(request)

        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)
            gravity = Gravity.CENTER
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val textProgress = TextView(activity).apply {
            text = "0%"
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20 }
        }
        layout.addView(progressBar)
        layout.addView(textProgress)

        val progressDialog = AlertDialog.Builder(activity)
            .setTitle("Mengunduh Update")
            .setView(layout)
            .setCancelable(false)
            .show()

        val onComplete = object : BroadcastReceiver() {
            override fun onReceive(ctxt: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (downloadId == id) {
                    try {
                        activity.unregisterReceiver(this)
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            progressDialog.dismiss()
                        }
                        installApk(activity, fileName)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error during APK install", e)
                    }
                }
            }
        }
        
        ContextCompat.registerReceiver(
            activity,
            onComplete,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )

        if (activity is LifecycleOwner) {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                var downloading = true
                while (downloading && isActive) {
                    val query = DownloadManager.Query().setFilterById(downloadId)
                    val cursor = downloadManager.query(query)
                    if (cursor != null && cursor.moveToFirst()) {
                        val statusIndex = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                        val downloadedIndex = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        val totalIndex = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                        
                        if (statusIndex != -1 && downloadedIndex != -1 && totalIndex != -1) {
                            val status = cursor.getInt(statusIndex)
                            val downloaded = cursor.getInt(downloadedIndex)
                            val total = cursor.getInt(totalIndex)

                            if (status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                                downloading = false
                            }

                            if (total > 0) {
                                val progress = ((downloaded * 100L) / total).toInt()
                                withContext(Dispatchers.Main) {
                                    if (progressDialog.isShowing) {
                                        progressBar.progress = progress
                                        textProgress.text = activity.getString(R.string.download_progress_percent, progress)
                                    }
                                }
                            }
                        }
                        cursor.close()
                    } else {
                        cursor?.close()
                    }
                    delay(500.milliseconds)
                }
            }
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
