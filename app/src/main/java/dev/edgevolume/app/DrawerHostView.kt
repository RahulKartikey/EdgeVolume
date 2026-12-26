package dev.edgevolume.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Pure native GPU-accelerated left navigation drawer (zero AndroidX DrawerLayout bloat).
 * Opens via the 2-line menu button OR an in-screen left-to-right swipe (inset-safe for
 * Android 10-16 system back gesture navigation).
 */
class DrawerHostView(
    context: Context,
    private val palette: ThemePalette,
    contentView: View,
    drawerContent: View
) : FrameLayout(context) {

    private val drawerWidthPx = minOf(
        (resources.displayMetrics.widthPixels * 0.78f).toInt(),
        context.dp(296f)
    )
    private val scrim = View(context).apply {
        setBackgroundColor(Color.argb(if (palette.isDark) 168 else 110, 0, 0, 0))
        alpha = 0f
        visibility = View.GONE
        isClickable = true
        setOnClickListener { close() }
    }
    private val drawerContainer = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val r = context.dpF(22f)
            cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            setColor(palette.panelBg)
            setStroke(context.dp(1f).coerceAtLeast(1), palette.panelBorder)
        }
        elevation = context.dpF(18f)
        translationX = -drawerWidthPx.toFloat()
        visibility = View.GONE
        isClickable = true
        addView(
            drawerContent,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    private val interpolator = PathInterpolator(0.2f, 0.95f, 0.25f, 1f)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var isOpen = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var startTransX = 0f

    init {
        addView(
            contentView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addView(
            scrim,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addView(
            drawerContainer,
            LayoutParams(drawerWidthPx, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.START
            }
        )
    }

    fun isDrawerOpen(): Boolean = isOpen

    fun applyDrawerInsets(left: Int, top: Int, bottom: Int) {
        drawerContainer.setPadding(left, top, 0, bottom)
    }

    fun open() {
        isOpen = true
        scrim.animate().cancel()
        drawerContainer.animate().cancel()
        scrim.visibility = View.VISIBLE
        drawerContainer.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(220L).setInterpolator(interpolator).start()
        drawerContainer.animate()
            .translationX(0f)
            .setDuration(240L)
            .setInterpolator(interpolator)
            .setListener(null)
            .start()
    }

    fun close() {
        isOpen = false
        scrim.animate().cancel()
        drawerContainer.animate().cancel()
        scrim.animate().alpha(0f).setDuration(180L).setInterpolator(interpolator).start()
        drawerContainer.animate()
            .translationX(-drawerWidthPx.toFloat())
            .setDuration(200L)
            .setInterpolator(interpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!isOpen) {
                        scrim.visibility = View.GONE
                        drawerContainer.visibility = View.GONE
                    }
                }
            })
            .start()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
                startTransX = if (isOpen) 0f else -drawerWidthPx.toFloat()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop * 1.4f && abs(dx) > abs(dy) * 1.6f) {
                    // Open via swipe starting within left 42% (beyond system back edge!)
                    val canOpenSwipe = !isOpen && dx > 0f &&
                        downX >= context.dpF(20f) && downX <= width * 0.45f
                    val canCloseSwipe = isOpen && dx < 0f
                    if (canOpenSwipe || canCloseSwipe) {
                        dragging = true
                        scrim.visibility = View.VISIBLE
                        drawerContainer.visibility = View.VISIBLE
                        return true
                    }
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val next = (startTransX + dx).coerceIn(-drawerWidthPx.toFloat(), 0f)
                drawerContainer.translationX = next
                scrim.alpha = 1f + next / drawerWidthPx.toFloat()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                val openFraction = 1f + drawerContainer.translationX / drawerWidthPx.toFloat()
                if (openFraction > 0.35f) open() else close()
                return true
            }
        }
        return true
    }
}
