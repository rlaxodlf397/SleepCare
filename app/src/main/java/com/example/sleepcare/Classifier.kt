package com.example.sleepcare

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

class Result(val kind: Kind, val prob: Float, val probs: Map<Kind, Float>)

interface Classifier {
    val status: String
    val usesModel: Boolean
    fun classify(w: ShortArray): Result
}

object Classifiers {
    @Volatile private var inst: Classifier? = null

    fun get(c: Context): Classifier =
        inst ?: synchronized(this) { inst ?: build(c.applicationContext).also { inst = it } }

    private fun build(c: Context): Classifier {
        val name = c.assets.list("")?.firstOrNull { it.endsWith(".tflite") }
            ?: return RuleClassifier("규칙 기반 (assets 폴더에 모델 파일이 없어요)")
        return try {
            val bytes = c.assets.open(name).use { it.readBytes() }
            val mb = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            mb.put(bytes); mb.rewind()
            val itp = Interpreter(mb, Interpreter.Options().setNumThreads(2))
            val inLen = itp.getInputTensor(0).shape().fold(1) { a, b -> a * b }
            val outLen = itp.getOutputTensor(0).shape().fold(1) { a, b -> a * b }
            val labels = c.assets.open("yamnet_label_list.txt").use {
                it.readBytes().toString(Charsets.UTF_8).lines().filter { s -> s.isNotBlank() }
            }
            if (outLen != labels.size) {
                RuleClassifier("규칙 기반 (다른 종류의 모델이에요: 입력 $inLen, 출력 $outLen). classification-tflite 버전이 필요해요")
            } else YamnetClassifier(itp, labels, inLen, outLen)
        } catch (e: Throwable) {
            RuleClassifier("규칙 기반 (모델 오류 [${e.javaClass.simpleName}])")
        }
    }
}

/** YAMNet(AudioSet 521개 클래스) → 코골이/말소리/알람/충격음 묶음 */
class YamnetClassifier(
    private val itp: Interpreter, labels: List<String>, private val inLen: Int, private val outLen: Int
) : Classifier {
    override val usesModel = true
    override val status = "YAMNet 딥러닝 모델 사용 중"

    private val groups: Map<Kind, IntArray> = mapOf(
        Kind.SNORE to idx(labels, "Snoring"),
        Kind.SPEECH to idx(labels, "Speech", "Child speech", "Conversation", "Narration", "Babbling", "Whispering", "Shout", "Yell"),
        Kind.ALARM to idx(labels, "Alarm", "Telephone bell", "Smoke detector", "Siren", "Beep", "Buzzer", "Ringtone", "Doorbell"),
        Kind.IMPACT to idx(labels, "Bang", "Slam", "Thump", "Knock", "Door", "Smash", "Glass", "Clapping")
    )
    private val inBuf = ByteBuffer.allocateDirect(inLen * 4).order(ByteOrder.nativeOrder())
    private val outBuf = ByteBuffer.allocateDirect(outLen * 4).order(ByteOrder.nativeOrder())
    private val scores = FloatArray(outLen)

    private fun idx(labels: List<String>, vararg prefixes: String): IntArray =
        labels.indices.filter { i -> prefixes.any { labels[i].startsWith(it) } }.toIntArray()

    @Synchronized override fun classify(w: ShortArray): Result {
        inBuf.rewind()
        val off = w.size - inLen
        for (i in 0 until inLen) {
            val k = off + i
            inBuf.putFloat(if (k >= 0) w[k] / 32768f else 0f)
        }
        outBuf.rewind()
        itp.run(inBuf, outBuf)
        outBuf.rewind()
        outBuf.asFloatBuffer().get(scores)
        val probs = HashMap<Kind, Float>()
        var best = Kind.OTHER; var bestP = 0f
        for ((k, ids) in groups) {
            var p = 0f
            for (i in ids) if (scores[i] > p) p = scores[i]
            probs[k] = p
            if (p > bestP) { bestP = p; best = k }
        }
        if (bestP < 0.25f) { best = Kind.OTHER; bestP = 1f - bestP }
        return Result(best, bestP, probs)
    }
}

/** 모델이 없을 때의 간단한 규칙 기반 판단 */
class RuleClassifier(override val status: String) : Classifier {
    override val usesModel = false

    override fun classify(w: ShortArray): Result {
        var zc = 0; var sum = 0.0; var peak = 0
        for (i in w.indices) {
            val v = w[i].toInt()
            sum += v.toDouble() * v
            if (abs(v) > peak) peak = abs(v)
            if (i > 0 && (v >= 0) != (w[i - 1] >= 0)) zc++
        }
        val rms = sqrt(sum / maxOf(1, w.size)) + 1e-6
        val zcr = zc / maxOf(1, w.size).toFloat()
        val crest = peak / rms
        val kind = when {
            crest > 7 -> Kind.IMPACT
            zcr > 0.30f -> Kind.ALARM
            zcr > 0.12f -> Kind.SPEECH
            else -> Kind.SNORE
        }
        return Result(kind, 0.5f, mapOf(kind to 0.5f))
    }
}
