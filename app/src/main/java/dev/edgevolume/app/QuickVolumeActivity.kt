package dev.edgevolume.app

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast

/**
 * Translucent single-instance fallback panel opened from the Quick Settings tile
 * or notification action. Works even when the floating overlay service is paused.
 */
class QuickVolumeActivity : Activity() {

    private var panelView: VolumeCardView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val prefs = Prefs(this)
        val palette = ThemePalette.of(this)
        val controller = VolumeController(this, prefs)

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { dismissAndFinish() }
        }

        val card = VolumeCardView(
            context = this,
            prefs = prefs,
            controller = controller,
            palette = palette,
            fromRight = prefs.side == Prefs.Side.RIGHT,
            onRequestClose = { dismissAndFinish() },
            onRequestDndSettings = { openDndSettings() },
            onOpenAppSettings = {
                startActivity(Intent(this, MainActivity::class.java))
                dismissAndFinish()
            },
            onOpenSystemSound = { openSystemSoundSettings() }
        )

        val lp = FrameLayout.LayoutParams(
            card.preferredWidthPx(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        card.setCompactMode(isLand)
        root.addView(card, lp)
        setContentView(root)
        panelView = card
        card.onPrepareShow(prefs.side == Prefs.Side.RIGHT, palette)
        card.animateIn()
    }

    private fun dismissAndFinish() {
        val card = panelView ?: run {
            finish()
            return
        }
        panelView = null
        card.animateOut {
            finish()
            disableExitTransition()
        }
    }

    private fun openDndSettings() {
        try {
            Toast.makeText(
                this,
                "Allow Edge Volume for Silent mode",
                Toast.LENGTH_SHORT
            ).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        } catch (_: Throwable) {
            Toast.makeText(this, "Open Sound settings to allow DND access", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun openSystemSoundSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
        } catch (_: Throwable) {
            // Ignored
        }
        finish()
    }

    private fun disableExitTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onPause() {
        super.onPause()
        panelView?.onAfterHide()
        finish()
        disableExitTransition()
    }

    override fun onDestroy() {
        panelView?.destroy()
        panelView = null
        super.onDestroy()
    }
}
