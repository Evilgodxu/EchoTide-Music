package com.yichao.evilgodxu.feature.home.plugin

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.yichao.evilgodxu.core.data.uiplugin.UiLoadedPluginData
import com.yichao.evilgodxu.core.data.uiplugin.UiPluginFontLoader
import com.yichao.evilgodxu.core.data.uiplugin.UiPluginRepository
import com.yichao.evilgodxu.core.model.uiplugin.UiFontFaceSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiFontSpec
import com.yichao.evilgodxu.core.ui.plugin.JsonUiSurface
import com.yichao.evilgodxu.core.ui.plugin.UiSessionController
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.component.search.onlineSearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 第三方界面宿主分支：挂载 JSON 渲染表面、桥与私有会话；不挂任何官方可见页面 Composable。
 */
@Composable
internal fun PluginHomeHost(
    loaded: UiLoadedPluginData,
    uiPluginRepository: UiPluginRepository,
    onOpenSettings: () -> Unit,
    onOpenSpectrum: (Long) -> Unit,
    onOpenMetadata: (Long) -> Unit,
    onRefreshLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val deps = LocalHomeDependencies.current
    val playbackState = deps.playbackState
    val coroutineScope = rememberCoroutineScope()
    val onlineSearch = onlineSearchViewModel()

    val bridge = remember(loaded.plugin.contentHash, playbackState, onlineSearch) {
        MusicUiHostBridge(
            appContext = appContext,
            playbackState = playbackState,
            playlistStore = deps.playlistStore,
            artistOrderStore = deps.artistOrderStore,
            albumOrderStore = deps.albumOrderStore,
            favoriteOrderStore = deps.favoriteOrderStore,
            proxySourceStore = deps.proxySourceStore,
            metadataEnricher = deps.metadataEnricher,
            onlineSearch = onlineSearch,
            scope = coroutineScope,
            onRefreshLibrary = onRefreshLibrary,
        )
    }

    DisposableEffect(loaded.plugin.contentHash, bridge) {
        bridge.packageImageLoader = { relativePath ->
            withContext(Dispatchers.IO) {
                loaded.assetFile(relativePath)?.let { file ->
                    runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
                }
            }
        }
        onDispose { bridge.packageImageLoader = null }
    }

    val session = remember(loaded.plugin.contentHash, bridge) {
        UiSessionController(
            document = loaded.document,
            bridge = bridge,
            onHostUiAction = { name, params ->
                when (name) {
                    "host.switchToOfficial" -> coroutineScope.launch { uiPluginRepository.useOfficial() }
                    "host.openSettings" -> onOpenSettings()
                    "host.openSpectrum" -> {
                        val id = (params["trackId"] as? Number)?.toLong() ?: playbackState.currentTrack?.id
                        if (id != null) onOpenSpectrum(id)
                    }
                    "host.openMetadata" -> {
                        val id = (params["trackId"] as? Number)?.toLong() ?: playbackState.currentTrack?.id
                        if (id != null) onOpenMetadata(id)
                    }
                    else -> Unit
                }
            },
            onMessage = { text -> Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show() },
            backInterceptor = { route -> route == "search" && bridge.handleSearchBack() },
        )
    }

    // 字体表只做包装对象构造（真正的 Typeface 在首帧排版时按需同步构建），同步建好再挂载，
    // 避免先画一帧纯纸色空白再出界面。
    val fonts: Map<String, FontFamily> = remember(loaded.plugin.contentHash) { buildFontFamilyMap(loaded) }
    val serifFont = fonts["serif"] ?: FontFamily.Serif
    JsonUiSurface(
        document = loaded.document,
        bridge = bridge,
        session = session,
        fontFamilies = fonts,
        hostViews = mapOf(
            "queue" to { onClose ->
                MonariaQueuePanel(
                    onDismiss = onClose,
                    onViewSpectrum = onOpenSpectrum,
                    onEditMetadata = onOpenMetadata,
                    fontFamily = serifFont,
                )
            },
            "playlistSwitcher" to { onClose ->
                MonariaPlaylistSwitcherPanel(
                    onDismiss = onClose,
                    fontFamily = serifFont,
                )
            },
        ),
        modifier = modifier,
    )
}

