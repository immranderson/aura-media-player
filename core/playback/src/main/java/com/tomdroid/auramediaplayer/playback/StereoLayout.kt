package com.tomdroid.auramediaplayer.playback

enum class StereoLayout {
    AUTO, MONO, HALF_SBS, FULL_SBS;

    val sideBySide get() = this == HALF_SBS || this == FULL_SBS

    fun eyeAspect(packedAspect: Float, pixelAspect: Float): Float = when (this) {
        // Some encoders already express the horizontal squeeze in the pixel aspect.
        HALF_SBS -> if (pixelAspect in 1.95f..2.05f) packedAspect / 2f else packedAspect
        FULL_SBS -> if (pixelAspect in 0.49f..0.51f) packedAspect else packedAspect / 2f
        else -> packedAspect
    }
}

private val halfMarker = Regex("""(?i)(?<![a-z0-9])(?:half|h)[ ._-]*(?:sbs|side[ ._-]*by[ ._-]*side)(?![a-z0-9])""")
private val fullMarker = Regex("""(?i)(?<![a-z0-9])(?:full|f)[ ._-]*(?:sbs|side[ ._-]*by[ ._-]*side)(?![a-z0-9])""")
private val sbsMarker = Regex("""(?i)(?<![a-z0-9])(?:sbs|side[ ._-]*by[ ._-]*side)(?![a-z0-9])""")

internal fun detectStereo(name: String?, taggedSbs: Boolean, codedAspect: Float): StereoLayout {
    val filename = name.orEmpty()
    return when {
        halfMarker.containsMatchIn(filename) -> StereoLayout.HALF_SBS
        fullMarker.containsMatchIn(filename) -> StereoLayout.FULL_SBS
        taggedSbs || sbsMarker.containsMatchIn(filename) ->
            if (codedAspect >= 2.8f) StereoLayout.FULL_SBS else StereoLayout.HALF_SBS
        else -> StereoLayout.MONO
    }
}
