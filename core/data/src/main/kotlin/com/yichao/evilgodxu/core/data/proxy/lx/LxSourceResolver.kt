package com.yichao.evilgodxu.core.data.proxy.lx

import android.content.Context
import androidx.javascriptengine.JavaScriptSandbox
import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

// 洛雪 JS 音源取链：启用中的脚本按导入逆序尝试，任一返回有效地址即命中
class LxSourceResolver(context: Context) {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private var sandbox: JavaScriptSandbox? = null
    private val sessions = HashMap<String, Session>()

    private class Session(
        val script: String,
        val runtime: LxJsRuntime,
        val decls: Map<String, LxSourceDecl>,
    )

    suspend fun resolve(
        sources: List<ProxySourceSpec>,
        target: NeteaseSongSearchResult,
        quality: MusicQuality,
    ): String? = withContext(Dispatchers.IO) {
        if (!LxJsRuntime.isSupported(appContext)) return@withContext null
        val platform = lxPlatformOf(target.source.key) ?: return@withContext null
        val candidates = sources.filter { it.enabled && it.lxScript }
        if (candidates.isEmpty()) return@withContext null
        mutex.withLock {
            for (spec in candidates.asReversed()) {
                val url = try {
                    resolveWith(spec, platform, target, quality)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (!url.isNullOrBlank()) return@withLock url
            }
            null
        }
    }

    fun close() {
        sessions.values.forEach { it.runtime.close() }
        sessions.clear()
        try {
            sandbox?.close()
        } catch (_: Exception) {
        }
        sandbox = null
    }

    private suspend fun resolveWith(
        spec: ProxySourceSpec,
        platform: String,
        target: NeteaseSongSearchResult,
        quality: MusicQuality,
    ): String? {
        val session = sessionFor(spec) ?: return null
        val decl = session.decls[platform] ?: return null
        if ("musicUrl" !in decl.actions) return null
        val lxQuality = pickQuality(decl.qualities, quality) ?: return null
        return session.runtime.resolve(platform, lxQuality, buildMusicInfo(target)).getOrNull()
    }

    private suspend fun sessionFor(spec: ProxySourceSpec): Session? {
        sessions[spec.name]?.let { existing ->
            if (existing.script == spec.rawJson) return existing
            existing.runtime.close()
            sessions.remove(spec.name)
        }
        val sandbox = connectedSandbox() ?: return null
        val runtime = LxJsRuntime.createIsolate(sandbox).getOrNull() ?: return null
        val init = runtime.load(spec.rawJson)
        if (init !is LxSourceInit.Ready) {
            runtime.close()
            return null
        }
        // 脚本初始化失败后沙箱可能已不可用，下一次重新连接
        val session = Session(spec.rawJson, runtime, init.sources)
        sessions[spec.name] = session
        return session
    }

    private suspend fun connectedSandbox(): JavaScriptSandbox? {
        sandbox?.let { return it }
        val future = withContext(Dispatchers.Main.immediate) {
            JavaScriptSandbox.createConnectedInstanceAsync(appContext)
        }
        val connected = try {
            withContext(Dispatchers.IO) { future.get(SANDBOX_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        sandbox = connected
        return connected
    }

    // 目标档位未声明时回退到不高于目标档位的最高音质，没有则取最低档
    private fun pickQuality(declared: List<String>, quality: MusicQuality): String? {
        if (declared.isEmpty()) return null
        val wanted = when (quality) {
            MusicQuality.STANDARD -> "128k"
            MusicQuality.HIGH -> "320k"
            MusicQuality.LOSSLESS -> "flac"
            MusicQuality.HI_RES -> "flac24bit"
        }
        if (wanted in declared) return wanted
        val ordered = LX_QUALITY_ORDER.filter { it in declared }
        val wantedIndex = LX_QUALITY_ORDER.indexOf(wanted)
        return ordered.lastOrNull { LX_QUALITY_ORDER.indexOf(it) <= wantedIndex } ?: ordered.firstOrNull()
    }

    // 按平台补齐洛雪脚本约定的歌曲标识字段，其余展示字段一并带上
    private fun buildMusicInfo(target: NeteaseSongSearchResult): JSONObject = JSONObject().apply {
        put("name", target.title)
        put("singer", target.artist)
        put("albumName", target.album.orEmpty())
        put("interval", (target.duration / 1000).toString())
        val sourceId = target.sourceId?.takeIf { it.isNotBlank() } ?: target.id.toString()
        put("songmid", sourceId)
        when (target.source.key) {
            "wy" -> {
                put("songId", sourceId)
                put("id", target.id)
                put("albumId", target.coverId.orEmpty())
            }
            "qq" -> {
                put("strMediaMid", sourceId)
                put("songId", sourceId)
                put("albumId", target.proxyExtras["albumId"].orEmpty())
            }
            "kg" -> put("hash", sourceId)
            "kw" -> {
                put("rid", sourceId)
                put("songId", sourceId)
            }
        }
        target.proxyExtras.forEach { (key, value) ->
            if (key.isNotBlank() && !has(key)) put(key, value)
        }
    }

    // 应用内平台键与洛雪平台键的差异：QQ 在洛雪侧叫 tx
    private fun lxPlatformOf(sourceKey: String): String? = when (sourceKey) {
        "wy" -> "wy"
        "qq" -> "tx"
        "kg" -> "kg"
        "kw" -> "kw"
        else -> null
    }

    companion object {
        private const val SANDBOX_TIMEOUT_MS = 10_000L
        private val LX_QUALITY_ORDER = listOf("128k", "320k", "flac", "flac24bit")
    }
}
