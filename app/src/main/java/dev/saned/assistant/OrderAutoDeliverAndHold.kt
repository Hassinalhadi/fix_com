package dev.saned.assistant

import android.app.Activity
import android.app.Application
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.os.Process
import dev.jing.sanedhook.util.Native
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Proxy
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

internal fun OrderInterceptor.dispatchScreenTap(root: android.view.View, x: Float, y: Float) {
    val t = SystemClock.uptimeMillis()
    val d = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0).apply {
        source = android.view.InputDevice.SOURCE_TOUCHSCREEN
    }
    val u = android.view.MotionEvent.obtain(t, t + 40L, android.view.MotionEvent.ACTION_UP, x, y, 0).apply {
        source = android.view.InputDevice.SOURCE_TOUCHSCREEN
    }
    root.dispatchTouchEvent(d)
    root.dispatchTouchEvent(u)
    d.recycle()
    u.recycle()
}

internal fun OrderInterceptor.dispatchScreenSwipe(
    root: android.view.View,
    startX: Float,
    endX: Float,
    y: Float,
    onDone: (() -> Unit)? = null
) {
    val t0 = SystemClock.uptimeMillis()
    val d = android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, startX, y, 0).apply {
        source = android.view.InputDevice.SOURCE_TOUCHSCREEN
    }
    root.dispatchTouchEvent(d)
    d.recycle()

    val steps = 14
    val stepMs = 20L
    for (s in 1..steps) {
        val frac = s.toFloat() / steps
        mainHandler.postDelayed({
            try {
                val tNow = SystemClock.uptimeMillis()
                val cx = startX + ((endX - startX) * frac)
                val mv = android.view.MotionEvent.obtain(t0, tNow, android.view.MotionEvent.ACTION_MOVE, cx, y, 0).apply {
                    source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                }
                root.dispatchTouchEvent(mv)
                mv.recycle()
            } catch (_: Throwable) {}
        }, s * stepMs)
    }
    mainHandler.postDelayed({
        try {
            val tUp = SystemClock.uptimeMillis()
            val u = android.view.MotionEvent.obtain(t0, tUp, android.view.MotionEvent.ACTION_UP, endX, y, 0).apply {
                source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            root.dispatchTouchEvent(u)
            u.recycle()
            onDone?.invoke()
        } catch (_: Throwable) {}
    }, (steps + 1) * stepMs)
}

internal fun OrderInterceptor.dispatchVerticalSwipe(
    root: android.view.View,
    x: Float,
    startY: Float,
    endY: Float,
    onDone: (() -> Unit)? = null
) {
    val t0 = SystemClock.uptimeMillis()
    val d = android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, x, startY, 0).apply {
        source = android.view.InputDevice.SOURCE_TOUCHSCREEN
    }
    root.dispatchTouchEvent(d)
    d.recycle()
    val steps = 12
    val stepMs = 18L
    for (s in 1..steps) {
        val frac = s.toFloat() / steps
        mainHandler.postDelayed({
            try {
                val tNow = SystemClock.uptimeMillis()
                val cy = startY + ((endY - startY) * frac)
                val mv = android.view.MotionEvent.obtain(t0, tNow, android.view.MotionEvent.ACTION_MOVE, x, cy, 0).apply {
                    source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                }
                root.dispatchTouchEvent(mv)
                mv.recycle()
            } catch (_: Throwable) {}
        }, s * stepMs)
    }
    mainHandler.postDelayed({
        try {
            val tUp = SystemClock.uptimeMillis()
            val u = android.view.MotionEvent.obtain(t0, tUp, android.view.MotionEvent.ACTION_UP, x, endY, 0).apply {
                source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            }
            root.dispatchTouchEvent(u)
            u.recycle()
            onDone?.invoke()
        } catch (_: Throwable) {}
    }, (steps + 1) * stepMs)
}

internal data class UiNodeItem(
    val text: String,
    val rect: android.graphics.Rect,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val viewRef: android.view.View? = null,
    val providerRef: android.view.accessibility.AccessibilityNodeProvider? = null,
    val virtualId: Int = -1
)

