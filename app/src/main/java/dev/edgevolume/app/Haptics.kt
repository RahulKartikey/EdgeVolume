package dev.edgevolume.app

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.concurrent.Executors

/**
 * Zero-jank haptics: caches Vibrator + prebuilt VibrationEffects once and
 * dispatches Binder IPC onto a single background daemon thread so the UI
 * thread never stalls during touch/swipe/open frames.
 */
object Haptics {

    enum class Kind {
        TICK,
        CLICK,
        HEAVY
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ev-haptic").apply { isDaemon = true }
    }

    @Volatile
    private var initialized = false
    private var cachedVibrator: Vibrator? = null
    private var hasVibratorHardware = false

    private val tickEffect: VibrationEffect by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
        } else {
            VibrationEffect.createOneShot(10L, 70)
        }
    }

    private val clickEffect: VibrationEffect by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(16L, 120)
        }
    }

    private val heavyEffect: VibrationEffect by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
        } else {
            VibrationEffect.createOneShot(26L, 180)
        }
    }

    @Suppress("DEPRECATION")
    private fun ensureInit(appContext: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val vib = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val mgr = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    mgr?.defaultVibrator
                } else {
                    appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
            } catch (_: Throwable) {
                null
            }
            cachedVibrator = vib
            hasVibratorHardware = try {
                vib?.hasVibrator() == true
            } catch (_: Throwable) {
                false
            }
            initialized = true
        }
    }

    fun perform(context: Context, prefs: Prefs, kind: Kind = Kind.TICK) {
        if (!prefs.hapticsEnabled) return
        val appCtx = context.applicationContext
        executor.execute {
            try {
                ensureInit(appCtx)
                if (!hasVibratorHardware) return@execute
                val vib = cachedVibrator ?: return@execute
                val effect = when (kind) {
                    Kind.TICK -> tickEffect
                    Kind.CLICK -> clickEffect
                    Kind.HEAVY -> heavyEffect
                }
                vib.vibrate(effect)
            } catch (_: Throwable) {
                // Silently ignore on restricted/no-vibrator devices
            }
        }
    }
}
