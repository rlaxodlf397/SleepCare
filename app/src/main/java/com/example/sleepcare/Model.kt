package com.example.sleepcare

import android.content.Context
import java.util.Calendar
import java.util.Random

enum class Kind(val ko: String) {
    SNORE("코골이"), SPEECH("말소리"), ALARM("알람·전자음"), IMPACT("충격음"), OTHER("기타")
}

class SoundEvent(
    val t: Long, val db: Int, val kind: Kind, val prob: Float,
    var file: String, var kept: Boolean = false
)

class Snore(val t: Long, val db: Int, val prob: Float)

/** 1분 단위 측정값 */
class Sample(val t: Long, val db: Int, val moves: Int, val snore: Boolean)

class Night(
    val start: Long, var end: Long, var targetMin: Int, var alarmAt: Long,
    var fatigue: Int = -1, var vibes: Int = 0, var demo: Boolean = false
) {
    val samples = ArrayList<Sample>()
    val snores = ArrayList<Snore>()
    val minutes: Int get() = ((end - start) / 60000L).toInt()
}

class WakePlan(val alarmAt: Long, val targetMin: Int, val expectedMin: Int, val capped: Boolean)
class Debt(val minutes: Int, val nights: Int)

// ───────────────────────── 에이전트(계획·조정) ─────────────────────────
object Planner {
    val AGE_LABELS = arrayOf("청소년 (14~17세)", "청년 (18~25세)", "성인 (26~64세)", "노인 (65세 이상)")
    val AGE_RANGE_TEXT = arrayOf("8~10시간", "7~9시간", "7~9시간", "7~8시간")   // 미국 국립수면재단 권장
    private val LOW = intArrayOf(480, 420, 420, 420)
    private val HIGH = intArrayOf(600, 540, 540, 480)
    private val DEFAULT = intArrayOf(540, 480, 480, 450)
    const val STEP = 10
    const val FALL_ASLEEP_MIN = 15
    const val DEBT_NIGHTS = 7
    const val DEBT_LIMIT_MIN = 90

    fun target(c: Context): Int = Store.targetMin(c) ?: DEFAULT[Store.ageIdx(c)]

    fun setAge(c: Context, idx: Int) {
        Store.setAgeIdx(c, idx)
        Store.setTargetMin(c, DEFAULT[idx])
    }

    /** 아침 피로도 → 다음 밤 목표 수면 ±10분 */
    fun applyFatigue(c: Context, fatigue: Int): String {
        val age = Store.ageIdx(c)
        val old = target(c)
        return when (fatigue) {
            0 -> if (old - STEP < LOW[age]) "권장 범위의 끝이라 더 조정하지 않았어요."
            else { Store.setTargetMin(c, old - STEP); "개운하셨군요. 다음 밤 목표 수면을 ${STEP}분 줄였어요 (${old}분 → ${old - STEP}분)." }
            2 -> if (old + STEP > HIGH[age]) "권장 범위의 끝이라 더 조정하지 않았어요."
            else { Store.setTargetMin(c, old + STEP); "피곤하셨군요. 다음 밤 목표 수면을 ${STEP}분 늘렸어요 (${old}분 → ${old + STEP}분)." }
            else -> "목표 수면을 그대로 유지할게요."
        }
    }

    fun debt(c: Context): Debt {
        val list = Store.nights(c).filter { !it.demo }.takeLast(DEBT_NIGHTS)
        var sum = 0
        for (n in list) sum += maxOf(0, n.targetMin - SleepReport.analyze(n).asleep)
        return Debt(sum, list.size)
    }