internal fun OrderInterceptor.collectUiNodes(rootView: android.view.View): List<UiNodeItem> {
    val out = ArrayList<UiNodeItem>(64)
    val loc = IntArray(2)
    val q = ArrayDeque<android.view.View>()
    q.add(rootView)

    val mGetChildId = try {
        android.view.accessibility.AccessibilityNodeInfo::class.java.getMethod("getChildId", Int::class.javaPrimitiveType)
    } catch (_: Throwable) { null }
    val mGetVirtId = try {
        android.view.accessibility.AccessibilityNodeInfo::class.java.getMethod("getVirtualDescendantId", Long::class.javaPrimitiveType)
    } catch (_: Throwable) { null }

    while (q.isNotEmpty() && out.size < 600) {
        val v = q.removeFirst()
        if (v.visibility != android.view.View.VISIBLE) continue

        try {
            v.getLocationOnScreen(loc)
            val w = v.width
            val h = v.height
            if (w > 0 && h > 0) {
                val tvText = if (v is android.widget.TextView) (v.text?.toString() ?: "") else ""
                val cdText = v.contentDescription?.toString() ?: ""
                val combined = (tvText + " " + cdText).trim()
                val checkable = v is android.widget.Checkable
                val checked = if (v is android.widget.Checkable) v.isChecked else false
                if (combined.isNotEmpty() || checkable) {
                    out.add(UiNodeItem(combined, android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h), checkable, checked, v, null, -1))
                }
            }
        } catch (_: Throwable) {}

        // Traverse Jetpack Compose / virtual accessibility providers inside the app process
        try {
            val provider = v.accessibilityNodeProvider
            if (provider != null) {
                var addedVirtual = 0
                val visited = HashSet<Int>()
                val vq = ArrayDeque<Int>()
                vq.add(android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID)
                visited.add(android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID)
                while (vq.isNotEmpty() && addedVirtual < 250) {
                    val vid = vq.removeFirst()
                    val node = try { provider.createAccessibilityNodeInfo(vid) } catch (_: Throwable) { null } ?: continue
                    val t = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).trim()
                    val r = android.graphics.Rect()
                    node.getBoundsInScreen(r)
                    if ((t.isNotEmpty() || node.isCheckable) && r.width() > 0 && r.height() > 0) {
                        out.add(UiNodeItem(t, r, node.isCheckable, node.isChecked, null, provider, vid))
                        addedVirtual++
                    }
                    if (mGetChildId != null) {
                        val cc = node.childCount
                        for (i in 0 until cc) {
                            try {
                                val cid = (mGetChildId.invoke(node, i) as? Long) ?: continue
                                val childVid = if (mGetVirtId != null) {
                                    (mGetVirtId.invoke(null, cid) as? Int) ?: ((cid ushr 32).toInt())
                                } else {
                                    (cid ushr 32).toInt()
                                }
                                if (visited.add(childVid)) vq.add(childVid)
                            } catch (_: Throwable) {}
                        }
                    }
                }
                // Public SDK fallback if hidden getChildId is blocked on Android 15
                if (addedVirtual <= 1) {
                    val kws = arrayOf("Confirm Delivery", "تأكيد التسليم", "Picked up", "تم الاستلام", "Received", "مستلم", "Order is Delivered", "تم تسليم الطلب", "Drop Off")
                    for (kw in kws) {
                        val found = try { provider.findAccessibilityNodeInfosByText(kw, android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID) } catch (_: Throwable) { null }
                        if (found != null) {
                            for (fn in found) {
                                val t = ((fn.text?.toString() ?: "") + " " + (fn.contentDescription?.toString() ?: "")).trim()
                                val r = android.graphics.Rect()
                                fn.getBoundsInScreen(r)
                                if (r.width() > 0 && r.height() > 0) {
                                    out.add(UiNodeItem(t.ifEmpty { kw }, r, fn.isCheckable, fn.isChecked, null, provider, -1))
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                v.getChildAt(i)?.let { q.add(it) }
            }
        }
    }
    return out
}

internal fun OrderInterceptor.autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible: Boolean = false, allowOpenCard: Boolean = true) {
    val act = currentActivity ?: return
    if (act.isFinishing || act.isDestroyed) return
    if (!onlyIfDropOffVisible) { dropOffExpandAttempts = 0 }
    act.runOnUiThread {
        try {
            val nowGuard = SystemClock.elapsedRealtime()
            if (nowGuard - lastAutoDeliverSwipeMs < 5000L) return@runOnUiThread
            if (activeHoldOrderId.isNotEmpty() && autoDropOffTriggeredForHoldId == activeHoldOrderId) return@runOnUiThread
            val root = act.window?.decorView ?: return@runOnUiThread
            val dm = act.resources.displayMetrics
            val screenW = dm.widthPixels.toFloat()
            val screenH = dm.heightPixels.toFloat()
            val uiNodes = collectUiNodes(root)

            if (!onlyIfDropOffVisible) {
                DiagnosticLogger.logWarn("AutoDeliver", "Deliver triggered on ${act.javaClass.simpleName} (nodes=${uiNodes.size}, allowOpen=$allowOpenCard)")
            }

            // Find Confirm Delivery node on-screen (works for both Android Views and Jetpack Compose)
            var confirmRect: android.graphics.Rect? = null
            for (n in uiNodes) {
                if (n.text.contains("Confirm Delivery", true) || n.text.contains("تأكيد التسليم", true)) {
                    val r = n.rect
                    if (r.top > (screenH * 0.45f).toInt() && r.bottom <= (screenH + 40).toInt() && r.width() > 50) {
                        confirmRect = r
                        break
                    }
                }
            }

            if (confirmRect == null) {
                val isDropOffHeaderVisibleNow = uiNodes.any { n ->
                    (n.text.contains("Drop Off", true) || n.text.contains("تسليم", true)) && n.rect.top < (screenH * 0.25f).toInt()
                }
                if (isDropOffHeaderVisibleNow) {
                    val nowExp = SystemClock.elapsedRealtime()
                    if (dropOffExpandAttempts < 2 && (nowExp - lastDropOffExpandMs) >= 1200L) {
                        lastDropOffExpandMs = nowExp
                        dropOffExpandAttempts++
                        val cx = screenW * 0.50f
                        val sy = screenH * 0.88f
                        val ey = screenH * 0.20f
                        dispatchVerticalSwipe(root, cx, sy, ey) {
                            mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 320L)
                        }
                    }
                    return@runOnUiThread
                }
                if (onlyIfDropOffVisible) return@runOnUiThread
                if (act.javaClass.name.contains("IncomingDispatch", true)) {
                    DiagnosticLogger.logWarn("AutoDeliver", "Closing IncomingDispatchActivity to open active order on Home")
                    try { act.finish() } catch (_: Throwable) {}
                    mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = false, allowOpenCard = true) }, 280L)
                    mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 750L)
                    mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 1300L)
                    return@runOnUiThread
                }
                if (allowOpenCard) {
                    val isDropOffHeaderVisible = uiNodes.any { n ->
                        (n.text.contains("Drop Off", true) || n.text.contains("تسليم", true)) && n.rect.top < (screenH * 0.20f).toInt()
                    }
                    if (isDropOffHeaderVisible) {
                        val cx = screenW * 0.50f
                        val sy = screenH * 0.90f
                        val ey = screenH * 0.22f
                        DiagnosticLogger.logWarn("AutoDeliver", "Collapsed DropOff sheet detected -> dragging UP from y=${sy.toInt()} to y=${ey.toInt()}")
                        dispatchVerticalSwipe(root, cx, sy, ey) {
                            mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 260L)
                        }
                    } else {
                        var tappedCard = false
                        for (n in uiNodes) {
                            val t = n.text
                            if (t.contains("Picked up", true) || t.contains("تم الاستلام", true) || t.contains("Arrived", true) || t.contains("وصلت", true)) {
                                val r = n.rect
                                if (r.width() > 0 && r.height() > 0 && r.top > (screenH * 0.10f).toInt() && r.bottom < (screenH * 0.85f).toInt()) {
                                    DiagnosticLogger.logWarn("AutoDeliver", "Tapping active order card '${t.take(35)}' at (${r.exactCenterX().toInt()},${r.exactCenterY().toInt()})")
                                    dispatchScreenTap(root, r.exactCenterX(), r.exactCenterY())
                                    tappedCard = true
                                    break
                                }
                            }
                        }
                        if (!tappedCard) {
                            val sample = uiNodes.filter { it.text.isNotEmpty() }.take(8).joinToString(" | ") { "'${it.text.take(22)}'@${it.rect.top}" }
                            DiagnosticLogger.logWarn("AutoDeliver", "No Picked-up card matched on ${act.javaClass.simpleName}. Sample: $sample")
                        }
                    }
                }
                mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 550L)
                mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 1150L)
                mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 1800L)
                mainHandler.postDelayed({ autoCompleteDropOffOnCurrentScreen(onlyIfDropOffVisible = true, allowOpenCard = false) }, 2500L)
                return@runOnUiThread
            }

            val nowSwipeCheck = SystemClock.elapsedRealtime()
            if (nowSwipeCheck - lastAutoDeliverSwipeMs < 5000L) return@runOnUiThread
            lastAutoDeliverSwipeMs = nowSwipeCheck
            if (activeHoldOrderId.isNotEmpty()) autoDropOffTriggeredForHoldId = activeHoldOrderId
            DiagnosticLogger.logWarn("AutoDeliver", "DropOff detected! nodes=${uiNodes.size}, confirmRect=$confirmRect")

            // 1. Find & tick CheckBox (any unchecked checkable node, or tap checkbox column on "Received" row)
            var ticked = false
            for (n in uiNodes) {
                if (n.isCheckable && !n.isChecked) {
                    val r = n.rect
                    if (r.top > 100 && r.bottom < confirmRect.top && r.width() > 0) {
                        val clicked = when {
                            n.viewRef is android.widget.CompoundButton -> {
                                try { n.viewRef.performClick(); true } catch (_: Throwable) { false }
                            }
                            n.providerRef != null && n.virtualId != -1 -> {
                                try { n.providerRef.performAction(n.virtualId, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null) } catch (_: Throwable) { false }
                            }
                            else -> false
                        }
                        if (!clicked) dispatchScreenTap(root, r.exactCenterX(), r.exactCenterY())
                        ticked = true
                        break
                    }
                }
            }
            if (!ticked) {
                for (n in uiNodes) {
                    if (n.text.contains("Received", true) || n.text.contains("مستلم", true)) {
                        val r = n.rect
                        if (r.top > 100 && r.bottom < confirmRect.top) {
                            val isRtl = (act.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                            val cbX = if (isRtl) screenW * 0.10f else screenW * 0.90f
                            dispatchScreenTap(root, cbX, r.exactCenterY())
                            ticked = true
                            break
                        }
                    }
                }
            }

            // 2. After 240ms, slide Confirm Delivery slider from thumb to end in real-time frames
            val cr = confirmRect
            val isRtl = (act.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
            mainHandler.postDelayed({
                try {
                    val y = cr.exactCenterY()
                    val leftEdge = (screenW * 0.11f)
                    val rightEdge = (screenW * 0.90f)
                    val sx = if (isRtl) rightEdge else leftEdge
                    val ex = if (isRtl) leftEdge else rightEdge
                    DiagnosticLogger.logWarn("AutoDeliver", "Swiping Confirm Delivery real-time from $sx to $ex at y=$y (ticked=$ticked, rtl=$isRtl)")
                    dispatchScreenSwipe(root, sx, ex, y) {
                        lastAutoSwipeFinishedMs = SystemClock.elapsedRealtime()
                        DiagnosticLogger.logWarn("AutoDeliver", "Swipe gesture finished; waiting for 'Order is Delivered' confirmation")
                    }
                } catch (_: Throwable) {}
            }, 150L)
        } catch (t: Throwable) {
            DiagnosticLogger.logWarn("AutoDeliver", "Err: ${t.message}")
        }
    }
}

