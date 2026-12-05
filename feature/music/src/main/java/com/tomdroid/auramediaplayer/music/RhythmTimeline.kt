package com.tomdroid.auramediaplayer.music

import kotlin.math.exp

internal data class TimedAudioFrame(val time: Long, val audio: AudioFrame)

internal enum class RhythmStyle(val laneCount: Int) {
    COMET(3), CIRCUIT(6), STEPS(4);

    fun lane(range: FrequencyRange): Int = when (this) {
        COMET -> range.ordinal / 2
        CIRCUIT -> range.ordinal
        STEPS -> when (range) {
            FrequencyRange.SUB, FrequencyRange.BASS -> 0
            FrequencyRange.LOW_MID, FrequencyRange.MID -> 1
            FrequencyRange.PRESENCE -> 2
            FrequencyRange.AIR -> 3
        }
    }

    fun center(lane: Int): Float = (2f * lane + 1f) / laneCount - 1f
}

internal data class RhythmCue(val offsetMs: Long, val lane: Int, val strength: Float, val pan: Float, val band: Int = 0)

internal data class RhythmFrame(val cues: List<RhythmCue>, val pilot: Float, val impact: Float,
    val fronts: List<RhythmCue> = emptyList(),
    val wave: AudioWave = AudioWave.Silent,
) {
    companion object { val Quiet = RhythmFrame(emptyList(), 0f, 0f) }
}

internal const val RHYTHM_LEAD_MS = 2600L
internal const val WAVE_FRONT_LIMIT = 4

/** Use decoded lookahead for the approaching notes. The zero crossing is always the audible playhead. */
internal fun rhythmFrame(history: List<TimedAudioFrame>, position: Long, style: RhythmStyle): RhythmFrame {
    val cues = mutableListOf<RhythmCue>()
    val fronts = arrayOfNulls<RhythmCue>(WAVE_FRONT_LIMIT)
    val frontBandCount = FrequencyBand.entries.size
    val strongest = IntArray(style.laneCount)
    val laneReadyAt = LongArray(style.laneCount) { Long.MIN_VALUE }
    var latest: RhythmCue? = null
    var next: RhythmCue? = null
    var impact = 0f
    for ((time, audio) in history) {
        val offset = time - position
        if (offset !in -1000L..RHYTHM_LEAD_MS) continue
        strongest.fill(-1)
        for (band in FrequencyBand.entries.indices) {
            if (audio.attacks[band] <= 0f) continue
            val lane = style.lane(FrequencyBand.entries[band].range)
            if (time < laneReadyAt[lane]) continue
            val previousBand = strongest[lane]
            if (previousBand < 0 || audio.attacks[band] > audio.attacks[previousBand]) strongest[lane] = band
        }
        for (lane in strongest.indices) {
            val band = strongest[lane]
            if (band < 0) continue
            laneReadyAt[lane] = time + 140L
            val left = audio.spectrum.left[band]
            val right = audio.spectrum.right[band]
            val cue = RhythmCue(offset, lane, audio.attacks[band], (right - left) / (left + right + .001f), band)
            if (offset >= -210L) cues += cue
            if (offset >= -280L) {
                val bucket = ((offset + 280L) * WAVE_FRONT_LIMIT / (RHYTHM_LEAD_MS + 281L)).toInt()
                val previous = fronts[bucket]
                // Prefer the closest front at the playhead and stronger, lower-frequency transients farther out.
                fun score(note: RhythmCue): Float = note.strength * (1f - .25f * note.band / frontBandCount) -
                    if (bucket == 0) .0008f * kotlin.math.abs(note.offsetMs) else 0f
                if (previous == null || score(cue) > score(previous)) fronts[bucket] = cue
            }
            if (offset <= 0L) {
                val last = latest
                if (last == null || offset > last.offsetMs || offset == last.offsetMs && cue.strength > last.strength) latest = cue
                impact = maxOf(impact, cue.strength * exp(offset / 110f))
            } else {
                val upcoming = next
                if (upcoming == null || offset < upcoming.offsetMs || offset == upcoming.offsetMs && cue.strength > upcoming.strength) next = cue
            }
        }
    }
    val lastLane = latest?.let { style.center(it.lane) } ?: 0f
    val soon = next
    val pilot = if (soon == null) lastLane else {
        val runway = (soon.offsetMs - (latest?.offsetMs ?: -260L)).coerceIn(1L, 260L)
        val t = (1f - soon.offsetMs.toFloat() / runway).coerceIn(0f, 1f)
        lastLane + (style.center(soon.lane) - lastLane) * t * t * (3f - 2f * t)
    }
    return RhythmFrame(cues, pilot, impact, fronts.filterNotNull(), AudioWave.from(history, position))
}
