package com.tomdroid.auramediaplayer.playerui

import android.graphics.Color
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.tomdroid.auramediaplayer.playback.CaptionStyle

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun SubtitleView.applyCaptionStyle(style: CaptionStyle) {
    setApplyEmbeddedStyles(false)
    setApplyEmbeddedFontSizes(false)
    setFractionalTextSize(style.size)
    setBottomPaddingFraction(style.bottom)
    setStyle(CaptionStyleCompat(Color.WHITE, Color.argb((style.opacity * 255).toInt(), 0, 0, 0),
        Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
}