/** 解析后的字体：主字面 + 按顺序展开成独立回退族的全部回退字面。 */
private class ResolvedFont(val faces: List<UiFontFaceSpec>, val fallbackFaces: List<UiFontFaceSpec>)

private fun buildFontFamilyMap(loaded: UiLoadedPluginData): Map<String, FontFamily> {
    val doc = loaded.document
    val resolved = mutableMapOf<String, ResolvedFont>()

    // 每个字体 token 的主字面独立成族，fallbackTokens 递归展开成各自独立族的回退链：
    // 合并进同一个 AndroidFontFamily 会让后续字体只按字重参与挑选，无法承担缺字回退。
    fun visit(token: String, stack: MutableSet<String>): ResolvedFont? {
        resolved[token]?.let { return it }
        if (!stack.add(token)) return null
        val spec = doc.fonts[token] ?: return null
        val fallbackFaces = mutableListOf<UiFontFaceSpec>()
        spec.fallbackTokens.forEach { next ->
            val child = visit(next, stack) ?: return@forEach
            fallbackFaces += child.faces
            fallbackFaces += child.fallbackFaces
        }
        stack.remove(token)
        return ResolvedFont(spec.faces, fallbackFaces).also { resolved[token] = it }
    }

    val result = mutableMapOf<String, FontFamily>()
    doc.fonts.forEach { (token, spec) ->
        val r = visit(token, mutableSetOf())
        result[token] = if (r != null && r.faces.isNotEmpty()) {
            val holder = PluginWeightedTypefaces(r.faces, r.fallbackFaces, spec.fallbackSystem) { rel -> loaded.assetFile(rel) }
            val weights = (r.faces.map { it.weight } + listOf(400, 500, 600, 700)).distinct().sorted()
            FontFamily(weights.map { PluginWeightedFont(FontWeight(it), holder) })
        } else {
            systemFallbackFont(spec.fallbackSystem)
        }
    }
    val primary = result["serif"] ?: result.values.firstOrNull() ?: FontFamily.Serif
    if (!result.containsKey("serif")) result["serif"] = primary
    result.putIfAbsent("default", primary)
    result.putIfAbsent("sans", FontFamily.SansSerif)
    result.putIfAbsent("mono", FontFamily.Monospace)
    return result
}

private class PluginWeightedTypefaces(
    private val faces: List<UiFontFaceSpec>,
    private val fallbackFaces: List<UiFontFaceSpec>,
    private val fallbackSystem: String,
    private val resolveAsset: (String) -> java.io.File?,
) {
    private val cache = java.util.Collections.synchronizedMap(mutableMapOf<Int, Typeface>())

    fun typefaceFor(weight: Int): Typeface = cache.getOrPut(weight) {
        val primary = UiFontSpec(fallbackSystem = fallbackSystem, faces = faces)
        val fallbackSpecs = fallbackFaces.map { UiFontSpec(fallbackSystem = fallbackSystem, faces = listOf(it)) }
        UiPluginFontLoader.buildTypefaceForWeight(primary, weight, resolveAsset, fallbackSpecs)
    }
}

@OptIn(ExperimentalTextApi::class)
private class PluginWeightedFont(
    override val weight: FontWeight,
    private val holder: PluginWeightedTypefaces,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style: FontStyle = FontStyle.Normal

    private object Loader : TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
            val f = font as PluginWeightedFont
            return f.holder.typefaceFor(f.weight.weight)
        }

        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? = loadBlocking(context, font)
    }

    override fun equals(other: Any?): Boolean =
        other is PluginWeightedFont && other.weight == weight && other.holder === holder

    override fun hashCode(): Int = weight.hashCode() * 31 + System.identityHashCode(holder)
}

private fun systemFallbackFont(name: String): FontFamily = when (name.lowercase()) {
    "sans", "sans-serif" -> FontFamily.SansSerif
    "mono", "monospace" -> FontFamily.Monospace
    else -> FontFamily.Serif
}
