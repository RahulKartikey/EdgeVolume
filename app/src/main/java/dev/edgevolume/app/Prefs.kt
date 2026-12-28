package dev.edgevolume.app

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {

    enum class HandleStyle(val id: Int) {
        EDGE_PILL(0),
        ASSISTIVE_BALL(1);

        companion object {
            fun fromId(id: Int): HandleStyle = values().firstOrNull { it.id == id } ?: EDGE_PILL
        }
    }

    enum class Side(val id: Int) {
        RIGHT(0),
        LEFT(1);

        companion object {
            fun fromId(id: Int): Side = values().firstOrNull { it.id == id } ?: RIGHT
        }
    }

    enum class TapAction(val id: Int) {
        NATIVE_SLIDER(0),
        CUSTOM_PANEL(1),
        SWIPE_ONLY(2);

        companion object {
            fun fromId(id: Int): TapAction = values().firstOrNull { it.id == id } ?: SWIPE_ONLY
        }
    }

    enum class HandleSize(val id: Int) {
        COMPACT(0),
        STANDARD(1),
        LARGE(2);

        companion object {
            fun fromId(id: Int): HandleSize = values().firstOrNull { it.id == id } ?: STANDARD
        }
    }

    enum class LandscapeBehavior(val id: Int) {
        DIM_MORE(0),
        NORMAL(1),
        HIDE(2);

        companion object {
            fun fromId(id: Int): LandscapeBehavior =
                values().firstOrNull { it.id == id } ?: DIM_MORE
        }
    }

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    init {
        // One-time migration: existing installs may have NATIVE_SLIDER (0) persisted.
        // Switch default behavior to SWIPE_ONLY so simple taps never pop up the stock slider.
        if (sp.getInt(KEY_PREFS_VERSION, 1) < CURRENT_PREFS_VERSION) {
            sp.edit()
                .putInt(KEY_TAP_ACTION, TapAction.SWIPE_ONLY.id)
                .putInt(KEY_PREFS_VERSION, CURRENT_PREFS_VERSION)
                .apply()
        }
    }

    var serviceEnabled: Boolean
        get() = sp.getBoolean(KEY_SERVICE_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_SERVICE_ENABLED, value).apply()

    var handleStyle: HandleStyle
        get() = HandleStyle.fromId(sp.getInt(KEY_HANDLE_STYLE, HandleStyle.EDGE_PILL.id))
        set(value) = sp.edit().putInt(KEY_HANDLE_STYLE, value.id).apply()

    var side: Side
        get() = Side.fromId(sp.getInt(KEY_SIDE, Side.RIGHT.id))
        set(value) = sp.edit().putInt(KEY_SIDE, value.id).apply()

    var tapAction: TapAction
        get() = TapAction.fromId(sp.getInt(KEY_TAP_ACTION, TapAction.SWIPE_ONLY.id))
        set(value) = sp.edit().putInt(KEY_TAP_ACTION, value.id).apply()

    var handleSize: HandleSize
        get() = HandleSize.fromId(sp.getInt(KEY_HANDLE_SIZE, HandleSize.STANDARD.id))
        set(value) = sp.edit().putInt(KEY_HANDLE_SIZE, value.id).apply()

    /** Percentage between 5 and 75. */
    var idleOpacityPercent: Int
        get() = sp.getInt(KEY_IDLE_OPACITY, 22).coerceIn(5, 75)
        set(value) = sp.edit().putInt(KEY_IDLE_OPACITY, value.coerceIn(5, 75)).apply()

    var hapticsEnabled: Boolean
        get() = sp.getBoolean(KEY_HAPTICS, true)
        set(value) = sp.edit().putBoolean(KEY_HAPTICS, value).apply()

    var landscapeBehavior: LandscapeBehavior
        get() = LandscapeBehavior.fromId(
            sp.getInt(KEY_LANDSCAPE_BEHAVIOR, LandscapeBehavior.DIM_MORE.id)
        )
        set(value) = sp.edit().putInt(KEY_LANDSCAPE_BEHAVIOR, value.id).apply()

    var startOnBoot: Boolean
        get() = sp.getBoolean(KEY_START_ON_BOOT, true)
        set(value) = sp.edit().putBoolean(KEY_START_ON_BOOT, value).apply()

    var portraitYFraction: Float
        get() = sp.getFloat(KEY_PORTRAIT_Y, 0.42f).coerceIn(0.05f, 0.92f)
        set(value) = sp.edit().putFloat(KEY_PORTRAIT_Y, value.coerceIn(0.05f, 0.92f)).apply()

    var landscapeYFraction: Float
        get() = sp.getFloat(KEY_LANDSCAPE_Y, 0.50f).coerceIn(0.08f, 0.90f)
        set(value) = sp.edit().putFloat(KEY_LANDSCAPE_Y, value.coerceIn(0.08f, 0.90f)).apply()

    var lastMediaVolume: Int
        get() = sp.getInt(KEY_LAST_MEDIA_VOL, -1)
        set(value) = sp.edit().putInt(KEY_LAST_MEDIA_VOL, value).apply()

    var overlayAlertHintDismissed: Boolean
        get() = sp.getBoolean(KEY_OVERLAY_ALERT_HINT_DISMISSED, false)
        set(value) = sp.edit().putBoolean(KEY_OVERLAY_ALERT_HINT_DISMISSED, value).apply()

    fun resetPosition() {
        sp.edit()
            .putFloat(KEY_PORTRAIT_Y, 0.42f)
            .putFloat(KEY_LANDSCAPE_Y, 0.50f)
            .putInt(KEY_SIDE, Side.RIGHT.id)
            .apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val NAME = "edge_volume_prefs"
        private const val KEY_PREFS_VERSION = "prefs_version"
        private const val CURRENT_PREFS_VERSION = 2
        const val KEY_SERVICE_ENABLED = "service_enabled"
        const val KEY_HANDLE_STYLE = "handle_style"
        const val KEY_SIDE = "side"
        const val KEY_TAP_ACTION = "tap_action"
        const val KEY_HANDLE_SIZE = "handle_size"
        const val KEY_IDLE_OPACITY = "idle_opacity"
        const val KEY_HAPTICS = "haptics_enabled"
        const val KEY_LANDSCAPE_BEHAVIOR = "landscape_behavior"
        const val KEY_START_ON_BOOT = "start_on_boot"
        const val KEY_PORTRAIT_Y = "portrait_y"
        const val KEY_LANDSCAPE_Y = "landscape_y"
        const val KEY_LAST_MEDIA_VOL = "last_media_vol"
        const val KEY_OVERLAY_ALERT_HINT_DISMISSED = "overlay_alert_hint_dismissed"
    }
}
