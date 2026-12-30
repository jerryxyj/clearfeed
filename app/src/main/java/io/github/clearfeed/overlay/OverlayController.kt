package io.github.clearfeed.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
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
    private var anchoredHostView: FrameLayout? = null
    private var cachedHostOffsetX: Int = 0
    private var cachedHostOffsetY: Int = 0
    private val anchoredChildrenByKey = LinkedHashMap<String, AnchoredChildEntry>()
    private var topCapsuleView: View? = null
    private var factCheckCardView: View? = null

    private val dismissCapsuleRunnable = Runnable { fadeOutAndRemoveTopCapsule() }
    private val dismissFactCheckRunnable = Runnable { fadeOutAndRemoveFactCheckCard() }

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
        animateNew: Boolean = true
    ) {
        if (settings.anchoredOverlayMode == AnchoredOverlayMode.OFF) {
            clearAnchoredOverlays()
            return
        }

        val flagged = items.filter { (_, verdict) ->
            verdict.category.isFlagged && verdict.confidence >= settings.confidenceThreshold
        }

        runOnMain {
            val isZh = settings.appLanguage.isChinese()
            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))

            data class DesiredOverlay(
                val key: String,
                val post: ExtractedPost,
                val verdict: FilterVerdict,
                val effectiveMode: AnchoredOverlayMode,
                val isStealthMask: Boolean,
                val styleSignature: String,
                val targetX: Int,
                val targetY: Int,
                val targetWidth: Int,
                val targetHeight: Int
            )

            val desiredList = ArrayList<DesiredOverlay>(flagged.size)
            val keyCounts = HashMap<String, Int>()
            val desiredKeys = HashSet<String>()

            for ((post, verdict) in flagged) {
                val clamped = post.bounds.clampVertical(safeTop, safeBottom)
                if (clamped.height < dp(36) || clamped.width < dp(80)) continue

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

                val (targetX, targetY, targetWidth, targetHeight) = when (effectiveMode) {
                    AnchoredOverlayMode.BADGE -> {
                        val badgeHeight = dp(26)
                        val estimatedWidth = dp(148).coerceAtMost(clamped.width - dp(12)).coerceAtLeast(dp(96))
                        val x = (clamped.right - estimatedWidth - dp(8)).coerceAtLeast(clamped.left + dp(4))
                        val y = clamped.top + dp(8)
                        listOf(x, y, estimatedWidth, badgeHeight)
                    }

                    AnchoredOverlayMode.MASK -> {
                        val maskWidth = (clamped.width - dp(12)).coerceAtLeast(dp(80))
                        val maskHeight = (clamped.height - dp(8)).coerceAtLeast(dp(36))
                        listOf(clamped.left + dp(6), clamped.top + dp(4), maskWidth, maskHeight)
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
                        targetX = targetX,
                        targetY = targetY,
                        targetWidth = targetWidth,
                        targetHeight = targetHeight
                    )
                )
            }

            if (desiredList.isEmpty()) {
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
            val hostLoc = IntArray(2)
            host.getLocationOnScreen(hostLoc)
            cachedHostOffsetX = hostLoc[0]
            cachedHostOffsetY = hostLoc[1]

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

            // 2. Move existing overlays on GPU RenderNode (0 WindowManager IPC!) or add new ones
            for (desired in desiredList) {
                val localX = (desired.targetX - hostLoc[0]).toFloat()
                val localY = (desired.targetY - hostLoc[1]).toFloat()
                val existing = anchoredChildrenByKey[desired.key]
                if (existing != null && existing.styleSignature == desired.styleSignature) {
                    existing.rawLeft = desired.post.bounds.left
                    existing.rawTop = desired.post.bounds.top
                    existing.rawRight = desired.post.bounds.right
                    existing.rawBottom = desired.post.bounds.bottom
                    existing.view.visibility = View.VISIBLE
                    existing.view.translationX = localX
                    existing.view.translationY = localY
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
                    existing.view.animate().cancel()
                    existing.view.alpha = 1f
                    continue
                }

                if (existing != null) {
                    existing.view.animate().cancel()
                    host.removeView(existing.view)
                    anchoredChildrenByKey.remove(desired.key)
                }

                val overlayView = when {
                    desired.isStealthMask -> buildAnchoredStealthMaskView(desired.verdict, isZh)
                    desired.effectiveMode == AnchoredOverlayMode.BADGE -> buildAnchoredBadgeView(desired.verdict, isZh)
                    desired.effectiveMode == AnchoredOverlayMode.MASK -> buildAnchoredMaskView(desired.verdict, isZh)
                    else -> continue
                }

                val lp = FrameLayout.LayoutParams(
                    desired.targetWidth,
                    desired.targetHeight,
                    Gravity.TOP or Gravity.START
                )
                overlayView.translationX = localX
                overlayView.translationY = localY
                overlayView.visibility = View.VISIBLE
                if (animateNew) {
                    overlayView.alpha = 0f
                } else {
                    overlayView.alpha = 1f
                }
                host.addView(overlayView, lp)
                anchoredChildrenByKey[desired.key] = AnchoredChildEntry(
                    view = overlayView,
                    styleSignature = desired.styleSignature,
                    effectiveMode = desired.effectiveMode,
                    rawLeft = desired.post.bounds.left,
                    rawTop = desired.post.bounds.top,
                    rawRight = desired.post.bounds.right,
                    rawBottom = desired.post.bounds.bottom,
                    width = desired.targetWidth,
                    height = desired.targetHeight
                )
                if (animateNew) {
                    overlayView.animate().alpha(1f).setDuration(120L).start()
                }
            }
        }
    }

    fun applyVerticalScrollDelta(dyPx: Int, screenHeight: Int) {
        if (dyPx == 0) return
        runOnMain {
            val host = anchoredHostView ?: return@runOnMain
            if (anchoredChildrenByKey.isEmpty()) return@runOnMain
            if (host.visibility != View.VISIBLE) return@runOnMain

            val safeTop = dp(52)
            val safeBottom = (screenHeight - dp(52)).coerceAtLeast(safeTop + dp(60))

            for (entry in anchoredChildrenByKey.values) {
                entry.rawTop += dyPx
                entry.rawBottom += dyPx

                val clampedTop = entry.rawTop.coerceIn(safeTop, safeBottom)
                val clampedBottom = entry.rawBottom.coerceIn(safeTop, safeBottom).coerceAtLeast(clampedTop)
                val clampedHeight = clampedBottom - clampedTop
                val clampedWidth = (entry.rawRight - entry.rawLeft).coerceAtLeast(0)

                if (clampedHeight < dp(36) || clampedWidth < dp(80)) {
                    entry.view.visibility = View.INVISIBLE
                    continue
                }

                val targetX: Int
                val targetY: Int
                val targetW: Int
                val targetH: Int
                when (entry.effectiveMode) {
                    AnchoredOverlayMode.BADGE -> {
                        targetH = dp(26)
                        targetW = dp(148).coerceAtMost(clampedWidth - dp(12)).coerceAtLeast(dp(96))
                        targetX = (entry.rawRight - targetW - dp(8)).coerceAtLeast(entry.rawLeft + dp(4))
                        targetY = clampedTop + dp(8)
                    }

                    AnchoredOverlayMode.MASK -> {
                        targetW = (clampedWidth - dp(12)).coerceAtLeast(dp(80))
                        targetH = (clampedHeight - dp(8)).coerceAtLeast(dp(36))
                        targetX = entry.rawLeft + dp(6)
                        targetY = clampedTop + dp(4)
                    }

                    AnchoredOverlayMode.STEALTH, AnchoredOverlayMode.OFF -> continue
                }

                entry.view.visibility = View.VISIBLE
                entry.view.translationX = (targetX - cachedHostOffsetX).toFloat()
                entry.view.translationY = (targetY - cachedHostOffsetY).toFloat()
                if (abs(entry.width - targetW) >= 2 || abs(entry.height - targetH) >= 2) {
                    entry.width = targetW
                    entry.height = targetH
                    entry.view.layoutParams = FrameLayout.LayoutParams(
                        targetW,
                        targetH,
                        Gravity.TOP or Gravity.START
                    )
                }
            }
        }
    }

    private fun ensureAnchoredHostView(): FrameLayout? {
        anchoredHostView?.let { return it }
        val host = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            visibility = View.INVISIBLE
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

    private fun buildAnchoredStealthMaskView(verdict: FilterVerdict, isZh: Boolean): View {
        val shortLabel = verdict.category.localizedShortLabel(isZh)
        return FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xEC1B1F27.toInt())
                setStroke(dp(1), 0x44808694)
            }
            val column = LinearLayout(context).apply {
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
    }

    private fun buildAnchoredMaskView(verdict: FilterVerdict, isZh: Boolean): View {
        val accent = verdict.category.accentColorHex.toInt()
        val pct = (verdict.confidence * 100).roundToInt()
        val catLabel = verdict.category.localizedLabel(isZh)
        return FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xD6121318.toInt())
                setStroke(dp(1), applyAlpha(accent, 0x66))
            }
            val column = LinearLayout(context).apply {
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
    }

    fun clearAnchoredOverlays() {
        runOnMain { clearAnchoredOverlaysInternal() }
    }

    private fun clearAnchoredOverlaysInternal() {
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
        runOnMain {
            mainHandler.removeCallbacks(dismissCapsuleRunnable)
            mainHandler.removeCallbacks(dismissFactCheckRunnable)
            clearAnchoredOverlaysInternal()
            removeViewSafely(anchoredHostView)
            anchoredHostView = null
            removeViewSafely(topCapsuleView)
            topCapsuleView = null
            removeViewSafely(factCheckCardView)
            factCheckCardView = null
        }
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
}
