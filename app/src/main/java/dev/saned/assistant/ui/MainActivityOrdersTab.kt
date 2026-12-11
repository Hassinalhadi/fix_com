package dev.saned.assistant.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import dev.saned.assistant.ui.compose.JDriverBottomNavBar
import dev.saned.assistant.ui.compose.JDriverTopBar

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import dev.saned.assistant.NotificationHelper
import dev.saned.assistant.OrderModel
import dev.saned.assistant.SettingsStore
import org.json.JSONArray
import org.json.JSONObject
import android.view.Window
import android.view.WindowManager
import android.text.InputType
import android.graphics.drawable.ColorDrawable
import java.io.File
import java.util.Locale
import java.util.Random

internal fun MainActivity.buildOrdersTabView(): ScrollView {
    val _act = this
    val scroll = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor("#F8F7FC"))
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(28, 24, 28, 48)
    }

    val statusStrip = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg("#FFFFFF", 16f, "#CBD5E1", 2)
        setPadding(28, 24, 28, 24)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 24)
        }
        setOnClickListener {
            val nextRun = !SettingsStore.isMasterRunning(_act)
            SettingsStore.setMasterRunning(_act, nextRun)
            if (isInit { swMaster }) swMaster.isChecked = nextRun
            refreshOrdersLogUI()
            Toast.makeText(
                _act,
                if (nextRun) tr("🟢 تم تشغيل J-Driver", "🟢 J-Driver Enabled") else tr("🔴 تم إيقاف J-Driver مؤقتاً", "🔴 J-Driver Paused"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    tvOrdersSubStatus = TextView(this).apply {
        val isRun = SettingsStore.isMasterRunning(_act)
        val isAcc = SettingsStore.isAutoAccept(_act)
        val isRej = SettingsStore.isAutoReject(_act)
        text = if (isRun) {
            tr(
                "🟢 النظام نشط  •  القبول التلقائي: ${if (isAcc) "مفعل" else "متوقف"}  •  الرفض التلقائي: ${if (isRej) "مفعل" else "متوقف"}",
                "🟢 Interceptor Active  •  Auto-Accept: ${if (isAcc) "ON" else "OFF"}  •  Auto-Reject: ${if (isRej) "ON" else "OFF"}"
            )
        } else {
            tr(
                "🔴 المفتاح الرئيسي متوقف (يستمر تسجيل وعرض الطلبات بالأسفل)",
                "🔴 Master Switch OFF (Orders are still logged below)"
            )
        }
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (isRun) Color.parseColor("#059669") else Color.parseColor("#D97706"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    statusStrip.addView(tvOrdersSubStatus)
    statusStrip.visibility = View.GONE

    val btnClearOrdersBar = TextView(this).apply {
        text = tr("🗑️   حذف ومسح الطلبات من القائمة", "🗑️   Delete & Clear Orders List")
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#DC2626", 16f)
        setPadding(28, 26, 28, 26)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 24)
        }
        setOnClickListener {
            clearAllOrdersFromUi()
            lastRenderedOrdersSignature = ""
            refreshOrdersLogUI(forceRebuild = true)
            Toast.makeText(
                _act,
                tr("🗑️ تم حذف جميع الطلبات من القائمة بنجاح", "🗑️ All orders cleared from list"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    btnClearOrdersBar.visibility = View.GONE

    tvOrdersEmptyState = TextView(this).apply {
        text = tr(
            "لم يتم استلام أي طلبات بعد.\n\nكل طلب يظهر في التطبيق (سواء تم قبوله أو رفضه حسب المسافة والسعر أو يدوياً) سيظهر هنا فوراً بكامل تفاصيله.",
            "No orders received yet.\n\nEvery order that appears in the app (whether Accepted, Rejected by distance/price, or Manual) will immediately appear here with full details."
        )
        textSize = 13.5f
        setTextColor(Color.parseColor("#64748B"))
        gravity = Gravity.CENTER
        setPadding(32, 80, 32, 80)
        visibility = View.GONE
    }
    container.addView(tvOrdersEmptyState)

    activeOrdersContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    container.addView(activeOrdersContainer)

    missedSectionHeader = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(8, 24, 8, 16)
        visibility = View.GONE
    }
    val tvMissedTitle = TextView(this).apply {
        text = tr("الطلبات الفائتة والمرفوضة", "MISSED & REJECTED")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#475569"))
        letterSpacing = 0.04f
    }
    tvMissedCountBadge = TextView(this).apply {
        text = "0"
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#4C1D95"))
        background = roundedBg("#EDE9FE", 12f)
        setPadding(18, 4, 18, 4)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(16, 0, 16, 0)
        }
    }
    missedSectionHeader.addView(tvMissedTitle)
    missedSectionHeader.addView(tvMissedCountBadge)
    container.addView(missedSectionHeader)

    missedOrdersContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    container.addView(missedOrdersContainer)

    scroll.addView(container)
    return scroll
}

internal fun MainActivity.getOrderRankPrefs(): android.content.SharedPreferences =
    getSharedPreferences(ORDER_RANK_PREFS, Context.MODE_PRIVATE)

internal fun MainActivity.isOrderDeletedInUi(order: OrderModel): Boolean {
    val prefs = getOrderRankPrefs()
    val deletedSet = prefs.getStringSet("deleted_order_keys", emptySet()) ?: emptySet()
    if (deletedSet.isEmpty()) return false
    val idStr = if (order.id != 0) order.id.toString() else ""
    val refStr = order.reference.replace("#", "").trim()
    if (idStr.isNotEmpty() && deletedSet.contains(idStr)) return true
    if (refStr.isNotEmpty() && deletedSet.contains(refStr)) return true
    return false
}

internal fun MainActivity.deleteSingleOrderFromUi(order: OrderModel) {
    val prefs = getOrderRankPrefs()
    val deletedSet = HashSet(prefs.getStringSet("deleted_order_keys", emptySet()) ?: emptySet())
    val idStr = if (order.id != 0) order.id.toString() else ""
    val refStr = order.reference.replace("#", "").trim()
    if (idStr.isNotEmpty()) deletedSet.add(idStr)
    if (refStr.isNotEmpty()) deletedSet.add(refStr)
    prefs.edit().putStringSet("deleted_order_keys", deletedSet).commit()

    try {
        val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        val rawJson = mainPrefs.getString("orders_log_json", "[]") ?: "[]"
        val arr = try { JSONArray(rawJson) } catch (_: Throwable) { JSONArray() }
        val newArr = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val m = OrderModel.fromJson(obj)
            if (isSameOrderUi(m, order)) continue
            newArr.put(obj)
        }
        mainPrefs.edit().putString("orders_log_json", newArr.toString()).commit()
    } catch (_: Throwable) {}

    try {
        io.github.libxposed.service.XposedProvider.deleteSingleOrder(this, idStr, refStr)
    } catch (_: Throwable) {}
    try {
        sendBroadcast(Intent("dev.saned.assistant.ACTION_DELETE_ORDER").apply {
            setPackage("net.jahez.fleets")
            putExtra("order_id", idStr)
            putExtra("reference", refStr)
        })
        sendBroadcast(Intent("dev.saned.assistant.ACTION_DELETE_ORDER").apply {
            putExtra("order_id", idStr)
            putExtra("reference", refStr)
        })
    } catch (_: Throwable) {}
}

internal fun MainActivity.clearAllOrdersFromUi() {
    val prefs = getOrderRankPrefs()
    val deletedSet = HashSet(prefs.getStringSet("deleted_order_keys", emptySet()) ?: emptySet())
    try {
        val rawJson = SettingsStore.getOrdersLog(this)
        val arr = try { JSONArray(rawJson) } catch (_: Throwable) { JSONArray() }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val oid = obj.optString("id", "").replace("#", "").trim()
            val oref = obj.optString("reference", "").replace("#", "").trim()
            if (oid.isNotEmpty() && oid != "0") deletedSet.add(oid)
            if (oref.isNotEmpty()) deletedSet.add(oref)
        }
    } catch (_: Throwable) {}
    prefs.edit().putStringSet("deleted_order_keys", deletedSet).commit()
    SettingsStore.clearOrdersLog(this)
}

internal fun MainActivity.lockAndSortOrdersInPlace(orders: MutableList<OrderModel>) {
    if (orders.isEmpty()) return
    val prefs = getOrderRankPrefs()
    val ed = prefs.edit()
    var changed = false
    val initialized = prefs.getBoolean("ranks_initialized", false)
    var minRank = prefs.getInt("min_rank", 10000)
    var maxRank = prefs.getInt("max_rank", 10000)

    if (!initialized) {
        for (o in orders) {
            val idKey = if (o.id != 0) "rank_id_${o.id}" else ""
            val cleanRef = o.reference.replace("#", "").trim()
            val refKey = if (cleanRef.isNotEmpty()) "rank_ref_$cleanRef" else ""
            val r = maxRank++
            if (idKey.isNotEmpty()) ed.putInt(idKey, r)
            if (refKey.isNotEmpty()) ed.putInt(refKey, r)
        }
        ed.putBoolean("ranks_initialized", true)
        ed.putInt("min_rank", minRank)
        ed.putInt("max_rank", maxRank)
        ed.commit()
        return
    }

    val rankMap = HashMap<OrderModel, Int>(orders.size)
    for (o in orders) {
        val idKey = if (o.id != 0) "rank_id_${o.id}" else ""
        val cleanRef = o.reference.replace("#", "").trim()
        val refKey = if (cleanRef.isNotEmpty()) "rank_ref_$cleanRef" else ""

        val hasIdRank = idKey.isNotEmpty() && prefs.contains(idKey)
        val hasRefRank = refKey.isNotEmpty() && prefs.contains(refKey)

        val assignedRank = when {
            hasIdRank -> {
                val r = prefs.getInt(idKey, 10000)
                if (refKey.isNotEmpty() && !hasRefRank) {
                    ed.putInt(refKey, r)
                    changed = true
                }
                r
            }
            hasRefRank -> {
                val r = prefs.getInt(refKey, 10000)
                if (idKey.isNotEmpty() && !hasIdRank) {
                    ed.putInt(idKey, r)
                    changed = true
                }
                r
            }
            else -> {
                minRank -= 1
                if (idKey.isNotEmpty()) ed.putInt(idKey, minRank)
                if (refKey.isNotEmpty()) ed.putInt(refKey, minRank)
                ed.putInt("min_rank", minRank)
                changed = true
                minRank
            }
        }
        rankMap[o] = assignedRank
    }
    if (changed) {
        ed.commit()
    }
    orders.sortBy { rankMap[it] ?: 10000 }
}

internal fun MainActivity.mergeOrdersBatchInPlaceUi(ordersJsonArrayStr: String) {
    try {
        if (ordersJsonArrayStr.isBlank() || ordersJsonArrayStr == "[]") return
        val incoming = JSONArray(ordersJsonArrayStr)
        if (incoming.length() == 0) return

        val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        val existingStr = mainPrefs.getString("orders_log_json", "[]") ?: "[]"
        val existingArr = try { JSONArray(existingStr) } catch (_: Throwable) { JSONArray() }

        val workingList = ArrayList<OrderModel>(existingArr.length() + incoming.length())
        for (i in 0 until existingArr.length()) {
            val obj = existingArr.optJSONObject(i) ?: continue
            val m = OrderModel.fromJson(obj)
            if (!isOrderDeletedInUi(m)) {
                workingList.add(m)
            }
        }

        var modified = false
        for (i in 0 until incoming.length()) {
            val obj = incoming.optJSONObject(i) ?: continue
            val rawOrder = OrderModel.fromJson(obj)
            if (isOrderDeletedInUi(rawOrder)) continue
            val stLow = rawOrder.status.lowercase(Locale.US)
            val isDead = stLow.contains("deliver") || stLow.contains("توصيل") ||
                stLow.contains("complet") || stLow.contains("مكتمل") ||
                stLow.contains("cancel") || stLow.contains("ملغ") ||
                stLow.contains("expired") || stLow.contains("انته")
            val normalizedStatus = if (rawOrder.status.equals("Dispatched", ignoreCase = true)) "Accepted ✅" else rawOrder.status
            val incomingModel = rawOrder.copy(
                status = normalizedStatus,
                foodPrice = if (rawOrder.foodPrice > 0.0) rawOrder.foodPrice else rawOrder.cashAmount
            )

            val matchIdx = workingList.indexOfFirst { old -> isSameOrderUi(old, incomingModel) }
            if (isDead) {
                if (matchIdx >= 0) {
                    workingList.removeAt(matchIdx)
                    modified = true
                }
                continue
            }
            if (matchIdx >= 0) {
                val merged = mergeOrderModelsUi(incomingModel, workingList[matchIdx])
                if (merged != workingList[matchIdx]) {
                    workingList[matchIdx] = merged
                    modified = true
                }
            } else {
                workingList.add(0, incomingModel)
                modified = true
            }
        }

        if (modified) {
            lockAndSortOrdersInPlace(workingList)
            val outArr = JSONArray()
            for (m in workingList) {
                if (outArr.length() >= 60) break
                outArr.put(m.toJson())
            }
            val newJsonStr = outArr.toString()
            if (newJsonStr != existingStr) {
                mainPrefs.edit().putString("orders_log_json", newJsonStr).commit()
                runOnUiThread { refreshOrdersLogUI() }
            }
        }
    } catch (_: Throwable) {}
}

internal fun MainActivity.isSameOrderUi(a: OrderModel, b: OrderModel): Boolean {
    val idA = if (a.id != 0) a.id.toString() else ""
    val idB = if (b.id != 0) b.id.toString() else ""
    val refA = a.reference.replace("#", "").trim()
    val refB = b.reference.replace("#", "").trim()
    if (refA.isNotEmpty() && (refA == refB || refA == idB)) return true
    if (idA.isNotEmpty() && (idA == idB || idA == refB)) return true
    return false
}

internal fun MainActivity.mergeOrderModelsUi(primary: OrderModel, secondary: OrderModel): OrderModel {
    val idStr = if (primary.id != 0) primary.id.toString() else if (secondary.id != 0) secondary.id.toString() else ""
    val refA = primary.reference.replace("#", "").trim()
    val refB = secondary.reference.replace("#", "").trim()
    val bestRef = when {
        refA.length >= 10 && refA != idStr -> refA
        refB.length >= 10 && refB != idStr -> refB
        refA.isNotEmpty() && refA != idStr -> refA
        refB.isNotEmpty() && refB != idStr -> refB
        refA.isNotEmpty() -> refA
        else -> refB
    }
    val bestAddr = when {
        primary.address.isNotEmpty() && primary.address != "Location on map" -> primary.address
        secondary.address.isNotEmpty() && secondary.address != "Location on map" -> secondary.address
        primary.address.isNotEmpty() -> primary.address
        else -> secondary.address
    }
    val bestCash = if (primary.cashAmount > 0.0) primary.cashAmount else secondary.cashAmount
    val bestFood = when {
        primary.foodPrice > 0.0 -> primary.foodPrice
        secondary.foodPrice > 0.0 -> secondary.foodPrice
        bestCash > 0.0 -> bestCash
        else -> 0.0
    }
    val bestStatus = when {
        primary.status.equals("Dispatched", ignoreCase = true) -> "Accepted ✅"
        secondary.status.equals("Dispatched", ignoreCase = true) && primary.status.isEmpty() -> "Accepted ✅"
        primary.status.equals("Accepted", ignoreCase = true) && secondary.status.contains("✅") -> secondary.status
        else -> primary.status.ifEmpty { secondary.status }
    }
    return primary.copy(
        id = if (primary.id != 0) primary.id else secondary.id,
        reference = bestRef,
        status = bestStatus,
        restaurant = primary.restaurant.ifEmpty { secondary.restaurant },
        pickupAddress = primary.pickupAddress.ifEmpty { secondary.pickupAddress },
        customerName = primary.customerName.ifEmpty { secondary.customerName },
        customerPhone = primary.customerPhone.ifEmpty { secondary.customerPhone },
        address = bestAddr,
        price = if (primary.price > 0.0) primary.price else secondary.price,
        cashAmount = bestCash,
        foodPrice = bestFood,
        paymentMethod = primary.paymentMethod.ifEmpty { secondary.paymentMethod },
        distanceKm = if (primary.distanceKm > 0.0) primary.distanceKm else secondary.distanceKm,
        customerDistanceKm = if (primary.customerDistanceKm > 0.0) primary.customerDistanceKm else secondary.customerDistanceKm,
        pickupLat = if (primary.pickupLat != 0.0) primary.pickupLat else secondary.pickupLat,
        pickupLng = if (primary.pickupLng != 0.0) primary.pickupLng else secondary.pickupLng,
        destLat = if (primary.destLat != 0.0) primary.destLat else secondary.destLat,
        destLng = if (primary.destLng != 0.0) primary.destLng else secondary.destLng
    )
}

internal fun MainActivity.requestOrderDetailsRefresh(order: OrderModel, userInitiated: Boolean = false) {
    val rawId = if (order.id != 0) order.id.toString() else order.reference.replace("#", "").trim()
    val rawRef = order.reference.replace("#", "").trim()
    val key = rawId.ifEmpty { rawRef }
    if (key.isEmpty()) return
    val now = android.os.SystemClock.elapsedRealtime()
    val prev = lastOrderRefreshReqMs[key] ?: 0L
    val minCooldown = if (userInitiated) 4_000L else 45_000L
    if (prev > 0L && (now - prev) < minCooldown) return
    lastOrderRefreshReqMs[key] = now
    try {
        val intent = Intent("dev.saned.assistant.ACTION_REFRESH_ORDER_DETAILS").apply {
            setPackage("net.jahez.fleets")
            putExtra("order_id", rawId)
            putExtra("reference", rawRef)
        }
        sendBroadcast(intent)
    } catch (_: Throwable) {}
}

internal fun MainActivity.localizeStatusText(rawStatus: String): String {
    val s = rawStatus.trim()
    if (!isAr) {
        return if (s.equals("Dispatched", ignoreCase = true) || s.isEmpty()) "Accepted ✅" else s
    }
    val low = s.lowercase(Locale.US)
    return when {
        low.contains("picked") || low.contains("استلام") -> "تم الاستلام 📦"
        low.contains("deliver") || low.contains("توصيل") -> "تم التوصيل 🏁"
        low.contains("accept") || low.contains("dispatched") || s.isEmpty() -> "مقبول ✅"
        low.contains("reject") || low.contains("رفض") -> "مرفوض ❌"
        low.contains("dry") -> "وضع التجربة 🧪"
        else -> s
    }
}

internal fun MainActivity.refreshOrdersLogUI(forceRebuild: Boolean = false) {
    if (!isInit { activeOrdersContainer }) return

    if (isInit { tvOrdersSubStatus }) {
        val isRun = SettingsStore.isMasterRunning(this)
        val isAcc = SettingsStore.isAutoAccept(this)
        val isRej = SettingsStore.isAutoReject(this)
        val maxRest = SettingsStore.getMaxDistRest(this)
        val maxCust = SettingsStore.getMaxDistCust(this)
        val minP = SettingsStore.getMinPrice(this)
        val maxOrdCount = SettingsStore.getMaxOrdersLimit(this)
        tvOrdersSubStatus.text = if (isRun) {
            tr(
                "🟢 نشط • القبول: ${if (isAcc) "مفعل" else "متوقف"} • الرفض: ${if (isRej) "مفعل" else "متوقف"} • الطلبات: $maxOrdCount • المطعم≤${maxRest}كم • العميل≤${maxCust}كم • الأدنى≥${minP}",
                "🟢 Active • Auto-Accept: ${if (isAcc) "ON" else "OFF"} • Auto-Reject: ${if (isRej) "ON" else "OFF"} • Orders: $maxOrdCount • Rest≤${maxRest}km • Cust≤${maxCust}km • Min≥${minP}"
            )
        } else {
            tr(
                "🔴 المفتاح الرئيسي متوقف (يستمر التقاط وعرض الطلبات الواردة بالأسفل)",
                "🔴 Master Switch OFF (Incoming orders are still captured & shown below)"
            )
        }
        tvOrdersSubStatus.setTextColor(if (isRun) Color.parseColor("#059669") else Color.parseColor("#D97706"))
    }

    if (!forceRebuild && currentTab != 0) return
    val isArSnapshot = isAr
    uiBgExecutor.execute {
        val jsonStr = SettingsStore.getOrdersLog(this)
        val array = try { JSONArray(jsonStr) } catch (_: Throwable) { JSONArray() }

    val deduplicatedOrders = mutableListOf<OrderModel>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val order = OrderModel.fromJson(item)
        if (isOrderDeletedInUi(order)) continue
        val stLow = order.status.lowercase(Locale.US)
        val isCompletedOrDead = stLow.contains("deliver") || stLow.contains("توصيل") ||
            stLow.contains("complet") || stLow.contains("مكتمل") ||
            stLow.contains("cancel") || stLow.contains("ملغ") ||
            stLow.contains("expired") || stLow.contains("انته")
        if (isCompletedOrDead) continue
        val existingIdx = deduplicatedOrders.indexOfFirst { isSameOrderUi(it, order) }
        if (existingIdx >= 0) {
            deduplicatedOrders[existingIdx] = mergeOrderModelsUi(deduplicatedOrders[existingIdx], order)
        } else {
            deduplicatedOrders.add(order)
        }
    }

    // Lock permanent order ranks and sort so positions NEVER jump even when Saned is active!
    lockAndSortOrdersInPlace(deduplicatedOrders)

        val currentSig = buildString {
            append(isArSnapshot).append('|').append(deduplicatedOrders.size).append('|')
            for (o in deduplicatedOrders) {
                append(o.id).append(':').append(o.reference).append(':').append(o.status)
                    .append(':').append(o.price).append(':').append(o.foodPrice).append(':')
                    .append(o.cashAmount).append(':').append(o.customerPhone).append(':')
                    .append(o.address).append(':').append(o.pickupLat).append(':').append(o.destLat).append(';')
            }
        }
        if (!forceRebuild && currentSig == lastRenderedOrdersSignature) {
            return@execute
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            lastRenderedOrdersSignature = currentSig

            activeOrdersContainer.removeAllViews()
            missedOrdersContainer.removeAllViews()

            if (deduplicatedOrders.isEmpty()) {
                tvOrdersEmptyState.visibility = View.VISIBLE
                missedSectionHeader.visibility = View.GONE
                return@runOnUiThread
            }

    tvOrdersEmptyState.visibility = View.GONE

    val activeList = mutableListOf<OrderModel>()
    val missedList = mutableListOf<OrderModel>()

    for (order in deduplicatedOrders) {
        val st = order.status.lowercase(Locale.US)
        val isMissed = order.isMissedOrRejected ||
            st.contains("reject") ||
            st.contains("رفض") ||
            st.contains("fail") ||
            st.contains("missed") ||
            st.contains("فشل") ||
            st.contains("تعذر") ||
            st.contains("manual") ||
            st.contains("dry-run") ||
            st.contains("dry run")

        if (isMissed) {
            missedList.add(order)
        } else {
            activeList.add(order)
        }
    }

    if (activeList.isEmpty()) {
        tvOrdersEmptyState.visibility = View.VISIBLE
    } else {
        tvOrdersEmptyState.visibility = View.GONE
        for (order in activeList) {
            activeOrdersContainer.addView(buildActiveOrderCard(order))
        }
    }
            missedSectionHeader.visibility = View.GONE
            missedOrdersContainer.visibility = View.GONE
        }
    }
}

internal fun MainActivity.openGoogleMapsNavigation(
    targetLat: Double,
    targetLng: Double,
    originLat: Double = 0.0,
    originLng: Double = 0.0,
    fallbackQuery: String = "",
    label: String = ""
) {
    val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(java.util.Date())
    if (targetLat != 0.0 && targetLng != 0.0) {
        val url = if (originLat != 0.0 && originLng != 0.0) {
            "https://www.google.com/maps/dir/?api=1&origin=$originLat,$originLng&destination=$targetLat,$targetLng&travelmode=driving"
        } else {
            "https://www.google.com/maps/dir/?api=1&destination=$targetLat,$targetLng&travelmode=driving"
        }
        io.github.libxposed.service.XposedProvider.appendDiagLog(
            this,
            "[$ts] [STEP] [NavLog] UI Navigate clicked [$label]: target=($targetLat,$targetLng) origin=($originLat,$originLng) url=$url"
        )
        try {
            val mapsIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(mapsIntent)
            return
        } catch (_: Throwable) {
            try {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(browserIntent)
                return
            } catch (_: Throwable) {}
        }
    }
    if (fallbackQuery.isNotEmpty() && fallbackQuery != "Location on map") {
        io.github.libxposed.service.XposedProvider.appendDiagLog(
            this,
            "[$ts] [STEP] [NavLog] UI Navigate fallback [$label]: query=$fallbackQuery"
        )
        try {
            val mapUri = Uri.parse("geo:0,0?q=${Uri.encode(fallbackQuery)}")
            startActivity(Intent(Intent.ACTION_VIEW, mapUri))
            return
        } catch (_: Throwable) {}
    }
    Toast.makeText(
        this,
        tr("⚠️ إحداثيات الموقع غير متوفرة بعد لهذا الطلب", "⚠️ Location coordinates are not available for this order yet"),
        Toast.LENGTH_SHORT
    ).show()
}

internal fun MainActivity.buildActiveOrderCard(order: OrderModel): CardView {
    val _act = this
    val rawId = if (order.reference.isNotEmpty()) order.reference else order.id.toString()
    val displayId = if (rawId.startsWith("#")) rawId else "#$rawId"
    val showFoodPriceOpt = SettingsStore.isShowFoodPrice(this)
    val effectiveFoodPrice = if (order.foodPrice > 0.0) order.foodPrice else order.cashAmount
    val currLabel = if (isAr && order.currency.equals("SAR", ignoreCase = true)) "ر.س" else order.currency

    val card = CardView(this).apply {
        radius = 28f
        cardElevation = 3f
        setCardBackgroundColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 28)
        }
    }

    val inner = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(28, 28, 28, 28)
    }

    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 20)
    }

    val statusBadge = TextView(this).apply {
        text = localizeStatusText(order.status)
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
        background = roundedBg("#EDE9FE", 16f)
        setPadding(24, 10, 24, 10)
    }
    headerRow.addView(statusBadge)

    val spacer = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }
    headerRow.addView(spacer)

    val idCopyTv = TextView(this).apply {
        text = "$displayId 📋"
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#334155"))
        setOnClickListener {
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clip.setPrimaryClip(ClipData.newPlainText("Order ID", rawId.removePrefix("#")))
            Toast.makeText(
                _act,
                tr("تم نسخ الرقم $displayId", "Copied $displayId"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    headerRow.addView(idCopyTv)

    val btnDeleteCard = TextView(this).apply {
        text = "🗑️"
        textSize = 15f
        gravity = Gravity.CENTER
        background = roundedBg("#FEE2E2", 14f, "#FECACA", 2)
        setPadding(22, 10, 22, 10)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(16, 0, 0, 0)
        }
        setOnClickListener {
            deleteSingleOrderFromUi(order)
            lastRenderedOrdersSignature = ""
            refreshOrdersLogUI(forceRebuild = true)
            Toast.makeText(
                _act,
                tr("🗑️ تم حذف الطلب $displayId", "🗑️ Order $displayId deleted"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    headerRow.addView(btnDeleteCard)
    inner.addView(headerRow)

    // 2. Pickup Box
    val pickupBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg("#F1F0F7", 18f)
        setPadding(24, 22, 24, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 16)
        }
        setOnClickListener {
            openGoogleMapsNavigation(
                targetLat = order.pickupLat,
                targetLng = order.pickupLng,
                fallbackQuery = order.pickupAddress.ifEmpty { order.restaurant },
                label = "Pickup ($displayId)"
            )
        }
    }

    val pickupIcon = TextView(this).apply {
        text = "🏪"
        textSize = 20f
        setPadding(0, 0, 24, 0)
    }
    pickupBox.addView(pickupIcon)

    val pickupTextCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val pickupLabel = TextView(this).apply {
        val distRestStr = if (order.distanceKm > 0.0) {
            if (isAr) {
                String.format(Locale.US, " • يبعد %.1f كم عنك", order.distanceKm)
            } else {
                String.format(Locale.US, " • %.1f km from you", order.distanceKm)
            }
        } else ""
        text = tr("الاستلام من المطعم$distRestStr", "Pickup$distRestStr")
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#475569"))
    }
    val pickupNameTv = TextView(this).apply {
        val restTitle = order.restaurant.ifEmpty { tr("المطعم", "Restaurant") }
        val pickAddr = if (order.pickupAddress.isNotEmpty() && order.pickupAddress != restTitle) "\n${order.pickupAddress}" else ""
        val pickCoordStr = if (order.pickupLat != 0.0 && order.pickupLng != 0.0) {
            String.format(Locale.US, "\n📍 %.5f, %.5f", order.pickupLat, order.pickupLng)
        } else ""
        text = "$restTitle$pickAddr$pickCoordStr"
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
        setPadding(0, 4, 0, 0)
    }
    pickupTextCol.addView(pickupLabel)
    pickupTextCol.addView(pickupNameTv)
    pickupBox.addView(pickupTextCol)

    val pickupNavBtn = TextView(this).apply {
        text = tr("📍 اتجاهات ↗", "📍 Navigate ↗")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = roundedBg("#059669", 14f)
        setPadding(26, 18, 26, 18)
    }
    pickupBox.addView(pickupNavBtn)
    inner.addView(pickupBox)

    // 3. Drop-off Box
    val dropoffBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg("#EFE9FE", 18f)
        setPadding(24, 22, 24, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 16)
        }
        setOnClickListener {
            openGoogleMapsNavigation(
                targetLat = order.destLat,
                targetLng = order.destLng,
                originLat = order.pickupLat,
                originLng = order.pickupLng,
                fallbackQuery = order.address.takeIf { it != "Location on map" } ?: order.customerName,
                label = "Customer Drop-off ($displayId)"
            )
        }
    }

    val dropoffIcon = TextView(this).apply {
        text = "📍"
        textSize = 18f
        gravity = Gravity.CENTER
        background = roundedBg("#5B3FD3", 24f)
        setTextColor(Color.WHITE)
        setPadding(18, 20, 18, 20)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 24, 0)
        }
    }
    dropoffBox.addView(dropoffIcon)

    val dropoffTextCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    val dropoffHeaderRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val dropoffLabel = TextView(this).apply {
        text = tr("التوصيل للعميل  ", "Drop-off  ")
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
    }
    val nextBadge = TextView(this).apply {
        text = tr("التالي", "NEXT")
        textSize = 10f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = roundedBg("#5B4378", 10f)
        setPadding(14, 3, 14, 3)
    }
    dropoffHeaderRow.addView(dropoffLabel)
    dropoffHeaderRow.addView(nextBadge)
    if (order.customerDistanceKm > 0.0) {
        val custDistTv = TextView(this).apply {
            text = if (isAr) {
                String.format(Locale.US, "  •  %.1f كم من المطعم", order.customerDistanceKm)
            } else {
                String.format(Locale.US, "  •  %.1f km from pickup", order.customerDistanceKm)
            }
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#4C1D95"))
        }
        dropoffHeaderRow.addView(custDistTv)
    }
    dropoffTextCol.addView(dropoffHeaderRow)

    val dropoffDetailTv = TextView(this).apply {
        val parts = mutableListOf<String>()
        if (order.customerName.isNotEmpty() && order.customerName != "Customer") parts.add(order.customerName)
        if (order.customerPhone.isNotBlank()) parts.add("📞 " + order.customerPhone.trim())
        if (order.address.isNotEmpty() && order.address != "Location on map") parts.add(order.address)
        val hasDestCoords = order.destLat != 0.0 && order.destLng != 0.0
        val coordLine = if (hasDestCoords) {
            if (isAr) {
                String.format(Locale.US, "📍 موقع العميل: %.5f, %.5f", order.destLat, order.destLng)
            } else {
                String.format(Locale.US, "📍 Customer Location: %.5f, %.5f", order.destLat, order.destLng)
            }
        } else ""
        text = when {
            parts.isNotEmpty() && coordLine.isNotEmpty() -> "${parts.joinToString(" — ")}\n$coordLine"
            parts.isNotEmpty() -> parts.joinToString(" — ")
            coordLine.isNotEmpty() -> coordLine + "\n" + tr("اضغط لفتح موقع العميل في الخريطة", "Tap to open customer location in Maps")
            else -> tr("الموقع على الخريطة", "Location on map")
        }
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
        setPadding(0, 6, 0, 0)
    }
    dropoffTextCol.addView(dropoffDetailTv)
    dropoffBox.addView(dropoffTextCol)

    val dropoffNavBtn = TextView(this).apply {
        text = tr("📍 اتجاهات ↗", "📍 Navigate ↗")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = roundedBg("#4F46E5", 14f)
        setPadding(26, 18, 26, 18)
    }
    dropoffBox.addView(dropoffNavBtn)
    inner.addView(dropoffBox)

    // 4. Payment & Food Price Box (100% pure Arabic or 100% pure English)
    val isCash = order.cashAmount > 0.0
    val paymentBox = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg(if (isCash) "#FEF2F2" else "#F1F0F7", 18f)
        setPadding(24, 20, 24, 20)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 18)
        }
        setOnClickListener {
            requestOrderDetailsRefresh(order)
            Toast.makeText(
                _act,
                tr("🔄 جاري تحديث سعر الطعام وتفاصيل الطلب $displayId...", "🔄 Refreshing food price & order details for $displayId..."),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val payIcon = TextView(this).apply {
        text = if (isCash) "💵" else "✔️"
        textSize = 16f
        setPadding(0, 0, 24, 0)
    }
    paymentBox.addView(payIcon)

    val payCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val payTitle = TextView(this).apply {
        text = if (isCash) {
            if (isAr) {
                String.format(Locale.US, "الدفع عند الاستلام: %.2f %s", order.cashAmount, currLabel)
            } else {
                String.format(Locale.US, "Cash on Delivery: %.2f %s", order.cashAmount, currLabel)
            }
        } else {
            tr("مدفوع مسبقاً", "Prepaid")
        }
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (isCash) Color.parseColor("#B91C1C") else Color.parseColor("#1E1B2E"))
    }
    val paySub = TextView(this).apply {
        text = if (isCash) {
            if (isAr) {
                String.format(Locale.US, "استلم %.2f %s نقداً من العميل", order.cashAmount, currLabel)
            } else {
                String.format(Locale.US, "Collect %.2f %s from customer", order.cashAmount, currLabel)
            }
        } else {
            tr("لا يوجد مبلغ مطلوب تحصيله من العميل", "Nothing to collect from customer")
        }
        textSize = 12f
        setTextColor(Color.parseColor("#475569"))
    }
    payCol.addView(payTitle)
    payCol.addView(paySub)

    if (showFoodPriceOpt) {
        val foodPriceTv = TextView(this).apply {
            text = if (effectiveFoodPrice > 0.0) {
                if (isAr) {
                    String.format(Locale.US, "🍔 سعر الطعام: %.2f %s", effectiveFoodPrice, currLabel)
                } else {
                    String.format(Locale.US, "🍔 Food Price: %.2f %s", effectiveFoodPrice, currLabel)
                }
            } else {
                if (isAr) {
                    String.format(Locale.US, "🍔 سعر الطعام: 0.00 %s (مدفوع)", currLabel)
                } else {
                    String.format(Locale.US, "🍔 Food Price: 0.00 %s (Prepaid)", currLabel)
                }
            }
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (effectiveFoodPrice > 0.0) Color.parseColor("#B45309") else Color.parseColor("#0F766E"))
            setPadding(0, 6, 0, 0)
        }
        payCol.addView(foodPriceTv)
    }

    paymentBox.addView(payCol)

    val rightPricesCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END
    }

    if (order.price > 0.0) {
        val priceBadge = TextView(this).apply {
            text = String.format(Locale.US, "🚗 %.2f %s", order.price, currLabel)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#059669"))
            background = roundedBg("#ECFDF5", 10f)
            setPadding(16, 6, 16, 6)
        }
        rightPricesCol.addView(priceBadge)
    }

    if (showFoodPriceOpt) {
        val foodBadge = TextView(this).apply {
            text = String.format(Locale.US, "🍔 %.2f %s", effectiveFoodPrice, currLabel)
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (effectiveFoodPrice > 0.0) Color.parseColor("#B45309") else Color.parseColor("#475569"))
            background = roundedBg(if (effectiveFoodPrice > 0.0) "#FEF3C7" else "#E2E8F0", 10f)
            setPadding(16, 6, 16, 6)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 8, 0, 0)
            }
        }
        rightPricesCol.addView(foodBadge)
    }

    paymentBox.addView(rightPricesCol)
    inner.addView(paymentBox)

    // 5. Call & WhatsApp Buttons Row (Always visible on Active Order Cards as in Image 20, with auto-enrichment)
    val cleanPhone = NotificationHelper.formatPhoneForWhatsApp(order.customerPhone)
    val rawPhoneDial = order.customerPhone.trim().ifEmpty { cleanPhone }
    if (cleanPhone.isEmpty()) {
        requestOrderDetailsRefresh(order, userInitiated = false)
    }
    val actionsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 6)
        }
    }

    val btnCall = TextView(this).apply {
        text = tr("📞   اتصال بالعميل", "📞   Call Customer")
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#059669", 18f)
        setPadding(28, 30, 28, 30)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 12, 0)
        }
        setOnClickListener {
            val ph = NotificationHelper.formatPhoneForWhatsApp(order.customerPhone).ifEmpty { order.customerPhone.trim() }
            if (ph.isNotEmpty()) {
                try {
                    val dialPhone = if (order.customerPhone.trim().startsWith("0") || order.customerPhone.trim().startsWith("+")) order.customerPhone.trim() else "+$ph"
                    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialPhone")))
                } catch (_: Throwable) {
                    Toast.makeText(_act, ph, Toast.LENGTH_SHORT).show()
                }
            } else {
                requestOrderDetailsRefresh(order)
                Toast.makeText(
                    _act,
                    tr("🔄 جاري جلب رقم العميل وتفاصيل الطلب من ساند...", "🔄 Fetching customer phone & details from Saned..."),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    actionsRow.addView(btnCall)

    val btnWhatsApp = TextView(this).apply {
        text = tr("💬   واتساب", "💬   WhatsApp")
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#16A34A", 18f)
        setPadding(28, 30, 28, 30)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(12, 0, 0, 0)
        }
        setOnClickListener {
            val ph = NotificationHelper.formatPhoneForWhatsApp(order.customerPhone)
            if (ph.isNotEmpty()) {
                try {
                    val waUrl = "https://api.whatsapp.com/send?phone=$ph"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(waUrl)))
                } catch (_: Throwable) {
                    Toast.makeText(_act, ph, Toast.LENGTH_SHORT).show()
                }
            } else {
                requestOrderDetailsRefresh(order)
                Toast.makeText(
                    _act,
                    tr("🔄 جاري جلب رقم العميل لفتح واتساب...", "🔄 Fetching customer phone for WhatsApp..."),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    actionsRow.addView(btnWhatsApp)
    inner.addView(actionsRow)

    // 6. Quick 2-Point Route Simulator Button for this Order
    if ((order.pickupLat != 0.0 && order.pickupLng != 0.0) || (order.destLat != 0.0 && order.destLng != 0.0)) {
        val btnSimOrderRoute = TextView(this).apply {
            text = tr("🚗   توصيل الطلب (DELIVER ORDER)", "🚗   DELIVER ORDER")
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#2563EB", 18f)
            setPadding(28, 30, 28, 30)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 14, 0, 0)
            }
            setOnClickListener {
                showOrderRouteQuickPickerDialog(order)
            }
        }
        inner.addView(btnSimOrderRoute)
    }

    card.addView(inner)
    return card
}

internal fun MainActivity.buildMissedOrderCard(order: OrderModel): CardView {
    val _act = this
    val showFoodPriceOpt = SettingsStore.isShowFoodPrice(this)
    val effectiveFoodPrice = if (order.foodPrice > 0.0) order.foodPrice else order.cashAmount
    val currLabel = if (isAr && order.currency.equals("SAR", ignoreCase = true)) "ر.س" else order.currency

    val card = CardView(this).apply {
        radius = 22f
        cardElevation = 2f
        setCardBackgroundColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 18)
        }
    }

    val outerCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 22, 24, 22)
    }

    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val storeIcon = TextView(this).apply {
        text = "🏪"
        textSize = 18f
        gravity = Gravity.CENTER
        background = roundedBg("#F1F0F7", 24f)
        setPadding(20, 18, 20, 18)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 20, 0)
        }
    }
    row.addView(storeIcon)

    val centerCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    val restNameTv = TextView(this).apply {
        val idTag = if (order.id > 0) " #${order.id}" else if (order.reference.isNotEmpty()) " #${order.reference}" else ""
        text = order.restaurant.ifEmpty { tr("مطعم", "Restaurant") } + idTag
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
    }
    centerCol.addView(restNameTv)

    val statusLineTv = TextView(this).apply {
        val reasonText = if (order.decisionReason.isNotEmpty()) order.decisionReason else localizeStatusText(order.status)
        text = "⚠️ $reasonText  •  ${order.time.ifEmpty { tr("الآن", "just now") }}"
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#B91C1C"))
        setPadding(0, 4, 0, 2)
    }
    centerCol.addView(statusLineTv)

    val pkgLineTv = TextView(this).apply {
        val pickInfo = order.pickupAddress.ifEmpty { tr("موقع المطعم", "Restaurant Location") }
        val dropInfo = if (order.address.isNotEmpty()) " ➔ ${order.address}" else ""
        text = "$pickInfo$dropInfo"
        textSize = 12f
        setTextColor(Color.parseColor("#475569"))
        setPadding(0, 2, 0, 2)
    }
    centerCol.addView(pkgLineTv)

    val totalDist = order.distanceKm + order.customerDistanceKm
    val distToUse = if (totalDist > 0.0) totalDist else order.distanceKm
    val ratePerKm = if (distToUse > 0.0 && order.price > 0.0) order.price / distToUse else 0.0

    val metricsTv = TextView(this).apply {
        val distStr = if (order.customerDistanceKm > 0.0) {
            if (isAr) {
                String.format(Locale.US, "المطعم %.1f كم • العميل %.1f كم", order.distanceKm, order.customerDistanceKm)
            } else {
                String.format(Locale.US, "Pickup %.1f km • Drop-off %.1f km", order.distanceKm, order.customerDistanceKm)
            }
        } else {
            if (isAr) {
                String.format(Locale.US, "المسافة ≈ %.2f كم", distToUse)
            } else {
                String.format(Locale.US, "Distance ≈ %.2f km", distToUse)
            }
        }
        val rateStr = if (ratePerKm > 0.0) {
            if (isAr) {
                String.format(Locale.US, "  •  %.2f %s/كم", ratePerKm, currLabel)
            } else {
                String.format(Locale.US, "  •  %.2f %s/km", ratePerKm, currLabel)
            }
        } else ""
        val foodStr = if (showFoodPriceOpt) {
            if (isAr) {
                String.format(Locale.US, "  •  🍔 الطعام: %.2f %s", effectiveFoodPrice, currLabel)
            } else {
                String.format(Locale.US, "  •  🍔 Food: %.2f %s", effectiveFoodPrice, currLabel)
            }
        } else ""
        text = "$distStr$rateStr$foodStr"
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 2, 0, 0)
    }
    centerCol.addView(metricsTv)

    row.addView(centerCol)

    val priceRightTv = TextView(this).apply {
        val priceFormatted = if (order.price % 1.0 == 0.0) {
            String.format(Locale.US, "%.0f %s", order.price, currLabel)
        } else {
            String.format(Locale.US, "%.2f %s", order.price, currLabel)
        }
        text = priceFormatted
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E1B2E"))
        setPadding(16, 0, 0, 0)
    }
    row.addView(priceRightTv)

    val btnDeleteMissed = TextView(this).apply {
        text = "🗑️"
        textSize = 14.5f
        gravity = Gravity.CENTER
        background = roundedBg("#FEE2E2", 12f, "#FECACA", 2)
        setPadding(18, 10, 18, 10)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(14, 0, 0, 0)
        }
        setOnClickListener {
            val mRef = order.reference.ifEmpty { order.id.toString() }
            deleteSingleOrderFromUi(order)
            lastRenderedOrdersSignature = ""
            refreshOrdersLogUI(forceRebuild = true)
        }
    }
    row.addView(btnDeleteMissed)

    outerCol.addView(row)

    val rawMissedId = if (order.id != 0) order.id.toString() else order.reference.replace("#", "").trim()
    if (rawMissedId.isNotEmpty() && rawMissedId != "0") {
        val btnForceAccept = TextView(this).apply {
            text = tr("✅ قبول الطلب الآن (Accept #$rawMissedId)", "✅ Accept Order #$rawMissedId")
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBg("#16A34A", 14f)
            setPadding(24, 22, 24, 22)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 14, 0, 0)
            }
            setOnClickListener {
                text = tr("⏳ جاري إرسال القبول...", "⏳ Sending Accept...")
                background = roundedBg("#64748B", 14f)
                isEnabled = false
                try {
                    val fIntent = Intent("dev.saned.assistant.ACTION_FORCE_ACCEPT_ORDER").apply {
                        setPackage("net.jahez.fleets")
                        putExtra("order_id", rawMissedId)
                        putExtra("price", order.price)
                        putExtra("dist", order.distanceKm)
                        putExtra("cust_dist", order.customerDistanceKm)
                        putExtra("restaurant", order.restaurant)
                        putExtra("pickup_addr", order.pickupAddress)
                        putExtra("addr", order.address)
                        putExtra("cust_name", order.customerName)
                        putExtra("cust_phone", order.customerPhone)
                        putExtra("cash_amt", order.cashAmount)
                        putExtra("food_price", order.foodPrice)
                        putExtra("pay_method", order.paymentMethod)
                        putExtra("reference", order.reference)
                        putExtra("pickup_lat", order.pickupLat)
                        putExtra("pickup_lng", order.pickupLng)
                        putExtra("dest_lat", order.destLat)
                        putExtra("dest_lng", order.destLng)
                    }
                    sendBroadcast(fIntent)
                    sendBroadcast(Intent(fIntent).apply { setPackage(null) })
                } catch (_: Throwable) {}
                Toast.makeText(
                    _act,
                    tr("🚀 تم إرسال طلب القبول لـ #$rawMissedId", "🚀 Sent Accept for #$rawMissedId"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        outerCol.addView(btnForceAccept)
    }
    if (order.destLat != 0.0 && order.destLng != 0.0) {
        card.setOnClickListener {
            openGoogleMapsNavigation(
                targetLat = order.destLat,
                targetLng = order.destLng,
                originLat = order.pickupLat,
                originLng = order.pickupLng,
                label = "Missed Order (${order.reference})"
            )
        }
    }
    card.addView(outerCol)
    return card
}
