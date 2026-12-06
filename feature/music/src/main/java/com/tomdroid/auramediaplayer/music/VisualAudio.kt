package com.tomdroid.auramediaplayer.music

internal fun List<TimedAudioFrame>.audioAt(position: Long): AudioFrame =
    lastOrNull { position - it.time in -10L..100L }?.audio ?: AudioFrame.Quiet

/** Main-thread Media3 clock sampled alongside immutable DSP history for the render thread. */
internal data class VisualAudio(
    val position: Long,
    val sampledAt: Long,
    val duration: Long,
    val playing: Boolean,
    val idle: Boolean,
    val live: List<TimedAudioFrame>,
    val preview: List<TimedAudioFrame>,
    val intensity: MotionIntensity = MotionIntensity.Standard,
) {
    fun positionAt(frameTime: Long): Long {
        if (!playing) return position
        val age = ((frameTime - sampledAt) / 1_000_000L).coerceIn(0, 220)
        return (position + age).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE)
    }

    fun frameAt(position: Long): AudioFrame = if (playing) live.audioAt(position) else AudioFrame.Quiet

    fun rhythmAt(position: Long, style: RhythmStyle): RhythmFrame {
        if (!playing) return RhythmFrame.Quiet
        val history = if (preview.isNotEmpty() && preview.first().time <= position + 40 &&
            preview.last().time >= position + 80) preview else live
        return rhythmFrame(history, position, style)
    }
}