internal fun OrderInterceptor.dismissHoldPillOnMain() {
    mainHandler.post {
        try {
            val v = holdPillView
            val wm = holdPillWindowMgr
            if (v != null) {
                val p = v.parent
                if (p is android.view.ViewGroup) {
                    try { p.removeView(v) } catch (_: Throwable) {}
                } else if (wm != null) {
                    try { wm.removeViewImmediate(v) } catch (_: Throwable) { try { wm.removeView(v) } catch (_: Throwable) {} }
                }
            }
        } catch (_: Throwable) {}
        holdPillView = null
        holdPillWindowMgr = null
    }
}

internal fun OrderInterceptor.reattachHoldPillToActivity(activity: Activity? = currentActivity) {
    if (activeHoldOrderId.isEmpty() || holdCancelRequested) return
    val act = activity ?: currentActivity ?: return
    if (act.isFinishing || act.isDestroyed) return
    mainHandler.post {
        try {
            if (activeHoldOrderId.isEmpty() || holdCancelRequested) return@post
            val pill = holdPillView ?: return@post
            // Only needed when attached in DecorView mode (when WindowManager overlay is unavailable)
            if (holdPillWindowMgr != null) return@post
            val decor = act.window?.decorView as? android.widget.FrameLayout ?: return@post
            val density = act.resources.displayMetrics.density
            if (pill.parent !== decor) {
                (pill.parent as? android.view.ViewGroup)?.removeView(pill)
                val flp = (pill.layoutParams as? android.widget.FrameLayout.LayoutParams)
                    ?: android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.TOP or android.view.Gravity.END
                    ).apply {
                        topMargin = (148f * density).toInt()
                        marginEnd = (12f * density).toInt()
                    }
                decor.addView(pill, flp)
            }
            pill.elevation = 24f * density
            pill.bringToFront()
        } catch (_: Throwable) {}
    }
}

