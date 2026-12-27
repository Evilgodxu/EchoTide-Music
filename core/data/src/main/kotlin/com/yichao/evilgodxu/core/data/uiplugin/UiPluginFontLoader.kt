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

    private fun fallbackFamilyName(spec: UiFontSpec): String = when (spec.fallbackSystem.lowercase()) {
        "sans", "sans-serif", "roboto" -> "sans-serif"
        "mono", "monospace" -> "monospace"
        else -> "serif"
    }
}
