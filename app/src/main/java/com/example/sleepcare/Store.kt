package com.example.sleepcare

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Store {
    const val DEFAULT_THRESHOLD_DB = 55
    const val MIN_THRESHOLD_DB = 35
    const val MAX_THRESHOLD_DB = 80
    const val AUTO_STEP_DB = 2
    val LEVEL_NAMES = arrayOf("개입 안 함", "약함", "보통", "강함")

    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("sleepcare", Context.MODE_PRIVATE)

    // ── 설정 ──
    fun thresholdDb(c: Context) = sp(c).getInt("threshold", DEFAULT_THRESHOLD_DB)
    fun setThresholdDb(c: Context, v: Int) =
        sp(c).edit().putInt("threshold", v.coerceIn(MIN_THRESHOLD_DB, MAX_THRESHOLD_DB)).apply()
    fun autoAlarm(c: Context) = sp(c).getBoolean("autoAlarm", true)
    fun setAutoAlarm(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoAlarm", v).apply()
    fun autoBackground(c: Context) = sp(c).getBoolean("autoBg", false)
    fun setAutoBackground(c: Context, v: Boolean) = sp(c).edit().putBoolean("autoBg", v).apply()
    fun demo(c: Context) = sp(c).getBoolean("demo", false)
    fun setDemo(c: Context, v: Boolean) = sp(c).edit().putBoolean("demo", v).apply()
    fun consent(c: Context) = sp(c).getBoolean("consent", false)
    fun setConsent(c: Context, v: Boolean) = sp(c).edit().putBoolean("consent", v).apply()
    fun ageIdx(c: Context) = sp(c).getInt("age", 2)
    fun setAgeIdx(c: Context, v: Int) = sp(c).edit().putInt("age", v).apply()
    fun targetMin(c: Context): Int? = if (sp(c).contains("target")) sp(c).getInt("target", 480) else null
    fun setTargetMin(c: Context, v: Int) = sp(c).edit().putInt("target", v).apply()
    fun deadlineMin(c: Context) = sp(c).getInt("deadline", 7 * 60 + 30)
    fun setDeadlineMin(c: Context, v: Int) = sp(c).edit().putInt("deadline", v).apply()
    fun vibeLevel(c: Context) = sp(c).getInt("vibe", 1)
    fun setVibeLevel(c: Context, v: Int) = sp(c).edit().putInt("vibe", v.coerceIn(0, 3)).apply()
    fun weekendShiftKey(c: Context): String = sp(c).getString("weekendShift", "") ?: ""
    fun setWeekendShiftKey(c: Context, v: String) = sp(c).edit().putString("weekendShift", v).apply()
    /** 아침 질문(피로도/진동 세기)에 아직 답하지 않은 마지막 밤의 시작 시각 (0이면 없음) */
    fun pendingMorning(c: Context) = sp(c).getLong("pendingMorning", 0L)
    fun setPendingMorning(c: Context, v: Long) = sp(c).edit().putLong("pendingMorning", v).apply()

    // ── 수면 기록 ──
    fun nights(c: Context): MutableList<Night> {
        val out = ArrayList<Night>()
        try {
            val arr = JSONArray(sp(c).getString("nights", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val n = Night(
                    o.getLong("start"), o.getLong("end"), o.getInt("target"), o.getLong("alarm"),
                    o.optInt("fat", -1), o.optInt("vibes", 0), o.optBoolean("demo", false)
                )
                val sa = o.getJSONArray("samples")
                for (j in 0 until sa.length()) {
                    val a = sa.getJSONArray(j)
                    n.samples.add(Sample(a.getLong(0), a.getInt(1), a.getInt(2), a.getInt(3) == 1))
                }
                val na = o.getJSONArray("snores")
                for (j in 0 until na.length()) {
                    val a = na.getJSONArray(j)
                    n.snores.add(Snore(a.getLong(0), a.getInt(1), a.getDouble(2).toFloat()))
                }
                out.add(n)
            }
        } catch (e: Exception) { /* 손상된 기록은 무시 */ }
        return out
    }

    fun saveNights(c: Context, list: List<Night>) {
        val arr = JSONArray()
        for (n in list.takeLast(60)) {
            val o = JSONObject()
            o.put("start", n.start); o.put("end", n.end); o.put("target", n.targetMin)
            o.put("alarm", n.alarmAt); o.put("fat", n.fatigue); o.put("vibes", n.vibes); o.put("demo", n.demo)
            val sa = JSONArray()
            for (s in n.samples) sa.put(JSONArray().put(s.t).put(s.db).put(s.moves).put(if (s.snore) 1 else 0))
            o.put("samples", sa)
            val na = JSONArray()
            for (s in n.snores) na.put(JSONArray().put(s.t).put(s.db).put(s.prob.toDouble()))
            o.put("snores", na)
            arr.put(o)
        }
        sp(c).edit().putString("nights", arr.toString()).apply()
    }

    fun addNight(c: Context, n: Night) {
        val l = nights(c); l.add(n); l.sortBy { it.start }; saveNights(c, l)
    }

    fun clearNights(c: Context) = sp(c).edit().remove("nights").remove("pendingMorning").apply()

    fun addDemoNights(c: Context) {
        val l = nights(c)
        val now = System.currentTimeMillis()
        for (i in 5 downTo 1) {
            val n = SleepReport.demoNight(now - i * 24 * 3600000L, i * 17)
            n.fatigue = i % 3
            l.add(n)
        }
        l.sortBy { it.start }
        saveNights(c, l)
    }

    // ── 감지된 소리 목록 ──
    fun events(c: Context): MutableList<SoundEvent> {
        val out = ArrayList<SoundEvent>()
        try {
            val arr = JSONArray(sp(c).getString("events", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(SoundEvent(
                    o.getLong("t"), o.getInt("db"), Kind.valueOf(o.getString("kind")),
                    o.getDouble("p").toFloat(), o.getString("f"), o.optBoolean("k", false)
                ))
            }
        } catch (e: Exception) { }
        return out
    }

    private fun saveEvents(c: Context, l: List<SoundEvent>) {
        val arr = JSONArray()
        for (e in l.takeLast(200)) {
            arr.put(JSONObject().put("t", e.t).put("db", e.db).put("kind", e.kind.name)
                .put("p", e.prob.toDouble()).put("f", e.file).put("k", e.kept))
        }
        sp(c).edit().putString("events", arr.toString()).apply()
    }

    @Synchronized fun addEvent(c: Context, e: SoundEvent) { val l = events(c); l.add(e); saveEvents(c, l) }

    @Synchronized fun deleteEvent(c: Context, e: SoundEvent) {
        val l = events(c).filter { it.t != e.t }
        File(e.file).delete()
        saveEvents(c, l)
    }

    /** 녹음을 암호화해서 보관 */
    @Synchronized fun keepEvent(c: Context, e: SoundEvent): Boolean {
        return try {
            val src = File(e.file)
            val dir = File(c.filesDir, "kept"); dir.mkdirs()
            val dst = File(dir, "${e.t}.enc")
            dst.writeBytes(encrypt(src.readBytes()))
            src.delete()
            val l = events(c)
            for (x in l) if (x.t == e.t) { x.file = dst.path; x.kept = true }
            saveEvents(c, l)
            true
        } catch (ex: Exception) { false }
    }

    /** 재생 가능한 wav 파일 (보관된 것은 복호화해서 임시 파일로) */
    fun playable(c: Context, e: SoundEvent): File? {
        return try {
            if (!e.kept) File(e.file).takeIf { it.exists() }
            else {
                val f = File(c.cacheDir, "play.wav")
                f.writeBytes(decrypt(File(e.file).readBytes())); f
            }
        } catch (ex: Exception) { null }
    }

    /** 저장하지 않은 녹음은 앱 종료 시 삭제 */
    @Synchronized fun purgeUnsaved(c: Context) {
        val l = events(c)
        val keep = ArrayList<SoundEvent>()
        for (e in l) if (e.kept) keep.add(e) else File(e.file).delete()
        saveEvents(c, keep)
    }

    fun clearAll(c: Context) {
        File(c.filesDir, "kept").deleteRecursively()
        c.cacheDir.listFiles()?.forEach { it.delete() }
        sp(c).edit().clear().apply()
    }

    // ── 암호화 (AndroidKeyStore, AES/GCM) ──
    private const val ALIAS = "sleepcare_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null)
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return g.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(plain)
    }

    private fun decrypt(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return c.doFinal(data, 12, data.size - 12)
    }
}

/** 에이전트 판단 기록 */
object AgentLog {
    private val fmt = SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA)

    @Synchronized fun add(c: Context, msg: String) {
        val sp = c.applicationContext.getSharedPreferences("sleepcare_log", Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString("log", "[]")) } catch (e: Exception) { JSONArray() }
        arr.put(fmt.format(Date()) + "  " + msg)
        val out = JSONArray()
        val from = maxOf(0, arr.length() - 100)
        for (i in from until arr.length()) out.put(arr.get(i))
        sp.edit().putString("log", out.toString()).apply()
    }

    /** 최신순 */
    fun all(c: Context): List<String> {
        val sp = c.applicationContext.getSharedPreferences("sleepcare_log", Context.MODE_PRIVATE)
        val out = ArrayList<String>()
        try {
            val arr = JSONArray(sp.getString("log", "[]"))
            for (i in arr.length() - 1 downTo 0) out.add(arr.getString(i))
        } catch (e: Exception) { }
        return out
    }
}
