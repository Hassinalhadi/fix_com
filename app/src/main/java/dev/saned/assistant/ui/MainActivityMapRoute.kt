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

internal fun MainActivity.buildMapTabView(): ScrollView {
    val scroll = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor("#F4F6F9"))
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20, 20, 20, 48)
    }
    container.addView(createLocationMapCard(scroll))
    scroll.addView(container)
    return scroll
}

internal fun MainActivity.createLocationMapCard(parentScroll: ScrollView? = null): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(22, 22, 22, 22)
    }

    // Header Row: Title + API Key Button
    val headerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 8)
    }
    val title = TextView(this).apply {
        text = tr("📦 توصيل الطلب", "📦 DELIVER ORDER")
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    headerRow.addView(title)

    val btnApiKey = TextView(this).apply {
        text = tr("🔑 مفتاح الخريطة", "🔑 Map Key")
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E40AF"))
        background = roundedBg("#DBEAFE", 12f)
        setPadding(18, 10, 18, 10)
        setOnClickListener { showGoogleMapsApiKeyDialog() }
    }
    btnApiKey.visibility = View.GONE
    headerRow.addView(btnApiKey)
    layout.addView(headerRow)

    // Live Status Banner
    tvRouteSimStatus = TextView(this).apply {
        val isFake = SettingsStore.isFakeLocation(_act)
        text = if (isFake) {
            tr(
                "🟢 وضع توصيل الطلب مفعل • حدد مسار التوصيل على الخريطة",
                "🟢 Order Delivery Mode Active • Select delivery path on the map"
            )
        } else {
            tr(
                "⚪ اضغط على الخريطة لتحديد موقع توصيل الطلب",
                "⚪ Tap on the map to set order delivery location"
            )
        }
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(if (isFake) "#059669" else "#475569"))
        background = roundedBg("#F8FAFC", 12f, "#E2E8F0", 2)
        setPadding(18, 14, 18, 14)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 4, 0, 10)
        }
    }
    layout.addView(tvRouteSimStatus)

    // Image 19: Centered small-to-medium toggle button for Enable Direct Order Delivery (OFF by default)
    var syncDeliverAndChangeBtns: ((Boolean) -> Unit)? = null
    chkFakeLoc = CheckBox(this).apply {
        isChecked = SettingsStore.isFakeLocation(_act)
        visibility = View.GONE
        setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (point1Lat != 0.0 && point1Lng != 0.0) {
                    SettingsStore.setFakeLat(_act, point1Lat)
                    SettingsStore.setFakeLng(_act, point1Lng)
                }
                acquireLocationWakeLock()
            } else {
                releaseLocationWakeLock()
            }
            SettingsStore.setFakeLocation(_act, isChecked)
            if (!isChecked) {
                stopRouteSimulation()
            } else if (point1Lat != 0.0 && point1Lng != 0.0) {
                SettingsStore.pushLiveLocationStep(
                    _act,
                    point1Lat,
                    point1Lng,
                    if (isRouteSimRunning) routeSimCurrentDynamicSpeedKmh else 0.0f,
                    SettingsStore.getRouteSimBearing(_act),
                    isRouteSimRunning && !isRouteSimPaused
                )
            }
            syncDeliverAndChangeBtns?.invoke(isChecked)
            updateRouteSimBannerUI()
        }
    }
    layout.addView(chkFakeLoc)

    val deliverToggleWrap = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, 4, 0, 8)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }
    val btnDeliverOrderCenterToggle = TextView(this).apply {
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setTextColor(Color.WHITE)
        setPadding(36, 18, 36, 18)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener {
            val next = !chkFakeLoc.isChecked
            chkFakeLoc.isChecked = next
            if (next) {
                SettingsStore.pushLiveLocationStep(_act, point1Lat, point1Lng, 0.0f, 0.0f, false)
            }
        }
    }
    deliverToggleWrap.addView(btnDeliverOrderCenterToggle)
    layout.addView(deliverToggleWrap)

    chkFixLoc = CheckBox(this).apply {
        text = tr("تحسين دقة إشارة الموقع", "Enhance Location Signal")
        isChecked = true
        visibility = View.GONE
    }
    layout.addView(chkFixLoc)

    // Search Row
    val searchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 6, 0, 8)
    }
    edtMapSearch = EditText(this).apply {
        hint = tr("🔍 ابحث عن حي أو مطعم أو شارع (مثال: حي الملقا الرياض)...", "🔍 Search district, restaurant, or street (e.g. Al Malqa Riyadh)...")
        textSize = 13f
        setSingleLine(true)
        background = roundedBg("#F1F5F9", 12f, "#CBD5E1", 2)
        setPadding(22, 16, 22, 16)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 10, 0)
        }
    }
    searchRow.addView(edtMapSearch)

    val btnSearchPlace = Button(this).apply {
        text = tr("بحث 🔎", "Search 🔎")
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor("#1E293B"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            val q = edtMapSearch.text.toString().trim()
            if (q.isNotEmpty()) {
                val safeQ = q.replace("'", "")
                mapWebView.evaluateJavascript("if(window.searchPlaceOnGoogleMap) window.searchPlaceOnGoogleMap('$safeQ');", null)
            }
        }
    }
    searchRow.addView(btnSearchPlace)
    layout.addView(searchRow)

    // 3-Button Mode Switcher Row: [📍 موقع واحد] [1️⃣ النقطة 1 (انطلاق)] [2️⃣ النقطة 2 (وصول)]
    val modeRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 4, 0, 8)
    }
    btnModeTeleport = Button(this).apply {
        text = tr("📍 تثبيت موقع", "📍 Pin Location")
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(14, 26, 14, 26)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 6, 0)
        }
        setOnClickListener { setMapTapSelectionMode("teleport") }
    }
    btnModePoint1 = Button(this).apply {
        text = tr("1️⃣ الاستلام (1)", "1️⃣ Pickup (1)")
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(14, 26, 14, 26)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(6, 0, 6, 0)
        }
        setOnClickListener { setMapTapSelectionMode("point1") }
    }
    btnModePoint2 = Button(this).apply {
        text = tr("2️⃣ التسليم (2)", "2️⃣ Drop-off (2)")
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(14, 26, 14, 26)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(6, 0, 0, 0)
        }
        setOnClickListener { setMapTapSelectionMode("point2") }
    }
    modeRow.addView(btnModeTeleport)
    modeRow.addView(btnModePoint1)
    modeRow.addView(btnModePoint2)
    modeRow.visibility = View.GONE
    layout.addView(modeRow)

    // 2-Point Coordinates Summary & Quick Actions Box
    val twoPtBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg("#F0FDF4", 12f, "#86EFAC", 2)
        setPadding(18, 14, 18, 14)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 8)
        }
    }

    tvTwoPointSummary = TextView(this).apply {
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#065F46"))
        setPadding(0, 0, 0, 10)
    }
    twoPtBox.addView(tvTwoPointSummary)

    val twoPtBtnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val btnEditTwoPts = TextView(this).apply {
        text = tr("✏️ تعديل الموقع", "✏️ Edit Location")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#059669", 10f)
        textSize = 12.5f
        setPadding(18, 22, 18, 22)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f).apply {
            setMargins(0, 0, 6, 0)
        }
        setOnClickListener { showEditTwoPointsDialog() }
    }
    val btnSwapTwoPts = TextView(this).apply {
        text = tr("🔄 عكس (1 ⇄ 2)", "🔄 Swap (1 ⇄ 2)")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#0284C7", 10f)
        textSize = 12.5f
        setPadding(18, 22, 18, 22)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f).apply {
            setMargins(3, 0, 3, 0)
        }
        setOnClickListener { swapPoint1AndPoint2() }
    }
    val btnBuildTwoPtRoute = TextView(this).apply {
        text = tr("🛣️ تحديث المسار", "🛣️ Update Path")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#2563EB", 10f)
        textSize = 12.5f
        setPadding(18, 22, 18, 22)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
            setMargins(6, 0, 0, 0)
        }
        setOnClickListener {
            isTwoPointsEnabledByUser = true
            updateTwoPointSummaryUI()
            if (isInit { mapWebView }) {
                mapWebView.evaluateJavascript(
                    "if(window.setTwoPointsVisible) window.setTwoPointsVisible(true); if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, true);",
                    null
                )
            }
        }
    }
    twoPtBtnRow.addView(btnEditTwoPts)
    twoPtBtnRow.addView(btnSwapTwoPts)
    twoPtBtnRow.addView(btnBuildTwoPtRoute)
    twoPtBox.addView(twoPtBtnRow)
    twoPtBox.visibility = View.GONE
    layout.addView(twoPtBox)

    // Layer Switcher + Active Order Route Loader Row
    val layerRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 8)
    }
    val btnLayerRoad = TextView(this).apply {
        text = tr("🗺️ خريطة الشوارع", "🗺️ Street Map")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#1E293B"))
        background = roundedBg("#E2E8F0", 10f)
        setPadding(18, 20, 18, 20)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 6, 0)
        }
        setOnClickListener {
            mapWebView.evaluateJavascript("if(window.setGoogleMapLayer) window.setGoogleMapLayer('roadmap');", null)
        }
    }
    val btnLayerSat = TextView(this).apply {
        text = tr("🛰️ قمر صناعي", "🛰️ Satellite")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#1E293B"))
        background = roundedBg("#E2E8F0", 10f)
        setPadding(18, 20, 18, 20)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(3, 0, 3, 0)
        }
        setOnClickListener {
            mapWebView.evaluateJavascript("if(window.setGoogleMapLayer) window.setGoogleMapLayer('hybrid');", null)
        }
    }
    val btnLayerTraffic = TextView(this).apply {
        text = tr("🚦 الزحام", "🚦 Traffic")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#1E293B"))
        background = roundedBg("#E2E8F0", 10f)
        setPadding(18, 20, 18, 20)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            setMargins(3, 0, 6, 0)
        }
        setOnClickListener {
            mapWebView.evaluateJavascript("if(window.setGoogleMapLayer) window.setGoogleMapLayer('traffic');", null)
        }
    }
    val btnLoadOrderRoute = TextView(this).apply {
        text = tr("📦 مسار طلب", "📦 Order Route")
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#7C3AED", 10f)
        setPadding(18, 20, 18, 20)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f)
        setOnClickListener { showSelectOrderForRouteDialog() }
    }
    layerRow.addView(btnLayerRoad)
    layerRow.addView(btnLayerSat)
    layerRow.addView(btnLayerTraffic)
    layerRow.addView(btnLoadOrderRoute)
    layerRow.visibility = View.GONE
    layout.addView(layerRow)

    // Image 10: Single "Change Location" toggle button (OFF by default, user-controlled ON/OFF)
    val changeLocWrap = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, 4, 0, 10)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }
    val btnChangeLocToggle = TextView(this).apply {
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setTextColor(Color.WHITE)
        setPadding(42, 22, 42, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener {
            val next = !chkFakeLoc.isChecked
            chkFakeLoc.isChecked = next
            if (next) {
                SettingsStore.pushLiveLocationStep(_act, point1Lat, point1Lng, 0.0f, 0.0f, false)
                Toast.makeText(
                    _act,
                    tr("📍 تم تفعيل تغيير الموقع (Change Location: ON)", "📍 Change Location enabled (ON)"),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                SettingsStore.setFakeLocation(_act, false)
                Toast.makeText(
                    _act,
                    tr("⚪ تم إيقاف تغيير الموقع (OFF)", "⚪ Change Location disabled (OFF)"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    changeLocWrap.addView(btnChangeLocToggle)
    layout.addView(changeLocWrap)

    syncDeliverAndChangeBtns = { active ->
        btnDeliverOrderCenterToggle.text = if (active) {
            tr("📦 توصيل الطلب المباشر (DELIVER ORDER) : مفعل ✅", "📦 Enable Direct Order Delivery : ON ✅")
        } else {
            tr("📦 توصيل الطلب المباشر (DELIVER ORDER) : مغلق ❌", "📦 Enable Direct Order Delivery : OFF ❌")
        }
        btnDeliverOrderCenterToggle.background = roundedBg(if (active) "#059669" else "#475569", 12f)

        btnChangeLocToggle.text = if (active) {
            tr("📍 تغيير الموقع (Change Location) : مفعل ✅", "📍 Change Location : ON ✅")
        } else {
            tr("📍 تغيير الموقع (Change Location) : مغلق ❌", "📍 Change Location : OFF ❌")
        }
        btnChangeLocToggle.background = roundedBg(if (active) "#2563EB" else "#475569", 12f)
    }
    syncDeliverAndChangeBtns.invoke(chkFakeLoc.isChecked)

    // Interactive Google Map Frame
    val mapFrame = FrameLayout(this).apply {
        background = roundedBg("#E2E8F0", 16f, "#CBD5E1", 2)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            920
        ).apply {
            setMargins(0, 4, 0, 10)
        }
    }

    mapWebView = WebView(this).apply {
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        webViewClient = WebViewClient()
        addJavascriptInterface(WebAppInterface(), "AndroidBridge")
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    parentScroll?.requestDisallowInterceptTouchEvent(true)
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    parentScroll?.requestDisallowInterceptTouchEvent(false)
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
    }
    mapFrame.addView(mapWebView)
    layout.addView(mapFrame)

    // Route Metrics & Speed Mode Badge
    tvRouteMetricsBadge = TextView(this).apply {
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1E3A8A"))
        background = roundedBg("#EFF6FF", 12f, "#BFDBFE", 2)
        setPadding(18, 14, 18, 14)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 10)
        }
        setOnClickListener {
            showRouteSpeedCustomizationDialog(startImmediately = false)
        }
    }
    layout.addView(tvRouteMetricsBadge)

    // Route Simulator Control Buttons Row
    val simCtrlRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, 10)
    }

    btnStartRouteSim = Button(this).apply {
        text = tr("🚗 توصيل الطلب", "🚗 DELIVER ORDER")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(22, 28, 22, 28)
        setBackgroundColor(Color.parseColor("#059669"))
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.55f).apply {
            setMargins(0, 0, 6, 0)
        }
        setOnClickListener {
            showRouteSpeedCustomizationDialog(startImmediately = true)
        }
    }
    simCtrlRow.addView(btnStartRouteSim)

    val btnSpeedDialog = Button(this).apply {
        text = tr("⚡ السرعات", "⚡ Speeds")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(18, 28, 18, 28)
        setBackgroundColor(Color.parseColor("#2563EB"))
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f).apply {
            setMargins(4, 0, 4, 0)
        }
        setOnClickListener {
            showRouteSpeedCustomizationDialog(startImmediately = false)
        }
    }
    simCtrlRow.addView(btnSpeedDialog)

    btnPauseRouteSim = Button(this).apply {
        text = "⏸️"
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(18, 28, 18, 28)
        setBackgroundColor(Color.parseColor("#D97706"))
        setTextColor(Color.WHITE)
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.55f).apply {
            setMargins(4, 0, 4, 0)
        }
        setOnClickListener {
            togglePauseRouteSimulation()
        }
    }
    simCtrlRow.addView(btnPauseRouteSim)

    btnStopRouteSim = Button(this).apply {
        text = tr("⏹️ إيقاف", "⏹️ Stop")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(18, 28, 18, 28)
        setBackgroundColor(Color.parseColor("#DC2626"))
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.75f).apply {
            setMargins(6, 0, 0, 0)
        }
        setOnClickListener {
            stopRouteSimulation()
            setMapTapSelectionMode("teleport")
            mapWebView.evaluateJavascript("if(window.clearSimulatedRoute) window.clearSimulatedRoute(); if(window.setTwoPointsVisible) window.setTwoPointsVisible(false);", null)
            Toast.makeText(
                _act,
                tr("⏹️ تم إيقاف توصيل الطلب وتثبيت الموقع الحالي", "⏹️ Order delivery stopped and current location pinned"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    simCtrlRow.addView(btnStopRouteSim)
    layout.addView(simCtrlRow)

    // Current Live Coordinates Row
    val coordsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 4, 0, 4)
    }

    edtLat = EditText(this).apply {
        hint = tr("خط العرض", "Latitude")
        val l = SettingsStore.getFakeLat(_act)
        setText(if (l != 0.0) String.format(Locale.US, "%.6f", l) else String.format(Locale.US, "%.6f", point1Lat))
        textSize = 12.5f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    coordsRow.addView(edtLat)

    edtLng = EditText(this).apply {
        hint = tr("خط الطول", "Longitude")
        val g = SettingsStore.getFakeLng(_act)
        setText(if (g != 0.0) String.format(Locale.US, "%.6f", g) else String.format(Locale.US, "%.6f", point1Lng))
        textSize = 12.5f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    coordsRow.addView(edtLng)

    val btnApplyCoords = Button(this).apply {
        text = tr("📍 تثبيت", "📍 Pin")
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor("#4F46E5"))
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setOnClickListener {
            val lt = edtLat.text.toString().toDoubleOrNull() ?: return@setOnClickListener
            val lg = edtLng.text.toString().toDoubleOrNull() ?: return@setOnClickListener
            point1Lat = lt
            point1Lng = lg
            SettingsStore.setPoint1(_act, lt, lg)
            updateTwoPointSummaryUI()
            applyImmediateSpoofLocation(lt, lg, panMap = true)
            Toast.makeText(
                _act,
                tr("✅ تم تحديث وتثبيت الموقع فوراً", "✅ Location updated and pinned immediately"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    coordsRow.addView(btnApplyCoords)
    coordsRow.visibility = View.GONE
    layout.addView(coordsRow)

    isTwoPointsEnabledByUser = false
    updateTwoPointSummaryUI()
    updateRouteMetricsUI()
    setMapTapSelectionMode("teleport")
    setupGoogleMapWebView()

    card.addView(layout)
    return card
}

internal fun MainActivity.updateTwoPointSummaryUI() {
    if (!isInit { tvTwoPointSummary }) return
    if (!isTwoPointsEnabledByUser) {
        tvTwoPointSummary.text = tr(
            "⚪ النقطة 1 والنقطة 2 غير مفعلة حالياً — اضغط على (1️⃣ الاستلام 1) أو (2️⃣ التسليم 2) لتفعيلهما",
            "⚪ Point 1 & Point 2 are currently OFF — tap (1️⃣ Pickup 1) or (2️⃣ Drop-off 2) to enable them"
        )
        return
    }
    val straightDistKm = computeDistanceMeters(point1Lat, point1Lng, point2Lat, point2Lng) / 1000.0
    tvTwoPointSummary.text = if (isAr) {
        String.format(
            Locale.US,
            "1️⃣ الاستلام: %.5f, %.5f\n2️⃣ التسليم:   %.5f, %.5f   •   المسافة: %.2f كم",
            point1Lat, point1Lng, point2Lat, point2Lng, straightDistKm
        )
    } else {
        String.format(
            Locale.US,
            "1️⃣ Pickup: %.5f, %.5f\n2️⃣ Drop-off: %.5f, %.5f   •   Distance: %.2f km",
            point1Lat, point1Lng, point2Lat, point2Lng, straightDistKm
        )
    }
}

internal fun MainActivity.setMapTapSelectionMode(mode: String) {
    mapTapMode = mode
    if (mode == "point1" || mode == "point2") {
        isTwoPointsEnabledByUser = true
    } else if (mode == "teleport" && !isRouteSimRunning) {
        isTwoPointsEnabledByUser = false
        routeWaypoints.clear()
        routeTotalMeters = 0.0
        routeTraveledMeters = 0.0
        updateRouteMetricsUI()
    }
    updateTwoPointSummaryUI()
    if (isInit { btnModeTeleport } && isInit { btnModePoint1 } && isInit { btnModePoint2 }) {
        val isTel = mode == "teleport"
        val isP1 = mode == "point1"
        val isP2 = mode == "point2"

        btnModeTeleport.setBackgroundColor(Color.parseColor(if (isTel) "#4F46E5" else "#CBD5E1"))
        btnModeTeleport.setTextColor(if (isTel) Color.WHITE else Color.parseColor("#1E293B"))

        btnModePoint1.setBackgroundColor(Color.parseColor(if (isP1) "#059669" else "#CBD5E1"))
        btnModePoint1.setTextColor(if (isP1) Color.WHITE else Color.parseColor("#1E293B"))

        btnModePoint2.setBackgroundColor(Color.parseColor(if (isP2) "#DC2626" else "#CBD5E1"))
        btnModePoint2.setTextColor(if (isP2) Color.WHITE else Color.parseColor("#1E293B"))
    }
    if (isInit { mapWebView }) {
        if (mode == "point1" || mode == "point2") {
            mapWebView.evaluateJavascript(
                "if(window.setTwoPointsVisible) window.setTwoPointsVisible(true); if(window.setClickMode) window.setClickMode('$mode');",
                null
            )
        } else {
            mapWebView.evaluateJavascript(
                "if(window.clearSimulatedRoute) window.clearSimulatedRoute(); if(window.setTwoPointsVisible) window.setTwoPointsVisible(false); if(window.setClickMode) window.setClickMode('$mode');",
                null
            )
        }
    }
}

internal fun MainActivity.swapPoint1AndPoint2() {
    isTwoPointsEnabledByUser = true
    val tmpLat = point1Lat
    val tmpLng = point1Lng
    point1Lat = point2Lat
    point1Lng = point2Lng
    point2Lat = tmpLat
    point2Lng = tmpLng
    SettingsStore.setPoint1(this, point1Lat, point1Lng)
    SettingsStore.setPoint2(this, point2Lat, point2Lng)
    updateTwoPointSummaryUI()
    applyImmediateSpoofLocation(point1Lat, point1Lng, panMap = false)
    if (isInit { mapWebView }) {
        mapWebView.evaluateJavascript(
            "if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, false);",
            null
        )
    }
    Toast.makeText(
        this,
        tr("🔄 تم عكس المسار (1 ⇄ 2) وتحديث الطريق", "🔄 Swapped path (1 ⇄ 2) and updated route"),
        Toast.LENGTH_SHORT
    ).show()
}

internal fun MainActivity.showEditTwoPointsDialog() {
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 28, 48, 16)
    }

    val info = TextView(this).apply {
        text = tr(
            "حدد إحداثيات موقع الاستلام (1) وموقع التسليم (2) لتوصيل الطلب:",
            "Specify coordinates for Pickup (1) and Drop-off (2) for order delivery:"
        )
        textSize = 12.5f
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 0, 0, 12)
    }
    layout.addView(info)

    val lblP1 = TextView(this).apply {
        text = tr("1️⃣ موقع الاستلام (خط العرض , خط الطول):", "1️⃣ Pickup Location (Lat , Lng):")
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#059669"))
    }
    layout.addView(lblP1)

    val rowP1 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 6, 0, 12)
    }
    val edtP1Lat = EditText(this).apply {
        setText(String.format(Locale.US, "%.6f", point1Lat))
        hint = tr("عرض 1", "Lat 1")
        textSize = 13f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val edtP1Lng = EditText(this).apply {
        setText(String.format(Locale.US, "%.6f", point1Lng))
        hint = tr("طول 1", "Lng 1")
        textSize = 13f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    rowP1.addView(edtP1Lat)
    rowP1.addView(edtP1Lng)
    layout.addView(rowP1)

    val lblP2 = TextView(this).apply {
        text = tr("2️⃣ موقع التسليم (خط العرض , خط الطول):", "2️⃣ Drop-off Location (Lat , Lng):")
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#DC2626"))
    }
    layout.addView(lblP2)

    val rowP2 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 6, 0, 12)
    }
    val edtP2Lat = EditText(this).apply {
        setText(String.format(Locale.US, "%.6f", point2Lat))
        hint = tr("عرض 2", "Lat 2")
        textSize = 13f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val edtP2Lng = EditText(this).apply {
        setText(String.format(Locale.US, "%.6f", point2Lng))
        hint = tr("طول 2", "Lng 2")
        textSize = 13f
        setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    rowP2.addView(edtP2Lat)
    rowP2.addView(edtP2Lng)
    layout.addView(rowP2)

    AlertDialog.Builder(this)
        .setTitle(tr("📦 إعداد إحداثيات توصيل الطلب", "📦 DELIVER ORDER Coordinates"))
        .setView(layout)
        .setPositiveButton(tr("🛣️ حفظ ورسم المسار", "🛣️ Save & Build Route")) { _, _ ->
            val p1Lt = edtP1Lat.text.toString().trim().toDoubleOrNull() ?: point1Lat
            val p1Lg = edtP1Lng.text.toString().trim().toDoubleOrNull() ?: point1Lng
            val p2Lt = edtP2Lat.text.toString().trim().toDoubleOrNull() ?: point2Lat
            val p2Lg = edtP2Lng.text.toString().trim().toDoubleOrNull() ?: point2Lng
            point1Lat = p1Lt
            point1Lng = p1Lg
            point2Lat = p2Lt
            point2Lng = p2Lg
            isTwoPointsEnabledByUser = true
            SettingsStore.setPoint1(this, point1Lat, point1Lng)
            SettingsStore.setPoint2(this, point2Lat, point2Lng)
            updateTwoPointSummaryUI()
            applyImmediateSpoofLocation(point1Lat, point1Lng, panMap = false)
            if (isInit { mapWebView }) {
                mapWebView.evaluateJavascript(
                    "if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, true);",
                    null
                )
            }
        }
        .setNegativeButton(tr("إلغاء", "Cancel"), null)
        .show()
}

internal fun MainActivity.applyImmediateSpoofLocation(lat: Double, lng: Double, panMap: Boolean = false) {
    val roundLat = String.format(Locale.US, "%.6f", lat)
    val roundLng = String.format(Locale.US, "%.6f", lng)
    if (isInit { edtLat }) edtLat.setText(roundLat)
    if (isInit { edtLng }) edtLng.setText(roundLng)
    point1Lat = lat
    point1Lng = lng
    if (!SettingsStore.isRouteSimActive(this)) {
        SettingsStore.setFakeLat(this, lat)
        SettingsStore.setFakeLng(this, lng)
    }
    SettingsStore.setPoint1(this, lat, lng)
    if (isInit { chkFakeLoc } && !chkFakeLoc.isChecked) {
        chkFakeLoc.isChecked = true
    }
    SettingsStore.setFakeLocation(this, true)
    SettingsStore.pushLiveLocationStep(
        this,
        lat = lat,
        lng = lng,
        speedKmh = if (isRouteSimRunning) routeSimCurrentDynamicSpeedKmh else 0.0f,
        bearing = SettingsStore.getRouteSimBearing(this),
        simActive = isRouteSimRunning && !isRouteSimPaused
    )
    if (panMap && isInit { mapWebView }) {
        mapWebView.evaluateJavascript("if(window.setDriverPin) window.setDriverPin($lat, $lng, 0, true);", null)
    }
    updateRouteSimBannerUI()
}

internal fun MainActivity.showRouteSpeedCustomizationDialog(startImmediately: Boolean) {
    val scrollWrap = ScrollView(this)
    val dialogLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(44, 28, 44, 20)
    }
    scrollWrap.addView(dialogLayout)

    val distKm = routeTotalMeters / 1000.0
    val infoTv = TextView(this).apply {
        text = if (distKm > 0.01) {
            if (isAr) {
                String.format(Locale.US, "🛣️ مسافة توصيل الطلب: %.2f كم\nاختر نظام السرعة لتوصيل الطلب:", distKm)
            } else {
                String.format(Locale.US, "🛣️ Order delivery distance: %.2f km\nChoose speed mode for order delivery:", distKm)
            }
        } else {
            tr(
                "اختر نظام السرعة لتوصيل الطلب (سرعات مختلفة أو سرعة مخصصة):",
                "Select speed mode for order delivery (Variable speeds or Custom speed):"
            )
        }
        textSize = 12.5f
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 0, 0, 14)
    }
    dialogLayout.addView(infoTv)

    var selectedVarMode = isVariableSpeedMode

    val modeSwitchRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, 14)
    }
    val btnSelectVariable = Button(this).apply {
        text = tr("🌊 بسرعات مختلفة", "🌊 Variable Speeds")
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 6, 0)
        }
    }
    val btnSelectCustom = Button(this).apply {
        text = tr("🎯 سرعة مخصصة", "🎯 Custom Speed")
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(6, 0, 0, 0)
        }
    }
    modeSwitchRow.addView(btnSelectVariable)
    modeSwitchRow.addView(btnSelectCustom)
    dialogLayout.addView(modeSwitchRow)

    // Container A: Variable Speeds Mode (Min Speed -> Max Speed)
    val variableContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg("#F0FDF4", 12f, "#86EFAC", 2)
        setPadding(24, 20, 24, 20)
    }

    val varDesc = TextView(this).apply {
        text = tr(
            "يتحرك المسار بسرعات متغيرة تلقائياً بين الحد الأدنى والحد الأقصى أثناء توصيل الطلب:",
            "Moves along the delivery path at varying speeds between Min and Max:"
        )
        textSize = 11.5f
        setTextColor(Color.parseColor("#065F46"))
        setPadding(0, 0, 0, 12)
    }
    variableContainer.addView(varDesc)

    val minMaxRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val minCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 8, 0)
        }
    }
    val lblMin = TextView(this).apply {
        text = tr("الحد الأدنى (كم/س)", "Min Speed (km/h)")
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#047857"))
    }
    val edtMinSpd = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        setText(routeSimMinSpeedKmh.toInt().toString())
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = roundedBg("#FFFFFF", 10f, "#6EE7B7", 2)
        setPadding(16, 16, 16, 16)
    }
    minCol.addView(lblMin)
    minCol.addView(edtMinSpd)

    val maxCol = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(8, 0, 0, 0)
        }
    }
    val lblMax = TextView(this).apply {
        text = tr("الحد الأقصى (كم/س)", "Max Speed (km/h)")
        textSize = 11.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#047857"))
    }
    val edtMaxSpd = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        setText(routeSimMaxSpeedKmh.toInt().toString())
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = roundedBg("#FFFFFF", 10f, "#6EE7B7", 2)
        setPadding(16, 16, 16, 16)
    }
    maxCol.addView(lblMax)
    maxCol.addView(edtMaxSpd)

    minMaxRow.addView(minCol)
    minMaxRow.addView(maxCol)
    variableContainer.addView(minMaxRow)

    val varPresetsLbl = TextView(this).apply {
        text = tr("نطاقات سرعات مختلفة جاهزة:", "Quick Variable Speed Ranges:")
        textSize = 11.5f
        setTextColor(Color.parseColor("#047857"))
        setPadding(0, 12, 0, 6)
    }
    variableContainer.addView(varPresetsLbl)

    val varPresetsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val varRanges = listOf(
        "🛵 20-45" to (20 to 45),
        "🚗 30-75" to (30 to 75),
        "🛣️ 45-95" to (45 to 95),
        "⚡ 65-120" to (65 to 120)
    )
    for ((lbl, pair) in varRanges) {
        val chip = TextView(this).apply {
            text = lbl
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#065F46"))
            background = roundedBg("#D1FAE5", 10f)
            setPadding(10, 12, 10, 12)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(3, 0, 3, 0)
            }
            setOnClickListener {
                edtMinSpd.setText(pair.first.toString())
                edtMaxSpd.setText(pair.second.toString())
            }
        }
        varPresetsRow.addView(chip)
    }
    variableContainer.addView(varPresetsRow)
    dialogLayout.addView(variableContainer)

    // Container B: Custom Fixed Speed Mode
    val customContainer = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg("#EFF6FF", 12f, "#93C5FD", 2)
        setPadding(24, 20, 24, 20)
    }

    val custDesc = TextView(this).apply {
        text = tr(
            "أدخل أي سرعة مخصصة تريدها (كم/س) أو اسحب المؤشر لتثبيت سرعة محددة طوال المسار:",
            "Enter any custom speed (km/h) or drag the slider to lock a specific speed along the route:"
        )
        textSize = 11.5f
        setTextColor(Color.parseColor("#1E3A8A"))
        setPadding(0, 0, 0, 10)
    }
    customContainer.addView(custDesc)

    val edtSpeed = EditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        setText(routeSimSpeedKmh.toInt().toString())
        hint = tr("السرعة المخصصة (كم/س) مثل 50", "Custom Speed (km/h) e.g. 50")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = roundedBg("#FFFFFF", 12f, "#93C5FD", 2)
        setPadding(24, 18, 24, 18)
    }
    customContainer.addView(edtSpeed)

    val tvLiveEta = TextView(this).apply {
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#1D4ED8"))
        gravity = Gravity.CENTER
        setPadding(0, 10, 0, 10)
    }
    customContainer.addView(tvLiveEta)

    fun updateDialogEtaPreview(spdKmh: Float) {
        val cleanSpd = spdKmh.coerceIn(2f, 240f)
        val mps = cleanSpd / 3.6f
        if (distKm > 0.01) {
            val totalSec = (routeTotalMeters / mps).toInt().coerceAtLeast(1)
            val mins = totalSec / 60
            val secs = totalSec % 60
            tvLiveEta.text = if (isAr) {
                String.format(Locale.US, "⚡ السرعة المخصصة: %.0f كم/س (%.1f م/ث) • الوصول خلال: %d د و %d ث", cleanSpd, mps, mins, secs)
            } else {
                String.format(Locale.US, "⚡ Custom Speed: %.0f km/h (%.1f m/s) • ETA: %d min %d sec", cleanSpd, mps, mins, secs)
            }
        } else {
            tvLiveEta.text = if (isAr) {
                String.format(Locale.US, "⚡ السرعة المخصصة: %.0f كم/س (%.1f متر/ثانية)", cleanSpd, mps)
            } else {
                String.format(Locale.US, "⚡ Custom Speed: %.0f km/h (%.1f m/s)", cleanSpd, mps)
            }
        }
    }
    updateDialogEtaPreview(routeSimSpeedKmh)

    val seekBar = SeekBar(this).apply {
        max = 175 // 5 km/h .. 180 km/h
        progress = (routeSimSpeedKmh.toInt() - 5).coerceIn(0, 175)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val spd = (progress + 5).toFloat()
                if (fromUser) {
                    edtSpeed.setText(spd.toInt().toString())
                }
                updateDialogEtaPreview(spd)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }
    customContainer.addView(seekBar)

    val presetsLabel = TextView(this).apply {
        text = tr("سرعات مخصصة سريعة:", "Quick Custom Speeds:")
        textSize = 11.5f
        setTextColor(Color.parseColor("#1E3A8A"))
        setPadding(0, 12, 0, 6)
    }
    customContainer.addView(presetsLabel)

    val presetsRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val presets = listOf(
        "🚶 12" to 12,
        "🛵 35" to 35,
        "🚗 55" to 55,
        "🛣️ 80" to 80,
        "⚡ 110" to 110
    )
    for ((lbl, valSpd) in presets) {
        val chip = TextView(this).apply {
            text = lbl
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1E40AF"))
            background = roundedBg("#DBEAFE", 10f)
            setPadding(10, 12, 10, 12)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(3, 0, 3, 0)
            }
            setOnClickListener {
                edtSpeed.setText(valSpd.toString())
                seekBar.progress = (valSpd - 5).coerceIn(0, 175)
                updateDialogEtaPreview(valSpd.toFloat())
            }
        }
        presetsRow.addView(chip)
    }
    customContainer.addView(presetsRow)
    dialogLayout.addView(customContainer)

    fun refreshModeTabsUI() {
        variableContainer.visibility = if (selectedVarMode) View.VISIBLE else View.GONE
        customContainer.visibility = if (!selectedVarMode) View.VISIBLE else View.GONE

        btnSelectVariable.setBackgroundColor(Color.parseColor(if (selectedVarMode) "#059669" else "#E2E8F0"))
        btnSelectVariable.setTextColor(if (selectedVarMode) Color.WHITE else Color.parseColor("#1E293B"))

        btnSelectCustom.setBackgroundColor(Color.parseColor(if (!selectedVarMode) "#2563EB" else "#E2E8F0"))
        btnSelectCustom.setTextColor(if (!selectedVarMode) Color.WHITE else Color.parseColor("#1E293B"))
    }

    btnSelectVariable.setOnClickListener {
        selectedVarMode = true
        refreshModeTabsUI()
    }
    btnSelectCustom.setOnClickListener {
        selectedVarMode = false
        refreshModeTabsUI()
    }
    refreshModeTabsUI()

    val chkLoop = CheckBox(this).apply {
        text = tr(
            "🔄 ذهاب وإياب لمرة واحدة (توصيل للعميل ثم العودة للمطعم والتوقف عنده)",
            "🔄 Single Round-Trip (Deliver to Customer then Return to Restaurant & Stop)"
        )
        isChecked = isRouteSimLooping
        setPadding(0, 14, 0, 0)
    }
    dialogLayout.addView(chkLoop)

    AlertDialog.Builder(this)
        .setTitle(tr("🚗 إعدادات سرعة توصيل الطلب", "🚗 DELIVER ORDER Speed Settings"))
        .setView(scrollWrap)
        .setPositiveButton(
            if (startImmediately) {
                tr("🚀 توصيل الطلب الآن", "🚀 DELIVER ORDER NOW")
            } else {
                tr("💾 حفظ إعدادات السرعة", "💾 Save Speed Settings")
            }
        ) { _, _ ->
            isVariableSpeedMode = selectedVarMode
            isRouteSimLooping = chkLoop.isChecked
            SettingsStore.setRouteSimLoopOnce(this, isRouteSimLooping)

            val minV = edtMinSpd.text.toString().trim().toFloatOrNull()?.coerceIn(2.0f, 220.0f) ?: 30.0f
            val maxV = edtMaxSpd.text.toString().trim().toFloatOrNull()?.coerceIn(minV, 240.0f) ?: 75.0f
            routeSimMinSpeedKmh = minV
            routeSimMaxSpeedKmh = maxV

            val chosenCustomSpd = edtSpeed.text.toString().trim().toFloatOrNull()?.coerceIn(2.0f, 240.0f) ?: 45.0f
            routeSimSpeedKmh = chosenCustomSpd
            routeSimCurrentDynamicSpeedKmh = if (isVariableSpeedMode) ((minV + maxV) / 2.0f) else chosenCustomSpd

            SettingsStore.setVariableSpeedEnabled(this, isVariableSpeedMode)
            SettingsStore.setRouteSimMinSpeedKmh(this, routeSimMinSpeedKmh)
            SettingsStore.setRouteSimMaxSpeedKmh(this, routeSimMaxSpeedKmh)
            SettingsStore.setRouteSimSpeedKmh(this, routeSimSpeedKmh)

            updateRouteMetricsUI()
            if (startImmediately || isRouteSimRunning) {
                startOrResumeRouteSimulation()
            } else {
                val msg = if (isVariableSpeedMode) {
                    tr(
                        "✅ تم تفعيل السرعات المختلفة (${minV.toInt()} - ${maxV.toInt()} كم/س)",
                        "✅ Variable speeds enabled (${minV.toInt()} - ${maxV.toInt()} km/h)"
                    )
                } else {
                    tr(
                        "✅ تم ضبط السرعة المخصصة على ${chosenCustomSpd.toInt()} كم/س",
                        "✅ Custom speed set to ${chosenCustomSpd.toInt()} km/h"
                    )
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
        .setNegativeButton(tr("إلغاء", "Cancel"), null)
        .show()
}

internal fun MainActivity.showGoogleMapsApiKeyDialog() {
    val _act = this
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 28, 48, 16)
    }
    val tv = TextView(this).apply {
        text = tr(
            "تعمل الخرائط المدمجة وتوجيه مسار توصيل الطلب تلقائياً بدون مفتاح.\nوإذا كان لديك مفتاح خاص بك (اختياري)، يمكنك إدخاله هنا:",
            "Built-in street maps and order delivery routing work automatically without a key.\nIf you have your own API key (optional), you can enter it here:"
        )
        textSize = 12.5f
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 0, 0, 14)
    }
    layout.addView(tv)

    val edtKey = EditText(this).apply {
        hint = tr("اختياري — اتركه فارغاً للوضع التلقائي", "Optional — leave blank for automatic routing")
        setText(SettingsStore.getGoogleMapsApiKey(_act))
        textSize = 13.5f
        setSingleLine(true)
    }
    layout.addView(edtKey)

    AlertDialog.Builder(this)
        .setTitle(tr("🔑 إعداد مفتاح الخريطة", "🔑 Map API Key Settings"))
        .setView(layout)
        .setPositiveButton(tr("حفظ وإعادة تحميل الخريطة", "Save & Reload Map")) { _, _ ->
            val key = edtKey.text.toString().trim()
            SettingsStore.setGoogleMapsApiKey(this, key)
            setupGoogleMapWebView()
            Toast.makeText(
                this,
                tr("✅ تم تحديث إعدادات الخريطة", "✅ Map settings updated"),
                Toast.LENGTH_SHORT
            ).show()
        }
        .setNegativeButton(tr("إغلاق", "Close"), null)
        .show()
}

