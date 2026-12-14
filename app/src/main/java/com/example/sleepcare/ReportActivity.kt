package com.example.sleepcare

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Locale

class ReportActivity : Activity() {
    companion object { const val EXTRA_DEMO = "demo" }

    private lateinit var body: LinearLayout
    private lateinit var tvTitle: TextView
    private var nights: List<Night> = emptyList()
    private var idx = 0
    private val d by lazy { resources.displayMetrics.density }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val demo = intent.getBooleanExtra(EXTRA_DEMO, false)
        nights = if (demo) listOf(SleepReport.demoNight(System.currentTimeMillis(), 7))
        else Store.nights(this).filter { it.minutes >= 3 }
        idx = nights.size - 1

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(24), dp(16), dp(16))
        }
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val prev = Button(this).apply { text = "이전으로"; setOnClickListener { move(-1) } }
        val next = Button(this).apply { text = "다음으로"; setOnClickListener { move(1) } }
        tvTitle = TextView(this).apply { textSize = 17f; typeface = Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER }
        nav.addView(prev); nav.addView(tvTitle, LinearLayout.LayoutParams(0, -2, 1f)); nav.addView(next)
        root.addView(nav)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body)
        setContentView(ScrollView(this).apply { addView(root) })
        show()
    }

    private fun dp(v: Int) = (v * d).toInt()

    private fun move(delta: Int) {
        val ni = idx + delta
        if (ni < 0) { Toast.makeText(this, "가장 오래된 리포트예요.", Toast.LENGTH_SHORT).show(); return }
        if (ni >= nights.size) { Toast.makeText(this, "가장 최근 리포트예요.", Toast.LENGTH_SHORT).show(); return }
        idx = ni; show()
    }

    private fun tv(text: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.DKGRAY): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(2))
        }

    private fun hm(min: Int) = if (min >= 60) "${min / 60}시간 ${min % 60}분" else "${min}분"

    private fun show() {
        body.removeAllViews()
        if (nights.isEmpty()) {
            tvTitle.text = ""
            body.addView(tv("아직 수면 리포트가 없어요. 3분 이상 측정하면 만들어져요."))
            return
        }
        val n = nights[idx]
        val a = SleepReport.analyze(n)
        val s = SleepReport.snoreStats(n)
        tvTitle.text = SimpleDateFormat("yyyy년 M월 d일 EEEE", Locale.KOREA).format(n.start)
        if (n.demo) body.addView(tv("[샘플] 시연용 기록이에요.", 13f, color = Color.GRAY))

        body.addView(tv("수면 ${hm(a.asleep)}  ·  ${a.score}점", 22f, true))
        body.addView(tv("내 기록끼리 비교하는 참고용 점수예요.", 12f, color = Color.GRAY))
        body.addView(tv("잠들기까지 걸린 시간 ${a.fall}분 · 뒤척임 ${a.moves}회"))

        body.addView(tv("오늘의 수면 그래프", 16f, true))
        val tot = maxOf(1, a.deep + a.light + a.restless)
        val pr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun pct(label: String, v: Int, col: Int) = TextView(this).apply {
            text = "$label ${100 * v / tot}%"; textSize = 14f; setTextColor(col)
            typeface = Typeface.DEFAULT_BOLD; gravity = android.view.Gravity.CENTER
        }
        pr.addView(pct("선잠", a.restless, ChartBase.C_RESTLESS), LinearLayout.LayoutParams(0, -2, 1f))
        pr.addView(pct("얕은 잠", a.light, ChartBase.C_LIGHT), LinearLayout.LayoutParams(0, -2, 1f))
        pr.addView(pct("깊은 잠", a.deep, ChartBase.C_DEEP), LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(pr)
        body.addView(PercentBarView(this).apply { deep = a.deep; light = a.light; rest = a.restless })
        body.addView(StageChartView(this).apply { stages = a.stages; startT = n.start })
        body.addView(tv("깊은 잠 ${hm(a.deep)} · 얕은 잠 ${hm(a.light)} · 선잠 ${hm(a.restless)}", 13f))
        body.addView(tv("폰의 움직임·소음으로 추정한 값이에요. 깊은 잠은 보통 밤의 15~25% 정도예요.", 12f, color = Color.GRAY))

        body.addView(tv("코골이", 16f, true))
        if (s.count == 0) body.addView(tv("감지된 코골이가 없어요."))
        else {
            body.addView(tv("${s.count}회 · 시간당 ${String.format("%.1f", s.perHour)}회 감지"))
            body.addView(tv("코골이 평균 ${s.avgDb}dB · 최대 ${s.maxDb}dB (평균 확률 ${s.avgProb}%)"))
            body.addView(tv("${s.longest}분 · 가장 길게 이어진 구간"))
        }
        if (n.vibes > 0) body.addView(tv("진동 개입 ${n.vibes}번"))

        body.addView(tv("소음 그래프", 16f, true))
        val base = if (n.samples.isEmpty()) 30 else n.samples.map { it.db }.sorted()[n.samples.size / 2]
        body.addView(SoundChartView(this).apply {
            samples = n.samples; threshold = Store.thresholdDb(this@ReportActivity); baseDb = base
        })
        body.addView(tv("막대는 1분 동안의 가장 큰 소리예요. 노랑은 평소 조용한 수준(약 ${base}dB)보다 10dB 이상, 주황은 20dB 이상 큰 소리예요.", 12f, color = Color.GRAY))
        body.addView(tv("메인 화면의 '감지된 소리 목록'에서 들어볼 수 있어요.", 12f, color = Color.GRAY))
        body.addView(tv("※ 수면 분석과 코골이 알림은 생활 습관 참고용이며 의학적 진단이 아닙니다. 코골이가 심하거나 낮 동안 졸림이 계속되면 전문의와 상담하세요. 모든 데이터는 이 폰 안에만 저장되고, 보관한 녹음은 암호화됩니다.", 11f, color = Color.GRAY))
    }
}
