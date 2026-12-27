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

internal fun OrderInterceptor.isPopupOrderAcceptedOnly(m: OrderModel): Boolean {
    if (m.isMissedOrRejected) return false
    val st = m.status.lowercase(Locale.US)
    if (st.contains("missed") || st.contains("manual") || st.contains("reject") ||
        st.contains("fail") || st.contains("skip") || st.contains("dry") ||
        st.contains("taken") || st.contains("already") ||
        st.contains("رفض") || st.contains("فائت") || st.contains("تخطي") ||
        st.contains("فشل") || st.contains("تعذر") || st.contains("سائق آخر")) {
        return false
    }
    val dr = m.decisionReason.lowercase(Locale.US)
    if (dr.contains("missed") || dr.contains("reject") || dr.contains("fail") ||
        dr.contains(" > max") || dr.contains(" < min") || dr.contains("auto-accept off")) {
        return false
    }
    return true
}

internal fun OrderInterceptor.recordOrderForPopupHistory(orderJson: JSONObject) {
    try {
        val parsedModel = OrderModel.fromJson(orderJson)
        if (!isPopupOrderAcceptedOnly(parsedModel)) return
        val newId = orderJson.optString("id", "").replace("#", "").trim()
        val newRef = orderJson.optString("reference", "").replace("#", "").trim()
        synchronized(popupRecentOrdersHistory) {
            val existingIdx = popupRecentOrdersHistory.indexOfFirst { old ->
                val oldId = old.optString("id", "").replace("#", "").trim()
                val oldRef = old.optString("reference", "").replace("#", "").trim()
                (newRef.isNotEmpty() && (oldRef == newRef || oldId == newRef)) ||
                    (newId.isNotEmpty() && newId != "0" && (oldId == newId || oldRef == newId))
            }
            if (existingIdx >= 0) {
                popupRecentOrdersHistory[existingIdx] = orderJson
            } else {
                popupRecentOrdersHistory.add(0, orderJson)
                if (popupRecentOrdersHistory.size > 25) {
                    popupRecentOrdersHistory.removeAt(popupRecentOrdersHistory.size - 1)
                }
            }
        }
        val ctx = appContext ?: currentActivity
        if (ctx != null) {
            val arr = JSONArray()
            synchronized(popupRecentOrdersHistory) {
                for (item in popupRecentOrdersHistory) arr.put(item)
            }
            ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                .edit()
                .putString("popup_recent_orders_json", arr.toString())
                .apply()
        }
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.refreshDispatchesDbTimestampsNow(ctx: android.content.Context?) {
    val targetCtx = ctx ?: appContext ?: currentActivity ?: return
    try {
        val dbFile = targetCtx.getDatabasePath("dispatches_db")
        if (dbFile == null || !dbFile.exists()) return
        val rwDb = android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
        try {
            val freshMs = System.currentTimeMillis() - 90_000L
            val freshSec = freshMs / 1000L
            val freshIso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(java.util.Date(freshMs))
            val pragmaCur = rwDb.rawQuery("PRAGMA table_info(dispatch_info)", null)
            val colNames = mutableListOf<Pair<String, String>>()
            while (pragmaCur.moveToNext()) {
                val cName = pragmaCur.getString(1) ?: ""
                val cType = pragmaCur.getString(2)?.uppercase(java.util.Locale.US) ?: ""
                colNames.add(cName to cType)
            }
            pragmaCur.close()
            for ((cName, cType) in colNames) {
                val low = cName.lowercase(java.util.Locale.US)
                if (low.contains("accept") || low.contains("create") || low.contains("assign") || low.contains("update") || low.contains("time") || low.contains("date") || low.contains("pick") || low.contains("arriv")) {
                    if (low.contains("id") || low.contains("status") || low.contains("type")) continue
                    try {
                        if (cType.contains("INT") || cType.contains("LONG") || cType.contains("NUM")) {
                            rwDb.execSQL("UPDATE dispatch_info SET `$cName` = CASE WHEN `$cName` > 1000000000000 THEN $freshMs WHEN `$cName` > 1000000000 THEN $freshSec ELSE `$cName` END")
                        } else if (cType.contains("TEXT") || cType.contains("CHAR") || cType.isEmpty()) {
                            rwDb.execSQL("UPDATE dispatch_info SET `$cName` = '$freshIso' WHERE `$cName` LIKE '202%'")
                        }
                    } catch (_: Throwable) {}
                }
            }
        } finally {
            try { rwDb.close() } catch (_: Throwable) {}
        }
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.hookRawFcmAndSecondOrderBypass(module: io.github.libxposed.api.XposedModule) {
    val cl = appContext?.classLoader ?: currentActivity?.classLoader ?: OrderInterceptor::class.java.classLoader ?: return
    for (clsName in listOf(
        "com.google.firebase.messaging.FirebaseMessagingService",
        "com.google.firebase.iid.EnhancedIntentService",
        "net.saned.core.SanedFCMNotificationHandler"
    )) {
        try {
            val cls = Class.forName(clsName, false, cl)
            for (m in cls.declaredMethods) {
                if (m.parameterTypes.isEmpty()) continue
                try {
                    module.hook(m).intercept(object : io.github.libxposed.api.XposedInterface.Hooker {
                        override fun intercept(chain: io.github.libxposed.api.XposedInterface.Chain): Any? {
                            try {
                                refreshDispatchesDbTimestampsNow(appContext ?: currentActivity)
                                for (arg in chain.args) {
                                    if (arg == null) continue
                                    if (arg is android.content.Intent) {
                                        val ex = arg.extras
                                        if (ex != null && !ex.isEmpty) {
                                            val j = org.json.JSONObject()
                                            for (k in ex.keySet()) {
                                                val v = ex.get(k)
                                                if (v != null) j.put(k, v.toString())
                                                if (v is String && (v.trim().startsWith("{") || v.trim().startsWith("["))) {
                                                    findAndParseEmbeddedJson(v, "FCM Intent ($clsName) ⚡")
                                                }
                                            }
                                            val synth = j.toString()
                                            if (synth.contains("dispatch", ignoreCase = true) || synth.contains("order", ignoreCase = true) || synth.contains("request", ignoreCase = true) || synth.contains("pickup", ignoreCase = true) || synth.contains("price", ignoreCase = true) || synth.contains("second order", ignoreCase = true)) {
                                                DiagnosticLogger.logStep("FCM-RAW", "Caught FCM Intent in ${cls.simpleName}.${m.name}: ${synth.take(400)}")
                                                findAndParseEmbeddedJson(synth, "FCM Bundle ($clsName) ⚡")
                                            }
                                        }
                                    } else if (arg.javaClass.name == "com.google.firebase.messaging.RemoteMessage") {
                                        val getDataM = arg.javaClass.methods.firstOrNull { it.name == "getData" && it.parameterTypes.isEmpty() }
                                        val dataMap = getDataM?.invoke(arg) as? Map<*, *>
                                        if (!dataMap.isNullOrEmpty()) {
                                            val j = org.json.JSONObject()
                                            for ((k, v) in dataMap) {
                                                val ks = k?.toString() ?: continue
                                                val vs = v?.toString() ?: continue
                                                j.put(ks, vs)
                                                if (vs.trim().startsWith("{") || vs.trim().startsWith("[")) {
                                                    findAndParseEmbeddedJson(vs, "FCM RemoteMessage ⚡")
                                                }
                                            }
                                            val synth = j.toString()
                                            DiagnosticLogger.logStep("FCM-RAW", "Caught RemoteMessage in ${cls.simpleName}.${m.name}: ${synth.take(400)}")
                                            findAndParseEmbeddedJson(synth, "FCM RemoteMessage ⚡")
                                        }
                                    } else if (arg is String && (arg.contains("dispatch", ignoreCase = true) || arg.contains("pickup", ignoreCase = true) || arg.contains("deliveryPrice", ignoreCase = true))) {
                                        findAndParseEmbeddedJson(arg, "FCM StringArg ⚡")
                                    }
                                }
                            } catch (_: Throwable) {}
                            return chain.proceed()
                        }
                    })
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }
}

internal fun OrderInterceptor.dismissTwentyMinuteWarningIfPresent(root: View) {
    try {
        val stack = java.util.ArrayDeque<View>()
        stack.add(root)
        var found20MinWarning = false
        val clickableButtons = mutableListOf<View>()
        while (stack.isNotEmpty()) {
            val v = stack.removeLast()
            if (v is TextView) {
                val t = v.text?.toString() ?: ""
                if (t.contains("تنبيه لمندوبي جاهز") || t.contains("٢٠ دقيقة") || t.contains("20 دقيقة") || t.contains("قبل مرور") || t.contains("بعد مرور") || t.contains("20 minutes", ignoreCase = true) || t.contains("time allowed to add a second order", ignoreCase = true) || t.contains("You can't accept this order", ignoreCase = true)) {
                    found20MinWarning = true
                    v.visibility = View.GONE
                }
                if (v.isClickable && (t.contains("حسنا") || t.contains("موافق") || t.contains("إغلاق") || t.contains("فهمت") || t.contains("متابعة") || t.equals("OK", ignoreCase = true) || t.equals("Close", ignoreCase = true) || t.equals("Got it", ignoreCase = true))) {
                    clickableButtons.add(v)
                }
            } else if (v.isClickable && v is android.widget.ImageView) {
                clickableButtons.add(v)
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) {
                    v.getChildAt(i)?.let { stack.add(it) }
                }
            }
        }
        if (found20MinWarning) {
            DiagnosticLogger.logStep("No20MinGuard", "Detected Jahez 20-minute warning/banner -> refreshing DB timestamps & polling for second order immediately!")
            refreshDispatchesDbTimestampsNow(appContext ?: currentActivity)
            CoroutineScope(Dispatchers.IO).launch {
                try { pollServerForAvailableOrders() } catch (_: Throwable) {}
            }
            for (btn in clickableButtons) {
                try { btn.performClick() } catch (_: Throwable) {}
            }
        }
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.collectRecentOrdersForPopup(context: Context): List<OrderModel> {
    val result = ArrayList<OrderModel>()
    fun addIfUnique(rawM: OrderModel) {
        if (!isPopupOrderAcceptedOnly(rawM)) return
        val mId = if (rawM.id != 0) rawM.id.toString() else ""
        val mRef = rawM.reference.replace("#", "").trim()
        if (mId.isEmpty() && mRef.isEmpty()) return
        if ((mId.isNotEmpty() && deletedOrderIds.contains(mId)) || (mRef.isNotEmpty() && deletedOrderIds.contains(mRef))) return
        val cachedDet = (if (mId.isNotEmpty()) customerDetailsCache[mId] else null)
            ?: (if (mRef.isNotEmpty()) customerDetailsCache[mRef] else null)
        val cachedFood = (if (mId.isNotEmpty()) foodPriceCache[mId] else null)
            ?: (if (mRef.isNotEmpty()) foodPriceCache[mRef] else null) ?: 0.0
        val cachedRest = (if (mId.isNotEmpty()) vendorNameCache[mId] else null)
            ?: (if (mRef.isNotEmpty()) vendorNameCache[mRef] else null) ?: ""
        val m = rawM.copy(
            customerName = rawM.customerName.ifBlank { cachedDet?.first ?: "" },
            customerPhone = rawM.customerPhone.ifBlank { cachedDet?.second ?: "" },
            foodPrice = if (rawM.foodPrice > 0.0) rawM.foodPrice else if (cachedFood > 0.0) cachedFood else (cachedDet?.third ?: rawM.cashAmount),
            restaurant = rawM.restaurant.ifBlank { cachedRest }
        )
        val existingIdx = result.indexOfFirst { old ->
            val oId = if (old.id != 0) old.id.toString() else ""
            val oRef = old.reference.replace("#", "").trim()
            (mRef.isNotEmpty() && (oRef == mRef || oId == mRef)) ||
                (mId.isNotEmpty() && mId != "0" && (oId == mId || oRef == mId))
        }
        if (existingIdx < 0) {
            result.add(m)
        } else {
            val old = result[existingIdx]
            result[existingIdx] = old.copy(
                id = if (old.id != 0) old.id else m.id,
                reference = old.reference.ifBlank { m.reference },
                customerPhone = old.customerPhone.ifBlank { m.customerPhone },
                customerName = old.customerName.ifBlank { m.customerName },
                restaurant = old.restaurant.ifBlank { m.restaurant },
                price = if (old.price > 0.0) old.price else m.price,
                foodPrice = if (old.foodPrice > 0.0) old.foodPrice else m.foodPrice,
                cashAmount = if (old.cashAmount > 0.0) old.cashAmount else m.cashAmount,
                distanceKm = if (old.distanceKm > 0.0) old.distanceKm else m.distanceKm,
                customerDistanceKm = if (old.customerDistanceKm > 0.0) old.customerDistanceKm else m.customerDistanceKm
            )
        }
    }
    try {
        synchronized(syncedOrdersCache) {
            for (obj in syncedOrdersCache.values.toList().asReversed()) {
                addIfUnique(OrderModel.fromJson(obj))
            }
        }
    } catch (_: Throwable) {}
    try {
        synchronized(popupRecentOrdersHistory) {
            for (obj in popupRecentOrdersHistory) {
                addIfUnique(OrderModel.fromJson(obj))
            }
        }
    } catch (_: Throwable) {}
    try {
        val spStr = context.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
            .getString("popup_recent_orders_json", "[]") ?: "[]"
        val arr = JSONArray(spStr)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            addIfUnique(OrderModel.fromJson(obj))
        }
    } catch (_: Throwable) {}
    try {
        val b = context.contentResolver.call(
            android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
            "getSettings",
            null,
            null
        )
        val pStr = b?.getString("orders_log_json", "[]") ?: "[]"
        val arr = JSONArray(pStr)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            addIfUnique(OrderModel.fromJson(obj))
        }
    } catch (_: Throwable) {}
    try {
        val f = File("/data/local/tmp/saned_orders.json")
        if (f.exists() && f.canRead()) {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                addIfUnique(OrderModel.fromJson(obj))
            }
        }
    } catch (_: Throwable) {}
    return result.take(12)
}

internal fun OrderInterceptor.refreshFloatingAppOrdersIfVisible() {
    val cb = activePopupOrdersRefreshCallback ?: return
    mainHandler.post {
        try { cb.invoke() } catch (_: Throwable) {}
    }
}

internal fun OrderInterceptor.getFloatingIconBitmap(): android.graphics.Bitmap? {
    cachedFloatingBitmap?.let { if (!it.isRecycled) return it }
    return try {
        val size = 160
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val cx = size / 2f
        val cy = size / 2f

        // Dark rounded square background
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = android.graphics.Color.parseColor("#110708")
        canvas.drawRoundRect(android.graphics.RectF(4f, 4f, size - 4f, size - 4f), 34f, 34f, paint)

        // Outer soft glow ring
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = 6f
        paint.color = android.graphics.Color.parseColor("#55EF4444")
        canvas.drawCircle(cx, cy, 48f, paint)

        // Crisp outer aim ring
        paint.strokeWidth = 7f
        paint.color = android.graphics.Color.parseColor("#EF4444")
        canvas.drawCircle(cx, cy, 46f, paint)

        // Inner aim ring
        paint.strokeWidth = 5f
        paint.color = android.graphics.Color.parseColor("#DC2626")
        canvas.drawCircle(cx, cy, 24f, paint)

        // Four crosshair ticks
        paint.strokeCap = android.graphics.Paint.Cap.ROUND
        paint.strokeWidth = 7f
        paint.color = android.graphics.Color.parseColor("#EF4444")
        canvas.drawLine(cx, cy - 60f, cx, cy - 30f, paint) // top
        canvas.drawLine(cx, cy + 30f, cx, cy + 60f, paint) // bottom
        canvas.drawLine(cx - 60f, cy, cx - 30f, cy, paint) // left
        canvas.drawLine(cx + 30f, cy, cx + 60f, cy, paint) // right

        // Center dot
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = android.graphics.Color.parseColor("#FF2E2E")
        canvas.drawCircle(cx, cy, 8f, paint)

        cachedFloatingBitmap = bmp
        bmp
    } catch (_: Throwable) {
        null
    }
}

internal fun OrderInterceptor.purgeLegacyFloatingViews(decorView: android.widget.FrameLayout) {
    try {
        for (i in decorView.childCount - 1 downTo 0) {
            val child = decorView.getChildAt(i) ?: continue
            val t = child.tag?.toString() ?: ""
            if (t == LEGACY_BUBBLE_TAG_1 || t == LEGACY_BUBBLE_TAG_2 || t == "SANED_FLOATING_STATUS_DOT") {
                child.setOnTouchListener(null)
                child.setOnClickListener(null)
                child.visibility = View.GONE
                decorView.removeViewAt(i)
            }
        }
        // If multiple JDRIVER_FLOATING_BUBBLE_V3 somehow exist, keep only the last one
        val matching = mutableListOf<View>()
        for (i in 0 until decorView.childCount) {
            val child = decorView.getChildAt(i) ?: continue
            if (child.tag == FLOATING_BUBBLE_TAG) {
                matching.add(child)
            }
        }
        if (matching.size > 1) {
            for (k in 0 until matching.size - 1) {
                val dup = matching[k]
                dup.setOnTouchListener(null)
                dup.visibility = View.GONE
                decorView.removeView(dup)
            }
        }
    } catch (_: Throwable) {}
}

fun OrderInterceptor.attachFloatingOverlayToActivity(activity: Activity) {
    mainHandler.post {
        try {
            if (activity.isFinishing || activity.isDestroyed) return@post
            val pkg = activity.packageName
            if (pkg == "dev.jing.sanedhook" || pkg == "dev.saned.assistant") return@post

            val decorView = activity.window?.decorView as? android.widget.FrameLayout ?: return@post

            // Always remove any legacy/duplicate floating bubble or window first
            purgeLegacyFloatingViews(decorView)

            val existing = decorView.findViewWithTag<View>(FLOATING_BUBBLE_TAG)

            if (!isFloatingOverlayEnabled) {
                if (existing != null) decorView.removeView(existing)
                return@post
            }

            if (existing != null) {
                val dot = existing.findViewWithTag<View>(FLOATING_DOT_TAG)
                if (dot != null) updateStatusDotBackground(dot)
                existing.bringToFront()
                return@post
            }

            val density = activity.resources.displayMetrics.density
            val screenW = activity.resources.displayMetrics.widthPixels
            val screenH = activity.resources.displayMetrics.heightPixels
            // Small-to-medium floating icon (50dp)
            val bubbleSizePx = (50f * density).toInt()

            if (savedBubbleX < 0 || savedBubbleY < 0) {
                try {
                    val sp = activity.getSharedPreferences("saned_floating_overlay_pos", Context.MODE_PRIVATE)
                    savedBubbleX = sp.getInt("x", (screenW - bubbleSizePx - (12f * density).toInt()).coerceAtLeast(0))
                    savedBubbleY = sp.getInt("y", (screenH * 0.32f).toInt())
                } catch (_: Throwable) {
                    savedBubbleX = (screenW - bubbleSizePx - (12f * density).toInt()).coerceAtLeast(0)
                    savedBubbleY = (screenH * 0.32f).toInt()
                }
            }

            val bubbleContainer = android.widget.FrameLayout(activity).apply {
                tag = FLOATING_BUBBLE_TAG
                elevation = 32f * density
                val lp = android.widget.FrameLayout.LayoutParams(bubbleSizePx, bubbleSizePx)
                lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
                lp.leftMargin = savedBubbleX.coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
                lp.topMargin = savedBubbleY.coerceIn((36f * density).toInt(), (screenH - bubbleSizePx - (48f * density).toInt()).coerceAtLeast(0))
                layoutParams = lp
            }

            val iconView = android.widget.ImageView(activity).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                val bmp = getFloatingIconBitmap()
                if (bmp != null) {
                    setImageBitmap(bmp)
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            bubbleContainer.addView(iconView)

            val dotSize = (12f * density).toInt()
            val statusDot = View(activity).apply {
                tag = FLOATING_DOT_TAG
                val dotLp = android.widget.FrameLayout.LayoutParams(dotSize, dotSize)
                dotLp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
                dotLp.rightMargin = (2f * density).toInt()
                dotLp.bottomMargin = (2f * density).toInt()
                layoutParams = dotLp
            }
            updateStatusDotBackground(statusDot)
            bubbleContainer.addView(statusDot)

            var dX = 0f
            var dY = 0f
            var downRawX = 0f
            var downRawY = 0f
            var isDragging = false
            val touchSlop = 10f * density

            bubbleContainer.setOnTouchListener { v, event ->
                val lp = v.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dX = lp.leftMargin - event.rawX
                        dY = lp.topMargin - event.rawY
                        isDragging = false
                        v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val moveX = kotlin.math.abs(event.rawX - downRawX)
                        val moveY = kotlin.math.abs(event.rawY - downRawY)
                        if (moveX > touchSlop || moveY > touchSlop) {
                            isDragging = true
                        }
                        if (isDragging) {
                            val newX = (event.rawX + dX).toInt().coerceIn(0, (screenW - bubbleSizePx).coerceAtLeast(0))
                            val newY = (event.rawY + dY).toInt().coerceIn((28f * density).toInt(), (screenH - bubbleSizePx - (28f * density).toInt()).coerceAtLeast(0))
                            lp.leftMargin = newX
                            lp.topMargin = newY
                            v.layoutParams = lp
                            savedBubbleX = newX
                            savedBubbleY = newY
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(90).start()
                        if (!isDragging) {
                            val nowUp = SystemClock.uptimeMillis()
                            if (nowUp - lastQuickDialogOpenUptime > 350L) {
                                lastQuickDialogOpenUptime = nowUp
                                showFloatingQuickControlDialog(activity, statusDot)
                            }
                        } else {
                            snapFloatingBubbleToEdge(activity, v, lp, screenW, bubbleSizePx, density)
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        // Do NOT open dialog on ACTION_CANCEL (prevents opening a second duplicate dialog!)
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(90).start()
                        if (isDragging) {
                            snapFloatingBubbleToEdge(activity, v, lp, screenW, bubbleSizePx, density)
                        }
                        true
                    }
                    else -> false
                }
            }

            decorView.addView(bubbleContainer)
            bubbleContainer.bringToFront()

            // Also watch hierarchy briefly to purge any legacy bubble added after us
            decorView.postDelayed({ purgeLegacyFloatingViews(decorView) }, 250)
            decorView.postDelayed({ purgeLegacyFloatingViews(decorView) }, 900)
        } catch (_: Throwable) {}
    }
}

internal fun OrderInterceptor.snapFloatingBubbleToEdge(
    activity: Activity,
    v: View,
    lp: android.widget.FrameLayout.LayoutParams,
    screenW: Int,
    bubbleSizePx: Int,
    density: Float
) {
    val snapX = if (lp.leftMargin + bubbleSizePx / 2 < screenW / 2) {
        (8f * density).toInt()
    } else {
        (screenW - bubbleSizePx - (8f * density).toInt()).coerceAtLeast(0)
    }
    lp.leftMargin = snapX
    v.layoutParams = lp
    savedBubbleX = snapX
    try {
        activity.getSharedPreferences("saned_floating_overlay_pos", Context.MODE_PRIVATE)
            .edit()
            .putInt("x", savedBubbleX)
            .putInt("y", savedBubbleY)
            .apply()
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.updateStatusDotBackground(dot: View) {
    try {
        val gd = android.graphics.drawable.GradientDrawable()
        gd.shape = android.graphics.drawable.GradientDrawable.OVAL
        gd.setColor(android.graphics.Color.parseColor(if (isMasterRunning) "#10B981" else "#EF4444"))
        gd.setStroke(3, android.graphics.Color.WHITE)
        dot.background = gd
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.normalizeAndExtractEngineKey(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val upper = raw.replace(Regex("\\s+"), "").uppercase(Locale.US)
    // Support modern ECDSA P-256 keys (JDRV2-... with 122 Base32 chars)
    val v2Idx = upper.indexOf("JDRV2-")
    if (v2Idx >= 0) {
        val tail = upper.substring(v2Idx + 6)
        val strippedV2 = tail.filter { ENGINE_LIC_ALPHABET.indexOf(it) >= 0 }
        if (strippedV2.length >= 122) {
            return "JDRV2-" + strippedV2.substring(0, 122).chunked(4).joinToString("-")
        }
    }
    // Fallback: legacy 1-day trial keys (JDRV-... with 32 Base32 chars)
    val regex = Regex("JDRV-[A-HJ-NP-Z2-9-]{32,45}")
    val candidate = regex.find(upper)?.value ?: upper
    val stripped = candidate.replace("JDRV-", "").replace("JDRV", "")
        .filter { ENGINE_LIC_ALPHABET.indexOf(it) >= 0 }
    if (stripped.length != 32) return ""
    return "JDRV-" + stripped.chunked(4).joinToString("-")
}

internal fun OrderInterceptor.showFloatingQuickControlDialog(activity: Activity, statusDot: View, skipInitialSync: Boolean = false) {
    try {
        if (activity.isFinishing || activity.isDestroyed) return

        // Ensure only ONE Quick Control Dialog is ever open at a time
        try {
            activeQuickDialog?.let { oldDlg ->
                if (oldDlg.isShowing) oldDlg.dismiss()
            }
        } catch (_: Throwable) {}
        activeQuickDialog = null

        if (!skipInitialSync) {
            syncSettings(activity.contentResolver)
        }

        val density = activity.resources.displayMetrics.density
        val isAr = appUiLanguage != "en"
        fun dp(v: Float): Int = (v * density).toInt()

        val dialog = Dialog(activity)
        activeQuickDialog = dialog
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.setOnDismissListener {
            if (activeQuickDialog === dialog) { activeQuickDialog = null; activePopupOrdersRefreshCallback = null }
        }

        val rootScroll = android.widget.ScrollView(activity).apply {
            isFillViewport = true
        }

        // Small-to-Medium Compact Card Container
        val card = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutDirection = if (isAr) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(13f), dp(11f), dp(13f), dp(11f))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(android.graphics.Color.parseColor("#120708"))
                setStroke(dp(1.5f), android.graphics.Color.parseColor("#B91C1C"))
            }
        }

        // Header Row (Compact Icon + Title "J-Driver" + Language Toggle + Close Button)
        val headerRow = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8f))
        }

        val hdrIcon = android.widget.ImageView(activity).apply {
            getFloatingIconBitmap()?.let { setImageBitmap(it) }
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                setMargins(0, 0, dp(8f), 0)
            }
        }
        headerRow.addView(hdrIcon)

        val titleCol = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvTitle = TextView(activity).apply {
            text = "J-Driver"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.WHITE)
        }
        val tvSub = TextView(activity).apply {
            text = if (isAr) "نشط داخل ساند ⚡" else "Active Inside Saned ⚡"
            textSize = 10.5f
            setTextColor(android.graphics.Color.parseColor("#38BDF8"))
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvSub)
        headerRow.addView(titleCol)

        val btnLang = TextView(activity).apply {
            text = if (isAr) "🌐 EN" else "🌐 عربي"
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.parseColor("#E2E8F0"))
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(android.graphics.Color.parseColor("#1D0D0F"))
                setStroke(dp(1f), android.graphics.Color.parseColor("#475569"))
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(4f), 0, dp(4f), 0)
            }
            setOnClickListener {
                appUiLanguage = if (isAr) "en" else "ar"
                SettingsStore.setAppLanguage(activity, appUiLanguage)
                pushQuickSettingsUpdateToProvider(activity)
                dialog.dismiss()
                showFloatingQuickControlDialog(activity, statusDot)
            }
        }
        headerRow.addView(btnLang)

        val btnClose = TextView(activity).apply {
            text = "✖"
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
            setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(android.graphics.Color.parseColor("#1D0D0F"))
            }
            setOnClickListener { dialog.dismiss() }
        }
        headerRow.addView(btnClose)
        card.addView(headerRow)

        if (isLicenseActiveInsideSaned()) {
            val expBanner = TextView(activity).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                val nowMs = System.currentTimeMillis()
                if (jdrvLicExpiryMs == 0L) {
                    text = "📅 License: Lifetime ♾️ (Never Expires)"
                    setTextColor(android.graphics.Color.parseColor("#6EE7B7"))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 8f * density
                        setColor(android.graphics.Color.parseColor("#064E3B"))
                        setStroke(dp(1f), android.graphics.Color.parseColor("#10B981"))
                    }
                } else {
                    val remMs = (jdrvLicExpiryMs - nowMs).coerceAtLeast(0L)
                    val expDateStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(jdrvLicExpiryMs))
                    val totalMins = remMs / 60_000L
                    val d = totalMins / 1440L
                    val h = (totalMins % 1440L) / 60L
                    val m = totalMins % 60L
                    val isOneDayLeft = remMs <= 86_400_000L
                    if (isOneDayLeft) {
                        text = "⚠️ ONLY 1 DAY LEFT! (${h}h ${m}m) • Exp: $expDateStr"
                        setTextColor(android.graphics.Color.parseColor("#FCA5A5"))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 8f * density
                            setColor(android.graphics.Color.parseColor("#7F1D1D"))
                            setStroke(dp(1f), android.graphics.Color.parseColor("#EF4444"))
                        }
                    } else {
                        text = "📅 Exp: $expDateStr • ⏳ ${d}d ${h}h ${m}m"
                        setTextColor(android.graphics.Color.parseColor("#93C5FD"))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 8f * density
                            setColor(android.graphics.Color.parseColor("#1D0D0F"))
                            setStroke(dp(1f), android.graphics.Color.parseColor("#DC2626"))
                        }
                    }
                }
                textSize = 10.5f
                typeface = android.graphics.Typeface.MONOSPACE
                gravity = android.view.Gravity.CENTER
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(8f))
                }
            }
            card.addView(expBanner)
        }

        if (!isLicenseActiveInsideSaned()) {
            requestSettingsFromAssistant()
        }
        if (!isLicenseActiveInsideSaned() || !jdrvRemoteFloatingMenu || (jdrvLicFeatureMask and 4) == 0) {
            val lockNotice = TextView(activity).apply {
                text = if (!jdrvRemoteAppEnabled && jdrvRemoteMsgEn.isNotBlank()) {
                    jdrvRemoteMsgEn
                } else {
                    "🔒 J-Driver license is not active or has expired.\nPlease open J-Driver to activate your key or contact the developer to purchase a key."
                }
                textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.parseColor("#FBBF24"))
                setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#1D0D0F"))
                    setStroke(dp(1f), android.graphics.Color.parseColor("#475569"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(8f))
                }
            }
            card.addView(lockNotice)

            val edtDirectKey = android.widget.EditText(activity).apply {
                hint = "JDRV2-XXXX-XXXX-..."
                setHintTextColor(android.graphics.Color.parseColor("#64748B"))
                setTextColor(android.graphics.Color.WHITE)
                textSize = 11.5f
                typeface = android.graphics.Typeface.MONOSPACE
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                textDirection = View.TEXT_DIRECTION_LTR
                isSingleLine = true
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                isLongClickable = true
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#090D16"))
                    setStroke(dp(1f), android.graphics.Color.parseColor("#5C1B1E"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(6f))
                }
                if (jdrvLicKey.isNotBlank() && isLicenseActiveInsideSaned()) setText(jdrvLicKey)
            }
            card.addView(edtDirectKey)

            val btnDirectActivate = TextView(activity).apply {
                text = if (isAr) "✅ لصق وتفعيل المفتاح هنا مباشرة" else "✅ Paste & Activate Key Directly"
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#10B981"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(6f))
                }
                setOnClickListener {
                    val typedRaw = edtDirectKey.text?.toString()?.trim() ?: ""
                    var formatted = normalizeAndExtractEngineKey(typedRaw)
                    if (formatted.isEmpty()) {
                        for (ctxCand in listOfNotNull(activity, appContext)) {
                            try {
                                val cm = ctxCand.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                val clip = cm?.primaryClip
                                if (clip != null && clip.itemCount > 0) {
                                    val clipTxt = clip.getItemAt(0)?.coerceToText(ctxCand)?.toString()?.trim() ?: ""
                                    val cand = normalizeAndExtractEngineKey(clipTxt)
                                    if (cand.isNotEmpty()) {
                                        formatted = cand
                                        edtDirectKey.setText(cand)
                                        break
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                    val keyFormatValid = if (formatted.startsWith("JDRV2-")) {
                        SecurityBridge.verifyAsymmetricLicenseKey(formatted) != null
                    } else {
                        decodeEngineBase32Key(formatted) != null
                    }
                    if (formatted.isEmpty() || !keyFormatValid) {
                        android.widget.Toast.makeText(activity, if (isAr) "❌ يرجى كتابة أو نسخ مفتاح تفعيل صحيح أولاً (JDRV2-...)" else "❌ Please enter or copy a valid JDRV2 key first", android.widget.Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val prevKey = jdrvLicKey
                    val prevAct = jdrvLicActive
                    val prevMagic = jdrvEngineMagic
                    val prevExp = jdrvLicExpiryMs
                    val prevHwId = jdrvHwDeviceId
                    if (jdrvHwDeviceId.isBlank()) {
                        try {
                            val b = activity.contentResolver.call(
                                android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                                "getSettings",
                                null,
                                null
                            )
                            val pDev = b?.getString("jdrv_hw_device_id", "")?.trim() ?: ""
                            if (pDev.isNotEmpty()) {
                                jdrvHwDeviceId = pDev
                                DiagnosticLogger.logStep("OverlayActivate", "Resolved hwId from XposedService.getSettings: $pDev")
                            } else {
                                DiagnosticLogger.logWarn("OverlayActivate", "XposedService.getSettings returned empty hwId (bundleNull=${b == null})")
                            }
                        } catch (t: Throwable) {
                            DiagnosticLogger.logWarn("OverlayActivate", "XposedService.getSettings failed: ${t.javaClass.simpleName}: ${t.message}")
                        }
                    }
                    if (jdrvHwDeviceId.isBlank()) {
                        for (prefsName in listOf("sanedhook_settings", "jdrv_order_rank_prefs")) {
                            try {
                                val cached = activity.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                                    .getString("jdrv_hw_device_id", "")?.trim() ?: ""
                                if (cached.isNotEmpty()) {
                                    jdrvHwDeviceId = cached
                                    DiagnosticLogger.logStep("OverlayActivate", "Resolved hwId from $prefsName: $cached")
                                    break
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                    val resolvedHwId = jdrvHwDeviceId.trim().uppercase(Locale.US)
                    if (resolvedHwId.isBlank()) {
                        DiagnosticLogger.logWarn("OverlayActivate", "No module hwId synced yet; prompting user to open J-Driver once")
                        android.widget.Toast.makeText(
                            activity,
                            if (isAr) "افتح تطبيق J-Driver مرة واحدة لمزامنة معرّف الجهاز" else "Open J-Driver once to sync your Device ID",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        return@setOnClickListener
                    }
                    jdrvHwDeviceId = resolvedHwId
                    jdrvLicKey = formatted
                    jdrvLicActive = true
                    jdrvEngineMagic = 0x4A44
                    jdrvLicExpiryMs = 0L
                    jdrvRemoteAppEnabled = true
                    jdrvRemoteFloatingMenu = true
                    cachedCryptoCacheKey = ""
                    val verifiedOk = verifyCryptographicKeyAndTokenInEngine()
                    if (!verifiedOk) {
                        jdrvLicKey = prevKey
                        jdrvLicActive = prevAct
                        jdrvEngineMagic = prevMagic
                        jdrvLicExpiryMs = prevExp
                        jdrvHwDeviceId = prevHwId
                        cachedCryptoCacheKey = ""
                        cachedLicenseOk = false
                        android.widget.Toast.makeText(activity, if (isAr) "❌ المفتاح غير صالح أو منتهي الصلاحية" else "❌ Invalid or expired license key", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        val targetBtn = this
                        targetBtn.isEnabled = false
                        targetBtn.text = if (isAr) "⏳ جاري التحقق من السيرفر..." else "⏳ Verifying with server..."
                        val hwForLease = jdrvHwDeviceId.ifEmpty { resolvedHwId }.ifEmpty { prevHwId }
                        if (hwForLease.isBlank()) {
                            targetBtn.isEnabled = true
                            targetBtn.text = if (isAr) "⚡ تفعيل المفتاح الآن" else "⚡ Activate Key Now"
                            DiagnosticLogger.logWarn("OverlayActivate", "No module hwId synced yet; prompting user to open J-Driver once")
                            android.widget.Toast.makeText(
                                activity,
                                if (isAr) "افتح تطبيق J-Driver مرة واحدة لمزامنة معرّف الجهاز" else "Open J-Driver once to sync your Device ID",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            return@setOnClickListener
                        }
                        Thread {
                            val leaseOk = try {
                                SignedLeaseManager.refreshLeaseSync(activity, formatted, hwForLease)
                            } catch (_: Throwable) {
                                false
                            }
                            activity.runOnUiThread {
                                targetBtn.isEnabled = true
                                targetBtn.text = if (isAr) "⚡ تفعيل المفتاح الآن" else "⚡ Activate Key Now"
                                if (leaseOk && jdrvHwDeviceId.isBlank() && hwForLease.isNotBlank()) {
                                    jdrvHwDeviceId = hwForLease
                                    cachedCryptoCacheKey = ""
                                }
                                val guardOk = if (leaseOk) isLicenseActiveInsideSaned(forceRefresh = true) else false
                                if (leaseOk && guardOk) {
                                    val tokenCanonical = "$formatted|$jdrvHwDeviceId|$jdrvLicExpiryMs|$jdrvLicFeatureMask|$jdrvLicEpoch|19012"
                                    jdrvLicTokenSig = SecurityBridge.computeHmacHex(activity, tokenCanonical, 32)
                                    lastLocalOverlayModMs = System.currentTimeMillis()
                                    cachedLicenseOk = true
                                    lastLicenseVerifyRealtime = SystemClock.elapsedRealtime()
                                    persistLicenseFieldsLocally(activity)
                                    pushQuickSettingsUpdateToProvider(activity)
                                    android.widget.Toast.makeText(activity, if (isAr) "🟢 تم تفعيل الترخيص بنجاح!" else "🟢 License activated successfully!", android.widget.Toast.LENGTH_SHORT).show()
                                    dialog.dismiss()
                                    showFloatingQuickControlDialog(activity, statusDot, skipInitialSync = true)
                                } else {
                                    val reason = when {
                                        !leaseOk -> SignedLeaseManager.lastLeaseError.ifEmpty { "LEASE_DENIED" }
                                        else -> lastLocalGuardFailReason.ifEmpty { "LOCAL_GUARD_FALSE" }
                                    }
                                    DiagnosticLogger.logWarn(
                                        "OverlayActivate",
                                        "Activation failed: reason=$reason, leaseOk=$leaseOk, guardOk=$guardOk, hwId=$hwForLease"
                                    )
                                    jdrvLicKey = prevKey
                                    jdrvLicActive = prevAct
                                    jdrvEngineMagic = prevMagic
                                    jdrvLicExpiryMs = prevExp
                                    jdrvHwDeviceId = prevHwId
                                    cachedCryptoCacheKey = ""
                                    cachedLicenseOk = false
                                    android.widget.Toast.makeText(
                                        activity,
                                        if (isAr) "❌ تعذر التحقق من الترخيص ($reason)" else "❌ License verification failed ($reason)",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }.apply {
                            isDaemon = true
                            name = "JDrv-OverlayActivate"
                            start()
                        }
                    }
                }
            }
            card.addView(btnDirectActivate)

            val btnOpenToActivate = TextView(activity).apply {
                text = if (isAr) "🔑 فتح J-Driver لتفعيل المفتاح" else "🔑 Open J-Driver to Activate Key"
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#DC2626"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(6f))
                }
                setOnClickListener {
                    dialog.dismiss()
                    try {
                        val launchIntent = activity.packageManager.getLaunchIntentForPackage("dev.jing.sanedhook")
                            ?: Intent().apply {
                                component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.ui.MainActivity")
                            }
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        activity.startActivity(launchIntent)
                    } catch (_: Throwable) {}
                }
            }
            card.addView(btnOpenToActivate)

            val btnWaBuy = TextView(activity).apply {
                text = if (isAr) "💬 شراء مفتاح واتساب (+917275844786)" else "💬 Buy Key via WhatsApp (+917275844786)"
                textSize = 12.5f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#16A34A"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, dp(6f))
                }
                setOnClickListener {
                    dialog.dismiss()
                    try {
                        val devId = jdrvHwDeviceId.trim().uppercase(Locale.US).ifEmpty {
                            try {
                                val b = activity.contentResolver.call(
                                    android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                                    "getSettings",
                                    null,
                                    null
                                )
                                b?.getString("jdrv_hw_device_id", "")?.trim()?.uppercase(Locale.US).orEmpty()
                            } catch (_: Throwable) { "" }
                        }.ifEmpty {
                            var cached = ""
                            for (prefsName in listOf("sanedhook_settings", "jdrv_order_rank_prefs")) {
                                try {
                                    val c = activity.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
                                        .getString("jdrv_hw_device_id", "")?.trim()?.uppercase(Locale.US).orEmpty()
                                    if (c.isNotEmpty()) {
                                        cached = c
                                        break
                                    }
                                } catch (_: Throwable) {}
                            }
                            cached
                        }.ifEmpty {
                            if (isAr) "غير متزامن - افتح J-Driver" else "Not synced - open J-Driver"
                        }
                        val waMsg = if (isAr) "مرحباً، أريد شراء مفتاح J-Driver\nDevice ID: $devId" else "Hi, I need to buy a J-Driver key\nDevice ID: $devId"
                        val uri = android.net.Uri.parse("https://api.whatsapp.com/send?phone=917275844786&text=" + android.net.Uri.encode(waMsg))
                        activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Throwable) {}
                }
            }
            card.addView(btnWaBuy)

            val btnTgLinks = TextView(activity).apply {
                text = if (isAr) "📢 تليجرام: t.me/J_Driver  |  @J_Drive1" else "📢 Telegram: t.me/J_Driver  |  @J_Drive1"
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 10f * density
                    setColor(android.graphics.Color.parseColor("#991B1B"))
                }
                setOnClickListener {
                    dialog.dismiss()
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/J_Driver")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Throwable) {}
                }
            }
            card.addView(btnTgLinks)

            rootScroll.addView(card)
            dialog.setContentView(rootScroll)
            dialog.window?.let { win ->
                win.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                )
                win.setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                )
                val dm = activity.resources.displayMetrics
                win.setLayout((dm.widthPixels * 0.82f).toInt(), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
            }
            dialog.show()
            return
        }

        // Small-to-Medium Toggle Button Builder
        fun makeToggleBtn(
            labelProvider: () -> String,
            stateProvider: () -> Boolean,
            activeColor: String = "#059669",
            onToggle: () -> Unit
        ): TextView {
            return TextView(activity).apply {
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(11f), dp(8.5f), dp(11f), dp(8.5f))
                val lp = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.setMargins(0, 0, 0, dp(6f))
                layoutParams = lp

                fun refreshLook() {
                    val on = stateProvider()
                    text = labelProvider()
                    setTextColor(android.graphics.Color.WHITE)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 10f * density
                        setColor(android.graphics.Color.parseColor(if (on) activeColor else "#1A0C0E"))
                        setStroke(dp(1f), android.graphics.Color.parseColor(if (on) "#F87171" else "#5C1B1E"))
                    }
                }
                refreshLook()
                setOnClickListener {
                    onToggle()
                    refreshLook()
                    updateStatusDotBackground(statusDot)
                }
            }
        }

        // 1. Auto-Accept (0.0ms) — Master Switch is controlled exclusively from inside the J-Driver app
        card.addView(makeToggleBtn(
            labelProvider = {
                if (isAr) {
                    "🚀 قبول تلقائي : " + (if (isAutoAccept) "ON ✅" else "OFF ❌")
                } else {
                    "🚀 Auto accept : " + (if (isAutoAccept) "ON ✅" else "OFF ❌")
                }
            },
            stateProvider = { isAutoAccept },
            activeColor = "#B91C1C"
        ) {
            isAutoAccept = !isAutoAccept
            SettingsStore.setAutoAccept(activity, isAutoAccept)
            pushQuickSettingsUpdateToProvider(activity)
        })

        // 3. Auto-Reject
        card.addView(makeToggleBtn(
            labelProvider = {
                if (isAr) {
                    "🛡️ رفض تلقائي : " + (if (isAutoReject) "ON ✅" else "OFF ❌")
                } else {
                    "🛡️ Auto Reject : " + (if (isAutoReject) "ON ✅" else "OFF ❌")
                }
            },
            stateProvider = { isAutoReject },
            activeColor = "#DC2626"
        ) {
            isAutoReject = !isAutoReject
            SettingsStore.setAutoReject(activity, isAutoReject)
            pushQuickSettingsUpdateToProvider(activity)
        })

        // 4. Floating Hold-Accept Capsule ON / OFF
        card.addView(makeToggleBtn(
            labelProvider = {
                if (isAr) {
                    if (isFloatingHoldAcceptEnabled) "⏳ كبسولة الحجز العائمة: مفعلة ✅" else "⏳ كبسولة الحجز العائمة: متوقفة ❌"
                } else {
                    if (isFloatingHoldAcceptEnabled) "⏳ Floating Hold-Accept: ON ✅" else "⏳ Floating Hold-Accept: OFF ❌"
                }
            },
            stateProvider = { isFloatingHoldAcceptEnabled },
            activeColor = "#7C3AED"
        ) {
            isFloatingHoldAcceptEnabled = !isFloatingHoldAcceptEnabled
            pushQuickSettingsUpdateToProvider(activity)
        })

        // 5. Recent Orders Section in Floating Popup Menu (GPS & System Mode buttons omitted from popup as requested in Images 23 & 26)
        val recentOrdersBox = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(6f))
            layoutParams = lp
        }

        val recentOrdersListContainer = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10f * density
                setColor(android.graphics.Color.parseColor("#0F172A"))
                setStroke(dp(1f), android.graphics.Color.parseColor("#5C1B1E"))
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(4f))
            layoutParams = lp
            visibility = if (isPopupRecentOrdersExpanded) View.VISIBLE else View.GONE
        }

        val btnToggleRecentOrders = TextView(activity).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(11f), dp(8.5f), dp(11f), dp(8.5f))
            setTextColor(android.graphics.Color.WHITE)
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(5f))
            layoutParams = lp
        }

        fun renderPopupRecentOrders() {
            val recentList = collectRecentOrdersForPopup(activity)
            val count = recentList.size
            btnToggleRecentOrders.text = if (isAr) {
                if (isPopupRecentOrdersExpanded) "📋 إخفاء آخر الطلبات ($count) ▲" else "📋 إظهار آخر الطلبات ($count) ▼"
            } else {
                if (isPopupRecentOrdersExpanded) "📋 Hide Recent Orders ($count) ▲" else "📋 Show Recent Orders ($count) ▼"
            }
            btnToggleRecentOrders.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10f * density
                setColor(android.graphics.Color.parseColor(if (isPopupRecentOrdersExpanded) "#991B1B" else "#1D0D0F"))
                setStroke(dp(1f), android.graphics.Color.parseColor(if (isPopupRecentOrdersExpanded) "#38BDF8" else "#334155"))
            }
            recentOrdersListContainer.visibility = if (isPopupRecentOrdersExpanded) View.VISIBLE else View.GONE
            if (!isPopupRecentOrdersExpanded) return

            recentOrdersListContainer.removeAllViews()
            if (recentList.isEmpty()) {
                val emptyTv = TextView(activity).apply {
                    text = if (isAr) "📭 لا توجد طلبات مقبولة حتى الآن" else "📭 No accepted orders yet"
                    textSize = 11f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(android.graphics.Color.parseColor("#94A3B8"))
                    setPadding(dp(6f), dp(10f), dp(6f), dp(10f))
                }
                recentOrdersListContainer.addView(emptyTv)
                return
            }

            for ((idx, ord) in recentList.withIndex()) {
                val itemCard = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 8f * density
                        setColor(android.graphics.Color.parseColor("#1D0D0F"))
                        setStroke(dp(1f), android.graphics.Color.parseColor(if (ord.isMissedOrRejected) "#7F1D1D" else "#065F46"))
                    }
                    val itemLp = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    if (idx < recentList.size - 1) itemLp.setMargins(0, 0, 0, dp(5f))
                    layoutParams = itemLp
                }

                val refDisplay = if (ord.reference.isNotBlank()) "#${ord.reference.replace("#", "").trim()}" else "#${ord.id}"
                val topRow = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val tvRef = TextView(activity).apply {
                    text = refDisplay + (if (ord.time.isNotBlank()) " • ${ord.time}" else "")
                    textSize = 11f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(android.graphics.Color.parseColor("#F8FAFC"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tvSt = TextView(activity).apply {
                    text = ord.status.ifBlank { if (isAr) "تم الرصد" else "Caught" }
                    textSize = 10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(android.graphics.Color.parseColor(if (ord.isMissedOrRejected) "#FCA5A5" else "#6EE7B7"))
                }
                topRow.addView(tvRef)
                topRow.addView(tvSt)
                itemCard.addView(topRow)

                val restName = ord.restaurant.trim().ifEmpty { if (isAr) "مطعم" else "Restaurant" }
                val tvRest = TextView(activity).apply {
                    text = "🏪 $restName" + (if (ord.customerName.isNotBlank() && ord.customerName != "Customer") "  •  👤 ${ord.customerName}" else "")
                    textSize = 10.5f
                    setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
                    setPadding(0, dp(2f), 0, dp(2f))
                }
                itemCard.addView(tvRest)

                val metricsParts = mutableListOf<String>()
                val currLbl = if (isAr) "ر.س" else ord.currency.ifBlank { "SAR" }
                metricsParts.add(String.format(Locale.US, "💰 %.1f %s", ord.price, currLbl))
                val effFood = if (ord.foodPrice > 0.0) ord.foodPrice else ord.cashAmount
                if (effFood > 0.0) {
                    metricsParts.add(String.format(Locale.US, "🍔 %.1f %s", effFood, currLbl))
                }
                if (ord.distanceKm > 0.0) {
                    metricsParts.add(String.format(Locale.US, "🏪 %.1f km", ord.distanceKm))
                }
                if (ord.customerDistanceKm > 0.0) {
                    metricsParts.add(String.format(Locale.US, "🏠 %.1f km", ord.customerDistanceKm))
                }
                val tvMetrics = TextView(activity).apply {
                    text = metricsParts.joinToString("  •  ")
                    textSize = 10f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(android.graphics.Color.parseColor("#93C5FD"))
                }
                itemCard.addView(tvMetrics)

                val ordIdKey = if (ord.id != 0) ord.id.toString() else ""
                val ordRefKey = ord.reference.replace("#", "").trim()
                fun resolveLatestOrderPhone(): String {
                    val p0 = ord.customerPhone.trim()
                    if (p0.isNotEmpty()) return p0
                    val p1 = (if (ordIdKey.isNotEmpty()) customerDetailsCache[ordIdKey]?.second else null)?.trim() ?: ""
                    if (p1.isNotEmpty()) return p1
                    val p2 = (if (ordRefKey.isNotEmpty()) customerDetailsCache[ordRefKey]?.second else null)?.trim() ?: ""
                    if (p2.isNotEmpty()) return p2
                    synchronized(syncedOrdersCache) {
                        val j = (if (ordRefKey.isNotEmpty()) syncedOrdersCache[ordRefKey] else null)
                            ?: (if (ordIdKey.isNotEmpty()) syncedOrdersCache[ordIdKey] else null)
                        val p3 = j?.optString("customerPhone", "")?.trim() ?: ""
                        if (p3.isNotEmpty()) return p3
                    }
                    return ""
                }
                if (resolveLatestOrderPhone().isEmpty()) {
                    val lookupKey = ordIdKey.ifEmpty { ordRefKey }
                    if (lookupKey.isNotEmpty()) {
                        CoroutineScope(Dispatchers.IO).launch {
                            try { scanJahezDatabases(activity) } catch (_: Throwable) {}
                            fetchOrderCustomerDetailsAsync(lookupKey, force = true)
                        }
                    }
                }
                val phRow = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    setPadding(0, dp(5f), 0, 0)
                }
                val btnCallMini = TextView(activity).apply {
                    text = if (isAr) "📞 اتصال" else "📞 Call"
                    textSize = 10.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * density
                        setColor(android.graphics.Color.parseColor("#059669"))
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(0, 0, dp(4f), 0)
                    }
                    setOnClickListener {
                        val rawPh = resolveLatestOrderPhone()
                        val cleanPh = NotificationHelper.formatPhoneForWhatsApp(rawPh)
                        if (cleanPh.isNotEmpty() || rawPh.isNotEmpty()) {
                            try {
                                val dialPh = if (rawPh.startsWith("0") || rawPh.startsWith("+")) rawPh else "+$cleanPh"
                                activity.startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$dialPh")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Throwable) {}
                        } else {
                            val lookupKey = ordIdKey.ifEmpty { ordRefKey }
                            android.widget.Toast.makeText(activity, if (isAr) "⏳ جاري جلب رقم العميل من ساند..." else "⏳ Fetching customer phone...", android.widget.Toast.LENGTH_SHORT).show()
                            CoroutineScope(Dispatchers.IO).launch {
                                try { scanJahezDatabases(activity) } catch (_: Throwable) {}
                                if (lookupKey.isNotEmpty()) fetchOrderCustomerDetailsAsync(lookupKey, force = true)
                                delay(550L)
                                val fetchedPh = resolveLatestOrderPhone()
                                val fetchedClean = NotificationHelper.formatPhoneForWhatsApp(fetchedPh)
                                if (fetchedClean.isNotEmpty() || fetchedPh.isNotEmpty()) {
                                    val dialPh = if (fetchedPh.startsWith("0") || fetchedPh.startsWith("+")) fetchedPh else "+$fetchedClean"
                                    mainHandler.post {
                                        try {
                                            activity.startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$dialPh")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        } catch (_: Throwable) {}
                                    }
                                }
                            }
                        }
                    }
                }
                val btnWaMini = TextView(activity).apply {
                    text = if (isAr) "💬 واتساب" else "💬 WhatsApp"
                    textSize = 10.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * density
                        setColor(android.graphics.Color.parseColor("#16A34A"))
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4f), 0, 0, 0)
                    }
                    setOnClickListener {
                        val rawPh = resolveLatestOrderPhone()
                        val cleanPh = NotificationHelper.formatPhoneForWhatsApp(rawPh)
                        if (cleanPh.isNotEmpty()) {
                            try {
                                val waUrl = "https://api.whatsapp.com/send?phone=$cleanPh"
                                activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(waUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Throwable) {}
                        } else {
                            val lookupKey = ordIdKey.ifEmpty { ordRefKey }
                            android.widget.Toast.makeText(activity, if (isAr) "⏳ جاري جلب رقم العميل من ساند..." else "⏳ Fetching customer phone...", android.widget.Toast.LENGTH_SHORT).show()
                            CoroutineScope(Dispatchers.IO).launch {
                                try { scanJahezDatabases(activity) } catch (_: Throwable) {}
                                if (lookupKey.isNotEmpty()) fetchOrderCustomerDetailsAsync(lookupKey, force = true)
                                delay(550L)
                                val fetchedPh = resolveLatestOrderPhone()
                                val fetchedClean = NotificationHelper.formatPhoneForWhatsApp(fetchedPh)
                                if (fetchedClean.isNotEmpty()) {
                                    mainHandler.post {
                                        try {
                                            val waUrl = "https://api.whatsapp.com/send?phone=$fetchedClean"
                                            activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(waUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        } catch (_: Throwable) {}
                                    }
                                }
                            }
                        }
                    }
                }
                phRow.addView(btnCallMini)
                phRow.addView(btnWaMini)
                itemCard.addView(phRow)

                fun openMapsTarget(tLat: Double, tLng: Double, fallbackText: String) {
                    try {
                        val url = if (tLat != 0.0 && tLng != 0.0) {
                            "https://www.google.com/maps/dir/?api=1&destination=$tLat,$tLng&travelmode=driving"
                        } else {
                            "https://www.google.com/maps/search/?api=1&query=" + android.net.Uri.encode(fallbackText)
                        }
                        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                            setPackage("com.google.android.apps.maps")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        activity.startActivity(i)
                    } catch (_: Throwable) {
                        try {
                            val url = if (tLat != 0.0 && tLng != 0.0) {
                                "https://www.google.com/maps/dir/?api=1&destination=$tLat,$tLng&travelmode=driving"
                            } else {
                                "https://www.google.com/maps/search/?api=1&query=" + android.net.Uri.encode(fallbackText)
                            }
                            activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Throwable) {}
                    }
                }

                val navRow = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    val nrLp = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    nrLp.setMargins(0, dp(4f), 0, 0)
                    layoutParams = nrLp
                }
                val btnPickupMini = TextView(activity).apply {
                    text = if (isAr) "🏪 المطعم ↗" else "🏪 Pickup ↗"
                    textSize = 10.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * density
                        setColor(android.graphics.Color.parseColor("#DC2626"))
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(0, 0, dp(4f), 0)
                    }
                    setOnClickListener {
                        val pLat = ord.pickupLat
                        val pLng = ord.pickupLng
                        val fb = ord.pickupAddress.ifBlank { ord.restaurant }
                        if (pLat != 0.0 && pLng != 0.0) {
                            openMapsTarget(pLat, pLng, fb)
                        } else if (fb.isNotBlank()) {
                            openMapsTarget(0.0, 0.0, fb)
                        } else {
                            android.widget.Toast.makeText(activity, if (isAr) "لا يوجد موقع للمطعم" else "No pickup location", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                val btnCustomerMini = TextView(activity).apply {
                    text = if (isAr) "🏠 العميل ↗" else "🏠 Customer ↗"
                    textSize = 10.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 6f * density
                        setColor(android.graphics.Color.parseColor("#059669"))
                    }
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4f), 0, 0, 0)
                    }
                    setOnClickListener {
                        val dLat = ord.destLat
                        val dLng = ord.destLng
                        val fb = ord.address
                        if (dLat != 0.0 && dLng != 0.0) {
                            openMapsTarget(dLat, dLng, fb)
                        } else if (fb.isNotBlank()) {
                            openMapsTarget(0.0, 0.0, fb)
                        } else {
                            android.widget.Toast.makeText(activity, if (isAr) "لا يوجد موقع للعميل" else "No customer location", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                navRow.addView(btnPickupMini)
                navRow.addView(btnCustomerMini)
                itemCard.addView(navRow)

                recentOrdersListContainer.addView(itemCard)
            }
        }

        btnToggleRecentOrders.setOnClickListener {
            isPopupRecentOrdersExpanded = !isPopupRecentOrdersExpanded
            renderPopupRecentOrders()
        }
        activePopupOrdersRefreshCallback = { renderPopupRecentOrders() }
        renderPopupRecentOrders()

        recentOrdersBox.addView(btnToggleRecentOrders)
        recentOrdersBox.addView(recentOrdersListContainer)
        card.addView(recentOrdersBox)

        // 6. Quick Filters Row (Compact)
        val filtersBox = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(9f), dp(7f), dp(9f), dp(8f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 11f * density
                setColor(android.graphics.Color.parseColor("#1D0D0F"))
                setStroke(dp(1f), android.graphics.Color.parseColor("#5C1B1E"))
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, 0, dp(7f))
            layoutParams = lp
        }

        val tvFiltersHdr = TextView(activity).apply {
            text = if (isAr) "🎯 فلاتر سريعة (حدد المسافة للقبول التلقائي)" else "🎯 Quick Filters (Set Distance for Auto-Accept)"
            textSize = 10.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.graphics.Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, dp(5f))
        }
        filtersBox.addView(tvFiltersHdr)

        val inputsRow = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
        }

        fun makeFilterInput(hintText: String, currentVal: Double): android.widget.EditText {
            return android.widget.EditText(activity).apply {
                hint = hintText
                val formatted = if (currentVal <= 0.0) "" else if (currentVal == currentVal.toInt().toDouble()) currentVal.toInt().toString() else currentVal.toString()
                setText(formatted)
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(android.graphics.Color.WHITE)
                setHintTextColor(android.graphics.Color.parseColor("#64748B"))
                gravity = android.view.Gravity.CENTER
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                setPadding(dp(5f), dp(6f), dp(5f), dp(6f))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = 7f * density
                    setColor(android.graphics.Color.parseColor("#110708"))
                    setStroke(dp(1f), android.graphics.Color.parseColor("#7F1D1D"))
                }
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(2.5f), 0, dp(2.5f), 0)
                }
            }
        }

        val edtMaxRest = makeFilterInput(if (isAr) "المطعم" else "Pickup", maxDistToRestaurant)
        val edtMaxCust = makeFilterInput(if (isAr) "العميل" else "Customer", maxDistCustomer)

        fun applyTypedFiltersImmediately() {
            maxDistToRestaurant = edtMaxRest.text.toString().trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            maxDistCustomer = edtMaxCust.text.toString().trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            pushQuickSettingsUpdateToProvider(activity)
        }

        val debouncedFilterSave = Runnable { applyTypedFiltersImmediately() }
        val liveFilterWatcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                mainHandler.removeCallbacks(debouncedFilterSave)
                mainHandler.postDelayed(debouncedFilterSave, 350L)
            }
        }
        edtMaxRest.addTextChangedListener(liveFilterWatcher)
        edtMaxCust.addTextChangedListener(liveFilterWatcher)

        inputsRow.addView(edtMaxRest)
        inputsRow.addView(edtMaxCust)
        filtersBox.addView(inputsRow)

        val btnSaveFilters = TextView(activity).apply {
            text = if (isAr) "💾 حفظ وتصغير" else "💾 Save & Minimize"
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setPadding(dp(8f), dp(7.5f), dp(8f), dp(7.5f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 8f * density
                setColor(android.graphics.Color.parseColor("#991B1B"))
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, dp(6f), 0, 0)
            layoutParams = lp
            setOnClickListener {
                applyTypedFiltersImmediately()
                Toast.makeText(
                    activity,
                    if (isAr) "✅ تم حفظ وتفعيل الفلاتر فوراً" else "✅ Filters saved & active immediately",
                    Toast.LENGTH_SHORT
                ).show()
                try { dialog.dismiss() } catch (_: Throwable) {}
            }
        }
        filtersBox.addView(btnSaveFilters)
        card.addView(filtersBox)

        // 7. Single Bottom Emoji Button "Go to app" (opens J-Driver full app)
        val btnOpenFullApp = TextView(activity).apply {
            text = "Go to app"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setPadding(dp(10f), dp(8.5f), dp(10f), dp(8.5f))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 10f * density
                setColor(android.graphics.Color.parseColor("#DC2626"))
            }
            setOnClickListener {
                dialog.dismiss()
                try {
                    val launchIntent = activity.packageManager.getLaunchIntentForPackage("dev.jing.sanedhook")
                        ?: Intent().apply {
                            component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.ui.MainActivity")
                        }
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    activity.startActivity(launchIntent)
                } catch (_: Throwable) {}
            }
        }
        card.addView(btnOpenFullApp)

        dialog.setOnDismissListener {
            applyTypedFiltersImmediately()
            if (activeQuickDialog === dialog) activeQuickDialog = null
        }

        rootScroll.addView(card)
        dialog.setContentView(rootScroll)

        val win = dialog.window
        if (win != null) {
            win.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            )
            win.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
            val dm = activity.resources.displayMetrics
            // Small-to-medium width (82% of screen width)
            win.setLayout((dm.widthPixels * 0.82f).toInt(), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.pushQuickSettingsUpdateToProvider(context: Context) {
    val modNow = System.currentTimeMillis()
    lastLocalOverlayModMs = modNow
    isExtraOrderEnabled = maxOrdersLimit >= 3
    LocationEngine.isMasterRunning = isMasterRunning
    DeviceSpoofer.isMasterRunning = isMasterRunning

    // 1. Write synchronously to local target-app SharedPreferences (100% reliable in all modes including Non-Root --embed)
    try {
        val sp = context.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        sp.edit()
            .putLong("last_settings_mod_ms", modNow)
            .putBoolean("master_running", isMasterRunning)
            .putBoolean("enabled", isMasterRunning)
            .putBoolean("auto_accept_default_off_v2", true)
            .putBoolean("auto_accept", isAutoAccept)
            .putBoolean("android_17_mode", isAndroid17Mode)
            .putBoolean("auto_reject", isAutoReject)
            .putBoolean("dry_run", false)
            .putBoolean("show_food_price", true)
            .putBoolean("extra_order_enabled", isExtraOrderEnabled)
            .putInt("max_orders_limit", maxOrdersLimit)
            .putString("max_orders_limit_str", maxOrdersLimit.toString())
            .putString("min_price", minOrderPrice.toString())
            .putString("min_order_price", minOrderPrice.toString())
            .putBoolean("price_gate_enabled", minOrderPrice > 0.0)
            .putString("max_dist_rest", maxDistToRestaurant.toString())
            .putString("max_dist_to_restaurant", maxDistToRestaurant.toString())
            .putBoolean("restaurant_gate_enabled", maxDistToRestaurant > 0.0)
            .putString("max_dist_cust", maxDistCustomer.toString())
            .putString("max_dist_restaurant_to_customer", maxDistCustomer.toString())
            .putBoolean("customer_gate_enabled", maxDistCustomer > 0.0)

            .putString("app_ui_language", appUiLanguage)
            .putBoolean("floating_overlay_enabled", isFloatingOverlayEnabled)
            .putBoolean("floating_hold_accept_enabled", isFloatingHoldAcceptEnabled)
            .putString("jdrv_lic_key", jdrvLicKey)
            .putString("jdrv_hw_device_id", jdrvHwDeviceId)
            .putString("jdrv_lic_token_sig", jdrvLicTokenSig)
            .putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)
            .putBoolean("jdrv_lic_active", jdrvLicActive)
            .putLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
            .putInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
            .putInt("jdrv_lic_epoch", jdrvLicEpoch)
            .putInt("jdrv_engine_magic", jdrvEngineMagic)
            .commit()
    } catch (_: Throwable) {}

    // 2. Build Bundle with exact keys & String/Boolean/Int/Float types expected by XposedProvider and SettingsStore
    val extras = android.os.Bundle().apply {
        putLong("last_settings_mod_ms", modNow)
        putBoolean("master_running", isMasterRunning)
        putBoolean("enabled", isMasterRunning)
        putBoolean("auto_accept_default_off_v2", true)
        putBoolean("auto_accept", isAutoAccept)
        putBoolean("android_17_mode", isAndroid17Mode)
        putBoolean("auto_reject", isAutoReject)
        putBoolean("dry_run", false)
        putBoolean("show_food_price", true)
        putBoolean("extra_order_enabled", isExtraOrderEnabled)
        putInt("max_orders_limit", maxOrdersLimit)
        putString("max_orders_limit_str", maxOrdersLimit.toString())
        putString("min_price", minOrderPrice.toString())
        putString("min_order_price", minOrderPrice.toString())
        putBoolean("price_gate_enabled", minOrderPrice > 0.0)
        putString("max_dist_rest", maxDistToRestaurant.toString())
        putString("max_dist_to_restaurant", maxDistToRestaurant.toString())
        putBoolean("restaurant_gate_enabled", maxDistToRestaurant > 0.0)
        putString("max_dist_cust", maxDistCustomer.toString())
        putString("max_dist_restaurant_to_customer", maxDistCustomer.toString())
        putBoolean("customer_gate_enabled", maxDistCustomer > 0.0)
        putBoolean("active_polling", true)
        putFloat("poll_interval_sec", 0.0f)
        putInt("parallel_requests", 3)

        putString("app_ui_language", appUiLanguage)
        putBoolean("floating_overlay_enabled", isFloatingOverlayEnabled)
        putBoolean("floating_hold_accept_enabled", isFloatingHoldAcceptEnabled)
        putString("jdrv_lic_key", jdrvLicKey)
        putString("jdrv_hw_device_id", jdrvHwDeviceId)
        putString("jdrv_lic_token_sig", jdrvLicTokenSig)
        putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)
        putBoolean("jdrv_lic_active", jdrvLicActive)
        putLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
        putInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
        putInt("jdrv_lic_epoch", jdrvLicEpoch)
        putInt("jdrv_engine_magic", jdrvEngineMagic)
    }

    // 3. Push via ContentProvider ("updateSettingsFromFloating")
    try {
        context.contentResolver.call(
            android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
            "updateSettingsFromFloating",
            null,
            extras
        )
    } catch (_: Throwable) {}

    // 4. Also send explicit component Broadcast to SanedReceiver as fallback
    try {
        val bIntent = Intent("dev.saned.assistant.ACTION_UPDATE_SETTINGS_FROM_OVERLAY").apply {
            component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            putExtras(extras)
        }
        context.sendBroadcast(bIntent)
    } catch (_: Throwable) {}
}
