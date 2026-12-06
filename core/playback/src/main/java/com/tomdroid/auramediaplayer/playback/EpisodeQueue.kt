package com.tomdroid.auramediaplayer.playback

import java.util.Locale

private val marker = Regex("""(?i)(?<![a-z0-9])s(\d{1,3})[ ._-]*e(\d{1,4})(?!\d)""")
private data class Episode(val series: String, val season: Int, val number: Int)

private fun episode(title: String): Episode? {
    val match = marker.find(title) ?: return null
    val series = title.take(match.range.first).lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    return Episode(series, match.groupValues[1].toInt(), match.groupValues[2].toInt())
}

internal fun followingEpisodes(current: RecentVideo, siblings: List<RecentVideo>): List<RecentVideo> {
    val playing = episode(current.title) ?: return emptyList()
    return siblings.distinctBy { it.uri }.mapNotNull { item -> episode(item.title)?.let { it to item } }
        .filter { (key, _) -> key.series == playing.series && (key.season > playing.season ||
            key.season == playing.season && key.number > playing.number) }
        .sortedWith(compareBy({ it.first.season }, { it.first.number }, { it.second.title }))
        .distinctBy { it.first }.map { it.second }
}
