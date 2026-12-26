package dev.edgevolume.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun Context.dp(value: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
        .roundToInt()

internal fun Context.dpF(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

/**
 * Zero-allocation native capsule slider designed for 60/90/120Hz displays.
 * Draws a true rounded pill cap using pure GPU drawRoundRect (clipPath only below 1-cap sliver).
 */
class PillSliderView(
    context: Context,
    private var trackColor: Int,
    private var activeColor: Int,
    private var handleColor: Int,
    trackHeightDp: Float = 24f
) : View(context) {

    var minValue: Int = 0
        set(value) {
            field = value
            if (currentValue < value) currentValue = value
        }

    var maxValue: Int = 100
        set(value) {
            field = value.coerceAtLeast(minValue + 1)
            if (currentValue > field) currentValue = field
        }

    var value: Int
        get() = currentValue
        set(v) = setValue(v, animate = false)

    var dimmed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            alpha = if (value) 0.45f else 1f
        }

    var onValueChanged: ((newValue: Int, fromUser: Boolean) -> Unit)? = null
    var onDragStateChanged: ((dragging: Boolean) -> Unit)? = null

    private var currentValue: Int = 0
    private var displayFraction: Float = 0f
    private var dragging: Boolean = false
    private var pressScale: Float = 0f
    private var glideAnimator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = activeColor }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = handleColor }

    private val trackRect = RectF()
    private val fillRect = RectF()
    private val handleRect = RectF()
    private val clipPath = Path()
    private val glideInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private var baseTrackH = context.dpF(trackHeightDp)
    private val handleW = context.dpF(3.2f)

    init {
        isClickable = true
        isFocusable = false
    }

    fun setTrackHeightDp(dpValue: Float) {
        val next = context.dpF(dpValue)
        if (abs(next - baseTrackH) < 0.5f) return
        baseTrackH = next
        if (width > 0 && height > 0) {
            rebuildGeometry(width, height)
            invalidate()
        }
    }

    fun applyColors(track: Int, active: Int, handle: Int) {
        if (trackColor == track && activeColor == active && handleColor == handle) return
        trackColor = track
        activeColor = active
        handleColor = handle
        trackPaint.color = track
        fillPaint.color = active
        handlePaint.color = handle
        invalidate()
    }

    fun setValue(newValue: Int, animate: Boolean) {
        val clamped = newValue.coerceIn(minValue, maxValue)
        val range = (maxValue - minValue).coerceAtLeast(1)
        val targetFrac = (clamped - minValue).toFloat() / range.toFloat()
        val changed = clamped != currentValue
        currentValue = clamped

        if (dragging) return

        glideAnimator?.cancel()
        if (animate && isAttachedToWindow && abs(targetFrac - displayFraction) > 0.005f) {
            glideAnimator = ValueAnimator.ofFloat(displayFraction, targetFrac).apply {
                duration = 130L
                interpolator = glideInterpolator
                addUpdateListener { anim ->
                    displayFraction = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            displayFraction = targetFrac
            invalidate()
        }
        if (changed) {
            onValueChanged?.invoke(clamped, false)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry(w, h)
    }

    private fun rebuildGeometry(w: Int, h: Int) {
        val extra = pressScale * context.dpF(2.2f)
        val th = (baseTrackH + extra).coerceAtMost(h.toFloat())
        val top = (h - th) * 0.5f
        val left = paddingLeft.toFloat()
        val right = (w - paddingRight).toFloat().coerceAtLeast(left + 1f)
        trackRect.set(left, top, right, top + th)
        clipPath.rewind()
        val r = th * 0.5f
        clipPath.addRoundRect(trackRect, r, r, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val th = trackRect.height()
        if (th <= 0f) return
        val r = th * 0.5f

        // 1. Track capsule (fast GPU rounded-rect shader)
        canvas.drawRoundRect(trackRect, r, r, trackPaint)

        // 2. True rounded capsule fill
        val fillW = trackRect.width() * displayFraction.coerceIn(0f, 1f)
        if (fillW > 0.5f) {
            val fillRight = trackRect.left + fillW
            if (fillW >= th) {
                // Zero-clipPath fast path for ~90% of the slider range
                fillRect.set(trackRect.left, trackRect.top, fillRight, trackRect.bottom)
                canvas.drawRoundRect(fillRect, r, r, fillPaint)
            } else {
                // Tiny low-end sliver: clip extended rounded cap cleanly to outer pill
                val saveCount = canvas.save()
                canvas.clipPath(clipPath)
                fillRect.set(trackRect.left - r, trackRect.top, fillRight, trackRect.bottom)
                canvas.drawRoundRect(fillRect, r, r, fillPaint)
                canvas.restoreToCount(saveCount)
            }

            // 3. Subtle centered vertical grip inside the rounded cap
            if (fillW >= th * 0.92f) {
                val barH = th * 0.42f
                val barTop = trackRect.centerY() - barH * 0.5f
                val barCenterX = fillRight - r * 0.72f
                val barLeft = barCenterX - handleW * 0.5f
                val barRight = barCenterX + handleW * 0.5f
                if (barLeft >= trackRect.left + 3f) {
                    handleRect.set(barLeft, barTop, barRight, barTop + barH)
                    val hr = handleW * 0.5f
                    canvas.drawRoundRect(handleRect, hr, hr, handlePaint)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val usableW = trackRect.width().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                glideAnimator?.cancel()
                dragging = true
                onDragStateChanged?.invoke(true)
                animatePress(1f)
                updateFromTouchX(event.x, usableW)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    updateFromTouchX(event.x, usableW)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    updateFromTouchX(event.x, usableW)
                    animatePress(0f)
                    onDragStateChanged?.invoke(false)
                    setValue(currentValue, animate = true)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    animatePress(0f)
                    onDragStateChanged?.invoke(false)
                    setValue(currentValue, animate = true)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouchX(x: Float, usableW: Float) {
        val frac = ((x - trackRect.left) / usableW).coerceIn(0f, 1f)
        displayFraction = frac
        val range = (maxValue - minValue).coerceAtLeast(1)
        val quantized = (minValue + (frac * range).roundToInt()).coerceIn(minValue, maxValue)
        if (quantized != currentValue) {
            currentValue = quantized
            onValueChanged?.invoke(quantized, true)
        }
        invalidate()
    }

    private fun animatePress(target: Float) {
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressScale, target).apply {
            duration = if (target > 0f) 85L else 115L
            interpolator = glideInterpolator
            addUpdateListener { anim ->
                pressScale = anim.animatedValue as Float
                rebuildGeometry(width, height)
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        glideAnimator?.cancel()
        pressAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}

/**
 * Slim Realme/OxygenOS Smart-Sidebar-style floating edge pill.
 * Zero-allocation appearance switching + edge-anchored pivot scaling + gesture exclusion.
 */
class EdgePillView(context: Context) : FrameLayout(context) {

    private val pill = View(context)
    private val pillDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
    }
    private val exclusionRect = Rect()
    private val exclusionList = mutableListOf(exclusionRect)

    private var isRightSide = true
    private var sizeMode = Prefs.HandleSize.STANDARD
    private var palette = ThemePalette.of(context)
    private var lastExclW = -1
    private var lastExclH = -1

    init {
        clipChildren = false
        clipToPadding = false
        pill.background = pillDrawable
        addView(pill)
        applyAppearance(isRightSide, sizeMode, palette, dragging = false)
    }

    fun applyAppearance(
        rightSide: Boolean,
        size: Prefs.HandleSize,
        newPalette: ThemePalette,
        dragging: Boolean
    ) {
        val geometryChanged = rightSide != isRightSide || size != sizeMode ||
            pill.layoutParams == null
        isRightSide = rightSide
        sizeMode = size
        palette = newPalette

        val baseWidthDp = when (size) {
            Prefs.HandleSize.COMPACT -> 4.0f
            Prefs.HandleSize.STANDARD -> 4.8f
            Prefs.HandleSize.LARGE -> 6.0f
        }
        val heightDp = when (size) {
            Prefs.HandleSize.COMPACT -> 66f
            Prefs.HandleSize.STANDARD -> 84f
            Prefs.HandleSize.LARGE -> 104f
        }
        val activeWidthDp = if (dragging) baseWidthDp + 2.2f else baseWidthDp
        val activeW = context.dp(activeWidthDp)
        val activeH = context.dp(heightDp)

        pillDrawable.cornerRadius = context.dpF(activeWidthDp)
        pillDrawable.setColor(if (dragging) palette.accent else palette.handleFill)
        pillDrawable.setStroke(
            context.dp(0.8f).coerceAtLeast(1),
            if (dragging) Color.TRANSPARENT else palette.handleStroke
        )
        pill.invalidate()

        val existing = pill.layoutParams as? LayoutParams
        if (geometryChanged || existing == null || existing.width != activeW || existing.height != activeH) {
            val lp = existing ?: LayoutParams(activeW, activeH)
            lp.width = activeW
            lp.height = activeH
            lp.gravity = (if (rightSide) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            lp.marginEnd = if (rightSide) context.dp(2.5f) else 0
            lp.marginStart = if (rightSide) 0 else context.dp(2.5f)
            pill.layoutParams = lp
        }
        updatePivot()
        updateGestureExclusion()
    }

    fun setPressedExpansion(expanded: Boolean) {
        updatePivot()
        animate()
            .scaleX(if (expanded) 1.22f else 1f)
            .setDuration(if (expanded) 85L else 115L)
            .start()
    }

    private fun updatePivot() {
        pivotX = if (isRightSide) width.toFloat() else 0f
        pivotY = height * 0.5f
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updatePivot()
        if (changed) updateGestureExclusion()
    }

    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && width > 0 && height > 0) {
            if (width != lastExclW || height != lastExclH) {
                lastExclW = width
                lastExclH = height
                exclusionRect.set(0, 0, width, height)
                systemGestureExclusionRects = exclusionList
            }
        }
    }

    fun getTouchWidthPx(): Int = context.dp(
        when (sizeMode) {
            Prefs.HandleSize.COMPACT -> 22f
            Prefs.HandleSize.STANDARD -> 26f
            Prefs.HandleSize.LARGE -> 30f
        }
    )

    fun getTouchHeightPx(): Int = context.dp(
        when (sizeMode) {
            Prefs.HandleSize.COMPACT -> 82f
            Prefs.HandleSize.STANDARD -> 100f
            Prefs.HandleSize.LARGE -> 120f
        }
    )
}

/**
 * Compact iPhone-style translucent floating assistive ball with system back-gesture exclusion.
 */
class AssistiveBallView(context: Context) : FrameLayout(context) {

    private val circle = FrameLayout(context)
    private val circleDrawable = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val icon = ImageView(context)
    private val exclusionRect = Rect()
    private val exclusionList = mutableListOf(exclusionRect)

    private var sizeMode = Prefs.HandleSize.STANDARD
    private var palette = ThemePalette.of(context)
    private var lastExclW = -1
    private var lastExclH = -1

    init {
        clipChildren = false
        clipToPadding = false
        circle.background = circleDrawable
        icon.setImageResource(R.drawable.ic_media)
        circle.addView(icon)
        addView(circle)
        applyAppearance(sizeMode, palette, dragging = false)
    }

    fun applyAppearance(size: Prefs.HandleSize, newPalette: ThemePalette, dragging: Boolean) {
        val sizeChanged = size != sizeMode || circle.layoutParams == null
        sizeMode = size
        palette = newPalette

        val ballDp = when (size) {
            Prefs.HandleSize.COMPACT -> 34f
            Prefs.HandleSize.STANDARD -> 40f
            Prefs.HandleSize.LARGE -> 46f
        }
        val iconDp = ballDp * 0.50f

        circleDrawable.setColor(if (dragging) palette.accent else palette.ballBg)
        circleDrawable.setStroke(
            context.dp(1f).coerceAtLeast(1),
            if (dragging) Color.TRANSPARENT else palette.ballStroke
        )
        circle.elevation = context.dpF(if (dragging) 7f else 3.5f)
        circle.invalidate()

        if (sizeChanged) {
            circle.layoutParams = LayoutParams(context.dp(ballDp), context.dp(ballDp)).apply {
                gravity = Gravity.CENTER
            }
            icon.layoutParams = LayoutParams(context.dp(iconDp), context.dp(iconDp)).apply {
                gravity = Gravity.CENTER
            }
        }
        icon.setColorFilter(if (dragging) Color.WHITE else palette.ballIcon)
        updateGestureExclusion()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) updateGestureExclusion()
    }

    private fun updateGestureExclusion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && width > 0 && height > 0) {
            if (width != lastExclW || height != lastExclH) {
                lastExclW = width
                lastExclH = height
                exclusionRect.set(0, 0, width, height)
                systemGestureExclusionRects = exclusionList
            }
        }
    }

    fun getTouchSizePx(): Int = context.dp(
        when (sizeMode) {
            Prefs.HandleSize.COMPACT -> 44f
            Prefs.HandleSize.STANDARD -> 50f
            Prefs.HandleSize.LARGE -> 56f
        }
    )
}

/**
 * Reusable, zero-jank native volume card (Call when active, Media, Ringtone, Notification, Alarm)
 * with rounded PillSliderView, async AudioService + receiver IPC, compact landscape layout,
 * and RenderNode-only animations.
 */
class VolumeCardView(
    context: Context,
    private val prefs: Prefs,
    private val controller: VolumeController,
    private var palette: ThemePalette,
    private var fromRight: Boolean,
    private val onRequestClose: () -> Unit,
    private val onRequestDndSettings: () -> Unit,
    private val onOpenAppSettings: () -> Unit,
    private val onOpenSystemSound: () -> Unit
) : FrameLayout(context) {

    private class StreamRow(
        val stream: Int,
        val container: LinearLayout,
        val icon: ImageView,
        val valueText: TextView,
        val slider: PillSliderView,
        val minVol: Int,
        val maxVol: Int,
        var isDragging: Boolean = false,
        var lastText: String = "",
        var lastIconRes: Int = 0,
        var lastIconColor: Int = 0
    )

    private val card = LinearLayout(context)
    private val headerRow: LinearLayout
    private val cardBgDrawable = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val modeWrapper: LinearLayout
    private val modeWrapperDrawable = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
    private val headerTitle: TextView
    private val dividerView: View
    private val soundBtn: ImageView
    private val settingsBtn: ImageView
    private val callRow: StreamRow
    private val rows = ArrayList<StreamRow>(5)
    private val rowsByStream = HashMap<Int, StreamRow>(5)
    private val modeButtons = HashMap<Int, LinearLayout>(3)
    private val modeButtonBgs = HashMap<Int, GradientDrawable>(3)
    private val modeIcons = HashMap<Int, ImageView>(3)
    private val modeLabels = HashMap<Int, TextView>(3)

    private val handler = Handler(Looper.getMainLooper())
    private val interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val receiverLock = Any()

    private var receiverRegistered = false
    private var receiverDesired = false
    private var isActive = false
    private var compactLayout = false
    private var animGen = 0
    private var currentRingerMode = AudioManager.RINGER_MODE_NORMAL
    private var lastAppliedMode = Int.MIN_VALUE
    private var lastInteractionMs = 0L
    private var lastVolumeBroadcastMs = 0L
    private var syncPending = false

    private val autoDismissChecker = object : Runnable {
        override fun run() {
            if (!isActive) return
            if (anyRowDragging()) {
                handler.postDelayed(this, AUTO_DISMISS_MS)
                return
            }
            val elapsed = SystemClock.uptimeMillis() - lastInteractionMs
            val remaining = AUTO_DISMISS_MS - elapsed
            if (remaining <= 0L) {
                onRequestClose()
            } else {
                handler.postDelayed(this, remaining)
            }
        }
    }

    private val debouncedSyncRunnable = Runnable {
        syncPending = false
        if (!isActive || controller.isRingerTransitioning()) return@Runnable
        controller.readSnapshotAsync { snap ->
            if (isActive && !controller.isRingerTransitioning()) {
                applySnapshot(snap, animateSliders = true)
            }
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!isActive || isInitialStickyBroadcast) return
            val now = SystemClock.uptimeMillis()
            if (now - lastVolumeBroadcastMs < 40L && syncPending) return
            lastVolumeBroadcastMs = now
            if (!syncPending) {
                syncPending = true
                handler.postDelayed(debouncedSyncRunnable, SYNC_DEBOUNCE_MS)
            }
        }
    }

    init {
        card.orientation = LinearLayout.VERTICAL
        card.background = cardBgDrawable
        card.elevation = context.dpF(6f)
        // Consume taps inside the card so QuickVolumeActivity's backdrop listener doesn't dismiss it
        card.isClickable = true
        card.isFocusable = false
        card.setPadding(context.dp(15f), context.dp(13f), context.dp(15f), context.dp(13f))

        headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(2f), 0, 0, context.dp(8f))
        }
        headerTitle = TextView(context).apply {
            text = "Volume"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        soundBtn = makeHeaderIcon(R.drawable.ic_tune, "Sound settings") {
            Haptics.perform(context, prefs, Haptics.Kind.TICK)
            onOpenSystemSound()
        }
        settingsBtn = makeHeaderIcon(R.drawable.ic_settings, "Edge Volume settings") {
            Haptics.perform(context, prefs, Haptics.Kind.TICK)
            onOpenAppSettings()
        }
        headerRow.addView(headerTitle)
        headerRow.addView(soundBtn)
        headerRow.addView(settingsBtn)
        card.addView(headerRow)

        callRow = addStreamRow(AudioManager.STREAM_VOICE_CALL, "Call", R.drawable.ic_call)
        callRow.container.visibility = View.GONE
        addStreamRow(AudioManager.STREAM_MUSIC, "Media", R.drawable.ic_media)
        addStreamRow(AudioManager.STREAM_RING, "Ringtone", R.drawable.ic_ring)
        addStreamRow(AudioManager.STREAM_NOTIFICATION, "Notification", R.drawable.ic_notification)
        addStreamRow(AudioManager.STREAM_ALARM, "Alarm", R.drawable.ic_alarm)

        dividerView = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dp(0.8f).coerceAtLeast(1)
            ).apply {
                topMargin = context.dp(4f)
                bottomMargin = context.dp(10f)
            }
        }
        card.addView(dividerView)

        modeWrapper = buildModeRow()
        card.addView(modeWrapper)

        addView(
            card,
            LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        applyTheme(palette)
    }

    fun preferredWidthPx(): Int {
        val screenW = context.resources.displayMetrics.widthPixels
        return context.dp(278f).coerceAtMost((screenW * 0.86f).roundToInt())
    }

    fun setCompactMode(compact: Boolean) {
        if (compactLayout == compact) return
        compactLayout = compact
        val padH = context.dp(if (compact) 13f else 15f)
        val padV = context.dp(if (compact) 10f else 13f)
        card.setPadding(padH, padV, padH, padV)
        headerRow.setPadding(context.dp(2f), 0, 0, context.dp(if (compact) 4f else 8f))

        val rowMargin = context.dp(if (compact) 4f else 8f)
        val sliderH = context.dp(if (compact) 26f else 34f)
        val trackDp = if (compact) 19f else 24f
        rows.forEach { row ->
            (row.container.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = rowMargin
            row.slider.setTrackHeightDp(trackDp)
            row.slider.layoutParams.height = sliderH
        }
        (dividerView.layoutParams as? LinearLayout.LayoutParams)?.apply {
            topMargin = context.dp(if (compact) 2f else 4f)
            bottomMargin = context.dp(if (compact) 6f else 10f)
        }
        modeWrapper.layoutParams.height = context.dp(if (compact) 34f else 40f)
        card.requestLayout()
    }

    fun applyTheme(newPalette: ThemePalette) {
        palette = newPalette
        cardBgDrawable.cornerRadius = context.dpF(24f)
        cardBgDrawable.setColor(palette.panelBg)
        cardBgDrawable.setStroke(context.dp(1f).coerceAtLeast(1), palette.panelBorder)

        modeWrapperDrawable.cornerRadius = context.dpF(14f)
        modeWrapperDrawable.setColor(palette.segmentBg)

        modeButtonBgs.values.forEach { bg ->
            bg.cornerRadius = context.dpF(11f)
            bg.setColor(palette.segmentSelectedBg)
        }

        headerTitle.setTextColor(palette.textPrimary)
        soundBtn.setColorFilter(palette.textSecondary)
        settingsBtn.setColorFilter(palette.textSecondary)
        dividerView.setBackgroundColor(palette.divider)

        val handleColor = Color.argb(225, 255, 255, 255)
        rows.forEach { row ->
            (row.container.getChildAt(0) as? LinearLayout)?.let { topRow ->
                (topRow.getChildAt(1) as? TextView)?.setTextColor(palette.textSecondary)
            }
            row.valueText.setTextColor(palette.textSecondary)
            row.slider.applyColors(palette.trackBg, palette.accent, handleColor)
            row.lastIconRes = 0
            row.lastIconColor = 0
            updateRowVisuals(row, row.slider.value, currentRingerMode)
        }
        lastAppliedMode = Int.MIN_VALUE
        updateModeButtons(currentRingerMode)
    }

    /**
     * Populates fresh pre-fetched snapshot BEFORE Frame 1 is rendered, so sliders
     * never show stale values or jump after opening. Zero UI-thread Binder IPC.
     */
    fun onPrepareShowWithSnapshot(
        rightSide: Boolean,
        newPalette: ThemePalette,
        snapshot: VolumeController.AudioSnapshot
    ) {
        fromRight = rightSide
        isActive = true
        if (newPalette != palette) {
            applyTheme(newPalette)
        }
        controller.resetSessionHints()
        applySnapshot(snapshot, animateSliders = false)
        registerReceiverAsync()
        markInteraction(scheduleTimer = true)
    }

    /**
     * Convenience entry point used by QuickVolumeActivity when opening standalone.
     */
    fun onPrepareShow(rightSide: Boolean, newPalette: ThemePalette) {
        fromRight = rightSide
        isActive = true
        if (newPalette != palette) {
            applyTheme(newPalette)
        }
        controller.resetSessionHints()
        registerReceiverAsync()
        markInteraction(scheduleTimer = true)
        controller.readSnapshotAsync { snap ->
            if (isActive) applySnapshot(snap, animateSliders = false)
        }
    }

    fun onAfterHide() {
        isActive = false
        syncPending = false
        handler.removeCallbacksAndMessages(null)
        card.animate().cancel()
        unregisterReceiverAsync()
    }

    private fun anyRowDragging(): Boolean {
        for (i in 0 until rows.size) {
            if (rows[i].isDragging) return true
        }
        return false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_OUTSIDE) {
            if (isActive) onRequestClose()
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_UP) {
            markInteraction(scheduleTimer = false)
        } else {
            lastInteractionMs = SystemClock.uptimeMillis()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_OUTSIDE) {
            if (isActive) onRequestClose()
            return true
        }
        return super.onTouchEvent(event)
    }

    private fun makeHeaderIcon(resId: Int, desc: String, onClick: () -> Unit): ImageView {
        val ripple = TypedValue()
        val hasRipple = context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless,
            ripple,
            true
        )
        return ImageView(context).apply {
            setImageResource(resId)
            contentDescription = desc
            val pad = context.dp(6f)
            setPadding(pad, pad, pad, pad)
            if (hasRipple) setBackgroundResource(ripple.resourceId)
            layoutParams = LinearLayout.LayoutParams(context.dp(32f), context.dp(32f)).apply {
                marginStart = context.dp(4f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun addStreamRow(stream: Int, label: String, iconRes: Int): StreamRow {
        val min = controller.getMinVolume(stream)
        val max = controller.getMaxVolume(stream)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = context.dp(8f)
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, context.dp(2f), context.dp(1f))
        }

        val isInteractiveIcon = stream == AudioManager.STREAM_MUSIC || stream == AudioManager.STREAM_RING
        val iconPad = context.dp(if (isInteractiveIcon) 4f else 2f)
        val iconSize = context.dp(if (isInteractiveIcon) 25f else 21f)
        val iconView = ImageView(context).apply {
            setImageResource(iconRes)
            setPadding(iconPad, iconPad, iconPad, iconPad)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = context.dp(5f)
            }
        }

        val labelView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        // Fixed minWidth + tabular digits prevents ANY parent relayout while dragging
        val valueView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
            minWidth = context.dp(52f)
            maxLines = 1
        }

        topRow.addView(iconView)
        topRow.addView(labelView)
        topRow.addView(valueView)

        val slider = PillSliderView(
            context = context,
            trackColor = palette.trackBg,
            activeColor = palette.accent,
            handleColor = Color.argb(225, 255, 255, 255),
            trackHeightDp = 24f
        ).apply {
            minValue = min
            maxValue = max
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dp(34f)
            )
        }

        val row = StreamRow(stream, container, iconView, valueView, slider, min, max)

        if (stream == AudioManager.STREAM_MUSIC) {
            iconView.setOnClickListener {
                Haptics.perform(context, prefs, Haptics.Kind.CLICK)
                val target = controller.toggleMediaMute(row.slider.value) { doneStream, actual, _ ->
                    if (isActive && !row.isDragging && !controller.hasPendingChange(doneStream)) {
                        syncStreamRow(doneStream, actual, animate = true)
                    }
                }
                syncStreamRow(stream, target, animate = true)
                markInteraction(scheduleTimer = false)
            }
        } else if (stream == AudioManager.STREAM_RING) {
            iconView.setOnClickListener {
                val nextMode = when (currentRingerMode) {
                    AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
                    AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                applyRingerModeSelection(nextMode)
            }
        }

        slider.onDragStateChanged = { dragging ->
            row.isDragging = dragging
            markInteraction(scheduleTimer = false)
            if (!dragging && !controller.hasPendingChange(stream)) {
                controller.readSnapshotAsync { snap ->
                    if (isActive && !row.isDragging && !controller.hasPendingChange(stream)) {
                        applySnapshot(snap, animateSliders = true)
                    }
                }
            }
        }

        slider.onValueChanged = { newVol, fromUser ->
            if (fromUser) {
                val effectiveMode = if (stream == AudioManager.STREAM_RING && newVol > 0) {
                    AudioManager.RINGER_MODE_NORMAL
                } else {
                    currentRingerMode
                }
                if (effectiveMode != currentRingerMode) {
                    currentRingerMode = effectiveMode
                    updateModeButtons(effectiveMode)
                }
                updateRowVisuals(row, newVol, effectiveMode)
                if (newVol == min || newVol == max) {
                    Haptics.perform(context, prefs, Haptics.Kind.TICK)
                }
                controller.setVolumeAsync(stream, newVol) { doneStream, actual, ok ->
                    if (!isActive) return@setVolumeAsync
                    val doneRow = rowsByStream[doneStream] ?: return@setVolumeAsync
                    if (!doneRow.isDragging && !controller.hasPendingChange(doneStream)) {
                        syncStreamRow(doneStream, actual, animate = true)
                    }
                    if (!ok && doneStream == AudioManager.STREAM_RING && !controller.hasDndAccess()) {
                        onRequestDndSettings()
                    } else if (doneStream == AudioManager.STREAM_RING ||
                        doneStream == AudioManager.STREAM_NOTIFICATION
                    ) {
                        controller.readSnapshotAsync { snap ->
                            if (isActive) applySnapshot(snap, animateSliders = false)
                        }
                    }
                }
            }
        }

        container.addView(topRow)
        container.addView(slider)
        card.addView(container)
        rows.add(row)
        rowsByStream[stream] = row
        return row
    }

    private fun applyRingerModeSelection(mode: Int) {
        markInteraction(scheduleTimer = false)
        Haptics.perform(context, prefs, Haptics.Kind.CLICK)
        currentRingerMode = mode
        updateModeButtons(mode)
        rowsByStream[AudioManager.STREAM_RING]?.let { r ->
            updateRowVisuals(r, r.slider.value, mode)
        }
        rowsByStream[AudioManager.STREAM_NOTIFICATION]?.let { r ->
            updateRowVisuals(r, r.slider.value, mode)
        }
        controller.setRingerModeAsync(mode) { result, snap ->
            if (!isActive) return@setRingerModeAsync
            when (result) {
                VolumeController.RingerResult.NEEDS_DND_ACCESS -> onRequestDndSettings()
                VolumeController.RingerResult.OK,
                VolumeController.RingerResult.FAILED -> {
                    if (snap != null) applySnapshot(snap, animateSliders = true)
                }
            }
        }
    }

    private fun buildModeRow(): LinearLayout {
        val wrapper = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = modeWrapperDrawable
            val p = context.dp(3f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.dp(40f)
            )
        }

        val items = listOf(
            Triple(AudioManager.RINGER_MODE_NORMAL, "Ring", R.drawable.ic_ring),
            Triple(AudioManager.RINGER_MODE_VIBRATE, "Vibrate", R.drawable.ic_vibrate),
            Triple(AudioManager.RINGER_MODE_SILENT, "Silent", R.drawable.ic_silent)
        )

        items.forEach { (mode, labelText, iconRes) ->
            // Dedicated GradientDrawable per button prevents shared-drawable callback corruption
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = context.dpF(11f)
                setColor(palette.segmentSelectedBg)
            }
            val btn = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f
                )
                setOnClickListener { applyRingerModeSelection(mode) }
            }
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(context.dp(15f), context.dp(15f)).apply {
                    marginEnd = context.dp(4f)
                }
            }
            val tv = TextView(context).apply {
                text = labelText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            btn.addView(icon)
            btn.addView(tv)
            wrapper.addView(btn)
            modeButtons[mode] = btn
            modeButtonBgs[mode] = bg
            modeIcons[mode] = icon
            modeLabels[mode] = tv
        }
        return wrapper
    }

    private fun applySnapshot(snap: VolumeController.AudioSnapshot, animateSliders: Boolean) {
        currentRingerMode = snap.ringerMode
        val callVis = if (snap.inCall) View.VISIBLE else View.GONE
        if (callRow.container.visibility != callVis) {
            callRow.container.visibility = callVis
        }
        for (i in 0 until rows.size) {
            val row = rows[i]
            val vol = snap.volumes[row.stream] ?: continue
            if (!row.isDragging && !controller.hasPendingChange(row.stream)) {
                row.slider.setValue(vol, animate = animateSliders)
                updateRowVisuals(row, vol, snap.ringerMode)
            }
        }
        updateModeButtons(snap.ringerMode)
    }

    private fun syncStreamRow(stream: Int, vol: Int, animate: Boolean) {
        val row = rowsByStream[stream] ?: return
        row.slider.setValue(vol, animate = animate)
        updateRowVisuals(row, vol, currentRingerMode)
    }

    private fun updateRowVisuals(row: StreamRow, vol: Int, ringerMode: Int) {
        val mutedByMode = (row.stream == AudioManager.STREAM_RING ||
            row.stream == AudioManager.STREAM_NOTIFICATION) &&
            ringerMode != AudioManager.RINGER_MODE_NORMAL

        val text = when {
            row.stream == AudioManager.STREAM_RING &&
                ringerMode == AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
            row.stream == AudioManager.STREAM_RING &&
                ringerMode == AudioManager.RINGER_MODE_SILENT -> "Silent"
            row.stream == AudioManager.STREAM_NOTIFICATION && mutedByMode -> "Muted"
            else -> {
                val range = (row.maxVol - row.minVol).coerceAtLeast(1)
                val pct = (((vol - row.minVol).toFloat() / range) * 100f)
                    .roundToInt()
                    .coerceIn(0, 100)
                "$pct%"
            }
        }
        if (row.lastText != text) {
            row.lastText = text
            row.valueText.text = text
        }
        row.slider.dimmed = mutedByMode

        val iconRes: Int
        val iconColor: Int
        when (row.stream) {
            AudioManager.STREAM_MUSIC -> {
                iconRes = if (vol <= row.minVol) R.drawable.ic_media_mute else R.drawable.ic_media
                iconColor = if (vol <= row.minVol) palette.textSecondary else palette.accent
            }
            AudioManager.STREAM_RING -> {
                iconRes = when (ringerMode) {
                    AudioManager.RINGER_MODE_VIBRATE -> R.drawable.ic_vibrate
                    AudioManager.RINGER_MODE_SILENT -> R.drawable.ic_silent
                    else -> if (vol == 0) R.drawable.ic_silent else R.drawable.ic_ring
                }
                iconColor = if (ringerMode == AudioManager.RINGER_MODE_NORMAL && vol > 0) {
                    palette.accent
                } else {
                    palette.textSecondary
                }
            }
            AudioManager.STREAM_NOTIFICATION -> {
                iconRes = R.drawable.ic_notification
                iconColor = if (!mutedByMode && vol > row.minVol) palette.accent else palette.textSecondary
            }
            AudioManager.STREAM_ALARM -> {
                iconRes = R.drawable.ic_alarm
                iconColor = if (vol > row.minVol) palette.accent else palette.textSecondary
            }
            else -> {
                iconRes = R.drawable.ic_call
                iconColor = if (vol > row.minVol) palette.accent else palette.textSecondary
            }
        }
        if (row.lastIconRes != iconRes) {
            row.lastIconRes = iconRes
            row.icon.setImageResource(iconRes)
        }
        if (row.lastIconColor != iconColor) {
            row.lastIconColor = iconColor
            row.icon.setColorFilter(iconColor)
        }
    }

    private fun updateModeButtons(activeMode: Int) {
        if (activeMode == lastAppliedMode) return
        lastAppliedMode = activeMode
        modeButtons.forEach { (mode, btn) ->
            val selected = mode == activeMode
            btn.background = if (selected) modeButtonBgs[mode] else null
            btn.elevation = if (selected && !palette.isDark) context.dpF(1.5f) else 0f
            val fg = if (selected) palette.accent else palette.textSecondary
            modeIcons[mode]?.setColorFilter(fg)
            modeLabels[mode]?.setTextColor(if (selected) palette.textPrimary else palette.textSecondary)
        }
    }

    /**
     * Pure RenderNode slide + fade animation (zero offscreen FBO allocation,
     * zero rounded-outline shadow re-tessellation).
     */
    fun animateIn(onEnd: (() -> Unit)? = null) {
        val gen = ++animGen
        card.animate().cancel()
        val offset = context.dpF(if (fromRight) 18f else -18f)
        card.alpha = 0f
        card.translationX = offset
        card.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(155L)
            .setInterpolator(interpolator)
            .withEndAction {
                if (animGen == gen) onEnd?.invoke()
            }
            .start()
    }

    fun animateOut(onEnd: () -> Unit) {
        val gen = ++animGen
        handler.removeCallbacks(autoDismissChecker)
        card.animate().cancel()
        val offset = context.dpF(if (fromRight) 14f else -14f)
        card.animate()
            .alpha(0f)
            .translationX(offset)
            .setDuration(110L)
            .setInterpolator(interpolator)
            .withEndAction {
                if (animGen == gen) {
                    onAfterHide()
                    onEnd()
                }
            }
            .start()
    }

    private fun markInteraction(scheduleTimer: Boolean) {
        lastInteractionMs = SystemClock.uptimeMillis()
        if (scheduleTimer) {
            handler.removeCallbacks(autoDismissChecker)
            handler.postDelayed(autoDismissChecker, AUTO_DISMISS_MS)
        }
    }

    private fun registerReceiverAsync() {
        synchronized(receiverLock) {
            receiverDesired = true
            if (receiverRegistered) return
        }
        val appCtx = context.applicationContext
        controller.runAsync {
            synchronized(receiverLock) {
                if (!receiverDesired || receiverRegistered) return@runAsync
                val filter = IntentFilter().apply {
                    addAction(ACTION_VOLUME_CHANGED)
                    addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
                    addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        appCtx.registerReceiver(volumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                    } else {
                        appCtx.registerReceiver(volumeReceiver, filter)
                    }
                    receiverRegistered = true
                } catch (_: Throwable) {
                    // Safe fallback
                }
            }
        }
    }

    private fun unregisterReceiverAsync() {
        synchronized(receiverLock) {
            receiverDesired = false
            if (!receiverRegistered) return
        }
        val appCtx = context.applicationContext
        controller.runAsync {
            synchronized(receiverLock) {
                if (receiverDesired || !receiverRegistered) return@runAsync
                try {
                    appCtx.unregisterReceiver(volumeReceiver)
                } catch (_: Throwable) {
                    // Already unregistered
                }
                receiverRegistered = false
            }
        }
    }

    fun destroy() {
        onAfterHide()
    }

    override fun onDetachedFromWindow() {
        onAfterHide()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val AUTO_DISMISS_MS = 3800L
        private const val SYNC_DEBOUNCE_MS = 80L
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    }
}
