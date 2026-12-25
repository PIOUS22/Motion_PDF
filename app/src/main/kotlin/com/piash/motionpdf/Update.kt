package com.piash.motionpdf

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("main", "Updates and revision", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val request = PeriodicWorkRequestBuilder<CheckWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

fun notify(context: Context, id: Int, title: String, text: String) {
    if (!context.getSharedPreferences("prefs", 0).getBoolean("notifications", true)) return
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return
    val open = PendingIntent.getActivity(
        context, id, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )
    try {
        manager.notify(
            id, NotificationCompat.Builder(context, "main").setSmallIcon(R.drawable.ic_logo)
                .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build()
        )
    } catch (_: SecurityException) {
        // permission was withdrawn
    }
}

/** Runs about every 6 hours, even when the app is closed. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = applicationContext.getSharedPreferences("prefs", 0)
        val db = Db(applicationContext)
        val due = db.cards().count { it.due <= db.today() }
        if (due > 0 && prefs.getLong("reminded", 0) != db.today()) {
            notify(applicationContext, 2, "Time to revise", "$due cards are due today")
            prefs.edit().putLong("reminded", db.today()).apply()
        }
        db.close()
        val release = runCatching { newerRelease(BuildConfig.GITHUB_REPO, BuildConfig.VERSION_CODE) }.getOrNull()
        if (release != null && prefs.getInt("notified", 0) != release.code) {
            notify(applicationContext, 1, "Motion Pdf ${release.name} is available", "Open the app and tap Update")
            prefs.edit().putInt("notified", release.code).apply()
        }
        Result.success()
    }
}

object Updater {
    var release by mutableStateOf<Release?>(null)
    var progress by mutableStateOf<Float?>(null)

    suspend fun check(context: Context, manual: Boolean = false) {
        val result = withContext(Dispatchers.IO) {
            runCatching { newerRelease(BuildConfig.GITHUB_REPO, BuildConfig.VERSION_CODE) }
        }
        result.onSuccess {
            release = it
            if (manual && it == null) toast(context, "You have the latest version")
        }.onFailure {
            if (manual) toast(context, "Could not check for updates")
        }
    }

    suspend fun downloadAndInstall(context: Context) {
        val r = release ?: return
        if (progress != null) return
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "MotionPdf-${r.code}.apk")
        if (apk.length() != r.size) {
            progress = 0f
            val result = withContext(Dispatchers.IO) {
                dir.listFiles()?.forEach { it.delete() }
                runCatching { download(r, apk) { progress = it } }
            }
            progress = null
            if (result.isFailure) {
                toast(context, "Download failed. Check your internet and try again")
                return
            }
        }
        install(context, apk)
    }

    private fun install(context: Context, apk: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            toast(context, "Allow Motion Pdf to install updates, then tap Update again")
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
