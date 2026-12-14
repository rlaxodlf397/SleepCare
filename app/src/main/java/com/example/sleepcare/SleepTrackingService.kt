package com.example.sleepcare

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.abs
import kotlin.math.sqrt

/** 수면 측정: 마이크(소음·코골이) + 가속도 센서(뒤척임) + 진동 개입 + 알람 예약 */
class SleepTrackingService : Service(), AudioMonitor.Callback, SensorEventListener {
    companion object {
        const val ACTION_START = "com.example.sleepcare.START"
        const val ACTION_STOP = "com.example.sleepcare.STOP"
        const val ACTION_TEST = "com.example.sleepcare.TEST"          // 마이크 테스트(15초)
        const val ACTION_LOWER_VIBE = "com.example.sleepcare.LOWER_VIBE"
        const val NOTIF_ID = 1

        const val MOVE_THRESHOLD = 0.6f
        const val MOVE_DEBOUNCE_MS = 4000L
        const val BURST_COUNT = 3
        const val MAX_VIBES_PER_NIGHT = 8
        const val FALL_ASLEEP_MS = 5 * 60_000L
        const val MIN_NIGHT_MIN = 3

        @Volatile var tracking = false
        @Volatile var testing = false
        @Volatile var level = 0f
        @Volatile var status = ""
        @Volatile var pausedAudio = false
        @Volatile var startedAt = 0L
        @Volatile var moveCount = 0
    }

    private val handler = Handler(Looper.getMainLooper())
    private var monitor: AudioMonitor? = null
    private var night: Night? = null
    private var wake: PowerManager.WakeLock? = null
    private var minuteMax = 0f
    private var minuteMoves = 0
    private var minuteSnore = false
    private var eventCount = 0
    private var lastMove = 0L
    private var gravity = 0f
    private var haveGravity = false

