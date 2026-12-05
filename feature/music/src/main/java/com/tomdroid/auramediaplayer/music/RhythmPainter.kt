package com.tomdroid.auramediaplayer.music

import android.graphics.Canvas
import android.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Draws the track and notes as anti-aliased geometry on a single forward stage. */
internal class RhythmPainter {
    private val projection = VisualProjection()
    private val mesh = StrokeMesh(2000)
    private val points = FloatArray(128)
    private val starts = BooleanArray(points.size / 2)
    private var pointCount = 0
    private var newStroke = false
    private val colors = intArrayOf(0xff4ee8ff.toInt(), 0xff46ffe1.toInt(), 0xffb0fb6f.toInt(),
        0xffffce6f.toInt(), 0xffff892b.toInt(), 0xfff584ce.toInt())
    private var pilot = 0f

    fun draw(canvas: Canvas, style: RhythmStyle, chart: RhythmFrame, sound: VisualSignal,
             time: Float, elapsed: Float, inSpace: Boolean, zoom: Float) {
        canvas.drawColor(when (style) {
            RhythmStyle.COMET -> 0xff040d1e.toInt()
            RhythmStyle.CIRCUIT -> 0xff041518.toInt()
            RhythmStyle.STEPS -> 0xff0d0821.toInt()
        })
        mesh.reset()
        projection.configure(canvas.width, canvas.height, inSpace, zoom)
        pilot += (chart.pilot - pilot) * (1f - exp(-elapsed / 48f))
        val live = sound.amplitude.height
        val impact = maxOf(chart.impact * .95f, sound.levels.onset * .84f)
        if (style == RhythmStyle.COMET) drawTunnel(canvas, chart.wave, time, live)
        for (lane in 0 until style.laneCount) {
            val color = colorFor(lane, style)
            val center = style.center(lane)
            drawLane(canvas, style, chart.wave, center, color, time, live)
            val strike = (1f - kotlin.math.abs(pilot - center) * style.laneCount / 2).coerceIn(0f, 1f) * impact
            drawKey(canvas, style, color, center, strike, live)
        }
        for (cue in chart.cues) {
            val timeToHit = cue.offsetMs / 1000f
            val ahead = timeToHit.coerceAtLeast(0f)
            val opacity = ((2.62f - ahead) / .40f).coerceIn(0f, 1f) *
                ((timeToHit + .21f) / .21f).coerceIn(0f, 1f)
            val depth = perspective(style, ahead)
            val size = (.72f + .36f * cue.strength + .30f * chart.wave.height(ahead)) * depth
            val lane = style.center(cue.lane)
            val x = laneX(style, lane, ahead) + cue.pan * .026f * ahead
            val y = laneY(style, ahead)
            val noteColor = mixColor(colorFor(cue.lane, style), colors[cue.band * colors.lastIndex / FrequencyBand.entries.lastIndex], .34f)
            marker(style, x, y, size)
            drawPath(canvas, noteColor, (209 * opacity).toInt(), 4.1f + 2.4f * cue.strength)
            if (ahead < .14f) {
                drawPath(canvas, noteColor, (62 * opacity * (1f - ahead / .14f)).toInt(), 12f)
            }
        }
        if (style == RhythmStyle.COMET) {
            val lift = .07f * live + .17f * impact
            val x = laneX(style, pilot, 0f)
            val y = laneY(style, 0f) - .11f
            begin()
            point(x - .075f - lift, y - .034f)
            point(x, y + .091f + lift * .41f)
            point(x + .075f + lift, y - .034f)
            point(x, y - .081f)
            point(x - .075f - lift, y - .034f)
            drawPath(canvas, 0xff80f5ff.toInt(), 238, 6.5f)
        }
        mesh.draw(canvas)
    }

    private fun drawLane(canvas: Canvas, style: RhythmStyle, wave: AudioWave, lane: Float, color: Int, time: Float, live: Float) {
        for (side in -1..1 step 2) {
            begin()
            for (point in 0..30) {
                val ahead = point * .087f
                val amplitude = wave.height(ahead)
                val wobble = sin(ahead * 12 - time * 5.8f + lane * 2) * (.007f + .115f * amplitude)
                val sweep = wobble * (1f - exp(-ahead * 4)) * perspective(style, ahead)
                val rim = side * .063f * perspective(style, ahead) * (1f + .45f * amplitude)
                point(laneX(style, lane, ahead) + rim + sweep, laneY(style, ahead))
            }
            drawPath(canvas, color, (88 + live * 51).toInt(), 2.8f)
        }
        // Keep the traveling peaks attached to the track even when a lane has no upcoming note.
        if (style != RhythmStyle.COMET) {
            begin()
            for (point in 0..24) {
                val ahead = point * .108f
                val peak = wave.height(ahead)
                val sway = sin(ahead * 17f - time * 7.2f + lane * 4f) * peak * .13f *
                    perspective(style, ahead) * (1f - exp(-ahead * 5))
                point(laneX(style, lane, ahead) + sway, laneY(style, ahead))
            }
            drawPath(canvas, color, (87 + live * 110).toInt(), 4.6f)
        }
    }

