package com.yichao.evilgodxu.core.data.api

import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.LyricWord
import com.yichao.evilgodxu.core.model.NeteaseLyricData
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

object NeteaseMusicApi : OnlineMusicSource {

    // 网页版接口必带的客户端字段，缺参易触发风控
    private const val CLIENT_COOKIE = "os=pc; appver=2.9.7"

    suspend fun loadCoverBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        try {
            MusicHttpClient.client.newCall(Request.Builder().url(url).build())
                .execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    resp.body.bytes()
                }
        } catch (e: Exception) {
            CrashLogManager.logException("NeteaseMusicApi", "下载封面失败: $url", e)
            null
        }
    }

    suspend fun lyric(songId: Long): NeteaseLyricData = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("id", songId)
            put("lv", 1)
            put("kv", 1)
            put("tv", 1)
            put("rv", 1)
            put("yv", 1)
            put("ytv", 1)
            put("yrv", 1)
        }
        val root = request("song/lyric/v1", body)
        val lrc = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
        val tlyric = root.optJSONObject("tlyric")?.optString("lyric").orEmpty()
        parseLrc(
            lrc,
            yrc = root.optJSONObject("yrc")?.optString("lyric").orEmpty(),
            tlyric = tlyric,
            romalrc = root.optJSONObject("romalrc")?.optString("lyric").orEmpty(),
            yromalrc = root.optJSONObject("yromalrc")?.optString("lyric").orEmpty(),
        )
    }

    override suspend fun search(keyword: String, page: Int, pageSize: Int): List<NeteaseSongSearchResult> =
        searchPage(keyword, page, pageSize).items

    override suspend fun searchPage(keyword: String, page: Int, pageSize: Int): OnlineSearchPage = withContext(Dispatchers.IO) {
        val root = requestCloudSearch(keyword, page, pageSize)
        val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: JSONArray()
        val results = List(songs.length()) { index -> songResult(songs.getJSONObject(index)) }
        OnlineSearchPage(
            items = fillMissingCovers(rankSearchResults(results, keyword)),
            // 过滤会减少当页条数，分页判断必须看平台原始条数
            hasMore = songs.length() >= pageSize,
        )
    }

    // 云搜索明文接口：weapi/search/get 缺登录态时偶发回空包，明文接口响应自带封面且与 musicdl 一致
    private fun requestCloudSearch(keyword: String, page: Int, pageSize: Int): JSONObject {
        val form = "s=${URLEncoder.encode(keyword, Charsets.UTF_8.name())}" +
            "&type=1&limit=$pageSize&offset=${(page - 1) * pageSize}"
        val request = Request.Builder()
            .url("https://music.163.com/api/cloudsearch/pc")
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("User-Agent", MusicHttpClient.MUSIC_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .header("Cookie", CLIENT_COOKIE)
            .build()
        return MusicHttpClient.client.newCall(request).execute().use { resp ->
            val response = resp.body.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: $response")
            JSONObject(response)
        }
    }

    // 模糊搜索易把翻唱排前，且命中不足时会掺入无关热歌；先丢弃标题、歌手都不沾关键词的条目，再按相关性降权重排
    fun rankSearchResults(
        results: List<NeteaseSongSearchResult>,
        query: String,
    ): List<NeteaseSongSearchResult> {
        val nq = normalize(query)
        val tokens = query.split(Regex("[\\s　]+"))
            .map { normalize(it).replace(Regex("[^\\p{L}\\p{N}]+"), "") }
            .filter { it.isNotEmpty() }
        val matched = results.filter { result -> tokens.isEmpty() || matchesQuery(result, tokens) }
        // 搜索词是番剧、专辑等作品名时，单曲标题与歌手未必含关键词；过滤后为空则保留原结果，避免整页搜不到
        val wantedVersions = versionKindsOf(query)
        val kept = matched.ifEmpty { results }
        return kept
            .sortedBy { result ->
                val nt = normalize(result.title)
                var score = if (nq.isNotBlank() && nt.isNotEmpty() && (nq == nt || nq.contains(nt) || nt.contains(nq))) -100 else 0
                score += versionSearchScore(result.title, wantedVersions)
                // 歌名剔除后仍有歌手关键词但未匹配，则降权
                val normArtist = normalize(result.artist)
                val residue = nq.replace(nt, "")
                if (residue.isNotEmpty() && normArtist.isNotEmpty() && !nq.contains(normArtist)) score += 80
                score
            }.distinctBy { it.id }
    }

    // 未指定版本时降权翻唱/伴奏等版本；搜索词明确指定版本时，同类版本改用加分
    private fun versionSearchScore(title: String, wantedVersions: Set<TrackVersionKind>): Int {
        val titleVersions = versionKindsOf(title)
        return when {
            wantedVersions.isEmpty() -> if (titleVersions.isEmpty()) 0 else VERSION_PENALTY
            titleVersions.any { it in wantedVersions } -> -VERSION_MATCH_BONUS
            else -> VERSION_PENALTY
        }
    }

    // 任一关键词出现在标题或歌手即算相关；标题、歌手本身被关键词包含也算（如“周杰伦晴天”）
    private fun matchesQuery(result: NeteaseSongSearchResult, tokens: List<String>): Boolean {
        val title = normalize(result.title)
        val artist = normalize(result.artist)
        return tokens.any { token ->
            title.contains(token) || artist.contains(token) ||
                (title.length >= 2 && token.contains(title)) ||
                (artist.length >= 2 && token.contains(artist))
        }
    }

    private const val VERSION_PENALTY = 60
    private const val VERSION_MATCH_BONUS = 80

    private fun fillMissingCovers(results: List<NeteaseSongSearchResult>): List<NeteaseSongSearchResult> {
        val missingIds = results.filter { it.coverUrl.isNullOrBlank() }.map { it.id }
        if (missingIds.isEmpty()) return results
        try {
            val c = missingIds.joinToString(",") { "{\"id\":$it}" }
            val root = request("v3/song/detail", JSONObject().put("c", "[$c]"))
            val songs = root.optJSONArray("songs") ?: return results
            val coverMap = mutableMapOf<Long, String>()
            for (i in 0 until songs.length()) {
                val item = songs.getJSONObject(i)
                val id = item.optLong("id")
                val album = item.optJSONObject("al") ?: item.optJSONObject("album") ?: continue
                val picUrl = album.optString("picUrl").takeIf { it.isNotBlank() } ?: continue
                coverMap[id] = ensureHttps(picUrl)
            }
            return results.map { result ->
                if (result.coverUrl.isNullOrBlank()) {
                    val cover = coverMap[result.id]
                    if (cover != null) {
                        result.copy(coverUrl = cover, coverThumbUrl = thumbUrl(cover))
                    } else result
                } else result
            }
        } catch (e: Exception) {
            CrashLogManager.logException("NeteaseMusicApi", "补全歌曲封面失败", e)
            return results
        }
    }

    // null 表示该层级不可用（无版权/试听受限）
    suspend fun songUrl(songId: Long, quality: MusicQuality): String? {
        val level = when (quality) {
            MusicQuality.HI_RES -> "hires"
            MusicQuality.LOSSLESS -> "lossless"
            MusicQuality.HIGH -> "exhigh"
            MusicQuality.STANDARD -> "standard"
        }
        return withContext(Dispatchers.IO) {
            try {
                val root = requestEapi("song/enhance/player/url/v1", eapiSongUrlPayload(songId, level))
                val data = root.optJSONArray("data")?.optJSONObject(0) ?: return@withContext null
                // 无版权时接口返回 url:null，optString 会把它变成字面量 "null"
                val url = (data.opt("url") as? String)?.takeIf { it.isNotBlank() } ?: return@withContext null
                ensureHttps(url).takeIf { it.isHttpUrl() }
            } catch (e: Exception) {
                CrashLogManager.logException("NeteaseMusicApi", "获取歌曲播放地址失败", e)
                null
            }
        }
    }

    suspend fun songDetail(songId: Long): NeteaseSongSearchResult? = withContext(Dispatchers.IO) {
        try {
            val root = request("v3/song/detail", JSONObject().put("c", "[{\"id\":$songId}]"))
            root.optJSONArray("songs")?.optJSONObject(0)?.let { songResult(it) }
        } catch (e: Exception) {
            CrashLogManager.logException("NeteaseMusicApi", "获取歌曲详情失败", e)
            null
        }
    }

    // 曲目字段映射：统一收敛搜索与详情同源字段
    private fun songResult(item: JSONObject): NeteaseSongSearchResult {
        val artists = item.optJSONArray("ar") ?: item.optJSONArray("artists") ?: JSONArray()
        val artist = List(artists.length()) { artists.getJSONObject(it).optString("name") }
            .filter { it.isNotBlank() }
            .joinToString(" / ")
        val album = item.optJSONObject("al") ?: item.optJSONObject("album")
        val cover = album?.optString("picUrl")?.takeIf { it.isNotBlank() }?.let { ensureHttps(it) }
        val duration = item.optLong("dt", 0L).takeIf { it > 0L } ?: item.optLong("duration", 0L)
        // 搜索响应缺音轨号/碟号/厂牌，缺省留空
        val publishTime = album?.optLong("publishTime", 0L)?.takeIf { it > 0L }
            ?: item.optLong("publishTime", 0L).takeIf { it > 0L }
        return NeteaseSongSearchResult(
            id = item.optLong("id"),
            title = item.optString("name"),
            artist = artist,
            coverUrl = cover,
            coverThumbUrl = cover?.let { thumbUrl(it) },
            duration = duration,
            album = album?.optString("name")?.takeIf { it.isNotBlank() },
            releaseDate = publishTime?.let { dateTextFromEpochMillis(it) },
            trackNumber = item.optInt("no", 0).takeIf { it > 0 },
            discNumber = item.optInt("disc", 0).takeIf { it > 0 },
            copyright = album?.optString("company")?.takeIf { it.isNotBlank() },
        )
    }

    private fun normalize(value: String): String = value.lowercase()
        .replace("（", "(")
        .replace("）", ")")
        .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), "")
        .replace(Regex("\\s+"), "")

    private fun request(path: String, body: JSONObject): JSONObject {
        val encrypted = NeteaseCrypto.weapi(body.toString())
        val form = "params=${URLEncoder.encode(encrypted.getValue("params"), "UTF-8")}&encSecKey=${URLEncoder.encode(encrypted.getValue("encSecKey"), "UTF-8")}"
        val request = Request.Builder()
            .url("https://music.163.com/weapi/$path")
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("User-Agent", MusicHttpClient.MUSIC_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .header("Cookie", CLIENT_COOKIE)
            .header("X-Real-IP", randomChinaIp())
            .header("X-Forwarded-For", randomChinaIp())
            .build()
        return MusicHttpClient.client.newCall(request).execute().use { resp ->
            val response = resp.body.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: $response")
            JSONObject(response)
        }
    }

    // EAPI 加密请求，body 须与摘要一致
    private fun requestEapi(path: String, body: String): JSONObject {
        val params = NeteaseCrypto.eapi("/api/$path", body)
        val form = "params=${URLEncoder.encode(params, "UTF-8")}"
        val request = Request.Builder()
            .url("https://interface3.music.163.com/eapi/$path")
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("User-Agent", MusicHttpClient.MUSIC_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .header("Cookie", "os=pc; appver=; osver=; deviceId=pyncm!; channel=netease")
            .header("X-Real-IP", randomChinaIp())
            .header("X-Forwarded-For", randomChinaIp())
            .build()
        return MusicHttpClient.client.newCall(request).execute().use { resp ->
            val response = resp.body.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: $response")
            JSONObject(response)
        }
    }

    // 播放请求体，键序须与 EAPI 摘要一致，无损用 FLAC
    private fun eapiSongUrlPayload(songId: Long, level: String): String {
        val header = """{"os": "pc", "appver": "", "osver": "", "deviceId": "pyncm!", "requestId": "${(20000000..29999999).random()}"}"""
        val escaped = header.replace("\\", "\\\\").replace("\"", "\\\"")
        return """{"ids": [$songId], "level": "$level", "encodeType": "${if (level == "lossless") "flac" else "mp3"}", "header": "$escaped"}"""
    }

    private fun parseLrc(
        lrc: String,
        yrc: String,
        tlyric: String,
        romalrc: String,
        yromalrc: String,
    ): NeteaseLyricData {
        val wordLines = parseYrc(yrc)
        val usingYrc = wordLines.isNotEmpty()
        val main = if (usingYrc) wordLines else parseLrcText(lrc)
        val withTranslation = mergeTranslations(main, parseLrcText(tlyric))
        // 逐字行与译文时间偶尔对不齐，再用整行 LRC 配一次译文补齐缺行
        val translated = if (usingYrc && tlyric.isNotBlank()) {
            inheritTranslations(withTranslation, mergeTranslations(parseLrcText(lrc), parseLrcText(tlyric)))
        } else {
            withTranslation
        }
        // 逐字歌词优先配 yromalrc，整行歌词优先配 romalrc，另一字段兜底
        val romaSource = if (usingYrc) yromalrc.ifBlank { romalrc } else romalrc.ifBlank { yromalrc }
        val withReading = mergeReadings(translated, parseLrcText(romaSource))
        return NeteaseLyricData(withReading)
    }

    private fun parseYrc(raw: String): List<LyricLine> {
        val linePattern = Regex("\\[(\\d+),(\\d+)](.*)")
        val wordPattern = Regex("\\((\\d+),(\\d+),\\d+\\)([^()]*)")
        return raw.lineSequence().mapNotNull { rawLine ->
            val line = linePattern.find(rawLine) ?: return@mapNotNull null
            val start = line.groupValues[1].toLong()
            val words = wordPattern.findAll(line.groupValues[3]).map {
                val rawStart = it.groupValues[1].toLong()
                LyricWord(
                    // 字起点多为绝对时间，小于行起点时按相对偏移补行起点
                    startMs = if (rawStart >= start) rawStart else start + rawStart,
                    durationMs = it.groupValues[2].toLong(),
                    text = it.groupValues[3]
                )
            }.filter { it.text.isNotEmpty() }.toList()
            LyricLine(start, words.joinToString("") { it.text }.trim(), words)
                .takeIf { it.text.isNotBlank() }
        }.toList()
    }

    // 随机中国大陆 IP（降低风控概率）
    private val chinaIpPrefixes = intArrayOf(36, 39, 42, 58, 59, 60, 101, 106, 110, 111, 112, 113, 114, 115, 116, 117, 118, 119, 120, 121, 122, 123, 124, 125, 175, 180, 182, 183, 202, 203, 210, 211, 218, 219, 220, 221, 222, 223)
    private fun randomChinaIp(): String {
        val a = chinaIpPrefixes[kotlin.random.Random.nextInt(chinaIpPrefixes.size)]
        return "$a.${kotlin.random.Random.nextInt(256)}.${kotlin.random.Random.nextInt(256)}.${1 + kotlin.random.Random.nextInt(254)}"
    }

    // 缩略图追加 param=128y128
    fun thumbUrl(coverUrl: String): String {
        return coverUrl + if (coverUrl.contains("?")) "&param=128y128" else "?param=128y128"
    }

    // 网易云 CDN 可能返回 HTTP，统一改 HTTPS
    private fun ensureHttps(url: String): String {
        return if (url.startsWith("http://")) url.replace("http://", "https://") else url
    }
}

// 平台字符串标识转稳定数字 id，供去重与关联
fun stableIdFromString(value: String): Long {
    var hash = -0x340d631b7bdddcdbL
    for (c in value) {
        hash = hash xor c.code.toLong()
        hash *= 0x100000001b3L
    }
    return hash
}
