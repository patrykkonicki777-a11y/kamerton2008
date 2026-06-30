package com.example.tuner432

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Współdzielone ID sesji audio (usługa -> wizualizator w UI). */
object AudioSession {
    @Volatile var id = 0
}

/**
 * Prawdziwa cymatyka: pole fali stojącej na okrągłej płycie (figura Chladniego).
 * Jasność = |suma cos(m·θ)·cos(n·π·r)|, ciemne linie = węzły.
 * Liczba węzłów (m,n) rośnie z dominującą częstotliwością -> wzór zmienia się jak realne cymatics.
 */
class CymaticsView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private val nb = 56
    private val bands = FloatArray(nb)

    private val g = 96
    private lateinit var rNorm: FloatArray
    private lateinit var theta: FloatArray
    private lateinit var inside: BooleanArray
    private lateinit var pixels: IntArray
    private var field: Bitmap? = null

    private val bg = 0xFF05070E.toInt()
    private var phase = 0f

    private val clip = Path()
    private val dst = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun updateFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins < nb) return
        val per = bins / nb
        for (i in 0 until nb) {
            var m = 0f
            val start = i * per
            for (j in 0 until per) {
                val idx = (start + j) * 2
                if (idx + 1 < fft.size) {
                    val re = fft[idx].toFloat()
                    val im = fft[idx + 1].toFloat()
                    m += hypot(re, im)
                }
            }
            m /= per
            var v = (m / 90f).coerceIn(0f, 1f)
            v = sqrt(v)
            bands[i] = max(v, bands[i] * 0.84f)
        }
        postInvalidate()
    }

    fun decayIdle() {
        for (i in 0 until nb) bands[i] *= 0.90f
        postInvalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val r = 28f
        clip.reset()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)

        rNorm = FloatArray(g * g)
        theta = FloatArray(g * g)
        inside = BooleanArray(g * g)
        pixels = IntArray(g * g)
        for (j in 0 until g) {
            val y = (j + 0.5f) / g * 2f - 1f
            for (i in 0 until g) {
                val x = (i + 0.5f) / g * 2f - 1f
                val idx = j * g + i
                val rr = hypot(x, y)
                inside[idx] = rr <= 1f
                rNorm[idx] = rr.coerceAtMost(1f)
                theta[idx] = atan2(y, x)
            }
        }
        field = Bitmap.createBitmap(g, g, Bitmap.Config.ARGB_8888)
    }

    private fun colorFor(t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        val r: Int; val gg: Int; val b: Int
        if (u < 0.55f) {
            val k = u / 0.55f
            r = (5 + (40 - 5) * k).toInt()
            gg = (7 + (86 - 7) * k).toInt()
            b = (14 + (220 - 14) * k).toInt()
        } else {
            val k = (u - 0.55f) / 0.45f
            r = (40 + (225 - 40) * k).toInt()
            gg = (86 + (238 - 86) * k).toInt()
            b = (220 + (255 - 220) * k).toInt()
        }
        return (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bmp = field ?: return

        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(bg)

        // statystyki widma
        var sum = 0f; var peak = 0; var peakV = 0f
        val half = nb / 2
        for (i in 0 until nb) {
            sum += bands[i]
            if (i < half && bands[i] > peakV) { peakV = bands[i]; peak = i }
        }
        val energy = sum / nb
        val pf = peak.toFloat() / half

        val m0 = (3 + pf * 11f).toInt().coerceIn(3, 14)
        val n0 = (2 + pf * 6f).toInt().coerceIn(2, 8)
        val m1 = m0 + 3; val n1 = n0 + 1
        val m2 = m0 + 6; val n2 = n0 + 2
        val e0 = max(peakV, energy)
        val e1 = bands[half / 2]
        val e2 = bands[nb - 6]
        val norm = (e0 + e1 + e2 + 0.001f).toDouble()
        phase += 0.05f
        val ph = phase.toDouble()

        for (idx in 0 until g * g) {
            if (!inside[idx]) { pixels[idx] = bg; continue }
            val th = theta[idx].toDouble()
            val rr = rNorm[idx].toDouble()
            val f =
                e0 * Math.cos(m0 * th + ph) * Math.cos(n0 * Math.PI * rr) +
                e1 * Math.cos(m1 * th) * Math.cos(n1 * Math.PI * rr) +
                e2 * Math.cos(m2 * th - ph) * Math.cos(n2 * Math.PI * rr)
            var t = Math.abs(f) / norm
            t = Math.pow(t, 0.7)
            // przyciemnienie przy krawędzi (jak na płycie)
            val edge = 1.0 - 0.35 * rr
            pixels[idx] = colorFor((t * edge).toFloat())
        }
        bmp.setPixels(pixels, 0, g, 0, 0, g, g)

        val side = min(w, h)
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        dst.set(left, top, left + side, top + side)
        canvas.drawBitmap(bmp, null, dst, bmpPaint)

        canvas.restore()
    }
}
