package com.example.sleepcare

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import java.util.Calendar

object Notifs {
    const val CH_SLEEP = "sleep"
    const val CH_ALARM = "alarm"
    const val CH_INFO = "info"

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SLEEP, "수면 측정", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALARM, "기상 알람", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_INFO, "취침·아침 안내", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun openApp(c: Context): PendingIntent =
        PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    fun info(c: Context, id: Int, title: String, text: String) {
        createChannels(c)
        val n = Notification.Builder(c, CH_INFO)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(openApp(c)).setAutoCancel(true).build()
        try { c.getSystemService(NotificationManager::class.java).notify(id, n) } catch (e: SecurityException) { }
    }
}

object Alarms {
    private fun pi(c: Context): PendingIntent {
        val i = Intent(c, AlarmService::class.java).setAction(AlarmService.ACTION_RING)
        return PendingIntent.getForegroundService(c, 100, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** 정확한 알람 예약. 권한이 없으면 false */
    fun schedule(c: Context, at: Long): Boolean {
        val am = c.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return false
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c))
        return true
    }

    fun cancel(c: Context) { c.getSystemService(AlarmManager::class.java).cancel(pi(c)) }
}

/** 기상 알람: 알람 음 + 진동, 알림의 [알람 끄기]로 종료 */
class AlarmService : Service() {
    companion object {
        const val ACTION_RING = "com.example.sleepcare.RING"
        const val ACTION_DISMISS = "com.example.sleepcare.DISMISS"
        @Volatile var ringing = false
    }

    private var player: MediaPlayer? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_RING -> ring()
            ACTION_DISMISS -> dismiss()
        }
        return START_NOT_STICKY
    }

    private fun ring() {
        Notifs.createChannels(this)
        val off = PendingIntent.getService(
            this, 2, Intent(this, AlarmService::class.java).setAction(ACTION_DISMISS), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, Notifs.CH_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("기상 시간입니다").setContentText("알람이 울리고 있습니다.")
            .setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
            .setContentIntent(Notifs.openApp(this))
            .addAction(Notification.Action.Builder(null, "알람 끄기", off).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(2, n)

        ringing = true
        SleepTrackingService.pausedAudio = true
        AgentLog.add(this, "기상 알람이 울렸어요.")
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                )
                setDataSource(this@AlarmService, uri)
                isLooping = true
                prepare(); start()
            }
        } catch (e: Exception) { }
        val v = getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
    }

    private fun dismiss() {
        try { player?.stop(); player?.release() } catch (e: Exception) { }
        player = null
        getSystemService(Vibrator::class.java)?.cancel()
        ringing = false
        SleepTrackingService.pausedAudio = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (SleepTrackingService.tracking) {
            startService(Intent(this, SleepTrackingService::class.java).setAction(SleepTrackingService.ACTION_STOP))
            Notifs.info(this, 3, "좋은 아침이에요!", "오늘 컨디션은 어떤가요? 앱에서 답해 주세요.")
        }
        stopSelf()
    }

    override fun onDestroy() {
        try { player?.release() } catch (e: Exception) { }
        ringing = false
        super.onDestroy()
    }
}

/** 추천 취침 시각 알림 */
object Bedtime {
    fun schedule(c: Context) {
        if (!Store.consent(c)) return
        val rec = Planner.recommendedBedtime(c).first
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, rec / 60); cal.set(Calendar.MINUTE, rec % 60)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis() + 60_000L) cal.add(Calendar.DAY_OF_YEAR, 1)
        val am = c.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) return
        val pi = PendingIntent.getBroadcast(
            c, 200, Intent(c, BedtimeReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setExactAndAllowWhileIdle(AlarmManager.RTC, cal.timeInMillis, pi)
    }
}

class BedtimeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent?) {
        Notifs.info(c, 4, "잠자리에 들 시간이에요", "앱에서 [수면 시작]만 누르면 알람은 에이전트가 맞춰요.")
        Bedtime.schedule(c)
    }
}