    private fun drawTunnel(canvas: Canvas, wave: AudioWave, time: Float, live: Float) {
        val offset = (time * 1.7f) % .35f
        for (ring in 0..8) {
            val ahead = ring * .35f - offset
            if (ahead < -.12f) continue
            val distance = (1 + maxOf(0f, ahead) * 1.58f)
            val peak = wave.height(ahead)
            val radius = (.83f + .27f * peak) / distance
            begin()
            for (vertex in 0..6) {
                val angle = (vertex * PI / 3 + PI / 6).toFloat()
                val warp = 1f + .36f * peak * sin(angle * 2 + time * 5 + ahead * 7)
                point(cos(angle) * radius * warp, .18f + sin(angle) * radius * warp * .93f)
            }
            val fade = ((ahead + .12f) / .28f).coerceIn(0f, 1f) * ((2.45f - ahead) / .5f).coerceIn(0f, 1f)
            drawPath(canvas, if (ring % 2 == 0) 0xff398ddd.toInt() else 0xff634bb9.toInt(),
                (fade * (48 + live * 45 + peak * 70) / (1f + ahead.coerceAtLeast(0f))).toInt(), 3.5f + 5.2f * peak)
        }
    }

    private fun drawKey(canvas: Canvas, style: RhythmStyle, color: Int, center: Float, strike: Float, live: Float) {
        val x = laneX(style, center, 0f)
        val y = laneY(style, 0f)
        marker(style, x, y, 1.24f + .32f * strike)
        drawPath(canvas, color, (175 + 62 * strike).toInt(), 4.3f + 4.2f * strike)
        if (strike > .02f) {
            marker(style, x, y, 1.44f + .68f * strike + .20f * live)
            drawPath(canvas, color, (135 * strike).toInt(), 4.5f)
        }
    }

    private fun marker(style: RhythmStyle, x: Float, y: Float, scale: Float) {
        begin()
        when (style) {
            RhythmStyle.STEPS -> {
                point(x, y + .078f * scale)
                point(x + .10f * scale, y)
                point(x, y - .078f * scale)
                point(x - .10f * scale, y)
                point(x, y + .078f * scale)
                beginStroke()
                point(x - .031f * scale, y - .011f * scale)
                point(x, y + .026f * scale)
                point(x + .031f * scale, y - .011f * scale)
            }
            RhythmStyle.COMET -> {
                point(x - .128f * scale, y - .065f * scale)
                point(x - .128f * scale, y + .052f * scale)
                point(x - .078f * scale, y + .100f * scale)
                point(x + .078f * scale, y + .100f * scale)
                point(x + .128f * scale, y + .052f * scale)
                point(x + .128f * scale, y - .065f * scale)
            }
            RhythmStyle.CIRCUIT -> {
                val w = .067f * scale
                val h = .048f * scale
                point(x - w, y - h)
                point(x - w, y + h)
                point(x + w, y + h)
                point(x + w, y - h)
                point(x - w, y - h)
            }
        }
    }

    private fun laneX(style: RhythmStyle, lane: Float, ahead: Float) = lane * perspective(style, ahead) *
        if (style == RhythmStyle.COMET) .83f else if (style == RhythmStyle.CIRCUIT) .99f else 1f

    private fun laneY(style: RhythmStyle, ahead: Float) = when (style) {
        RhythmStyle.COMET -> .54f - 1.15f * perspective(style, ahead)
        RhythmStyle.CIRCUIT -> -.57f + .40f * ahead
        RhythmStyle.STEPS -> -.53f + .43f * ahead
    }

    private fun perspective(style: RhythmStyle, ahead: Float) = when (style) {
        RhythmStyle.COMET -> 1f / (1f + 1.48f * ahead)
        RhythmStyle.CIRCUIT -> 1f - .23f * ahead
        RhythmStyle.STEPS -> 1f - .15f * ahead
    }

    private fun colorFor(lane: Int, style: RhythmStyle) = colors[lane * colors.lastIndex / (style.laneCount - 1)]

    private fun mixColor(from: Int, to: Int, fraction: Float): Int {
        fun channel(first: Int, second: Int) = (first + fraction * (second - first)).toInt()
        return Color.rgb(channel(Color.red(from), Color.red(to)), channel(Color.green(from), Color.green(to)),
            channel(Color.blue(from), Color.blue(to)))
    }

    private fun begin() {
        pointCount = 0
        beginStroke()
    }

    private fun beginStroke() {
        newStroke = true
    }

    private fun point(x: Float, y: Float) {
        starts[pointCount] = newStroke
        points[pointCount * 2] = x
        points[pointCount * 2 + 1] = y
        pointCount++
        newStroke = false
    }

    private fun drawPath(canvas: Canvas, color: Int, opacity: Int, width: Float) {
        if (opacity <= 0) return
        val scale = canvas.height / 1280f
        mesh.begin(color, opacity / 255f, (width * scale).coerceAtLeast(1.1f), 0f)
        for (index in 0 until pointCount) {
            if (starts[index]) projection.start()
            projection.line(mesh, points[index * 2], points[index * 2 + 1], 1f)
        }
    }
}
