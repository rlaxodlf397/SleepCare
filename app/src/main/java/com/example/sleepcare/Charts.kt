package com.example.sleepcare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

abstract class ChartBase(c: Context) : View(c) {
    protected val d = resources.displayMetrics.density
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GRAY; textSize = 11 * d }

    companion object {
        val C_DEEP = Color.parseColor("#3949AB")
        val C_LIGHT = Color.parseColor("#7FB3E6")
        val C_RESTLESS = Color.parseColor("#FB8C00")
        val C_BAR = Color.parseColor("#5C9BD6")
        val C_YELLOW = Color.parseColor("#FBC02D")
        val C_ORANGE = Color.parseColor("#EF6C00")
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (150 * d).toInt())
    }

    protected fun timeLabel(t: Long): String {
        val c = java.util.Calendar.getInstance(); c.timeInMillis = t
        return String.format("%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    }
}

/** 수면 단계 그래프(하이프노그램): 위 선잠 / 가운데 얕은 잠 / 아래 깊은 잠 */
class StageChartView(c: Context) : ChartBase(c) {
    var stages: IntArray = IntArray(0)
    var startT = 0L

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (210 * d).toInt())
    }

    private fun colorOf(s: Int) = when (s) { 0 -> C_DEEP; 1 -> C_LIGHT; else -> C_RESTLESS }
    private fun rowOf(s: Int) = when (s) { 2 -> 0; 1 -> 1; else -> 2 }   // 위에서부터

    override fun onDraw(canvas: Canvas) {
        if (stages.isEmpty()) return
        val left = 56 * d
        val right = width - 8 * d
        val top = 6 * d
        val bottom = height - 22 * d
        val rowH = (bottom - top) / 3f
        val w = right - left
        val bw = w / stages.size

        // 행 배경 + 라벨
        val names = arrayOf("선잠", "얕은 잠", "깊은 잠")
        val colors = intArrayOf(C_RESTLESS, C_LIGHT, C_DEEP)
        for (r in 0 until 3) {
            paint.style = Paint.Style.FILL
            paint.color = if (r % 2 == 0) Color.parseColor("#F4F7FB") else Color.parseColor("#EAF0F8")
            canvas.drawRect(left, top + r * rowH, right, top + (r + 1) * rowH, paint)
            textPaint.color = colors[r]; textPaint.isFakeBoldText = true
            canvas.drawText(names[r], 4 * d, top + r * rowH + rowH / 2 + 4 * d, textPaint)
        }
        textPaint.color = Color.GRAY; textPaint.isFakeBoldText = false

        // 정각 눈금
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = startT
        cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
        cal.add(java.util.Calendar.HOUR_OF_DAY, 1)
        val endT = startT + stages.size * 60000L
        val totalH = (endT - startT) / 3600000f
        val step = if (totalH > 8) 2 else 1
        var tick = cal.timeInMillis
        var k = 0
        paint.strokeWidth = 1f
        while (tick < endT) {
            val x = left + (tick - startT) / 60000f * bw
            paint.color = Color.parseColor("#D5DEEA")
            canvas.drawLine(x, top, x, bottom, paint)
            if (k % step == 0) {
                val lab = String.format("%02d시", cal.get(java.util.Calendar.HOUR_OF_DAY))
                canvas.drawText(lab, x - textPaint.measureText(lab) / 2, height - 5 * d, textPaint)
            }
            cal.add(java.util.Calendar.HOUR_OF_DAY, 1)
            tick = cal.timeInMillis; k++
        }

        // 같은 단계가 이어지는 구간을 하나의 둥근 막대로
        var i = 0
        val pad = rowH * 0.18f
        while (i < stages.size) {
            var j = i
            while (j + 1 < stages.size && stages[j + 1] == stages[i]) j++
            val r = rowOf(stages[i])
            paint.style = Paint.Style.FILL
            paint.color = colorOf(stages[i])
            val x1 = left + i * bw
            val x2 = maxOf(left + (j + 1) * bw, x1 + 3 * d)
            canvas.drawRoundRect(RectF(x1, top + r * rowH + pad, x2, top + (r + 1) * rowH - pad), 4 * d, 4 * d, paint)
            // 다음 구간과 이어주는 세로선
            if (j + 1 < stages.size) {
                val r2 = rowOf(stages[j + 1])
                paint.color = Color.parseColor("#9FB0C8"); paint.strokeWidth = 1.5f * d
                val cy1 = top + r * rowH + rowH / 2; val cy2 = top + r2 * rowH + rowH / 2
                canvas.drawLine(x2, cy1, x2, cy2, paint)
            }
            i = j + 1
        }
    }
}

/** 단계별 비율 막대 */
class PercentBarView(c: Context) : ChartBase(c) {
    var deep = 0; var light = 0; var rest = 0

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (14 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val total = (deep + light + rest).toFloat()
        if (total <= 0f) return
        val w = width.toFloat()
        var x = 0f
        paint.style = Paint.Style.FILL
        for ((v, col) in listOf(rest to C_RESTLESS, light to C_LIGHT, deep to C_DEEP)) {
            val len = w * v / total
            paint.color = col
            canvas.drawRect(x, 0f, x + len, height.toFloat(), paint)
            x += len
        }
    }
}

/** 분당 최대 소음(dB) 막대 + 감지 기준선 */
class SoundChartView(c: Context) : ChartBase(c) {
    var samples: List<Sample> = emptyList()
    var threshold = Store.DEFAULT_THRESHOLD_DB

    var baseDb = 30

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height - 18 * d
        if (samples.isEmpty()) return
        val bw = w / samples.size
        for (i in samples.indices) {
            val s = samples[i]
            paint.color = when {
                s.snore || s.db >= baseDb + 20 -> C_ORANGE
                s.db >= baseDb + 10 -> C_YELLOW
                else -> C_BAR
            }
            val bh = h * (s.db.coerceIn(0, 100) / 100f)
            canvas.drawRect(i * bw, h - bh, maxOf(i * bw + 1f, (i + 1) * bw - 0.5f), h, paint)
        }
        paint.color = Color.RED; paint.strokeWidth = 1.5f * d
        val y = h - h * (threshold / 100f)
        canvas.drawLine(0f, y, w, y, paint)
        canvas.drawText("${threshold}dB", 2 * d, y - 3 * d, textPaint)
        canvas.drawText(timeLabel(samples.first().t), 0f, height - 3 * d, textPaint)
        val end = timeLabel(samples.last().t)
        canvas.drawText(end, w - textPaint.measureText(end), height - 3 * d, textPaint)
    }
}
