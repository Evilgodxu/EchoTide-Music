package com.yichao.evilgodxu.core.data.uiplugin

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontStyle
import android.graphics.fonts.FontFamily as AndroidFontFamily
import com.yichao.evilgodxu.core.model.uiplugin.UiFontFaceSpec
import com.yichao.evilgodxu.core.model.uiplugin.UiFontSpec
import java.io.File
import kotlin.math.abs

/**
 * 将插件包内的多字重字体文件与回退字体族组合成原生 Typeface。
 * 回退字体必须各自成族后经 CustomFallbackBuilder 逐族追加：同族内的后续字体只会按字重挑选，
 * 不会在主字体缺字形时被当作回退，多脚本混排（拉丁、单色 Emoji 等）必须走独立回退族。
 */
object UiPluginFontLoader {

    fun buildNativeTypeface(spec: UiFontSpec, resolveAsset: (String) -> File?): Typeface {
        val fonts = mutableListOf<Font>()
        spec.faces.forEach { face ->
            val file = resolveAsset(face.asset) ?: return@forEach
            buildFont(face, w = face.weight, variationWeight = face.weight, file = file)?.let { fonts.add(it) }
        }
        if (fonts.isEmpty()) {
            return Typeface.create(fallbackFamilyName(spec), Typeface.NORMAL)
        }
        return runCatching {
            val androidFamily = AndroidFontFamily.Builder(fonts.first()).apply {
                fonts.drop(1).forEach { addFont(it) }
            }.build()
            Typeface.CustomFallbackBuilder(androidFamily)
                .setSystemFallback(fallbackFamilyName(spec))
                .build()
        }.getOrElse {
            Typeface.create(fallbackFamilyName(spec), Typeface.NORMAL)
        }
    }

    /** 按指定字重轴生成原生 Typeface：可变字体必须显式写入 'wght' 轴，否则整族退回默认细字重。 */
    fun buildTypefaceForWeight(spec: UiFontSpec, weight: Int, resolveAsset: (String) -> File?): Typeface =
        buildTypefaceForWeight(spec, weight, resolveAsset, emptyList())

    /**
     * 主字体取与 [weight] 最接近的字面，[fallbacks] 按声明顺序各自建独立字体族追加到回退链，
     * 最后才落到 [UiFontSpec.fallbackSystem] 指定的系统字体族。
     */
    fun buildTypefaceForWeight(
        spec: UiFontSpec,
        weight: Int,
        resolveAsset: (String) -> File?,
        fallbacks: List<UiFontSpec>,
    ): Typeface {
        val w = weight.coerceIn(100, 900)
        val legacy = Typeface.create(fallbackFamilyName(spec), if (w >= 600) Typeface.BOLD else Typeface.NORMAL)
        val primaryFace = pickFace(spec, w) ?: return legacy
        val primaryFile = resolveAsset(primaryFace.asset) ?: return legacy
        val primaryFont = buildFont(primaryFace, w, w, primaryFile) ?: return legacy

        return runCatching {
            val builder = Typeface.CustomFallbackBuilder(AndroidFontFamily.Builder(primaryFont).build())
            fallbacks.forEach { fallback ->
                val face = pickFace(fallback, w) ?: return@forEach
                val file = resolveAsset(face.asset) ?: return@forEach
                val font = buildFont(face, w, w, file) ?: return@forEach
                builder.addCustomFallback(AndroidFontFamily.Builder(font).build())
            }
            builder
                .setSystemFallback(fallbackFamilyName(spec))
                .setStyle(FontStyle(w, FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        }.getOrElse { legacy }
    }

    private fun pickFace(spec: UiFontSpec, weight: Int): UiFontFaceSpec? =
        spec.faces.minByOrNull { abs(it.weight - weight) }

    private fun buildFont(face: UiFontFaceSpec, w: Int, variationWeight: Int, file: File): Font? = runCatching {
        Font.Builder(file)
            .setWeight(w)
            .setSlant(if (face.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
            .apply { if (face.variable) setFontVariationSettings("'wght' $variationWeight") }
            .build()
    }.getOrNull()

    private fun fallbackFamilyName(spec: UiFontSpec): String = when (spec.fallbackSystem.lowercase()) {
        "sans", "sans-serif", "roboto" -> "sans-serif"
        "mono", "monospace" -> "monospace"
        else -> "serif"
    }
}