package com.example.sleepcare

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    fun write(f: File, pcm: ShortArray, rate: Int = 16000) {
        val bb = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + pcm.size * 2)
        bb.put("WAVE".toByteArray()); bb.put("fmt ".toByteArray()); bb.putInt(16)
        bb.putShort(1); bb.putShort(1); bb.putInt(rate); bb.putInt(rate * 2)
        bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(pcm.size * 2)
        for (s in pcm) bb.putShort(s)
        f.writeBytes(bb.array())
    }
}

/** 마이크로 소음(dB)을 감시하고, 기준을 넘으면 10초 녹음 → 소리 종류 판단 */
class AudioMonitor(private val ctx: Context, private val cb: Callback) {
    interface Callback {
        fun onLevel(db: Float)
        fun onEvent(ev: SoundEvent)
        fun onState(msg: String)
    }

    companion object {
        const val RATE = 16000
        const val CHUNK = 1600            // 0.1초
        const val CLIP_SECONDS = 10
        const val WINDOW = 15600          // YAMNet 입력 길이(0.975초)
    }

    @Volatile var running = false
    @Volatile var paused = false
    @Volatile var recordEnabled = true
    @Volatile var thresholdDb = Store.DEFAULT_THRESHOLD_DB
    @Volatile var quietUntil = 0L
    @Volatile var cooldownMs = 30_000L
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "AudioMonitor").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(1500)
        thread = null
    }

    private fun loop() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) { cb.onState("버퍼 크기 오류 ($minBuf)"); running = false; return }
        val rec: AudioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, RATE * 2)
            )
        } catch (e: Exception) {
            cb.onState("마이크 초기화 실패 (권한 또는 다른 앱이 사용 중)"); running = false; return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            cb.onState("마이크 초기화 실패 (권한 또는 다른 앱이 사용 중)"); rec.release(); running = false; return
        }
        try { rec.startRecording() } catch (e: Exception) {
            cb.onState("마이크 연결 실패 (${e.javaClass.simpleName})"); rec.release(); running = false; return
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            cb.onState("녹음 시작이 거부됨 (마이크 차단 설정 확인)"); rec.release(); running = false; return
        }
        cb.onState("마이크 감시 중")

        val classifier = Classifiers.get(ctx)
        val chunk = ShortArray(CHUNK)
        var clip: ShortArray? = null
        var clipLen = 0
        var peak = 0f
        var cooldownUntil = 0L
        var silentSince = 0L
        var silentReported = false

        while (running) {
            val n = rec.read(chunk, 0, chunk.size)
            if (n < 0) { cb.onState("읽기 오류 ($n)"); break }
            if (n == 0) continue

            var sum = 0.0
            for (i in 0 until n) sum += chunk[i].toDouble() * chunk[i]
            val rms = Math.sqrt(sum / n)
            val db = if (rms < 1.0) 0f else (20 * Math.log10(rms / 32768.0) + 90).toFloat().coerceIn(0f, 100f)
            cb.onLevel(db)

            val now = System.currentTimeMillis()
            // 마이크가 계속 무음이면 알림 (다른 앱이 마이크를 점유한 경우 등)
            if (rms < 0.5) {
                if (silentSince == 0L) silentSince = now
                if (!silentReported && now - silentSince > 60_000L) {
                    silentReported = true
                    cb.onState("60초 동안 마이크 입력이 없었어요 (폰에서 다른 소리(알람·음악·알림)가 재생 중이거나 마이크가 차단됐을 수 있어요)")
                }
            } else { silentSince = 0L; if (silentReported) { silentReported = false; cb.onState("마이크 감시 중") } }

            if (clip == null && recordEnabled && !paused && now >= quietUntil &&
                now >= cooldownUntil && db >= thresholdDb
            ) {
                clip = ShortArray(RATE * CLIP_SECONDS); clipLen = 0; peak = 0f
            }
            val c = clip
            if (c != null) {
                val take = minOf(n, c.size - clipLen)
                System.arraycopy(chunk, 0, c, clipLen, take)
                clipLen += take
                if (db > peak) peak = db
                if (clipLen >= c.size) {
                    clip = null
                    cooldownUntil = now + cooldownMs
                    finishClip(c, peak, now, classifier)
                }
            }
        }
        try { rec.stop() } catch (e: Exception) { }
        rec.release()
        running = false
    }

    private fun finishClip(pcm: ShortArray, peak: Float, t: Long, classifier: Classifier) {
        try {
            // 가장 큰 구간(약 1초)을 골라 판단
            var bestStart = 0; var bestE = -1.0
            var s = 0
            while (s + WINDOW <= pcm.size) {
                var e = 0.0
                for (i in s until s + WINDOW step 4) e += pcm[i].toDouble() * pcm[i]
                if (e > bestE) { bestE = e; bestStart = s }
                s += CHUNK
            }
            val window = pcm.copyOfRange(bestStart, minOf(pcm.size, bestStart + WINDOW))
            val r = classifier.classify(window)
            val f = File(ctx.cacheDir, "clip_$t.wav")
            Wav.write(f, pcm)
            cb.onEvent(SoundEvent(t, peak.toInt(), r.kind, r.prob, f.path))
        } catch (e: Exception) {
            cb.onState("녹음 처리 오류 (${e.javaClass.simpleName})")
        }
    }
}
