package dev.edgevolume.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayService : Service(), SharedPreferences.OnSharedPreferenceChangeListener {

    private enum class PanelState {
        HIDDEN,
        PREPARING,
        SHOWING,
        VISIBLE,
        HIDING
    }

    private data class ScreenBounds(
        val width: Int,
        val height: Int,
        val topInset: Int,
        val bottomInset: Int
    )

    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private lateinit var volumeController: VolumeController
    private val mainHandler = Handler(Looper.getMainLooper())
    private val snapInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var handleIsBall = false

    // Single persistent cached VolumeCardView window — zero view re-inflation on swipe.
    private var panelView: VolumeCardView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelAttached = false
    private var panelState = PanelState.HIDDEN
    private var panelOpenGen = 0

    private var snapAnimator: ValueAnimator? = null
    private var cachedBounds = ScreenBounds(1080, 2400, 0, 0)
    private var isLandscape = false
    private var lastUiNightMask = 0
    private var systemReceiverRegistered = false
    private var prefListenerRegistered = false
    private var lastServicePosWriteMs = 0L

    private var touchSlop = 16
    private var longPressRunnable: Runnable? = null
    private val idleDimRunnable = Runnable { applyIdleOpacity(animate = true) }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    hidePanelImmediate()
                    mainHandler.removeCallbacks(idleDimRunnable)
                }
                Intent.ACTION_CONFIGURATION_CHANGED -> {
                    val cfg = resources.configuration
                    val nowLand = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                    val nowNight = cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK
                    val newBounds = computeScreenBounds(nowLand)
                    if (nowLand != isLandscape || nowNight != lastUiNightMask ||
                        newBounds.width != cachedBounds.width ||
                        newBounds.height != cachedBounds.height
                    ) {
                        val themeChanged = nowNight != lastUiNightMask
                        isLandscape = nowLand
                        lastUiNightMask = nowNight
                        cachedBounds = newBounds
                        if (panelState != PanelState.HIDDEN) {
                            hidePanelImmediate()
                        }
                        if (themeChanged) {
                            panelView?.applyTheme(ThemePalette.of(this@OverlayService))
                        }
                        if (shouldHideInCurrentOrientation()) {
                            removeHandle()
                        } else if (handleView == null) {
                            rebuildHandle()
                        } else {
                            repositionHandleInPlace(ThemePalette.of(this@OverlayService))
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        volumeController = VolumeController(this, prefs)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        lastUiNightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        cachedBounds = computeScreenBounds(isLandscape)
        isRunning = true

        startAsForeground()
        registerSystemReceiver()
        prefs.registerListener(this)
        prefListenerRegistered = true

        if (Settings.canDrawOverlays(this) && prefs.serviceEnabled) {
            rebuildHandle()
            mainHandler.postDelayed({ ensurePanelAttachedHidden() }, 250L)
        } else {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this) || !prefs.serviceEnabled) {
            if (intent?.action == ACTION_PAUSE) {
                prefs.serviceEnabled = false
            }
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_PAUSE -> {
                prefs.serviceEnabled = false
                hidePanelImmediate()
                removeHandle()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_PANEL -> showVolumePanel()
            ACTION_SHOW_NATIVE -> volumeController.showNativeVolumeUi()
            ACTION_REFRESH -> rebuildHandle()
            else -> if (handleView == null) rebuildHandle()
        }
        return START_STICKY
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        when (key) {
            Prefs.KEY_SERVICE_ENABLED -> {
                if (!prefs.serviceEnabled) {
                    hidePanelImmediate()
                    removeHandle()
                    stopSelf()
                } else if (handleView == null) {
                    rebuildHandle()
                }
            }
            Prefs.KEY_HANDLE_STYLE -> {
                mainHandler.post { rebuildHandle() }
            }
            Prefs.KEY_SIDE -> {
                if (SystemClock.uptimeMillis() - lastServicePosWriteMs < 250L) return
                mainHandler.post {
                    if (handleView != null) {
                        repositionHandleInPlace(ThemePalette.of(this))
                    }
                }
            }
            Prefs.KEY_HANDLE_SIZE,
            Prefs.KEY_LANDSCAPE_BEHAVIOR -> {
                mainHandler.post {
                    if (shouldHideInCurrentOrientation()) {
                        removeHandle()
                    } else if (handleView == null) {
                        rebuildHandle()
                    } else {
                        repositionHandleInPlace(ThemePalette.of(this))
                    }
                }
            }
            Prefs.KEY_PORTRAIT_Y,
            Prefs.KEY_LANDSCAPE_Y -> {
                if (SystemClock.uptimeMillis() - lastServicePosWriteMs < 250L) return
                mainHandler.post {
                    if (handleView != null) {
                        repositionHandleInPlace(ThemePalette.of(this))
                    }
                }
            }
            Prefs.KEY_IDLE_OPACITY -> {
                mainHandler.post {
                    mainHandler.removeCallbacks(idleDimRunnable)
                    applyIdleOpacity(animate = false)
                }
            }
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(channel)

        val openAppPi = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_volume)
            .setContentTitle(getString(R.string.notif_title))
            .setContentIntent(openAppPi)
            .setOngoing(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun computeScreenBounds(landscape: Boolean): ScreenBounds {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or
                    WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout()
            )
            ScreenBounds(
                width = metrics.bounds.width(),
                height = metrics.bounds.height(),
                topInset = insets.top,
                bottomInset = insets.bottom
            )
        } else {
            val dm = resources.displayMetrics
            val statusBarH = getDimenPx("status_bar_height", dp(28f))
            val navBarH = getDimenPx("navigation_bar_height", dp(44f))
            ScreenBounds(
                width = dm.widthPixels,
                height = dm.heightPixels,
                topInset = statusBarH,
                bottomInset = if (landscape) 0 else navBarH
            )
        }
    }

    private fun getDimenPx(name: String, fallback: Int): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else fallback
    }

    private fun shouldHideInCurrentOrientation(): Boolean =
        isLandscape && prefs.landscapeBehavior == Prefs.LandscapeBehavior.HIDE

    private fun rebuildHandle() {
        if (!Settings.canDrawOverlays(this) || !prefs.serviceEnabled) return

        cancelLongPress()
        snapAnimator?.cancel()
        mainHandler.removeCallbacks(idleDimRunnable)
        removeHandle()

        if (shouldHideInCurrentOrientation()) return

        cachedBounds = computeScreenBounds(isLandscape)
        val palette = ThemePalette.of(this)
        val rightSide = prefs.side == Prefs.Side.RIGHT
        val yFraction = if (isLandscape) prefs.landscapeYFraction else prefs.portraitYFraction
        val isBall = prefs.handleStyle == Prefs.HandleStyle.ASSISTIVE_BALL

        val view: View
        val w: Int
        val h: Int
        if (isBall) {
            val ball = AssistiveBallView(this)
            ball.applyAppearance(prefs.handleSize, palette, dragging = false)
            view = ball
            w = ball.getTouchSizePx()
            h = ball.getTouchSizePx()
        } else {
            val pill = EdgePillView(this)
            pill.applyAppearance(rightSide, prefs.handleSize, palette, dragging = false)
            view = pill
            w = pill.getTouchWidthPx()
            h = pill.getTouchHeightPx()
        }

        val minY = cachedBounds.topInset + dp(12f)
        val maxY = (cachedBounds.height - cachedBounds.bottomInset - h - dp(12f)).coerceAtLeast(minY)
        val y = (minY + (maxY - minY) * yFraction).roundToInt().coerceIn(minY, maxY)
        val sideMargin = if (isBall) dp(6f) else 0
        val x = if (rightSide) cachedBounds.width - w - sideMargin else sideMargin

        val lp = WindowManager.LayoutParams(
            w,
            h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        view.setOnTouchListener(
            if (isBall) createBallTouchListener(view as AssistiveBallView)
            else createPillTouchListener(view as EdgePillView)
        )

        handleView = view
        handleParams = lp
        handleIsBall = isBall
        try {
            windowManager.addView(view, lp)
            applyGestureExclusion(view, w, h)
            val panelShowing = panelState != PanelState.HIDDEN && panelState != PanelState.PREPARING
            view.alpha = if (panelShowing) 0f else computeIdleAlpha()
            view.visibility = if (panelShowing) View.INVISIBLE else View.VISIBLE
        } catch (_: Throwable) {
            handleView = null
            handleParams = null
        }
    }

    private fun applyGestureExclusion(view: View, w: Int, h: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                // Prevent Android 10-16 edge back-swipe gesture from fighting the floating volume handle
                view.systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
            } catch (_: Throwable) {
            }
        }
    }

    private fun repositionHandleInPlace(palette: ThemePalette) {
        val view = handleView ?: return
        val lp = handleParams ?: return
        val rightSide = prefs.side == Prefs.Side.RIGHT
        val yFraction = if (isLandscape) prefs.landscapeYFraction else prefs.portraitYFraction

        val w: Int
        val h: Int
        if (handleIsBall && view is AssistiveBallView) {
            view.applyAppearance(prefs.handleSize, palette, dragging = false)
            w = view.getTouchSizePx()
            h = view.getTouchSizePx()
        } else if (view is EdgePillView) {
            view.applyAppearance(rightSide, prefs.handleSize, palette, dragging = false)
            w = view.getTouchWidthPx()
            h = view.getTouchHeightPx()
        } else {
            return
        }

        val minY = cachedBounds.topInset + dp(12f)
        val maxY = (cachedBounds.height - cachedBounds.bottomInset - h - dp(12f)).coerceAtLeast(minY)
        val sideMargin = if (handleIsBall) dp(6f) else 0
        lp.width = w
        lp.height = h
        lp.x = if (rightSide) cachedBounds.width - w - sideMargin else sideMargin
        lp.y = (minY + (maxY - minY) * yFraction).roundToInt().coerceIn(minY, maxY)

        if (panelState == PanelState.HIDDEN) {
            view.alpha = computeIdleAlpha()
            view.visibility = View.VISIBLE
        }
        try {
            windowManager.updateViewLayout(view, lp)
            applyGestureExclusion(view, w, h)
        } catch (_: Throwable) {
            rebuildHandle()
        }
    }

    private fun computeIdleAlpha(): Float {
        val base = prefs.idleOpacityPercent / 100f
        return if (isLandscape && prefs.landscapeBehavior == Prefs.LandscapeBehavior.DIM_MORE) {
            (base * 0.55f).coerceAtLeast(0.06f)
        } else {
            base
        }
    }

    private fun applyIdleOpacity(animate: Boolean) {
        val view = handleView ?: return
        if (panelState != PanelState.HIDDEN) return
        val target = computeIdleAlpha()
        view.animate().cancel()
        if (animate) {
            view.animate()
                .alpha(target)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .start()
        } else {
            view.alpha = target
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }

    private fun wakeHandle() {
        mainHandler.removeCallbacks(idleDimRunnable)
        handleView?.let {
            it.animate().cancel()
            it.animate().alpha(0.95f).setDuration(85L).start()
        }
    }

    private fun scheduleIdleDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createPillTouchListener(pill: EdgePillView): View.OnTouchListener {
        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var dragging = false
        var swiped = false
        var pointerId = -1
        var currentRight = prefs.side == Prefs.Side.RIGHT
        var dragMinY = 0
        var dragMaxY = 0
        var dragWidth = 0
        val inwardThreshold = dpF(12f)

        return View.OnTouchListener { _, event ->
            val lp = handleParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerId = event.getPointerId(0)
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = lp.y
                    dragging = false
                    swiped = false
                    currentRight = prefs.side == Prefs.Side.RIGHT
                    dragMinY = cachedBounds.topInset + dp(12f)
                    dragMaxY = (cachedBounds.height - cachedBounds.bottomInset - lp.height - dp(12f))
                        .coerceAtLeast(dragMinY)
                    dragWidth = cachedBounds.width

                    wakeHandle()
                    pill.setPressedExpansion(true)

                    cancelLongPress()
                    longPressRunnable = Runnable {
                        dragging = true
                        Haptics.perform(this, prefs, Haptics.Kind.CLICK)
                        pill.applyAppearance(
                            rightSide = currentRight,
                            size = prefs.handleSize,
                            newPalette = ThemePalette.of(this),
                            dragging = true
                        )
                    }
                    mainHandler.postDelayed(longPressRunnable!!, PILL_LONG_PRESS_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY

                    if (!dragging && !swiped) {
                        val inwardDelta = if (currentRight) -dx else dx
                        if (inwardDelta > inwardThreshold && abs(dx) > abs(dy) * 0.5f) {
                            swiped = true
                            cancelLongPress()
                            pill.setPressedExpansion(false)
                            Haptics.perform(this, prefs, Haptics.Kind.CLICK)
                            performSecondaryAction()
                            scheduleIdleDim()
                            return@OnTouchListener true
                        }
                        if (abs(dy) > touchSlop * 1.4f || abs(dx) > touchSlop * 1.4f) {
                            cancelLongPress()
                        }
                    } else if (dragging) {
                        val nextY = (startY + dy).roundToInt().coerceIn(dragMinY, dragMaxY)
                        val nextRight = event.rawX >= dragWidth * 0.5f
                        val nextX = if (nextRight) dragWidth - lp.width else 0
                        if (nextY != lp.y || nextX != lp.x) {
                            lp.y = nextY
                            lp.x = nextX
                            if (nextRight != currentRight) {
                                currentRight = nextRight
                                pill.applyAppearance(
                                    rightSide = currentRight,
                                    size = prefs.handleSize,
                                    newPalette = ThemePalette.of(this),
                                    dragging = true
                                )
                            }
                            try {
                                windowManager.updateViewLayout(pill, lp)
                            } catch (_: Throwable) {
                                // Removed mid-drag
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    pill.setPressedExpansion(false)

                    if (dragging) {
                        val newSide = if (currentRight) Prefs.Side.RIGHT else Prefs.Side.LEFT
                        val frac = if (dragMaxY > dragMinY) {
                            (lp.y - dragMinY).toFloat() / (dragMaxY - dragMinY).toFloat()
                        } else {
                            0.45f
                        }
                        pill.applyAppearance(
                            rightSide = currentRight,
                            size = prefs.handleSize,
                            newPalette = ThemePalette.of(this),
                            dragging = false
                        )
                        lastServicePosWriteMs = SystemClock.uptimeMillis()
                        saveYFraction(frac)
                        if (newSide != prefs.side) {
                            prefs.side = newSide
                        }
                        Haptics.perform(this, prefs, Haptics.Kind.TICK)
                        scheduleIdleDim()
                    } else if (!swiped && event.actionMasked == MotionEvent.ACTION_UP &&
                        event.getPointerId(0) == pointerId
                    ) {
                        val dx = abs(event.rawX - downRawX)
                        val dy = abs(event.rawY - downRawY)
                        if (dx < touchSlop * 1.5f && dy < touchSlop * 1.5f) {
                            if (prefs.tapAction != Prefs.TapAction.SWIPE_ONLY) {
                                Haptics.perform(this, prefs, Haptics.Kind.TICK)
                                performPrimaryAction()
                            }
                        }
                        scheduleIdleDim()
                    } else {
                        scheduleIdleDim()
                    }
                    dragging = false
                    swiped = false
                    true
                }

                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBallTouchListener(ball: AssistiveBallView): View.OnTouchListener {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var dragMinY = 0
        var dragMaxY = 0
        var dragWidth = 0
        val margin = dp(6f)

        return View.OnTouchListener { _, event ->
            val lp = handleParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    longPressed = false
                    dragMinY = cachedBounds.topInset + dp(10f)
                    dragMaxY = (cachedBounds.height - cachedBounds.bottomInset - lp.height - dp(10f))
                        .coerceAtLeast(dragMinY)
                    dragWidth = cachedBounds.width

                    wakeHandle()
                    ball.animate().scaleX(0.92f).scaleY(0.92f).setDuration(85L).start()

                    cancelLongPress()
                    longPressRunnable = Runnable {
                        if (!dragging) {
                            longPressed = true
                            Haptics.perform(this, prefs, Haptics.Kind.CLICK)
                            performSecondaryAction()
                            scheduleIdleDim()
                        }
                    }
                    mainHandler.postDelayed(longPressRunnable!!, BALL_LONG_PRESS_MS)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && !longPressed && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        cancelLongPress()
                        ball.applyAppearance(
                            size = prefs.handleSize,
                            newPalette = ThemePalette.of(this),
                            dragging = true
                        )
                        ball.animate().scaleX(1.06f).scaleY(1.06f).setDuration(90L).start()
                    }
                    if (dragging) {
                        val nextX = (startX + dx).roundToInt().coerceIn(0, dragWidth - lp.width)
                        val nextY = (startY + dy).roundToInt().coerceIn(dragMinY, dragMaxY)
                        if (nextX != lp.x || nextY != lp.y) {
                            lp.x = nextX
                            lp.y = nextY
                            try {
                                windowManager.updateViewLayout(ball, lp)
                            } catch (_: Throwable) {
                                // Ignore
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    ball.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()

                    if (dragging) {
                        val centerX = lp.x + lp.width * 0.5f
                        val snapRight = centerX >= dragWidth * 0.5f
                        val targetX = if (snapRight) dragWidth - lp.width - margin else margin
                        val frac = if (dragMaxY > dragMinY) {
                            (lp.y - dragMinY).toFloat() / (dragMaxY - dragMinY).toFloat()
                        } else {
                            0.45f
                        }

                        ball.applyAppearance(
                            size = prefs.handleSize,
                            newPalette = ThemePalette.of(this),
                            dragging = false
                        )
                        animateSnapX(ball, lp, targetX) {
                            val newSide = if (snapRight) Prefs.Side.RIGHT else Prefs.Side.LEFT
                            lastServicePosWriteMs = SystemClock.uptimeMillis()
                            saveYFraction(frac)
                            if (newSide != prefs.side) {
                                prefs.side = newSide
                            }
                            scheduleIdleDim()
                        }
                    } else if (!longPressed && event.actionMasked == MotionEvent.ACTION_UP) {
                        Haptics.perform(this, prefs, Haptics.Kind.TICK)
                        performPrimaryAction()
                        scheduleIdleDim()
                    } else {
                        scheduleIdleDim()
                    }
                    dragging = false
                    longPressed = false
                    true
                }

                else -> false
            }
        }
    }

    private fun animateSnapX(
        view: View,
        lp: WindowManager.LayoutParams,
        targetX: Int,
        onComplete: () -> Unit
    ) {
        snapAnimator?.cancel()
        val fromX = lp.x
        snapAnimator = ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 190L
            interpolator = snapInterpolator
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                try {
                    windowManager.updateViewLayout(view, lp)
                } catch (_: Throwable) {
                    cancel()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onComplete()
                }
            })
            start()
        }
    }

    private fun saveYFraction(frac: Float) {
        if (isLandscape) {
            prefs.landscapeYFraction = frac
        } else {
            prefs.portraitYFraction = frac
        }
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun performPrimaryAction() {
        when (prefs.tapAction) {
            Prefs.TapAction.SWIPE_ONLY -> {
                if (prefs.handleStyle == Prefs.HandleStyle.ASSISTIVE_BALL) {
                    toggleVolumePanel()
                }
            }
            Prefs.TapAction.CUSTOM_PANEL -> toggleVolumePanel()
            Prefs.TapAction.NATIVE_SLIDER -> volumeController.showNativeVolumeUi()
        }
    }

    private fun performSecondaryAction() {
        toggleVolumePanel()
    }

    private fun toggleVolumePanel() {
        if (panelState == PanelState.VISIBLE ||
            panelState == PanelState.SHOWING ||
            panelState == PanelState.PREPARING
        ) {
            closeVolumePanel()
        } else {
            showVolumePanel()
        }
    }

    private fun ensurePanelAttachedHidden(): Boolean {
        if (panelAttached && panelView != null && panelParams != null) return true
        if (!Settings.canDrawOverlays(this)) return false

        val rightSide = prefs.side == Prefs.Side.RIGHT
        val card = VolumeCardView(
            context = this,
            prefs = prefs,
            controller = volumeController,
            palette = ThemePalette.of(this),
            fromRight = rightSide,
            onRequestClose = { closeVolumePanel() },
            onRequestDndSettings = {
                closeVolumePanel()
                try {
                    Toast.makeText(
                        this,
                        "Allow Edge Volume for Silent mode",
                        Toast.LENGTH_SHORT
                    ).show()
                    startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Throwable) {
                    // Ignore
                }
            },
            onOpenAppSettings = {
                closeVolumePanel()
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            },
            onOpenSystemSound = {
                closeVolumePanel()
                try {
                    startActivity(
                        Intent(Settings.ACTION_SOUND_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Throwable) {
                    // Ignore
                }
            }
        )

        card.visibility = View.GONE
        val lp = WindowManager.LayoutParams(
            0,
            0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            HIDDEN_PANEL_FLAGS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        return try {
            windowManager.addView(card, lp)
            panelView = card
            panelParams = lp
            panelAttached = true
            panelState = PanelState.HIDDEN
            true
        } catch (_: Throwable) {
            card.destroy()
            panelView = null
            panelParams = null
            panelAttached = false
            panelState = PanelState.HIDDEN
            false
        }
    }

    /**
     * Fetches fresh audio state on ev-audio (~3-5ms, 0ms UI thread block) BEFORE revealing
     * the cached card so Frame 1 always displays exact live volumes & Call visibility.
     */
    private fun showVolumePanel() {
        if (!Settings.canDrawOverlays(this)) return
        if (!ensurePanelAttachedHidden()) return
        if (panelState == PanelState.PREPARING ||
            panelState == PanelState.SHOWING ||
            panelState == PanelState.VISIBLE
        ) {
            return
        }

        val gen = ++panelOpenGen
        panelState = PanelState.PREPARING

        volumeController.readSnapshotAsync { snap ->
            if (gen != panelOpenGen || panelState != PanelState.PREPARING) return@readSnapshotAsync
            val card = panelView ?: run {
                panelState = PanelState.HIDDEN
                return@readSnapshotAsync
            }
            val lp = panelParams ?: run {
                panelState = PanelState.HIDDEN
                return@readSnapshotAsync
            }

            val rightSide = prefs.side == Prefs.Side.RIGHT
            val palette = ThemePalette.of(this)
            card.setCompactMode(isLandscape)
            card.onPrepareShowWithSnapshot(rightSide, palette, snap)

            val panelW = card.preferredWidthPx()
            val estHeight = dp(
                when {
                    isLandscape && snap.inCall -> 326f
                    isLandscape -> 280f
                    snap.inCall -> 412f
                    else -> 360f
                }
            )
            val yFraction = if (isLandscape) prefs.landscapeYFraction else prefs.portraitYFraction
            val handleCenterY = cachedBounds.topInset +
                ((cachedBounds.height - cachedBounds.topInset - cachedBounds.bottomInset) * yFraction)
                    .roundToInt()

            val padV = dp(if (isLandscape) 8f else 14f)
            val minY = cachedBounds.topInset + padV
            val maxY = (cachedBounds.height - cachedBounds.bottomInset - estHeight - padV)
                .coerceAtLeast(minY)
            val panelY = (handleCenterY - estHeight / 2).coerceIn(minY, maxY)
            val sidePad = dp(10f)
            val panelX = if (rightSide) cachedBounds.width - panelW - sidePad else sidePad

            lp.width = panelW
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            lp.x = panelX
            lp.y = panelY
            lp.flags = VISIBLE_PANEL_FLAGS

            panelState = PanelState.SHOWING
            card.visibility = View.VISIBLE
            handleView?.visibility = View.INVISIBLE
            try {
                windowManager.updateViewLayout(card, lp)
            } catch (_: Throwable) {
                hidePanelImmediate()
                return@readSnapshotAsync
            }
            card.animateIn {
                if (gen == panelOpenGen && panelState == PanelState.SHOWING) {
                    panelState = PanelState.VISIBLE
                }
            }
        }
    }

    private fun closeVolumePanel() {
        if (panelState == PanelState.HIDDEN || panelState == PanelState.HIDING) return
        if (panelState == PanelState.PREPARING) {
            panelOpenGen++
            panelState = PanelState.HIDDEN
            return
        }
        val card = panelView ?: return
        val lp = panelParams ?: return
        val gen = ++panelOpenGen
        panelState = PanelState.HIDING
        card.animateOut {
            if (gen != panelOpenGen || panelState != PanelState.HIDING) return@animateOut
            card.visibility = View.GONE
            lp.width = 0
            lp.height = 0
            lp.flags = HIDDEN_PANEL_FLAGS
            try {
                windowManager.updateViewLayout(card, lp)
            } catch (_: Throwable) {
                // Ignore
            }
            panelState = PanelState.HIDDEN
            handleView?.let { hv ->
                hv.visibility = View.VISIBLE
                hv.alpha = computeIdleAlpha()
            }
        }
    }

    private fun hidePanelImmediate() {
        panelOpenGen++
        val card = panelView ?: run {
            panelState = PanelState.HIDDEN
            return
        }
        val lp = panelParams ?: run {
            panelState = PanelState.HIDDEN
            return
        }
        card.onAfterHide()
        card.visibility = View.GONE
        lp.width = 0
        lp.height = 0
        lp.flags = HIDDEN_PANEL_FLAGS
        try {
            windowManager.updateViewLayout(card, lp)
        } catch (_: Throwable) {
            // Ignore
        }
        panelState = PanelState.HIDDEN
        handleView?.let { hv ->
            hv.visibility = View.VISIBLE
            hv.alpha = computeIdleAlpha()
        }
    }

    private fun removePanelWindow() {
        panelOpenGen++
        val card = panelView ?: return
        panelView = null
        panelParams = null
        panelAttached = false
        panelState = PanelState.HIDDEN
        card.destroy()
        try {
            windowManager.removeView(card)
        } catch (_: Throwable) {
            // Already detached
        }
    }

    private fun removeHandle() {
        val view = handleView ?: return
        handleView = null
        handleParams = null
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
            // Already detached
        }
    }

    private fun registerSystemReceiver() {
        if (systemReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(systemReceiver, filter)
        }
        systemReceiverRegistered = true
    }

    override fun onDestroy() {
        isRunning = false
        cancelLongPress()
        snapAnimator?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        removePanelWindow()
        removeHandle()
        if (prefListenerRegistered) {
            prefs.unregisterListener(this)
            prefListenerRegistered = false
        }
        if (systemReceiverRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Throwable) {
                // Ignore
            }
            systemReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        internal const val CHANNEL_ID = "edge_volume_handle"
        private const val NOTIF_ID = 4201
        private const val IDLE_DIM_DELAY_MS = 2300L
        private const val PILL_LONG_PRESS_MS = 240L
        private const val BALL_LONG_PRESS_MS = 310L

        private const val VISIBLE_PANEL_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        private const val HIDDEN_PANEL_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        const val ACTION_START = "dev.edgevolume.app.START"
        const val ACTION_PAUSE = "dev.edgevolume.app.PAUSE"
        const val ACTION_SHOW_PANEL = "dev.edgevolume.app.SHOW_PANEL"
        const val ACTION_SHOW_NATIVE = "dev.edgevolume.app.SHOW_NATIVE"
        const val ACTION_REFRESH = "dev.edgevolume.app.REFRESH"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context, action: String = ACTION_START) {
            val intent = Intent(context, OverlayService::class.java).setAction(action)
            try {
                context.startForegroundService(intent)
            } catch (_: Throwable) {
                // Gracefully avoid ForegroundServiceStartNotAllowedException
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, OverlayService::class.java))
            } catch (_: Throwable) {
                // Ignore
            }
        }
    }
}