    private val snoreTimes = ArrayList<Long>()
    private var lastVibe = 0L
    private var curVibe = 1

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_START -> startTracking()
            ACTION_TEST -> startTest()
            ACTION_STOP -> stopTracking()
            ACTION_LOWER_VIBE -> lowerVibe()
        }
        return START_NOT_STICKY
    }

    private fun hasMic() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun foreground(text: String) {
        Notifs.createChannels(this)
        val n = buildNotif(text)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIF_ID, n)
    }

    private fun buildNotif(text: String): Notification {
        val b = Notification.Builder(this, Notifs.CH_SLEEP)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (tracking) "수면 측정 중" else "마이크 테스트")
            .setContentText(text).setOngoing(true).setContentIntent(Notifs.openApp(this))
        if (tracking) {
            val lp = PendingIntent.getService(
                this, 1, Intent(this, SleepTrackingService::class.java).setAction(ACTION_LOWER_VIBE),
                PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause), "진동 약하게", lp).build())
        }
        return b.build()
    }

    // ── 시작/종료 ──
    private fun startTest() {
        if (tracking || testing) return
        testing = true
        foreground("15초 동안 말하거나 박수를 쳐 보세요.")
        if (!hasMic()) { status = "마이크 권한이 필요합니다."; finishTest(); return }
        val m = newMonitor(record = false)
        m.start()
        handler.postDelayed({ finishTest() }, 15_000L)
    }

    private fun finishTest() {
        monitor?.stop(); monitor = null
        testing = false; level = 0f
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun startTracking() {
        if (tracking) return
        if (testing) finishTest()
        tracking = true
        foreground("수면 측정을 시작합니다.")
        if (!hasMic()) {
            status = "마이크 권한이 필요합니다."; tracking = false
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return
        }
        val now = System.currentTimeMillis()
        startedAt = now; moveCount = 0; eventCount = 0
        val demo = Store.demo(this)
        var plan: WakePlan? = null
        if (Store.autoAlarm(this)) {
            plan = Planner.wakePlan(this, now)
            if (Alarms.schedule(this, plan.alarmAt)) {
                val capNote = if (plan.capped) " ⏰ 일어나야 하는 시각에 맞춰 알람을 앞당겼어요 (예상 수면 ${plan.expectedMin}분)." else ""
                AgentLog.add(this, "에이전트가 알람을 맞췄어요: ${hhmm(plan.alarmAt)} (목표 ${plan.targetMin}분).$capNote")
            } else {
                status = "정해진 시각에 알람을 울리려면 '알람 및 리마인더' 권한이 필요해요. 수면 측정은 계속되지만 알람은 맞춰지지 않았어요."
                AgentLog.add(this, "알람을 맞추지 못했어요 (정확한 알람 권한 없음).")
                plan = null
            }
        } else AgentLog.add(this, "자동 알람이 꺼져 있어요.")

        night = Night(now, now, Planner.target(this), plan?.alarmAt ?: 0L).also { it.demo = demo }
        curVibe = maxOf(1, Store.vibeLevel(this))
        lastVibe = 0L; snoreTimes.clear()
        minuteMax = 0f; minuteMoves = 0; minuteSnore = false

        val pm = getSystemService(PowerManager::class.java)
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sleepcare:track").also { it.acquire(14 * 3600_000L) }

        val m = newMonitor(record = true)
        m.quietUntil = if (demo) 0L else now + FALL_ASLEEP_MS
        m.start()

        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        handler.postDelayed(minuteSampler, 60_000L)
        handler.postDelayed(notifUpdater, 30_000L)
        AgentLog.add(this, "수면 측정을 시작했어요." + if (demo) " [시연]" else "")
    }

    private fun newMonitor(record: Boolean): AudioMonitor {
        val m = AudioMonitor(this, this)
        m.thresholdDb = Store.thresholdDb(this)
        m.recordEnabled = record
        m.cooldownMs = if (Store.demo(this)) 5_000L else 30_000L
        monitor = m
        return m
    }

    private fun stopTracking() {
        if (!tracking) { if (testing) finishTest(); return }
        handler.removeCallbacksAndMessages(null)
        monitor?.stop(); monitor = null
        getSystemService(SensorManager::class.java).unregisterListener(this)
        try { wake?.let { if (it.isHeld) it.release() } } catch (e: Exception) { }
        Alarms.cancel(this)

        val n = night
        val now = System.currentTimeMillis()
        if (n != null) {
            n.end = now
            if (n.minutes >= MIN_NIGHT_MIN) {
                Store.addNight(this, n)
                Store.setPendingMorning(this, n.start)
                AgentLog.add(this, "수면 측정을 종료했어요 (${n.minutes}분, 코골이 ${n.snores.size}회, 뒤척임 ${moveCount}회).")
                // 밤새 녹음이 없었다면 감지 기준을 낮춤
                if (!n.demo && n.minutes >= 120 && eventCount == 0) {
                    val old = Store.thresholdDb(this)
                    if (old > Store.MIN_THRESHOLD_DB) {
                        val nv = old - Store.AUTO_STEP_DB
                        Store.setThresholdDb(this, nv)
                        AgentLog.add(this, "${n.minutes}분 있었는데 녹음이 없어서 감지 기준을 ${nv}dB로 낮췄어요.")
                    }
                }
                Bedtime.schedule(this)
            }
        }
        night = null; tracking = false; level = 0f
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    // ── 1분 샘플러 / 알림 갱신 ──
    private val minuteSampler = object : Runnable {
        override fun run() {
            val n = night ?: return
            val now = System.currentTimeMillis()
            n.samples.add(Sample(now, minuteMax.toInt(), minuteMoves, minuteSnore))
            n.end = now
            minuteMax = 0f; minuteMoves = 0; minuteSnore = false
            handler.postDelayed(this, 60_000L)
        }
    }

    private val notifUpdater = object : Runnable {
        override fun run() {
            if (!tracking) return
            val mins = ((System.currentTimeMillis() - startedAt) / 60000L).toInt()
            val text = "수면 측정 중 · ${mins}분 경과 · 뒤척임 ${moveCount}회"
            try { getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text)) }
            catch (e: SecurityException) { }
            handler.postDelayed(this, 30_000L)
        }
    }

    // ── AudioMonitor.Callback ──
    override fun onLevel(db: Float) {
        level = db
        if (db > minuteMax) minuteMax = db
    }

    override fun onState(msg: String) { status = msg }

    override fun onEvent(ev: SoundEvent) {
        Store.addEvent(this, ev)
        eventCount++
        val pct = (ev.prob * 100).toInt()
        AgentLog.add(this, "소리 종류 판단: ${ev.kind.ko} ${pct}% · ${ev.db}dB")
        val n = night ?: return
        if (ev.kind == Kind.SNORE) {
            n.snores.add(Snore(ev.t, ev.db, ev.prob))
            minuteSnore = true
            handler.post { onSnore(ev.t) }
        }
    }

    // ── 진동 개입: 코골이가 계속될 때만, 약함부터 단계적으로 ──
    private fun onSnore(t: Long) {
        val n = night ?: return
        val base = Store.vibeLevel(this)
        if (base == 0) { status = "개입 안 함 (진동 꺼짐)"; return }
        val demo = Store.demo(this)
        val window = if (demo) 120_000L else 10 * 60_000L
        val cooldown = if (demo) 20_000L else 3 * 60_000L
        snoreTimes.add(t)
        snoreTimes.removeAll { t - it > window }
        if (snoreTimes.size < BURST_COUNT) return
        if (n.vibes >= MAX_VIBES_PER_NIGHT) { status = "대기 (오늘 밤 진동 한도 도달)"; return }
        if (t - lastVibe < cooldown) {
            status = "대기 (직전 진동 후 ${(t - lastVibe) / 60000L}분)"; return
        }
        curVibe = if (lastVibe != 0L && t - lastVibe < window * 2) minOf(3, curVibe + 1) else base
        vibrate(curVibe)
        lastVibe = t; n.vibes++
        snoreTimes.clear()
        AgentLog.add(this, "코골이가 계속돼서 진동 ${Store.LEVEL_NAMES[curVibe]}으로 개입했어요 (${n.vibes}번째).")
    }

    private fun vibrate(level: Int) {
        val amp = intArrayOf(0, 80, 160, 255)[level.coerceIn(1, 3)]
        val ms = longArrayOf(0, 400, 700, 1000)[level.coerceIn(1, 3)]
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(ms, amp))
    }

    private fun lowerVibe() {
        curVibe = maxOf(1, curVibe - 1)
        Store.setVibeLevel(this, curVibe)
        AgentLog.add(this, "진동을 ${Store.LEVEL_NAMES[curVibe]}으로 낮췄어요.")
    }

    // ── 가속도 센서: 뒤척임 ──
    override fun onSensorChanged(e: SensorEvent) {
        val mag = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        if (!haveGravity) { gravity = mag; haveGravity = true; return }
        gravity = gravity * 0.9f + mag * 0.1f
        val now = System.currentTimeMillis()
        if (abs(mag - gravity) > MOVE_THRESHOLD && now - lastMove > MOVE_DEBOUNCE_MS) {
            lastMove = now; minuteMoves++; moveCount++
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun hhmm(t: Long): String {
        val c = java.util.Calendar.getInstance(); c.timeInMillis = t
        return String.format("%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        monitor?.stop()
        try { wake?.let { if (it.isHeld) it.release() } } catch (e: Exception) { }
        tracking = false; testing = false
        super.onDestroy()
    }
}
