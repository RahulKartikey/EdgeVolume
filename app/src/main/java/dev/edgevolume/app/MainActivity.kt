package dev.edgevolume.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), AppUpdater.Listener {

    private lateinit var prefs: Prefs
    private lateinit var palette: ThemePalette
    private lateinit var controller: VolumeController

    private lateinit var statusBadge: TextView
    private lateinit var masterSwitch: Switch
    private lateinit var drawerHost: DrawerHostView

    // App Update Card (shown ONLY when a newer Edge Volume release is available on GitHub)
    private lateinit var appUpdateCard: LinearLayout
    private lateinit var appUpdateTitle: TextView
    private lateinit var appUpdateMeta: TextView
    private lateinit var appUpdateAction: TextView
    private lateinit var appUpdateDismiss: TextView
    private lateinit var appUpdateBarTrack: FrameLayout
    private lateinit var appUpdateBarFill: View
    private lateinit var drawerUpdateSubtitle: TextView

    // Shown ONLY when a permission is missing or a shade notification hint is active
    private lateinit var setupCard: LinearLayout
    private lateinit var overlayRow: View
    private lateinit var batteryRow: View
    private lateinit var dndRow: View
    private var hideNotifRow: View? = null
    private lateinit var overlayAlertRow: View

    private var suppressSwitchCallback = false

    private val styleSegmentUpdaters = mutableListOf<() -> Unit>()
    private val sideSegmentUpdaters = mutableListOf<() -> Unit>()
    private val tapSegmentUpdaters = mutableListOf<() -> Unit>()
    private val sizeSegmentUpdaters = mutableListOf<() -> Unit>()
    private val landSegmentUpdaters = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        palette = ThemePalette.of(this)
        controller = VolumeController(this, prefs)

        setContentView(buildContent())
        configureSystemBars()
        onAppUpdateChanged(AppUpdater.state)
    }

    override fun onStart() {
        super.onStart()
        AppUpdater.addListener(this)
        onAppUpdateChanged(AppUpdater.state)
    }

    override fun onStop() {
        AppUpdater.removeListener(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshSegments()
        AppUpdater.resumePendingInstallIfPermitted(this)
        AppUpdater.checkIfDue(this)
        if (prefs.serviceEnabled && Settings.canDrawOverlays(this) && !OverlayService.isRunning) {
            OverlayService.start(this)
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (::drawerHost.isInitialized && drawerHost.isDrawerOpen()) {
            drawerHost.close()
            return
        }
        super.onBackPressed()
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.statusBarColor = palette.pageBg
        window.navigationBarColor = palette.pageBg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val ic = try {
                window.decorView
                window.insetsController
            } catch (_: Throwable) {
                null
            }
            if (ic != null) {
                val lightFlag =
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                if (!palette.isDark) {
                    ic.setSystemBarsAppearance(lightFlag, lightFlag)
                } else {
                    ic.setSystemBarsAppearance(0, lightFlag)
                }
                return
            }
        }
        var flags = window.decorView.systemUiVisibility
        if (!palette.isDark) {
            flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        } else {
            flags = flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }
        window.decorView.systemUiVisibility = flags
    }

    private fun buildContent(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(palette.pageBg)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = dp(18f)
            setPadding(hPad, dp(10f), hPad, dp(10f))
        }

        root.addView(buildHeader())
        root.addView(buildAppUpdateCard())
        root.addView(buildMasterCard())
        root.addView(buildConditionalSetupCard())
        root.addView(buildControlsCard())

        scroll.addView(root)

        drawerHost = DrawerHostView(this, palette, scroll, buildDrawerContent())
        drawerHost.setOnApplyWindowInsetsListener { _, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                scroll.setPadding(sys.left, sys.top, sys.right, sys.bottom)
                drawerHost.applyDrawerInsets(sys.left, sys.top, sys.bottom)
            } else {
                @Suppress("DEPRECATION")
                val l = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                val t = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                val r = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                val b = insets.systemWindowInsetBottom
                scroll.setPadding(l, t, r, b)
                drawerHost.applyDrawerInsets(l, t, b)
            }
            insets
        }
        return drawerHost
    }

    private fun buildHeader(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(0f), dp(2f), dp(2f), dp(11f))
        }

        val menuBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_menu)
            setColorFilter(palette.textSecondary)
            val p = dp(6f)
            setPadding(dp(2f), p, dp(8f), p)
            layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f)).apply {
                marginEnd = dp(4f)
            }
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                drawerHost.open()
            }
        }

        // Clean pure-text Dark/Light 'Edge Volume' wordmark (zero redundant icon!)
        val wordmark = ImageView(this).apply {
            setImageResource(R.drawable.ic_edgevolume_wordmark)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_START
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24f))
        }

        val spacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        statusBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
        }

        row.addView(menuBtn)
        row.addView(wordmark)
        row.addView(spacer)
        row.addView(statusBadge)
        return row
    }

    private fun buildDrawerContent(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(24f), dp(20f), dp(18f))
        }

        // Clean flagship brand header: pure-text 'Edge Volume' wordmark + subtle version only
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, dp(2f), 0, dp(14f))
        }
        brandRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_edgevolume_wordmark)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_START
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24f))
        })
        brandRow.addView(TextView(this).apply {
            text = "v${AppUpdater.installedVersionName(this@MainActivity)}"
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
            fontFeatureSettings = "tnum"
            setPadding(dp(8f), 0, 0, dp(2f))
        })
        col.addView(brandRow)

        col.addView(makeDivider(topMargin = 0f, bottomMargin = 10f))

        // Clean single Updates row (no technical jargon, no License clutter!)
        val updateRow = makeDrawerItem("Updates", "Up to date · v${AppUpdater.installedVersionName(this)}") {
            drawerHost.close()
            AppUpdater.checkNow(this, manual = true)
        }
        drawerUpdateSubtitle = updateRow.second
        col.addView(updateRow.first)

        // Spacer pushes credit cleanly to bottom of drawer
        col.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })

        col.addView(makeDivider(topMargin = 8f, bottomMargin = 14f))

        // Clean centered GitHub icon + Made with ♥ footer (matches Jamun flagship aesthetic!)
        val footerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(2f))
        }
        footerRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_github)
            setColorFilter(palette.textSecondary)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.segmentBg)
            }
            val p = dp(7f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(10f) }
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                drawerHost.close()
                openExternalUrl("https://github.com/RahulKartikey/EdgeVolume")
            }
        })
        footerRow.addView(buildDrawerFooterCredit())
        col.addView(footerRow)
        return col
    }

    private fun makeDrawerItem(
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val subTv = TextView(this).apply {
            text = subtitle
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            fontFeatureSettings = "tnum"
            setPadding(0, dp(2f), 0, 0)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4f), dp(11f), dp(4f), dp(11f))
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                onClick()
            }
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(subTv)
        }
        return row to subTv
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Throwable) {
            Toast.makeText(this, "No browser found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildMasterCard(): View {
        val card = makeCard(padVertical = 11f)

        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = "Edge handle"
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        masterSwitch = createStyledSwitch().apply {
            setOnCheckedChangeListener { _, checked ->
                if (suppressSwitchCallback) return@setOnCheckedChangeListener
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.CLICK)
                if (checked && !Settings.canDrawOverlays(this@MainActivity)) {
                    prefs.serviceEnabled = true
                    openOverlayPermission()
                    return@setOnCheckedChangeListener
                }
                prefs.serviceEnabled = checked
                if (checked) {
                    OverlayService.start(this@MainActivity)
                } else {
                    OverlayService.stop(this@MainActivity)
                }
                refreshStatus()
            }
        }
        toggleRow.addView(label)
        toggleRow.addView(masterSwitch)
        card.addView(toggleRow)

        val previewBtn = TextView(this).apply {
            text = "Open volume panel"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.accent)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(11f)
                setColor(palette.accentSoft)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(9f)
            }
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                if (Settings.canDrawOverlays(this@MainActivity) && prefs.serviceEnabled) {
                    OverlayService.start(this@MainActivity, OverlayService.ACTION_SHOW_PANEL)
                } else {
                    startActivity(Intent(this@MainActivity, QuickVolumeActivity::class.java))
                }
            }
        }
        card.addView(previewBtn)
        return card
    }

    private fun buildConditionalSetupCard(): View {
        setupCard = makeCard(padVertical = 4f)

        overlayRow = makeMissingPermRow("Display over other apps", "Allow") {
            openOverlayPermission()
        }
        batteryRow = makeMissingPermRow("Unrestricted battery", "Allow") {
            openBatteryPermission()
        }
        dndRow = makeMissingPermRow("Do Not Disturb access", "Silent") {
            openDndPermission()
        }

        setupCard.addView(overlayRow)
        setupCard.addView(batteryRow)
        setupCard.addView(dndRow)

        // On Android 8-12 (e.g. Realme 6 Pro Android 11), our own channel starts enabled.
        // Keep a 1-tap shortcut to hide it; on Android 13+ omitting POST_NOTIFICATIONS keeps it quiet.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val row = makeMissingPermRow("Hide shade notification", "Turn off") {
                openHideNotificationSettings()
            }
            hideNotifRow = row
            setupCard.addView(row)
        }

        // On Android 8+ (especially 13/14/15+), Android System (pkg=android) posts a separate
        // "displaying over other apps" ongoing alert that non-root apps cannot query.
        overlayAlertRow = makeOverlayAlertRow()
        setupCard.addView(overlayAlertRow)

        return setupCard
    }

    private fun makeOverlayAlertRow(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9f), 0, dp(9f))
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                openOverlayAlertNotificationSettings()
            }
            addView(TextView(context).apply {
                text = "Hide 'displaying over apps' alert"
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = dp(10f)
                }
            })
            addView(TextView(context).apply {
                text = "Done"
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(4f)
                }
                setOnClickListener {
                    Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                    prefs.overlayAlertHintDismissed = true
                    refreshStatus()
                }
            })
            addView(TextView(context).apply {
                text = "Turn off"
                setTextColor(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(2f), dp(4f), 0, dp(4f))
            })
        }
    }

    private fun makeMissingPermRow(title: String, action: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9f), 0, dp(9f))
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                onClick()
            }
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(context).apply {
                text = action
                setTextColor(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
        }
    }

    private fun buildControlsCard(): View {
        val card = makeCard(padVertical = 12f)

        card.addView(settingLabel("Style"))
        card.addView(
            makeSegmentedControl(
                options = listOf("Edge Pill", "Ball"),
                isSelected = { idx ->
                    (idx == 0 && prefs.handleStyle == Prefs.HandleStyle.EDGE_PILL) ||
                        (idx == 1 && prefs.handleStyle == Prefs.HandleStyle.ASSISTIVE_BALL)
                },
                onSelect = { idx ->
                    prefs.handleStyle = if (idx == 0) {
                        Prefs.HandleStyle.EDGE_PILL
                    } else {
                        Prefs.HandleStyle.ASSISTIVE_BALL
                    }
                    refreshSegments()
                },
                registry = styleSegmentUpdaters
            )
        )

        card.addView(settingSpacer())

        card.addView(settingLabel("Edge"))
        card.addView(
            makeSegmentedControl(
                options = listOf("Right", "Left"),
                isSelected = { idx ->
                    (idx == 0 && prefs.side == Prefs.Side.RIGHT) ||
                        (idx == 1 && prefs.side == Prefs.Side.LEFT)
                },
                onSelect = { idx ->
                    prefs.side = if (idx == 0) Prefs.Side.RIGHT else Prefs.Side.LEFT
                    refreshSegments()
                },
                registry = sideSegmentUpdaters
            )
        )

        card.addView(settingSpacer())

        card.addView(settingLabel("Tap action"))
        card.addView(
            makeSegmentedControl(
                options = listOf("Swipe only", "4-Slider", "Native"),
                isSelected = { idx ->
                    (idx == 0 && prefs.tapAction == Prefs.TapAction.SWIPE_ONLY) ||
                        (idx == 1 && prefs.tapAction == Prefs.TapAction.CUSTOM_PANEL) ||
                        (idx == 2 && prefs.tapAction == Prefs.TapAction.NATIVE_SLIDER)
                },
                onSelect = { idx ->
                    prefs.tapAction = when (idx) {
                        0 -> Prefs.TapAction.SWIPE_ONLY
                        1 -> Prefs.TapAction.CUSTOM_PANEL
                        else -> Prefs.TapAction.NATIVE_SLIDER
                    }
                    refreshSegments()
                },
                registry = tapSegmentUpdaters
            )
        )

        card.addView(settingSpacer())

        card.addView(settingLabel("Size"))
        card.addView(
            makeSegmentedControl(
                options = listOf("Small", "Normal", "Large"),
                isSelected = { idx -> prefs.handleSize.id == idx },
                onSelect = { idx ->
                    prefs.handleSize = Prefs.HandleSize.fromId(idx)
                    refreshSegments()
                },
                registry = sizeSegmentUpdaters
            )
        )

        card.addView(settingSpacer())

        val opacityHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val opacityLabel = TextView(this).apply {
            text = "Opacity"
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val opacityValue = TextView(this).apply {
            text = "${prefs.idleOpacityPercent}%"
            setTextColor(palette.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            minWidth = dp(40f)
            gravity = Gravity.END
        }
        opacityHeader.addView(opacityLabel)
        opacityHeader.addView(opacityValue)
        card.addView(opacityHeader)

        val opacitySlider = PillSliderView(
            context = this,
            trackColor = palette.trackBg,
            activeColor = palette.accent,
            handleColor = Color.argb(225, 255, 255, 255),
            trackHeightDp = 21f
        ).apply {
            minValue = 5
            maxValue = 75
            value = prefs.idleOpacityPercent
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(30f)
            ).apply {
                topMargin = dp(3f)
            }
            onValueChanged = { value, fromUser ->
                opacityValue.text = "$value%"
                if (fromUser) prefs.idleOpacityPercent = value
            }
        }
        card.addView(opacitySlider)

        card.addView(settingSpacer(8f))

        card.addView(settingLabel("Landscape"))
        card.addView(
            makeSegmentedControl(
                options = listOf("Dim", "Normal", "Hide"),
                isSelected = { idx -> prefs.landscapeBehavior.id == idx },
                onSelect = { idx ->
                    prefs.landscapeBehavior = Prefs.LandscapeBehavior.fromId(idx)
                    refreshSegments()
                },
                registry = landSegmentUpdaters
            )
        )

        card.addView(makeDivider(topMargin = 10f, bottomMargin = 1f))
        card.addView(makeSwitchRow("Haptics", prefs.hapticsEnabled) { prefs.hapticsEnabled = it })
        card.addView(makeDivider())
        card.addView(makeSwitchRow("Start on boot", prefs.startOnBoot) { prefs.startOnBoot = it })
        card.addView(makeDivider(topMargin = 1f, bottomMargin = 4f))

        card.addView(TextView(this).apply {
            text = "Reset position"
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(6f), dp(8f), dp(2f))
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                prefs.resetPosition()
                refreshSegments()
                Toast.makeText(this@MainActivity, "Position reset", Toast.LENGTH_SHORT).show()
            }
        })

        return card
    }

    private fun buildAppUpdateCard(): View {
        appUpdateCard = makeCard(padVertical = 10f).apply {
            visibility = View.GONE
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }
        appUpdateTitle = TextView(this).apply {
            setTextColor(palette.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        appUpdateMeta = TextView(this).apply {
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
            fontFeatureSettings = "tnum"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(appUpdateTitle)
        col.addView(appUpdateMeta)

        appUpdateAction = TextView(this).apply {
            text = "Update"
            setTextColor(if (palette.isDark) Color.parseColor("#0A101C") else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = pillBg(palette.accent)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.CLICK)
                AppUpdater.startDownloadOrInstall(this@MainActivity)
            }
        }

        appUpdateDismiss = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
                marginStart = dp(4f)
            }
            setOnClickListener {
                Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                AppUpdater.dismissCurrent(this@MainActivity)
            }
        }

        row.addView(col)
        row.addView(appUpdateAction)
        row.addView(appUpdateDismiss)
        appUpdateCard.addView(row)

        appUpdateBarTrack = FrameLayout(this).apply {
            visibility = View.GONE
            background = pillBg(palette.trackBg)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(7f)
            ).apply {
                topMargin = dp(8f)
            }
        }
        appUpdateBarFill = View(this).apply {
            background = pillBg(palette.accent)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        appUpdateBarTrack.addView(appUpdateBarFill)
        appUpdateCard.addView(appUpdateBarTrack)
        return appUpdateCard
    }

    private fun buildDrawerFooterCredit(): View {
        return TextView(this).apply {
            val prefix = "Made with "
            val heart = "♥"
            val suffix = " by "
            val author = "Rahul Kartikey"
            val ssb = SpannableStringBuilder("$prefix$heart$suffix$author")
            val heartStart = prefix.length
            ssb.setSpan(
                ForegroundColorSpan(Color.parseColor("#F43F5E")),
                heartStart,
                heartStart + heart.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            val authorStart = heartStart + heart.length + suffix.length
            ssb.setSpan(
                ForegroundColorSpan(palette.textPrimary),
                authorStart,
                authorStart + author.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                StyleSpan(Typeface.BOLD),
                authorStart,
                authorStart + author.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            text = ssb
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        }
    }

    override fun onAppUpdateChanged(state: AppUpdateState) {
        val installed = AppUpdater.installedVersionName(this)
        when (state.phase) {
            AppUpdatePhase.IDLE -> {
                appUpdateCard.visibility = View.GONE
                drawerUpdateSubtitle.text = "Up to date · v$installed"
                drawerUpdateSubtitle.setTextColor(palette.textSecondary)
            }
            AppUpdatePhase.CHECKING -> {
                drawerUpdateSubtitle.text = "Checking for updates…"
                drawerUpdateSubtitle.setTextColor(palette.accent)
            }
            AppUpdatePhase.AVAILABLE -> {
                val rel = state.release ?: return
                appUpdateCard.visibility = View.VISIBLE
                appUpdateBarTrack.visibility = View.GONE
                appUpdateDismiss.visibility = View.VISIBLE
                appUpdateAction.visibility = View.VISIBLE
                appUpdateAction.text = "Update"
                appUpdateTitle.text = "Edge Volume v${rel.versionName} available"
                val kb = if (rel.sizeBytes > 0L) "${(rel.sizeBytes / 1024L).coerceAtLeast(1L)} KB · " else ""
                appUpdateMeta.text = "${kb}Tap to install in-app"
                drawerUpdateSubtitle.text = "v${rel.versionName} available · Tap to update"
                drawerUpdateSubtitle.setTextColor(palette.accent)
            }
            AppUpdatePhase.DOWNLOADING -> {
                val rel = state.release ?: return
                appUpdateCard.visibility = View.VISIBLE
                appUpdateBarTrack.visibility = View.VISIBLE
                appUpdateDismiss.visibility = View.GONE
                appUpdateAction.visibility = View.GONE
                appUpdateTitle.text = "Downloading v${rel.versionName}…"
                val frac = (state.progress / 100f).coerceIn(0f, 1f)
                appUpdateBarTrack.post {
                    val w = (appUpdateBarTrack.width * frac).toInt().coerceAtLeast(dp(8f))
                    appUpdateBarFill.layoutParams = appUpdateBarFill.layoutParams.apply { width = w }
                }
                val kbDone = (state.downloadedBytes / 1024L).coerceAtLeast(1L)
                val kbTot = (state.totalBytes / 1024L).coerceAtLeast(0L)
                appUpdateMeta.text = if (kbTot > 0L) "$kbDone / $kbTot KB" else "$kbDone KB"
            }
            AppUpdatePhase.READY_TO_INSTALL -> {
                val rel = state.release ?: return
                appUpdateCard.visibility = View.VISIBLE
                appUpdateBarTrack.visibility = View.GONE
                appUpdateDismiss.visibility = View.VISIBLE
                appUpdateAction.visibility = View.VISIBLE
                appUpdateAction.text = "Install"
                appUpdateTitle.text = "Edge Volume v${rel.versionName} ready"
                appUpdateMeta.text = "Tap Install to update seamlessly"
            }
        }
    }

    private fun refreshStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val ignoringBattery = isIgnoringBatteryOptimizations()
        val hasDnd = controller.hasDndAccess()
        val showHideNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            hasOverlay &&
            isShadeNotificationVisible()
        val showOverlayAlert = hasOverlay && !prefs.overlayAlertHintDismissed

        suppressSwitchCallback = true
        masterSwitch.isChecked = prefs.serviceEnabled && hasOverlay
        suppressSwitchCallback = false

        when {
            !hasOverlay -> {
                statusBadge.text = "Setup"
                statusBadge.setTextColor(palette.warning)
                statusBadge.background = pillBg(palette.warningSoft)
            }
            prefs.serviceEnabled -> {
                statusBadge.text = "Active"
                statusBadge.setTextColor(palette.positive)
                statusBadge.background = pillBg(palette.positiveSoft)
            }
            else -> {
                statusBadge.text = "Paused"
                statusBadge.setTextColor(palette.textSecondary)
                statusBadge.background = pillBg(palette.segmentBg)
            }
        }

        overlayRow.visibility = if (hasOverlay) View.GONE else View.VISIBLE
        batteryRow.visibility = if (ignoringBattery) View.GONE else View.VISIBLE
        dndRow.visibility = if (hasDnd) View.GONE else View.VISIBLE
        hideNotifRow?.visibility = if (showHideNotif) View.VISIBLE else View.GONE
        overlayAlertRow.visibility = if (showOverlayAlert) View.VISIBLE else View.GONE

        val anyVisible = !hasOverlay || !ignoringBattery || !hasDnd ||
            showHideNotif || showOverlayAlert
        setupCard.visibility = if (anyVisible) View.VISIBLE else View.GONE
    }

    private fun refreshSegments() {
        styleSegmentUpdaters.forEach { it() }
        sideSegmentUpdaters.forEach { it() }
        tapSegmentUpdaters.forEach { it() }
        sizeSegmentUpdaters.forEach { it() }
        landSegmentUpdaters.forEach { it() }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return try {
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Throwable) {
            false
        }
    }

    private fun openOverlayPermission() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryPermission() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Throwable) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Throwable) {
                    // Ignored
                }
            }
        }
    }

    private fun openDndPermission() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        } catch (_: Throwable) {
            Toast.makeText(this, "Open Sound settings for DND access", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isShadeNotificationVisible(): Boolean {
        return try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.areNotificationsEnabled()) return false
            val ch = nm.getNotificationChannel(OverlayService.CHANNEL_ID)
            ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
        } catch (_: Throwable) {
            false
        }
    }

    private fun openHideNotificationSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, OverlayService.CHANNEL_ID)
                }
            )
        } catch (_: Throwable) {
            try {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    }
                )
            } catch (_: Throwable) {
                // Ignored
            }
        }
    }

    private fun openOverlayAlertNotificationSettings() {
        val isAndroid12Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val isSamsungOneUi14Plus =
            Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        if (!isAndroid12Plus) {
            launchOverlayAlertChannelSettings()
            return
        }

        if (isSecureOverlaySettingsEnabled()) {
            Toast.makeText(
                this,
                "Turn 'Allow notifications' OFF, then turn 'Allow screen overlays on Settings' back OFF",
                Toast.LENGTH_LONG
            ).show()
            launchOverlayAlertChannelSettings()
            return
        }

        if (isFinishing || isDestroyed) return
        val baseMsg =
            "On Android 12+, Settings hides overlays by default, so turning this alert off fails silently.\n\n" +
                "1. Turn ON Developer options → 'Allow screen overlays on Settings'\n" +
                "2. Return and tap 'Open setting' → turn 'Allow notifications' OFF\n" +
                "3. Turn 'Allow screen overlays on Settings' back OFF (alert stays hidden)"
        val msg = if (isSamsungOneUi14Plus) {
            "$baseMsg\n\nIf you don't see a toggle: Settings → Notifications → Advanced settings → " +
                "turn ON 'Manage notification categories for each app'."
        } else {
            baseMsg
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Hide 'displaying over apps' alert")
            .setMessage(msg)
            .setNegativeButton("Cancel", null)

        if (isDeveloperOptionsEnabled()) {
            builder
                .setPositiveButton("Developer options") { _, _ ->
                    openDeveloperOptions()
                }
                .setNeutralButton("Open setting") { _, _ ->
                    launchOverlayAlertChannelSettings()
                }
        } else {
            builder.setPositiveButton("Open setting") { _, _ ->
                launchOverlayAlertChannelSettings()
            }
        }
        builder.show()
    }

    private fun isSecureOverlaySettingsEnabled(): Boolean {
        return try {
            Settings.Secure.getInt(contentResolver, "secure_overlay_settings", 0) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun isDeveloperOptionsEnabled(): Boolean {
        return try {
            Settings.Global.getInt(
                contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) == 1
        } catch (_: Throwable) {
            false
        }
    }

    private fun openDeveloperOptions() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Throwable) {
                Toast.makeText(
                    this,
                    "Open Settings → Developer options",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun launchOverlayAlertChannelSettings() {
        val channelId = "com.android.server.wm.AlertWindowNotification - $packageName"
        try {
            startActivity(
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, "android")
                    putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                }
            )
            return
        } catch (_: Throwable) {
            // Fall back to Android System notification settings
        }
        try {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, "android")
                }
            )
            return
        } catch (_: Throwable) {
            // Fall back to Android System app info
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:android")
                )
            )
        } catch (_: Throwable) {
            Toast.makeText(
                this,
                "Open Settings → Apps → Android System → Notifications",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // --- Minimal UI builders ---

    private fun createStyledSwitch(): Switch {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val thumbColors = intArrayOf(
            Color.WHITE,
            if (palette.isDark) Color.parseColor("#CBD5E1") else Color.WHITE
        )
        val trackColors = intArrayOf(
            palette.accent,
            palette.trackBg
        )
        return Switch(this).apply {
            thumbTintList = ColorStateList(states, thumbColors)
            trackTintList = ColorStateList(states, trackColors)
        }
    }

    private fun makeCard(padVertical: Float = 12f): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(18f)
                setColor(palette.cardBg)
                setStroke(dp(1f).coerceAtLeast(1), palette.cardBorder)
            }
            setPadding(dp(15f), dp(padVertical), dp(15f), dp(padVertical))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(9f)
            }
        }
    }

    private fun makeSwitchRow(
        title: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7f), 0, dp(7f))
            addView(TextView(context).apply {
                text = title
                setTextColor(palette.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(createStyledSwitch().apply {
                isChecked = checked
                setOnCheckedChangeListener { _, isChecked ->
                    onChanged(isChecked)
                    Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                }
            })
        }
    }

    private fun makeSegmentedControl(
        options: List<String>,
        isSelected: (Int) -> Boolean,
        onSelect: (Int) -> Unit,
        registry: MutableList<() -> Unit>
    ): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(10.5f)
                setColor(palette.segmentBg)
            }
            val p = dp(3f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(34f)
            )
        }
        options.forEachIndexed { idx, label ->
            // Dedicated GradientDrawable per item avoids shared-drawable callback corruption
            val itemPill = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(8f)
                setColor(palette.segmentSelectedBg)
            }
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    Haptics.perform(this@MainActivity, prefs, Haptics.Kind.TICK)
                    onSelect(idx)
                }
            }
            var wasActive: Boolean? = null
            val updater = {
                val active = isSelected(idx)
                if (wasActive != active) {
                    wasActive = active
                    tv.setTextColor(if (active) palette.textPrimary else palette.textSecondary)
                    tv.background = if (active) itemPill else null
                    tv.elevation = if (active && !palette.isDark) dpF(1.5f) else 0f
                }
            }
            registry.add(updater)
            bar.addView(tv)
        }
        return bar
    }

    private fun settingLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(2f), 0, 0, dp(5f))
        }
    }

    private fun settingSpacer(dpHeight: Float = 9f): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(dpHeight)
            )
        }
    }

    private fun makeDivider(topMargin: Float = 0f, bottomMargin: Float = 0f): View {
        return View(this).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(0.8f).coerceAtLeast(1)
            ).apply {
                this.topMargin = dp(topMargin)
                this.bottomMargin = dp(bottomMargin)
            }
        }
    }

    private fun pillBg(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(20f)
            setColor(color)
        }
    }
}
