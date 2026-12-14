package com.example.sleepcare

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private val d by lazy { resources.displayMetrics.density }

    private lateinit var tvModel: TextView
    private lateinit var tvPlan: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvDb: TextView
    private lateinit var tvThr: TextView
    private lateinit var bar: ProgressBar
    private lateinit var btnStart: Button
    private lateinit var morning: LinearLayout
    private lateinit var listBox: LinearLayout
    private lateinit var tvBattery: TextView
    private lateinit var tvDeadline: Button
    private var listSig = ""
    private var player: MediaPlayer? = null
    private var bgJob: Runnable? = null

    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Notifs.createChannels(this)
        if (!SleepTrackingService.tracking) Store.purgeUnsaved(this)
        build()
        askPermissions()
        if (!Store.consent(this)) showConsent()
        Bedtime.schedule(this)
        tick.run()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        player?.release()
        if (isFinishing && !SleepTrackingService.tracking) Store.purgeUnsaved(this)
        super.onDestroy()
    }

    // ── UI 조립 ──
    private fun tv(text: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.DKGRAY) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun btn(text: String, onClick: () -> Unit) =
        Button(this).apply { this.text = text; setOnClickListener { onClick() } }

    private fun section(root: LinearLayout, title: String): LinearLayout {
        root.addView(tv(title, 17f, true).apply { setPadding(0, dp(18), 0, dp(4)) })
        return root
    }

    private fun build() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(28), dp(16), dp(32))
        }
        root.addView(tv("스마트 수면 케어 에이전트", 22f, true, Color.parseColor("#1E64C8")))
        root.addView(tv(SimpleDateFormat("yyyy년 M월 d일 EEEE", Locale.KOREA).format(Date()), 13f, color = Color.GRAY))
        tvModel = tv("", 12f, color = Color.GRAY); root.addView(tvModel)

        morning = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(morning)

        section(root, "에이전트의 오늘 밤 계획")
        tvPlan = tv("", 14f); root.addView(tvPlan)

        tvBattery = tv("⚠ 배터리 최적화가 켜져 있으면 밤새 측정이 중간에 꺼질 수 있어요. 아래 버튼에서 이 앱을 '제한 없음(최적화 안 함)'으로 바꿔 주세요.", 12f, color = Color.parseColor("#C62828"))
        root.addView(tvBattery)

        btnStart = btn("수면 시작") { toggleTracking() }
        root.addView(btnStart)
        tvStatus = tv("", 13f, color = Color.GRAY); root.addView(tvStatus)

        section(root, "소음 감지(녹음)")
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(bar)
        tvDb = tv("", 13f); root.addView(tvDb)
        tvThr = tv("", 13f, true); root.addView(tvThr)
        val seek = SeekBar(this).apply {
            max = Store.MAX_THRESHOLD_DB - Store.MIN_THRESHOLD_DB
            progress = Store.thresholdDb(this@MainActivity) - Store.MIN_THRESHOLD_DB
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                    if (user) Store.setThresholdDb(this@MainActivity, p + Store.MIN_THRESHOLD_DB)
                    updateThrText()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(seek)
        root.addView(tv("슬라이더를 왼쪽으로 내리면 작은 소리도 녹음하고, 오른쪽으로 올리면 큰 소리만 녹음해요. 파란 막대(현재 소음)가 슬라이더 위치를 넘으면 녹음이 시작돼요.", 12f, color = Color.GRAY))
        root.addView(btn("마이크 테스트 (15초)") { startTest() })

        section(root, "감지된 소리 목록")
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        section(root, "수면 리포트")
        root.addView(btn("수면 리포트 보기") { startActivity(Intent(this, ReportActivity::class.java)) })
        root.addView(btn("샘플 수면 리포트 보기 (시연용, 실제 기록과 별개)") {
            startActivity(Intent(this, ReportActivity::class.java).putExtra(ReportActivity.EXTRA_DEMO, true))
        })
        root.addView(btn("에이전트 판단 기록 보기") { showLog() })

        section(root, "수면·알람 설정")
        root.addView(switch("수면 시작 시 알람을 에이전트가 자동으로 맞추기", Store.autoAlarm(this)) { Store.setAutoAlarm(this, it) })
        root.addView(switch("수면 시작 20초 뒤 앱 화면을 자동으로 백그라운드로 보내기 (측정은 계속)", Store.autoBackground(this)) { Store.setAutoBackground(this, it) })
        root.addView(switch("시연 모드 (진동·녹음 간격 줄이기)", Store.demo(this)) { Store.setDemo(this, it) })

        root.addView(tv("나이대 (목표 수면시간 기준)", 13f))
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Planner.AGE_LABELS)
        sp.setSelection(Store.ageIdx(this))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != Store.ageIdx(this@MainActivity)) { Planner.setAge(this@MainActivity, pos); updatePlan() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        root.addView(sp)

        root.addView(tv("늦어도 일어나야 하는 시각 (자동 알람이 이보다 늦지 않게 앞당겨요)", 13f))
        tvDeadline = btn("") { pickDeadline() }
        root.addView(tvDeadline)

        root.addView(tv("진동 개입 세기", 13f))
        val vs = Spinner(this)
        vs.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Store.LEVEL_NAMES)
        vs.setSelection(Store.vibeLevel(this))
        vs.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { Store.setVibeLevel(this@MainActivity, pos) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        root.addView(vs)
        root.addView(tv("에이전트는 '약함'부터 시작해, 코골이가 계속될 때만 이 세기까지 올립니다. 밤중에도 알림의 [진동 약하게] 버튼으로 낮출 수 있습니다.", 12f, color = Color.GRAY))
        root.addView(btn("미리 느껴보기") { previewVibe() })
        root.addView(btn("알람 10초 뒤 울리기 (테스트)") { testAlarm() })
        root.addView(btn("배터리 설정 열기") { openBattery() })

        section(root, "개인정보")
        root.addView(btn("샘플 수면 기록 넣기") {
            Store.addDemoNights(this)
            Store.setPendingMorning(this, Store.nights(this).last().start)
            Toast.makeText(this, "샘플 기록을 넣었어요. 피로도 질문에 답하면 에이전트의 제안이 나와요.", Toast.LENGTH_LONG).show()
            updateMorning(); updatePlan()
        })
        root.addView(btn("수면 기록·리포트 초기화") { confirm("수면 기록과 리포트를 모두 지울까요? (보관한 녹음과 설정은 그대로예요)") {
            if (SleepTrackingService.tracking) toast("수면 측정을 먼저 종료해 주세요.") else {
                Store.clearNights(this); toast("수면 기록과 리포트를 모두 지웠어요. (보관한 녹음과 설정은 그대로예요)"); updateMorning(); updatePlan()
            } } })
        root.addView(btn("모든 데이터 삭제") { confirm("보관한 녹음, 수면 기록, 설정이 모두 삭제됩니다. 계속할까요?") {
            if (SleepTrackingService.tracking) toast("수면 측정을 먼저 종료해 주세요.") else {
                Store.clearAll(this); toast("모든 데이터를 삭제했어요."); recreate()
            } } })
        root.addView(tv("※ 폰의 움직임과 소리로 추정한 값이며 의학적 진단이 아닙니다.", 11f, color = Color.GRAY))

        setContentView(ScrollView(this).apply { addView(root) })
        tvDeadline.text = deadlineText()
        updateThrText()
    }

    private fun switch(label: String, on: Boolean, cb: (Boolean) -> Unit) =
        Switch(this).apply {
            text = label; isChecked = on; textSize = 14f
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, v -> cb(v) }
        }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("삭제") { _, _ -> ok() }.setNegativeButton("취소", null).show()
    }

    // ── 권한 / 동의 ──
    private fun askPermissions() {
        val need = ArrayList<String>()
        need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = need.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun showConsent() {
        AlertDialog.Builder(this).setTitle("시작하기 전에 확인해 주세요").setCancelable(false)
            .setMessage(
                "• 수면 중 소음이 기준을 넘으면 약 10초씩 소리를 임시 녹음합니다.\n" +
                "• 가족이나 룸메이트의 말소리가 녹음될 수 있으니 함께 지내는 분께 미리 알려 주세요.\n" +
                "• 모든 데이터는 이 폰 안에만 저장되고 서버로 전송되지 않습니다. 저장하지 않은 녹음은 앱 종료 시 삭제됩니다.\n" +
                "• 수면 분석과 코골이 알림은 생활 습관 참고용이며 의학적 진단이 아닙니다."
            )
            .setPositiveButton("동의하고 시작") { _, _ -> Store.setConsent(this, true); Bedtime.schedule(this) }
            .setNegativeButton("나중에") { _, _ -> finish() }.show()
    }

    // ── 동작 ──
    private fun toggleTracking() {
        if (SleepTrackingService.tracking) {
            startService(Intent(this, SleepTrackingService::class.java).setAction(SleepTrackingService.ACTION_STOP))
            bgJob?.let { h.removeCallbacks(it) }
            return
        }
        if (!Store.consent(this)) { showConsent(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("마이크 권한이 필요합니다."); askPermissions(); return
        }
        startForegroundService(Intent(this, SleepTrackingService::class.java).setAction(SleepTrackingService.ACTION_START))
        if (Store.autoBackground(this)) {
            toast("20초 뒤 화면이 자동으로 백그라운드로 넘어가요. 측정은 계속돼요.")
            bgJob = Runnable { moveTaskToBack(true) }
            h.postDelayed(bgJob!!, 20_000L)
        }
    }

    private fun startTest() {
        if (SleepTrackingService.tracking) { toast("수면 측정 중에는 위의 소음 표시를 보세요."); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("마이크 권한이 필요합니다."); askPermissions(); return
        }
        startForegroundService(Intent(this, SleepTrackingService::class.java).setAction(SleepTrackingService.ACTION_TEST))
        toast("15초 동안 말하거나 박수를 쳐 보세요. 막대가 움직이는지 보세요.")
    }

    private fun testAlarm() {
        if (Alarms.schedule(this, System.currentTimeMillis() + 10_000L))
            toast("10초 뒤 알람이 울려요. (수면 측정 없이도 울립니다)")
        else {
            toast("정해진 시각에 알람을 울리려면 '알람 및 리마인더' 권한이 필요해요.")
            if (Build.VERSION.SDK_INT >= 31)
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    private fun previewVibe() {
        val lv = Store.vibeLevel(this)
        if (lv == 0) { toast("개입 안 함 (진동 꺼짐)"); return }
        val v = getSystemService(android.os.Vibrator::class.java)
        v?.vibrate(android.os.VibrationEffect.createOneShot(longArrayOf(0, 400, 700, 1000)[lv], intArrayOf(0, 80, 160, 255)[lv]))
    }

    private fun openBattery() {
        try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        catch (e: Exception) { toast("설정 > 앱 > 수면 케어 > 배터리에서 '제한 없음'으로 바꿔 주세요.") }
    }

    private fun deadlineText(): String {
        val m = Store.deadlineMin(this)
        return String.format("%02d:%02d 시각 설정", m / 60, m % 60)
    }

    private fun pickDeadline() {
        val m = Store.deadlineMin(this)
        TimePickerDialog(this, { _, hh, mm ->
            Store.setDeadlineMin(this, hh * 60 + mm)
            tvDeadline.text = deadlineText(); updatePlan(); Bedtime.schedule(this)
        }, m / 60, m % 60, true).show()
    }

    private fun showLog() {
        val l = AgentLog.all(this)
        val text = if (l.isEmpty()) "아직 기록이 없어요. 수면 시작 후 소리가 감지되면 쌓여요." else l.joinToString("\n\n")
        AlertDialog.Builder(this).setTitle("에이전트 판단 기록 (최신순)").setMessage(text)
            .setPositiveButton("닫기", null).show()
    }

    // ── 화면 갱신 ──
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            h.postDelayed(this, 400L)
        }
    }

    private var sec = 0
    private fun refresh() {
        val tracking = SleepTrackingService.tracking
        val testing = SleepTrackingService.testing
        btnStart.text = if (tracking) "수면 종료" else "수면 시작"
        val lv = SleepTrackingService.level
        bar.progress = lv.toInt()
        tvDb.text = if (tracking || testing) "현재 소음 ${lv.toInt()}dB · 감지 기준 ${Store.thresholdDb(this)}dB" else "대기 중 — 잠자리에 들 때 [수면 시작]만 누르세요. 알람은 에이전트가 맞춰요."
        tvStatus.text = when {
            AlarmService.ringing -> "알람이 울리고 있습니다."
            tracking -> {
                val mins = ((System.currentTimeMillis() - SleepTrackingService.startedAt) / 60000L).toInt()
                "수면 측정 중 · ${mins}분 경과 · 뒤척임 ${SleepTrackingService.moveCount}회\n${SleepTrackingService.status}"
            }
            else -> SleepTrackingService.status
        }
        tvModel.text = Classifiers.get(this).status
        tvBattery.visibility = if (isIgnoringBattery()) View.GONE else View.VISIBLE
        if (sec++ % 3 == 0) { updatePlan(); updateMorning(); refreshList() }
    }

    private fun isIgnoringBattery() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun updateThrText() {
        tvThr.text = "소음 감지 기준 ${Store.thresholdDb(this)}dB"
    }

    private fun updatePlan() {
        val age = Store.ageIdx(this)
        val target = Planner.target(this)
        val rec = Planner.recommendedBedtime(this)
        val debt = Planner.debt(this)
        val sb = StringBuilder()
        sb.append("목표 수면: ${target / 60}시간 ${target % 60}분 · 권장 ${Planner.AGE_RANGE_TEXT[age]}\n")
        sb.append(String.format("추천 취침 시각: %02d:%02d %s\n", rec.first / 60, rec.first % 60, rec.second))
        if (debt.nights >= 2) sb.append("최근 ${debt.nights}일 수면 부족 합계 ${debt.minutes}분\n")
        val dm = Store.deadlineMin(this)
        sb.append(String.format("늦어도 %02d:%02d에는 일어나요", dm / 60, dm % 60))
        tvPlan.text = sb.toString()
    }

    private fun updateMorning() {
        morning.removeAllViews()
        val pend = Store.pendingMorning(this)
        val night = if (pend != 0L) Store.nights(this).firstOrNull { it.start == pend } else null
        if (night != null && !SleepTrackingService.tracking) {
            morning.addView(tv("좋은 아침이에요! 오늘 컨디션은 어떤가요?", 16f, true))
            morning.addView(tv("답해 주시면 다음 밤 목표 수면 시간을 10분 단위로 조정할게요.", 12f, color = Color.GRAY))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val labels = arrayOf("개운해요", "보통이에요", "피곤해요")
            for (i in 0..2) row.addView(btn(labels[i]) { answerFatigue(night, i) }, LinearLayout.LayoutParams(0, -2, 1f))
            morning.addView(row)
        } else if (Planner.shouldOfferWeekendShift(this) && !SleepTrackingService.tracking) {
            morning.addView(tv("수면 부족이 쌓였으니 주말 알람을 1시간 뒤로 미룰까요?", 15f, true))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(btn("네, 미룰게요") { Planner.acceptWeekendShift(this); AgentLog.add(this, "주말 알람을 1시간 뒤로 미뤘어요."); updateMorning() }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(btn("아니요") { updateMorning() }, LinearLayout.LayoutParams(0, -2, 1f))
            morning.addView(row)
        }
    }

    private fun answerFatigue(night: Night, f: Int) {
        val msg = Planner.applyFatigue(this, f)
        val l = Store.nights(this)
        for (x in l) if (x.start == night.start) x.fatigue = f
        Store.saveNights(this, l)
        AgentLog.add(this, "아침 피로도 ${arrayOf("개운", "보통", "피곤")[f]} → $msg")
        toast(msg)
        if (night.vibes > 0) {
            AlertDialog.Builder(this).setTitle("진동 세기는 어땠나요?")
                .setItems(arrayOf("괜찮았어요", "너무 셌어요", "약했어요")) { _, w ->
                    val cur = Store.vibeLevel(this)
                    when (w) {
                        1 -> { Store.setVibeLevel(this, maxOf(1, cur - 1)); toast("다음부터 진동을 한 단계 낮출게요.") }
                        2 -> { Store.setVibeLevel(this, minOf(3, cur + 1)); toast("다음부터 진동을 한 단계 올릴게요.") }
                    }
                }.show()
        }
        Store.setPendingMorning(this, 0L)
        updateMorning(); updatePlan()
    }

    private fun refreshList() {
        val ev = Store.events(this).sortedByDescending { it.t }.take(30)
        val sig = ev.joinToString(",") { "${it.t}${it.kept}" }
        if (sig == listSig) return
        listSig = sig
        listBox.removeAllViews()
        if (ev.isEmpty()) { listBox.addView(tv("아직 감지된 소리가 없습니다.", 13f, color = Color.GRAY)); return }
        val f = SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA)
        for (e in ev) {
            val col = if (e.kind == Kind.SNORE) Color.parseColor("#EF6C00") else Color.DKGRAY
            listBox.addView(tv("${f.format(Date(e.t))} · ${e.kind.ko} ${(e.prob * 100).toInt()}% · ${e.db}dB" + if (e.kept) " · 보관됨" else "", 13f, true, col))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
            row.addView(btn("들어보기 ▶") { play(e) })
            if (!e.kept) row.addView(btn("저장") {
                toast(if (Store.keepEvent(this, e)) "암호화해서 저장했습니다." else "저장에 실패했어요.")
            })
            row.addView(btn("삭제") { deleteEvent(e) })
            listBox.addView(row)
        }
    }

    private fun play(e: SoundEvent) {
        val f = Store.playable(this, e)
        if (f == null) { toast("재생할 수 없습니다."); return }
        try {
            player?.release()
            player = MediaPlayer().apply { setDataSource(f.path); prepare(); start() }
        } catch (ex: Exception) { toast("재생할 수 없습니다.") }
    }

    /** 코골이가 아닌 작은 소리를 지우면 감지 기준을 올림 */
    private fun deleteEvent(e: SoundEvent) {
        val thr = Store.thresholdDb(this)
        Store.deleteEvent(this, e)
        if (e.kind != Kind.SNORE && e.db < thr + 10) {
            val nv = minOf(Store.MAX_THRESHOLD_DB, maxOf(thr + Store.AUTO_STEP_DB, e.db + 1))
            if (nv != thr) {
                Store.setThresholdDb(this, nv)
                AgentLog.add(this, "${e.kind.ko} 소리(${e.db}dB)를 지워서 감지 기준을 ${nv}dB로 올렸어요.")
                toast("기준 근처의 작은 소리(약 ${e.db}dB)를 지워서 감지 기준을 ${nv}dB로 올렸어요.")
                updateThrText()
            }
        }
        listSig = ""; refreshList()
    }
}
