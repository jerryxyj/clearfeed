package io.github.clearfeed.overlay

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.service.VerdictMemoryCache
import kotlin.math.abs
import kotlin.math.roundToInt

class OverlayController(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private class AnchoredChildEntry(
        val view: View,
        val innerContent: View?,
        val styleSignature: String,
        val effectiveMode: AnchoredOverlayMode,
        var rawLeft: Int,
        var rawTop: Int,
        var rawRight: Int,
        var rawBottom: Int,
        var width: Int,
        var height: Int
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var anchoredHostView: FrameLayout? = null
    private var cachedHostOffsetX: Int = 0
    private var cachedHostOffsetY: Int = 0
    private var hostOffsetValid: Boolean = false
    private val reusableClipRect = Rect()
    private var lastClipTop: Int = -1
    private var lastClipBottom: Int = -1
    private var lastClipRight: Int = -1
    private val anchoredChildrenByKey = LinkedHashMap<String, AnchoredChildEntry>()
    private var topCapsuleView: View? = null
    private var factCheckCardView: View? = null

    private var activeVelocityPxPerMs: Float = 0f
    private var currentLeadY: Float = 0f
    private var extrapolatedShiftY: Float = 0f
    private var dynamicLeadMs: Float = DEFAULT_PIPELINE_LEAD_MS
    private var lastVelocitySampleNanos: Long = 0L
    private var lastDirectDeltaNanos: Long = 0L
    private var lastFrameNanos: Long = 0L
    private var anchorUpdatedSinceLastFrame: Boolean = false
    private var lastScreenHeight: Int = 0
    private var choreographerPosted: Boolean = false

    private val dismissCapsuleRunnable = Runnable { fadeOutAndRemoveTopCapsule() }
    private val dismissFactCheckRunnable = Runnable { fadeOutAndRemoveFactCheckCard() }

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        choreographerPosted = false
        val host = anchoredHostView
        if (host == null || host.visibility != View.VISIBLE || anchoredChildrenByKey.isEmpty()) {
            stopChoreographer()
            return@FrameCallback
        }
        val nowNanos = if (frameTimeNanos > 0L) frameTimeNanos else System.nanoTime()
        val dtMs = if (lastFrameNanos > 0L) ((nowNanos - lastFrameNanos) / 1_000_000f).coerceIn(1f, 20f) else 8.33f
        lastFrameNanos = nowNanos

        val ageNs = (System.nanoTime() - lastVelocitySampleNanos).coerceAtLeast(0L)
        val keepRunning = if (ageNs <= MOTION_ACTIVE_WINDOW_NS && abs(activeVelocityPxPerMs) >= 0.08f) {
            val targetLead = (activeVelocityPxPerMs * dynamicLeadMs).coerceIn(-MAX_LEAD_PX, MAX_LEAD_PX)
            currentLeadY = currentLeadY * 0.35f + targetLead * 0.65f
            if (anchorUpdatedSinceLastFrame) {
                anchorUpdatedSinceLastFrame = false
            } else {
                extrapolatedShiftY = (extrapolatedShiftY + activeVelocityPxPerMs * dtMs)
                    .coerceIn(-MAX_EXTRAPOLATED_PX, MAX_EXTRAPOLATED_PX)
            }
            true
        } else {
            anchorUpdatedSinceLastFrame = false
            currentLeadY *= 0.45f
            if (abs(currentLeadY) < 0.6f) currentLeadY = 0f
            extrapolatedShiftY *= 0.45f
            if (abs(extrapolatedShiftY) < 0.6f) extrapolatedShiftY = 0f
            currentLeadY != 0f || extrapolatedShiftY != 0f
        }

        val screenH = lastScreenHeight.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        val safeTop = dp(52)
        val safeBottom = (screenH - dp(52)).coerceAtLeast(safeTop + dp(60))
        updateHostClipAndOffsets(host, safeTop, safeBottom)
        val transientY = currentLeadY + extrapolatedShiftY
        for (entry in anchoredChildrenByKey.values) {
            applyEntryTransform(entry, safeTop, safeBottom, transientY)
        }

        if (keepRunning) {
            scheduleNextFrame()
        } else {
            lastFrameNanos = 0L
        }
    }

    private fun isScreenLockedOrOff(): Boolean {
        val interactive = powerManager?.isInteractive ?: true
        val locked = (keyguardManager?.isKeyguardLocked == true) || (keyguardManager?.isDeviceLocked == true)
        return !interactive || locked
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun showTopCapsule(
        verdict: FilterVerdict,
        post: ExtractedPost?,
        settings: AppSettings,
        onFactCheckClick: ((ExtractedPost) -> Unit)? = null
    ) {
        if (!settings.enableTopCapsule) return
        if (!verdict.category.isFlagged || verdict.confidence < settings.confidenceThreshold) return

        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            removeViewSafely(topCapsuleView)
            topCapsuleView = null
            mainHandler.removeCallbacks(dismissCapsuleRunnable)

            val showAction = verdict.category == FilterCategory.SUSPECTED_MISINFO &&
                settings.enableFactCheckButton &&
                post != null &&
                onFactCheckClick != null

            val accentColor = verdict.category.accentColorHex.toInt()
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(24).toFloat()
                    setColor(0xEB151820.toInt())
                    setStroke(dp(1), applyAlpha(accentColor, 0xAA))
                }
                elevation = dp(8).toFloat()
                alpha = 0f
                translationY = -dp(16).toFloat()
            }

            val dotView = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                    marginEnd = dp(8)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentColor)
                }
            }
            container.addView(dotView)

            val isZh = settings.appLanguage.isChinese()
            val confidencePct = (verdict.confidence * 100).roundToInt()
            val labelText = TextView(context).apply {
                text = "${verdict.category.localizedLabel(isZh)} $confidencePct% · ${verdict.reason}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(240)
            }
            container.addView(labelText)

            if (showAction) {
                val checkBtn = TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(10)
                    }
                    text = if (isZh) "🔍 核查" else "🔍 Verify"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(12).toFloat()
                        setColor(0xFF2B6CB0.toInt())
                    }
                    setOnClickListener {
                        fadeOutAndRemoveTopCapsule()
                        onFactCheckClick?.invoke(post!!)
                    }
                }
                container.addView(checkBtn)
            }

            val flags = if (showAction) {
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else {
                // 100% pass-through when there is no action button
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = getStatusBarHeight() + dp(10)
            }

            runCatching {
                windowManager.addView(container, params)
                topCapsuleView = container
                container.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(200L)
                    .start()
                mainHandler.postDelayed(dismissCapsuleRunnable, settings.topCapsuleDurationMs)
            }
        }
    }

    fun showAnchoredOverlays(
        items: List<Pair<ExtractedPost, FilterVerdict>>,
        settings: AppSettings,
        screenHeight: Int,
        animateNew: Boolean = true,
        snapToExact: Boolean = false
    ) {
        if (settings.anchoredOverlayMode == AnchoredOverlayMode.OFF) {
            clearAnchoredOverlays()
            return
        }

        val flagged = items.filter { (_, verdict) ->
            verdict.category.isFlagged && verdict.confidence >= settings.confidenceThreshold
        }

        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            val isZh = settings.appLanguage.isChinese()
            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))
            lastScreenHeight = screenHeight

            data class DesiredOverlay(
                val key: String,
                val post: ExtractedPost,
                val verdict: FilterVerdict,
                val effectiveMode: AnchoredOverlayMode,
                val isStealthMask: Boolean,
                val styleSignature: String,
                val targetWidth: Int,
                val targetHeight: Int
            )

            val desiredList = ArrayList<DesiredOverlay>(flagged.size)
            val keyCounts = HashMap<String, Int>()
            val desiredKeys = HashSet<String>()

            for ((post, verdict) in flagged) {
                val raw = post.rawBounds
                val visibleSlice = raw.clampVertical(safeTop, safeBottom)
                if (visibleSlice.height < dp(36) || raw.width < dp(80)) continue

                val isStealthMask = settings.anchoredOverlayMode == AnchoredOverlayMode.STEALTH &&
                    verdict.category != FilterCategory.SUSPECTED_MISINFO
                val effectiveMode = when (settings.anchoredOverlayMode) {
                    AnchoredOverlayMode.STEALTH -> {
                        if (verdict.category == FilterCategory.SUSPECTED_MISINFO) {
                            AnchoredOverlayMode.BADGE
                        } else {
                            AnchoredOverlayMode.MASK
                        }
                    }
                    else -> settings.anchoredOverlayMode
                }

                val (targetWidth, targetHeight) = when (effectiveMode) {
                    AnchoredOverlayMode.BADGE -> {
                        val badgeHeight = dp(26)
                        val estimatedWidth = dp(148).coerceAtMost(raw.width - dp(12)).coerceAtLeast(dp(96))
                        estimatedWidth to badgeHeight
                    }

                    AnchoredOverlayMode.MASK -> {
                        val maskWidth = (raw.width - dp(12)).coerceAtLeast(dp(80))
                        val maskHeight = (raw.height - dp(8)).coerceAtLeast(dp(36))
                        maskWidth to maskHeight
                    }

                    AnchoredOverlayMode.STEALTH, AnchoredOverlayMode.OFF -> continue
                }

                val baseKey = VerdictMemoryCache.stableOverlayKey(post)
                val count = (keyCounts[baseKey] ?: 0) + 1
                keyCounts[baseKey] = count
                val key = if (count == 1) baseKey else "$baseKey#$count"
                desiredKeys.add(key)

                val styleSignature = "${effectiveMode.name}|$isStealthMask|$isZh|${verdict.category.name}|${verdict.reason.take(24)}"
                desiredList.add(
                    DesiredOverlay(
                        key = key,
                        post = post,
                        verdict = verdict,
                        effectiveMode = effectiveMode,
                        isStealthMask = isStealthMask,
                        styleSignature = styleSignature,
                        targetWidth = targetWidth,
                        targetHeight = targetHeight
                    )
                )
            }

            if (desiredList.isEmpty()) {
                stopChoreographer()
                val host = anchoredHostView
                if (host != null && anchoredChildrenByKey.isNotEmpty()) {
                    for (entry in anchoredChildrenByKey.values) {
                        entry.view.animate().cancel()
                        host.removeView(entry.view)
                    }
                    anchoredChildrenByKey.clear()
                }
                host?.visibility = View.INVISIBLE
                return@runOnMain
            }

            val host = ensureAnchoredHostView() ?: return@runOnMain
            host.visibility = View.VISIBLE
            updateHostClipAndOffsets(host, safeTop, safeBottom)

            val nowNanos = System.nanoTime()
            val directScrollActive = !snapToExact &&
                lastDirectDeltaNanos > 0L &&
                (nowNanos - lastDirectDeltaNanos) <= DIRECT_SCROLL_AUTHORITATIVE_NS

            if (!directScrollActive) {
                extrapolatedShiftY = 0f
                anchorUpdatedSinceLastFrame = true
                if (animateNew && (nowNanos - lastVelocitySampleNanos) > MOTION_ACTIVE_WINDOW_NS) {
                    currentLeadY = 0f
                }
            }
            val transientY = currentLeadY + extrapolatedShiftY

            // 1. Remove children whose cards are no longer visible
            val iterator = anchoredChildrenByKey.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in desiredKeys) {
                    entry.value.view.animate().cancel()
                    host.removeView(entry.value.view)
                    iterator.remove()
                }
            }

            // 2. Move existing overlays on GPU RenderNode (0 WindowManager IPC, 0 scroll requestLayout!)
            for (desired in desiredList) {
                val raw = desired.post.rawBounds
                val existing = anchoredChildrenByKey[desired.key]
                if (existing != null && existing.styleSignature == desired.styleSignature) {
                    existing.rawLeft = raw.left
                    existing.rawRight = raw.right
                    if (directScrollActive) {
                        val diffTop = raw.top - existing.rawTop
                        val diffBottom = raw.bottom - existing.rawBottom
                        if (abs(diffTop) > dp(64) || abs(diffBottom) > dp(64)) {
                            existing.rawTop = raw.top
                            existing.rawBottom = raw.bottom
                        } else if (abs(diffTop) >= dp(8)) {
                            val nudge = (diffTop * 0.15f).roundToInt()
                            existing.rawTop += nudge
                            existing.rawBottom += nudge
                        }
                    } else {
                        existing.rawTop = raw.top
                        existing.rawBottom = raw.bottom
                    }
                    if (abs(existing.width - desired.targetWidth) >= 2 ||
                        abs(existing.height - desired.targetHeight) >= 2
                    ) {
                        existing.width = desired.targetWidth
                        existing.height = desired.targetHeight
                        existing.view.layoutParams = FrameLayout.LayoutParams(
                            desired.targetWidth,
                            desired.targetHeight,
                            Gravity.TOP or Gravity.START
                        )
                    }
                    applyEntryTransform(existing, safeTop, safeBottom, transientY)
                    existing.view.animate().cancel()
                    existing.view.alpha = 1f
                    continue
                }

                if (existing != null) {
                    existing.view.animate().cancel()
                    host.removeView(existing.view)
                    anchoredChildrenByKey.remove(desired.key)
                }

                val (overlayView, innerContent) = when {
                    desired.isStealthMask -> buildAnchoredStealthMaskView(desired.verdict, isZh)
                    desired.effectiveMode == AnchoredOverlayMode.BADGE -> buildAnchoredBadgeView(desired.verdict, isZh) to null
                    desired.effectiveMode == AnchoredOverlayMode.MASK -> buildAnchoredMaskView(desired.verdict, isZh)
                    else -> continue
                }

                val lp = FrameLayout.LayoutParams(
                    desired.targetWidth,
                    desired.targetHeight,
                    Gravity.TOP or Gravity.START
                )
                overlayView.alpha = if (animateNew) 0f else 1f
                val childEntry = AnchoredChildEntry(
                    view = overlayView,
                    innerContent = innerContent,
                    styleSignature = desired.styleSignature,
                    effectiveMode = desired.effectiveMode,
                    rawLeft = raw.left,
                    rawTop = raw.top,
                    rawRight = raw.right,
                    rawBottom = raw.bottom,
                    width = desired.targetWidth,
                    height = desired.targetHeight
                )
                applyEntryTransform(childEntry, safeTop, safeBottom, transientY)
                host.addView(overlayView, lp)
                anchoredChildrenByKey[desired.key] = childEntry
                if (animateNew) {
                    overlayView.animate().alpha(1f).setDuration(120L).start()
                }
            }
        }
    }

    fun applyVerticalScrollDelta(
        dyPx: Int,
        velocityPxPerMs: Float,
        leadMs: Float,
        screenHeight: Int
    ) {
        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            val host = anchoredHostView ?: return@runOnMain
            if (anchoredChildrenByKey.isEmpty() || host.visibility != View.VISIBLE) return@runOnMain

            val nowNanos = System.nanoTime()
            lastScreenHeight = screenHeight
            activeVelocityPxPerMs = velocityPxPerMs
            lastVelocitySampleNanos = nowNanos
            dynamicLeadMs = leadMs.coerceIn(10f, 26f)

            if (dyPx != 0) {
                for (entry in anchoredChildrenByKey.values) {
                    entry.rawTop += dyPx
                    entry.rawBottom += dyPx
                }
                extrapolatedShiftY = 0f
                anchorUpdatedSinceLastFrame = true
                lastDirectDeltaNanos = nowNanos
            }

            val targetLead = (velocityPxPerMs * dynamicLeadMs).coerceIn(-MAX_LEAD_PX, MAX_LEAD_PX)
            currentLeadY = if (currentLeadY == 0f) {
                targetLead * 0.85f
            } else {
                currentLeadY * 0.35f + targetLead * 0.65f
            }

            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))
            updateHostClipAndOffsets(host, safeTop, safeBottom)
            val transientY = currentLeadY + extrapolatedShiftY
            for (entry in anchoredChildrenByKey.values) {
                applyEntryTransform(entry, safeTop, safeBottom, transientY)
            }

            if (abs(activeVelocityPxPerMs) >= 0.08f || currentLeadY != 0f || extrapolatedShiftY != 0f) {
                scheduleNextFrame()
            }
        }
    }

    fun onMeasuredScrollVelocity(velocityPxPerMs: Float, screenHeight: Int) {
        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            val host = anchoredHostView ?: return@runOnMain
            if (anchoredChildrenByKey.isEmpty() || host.visibility != View.VISIBLE) return@runOnMain

            val nowNanos = System.nanoTime()
            lastScreenHeight = screenHeight
            activeVelocityPxPerMs = velocityPxPerMs
            lastVelocitySampleNanos = nowNanos
            if (abs(velocityPxPerMs) < 0.05f) {
                currentLeadY *= 0.35f
                extrapolatedShiftY = 0f
                if (abs(currentLeadY) < 0.6f) currentLeadY = 0f
            } else {
                val targetLead = (velocityPxPerMs * dynamicLeadMs).coerceIn(-MAX_LEAD_PX, MAX_LEAD_PX)
                currentLeadY = if (currentLeadY == 0f) {
                    targetLead * 0.85f
                } else {
                    currentLeadY * 0.35f + targetLead * 0.65f
                }
            }

            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))
            updateHostClipAndOffsets(host, safeTop, safeBottom)
            val transientY = currentLeadY + extrapolatedShiftY
            for (entry in anchoredChildrenByKey.values) {
                applyEntryTransform(entry, safeTop, safeBottom, transientY)
            }
            if (abs(activeVelocityPxPerMs) >= 0.08f || currentLeadY != 0f || extrapolatedShiftY != 0f) {
                scheduleNextFrame()
            }
        }
    }

    fun resetScrollPrediction(screenHeight: Int) {
        runOnMain {
            stopChoreographer()
            val host = anchoredHostView ?: return@runOnMain
            if (anchoredChildrenByKey.isEmpty() || host.visibility != View.VISIBLE) return@runOnMain
            lastScreenHeight = screenHeight
            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))
            updateHostClipAndOffsets(host, safeTop, safeBottom)
            for (entry in anchoredChildrenByKey.values) {
                applyEntryTransform(entry, safeTop, safeBottom, transientOffsetY = 0f)
            }
        }
    }

    private fun scheduleNextFrame() {
        if (choreographerPosted) return
        choreographerPosted = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopChoreographer() {
        if (choreographerPosted) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            choreographerPosted = false
        }
        activeVelocityPxPerMs = 0f
        currentLeadY = 0f
        extrapolatedShiftY = 0f
        anchorUpdatedSinceLastFrame = false
        lastFrameNanos = 0L
        lastDirectDeltaNanos = 0L
    }

    private fun updateHostClipAndOffsets(host: FrameLayout, safeTop: Int, safeBottom: Int) {
        if (!hostOffsetValid) {
            val loc = IntArray(2)
            host.getLocationOnScreen(loc)
            cachedHostOffsetX = loc[0]
            cachedHostOffsetY = loc[1]
            if (host.isLaidOut && host.width > 0) {
                hostOffsetValid = true
            }
        }
        val clipTop = (safeTop - cachedHostOffsetY).coerceAtLeast(0)
        val clipBottom = (safeBottom - cachedHostOffsetY).coerceAtLeast(clipTop + 1)
        val clipRight = host.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        if (clipTop != lastClipTop || clipBottom != lastClipBottom || clipRight != lastClipRight) {
            reusableClipRect.set(0, clipTop, clipRight, clipBottom)
            host.clipBounds = reusableClipRect
            lastClipTop = clipTop
            lastClipBottom = clipBottom
            lastClipRight = clipRight
        }
    }

    private fun applyEntryTransform(
        entry: AnchoredChildEntry,
        safeTop: Int,
        safeBottom: Int,
        transientOffsetY: Float
    ) {
        val shiftedTop = (entry.rawTop + transientOffsetY).roundToInt()
        val shiftedBottom = (entry.rawBottom + transientOffsetY).roundToInt()
        val visibleTop = shiftedTop.coerceIn(safeTop, safeBottom)
        val visibleBottom = shiftedBottom.coerceIn(safeTop, safeBottom).coerceAtLeast(visibleTop)
        val visibleHeight = visibleBottom - visibleTop
        val rawWidth = (entry.rawRight - entry.rawLeft).coerceAtLeast(0)
        val rawHeight = (entry.rawBottom - entry.rawTop).coerceAtLeast(0)

        if (visibleHeight < dp(36) || rawWidth < dp(80)) {
            entry.view.visibility = View.INVISIBLE
            return
        }

        when (entry.effectiveMode) {
            AnchoredOverlayMode.MASK -> {
                val targetH = (rawHeight - dp(8)).coerceAtLeast(dp(36))
                entry.view.visibility = View.VISIBLE
                entry.view.translationX = (entry.rawLeft + dp(6) - cachedHostOffsetX).toFloat()
                entry.view.translationY = (entry.rawTop + dp(4) - cachedHostOffsetY).toFloat() + transientOffsetY
                entry.innerContent?.let { inner ->
                    val rawCenterY = (shiftedTop + shiftedBottom) * 0.5f
                    val visCenterY = (visibleTop + visibleBottom) * 0.5f
                    val maxInnerShift = ((targetH - dp(52)).coerceAtLeast(0)) * 0.5f
                    inner.translationY = (visCenterY - rawCenterY).coerceIn(-maxInnerShift, maxInnerShift)
                }
            }

            AnchoredOverlayMode.BADGE -> {
                val targetW = dp(148).coerceAtMost(rawWidth - dp(12)).coerceAtLeast(dp(96))
                val badgeX = (entry.rawRight - targetW - dp(8)).coerceAtLeast(entry.rawLeft + dp(4))
                val exactTop = entry.rawTop.toFloat() + transientOffsetY
                val badgeY = exactTop.coerceAtLeast(safeTop.toFloat()) + dp(8).toFloat()
                entry.view.visibility = View.VISIBLE
                entry.view.translationX = (badgeX - cachedHostOffsetX).toFloat()
                entry.view.translationY = badgeY - cachedHostOffsetY.toFloat()
            }

            AnchoredOverlayMode.STEALTH, AnchoredOverlayMode.OFF -> Unit
        }
    }

    private fun ensureAnchoredHostView(): FrameLayout? {
        anchoredHostView?.let { return it }
        val host = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            visibility = View.INVISIBLE
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val changed = loc[0] != cachedHostOffsetX || loc[1] != cachedHostOffsetY
                cachedHostOffsetX = loc[0]
                cachedHostOffsetY = loc[1]
                if (v.isLaidOut && v.width > 0) {
                    hostOffsetValid = true
                }
                lastClipTop = -1
                lastClipBottom = -1
                lastClipRight = -1
                if (changed && anchoredChildrenByKey.isNotEmpty() && v is FrameLayout) {
                    val screenH = lastScreenHeight.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
                    val safeTop = dp(52)
                    val safeBottom = (screenH - dp(52)).coerceAtLeast(safeTop + dp(60))
                    updateHostClipAndOffsets(v, safeTop, safeBottom)
                    val transientY = currentLeadY + extrapolatedShiftY
                    for (entry in anchoredChildrenByKey.values) {
                        applyEntryTransform(entry, safeTop, safeBottom, transientY)
                    }
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return runCatching {
            windowManager.addView(host, params)
            anchoredHostView = host
            host
        }.getOrNull()
    }

    fun showFactCheckLoading() {
        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            removeViewSafely(factCheckCardView)
            factCheckCardView = null
            mainHandler.removeCallbacks(dismissFactCheckRunnable)

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(0xF0151820.toInt())
                    setStroke(dp(1), 0xFF3A4A63.toInt())
                }
                elevation = dp(10).toFloat()
            }

            card.addView(
                TextView(context).apply {
                    text = "⏳ 正在联网核查权威信源..."
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                }
            )

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = getStatusBarHeight() + dp(16)
            }

            runCatching {
                windowManager.addView(card, params)
                factCheckCardView = card
            }
        }
    }

    fun showFactCheckResult(result: FactCheckResult) {
        runOnMain {
            if (isScreenLockedOrOff()) {
                clearAllInternal()
                return@runOnMain
            }
            removeViewSafely(factCheckCardView)
            factCheckCardView = null
            mainHandler.removeCallbacks(dismissFactCheckRunnable)

            val accent = result.verdict.colorHex.toInt()
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(0xF2151820.toInt())
                    setStroke(dp(1), applyAlpha(accent, 0xCC))
                }
                elevation = dp(12).toFloat()
                minimumWidth = dp(260)
            }

            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = "${result.verdict.badgeEmoji} AI 事实核查：${result.verdict.displayLabel}"
                    setTextColor(accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.DEFAULT_BOLD
                }
            )
            header.addView(
                TextView(context).apply {
                    text = "关闭"
                    setTextColor(0xFFB0B8C8.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(8), dp(2), dp(4), dp(2))
                    setOnClickListener { fadeOutAndRemoveFactCheckCard() }
                }
            )
            card.addView(header)

            card.addView(
                TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                    text = result.summary
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setLineSpacing(dp(2).toFloat(), 1.15f)
                }
            )

            if (result.sources.isNotEmpty()) {
                card.addView(
                    TextView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) }
                        text = "参考信源：${result.sources.take(4).joinToString(" · ")}"
                        setTextColor(0xFF90CAF9.toInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                )
            }

            val maxCardWidth = (context.resources.displayMetrics.widthPixels - dp(28)).coerceAtLeast(dp(260))
            val params = WindowManager.LayoutParams(
                maxCardWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = getStatusBarHeight() + dp(16)
            }

            runCatching {
                windowManager.addView(card, params)
                factCheckCardView = card
                mainHandler.postDelayed(dismissFactCheckRunnable, 8000L)
            }
        }
    }

    fun showFactCheckError(message: String) {
        showFactCheckResult(
            FactCheckResult(
                verdict = io.github.clearfeed.model.FactCheckStatus.UNVERIFIABLE,
                summary = "核查失败：$message",
                sources = emptyList()
            )
        )
    }

    private fun buildAnchoredBadgeView(verdict: FilterVerdict, isZh: Boolean): View {
        val accent = verdict.category.accentColorHex.toInt()
        val pct = (verdict.confidence * 100).roundToInt()
        return TextView(context).apply {
            text = "${verdict.category.badgeEmoji} ${verdict.category.localizedShortLabel(isZh)} $pct%"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(2), dp(8), dp(2))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = GradientDrawable().apply {
                cornerRadius = dp(13).toFloat()
                setColor(0xDD151820.toInt())
                setStroke(dp(1), applyAlpha(accent, 0xCC))
            }
            elevation = dp(4).toFloat()
        }
    }

    private fun buildAnchoredStealthMaskView(verdict: FilterVerdict, isZh: Boolean): Pair<View, View> {
        val shortLabel = verdict.category.localizedShortLabel(isZh)
        lateinit var column: LinearLayout
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xEC1B1F27.toInt())
                setStroke(dp(1), 0x44808694)
            }
            column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            column.addView(
                TextView(context).apply {
                    text = if (isZh) "已过滤 · $shortLabel" else "Filtered · $shortLabel"
                    setTextColor(0xFFD0D6E0.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            val reasonText = verdict.reason.trim()
            if (reasonText.isNotEmpty()) {
                column.addView(
                    TextView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(2) }
                        text = reasonText
                        setTextColor(0xFF9EA6B5.toInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        gravity = Gravity.CENTER
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                )
            }
            addView(column)
        }
        return frame to column
    }

    private fun buildAnchoredMaskView(verdict: FilterVerdict, isZh: Boolean): Pair<View, View> {
        val accent = verdict.category.accentColorHex.toInt()
        val pct = (verdict.confidence * 100).roundToInt()
        val catLabel = verdict.category.localizedLabel(isZh)
        lateinit var column: LinearLayout
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xD6121318.toInt())
                setStroke(dp(1), applyAlpha(accent, 0x66))
            }
            column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            column.addView(
                TextView(context).apply {
                    text = if (isZh) "🙈 已折叠$catLabel ($pct%)" else "🙈 Collapsed $catLabel ($pct%)"
                    setTextColor(accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            column.addView(
                TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(2) }
                    text = if (isZh) "${verdict.reason} · 手指照常滑动略过" else "${verdict.reason} · Scroll past naturally"
                    setTextColor(0xFFD0D6E0.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    gravity = Gravity.CENTER
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            addView(column)
        }
        return frame to column
    }

    fun clearAnchoredOverlays() {
        runOnMain { clearAnchoredOverlaysInternal() }
    }

    private fun clearAnchoredOverlaysInternal() {
        stopChoreographer()
        val host = anchoredHostView
        val snapshot = ArrayList(anchoredChildrenByKey.values)
        anchoredChildrenByKey.clear()
        for (entry in snapshot) {
            entry.view.animate().cancel()
            host?.removeView(entry.view)
        }
        host?.visibility = View.INVISIBLE
    }

    fun clearAll() {
        runOnMain { clearAllInternal() }
    }

    private fun clearAllInternal() {
        mainHandler.removeCallbacks(dismissCapsuleRunnable)
        mainHandler.removeCallbacks(dismissFactCheckRunnable)
        clearAnchoredOverlaysInternal()
        removeViewSafely(anchoredHostView)
        anchoredHostView = null
        hostOffsetValid = false
        lastClipTop = -1
        lastClipBottom = -1
        lastClipRight = -1
        removeViewSafely(topCapsuleView)
        topCapsuleView = null
        removeViewSafely(factCheckCardView)
        factCheckCardView = null
    }

    private fun fadeOutAndRemoveTopCapsule() {
        val view = topCapsuleView ?: return
        topCapsuleView = null
        view.animate().alpha(0f).translationY(-dp(12).toFloat()).setDuration(180L)
            .withEndAction { removeViewSafely(view) }
            .start()
    }

    private fun fadeOutAndRemoveFactCheckCard() {
        val view = factCheckCardView ?: return
        factCheckCardView = null
        view.animate().alpha(0f).setDuration(180L)
            .withEndAction { removeViewSafely(view) }
            .start()
    }

    private fun removeViewSafely(view: View?) {
        if (view == null) return
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun getStatusBarHeight(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(28)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).roundToInt()
    }

    private fun applyAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    companion object {
        private const val DEFAULT_PIPELINE_LEAD_MS = 14f
        private const val MAX_LEAD_PX = 42f
        private const val MAX_EXTRAPOLATED_PX = 68f
        private const val MOTION_ACTIVE_WINDOW_NS = 48_000_000L
        private const val DIRECT_SCROLL_AUTHORITATIVE_NS = 90_000_000L
    }
}
