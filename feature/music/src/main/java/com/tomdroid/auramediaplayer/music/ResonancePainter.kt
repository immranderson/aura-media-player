package com.tomdroid.auramediaplayer.music

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.xr.runtime.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Tilted, braided rings suspended in depth, with a fixed viewing origin. */
internal class ResonancePainter {
    private val projection = VisualProjection()
    private val mesh = StrokeMesh(2600)
    private val backdrop = Paint()
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(151, 182, 234)
        strokeCap = Paint.Cap.ROUND
    }
    private val stars = FloatArray(2600)
    private var width = 0
    private var height = 0

    fun draw(canvas: Canvas, signal: VisualSignal, surround: Boolean, zoom: Float, time: Float, rhythm: RhythmFrame) {
        drawSky(canvas, signal.levels.high)
        projection.configure(canvas.width, canvas.height, surround, zoom)
        mesh.reset()
        val density = canvas.height / 1280f
        val first = if (surround) -1 else 1
        for (direction in first..1 step 2) {
            for (index in 9 downTo 0) {
                val phase = index * .63f + time * .10f + direction * .4f
                val center = Vector3(.52f * sin(phase * .9f + index * .18f),
                    .32f * cos(phase + index * .12f), 2.9f + index * 1.85f)
                val normal = Vector3(.24f * sin(phase), .32f * cos(phase * .82f), 1f).toNormalized()
                val axis = Vector3(normal.z, 0f, -normal.x).toNormalized()
                val across = normal cross axis
                val power = rhythm.wave.height((center.z - 2.9f) / 8.7f)
                val localPower = maxOf(power, signal.amplitude.height * (.48f - index * .03f))
                val radius = 2.15f + .25f * sin(phase) + .45f * localPower + .24f * signal.levels.bass
                val fade = 1f / (1f + index * .16f)
                val hue = (237f + 49f * sin(index * .58f + phase * .8f)).coerceIn(185f, 285f)
                val ink = Color.HSVToColor(floatArrayOf(hue, .73f, 1f))
                for (braid in 0..1) {
                    val color = if (braid == 0) ink else 0xffffaa53.toInt()
                    val opacity = if (braid == 0) fade * (.88f + .10f * localPower) else fade * .64f
                    val strokeWidth = if (braid == 0) 2.9f + localPower * 3.5f else 1.65f + localPower * 2f
                    val halo = if (braid == 0) (12f + 14f * localPower) * fade else 3.6f * fade
                    mesh.begin(color, opacity, strokeWidth * density, halo * density)
                    projection.start()
                    val segments = if (index < 3) 64 else 44
                    for (step in 0..segments) {
                        val angle = step.toFloat() * TAU / segments
                        val fold = (.04f + .19f * signal.levels.mid + .12f * localPower) * sin(3f * angle + phase)
                        val harmonics = (.018f + .070f * signal.levels.high) * sin(9f * angle - phase) +
                            .13f * signal.contour.second * sin(4f * angle + phase)
                        val twist = .061f * sin(5f * angle + phase + time * .44f)
                        val r = radius * (1f + fold + harmonics + if (braid == 0) twist else -twist - .045f)
                        val a = r * cos(angle)
                        val b = r * sin(angle)
                        projection.line(mesh, (center.x + a * axis.x + b * across.x) * direction,
                            center.y + a * axis.y + b * across.y,
                            (center.z + a * axis.z + b * across.z) * direction)
                    }
                }
            }
        }
        mesh.draw(canvas)
    }

    private fun drawSky(canvas: Canvas, high: Float) {
        if (canvas.width != width || canvas.height != height) {
            width = canvas.width
            height = canvas.height
            backdrop.shader = LinearGradient(0f, height * .15f, width * .65f, height * .83f,
                intArrayOf(0xff060715.toInt(), 0xff151034.toInt(), 0xff070e26.toInt(), 0xff040612.toInt()),
                floatArrayOf(0f, .41f, .57f, 1f), Shader.TileMode.CLAMP)
            val random = Random(413)
            for (index in stars.indices step 2) {
                stars[index] = random.nextFloat() * width
                stars[index + 1] = random.nextFloat() * height
            }
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backdrop)
        starPaint.strokeWidth = (height * .00135f).coerceAtLeast(1f)
        starPaint.alpha = (101f + 56f * high).toInt()
        canvas.drawPoints(stars, starPaint)
    }

    private companion object {
        val TAU = (2 * PI).toFloat()
    }
}