internal fun MainActivity.showOrderRouteQuickPickerDialog(order: OrderModel) {
    val curLat = edtLat.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLat(this).takeIf { it != 0.0 } ?: order.pickupLat
    val curLng = edtLng.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLng(this).takeIf { it != 0.0 } ?: order.pickupLng
    val options = mutableListOf<String>()
    val actions = mutableListOf<() -> Unit>()

    if (order.pickupLat != 0.0 && order.pickupLng != 0.0) {
        options.add(
            tr(
                "🏪 التوجه إلى المطعم (${order.restaurant.ifEmpty { "المطعم" }})",
                "🏪 Go to Pickup (${order.restaurant.ifEmpty { "Pickup" }})"
            )
        )
        actions.add {
            switchTab(3)
            point1Lat = if (curLat != 0.0) curLat else order.pickupLat - 0.008
            point1Lng = if (curLng != 0.0) curLng else order.pickupLng - 0.008
            point2Lat = order.pickupLat
            point2Lng = order.pickupLng
            isTwoPointsEnabledByUser = true
            SettingsStore.setPoint1(this, point1Lat, point1Lng)
            SettingsStore.setPoint2(this, point2Lat, point2Lng)
            updateTwoPointSummaryUI()
            mapWebView.evaluateJavascript("if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, true);", null)
        }
    }
    if (order.destLat != 0.0 && order.destLng != 0.0) {
        val fromLat = if (order.pickupLat != 0.0) order.pickupLat else curLat
        val fromLng = if (order.pickupLng != 0.0) order.pickupLng else curLng
        options.add(
            tr(
                "📍 توصيل الطلب من المطعم إلى العميل",
                "📍 Deliver Order to Customer"
            )
        )
        actions.add {
            switchTab(3)
            point1Lat = fromLat
            point1Lng = fromLng
            point2Lat = order.destLat
            point2Lng = order.destLng
            isTwoPointsEnabledByUser = true
            SettingsStore.setPoint1(this, point1Lat, point1Lng)
            SettingsStore.setPoint2(this, point2Lat, point2Lng)
            updateTwoPointSummaryUI()
            mapWebView.evaluateJavascript("if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, true);", null)
        }
    }
    if (order.pickupLat != 0.0 && order.pickupLng != 0.0) {
        options.add(
            tr(
                "⚡ الوصول المباشر إلى المطعم",
                "⚡ Direct Arrival at Pickup"
            )
        )
        actions.add {
            applyImmediateSpoofLocation(order.pickupLat, order.pickupLng, panMap = true)
            Toast.makeText(
                this,
                tr("📍 تم تحديث موقع الاستلام", "📍 Updated pickup location"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    if (order.destLat != 0.0 && order.destLng != 0.0) {
        options.add(
            tr(
                "⚡ الوصول المباشر إلى العميل",
                "⚡ Direct Arrival at Customer"
            )
        )
        actions.add {
            applyImmediateSpoofLocation(order.destLat, order.destLng, panMap = true)
            Toast.makeText(
                this,
                tr("📍 تم تحديث موقع التسليم", "📍 Updated drop-off location"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    if (options.isEmpty()) {
        Toast.makeText(
            this,
            tr("⚠️ لا تتوفر إحداثيات لهذا الطلب بعد", "⚠️ No coordinates available for this order yet"),
            Toast.LENGTH_SHORT
        ).show()
        return
    }

    AlertDialog.Builder(this)
        .setTitle(
            tr(
                "📦 توصيل الطلب #${order.reference.ifEmpty { order.id.toString() }}",
                "📦 DELIVER ORDER #${order.reference.ifEmpty { order.id.toString() }}"
            )
        )
        .setItems(options.toTypedArray()) { _, which ->
            actions[which].invoke()
        }
        .setNegativeButton(tr("إغلاق", "Close"), null)
        .show()
}

internal fun MainActivity.showSelectOrderForRouteDialog() {
    val jsonStr = SettingsStore.getOrdersLog(this)
    val array = try { JSONArray(jsonStr) } catch (_: Throwable) { JSONArray() }
    val ordersWithCoords = mutableListOf<OrderModel>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val m = OrderModel.fromJson(item)
        if ((m.pickupLat != 0.0 && m.pickupLng != 0.0) || (m.destLat != 0.0 && m.destLng != 0.0)) {
            if (ordersWithCoords.none { isSameOrderUi(it, m) }) {
                ordersWithCoords.add(m)
            }
        }
    }
    if (ordersWithCoords.isEmpty()) {
        Toast.makeText(
            this,
            tr(
                "اضغط مباشرة على الخريطة لتحديد مسار التوصيل أو انتظر وصول طلب",
                "Tap directly on the map to set delivery path, or wait for an order"
            ),
            Toast.LENGTH_LONG
        ).show()
        return
    }
    val labels = ordersWithCoords.map { o ->
        val idStr = if (o.reference.isNotEmpty()) "#${o.reference.removePrefix("#")}" else "#${o.id}"
        "$idStr — ${o.restaurant.ifEmpty { tr("طلب", "Order") }} (${localizeStatusText(o.status)})"
    }.toTypedArray()

    AlertDialog.Builder(this)
        .setTitle(tr("📦 اختر طلباً للتوصيل", "📦 Select Order to Deliver"))
        .setItems(labels) { _, which ->
            showOrderRouteQuickPickerDialog(ordersWithCoords[which])
        }
        .setNegativeButton(tr("إلغاء", "Cancel"), null)
        .show()
}

internal fun MainActivity.computeInstantSimulationSpeedKmh(segIdx: Int): Float {
    if (!isVariableSpeedMode) {
        return routeSimSpeedKmh.coerceIn(2.0f, 240.0f)
    }
    val minS = routeSimMinSpeedKmh.coerceIn(2.0f, 220.0f)
    val maxS = routeSimMaxSpeedKmh.coerceIn(minS, 240.0f)
    if (maxS - minS < 1.0f) return minS

    // Check upcoming street turn angle to decelerate realistically at corners
    var turnAngleDeg = 0.0f
    if (segIdx + 2 < routeWaypoints.size) {
        val a = routeWaypoints[segIdx]
        val b = routeWaypoints[segIdx + 1]
        val c = routeWaypoints[segIdx + 2]
        val brg1 = computeCompassBearing(a.first, a.second, b.first, b.second)
        val brg2 = computeCompassBearing(b.first, b.second, c.first, c.second)
        var diff = kotlin.math.abs(brg2 - brg1)
        if (diff > 180.0f) diff = 360.0f - diff
        turnAngleDeg = diff
    }

    // Smooth organic oscillation + turn slowdown
    val wave = (kotlin.math.sin(routeTickCounter * 0.18) + 1.0) * 0.5 // 0.0 .. 1.0
    val jitter = ((System.nanoTime() % 1000L) / 1000.0 - 0.5) * 0.08
    var factor = (wave + jitter).coerceIn(0.0, 1.0)
    if (turnAngleDeg > 30.0f) {
        val turnPenalty = ((turnAngleDeg - 30.0f) / 90.0f).coerceIn(0.0f, 0.85f)
        factor *= (1.0 - turnPenalty)
    }
    val targetSpd = (minS + (maxS - minS) * factor).toFloat()
    // Smooth transition from previous tick speed (realistic vehicle inertia)
    routeSimCurrentDynamicSpeedKmh = (routeSimCurrentDynamicSpeedKmh * 0.65f + targetSpd * 0.35f).coerceIn(minS, maxS)
    return routeSimCurrentDynamicSpeedKmh
}

internal fun MainActivity.updateSimCoordinateInputs(lat: Double, lng: Double, bearing: Float) {
    val rLat = String.format(Locale.US, "%.6f", lat)
    val rLng = String.format(Locale.US, "%.6f", lng)
    if (isInit { edtLat }) edtLat.setText(rLat)
    if (isInit { edtLng }) edtLng.setText(rLng)
    if (isInit { mapWebView }) {
        val pct = if (routeTotalMeters > 0) ((routeTraveledMeters / routeTotalMeters) * 100.0).coerceIn(0.0, 100.0) else 0.0
        mapWebView.evaluateJavascript("if(window.setDriverPin) window.setDriverPin($lat, $lng, $bearing, false, $pct);", null)
    }
}

internal fun MainActivity.startOrResumeRouteSimulation() {
    isTwoPointsEnabledByUser = true
    updateTwoPointSummaryUI()
    if (routeWaypoints.size < 2 || routeTotalMeters <= 0.5) {
        if (isInit { mapWebView }) {
            mapWebView.evaluateJavascript(
                "if(window.buildStreetRoute) window.buildStreetRoute($point1Lat, $point1Lng, $point2Lat, $point2Lng, false);",
                null
            )
        }
        Toast.makeText(
            this,
            tr(
                "🛣️ جاري تجهيز مسار توصيل الطلب...",
                "🛣️ Preparing order delivery path..."
            ),
            Toast.LENGTH_SHORT
        ).show()
        mainHandler.postDelayed({
            if (routeWaypoints.size >= 2 && routeTotalMeters > 0.5) {
                startOrResumeRouteSimulation()
            }
        }, 900L)
        return
    }
    if (isInit { chkFakeLoc } && !chkFakeLoc.isChecked) {
        Toast.makeText(
            this,
            tr("⚠️ يرجى تشغيل زر (تغيير الموقع / توصيل الطلب المباشر) أولاً لتفعيل التحرك", "⚠️ Please turn ON (Change Location / Direct Order Delivery) first"),
            Toast.LENGTH_LONG
        ).show()
        return
    }
    if (routeTraveledMeters >= routeTotalMeters - 1.0) {
        routeTraveledMeters = 0.0
        isRouteSimForward = true
    }
    routeSimCurrentDynamicSpeedKmh = if (isVariableSpeedMode) {
        (routeSimMinSpeedKmh + routeSimMaxSpeedKmh) / 2.0f
    } else {
        routeSimSpeedKmh
    }
    isRouteSimRunning = true
    isRouteSimPaused = false
    if (isInit { btnPauseRouteSim }) {
        btnPauseRouteSim.visibility = View.VISIBLE
        btnPauseRouteSim.text = "⏸️"
    }
    mainHandler.removeCallbacks(routeSimTickRunnable)
    mainHandler.post(routeSimTickRunnable)
    val toastMsg = if (isVariableSpeedMode) {
        tr(
            "🚗 بدأ توصيل الطلب بسرعات مختلفة (${routeSimMinSpeedKmh.toInt()}-${routeSimMaxSpeedKmh.toInt()} كم/س)",
            "🚗 Started order delivery with variable speeds (${routeSimMinSpeedKmh.toInt()}-${routeSimMaxSpeedKmh.toInt()} km/h)"
        )
    } else {
        tr(
            "🚗 بدأ توصيل الطلب بسرعة مخصصة ${routeSimSpeedKmh.toInt()} كم/س",
            "🚗 Started order delivery at custom speed ${routeSimSpeedKmh.toInt()} km/h"
        )
    }
    Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
}

internal fun MainActivity.togglePauseRouteSimulation() {
    if (!isRouteSimRunning) return
    isRouteSimPaused = !isRouteSimPaused
    if (isRouteSimPaused) {
        mainHandler.removeCallbacks(routeSimTickRunnable)
        val lat = edtLat.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLat(this)
        val lng = edtLng.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLng(this)
        SettingsStore.pushLiveLocationStep(this, lat, lng, 0.0f, SettingsStore.getRouteSimBearing(this), false)
        if (isInit { btnPauseRouteSim }) btnPauseRouteSim.text = "▶️"
        Toast.makeText(
            this,
            tr("⏸️ تم إيقاف حركة السيارة مؤقتاً في نفس النقطة", "⏸️ Vehicle movement paused at current point"),
            Toast.LENGTH_SHORT
        ).show()
    } else {
        if (isInit { btnPauseRouteSim }) btnPauseRouteSim.text = "⏸️"
        mainHandler.post(routeSimTickRunnable)
        Toast.makeText(
            this,
            tr("▶️ تم استئناف توصيل الطلب", "▶️ Order delivery resumed"),
            Toast.LENGTH_SHORT
        ).show()
    }
    updateRouteSimBannerUI()
}

internal fun MainActivity.stopRouteSimulation() {
    isRouteSimRunning = false
    isRouteSimPaused = false
    routeTraveledMeters = 0.0
    mainHandler.removeCallbacks(routeSimTickRunnable)
    val lat = if (isInit { edtLat }) (edtLat.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLat(this)) else SettingsStore.getFakeLat(this)
    val lng = if (isInit { edtLng }) (edtLng.text.toString().toDoubleOrNull() ?: SettingsStore.getFakeLng(this)) else SettingsStore.getFakeLng(this)
    SettingsStore.setRouteSimActive(this, false)
    if (lat != 0.0 && lng != 0.0 && SettingsStore.isFakeLocation(this)) {
        SettingsStore.pushLiveLocationStep(this, lat, lng, 0.0f, 0.0f, false)
    }
    if (isInit { btnPauseRouteSim }) btnPauseRouteSim.visibility = View.GONE
    if (isInit { btnStartRouteSim }) {
        btnStartRouteSim.text = tr("🚗 توصيل الطلب", "🚗 DELIVER ORDER")
    }
    updateRouteSimBannerUI()
    updateRouteMetricsUI()
}

internal fun MainActivity.updateRouteSimBannerUI() {
    if (!isInit { tvRouteSimStatus }) return
    val lat = if (isInit { edtLat }) edtLat.text.toString() else ""
    val lng = if (isInit { edtLng }) edtLng.text.toString() else ""
    when {
        isRouteSimRunning && !isRouteSimPaused -> {
            val remMeters = (routeTotalMeters - routeTraveledMeters).coerceAtLeast(0.0)
            val remKm = remMeters / 1000.0
            val activeSpd = if (isVariableSpeedMode) routeSimCurrentDynamicSpeedKmh else routeSimSpeedKmh
            val spdMps = (activeSpd / 3.6).coerceAtLeast(0.5)
            val remSec = (remMeters / spdMps).toInt()
            tvRouteSimStatus.text = if (isAr) {
                String.format(
                    Locale.US,
                    "🚗 جاري توصيل الطلب • السرعة الآن: %.0f كم/س • المتبقي: %.2f كم (%d:%02d د) • 📍 %s, %s",
                    activeSpd, remKm, remSec / 60, remSec % 60, lat, lng
                )
            } else {
                String.format(
                    Locale.US,
                    "🚗 Delivering Order • Current Speed: %.0f km/h • Remaining: %.2f km (%d:%02d) • 📍 %s, %s",
                    activeSpd, remKm, remSec / 60, remSec % 60, lat, lng
                )
            }
            tvRouteSimStatus.setTextColor(Color.parseColor("#047857"))
            tvRouteSimStatus.background = roundedBg("#ECFDF5", 12f, "#6EE7B7", 2)
        }
        isRouteSimRunning && isRouteSimPaused -> {
            tvRouteSimStatus.text = tr(
                "⏸️ توصيل الطلب متوقف مؤقتاً عند 📍 $lat, $lng (اضغط ▶️ للاستئناف)",
                "⏸️ Order delivery paused at 📍 $lat, $lng (Tap ▶️ to resume)"
            )
            tvRouteSimStatus.setTextColor(Color.parseColor("#B45309"))
            tvRouteSimStatus.background = roundedBg("#FFFBEB", 12f, "#FCD34D", 2)
        }
        SettingsStore.isFakeLocation(this) -> {
            tvRouteSimStatus.text = tr(
                "🟢 موقع التوصيل نشط وثابت عند 📍 $lat, $lng",
                "🟢 Delivery location active and pinned at 📍 $lat, $lng"
            )
            tvRouteSimStatus.setTextColor(Color.parseColor("#059669"))
            tvRouteSimStatus.background = roundedBg("#F8FAFC", 12f, "#E2E8F0", 2)
        }
        else -> {
            tvRouteSimStatus.text = tr(
                "⚪ اضغط على الخريطة لتحديد موقع توصيل الطلب",
                "⚪ Tap on the map to set order delivery location"
            )
            tvRouteSimStatus.setTextColor(Color.parseColor("#475569"))
            tvRouteSimStatus.background = roundedBg("#F8FAFC", 12f, "#E2E8F0", 2)
        }
    }
}

internal fun MainActivity.updateRouteMetricsUI() {
    if (!isInit { tvRouteMetricsBadge }) return
    val speedSummary = if (isVariableSpeedMode) {
        if (isAr) {
            "بسرعات مختلفة (${routeSimMinSpeedKmh.toInt()}-${routeSimMaxSpeedKmh.toInt()} كم/س)"
        } else {
            "Variable Speeds (${routeSimMinSpeedKmh.toInt()}-${routeSimMaxSpeedKmh.toInt()} km/h)"
        }
    } else {
        if (isAr) {
            "سرعة مخصصة (${routeSimSpeedKmh.toInt()} كم/س)"
        } else {
            "Custom Speed (${routeSimSpeedKmh.toInt()} km/h)"
        }
    }
    if (routeTotalMeters > 1.0 && routeWaypoints.size >= 2) {
        val totalKm = routeTotalMeters / 1000.0
        val remKm = ((routeTotalMeters - routeTraveledMeters).coerceAtLeast(0.0)) / 1000.0
        val refSpd = if (isVariableSpeedMode) ((routeSimMinSpeedKmh + routeSimMaxSpeedKmh) / 2.0f) else routeSimSpeedKmh
        val mps = (refSpd / 3.6).coerceAtLeast(0.5)
        val etaSec = ((routeTotalMeters - routeTraveledMeters).coerceAtLeast(0.0) / mps).toInt()
        tvRouteMetricsBadge.text = if (isAr) {
            String.format(
                Locale.US,
                "🛣️ مسار (1 ➔ 2): %.2f كم (المتبقي %.2f كم) • %s • الوصول ≈ %d د %d ث (اضغط لتعديل السرعة ⚡)",
                totalKm, remKm, speedSummary, etaSec / 60, etaSec % 60
            )
        } else {
            String.format(
                Locale.US,
                "🛣️ Route (1 ➔ 2): %.2f km (Rem %.2f km) • %s • ETA ≈ %d m %d s (Tap to edit speed ⚡)",
                totalKm, remKm, speedSummary, etaSec / 60, etaSec % 60
            )
        }
    } else {
        tvRouteMetricsBadge.text = tr(
            "🛣️ مسار التوصيل: حدد موقع الاستلام والتسليم على الخريطة • الوضع الحالي: $speedSummary",
            "🛣️ Delivery Path: Set Pickup & Drop-off on the map • Current Mode: $speedSummary"
        )
    }
}

internal fun MainActivity.computeDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
        Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
        Math.sin(dLon / 2) * Math.sin(dLon / 2)
    val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    return r * c
}

internal fun MainActivity.computeCompassBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val dLon = Math.toRadians(lon2 - lon1)
    val y = Math.sin(dLon) * Math.cos(phi2)
    val x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon)
    val brg = (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
    return if (brg.isNaN()) 0.0f else brg.toFloat()
}

internal fun MainActivity.setupGoogleMapWebView() {
    val gMapsKey = SettingsStore.getGoogleMapsApiKey(this).replace("'", "")
    val mapLang = if (isAr) "ar" else "en"
    val mapDir = if (isAr) "rtl" else "ltr"
    val hudDefault = tr("خريطة المسار • اضغط ضغطة واحدة لتحديد الموقع 📍", "Route Map • Single tap to set location 📍")
    val hudPoint1 = tr("خريطة التوصيل • اضغط ضغطة واحدة لتحديد موقع الاستلام 1️⃣", "Delivery Map • Single tap to set pickup location 1️⃣")
    val hudPoint2 = tr("خريطة التوصيل • اضغط ضغطة واحدة لتحديد موقع التسليم 2️⃣", "Delivery Map • Single tap to set drop-off location 2️⃣")
    val hudTeleport = tr("خريطة المسار • اضغط ضغطة واحدة لتحديد الموقع 📍", "Route Map • Single tap to set location 📍")
    val hudTapProgressPrefix = tr("📍 اضغط 3 مرات لتثبيت الموقع ", "📍 Tap 3 times to pin location ")
    val hudTapPinnedMsg = tr("✅ تم تثبيت الموقع بنجاح!", "✅ Location Pinned!")
    val hudMovingPrefix = tr("🚗 جاري توصيل الطلب (", "🚗 Delivering Order (")

    val html = """
        <!DOCTYPE html>
        <html dir="$mapDir" lang="$mapLang">
        <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
            <link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" />
            <script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
            <style>
                body, html, #map { margin: 0; padding: 0; width: 100%; height: 100%; font-family: sans-serif; background: #e5e3df; }
                .gmap-badge {
                    position: absolute; bottom: 8px; left: 8px; z-index: 999;
                    background: rgba(255,255,255,0.94); color: #1a73e8;
                    padding: 5px 12px; border-radius: 8px; font-size: 11px; font-weight: bold;
                    box-shadow: 0 1px 4px rgba(0,0,0,0.25); pointer-events: none;
                }
                .car-marker-icon {
                    width: 18px; height: 18px; border-radius: 50%;
                    background: #0ea5e9;
                    border: 3px solid #ffffff;
                    box-shadow: 0 0 0 7px rgba(14, 165, 233, 0.28), 0 2px 6px rgba(0,0,0,0.35);
                    box-sizing: border-box;
                }
                .pt1-marker-icon {
                    display: flex; align-items: center; justify-content: center;
                    width: 30px; height: 30px; border-radius: 50%;
                    background: #059669; color: #fff; font-size: 14px; font-weight: bold;
                    border: 2px solid #ffffff; box-shadow: 0 2px 6px rgba(0,0,0,0.4);
                }
                .pt2-marker-icon {
                    display: flex; align-items: center; justify-content: center;
                    width: 30px; height: 30px; border-radius: 50%;
                    background: #dc2626; color: #fff; font-size: 14px; font-weight: bold;
                    border: 2px solid #ffffff; box-shadow: 0 2px 6px rgba(0,0,0,0.4);
                }
            </style>
        </head>
        <body>
            <div id="map"></div>
            <div class="gmap-badge" id="hudBadge">$hudDefault</div>
            <script>
                var pt1Lat = $point1Lat;
                var pt1Lng = $point1Lng;
                var pt2Lat = $point2Lat;
                var pt2Lng = $point2Lng;
                var curLat = pt1Lat;
                var curLng = pt1Lng;
                var clickMode = 'teleport';
                var googleApiKey = '$gMapsKey';

                var map = L.map('map', { zoomControl: true, doubleClickZoom: false }).setView([pt1Lat, pt1Lng], 14);

                var googleRoadmap = L.tileLayer('https://mt1.google.com/vt/lyrs=m&hl=$mapLang&x={x}&y={y}&z={z}', {
                    maxZoom: 21,
                    attribution: 'Google Maps'
                });
                var googleHybrid = L.tileLayer('https://mt1.google.com/vt/lyrs=y&hl=$mapLang&x={x}&y={y}&z={z}', {
                    maxZoom: 21,
                    attribution: 'Google Satellite'
                });
                var googleTraffic = L.tileLayer('https://mt1.google.com/vt/lyrs=m,traffic&hl=$mapLang&x={x}&y={y}&z={z}', {
                    maxZoom: 21,
                    attribution: 'Google Traffic'
                });
                googleRoadmap.addTo(map);
                var currentLayer = googleRoadmap;

                window.setGoogleMapLayer = function(mode) {
                    map.removeLayer(currentLayer);
                    if (mode === 'hybrid') currentLayer = googleHybrid;
                    else if (mode === 'traffic') currentLayer = googleTraffic;
                    else currentLayer = googleRoadmap;
                    currentLayer.addTo(map);
                };

                window.invalidateMapSize = function() {
                    setTimeout(function() { map.invalidateSize(); }, 120);
                };

                var driverIcon = L.divIcon({
                    className: '',
                    html: '<div class="car-marker-icon" id="driverCarBox"></div>',
                    iconSize: [18, 18],
                    iconAnchor: [9, 9]
                });
                var pt1Icon = L.divIcon({
                    className: '',
                    html: '<div class="pt1-marker-icon">1</div>',
                    iconSize: [30, 30],
                    iconAnchor: [15, 15]
                });
                var pt2Icon = L.divIcon({
                    className: '',
                    html: '<div class="pt2-marker-icon">2</div>',
                    iconSize: [30, 30],
                    iconAnchor: [15, 15]
                });

                var twoPointsVisible = false;
                var point1Marker = L.marker([pt1Lat, pt1Lng], { icon: pt1Icon, draggable: true });
                var point2Marker = L.marker([pt2Lat, pt2Lng], { icon: pt2Icon, draggable: true });
                var driverMarker = L.marker([curLat, curLng], { icon: driverIcon, draggable: true, zIndexOffset: 500 }).addTo(map);
                var routePolyline = null;
                var routeShadowLine = null;

                window.setTwoPointsVisible = function(visible) {
                    twoPointsVisible = !!visible;
                    if (twoPointsVisible) {
                        if (!map.hasLayer(point1Marker)) point1Marker.addTo(map);
                        if (!map.hasLayer(point2Marker)) point2Marker.addTo(map);
                    } else {
                        if (map.hasLayer(point1Marker)) map.removeLayer(point1Marker);
                        if (map.hasLayer(point2Marker)) map.removeLayer(point2Marker);
                    }
                };

                window.setClickMode = function(m) {
                    clickMode = m;
                    var badge = document.getElementById('hudBadge');
                    if (badge) {
                        if (m === 'point1') badge.innerText = '$hudPoint1';
                        else if (m === 'point2') badge.innerText = '$hudPoint2';
                        else badge.innerText = '$hudTeleport';
                    }
                };

                point1Marker.on('dragend', function() {
                    var pos = point1Marker.getLatLng();
                    pt1Lat = pos.lat;
                    pt1Lng = pos.lng;
                    if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                        window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                    }
                    window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                });

                point2Marker.on('dragend', function() {
                    var pos = point2Marker.getLatLng();
                    pt2Lat = pos.lat;
                    pt2Lng = pos.lng;
                    if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                        window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                    }
                    window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                });

                driverMarker.on('dragend', function() {
                    var pos = driverMarker.getLatLng();
                    curLat = pos.lat;
                    curLng = pos.lng;
                    if (window.AndroidBridge && window.AndroidBridge.onLocationMoved) {
                        window.AndroidBridge.onLocationMoved(curLat, curLng);
                    }
                });

                var mapTapCount = 0;
                var lastMapTapTime = 0;
                var mapTapResetTimer = null;

                function restoreDefaultHudBadge() {
                    var badge = document.getElementById('hudBadge');
                    if (!badge) return;
                    if (clickMode === 'point1') badge.innerText = '$hudPoint1';
                    else if (clickMode === 'point2') badge.innerText = '$hudPoint2';
                    else badge.innerText = '$hudTeleport';
                }

                map.on('click', function(e) {
                    if (mapTapResetTimer) {
                        clearTimeout(mapTapResetTimer);
                        mapTapResetTimer = null;
                    }
                    var badge = document.getElementById('hudBadge');
                    if (badge) {
                        badge.innerText = '$hudTapPinnedMsg';
                        mapTapResetTimer = setTimeout(function() {
                            restoreDefaultHudBadge();
                        }, 1400);
                    }

                    var targetLat = e.latlng.lat;
                    var targetLng = e.latlng.lng;
                    if (clickMode === 'teleport') {
                        curLat = targetLat;
                        curLng = targetLng;
                        driverMarker.setLatLng([curLat, curLng]);
                        if (window.AndroidBridge && window.AndroidBridge.onLocationMoved) {
                            window.AndroidBridge.onLocationMoved(curLat, curLng);
                        }
                    } else if (clickMode === 'point1') {
                        pt1Lat = targetLat;
                        pt1Lng = targetLng;
                        curLat = targetLat;
                        curLng = targetLng;
                        point1Marker.setLatLng([pt1Lat, pt1Lng]);
                        driverMarker.setLatLng([pt1Lat, pt1Lng]);
                        if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                            window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, true);
                        }
                        window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                    } else {
                        pt2Lat = targetLat;
                        pt2Lng = targetLng;
                        point2Marker.setLatLng([pt2Lat, pt2Lng]);
                        if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                            window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                        }
                        window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, true);
                    }
                });

                window.setDriverPin = function(newLat, newLng, bearing, shouldPan, pct) {
                    curLat = newLat;
                    curLng = newLng;
                    driverMarker.setLatLng([newLat, newLng]);
                    if (shouldPan) {
                        map.panTo([newLat, newLng]);
                    }
                    var badge = document.getElementById('hudBadge');
                    if (badge && pct !== undefined && pct > 0) {
                        badge.innerText = '$hudMovingPrefix' + pct.toFixed(0) + '%)';
                    }
                };

                window.clearSimulatedRoute = function() {
                    if (routePolyline) { map.removeLayer(routePolyline); routePolyline = null; }
                    if (routeShadowLine) { map.removeLayer(routeShadowLine); routeShadowLine = null; }
                };

                function drawRouteCoordinates(coordsLatLng, promptSpeedDialog) {
                    window.clearSimulatedRoute();
                    if (!coordsLatLng || coordsLatLng.length < 2) return;
                    window.setTwoPointsVisible(true);
                    var startPt = coordsLatLng[0];
                    var endPt = coordsLatLng[coordsLatLng.length - 1];
                    point1Marker.setLatLng(startPt);
                    point2Marker.setLatLng(endPt);
                    routeShadowLine = L.polyline(coordsLatLng, { color: '#1e3a8a', weight: 9, opacity: 0.35 }).addTo(map);
                    routePolyline = L.polyline(coordsLatLng, { color: '#1a73e8', weight: 6, opacity: 0.95 }).addTo(map);
                    map.fitBounds(routePolyline.getBounds(), { padding: [35, 35] });

                    if (window.AndroidBridge && window.AndroidBridge.onRoutePathReady) {
                        window.AndroidBridge.onRoutePathReady(JSON.stringify(coordsLatLng), !!promptSpeedDialog);
                    }
                }

                function decodeGooglePolyline(encoded) {
                    var points = [];
                    var index = 0, len = encoded.length;
                    var lat = 0, lng = 0;
                    while (index < len) {
                        var b, shift = 0, result = 0;
                        do {
                            b = encoded.charCodeAt(index++) - 63;
                            result |= (b & 0x1f) << shift;
                            shift += 5;
                        } while (b >= 0x20);
                        var dlat = ((result & 1) !== 0 ? ~(result >> 1) : (result >> 1));
                        lat += dlat;
                        shift = 0;
                        result = 0;
                        do {
                            b = encoded.charCodeAt(index++) - 63;
                            result |= (b & 0x1f) << shift;
                            shift += 5;
                        } while (b >= 0x20);
                        var dlng = ((result & 1) !== 0 ? ~(result >> 1) : (result >> 1));
                        lng += dlng;
                        points.push([lat / 1E5, lng / 1E5]);
                    }
                    return points;
                }

                window.buildStreetRoute = function(startLat, startLng, endLat, endLng, promptSpeedDialog) {
                    window.setTwoPointsVisible(true);
                    pt1Lat = startLat;
                    pt1Lng = startLng;
                    pt2Lat = endLat;
                    pt2Lng = endLng;
                    curLat = startLat;
                    curLng = startLng;
                    point1Marker.setLatLng([startLat, startLng]);
                    point2Marker.setLatLng([endLat, endLng]);
                    driverMarker.setLatLng([startLat, startLng]);

                    if (googleApiKey && googleApiKey.length > 10) {
                        var gUrl = 'https://maps.googleapis.com/maps/api/directions/json?origin='
                            + startLat + ',' + startLng + '&destination=' + endLat + ',' + endLng
                            + '&mode=driving&key=' + encodeURIComponent(googleApiKey);
                        fetch(gUrl)
                            .then(function(r) { return r.json(); })
                            .then(function(gData) {
                                if (gData && gData.routes && gData.routes.length > 0 && gData.routes[0].overview_polyline && gData.routes[0].overview_polyline.points) {
                                    var decoded = decodeGooglePolyline(gData.routes[0].overview_polyline.points);
                                    if (decoded.length >= 2) {
                                        drawRouteCoordinates(decoded, promptSpeedDialog);
                                        return;
                                    }
                                }
                                throw new Error('Fallback to OSRM');
                            })
                            .catch(function() {
                                fetchOsrmStreetRoute(startLat, startLng, endLat, endLng, promptSpeedDialog);
                            });
                        return;
                    }
                    fetchOsrmStreetRoute(startLat, startLng, endLat, endLng, promptSpeedDialog);
                };

                function fetchOsrmStreetRoute(startLat, startLng, endLat, endLng, promptSpeedDialog) {
                    var osrmUrl = 'https://router.project-osrm.org/route/v1/driving/'
                        + startLng + ',' + startLat + ';' + endLng + ',' + endLat
                        + '?overview=full&geometries=geojson&steps=true';

                    fetch(osrmUrl)
                        .then(function(r) { return r.json(); })
                        .then(function(data) {
                            if (data && data.routes && data.routes.length > 0 && data.routes[0].geometry && data.routes[0].geometry.coordinates) {
                                var rawCoords = data.routes[0].geometry.coordinates;
                                var latLngs = [];
                                for (var i = 0; i < rawCoords.length; i++) {
                                    latLngs.push([rawCoords[i][1], rawCoords[i][0]]);
                                }
                                drawRouteCoordinates(latLngs, promptSpeedDialog);
                            } else {
                                throw new Error('Fallback to segmented route');
                            }
                        })
                        .catch(function() {
                            var pts = [];
                            var steps = 40;
                            for (var s = 0; s <= steps; s++) {
                                var f = s / steps;
                                pts.push([
                                    startLat + (endLat - startLat) * f,
                                    startLng + (endLng - startLng) * f
                                ]);
                            }
                            drawRouteCoordinates(pts, promptSpeedDialog);
                        });
                }

                window.searchPlaceOnGoogleMap = function(query) {
                    var url = 'https://nominatim.openstreetmap.org/search?format=json&accept-language=$mapLang&limit=1&q=' + encodeURIComponent(query);
                    fetch(url)
                        .then(function(r) { return r.json(); })
                        .then(function(arr) {
                            if (arr && arr.length > 0) {
                                var lt = parseFloat(arr[0].lat);
                                var lg = parseFloat(arr[0].lon);
                                map.setView([lt, lg], 16);
                                if (clickMode === 'teleport') {
                                    curLat = lt; curLng = lg;
                                    driverMarker.setLatLng([lt, lg]);
                                    if (window.AndroidBridge && window.AndroidBridge.onLocationMoved) {
                                        window.AndroidBridge.onLocationMoved(lt, lg);
                                    }
                                } else if (clickMode === 'point1') {
                                    pt1Lat = lt; pt1Lng = lg;
                                    point1Marker.setLatLng([lt, lg]);
                                    if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                                        window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, true);
                                    }
                                    window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                                } else {
                                    pt2Lat = lt; pt2Lng = lg;
                                    point2Marker.setLatLng([lt, lg]);
                                    if (window.AndroidBridge && window.AndroidBridge.onTwoPointsUpdated) {
                                        window.AndroidBridge.onTwoPointsUpdated(pt1Lat, pt1Lng, pt2Lat, pt2Lng, false);
                                    }
                                    window.buildStreetRoute(pt1Lat, pt1Lng, pt2Lat, pt2Lng, true);
                                }
                            }
                        })
                        .catch(function() {});
                };

                // Point 1 & Point 2 start disabled on load until the user enables them manually

                // =========================================================
                // J-Driver Interactive Zone Drawing HUD (Pickup / Dropoff)
                // Modes: DISTANCE (numbers) | ZONE (drawn) | BOTH (numbers + drawn)
                // =========================================================
                (function() {
                    var zState = { mode: 'DISTANCE', pickupEnabled: false, dropoffEnabled: false, pickupPolygons: [], dropoffPolygons: [], isAr: true };
                    try {
                        if (window.AndroidBridge && window.AndroidBridge.getZoneStateJson) {
                            var parsed = JSON.parse(window.AndroidBridge.getZoneStateJson());
                            if (parsed) zState = parsed;
                        }
                    } catch (e) {}

                    var activeZone = 'dropoff'; // 'pickup' | 'dropoff'
                    var isDrawing = false;
                    var draftPts = [];
                    var draftLayer = null;
                    var savedLayers = [];

                    var css = document.createElement('style');
                    css.innerHTML = [
                        '.jdrv-zone-top{position:fixed;top:10px;left:10px;right:10px;z-index:9999;display:flex;flex-direction:column;gap:6px;pointer-events:none;}',
                        '.jdrv-zone-row{display:flex;gap:6px;justify-content:center;pointer-events:auto;}',
                        '.jdrv-zbtn{border:none;border-radius:16px;padding:6px 12px;font-size:12px;font-weight:700;background:rgba(15,23,42,0.88);color:#e2e8f0;box-shadow:0 2px 8px rgba(0,0,0,0.3);}',
                        '.jdrv-zbtn.act-mode{background:#7c3aed;color:#fff;}',
                        '.jdrv-zbtn.act-pick{background:#10b981;color:#fff;}',
                        '.jdrv-zbtn.act-drop{background:#3b82f6;color:#fff;}',
                        '.jdrv-zone-bot{position:fixed;bottom:10px;left:10px;right:10px;z-index:9999;background:rgba(15,23,42,0.92);color:#f8fafc;border-radius:14px;padding:10px 12px;font-family:sans-serif;box-shadow:0 4px 16px rgba(0,0,0,0.4);}',
                        '.jdrv-zhead{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px;font-size:12.5px;font-weight:700;}',
                        '.jdrv-zacts{display:flex;gap:6px;flex-wrap:wrap;}',
                        '.jdrv-zacts button{flex:1;min-width:60px;border:none;border-radius:10px;padding:7px 8px;font-size:12px;font-weight:700;color:#fff;}'
                    ].join('');
                    document.head.appendChild(css);

                    var topBar = document.createElement('div');
                    topBar.className = 'jdrv-zone-top';
                    topBar.innerHTML =
                        '<div class="jdrv-zone-row">' +
                            '<button id="jz-m-dist" class="jdrv-zbtn">' + (zState.isAr ? 'أرقام' : 'Numbers') + '</button>' +
                            '<button id="jz-m-zone" class="jdrv-zbtn">' + (zState.isAr ? 'رسم زون' : 'Zone') + '</button>' +
                            '<button id="jz-m-both" class="jdrv-zbtn">' + (zState.isAr ? 'الاثنين معاً' : 'Both') + '</button>' +
                        '</div>' +
                        '<div class="jdrv-zone-row">' +
                            '<button id="jz-t-pick" class="jdrv-zbtn">' + (zState.isAr ? 'الاستلام' : 'Pickup') + ' <span id="jz-c-pick">0</span></button>' +
                            '<button id="jz-t-drop" class="jdrv-zbtn">' + (zState.isAr ? 'التوصيل' : 'Dropoff') + ' <span id="jz-c-drop">0</span></button>' +
                        '</div>';
                    document.body.appendChild(topBar);

                    var botBar = document.createElement('div');
                    botBar.className = 'jdrv-zone-bot';
                    botBar.innerHTML =
                        '<div class="jdrv-zhead">' +
                            '<span id="jz-lbl"></span>' +
                            '<label style="display:flex;align-items:center;gap:6px;cursor:pointer;">' +
                                '<input id="jz-toggle" type="checkbox" style="width:18px;height:18px;accent-color:#10b981;" />' +
                            '</label>' +
                        '</div>' +
                        '<div class="jdrv-zacts">' +
                            '<button id="jz-draw" style="background:#0284c7;">' + (zState.isAr ? '✏️ رسم' : '✏️ Draw') + '</button>' +
                            '<button id="jz-save" style="background:#10b981;">' + (zState.isAr ? '✓ حفظ' : '✓ Save') + '</button>' +
                            '<button id="jz-undo" style="background:#64748b;">' + (zState.isAr ? '↶ تراجع' : '↶ Undo') + '</button>' +
                            '<button id="jz-clr" style="background:#ef4444;">' + (zState.isAr ? '🗑 مسح' : '🗑 Clear') + '</button>' +
                        '</div>';
                    document.body.appendChild(botBar);

                    function renderSavedPolys() {
                        savedLayers.forEach(function(l) { try { map.removeLayer(l); } catch (e) {} });
                        savedLayers = [];
                        (zState.pickupPolygons || []).forEach(function(poly) {
                            if (poly.length >= 3) {
                                var l = L.polygon(poly, { color: '#10b981', fillColor: '#10b981', fillOpacity: 0.22, weight: 2.5 }).addTo(map);
                                savedLayers.push(l);
                            }
                        });
                        (zState.dropoffPolygons || []).forEach(function(poly) {
                            if (poly.length >= 3) {
                                var l = L.polygon(poly, { color: '#3b82f6', fillColor: '#3b82f6', fillOpacity: 0.22, weight: 2.5 }).addTo(map);
                                savedLayers.push(l);
                            }
                        });
                        document.getElementById('jz-c-pick').textContent = (zState.pickupPolygons || []).length;
                        document.getElementById('jz-c-drop').textContent = (zState.dropoffPolygons || []).length;
                    }

                    function renderDraft() {
                        if (draftLayer) { try { map.removeLayer(draftLayer); } catch (e) {} draftLayer = null; }
                        if (draftPts.length >= 2) {
                            var col = activeZone === 'pickup' ? '#10b981' : '#3b82f6';
                            draftLayer = draftPts.length >= 3
                                ? L.polygon(draftPts, { color: col, dashArray: '6,5', fillColor: col, fillOpacity: 0.18, weight: 2.5 }).addTo(map)
                                : L.polyline(draftPts, { color: col, dashArray: '6,5', weight: 2.5 }).addTo(map);
                        }
                    }

                    function refreshUI() {
                        document.getElementById('jz-m-dist').className = 'jdrv-zbtn' + (zState.mode === 'DISTANCE' ? ' act-mode' : '');
                        document.getElementById('jz-m-zone').className = 'jdrv-zbtn' + (zState.mode === 'ZONE' ? ' act-mode' : '');
                        document.getElementById('jz-m-both').className = 'jdrv-zbtn' + (zState.mode === 'BOTH' ? ' act-mode' : '');
                        document.getElementById('jz-t-pick').className = 'jdrv-zbtn' + (activeZone === 'pickup' ? ' act-pick' : '');
                        document.getElementById('jz-t-drop').className = 'jdrv-zbtn' + (activeZone === 'dropoff' ? ' act-drop' : '');
                        var lbl = document.getElementById('jz-lbl');
                        var tog = document.getElementById('jz-toggle');
                        if (activeZone === 'pickup') {
                            lbl.textContent = zState.isAr ? 'قبول الاستلام داخل مناطقي فقط' : 'Only pick up inside my areas';
                            tog.checked = !!zState.pickupEnabled;
                        } else {
                            lbl.textContent = zState.isAr ? 'قبول التوصيل داخل مناطقي فقط' : 'Only deliver inside my areas';
                            tog.checked = !!zState.dropoffEnabled;
                        }
                        var drawBtn = document.getElementById('jz-draw');
                        drawBtn.style.background = isDrawing ? '#f59e0b' : '#0284c7';
                        drawBtn.textContent = isDrawing ? (zState.isAr ? '✋ جارٍ الرسم...' : '✋ Drawing...') : (zState.isAr ? '✏️ رسم' : '✏️ Draw');
                        renderSavedPolys();
                    }

                    function setMode(m) {
                        zState.mode = m;
                        if (window.AndroidBridge && window.AndroidBridge.setZoneFilterMode) window.AndroidBridge.setZoneFilterMode(m);
                        refreshUI();
                    }

                    document.getElementById('jz-m-dist').onclick = function() { setMode('DISTANCE'); };
                    document.getElementById('jz-m-zone').onclick = function() { setMode('ZONE'); };
                    document.getElementById('jz-m-both').onclick = function() { setMode('BOTH'); };
                    document.getElementById('jz-t-pick').onclick = function() { activeZone = 'pickup'; draftPts = []; renderDraft(); refreshUI(); };
                    document.getElementById('jz-t-drop').onclick = function() { activeZone = 'dropoff'; draftPts = []; renderDraft(); refreshUI(); };

                    document.getElementById('jz-toggle').onchange = function(ev) {
                        var en = !!ev.target.checked;
                        if (activeZone === 'pickup') {
                            zState.pickupEnabled = en;
                            if (window.AndroidBridge && window.AndroidBridge.setZonePickupEnabled) window.AndroidBridge.setZonePickupEnabled(en);
                        } else {
                            zState.dropoffEnabled = en;
                            if (window.AndroidBridge && window.AndroidBridge.setZoneDropoffEnabled) window.AndroidBridge.setZoneDropoffEnabled(en);
                        }
                    };

                    document.getElementById('jz-draw').onclick = function() {
                        isDrawing = !isDrawing;
                        if (isDrawing) {
                            draftPts = [];
                            renderDraft();
                            try { map.dragging.disable(); } catch (e) {}
                        } else {
                            try { map.dragging.enable(); } catch (e) {}
                        }
                        refreshUI();
                    };

                    document.getElementById('jz-undo').onclick = function() {
                        if (draftPts.length > 0) { draftPts.pop(); renderDraft(); }
                    };

                    document.getElementById('jz-save').onclick = function() {
                        if (draftPts.length >= 3) {
                            if (activeZone === 'pickup') {
                                zState.pickupPolygons = (zState.pickupPolygons || []).concat([draftPts.slice()]);
                                if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) {
                                    window.AndroidBridge.saveZonePolygons('pickup', JSON.stringify(zState.pickupPolygons));
                                }
                            } else {
                                zState.dropoffPolygons = (zState.dropoffPolygons || []).concat([draftPts.slice()]);
                                if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) {
                                    window.AndroidBridge.saveZonePolygons('dropoff', JSON.stringify(zState.dropoffPolygons));
                                }
                            }
                            draftPts = [];
                            renderDraft();
                        }
                        isDrawing = false;
                        try { map.dragging.enable(); } catch (e) {}
                        refreshUI();
                    };

                    document.getElementById('jz-clr').onclick = function() {
                        draftPts = [];
                        renderDraft();
                        if (activeZone === 'pickup') {
                            zState.pickupPolygons = [];
                            if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) window.AndroidBridge.saveZonePolygons('pickup', '[]');
                        } else {
                            zState.dropoffPolygons = [];
                            if (window.AndroidBridge && window.AndroidBridge.saveZonePolygons) window.AndroidBridge.saveZonePolygons('dropoff', '[]');
                        }
                        refreshUI();
                    };

                    // Tap to add points one by one
                    map.on('click', function(e) {
                        if (!isDrawing) return;
                        draftPts.push([e.latlng.lat, e.latlng.lng]);
                        renderDraft();
                    });

                    // Drag finger to lasso smoothly when drawing is active
                    var lassoDown = false;
                    var mc = map.getContainer();
                    mc.addEventListener('touchstart', function() { if (isDrawing) lassoDown = true; }, { passive: true });
                    mc.addEventListener('touchmove', function(ev) {
                        if (!isDrawing || !lassoDown || !ev.touches || !ev.touches[0]) return;
                        var t = ev.touches[0];
                        var rect = mc.getBoundingClientRect();
                        var ll = map.containerPointToLatLng(L.point(t.clientX - rect.left, t.clientY - rect.top));
                        var last = draftPts[draftPts.length - 1];
                        if (!last || Math.abs(last[0] - ll.lat) > 0.00025 || Math.abs(last[1] - ll.lng) > 0.00025) {
                            draftPts.push([ll.lat, ll.lng]);
                            renderDraft();
                        }
                    }, { passive: true });
                    mc.addEventListener('touchend', function() { lassoDown = false; }, { passive: true });

                    refreshUI();
                })();
            </script>
        </body>
        </html>
    """.trimIndent()

    mapWebView.loadDataWithBaseURL("https://maps.google.com", html, "text/html", "UTF-8", null)
}