internal fun OrderInterceptor.startFloatingHoldAcceptLoop(
    orderIdNum: String,
    price: Double,
    dist: Double,
    custDist: Double,
    restaurant: String,
    pickupAddr: String,
    custAddr: String,
    custName: String,
    custPhone: String,
    cashAmt: Double,
    foodPrice: Double,
    paymentMethod: String,
    reference: String,
    pickupLat: Double,
    pickupLng: Double,
    destLat: Double,
    destLng: Double
) {
    if (orderIdNum.isEmpty() || activeHoldOrderId == orderIdNum) return
    activeHoldOrderId = orderIdNum
    holdCancelRequested = false

    val ctx = appContext ?: currentActivity ?: return
    val totalSec = 15
    val tvTitleRef = java.util.concurrent.atomic.AtomicReference<android.widget.TextView?>(null)
    val tvSubRef = java.util.concurrent.atomic.AtomicReference<android.widget.TextView?>(null)
    val tvTimerRef = java.util.concurrent.atomic.AtomicReference<android.widget.TextView?>(null)
    val pillRootRef = java.util.concurrent.atomic.AtomicReference<android.widget.LinearLayout?>(null)

    mainHandler.post {
        try {
            val oldV = holdPillView
            val oldWm = holdPillWindowMgr
            if (oldV != null) {
                val p = oldV.parent
                if (p is android.view.ViewGroup) {
                    try { p.removeView(oldV) } catch (_: Throwable) {}
                } else if (oldWm != null) {
                    try { oldWm.removeViewImmediate(oldV) } catch (_: Throwable) {}
                }
            }
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager ?: return@post
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Float): Int = (v * density).toInt()

            val pill = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(8f), dp(10f), dp(8f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 26f * density
                    setColor(android.graphics.Color.parseColor("#E60F172A"))
                    setStroke(dp(1.5f), android.graphics.Color.parseColor("#38BDF8"))
                }
                elevation = 10f * density
            }
            pillRootRef.set(pill)

            val infoCol = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, dp(10f), 0) }
            }
            val tvTitle = android.widget.TextView(ctx).apply {
                text = "⏳ #$orderIdNum • ${String.format(Locale.US, "%.1f", price)} SAR"
                textSize = 11.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(android.graphics.Color.WHITE)
            }
            tvTitleRef.set(tvTitle)

            val tvSub = android.widget.TextView(ctx).apply {
                text = "📍 ${String.format(Locale.US, "%.1f", dist)} km • 🏠 ${String.format(Locale.US, "%.1f", custDist)} km"
                textSize = 10.5f
                setTextColor(android.graphics.Color.parseColor("#94A3B8"))
            }
            tvSubRef.set(tvSub)
            infoCol.addView(tvTitle)
            infoCol.addView(tvSub)

            val tvTimer = android.widget.TextView(ctx).apply {
                text = "${totalSec}s"
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                minWidth = dp(34f)
                minHeight = dp(34f)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(android.graphics.Color.parseColor("#0284C7"))
                }
            }
            tvTimerRef.set(tvTimer)

            val btnClose = android.widget.TextView(ctx).apply {
                text = "✕"
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
                setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                setOnClickListener {
                    holdCancelRequested = true
                    activeHoldOrderId = ""
                    dismissHoldPillOnMain()
                }
            }

            val btnAutoDeliver = android.widget.TextView(ctx).apply {
                text = if (appUiLanguage == "ar") "⚡ إتمام" else "⚡ Deliver"
                textSize = 11f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 14f * density
                    setColor(android.graphics.Color.parseColor("#16A34A"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, dp(6f), 0) }
                setOnClickListener {
                    autoCompleteDropOffOnCurrentScreen()
                }
            }
            pill.addView(infoCol)
            pill.addView(btnAutoDeliver)
            pill.addView(tvTimer)
            pill.addView(btnClose)

            val useOverlay = android.os.Build.VERSION.SDK_INT >= 23 && android.provider.Settings.canDrawOverlays(ctx)
            val winType = if (useOverlay) {
                if (android.os.Build.VERSION.SDK_INT >= 26) android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") android.view.WindowManager.LayoutParams.TYPE_PHONE
            } else {
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION
            }
            val lp = android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                winType,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT
            ).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.END
                x = dp(12f)
                y = dp(200f)
            }

            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            pill.setOnTouchListener { _, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY; startX = lp.x; startY = lp.y; false
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        lp.x = startX - (ev.rawX - downX).toInt()
                        lp.y = startY + (ev.rawY - downY).toInt()
                        try { wm.updateViewLayout(pill, lp) } catch (_: Throwable) {}
                        true
                    }
                    else -> false
                }
            }

            var attached = false
            if (useOverlay) {
                try {
                    wm.addView(pill, lp)
                    holdPillView = pill
                    holdPillWindowMgr = wm
                    attached = true
                } catch (_: Throwable) {}
            }
            if (!attached) {
                val act = currentActivity
                val decor = if (act != null && !act.isFinishing && !act.isDestroyed) act.window?.decorView as? android.widget.FrameLayout else null
                if (decor != null) {
                    val flp = android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                        android.view.Gravity.TOP or android.view.Gravity.END
                    ).apply {
                        topMargin = dp(148f)
                        marginEnd = dp(12f)
                    }
                    pill.setOnTouchListener { v, ev ->
                        when (ev.action) {
                            android.view.MotionEvent.ACTION_DOWN -> {
                                downX = ev.rawX; downY = ev.rawY; startX = v.translationX.toInt(); startY = v.translationY.toInt(); false
                            }
                            android.view.MotionEvent.ACTION_MOVE -> {
                                v.translationX = startX + (ev.rawX - downX)
                                v.translationY = startY + (ev.rawY - downY)
                                true
                            }
                            else -> false
                        }
                    }
                    pill.elevation = 24f * density
                    decor.addView(pill, flp)
                    pill.bringToFront()
                    holdPillView = pill
                    holdPillWindowMgr = null
                    attached = true
                } else {
                    val targetWm = currentActivity?.windowManager ?: wm
                    targetWm.addView(pill, lp)
                    holdPillView = pill
                    holdPillWindowMgr = targetWm
                }
            }
        } catch (_: Throwable) {}
    }

    CoroutineScope(Dispatchers.IO).launch {
        val startMs = SystemClock.elapsedRealtime()
        val maxMs = totalSec * 1000L
        val acceptUrl = "https://gateway.saned.io/api/v1/dispatch/accept-dispatch/$orderIdNum"
        DiagnosticLogger.logWarn("HoldAccept", "Started loop for #$orderIdNum (tokLen=${cachedAuthToken.length}, cipherLen=${capturedDriverCipherB64.length})")
        var lastLoggedCode = -1
        var succeeded = false
        try {
            holdImmediateWakeup = false
            lastAutoSwipeFinishedMs = 0L
            var deliveredDetectedOnce = false
            var attemptsMade = 0
            var lastAttemptMs = 0L
            var lastUiScanMs = 0L
            mainHandler.post {
                tvSubRef.get()?.text = if (appUiLanguage == "ar") "⚡ اضغط إتمام لإنهاء الطلب القديم" else "⚡ Tap Deliver to complete old order"
            }
            while (!holdCancelRequested && activeHoldOrderId == orderIdNum) {
                val nowMs = SystemClock.elapsedRealtime()
                val elapsed = nowMs - startMs
                if (elapsed >= maxMs) break
                val remSec = (((maxMs - elapsed) + 999L) / 1000L).toInt().coerceAtLeast(0)

                if (nowMs - lastUiScanMs >= 250L) {
                    lastUiScanMs = nowMs
                    reattachHoldPillToActivity(currentActivity)
                    mainHandler.post {
                        tvTimerRef.get()?.text = "${remSec}s"
                        // Auto-deliver only runs when user explicitly taps the Deliver button on the capsule
                        if (!deliveredDetectedOnce) {
                            try {
                                val act = currentActivity
                                val root = act?.window?.decorView
                                if (root != null) {
                                    val nodes = collectUiNodes(root)
                                    val deliveredNow = nodes.any { n ->
                                        n.text.contains("Order is Delivered", true) || n.text.contains("تم تسليم الطلب", true)
                                    }
                                    if (deliveredNow) {
                                        deliveredDetectedOnce = true
                                        holdImmediateWakeup = true
                                        DiagnosticLogger.logWarn("HoldAccept", "Detected 'Order is Delivered' on screen -> firing immediate accept for #$orderIdNum")
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                }

                // Enforce hard cooldown (never spam Cloudflare 1015!) and fire ONLY once delivery is confirmed
                val minGapMs = if (lastLoggedCode == 429) 5500L else 2500L
                val canCallNow = (lastAttemptMs == 0L || (nowMs - lastAttemptMs) >= minGapMs)
                val swipeFallbackReady = (lastAutoSwipeFinishedMs > 0L && (nowMs - lastAutoSwipeFinishedMs) >= 1800L && attemptsMade == 0)
                val deliveryTriggered = holdImmediateWakeup
                val finalSafetyProbe = (elapsed >= maxMs - 2500L && attemptsMade == 0)
                val postDeliveryRetry = (attemptsMade == 1 && lastLoggedCode == 400 && canCallNow)

                if (attemptsMade >= 2 || !canCallNow || (!deliveryTriggered && !swipeFallbackReady && !finalSafetyProbe && !postDeliveryRetry)) {
                    delay(150L)
                    continue
                }

                holdImmediateWakeup = false
                var tok = cachedAuthToken
                if (tok.isEmpty() || inspectJwtClaims(tok)?.isExpired == true) {
                    try { readExactJahezEncryptedPrefs(ctx) } catch (_: Throwable) {}
                    tok = cachedAuthToken
                }
                if (tok.isEmpty()) { delay(200L); continue }
                attemptsMade++
                lastAttemptMs = SystemClock.elapsedRealtime()
                mainHandler.post {
                    tvSubRef.get()?.text = if (appUiLanguage == "ar") "⚡ جارٍ قبول الطلب الجديد..." else "⚡ Accepting new order..."
                }

                val rawTok = if (tok.startsWith("Bearer ", ignoreCase = true)) tok.substring(7).trim() else tok.trim()
                val effCipher = capturedDriverCipherB64
                val langHdr = cachedHeaders["Accept-Language"]?.takeIf { it.isNotBlank() } ?: "en"
                val uaHdr = cachedHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: "okhttp/5.1.0"
                val cookieHdr = cachedHeaders["Cookie"]?.takeIf { it.isNotBlank() } ?: ""
                val reqB = okhttp3.Request.Builder()
                    .url(acceptUrl)
                    .put(EMPTY_REQUEST_BODY)
                    .header("Authorization", "Bearer $rawTok")
                    .header("Accept-Language", langHdr)
                    .header("User-Agent", uaHdr)
                if (effCipher.isNotEmpty()) reqB.header("x-unique-Identifier", effCipher)
                if (cookieHdr.isNotEmpty()) reqB.header("Cookie", cookieHdr)

                try {
                    val rawHdrs = LinkedHashMap<String, String>()
                    rawHdrs["Authorization"] = "Bearer $rawTok"
                    rawHdrs["Accept-Language"] = langHdr
                    rawHdrs["User-Agent"] = uaHdr
                    if (effCipher.isNotEmpty()) rawHdrs["x-unique-Identifier"] = effCipher
                    if (cookieHdr.isNotEmpty()) rawHdrs["Cookie"] = cookieHdr
                    val rawAppCli = capturedRawAppHttpClient
                    val rawRes = if (rawAppCli != null) executeViaRawAppClient(rawAppCli, acceptUrl, "PUT", rawHdrs) else null
                    val code: Int
                    val body: String
                    if (rawRes != null && rawRes.code > 0) {
                        code = rawRes.code
                        body = rawRes.body
                    } else {
                        httpClient.newCall(reqB.build()).execute().use { resp ->
                            code = resp.code
                            body = try { resp.body?.string() ?: "" } catch (_: Throwable) { "" }
                        }
                    }
                    run {
                        lastLoggedCode = code
                        DiagnosticLogger.logWarn("HoldAccept", "#$orderIdNum [try#$attemptsMade] -> HTTP $code | body=${body.take(180).replace("\n", " ")}")
                        if (code in 200..299) {
                            succeeded = true
                            val oidInt = orderIdNum.toIntOrNull() ?: 0
                            if (oidInt != 0) apiConfirmedAcceptIds.add(oidInt)
                            markOrderLiveActive(orderIdNum)
                            sendOrderToLog(
                                orderId = "#$orderIdNum",
                                price = price,
                                dist = dist,
                                restaurant = restaurant,
                                status = "مقبول (تجاوز 20د) ✅",
                                customerName = custName,
                                customerPhone = custPhone,
                                address = custAddr,
                                cashAmount = cashAmt,
                                foodPrice = if (foodPrice > 0.0) foodPrice else cashAmt,
                                paymentMethod = paymentMethod,
                                reference = reference,
                                pickupAddress = pickupAddr,
                                customerDistanceKm = custDist,
                                pickupLat = pickupLat,
                                pickupLng = pickupLng,
                                destLat = destLat,
                                destLng = destLng,
                                decisionReason = "Hold-Accept Auto-Retry Succeeded",
                                notifyUser = true
                            )
                            playAlertSound()
                            mainHandler.post {
                                try {
                                    pillRootRef.get()?.background = android.graphics.drawable.GradientDrawable().apply {
                                        cornerRadius = 26f * ctx.resources.displayMetrics.density
                                        setColor(android.graphics.Color.parseColor("#E6065F46"))
                                        setStroke((1.5f * ctx.resources.displayMetrics.density).toInt(), android.graphics.Color.parseColor("#34D399"))
                                    }
                                    tvTitleRef.get()?.text = "✅ ACCEPTED #$orderIdNum"
                                    tvSubRef.get()?.text = "Order accepted successfully!"
                                    tvTimerRef.get()?.text = "✓"
                                    tvTimerRef.get()?.background = android.graphics.drawable.GradientDrawable().apply {
                                        shape = android.graphics.drawable.GradientDrawable.OVAL
                                        setColor(android.graphics.Color.parseColor("#10B981"))
                                    }
                                } catch (_: Throwable) {}
                            }
                        } else if (code == 400 && (body.contains("already accepted", true) || body.contains("expired", true) || body.contains("not found", true))) {
                            holdCancelRequested = true
                            mainHandler.post { tvSubRef.get()?.text = "❌ Taken / Expired ($code)" }
                        } else if (code == 429) {
                            mainHandler.post { tvSubRef.get()?.text = "⏳ Rate limit (429), waiting..." }
                        } else {
                            mainHandler.post { tvSubRef.get()?.text = "⏳ Waiting delivery... ($code)" }
                        }
                        Unit
                    }
                } catch (_: Throwable) {}

                if (succeeded) {
                    delay(2500L)
                    break
                }
                if (holdCancelRequested) break
                delay(200L)
            }
        } finally {
            if (activeHoldOrderId == orderIdNum) activeHoldOrderId = ""
            dismissHoldPillOnMain()
        }
    }
}
