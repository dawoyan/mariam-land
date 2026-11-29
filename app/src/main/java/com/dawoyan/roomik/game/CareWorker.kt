package com.dawoyan.roomik.game

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.dawoyan.roomik.MainActivity
import com.dawoyan.roomik.R
import com.dawoyan.roomik.core.Need
import java.util.concurrent.TimeUnit

/** Every quarter hour while the game is closed: is the dog hungry, does she need something? Then a notification. */
class CareWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)
        if (prefs.getString("character", "").isNullOrEmpty() || prefs.getBoolean("foreground", false)) return Result.success()
        val now = System.currentTimeMillis()
        val name = prefs.getString("name", "")?.ifBlank { null } ?: "Марьям"
        val reasons = mutableListOf<Pair<String, String>>()
        if (prefs.getBoolean("dog", false) && now - prefs.getLong("dog_fed", now) >= 12 * 3600000L) reasons += "dog" to "🐕 Շունը սոված է։ Կերակրե՞նք նրան։"
        if (prefs.getBoolean("cat", false) && now - prefs.getLong("cat_fed", now) >= 12 * 3600000L) reasons += "cat" to "🐈 Կատուն սոված է։"
        // needs keep running down while the game is closed (here without the in-game limit)
        val mind = Mind.parse(prefs.getString("mind", null))
        if (mind != null && mind.updatedAt > 0) {
            val minutes = ((now - mind.updatedAt) / 60000.0).coerceIn(0.0, 12 * 60.0)
            val low = Need.entries.map { it to (mind.need(it) - it.perMinute * minutes / 6) }.filter { it.second < 20 }.minByOrNull { it.second }
            if (low != null) reasons += "need_${low.first.name}" to "${low.first.icon} $name: ${low.first.want}։ Արի տուն։"
        }
        val (key, text) = reasons.firstOrNull { (k, _) -> now - prefs.getLong("notified_$k", 0L) >= 3 * 3600000L } ?: return Result.success()
        if (notify(applicationContext, name, text, key.hashCode())) prefs.edit().putLong("notified_$key", now).apply()
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "care"
        /** Starts the quarter-hourly check (once; kept across restarts). */
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("care", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CareWorker>(15, TimeUnit.MINUTES).build())
        }

        fun notify(context: Context, title: String, text: String, id: Int): Boolean {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Mariam", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val builder = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(context, CHANNEL) else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
            manager.notify(id, builder.setSmallIcon(R.drawable.mariam_app_icon).setContentTitle(title).setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
            return true
        }
    }
}

private typealias Mind = com.dawoyan.roomik.core.Mind
