package com.yichao.evilgodxu.feature.home.plugin

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

    var fontFamilies by remember(loaded.plugin.contentHash) { mutableStateOf<Map<String, FontFamily>?>(null) }
    LaunchedEffect(loaded.plugin.contentHash) {
        fontFamilies = withContext(Dispatchers.IO) {
            buildFontFamilyMap(loaded)
        }
    }

    val paperColor = runCatching {
        val raw = loaded.document.tokens["colors.bg"] ?: "#ECEBE6"
        val clean = raw.removePrefix("#")
        val value = clean.toLong(16)
        if (clean.length == 6) Color(0xFF000000 or value) else Color(value)
    }.getOrDefault(Color(0xFFECEBE6))

    val fonts = fontFamilies
    if (fonts == null) {
        Box(modifier = modifier.fillMaxSize().background(paperColor))
    } else {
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
}

private fun buildFontFamilyMap(loaded: UiLoadedPluginData): Map<String, FontFamily> {
    val doc = loaded.document
    val faceCache = mutableMapOf<String, List<UiFontFaceSpec>>()

    fun collectFaces(name: String, chain: MutableSet<String>): List<UiFontFaceSpec> {
        faceCache[name]?.let { return it }
        if (!chain.add(name)) return emptyList()
        val spec = doc.fonts[name] ?: return emptyList()
        val combined = spec.faces + spec.fallbackTokens.flatMap { fb -> collectFaces(fb, chain) }
        chain.remove(name)
        return combined
    }

    val result = mutableMapOf<String, FontFamily>()
    doc.fonts.forEach { (token, spec) ->
        val faces = collectFaces(token, mutableSetOf())
        result[token] = if (faces.isNotEmpty()) {
            val mergedSpec = UiFontSpec(fallbackSystem = spec.fallbackSystem, faces = faces)
            val holder = PluginWeightedTypefaces(mergedSpec) { rel -> loaded.assetFile(rel) }
            val weights = (faces.map { it.weight } + listOf(400, 500, 600, 700)).distinct().sorted()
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
    private val spec: UiFontSpec,
    private val resolveAsset: (String) -> java.io.File?,
) {
    private val cache = java.util.Collections.synchronizedMap(mutableMapOf<Int, Typeface>())

    fun typefaceFor(weight: Int): Typeface = cache.getOrPut(weight) {
        UiPluginFontLoader.buildTypefaceForWeight(spec, weight, resolveAsset)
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