    private fun dayKey(cal: Calendar) = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}"

    private fun deadlineAfter(c: Context, now: Long): Calendar {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        val m = Store.deadlineMin(c)
        cal.set(Calendar.HOUR_OF_DAY, m / 60); cal.set(Calendar.MINUTE, m % 60)
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now + 60 * 60000L) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal
    }

    fun isWeekend(cal: Calendar): Boolean {
        val d = cal.get(Calendar.DAY_OF_WEEK)
        return d == Calendar.SATURDAY || d == Calendar.SUNDAY
    }

    /** 수면 시작 시 알람 시각 결정: 목표 수면 vs 늦어도 일어나야 하는 시각 */
    fun wakePlan(c: Context, now: Long): WakePlan {
        val target = target(c)
        val ideal = now + (FALL_ASLEEP_MIN + target) * 60000L
        val dl = deadlineAfter(c, now)
        var dlMs = dl.timeInMillis
        if (Store.weekendShiftKey(c) == dayKey(dl)) dlMs += 60 * 60000L
        val capped = ideal > dlMs
        val at = if (capped) dlMs else ideal
        val expected = ((at - now) / 60000L).toInt() - FALL_ASLEEP_MIN
        return WakePlan(at, target, expected, capped)
    }

    /** 수면 부족이 쌓였고 내일 아침이 주말이면 true */
    fun shouldOfferWeekendShift(c: Context): Boolean {
        val now = System.currentTimeMillis()
        val dl = deadlineAfter(c, now)
        if (!isWeekend(dl) || Store.weekendShiftKey(c) == dayKey(dl)) return false
        return debt(c).minutes >= DEBT_LIMIT_MIN
    }

    fun acceptWeekendShift(c: Context) {
        val dl = deadlineAfter(c, System.currentTimeMillis())
        Store.setWeekendShiftKey(c, dayKey(dl))
    }

    /** 추천 취침 시각(분, 0~1439)과 설명 */
    fun recommendedBedtime(c: Context): Pair<Int, String> {
        val list = Store.nights(c).filter { !it.demo }.takeLast(7)
        if (list.size >= 2) {
            var sum = 0
            val cal = Calendar.getInstance()
            for (n in list) {
                cal.timeInMillis = n.start
                var m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                if (m < 12 * 60) m += 1440
                sum += m
            }
            val avg = (sum / list.size) % 1440
            return Pair(avg, "(최근 ${list.size}일 평균 취침 시각)")
        }
        val age = Store.ageIdx(c)
        val m = ((Store.deadlineMin(c) - target(c) - FALL_ASLEEP_MIN) % 1440 + 1440) % 1440
        return Pair(m, "(미국 국립수면재단 ${AGE_RANGE_TEXT[age]} 권장 기준)")
    }
}

// ───────────────────────── 리포트 분석 ─────────────────────────
class Analysis(
    val total: Int, val asleep: Int, val deep: Int, val light: Int, val restless: Int,
    val moves: Int, val fall: Int, val stages: IntArray, val score: Int
)

class SnoreStats(
    val count: Int, val perHour: Float, val avgDb: Int, val maxDb: Int, val avgProb: Int, val longest: Int
)

