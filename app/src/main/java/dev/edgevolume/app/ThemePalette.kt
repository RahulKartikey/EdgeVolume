package dev.edgevolume.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

data class ThemePalette(
    val isDark: Boolean,
    val pageBg: Int,
    val cardBg: Int,
    val cardBorder: Int,
    val panelBg: Int,
    val panelBorder: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val accentSoft: Int,
    val trackBg: Int,
    val segmentBg: Int,
    val segmentSelectedBg: Int,
    val positive: Int,
    val positiveSoft: Int,
    val warning: Int,
    val warningSoft: Int,
    val handleFill: Int,
    val handleStroke: Int,
    val ballBg: Int,
    val ballStroke: Int,
    val ballIcon: Int,
    val divider: Int
) {
    companion object {
        fun of(context: Context): ThemePalette {
            val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val dark = mode == Configuration.UI_MODE_NIGHT_YES
            return if (dark) {
                ThemePalette(
                    isDark = true,
                    pageBg = Color.parseColor("#0F1115"),
                    cardBg = Color.parseColor("#181B22"),
                    cardBorder = Color.parseColor("#262B36"),
                    panelBg = Color.parseColor("#FF191D26"),
                    panelBorder = Color.parseColor("#2EFFFFFF"),
                    textPrimary = Color.parseColor("#F3F6FA"),
                    textSecondary = Color.parseColor("#9BA4B5"),
                    accent = Color.parseColor("#5CA4FF"),
                    accentSoft = Color.parseColor("#245CA4FF"),
                    trackBg = Color.parseColor("#2E3545"),
                    segmentBg = Color.parseColor("#222733"),
                    segmentSelectedBg = Color.parseColor("#323B4D"),
                    positive = Color.parseColor("#4ADE80"),
                    positiveSoft = Color.parseColor("#204ADE80"),
                    warning = Color.parseColor("#FBBF24"),
                    warningSoft = Color.parseColor("#20FBBF24"),
                    handleFill = Color.parseColor("#D8E6F2FF"),
                    handleStroke = Color.parseColor("#660F172A"),
                    ballBg = Color.parseColor("#D81E2430"),
                    ballStroke = Color.parseColor("#44FFFFFF"),
                    ballIcon = Color.parseColor("#F3F6FA"),
                    divider = Color.parseColor("#1EFFFFFF")
                )
            } else {
                ThemePalette(
                    isDark = false,
                    pageBg = Color.parseColor("#F4F6FA"),
                    cardBg = Color.parseColor("#FFFFFF"),
                    cardBorder = Color.parseColor("#E5E9F0"),
                    panelBg = Color.parseColor("#FFFFFFFF"),
                    panelBorder = Color.parseColor("#180F172A"),
                    textPrimary = Color.parseColor("#121722"),
                    textSecondary = Color.parseColor("#647084"),
                    accent = Color.parseColor("#1D6CE0"),
                    accentSoft = Color.parseColor("#181D6CE0"),
                    trackBg = Color.parseColor("#DFE5EE"),
                    segmentBg = Color.parseColor("#EEF2F7"),
                    segmentSelectedBg = Color.parseColor("#FFFFFF"),
                    positive = Color.parseColor("#16A34A"),
                    positiveSoft = Color.parseColor("#1816A34A"),
                    warning = Color.parseColor("#D97706"),
                    warningSoft = Color.parseColor("#18D97706"),
                    handleFill = Color.parseColor("#DC1E293B"),
                    handleStroke = Color.parseColor("#55FFFFFF"),
                    ballBg = Color.parseColor("#DCFFFFFF"),
                    ballStroke = Color.parseColor("#280F172A"),
                    ballIcon = Color.parseColor("#1E293B"),
                    divider = Color.parseColor("#120F172A")
                )
            }
        }
    }
}
