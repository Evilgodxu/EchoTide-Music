package com.yichao.evilgodxu.core.data.metadata


// 多歌手分隔符：顿号、逗号、分号、斜杠、&
private val ARTIST_SEPARATOR = Regex("""[、,，;；/\\&]""")

// 拆分歌手名，空则回退原串
fun parseTrackArtists(artist: String): List<String> =
    artist.split(ARTIST_SEPARATOR)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .ifEmpty { listOf(artist.trim()) }