object SleepReport {
    /**
     * stages: 0 깊은 잠, 1 얕은 잠, 2 선잠(깨어 있거나 뒤척임)
     * 폰의 움직임·소음만으로 추정하는 값이라 실제 수면다원검사와 다릅니다.
     * "가만히 있으면 깊은 잠"으로 치면 거의 전부 깊은 잠이 되므로, 90분 수면 주기
     * (깊은 잠은 밤 초반에 몰리고 새벽으로 갈수록 줄어듦)를 함께 반영해요.
     */
    fun analyze(n: Night): Analysis {
        val sm = n.samples
        val st = IntArray(sm.size)
        var fall = 0
        for (i in sm.indices) {
            val end = minOf(i + 5, sm.size)
            var quiet = true
            for (j in i until end) if (sm[j].moves > 0) { quiet = false; break }
            if (quiet) { fall = i; break }
        }
        // 폰이 처음부터 가만히 있어도 잠드는 데는 시간이 걸리므로 최소 10분은 잠들기 전으로 봄
        if (sm.size > 60) fall = maxOf(fall, 10)
        val base = if (sm.isEmpty()) 30 else sm.map { it.db }.sorted()[sm.size / 2]
        var still = 0
        for (i in sm.indices) {
            val s = sm[i]
            if (s.moves == 0) still++ else still = 0
            if (i < fall) { st[i] = 2; continue }
            if (s.moves >= 2) { st[i] = 2; continue }
            val t = i - fall                       // 잠든 뒤 경과 분
            val cycle = t / 90
            val pos = t % 90
            val deepWindow = when (cycle) {
                0, 1 -> pos in 15..55
                2 -> pos in 15..40
                3 -> pos in 20..30
                else -> false
            }
            val calm = !s.snore && s.db < base + 8
            st[i] = if (still >= 8 && deepWindow && calm) 0 else 1
        }
        // 한 분짜리 튀는 값 정리: 얕은 잠 사이에 낀 1분짜리 깊은 잠/선잠은 얕은 잠으로
        for (i in 1 until st.size - 1) {
            if (st[i] != 1 && st[i - 1] == 1 && st[i + 1] == 1 && i >= fall) st[i] = 1
        }
        var deep = 0; var light = 0; var rest = 0
        for (i in fall until sm.size) when (st[i]) { 0 -> deep++; 1 -> light++; else -> rest++ }
        val asleep = deep + light
        var moves = 0
        for (s in sm) moves += s.moves
        val t = maxOf(1, n.targetMin)
        val dur = minOf(1f, asleep / t.toFloat())
        val deepR = if (asleep > 0) 1f - minOf(1f, Math.abs(deep / asleep.toFloat() - 0.2f) / 0.2f) else 0f
        val hrs = maxOf(asleep / 60f, 0.5f)
        val rl = 1f - minOf(1f, (moves / hrs) / 20f)
        val score = (50 * dur + 25 * deepR + 25 * rl).toInt().coerceIn(0, 100)
        return Analysis(sm.size, asleep, deep, light, rest, moves, fall, st, score)
    }

    fun snoreStats(n: Night): SnoreStats {
        val s = n.snores
        if (s.isEmpty()) return SnoreStats(0, 0f, 0, 0, 0, 0)
        var sumDb = 0; var maxDb = 0; var sumP = 0f
        for (x in s) { sumDb += x.db; maxDb = maxOf(maxDb, x.db); sumP += x.prob }
        var longest = 0; var cur = 0
        for (m in n.samples) { if (m.snore) { cur++; longest = maxOf(longest, cur) } else cur = 0 }
        val hours = maxOf(n.minutes / 60f, 0.5f)
        return SnoreStats(s.size, s.size / hours, sumDb / s.size, maxDb, (100 * sumP / s.size).toInt(), longest)
    }

    /** 시연용/샘플 밤 생성 */
    fun demoNight(endAt: Long, seed: Int): Night {
        val r = Random(seed.toLong())
        val mins = 360 + r.nextInt(150)
        val start = endAt - mins * 60000L
        val night = Night(start, endAt, 480, endAt, fatigue = -1, vibes = r.nextInt(3), demo = true)
        var snoring = 0
        for (i in 0 until mins) {
            val moveBurst = (i % 55 in 0..2) && r.nextInt(3) == 0
            val moves = if (i < 10) r.nextInt(3) else if (moveBurst) 1 + r.nextInt(3) else 0
            if (snoring > 0) snoring-- else if (i > 40 && r.nextInt(40) == 0) snoring = 3 + r.nextInt(8)
            val db = if (snoring > 0) 58 + r.nextInt(14) else 30 + r.nextInt(14)
            val t = start + i * 60000L
            night.samples.add(Sample(t, db, moves, snoring > 0))
            if (snoring > 0 && r.nextInt(3) == 0) night.snores.add(Snore(t, db, 0.5f + r.nextFloat() * 0.45f))
        }
        return night
    }
}
