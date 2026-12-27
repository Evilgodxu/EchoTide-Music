package com.yichao.evilgodxu.core.data.uiplugin

import android.graphics.fonts.FontFamily as AndroidFontFamily
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontStyle
import java.io.File
import com.yichao.evilgodxu.core.model.uiplugin.UiFontSpec

/** 将插件包内的多字重字体文件与系统回退族组合成原生 Typeface。 */
object UiPluginFontLoader {

    fun buildNativeTypeface(spec: UiFontSpec, resolveAsset: (String) -> File?): Typeface {
        val fonts = mutableListOf<Font>()
        spec.faces.forEach { face ->
            val file = resolveAsset(face.asset) ?: return@forEach
            runCatching {
                Font.Builder(file)
                    .setWeight(face.weight)
                    .setSlant(if (face.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
                    .build()
            }.getOrNull()?.let { fonts.add(it) }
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
    fun buildTypefaceForWeight(spec: UiFontSpec, weight: Int, resolveAsset: (String) -> File?): Typeface {
        val w = weight.coerceIn(100, 900)
        val ordered = spec.faces.sortedBy { kotlin.math.abs(it.weight - w) }
        val primaryFace = ordered.firstOrNull()
        val primaryFile = primaryFace?.let { resolveAsset(it.asset) }
        if (primaryFile == null) {
            return Typeface.create(fallbackFamilyName(spec), if (w >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
        val primaryFont = runCatching {
            Font.Builder(primaryFile)
                .setWeight(w)
                .setSlant(if (primaryFace.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
                .setFontVariationSettings("'wght' $w")
                .build()
        }.getOrNull() ?: return Typeface.create(fallbackFamilyName(spec), if (w >= 600) Typeface.BOLD else Typeface.NORMAL)

        return runCatching {
            val familyBuilder = AndroidFontFamily.Builder(primaryFont)
            ordered.drop(1).forEach { face ->
                val f = resolveAsset(face.asset) ?: return@forEach
                runCatching {
                    Font.Builder(f)
                        .setWeight(w)
                        .setFontVariationSettings("'wght' $w")
                        .build()
                }.getOrNull()?.let { familyBuilder.addFont(it) }
            }
            Typeface.CustomFallbackBuilder(familyBuilder.build())
                .setSystemFallback(fallbackFamilyName(spec))
                .setStyle(FontStyle(w, FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        }.getOrElse { Typeface.create(fallbackFamilyName(spec), if (w >= 600) Typeface.BOLD else Typeface.NORMAL) }
    }

    private fun fallbackFamilyName(spec: UiFontSpec): String = when (spec.fallbackSystem.lowercase()) {
        "sans", "sans-serif", "roboto" -> "sans-serif"
        "mono", "monospace" -> "monospace"
        else -> "serif"
    }
}
