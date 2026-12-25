package dev.saned.assistant.ui

import dev.saned.assistant.BuildConfig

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

class MainActivity : AppCompatActivity() {

    companion object {
        private var pendingRestoreTab: Int = -1
    }

    // Strict Single-Language State ("ar" = 100% pure Arabic, "en" = 100% pure English)
    internal var isAr: Boolean = true
    internal inline fun isInit(block: () -> Any?): Boolean = try {
        block()
        true
    } catch (_: UninitializedPropertyAccessException) {
        false
    }

    internal fun tr(ar: String, en: String): String = if (isAr) ar else en

    // Tabs
    internal lateinit var tabOrdersView: ScrollView
    internal lateinit var tabMapView: ScrollView
    internal lateinit var tabSettingsView: ScrollView
    internal lateinit var tabLogsView: ScrollView
    internal lateinit var tabZoneView: FrameLayout
    internal lateinit var zoneMapWebView: WebView
    internal lateinit var navMapBtn: LinearLayout
    internal lateinit var navMapIconBg: TextView
    internal lateinit var navMapLabel: TextView
    internal lateinit var navLogsBtn: LinearLayout
    internal lateinit var navLogsIconBg: TextView
    internal lateinit var navLogsLabel: TextView
    internal lateinit var tvDiagLogConsole: TextView
    internal lateinit var tvDiagLogSummary: TextView
    internal var filterErrorsOnly: Boolean = false
    internal var logFilterMode: Int = 0 // 0 = All, 1 = Order Catch & Accept Only, 2 = Errors Only
    internal lateinit var chkHookEarlyCloaker: CheckBox
    internal lateinit var chkHookSecCloaker: CheckBox
    internal lateinit var chkHookLocation: CheckBox
    internal lateinit var chkHookDeviceSpoofer: CheckBox
    internal lateinit var chkHookOrders: CheckBox
    internal lateinit var chkHookBootstrapLoop: CheckBox
    internal lateinit var navOrdersBtn: LinearLayout
    internal lateinit var navSettingsBtn: LinearLayout
    internal lateinit var navOrdersIconBg: TextView
    internal lateinit var navSettingsIconBg: TextView
    internal lateinit var navOrdersLabel: TextView
    internal lateinit var navSettingsLabel: TextView
    internal var currentTab = 0 // 0 = Orders, 1 = Settings, 2 = Logs, 3 = Map
    internal val composeSelectedTab = mutableIntStateOf(0)
    internal val composeMasterActive = mutableStateOf(true)

    // Orders Tab Containers
    internal lateinit var activeOrdersContainer: LinearLayout
    internal lateinit var missedSectionHeader: LinearLayout
    internal lateinit var tvMissedCountBadge: TextView
    internal lateinit var missedOrdersContainer: LinearLayout
    internal lateinit var tvOrdersEmptyState: TextView
    internal lateinit var tvOrdersSubStatus: TextView

    // Connection & Ping Status
    internal lateinit var tvPingStatus: TextView
    internal lateinit var tvPingDetails: TextView
    internal var lastPongTimestamp: Long = 0L
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val uiBgExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "Saned-UI-Worker").apply { isDaemon = true }
    }
    internal var lastRenderedOrdersSignature: String = ""
    internal var lastRenderedLogsSignature: String = ""
    internal var lastReceivedBatchHash: Int = 0
    @Volatile internal var lastPushedLicenseElapsedMs: Long = 0L
    @Volatile internal var lastPushedLicenseSig: String = ""

    // OkHttp & Diagnostics UI
    internal lateinit var tvOkHttpHookStatus: TextView
    internal lateinit var tvHttpRequestsCount: TextView
    internal lateinit var tvPollingHits: TextView
    internal lateinit var tvLastHttpUrl: TextView
    internal lateinit var tvLastOrderEvent: TextView

    // Master Switch
    internal lateinit var swMaster: Switch
    internal lateinit var tvMasterStatus: TextView
    internal var refreshAndroidModeBtnCallback: (() -> Unit)? = null
    internal var locationWakeLock: android.os.PowerManager.WakeLock? = null

    internal fun acquireLocationWakeLock() {
        try {
            if (locationWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                locationWakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "JDriver:LocationKeepAlive")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (locationWakeLock?.isHeld == false) {
                locationWakeLock?.acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Throwable) {}
    }

    internal fun releaseLocationWakeLock() {
        try {
            if (locationWakeLock?.isHeld == true) {
                locationWakeLock?.release()
            }
        } catch (_: Throwable) {}
    }

    // Android ID
    internal lateinit var chkAndroidId: CheckBox
    internal lateinit var edtAndroidId: EditText

    // Location & 2-Point Route Simulator
    internal lateinit var chkFakeLoc: CheckBox
    internal lateinit var chkFixLoc: CheckBox
    internal lateinit var edtLat: EditText
    internal lateinit var edtLng: EditText
    internal lateinit var mapWebView: WebView
    internal lateinit var tvRouteSimStatus: TextView
    internal lateinit var tvRouteMetricsBadge: TextView
    internal lateinit var tvTwoPointSummary: TextView
    internal lateinit var btnStartRouteSim: Button
    internal lateinit var btnPauseRouteSim: Button
    internal lateinit var btnStopRouteSim: Button
    internal lateinit var btnModeTeleport: Button
    internal lateinit var btnModePoint1: Button
    internal lateinit var btnModePoint2: Button
    internal lateinit var edtMapSearch: EditText

    // 2-Point Route Simulator Engine State (Point 1 -> Point 2 with Variable Speeds & Custom Speed)
    internal val routeWaypoints = mutableListOf<Pair<Double, Double>>()
    internal var routeCumulativeMeters = DoubleArray(0)
    internal var routeTotalMeters: Double = 0.0
    internal var routeTraveledMeters: Double = 0.0
    internal var routeSimSpeedKmh: Float = 45.0f
    internal var isVariableSpeedMode: Boolean = true
    internal var routeSimMinSpeedKmh: Float = 30.0f
    internal var routeSimMaxSpeedKmh: Float = 75.0f
    internal var routeSimCurrentDynamicSpeedKmh: Float = 45.0f
    internal var routeTickCounter: Int = 0
    internal var isRouteSimRunning: Boolean = false
    internal var isRouteSimPaused: Boolean = false
    internal var isRouteSimLooping: Boolean = false
    internal var isRouteSimForward: Boolean = true
    internal var mapTapMode: String = "teleport" // "teleport", "point1", "point2"
    internal var isTwoPointsEnabledByUser: Boolean = false
    internal var point1Lat: Double = 24.803508
    internal var point1Lng: Double = 46.604578
    internal var point2Lat: Double = 24.812500
    internal var point2Lng: Double = 46.615200

    // Auto Accept & Filters
    internal lateinit var chkAutoAccept: CheckBox
    @Volatile internal var isReloadingSettingsUi: Boolean = false
    @Volatile internal var lastManualToggleMs: Long = 0L
    @Volatile internal var isManualKeyChangeOpen: Boolean = false
    internal var btnCloseLicenseOverlay: TextView? = null
    internal var filterAutoSaveRunnable: Runnable? = null

    internal fun parseLocalizedDouble(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val normalized = buildString(raw.length) {
            for (ch in raw.trim()) {
                when (ch) {
                    in '٠'..'٩' -> append(('0'.code + (ch.code - '٠'.code)).toChar())
                    in '۰'..'۹' -> append(('0'.code + (ch.code - '۰'.code)).toChar())
                    ',', '،', '٫' -> append('.')
                    else -> append(ch)
                }
            }
        }
        return normalized.toDoubleOrNull() ?: 0.0
    }
    internal lateinit var chkAutoReject: CheckBox
    internal lateinit var chkDryRun: CheckBox
    internal lateinit var chkStayInBackground: CheckBox
    internal lateinit var chkSilenceAlertTone: CheckBox
    internal lateinit var chkSanedLiteMode: CheckBox
    internal lateinit var chkFloatingHoldAccept: CheckBox
    internal lateinit var chkSoundAlert: CheckBox
    internal lateinit var chkStrictVersionCheck: CheckBox
    internal lateinit var chkFloatingOverlay: CheckBox
    internal lateinit var edtMinPrice: EditText
    internal lateinit var edtMaxDistRest: EditText
    internal lateinit var edtMaxDistCust: EditText
    internal lateinit var btnExtraOrder: Button
    internal var isExtraOrderEnabled: Boolean = false

    // Active Server Polling & Parallel Acceptance
    internal lateinit var chkActivePolling: CheckBox
    internal lateinit var edtPollInterval: EditText
    internal lateinit var edtParallelRequests: EditText

    internal val pingRunnable = object : Runnable {
        override fun run() {
            sendPing()
            checkPingTimeout()
            mainHandler.postDelayed(this, 5000)
        }
    }

    internal fun roundedBg(colorHex: String, cornerRadiusDp: Float, strokeColorHex: String? = null, strokeWidthPx: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * resources.displayMetrics.density
            setColor(Color.parseColor(colorHex))
            if (strokeColorHex != null && strokeWidthPx > 0) {
                setStroke(strokeWidthPx, Color.parseColor(strokeColorHex))
            }
        }
    }

    internal var lastBannerOneDayState: Boolean? = null

    internal fun requestMaxDisplayRefreshRate() {
        try {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
            if (disp != null) {
                val curMode = disp.mode
                val bestMode = disp.supportedModes
                    .filter { it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight }
                    .maxByOrNull { it.refreshRate }
                    ?: disp.supportedModes.maxByOrNull { it.refreshRate }
                if (bestMode != null) {
                    val lp = window.attributes
                    if (lp.preferredDisplayModeId != bestMode.modeId || lp.preferredRefreshRate != bestMode.refreshRate) {
                        lp.preferredDisplayModeId = bestMode.modeId
                        lp.preferredRefreshRate = bestMode.refreshRate
                        window.attributes = lp
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestMaxDisplayRefreshRate()

        isAr = SettingsStore.getAppLanguage(this) != "en"
        window.decorView.layoutDirection = if (isAr) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR

        val initSeedSp = getSharedPreferences("jdrv_init_loc_seed", Context.MODE_PRIVATE)
        if (!initSeedSp.getBoolean("seeded_v1", false)) {
            initSeedSp.edit().putBoolean("seeded_v1", true).apply()
            SettingsStore.setFakeLocation(this, false)
            SettingsStore.setRouteSimActive(this, false)
        }
        SettingsStore.isAutoAccept(this)
        routeSimSpeedKmh = SettingsStore.getRouteSimSpeedKmh(this)
        isVariableSpeedMode = SettingsStore.isVariableSpeedEnabled(this)
        routeSimMinSpeedKmh = SettingsStore.getRouteSimMinSpeedKmh(this)
        routeSimMaxSpeedKmh = SettingsStore.getRouteSimMaxSpeedKmh(this)
        routeSimCurrentDynamicSpeedKmh = routeSimSpeedKmh
        point1Lat = SettingsStore.getPoint1Lat(this).takeIf { it != 0.0 } ?: SettingsStore.getFakeLat(this).takeIf { it != 0.0 } ?: 24.803508
        point1Lng = SettingsStore.getPoint1Lng(this).takeIf { it != 0.0 } ?: SettingsStore.getFakeLng(this).takeIf { it != 0.0 } ?: 46.604578
        point2Lat = SettingsStore.getPoint2Lat(this).takeIf { it != 0.0 } ?: 24.812500
        point2Lng = SettingsStore.getPoint2Lng(this).takeIf { it != 0.0 } ?: 46.615200

        val rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (isAr) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(Color.parseColor("#F4F6FB"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        // ================= TOP BAR =================
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(36, 36, 36, 28)
            elevation = 4f
        }

        val appTitle = TextView(this).apply {
            text = "J-Driver"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1E1B2E"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(appTitle)

        val btnTopLogs = TextView(this).apply {
            text = "📋"
            textSize = 18f
            setPadding(20, 10, 20, 10)
            setOnClickListener { switchTab(2) }
        }
        btnTopLogs.visibility = View.GONE
        topBar.addView(btnTopLogs)

        val btnTopSim = TextView(this).apply {
            text = "⚡"
            textSize = 18f
            setPadding(20, 10, 20, 10)
            setOnClickListener { sendSimulateOrder() }
        }
        btnTopSim.visibility = View.GONE
        topBar.addView(btnTopSim)

        val btnClearTop = TextView(this).apply {
            text = "🗑️"
            textSize = 19f
            setPadding(22, 10, 14, 10)
            setOnClickListener {
                clearAllOrdersFromUi()
                lastRenderedOrdersSignature = ""
                refreshOrdersLogUI(forceRebuild = true)
                Toast.makeText(
                    this@MainActivity,
                    tr("🗑️ تم حذف ومسح جميع الطلبات", "🗑️ All orders deleted & cleared"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        btnClearTop.visibility = View.GONE
        btnClearTop.visibility = View.GONE

        val btnRefreshTop = TextView(this).apply {
            text = "🌐"
            textSize = 18f
            setPadding(20, 10, 10, 10)
            setOnClickListener {
                sendPing()
                lastRenderedOrdersSignature = ""
                refreshOrdersLogUI(forceRebuild = true)
                Toast.makeText(
                    this@MainActivity,
                    tr("تم تحديث الطلبات وحالة الاتصال", "Orders & connection refreshed"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        btnRefreshTop.visibility = View.GONE
        topBar.addView(btnRefreshTop)

        composeMasterActive.value = SettingsStore.isMasterRunning(this)
        val composeTopBar = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                JDriverTopBar(
                    isAr = isAr,
                    isMasterActive = composeMasterActive.value,
                    onToggleLanguage = { switchLanguage(if (isAr) "en" else "ar") }
                )
            }
        }
        rootContainer.addView(composeTopBar)
        licenseTopBanner = buildTopLicenseExpiryBanner()
        rootContainer.addView(licenseTopBanner)

        // ================= CONTENT FRAME =================
        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        tabOrdersView = buildOrdersTabView()
        tabMapView = buildMapTabView()
        tabSettingsView = buildSettingsTabView()
        tabLogsView = buildLogsTabView()
        tabZoneView = buildZoneTabView()

        contentFrame.addView(tabOrdersView)
        contentFrame.addView(tabMapView)
        contentFrame.addView(tabSettingsView)
        contentFrame.addView(tabLogsView)
        contentFrame.addView(tabZoneView)
        rootContainer.addView(contentFrame)

        // ================= BOTTOM NAVIGATION BAR (LARGE ONE-HANDED THUMB TARGETS) =================
        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(20, 18, 20, 26)
            elevation = 20f
        }

        navOrdersBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 6, 0, 6)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(0) }
        }
        navOrdersIconBg = TextView(this).apply {
            text = "🏠"
            textSize = 19f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(36, 6, 36, 6)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navOrdersLabel = TextView(this).apply {
            text = tr("الطلبات", "Orders")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(0, 2, 0, 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navOrdersBtn.addView(navOrdersIconBg)
        navOrdersBtn.addView(navOrdersLabel)

        navSettingsBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 4)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(1) }
        }
        navSettingsIconBg = TextView(this).apply {
            text = "⚙️"
            textSize = 19f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(36, 6, 36, 6)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navSettingsLabel = TextView(this).apply {
            text = tr("الإعدادات", "Settings")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(0, 2, 0, 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navSettingsBtn.addView(navSettingsIconBg)
        navSettingsBtn.addView(navSettingsLabel)

        navLogsBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(2) }
        }
        navLogsBtn.setPadding(0, 4, 0, 4)
        navLogsIconBg = TextView(this).apply {
            text = "📋"
            textSize = 19f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(30, 6, 30, 6)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navLogsLabel = TextView(this).apply {
            text = tr("السجلات", "Logs")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(0, 2, 0, 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navLogsBtn.addView(navLogsIconBg)
        navLogsBtn.addView(navLogsLabel)

        navMapBtn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 4)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { switchTab(3) }
        }
        navMapIconBg = TextView(this).apply {
            text = "🗺️"
            textSize = 19f
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(36, 6, 36, 6)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navMapLabel = TextView(this).apply {
            text = tr("الخريطة", "Map")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setPadding(0, 2, 0, 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        navMapBtn.addView(navMapIconBg)
        navMapBtn.addView(navMapLabel)

        bottomNav.addView(navOrdersBtn)
        bottomNav.addView(navMapBtn)
        bottomNav.addView(navSettingsBtn)
        navLogsBtn.visibility = View.GONE
        bottomNav.addView(navLogsBtn)
        val composeBottomNav = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                JDriverBottomNavBar(
                    selectedTab = composeSelectedTab.intValue,
                    isAr = isAr,
                    onSelectTab = { switchTab(it) }
                )
            }
        }
        rootContainer.addView(composeBottomNav)

        val rootFrame = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        rootFrame.addView(rootContainer)
        licenseGateOverlay = buildLicenseLockOverlay()
        rootFrame.addView(licenseGateOverlay)
        setContentView(rootFrame)

        enforceLicenseGateUI()
        startLicenseExpiryCountdownLoop()
        syncRemoteKillSwitchAsync()

        val initialTab = if (pendingRestoreTab in 0..3) {
            val t = pendingRestoreTab
            pendingRestoreTab = -1
            t
        } else {
            0
        }
        switchTab(initialTab)
        refreshOrdersLogUI()
    }

    internal fun switchLanguage(newLang: String) {
        val current = SettingsStore.getAppLanguage(this)
        if (current == newLang) return
        SettingsStore.setAppLanguage(this, newLang)
        pendingRestoreTab = currentTab
        recreate()
    }

    internal fun switchTab(rawTabIndex: Int) {
        val tabIndex = if (!BuildConfig.ENABLE_LOG_SPY && rawTabIndex == 2) 0 else rawTabIndex
        currentTab = tabIndex
        composeSelectedTab.intValue = tabIndex
        tabOrdersView.visibility = if (tabIndex == 0) View.VISIBLE else View.GONE
        tabSettingsView.visibility = if (tabIndex == 1) View.VISIBLE else View.GONE
        tabLogsView.visibility = if (tabIndex == 2) View.VISIBLE else View.GONE
        tabMapView.visibility = if (tabIndex == 3) View.VISIBLE else View.GONE
        tabZoneView.visibility = if (tabIndex == 4) View.VISIBLE else View.GONE

        navOrdersIconBg.background = if (tabIndex == 0) roundedBg("#EDE9FE", 18f) else null
        navMapIconBg.background = if (tabIndex == 3) roundedBg("#D1FAE5", 18f) else null
        navSettingsIconBg.background = if (tabIndex == 1) roundedBg("#FEF3C7", 18f) else null
        navLogsIconBg.background = if (tabIndex == 2) roundedBg("#E0F2FE", 18f) else null

        navOrdersLabel.setTextColor(Color.parseColor(if (tabIndex == 0) "#4F46E5" else "#6366F1"))
        navMapLabel.setTextColor(Color.parseColor(if (tabIndex == 3) "#059669" else "#10B981"))
        navSettingsLabel.setTextColor(Color.parseColor(if (tabIndex == 1) "#D97706" else "#F59E0B"))
        navLogsLabel.setTextColor(Color.parseColor(if (tabIndex == 2) "#0284C7" else "#38BDF8"))

        if (tabIndex == 0) refreshOrdersLogUI()
        if (BuildConfig.ENABLE_LOG_SPY && tabIndex == 2) refreshDiagLogsUI(force = true)
        if (::mapWebView.isInitialized) {
            if (tabIndex == 3) {
                try {
                    mapWebView.resumeTimers()
                    mapWebView.onResume()
                } catch (_: Throwable) {}
                mapWebView.evaluateJavascript("if(window.invalidateMapSize) window.invalidateMapSize();", null)
            } else {
                try {
                    mapWebView.onPause()
                    mapWebView.pauseTimers()
                } catch (_: Throwable) {}
            }
        }
        if (::zoneMapWebView.isInitialized) {
            if (tabIndex == 4) {
                try {
                    zoneMapWebView.resumeTimers()
                    zoneMapWebView.onResume()
                } catch (_: Throwable) {}
                zoneMapWebView.evaluateJavascript("if(window.invalidateZoneMapSize) window.invalidateZoneMapSize();", null)
            } else {
                try {
                    zoneMapWebView.onPause()
                    zoneMapWebView.pauseTimers()
                } catch (_: Throwable) {}
            }
        }
        requestMaxDisplayRefreshRate()
    }

    // =========================================================================
    // TAB 2: DIAGNOSTIC LOGS TAB (100% Pure Selected Language)
    // =========================================================================


    // =========================================================================
    // TAB 0: ORDERS TAB (100% Pure Selected Language)
    // =========================================================================

    // =========================================================================
    // TAB 1: SETTINGS TAB (Language Card + All Configuration Cards)
    // =========================================================================


    // =========================================================================
    // CRYPTOGRAPHIC LICENSING, ANTI-TAMPER & REMOTE KILL-SWITCH ENGINE
    // =========================================================================
    internal lateinit var licenseGateOverlay: FrameLayout
    internal lateinit var tvLicenseGateStatus: TextView
    internal lateinit var edtLicenseGateKey: EditText
    internal lateinit var tvSettingsLicenseSummary: TextView
    internal lateinit var licenseTopBanner: LinearLayout
    internal lateinit var tvTopLicenseExpiryDate: TextView
    internal lateinit var tvTopLicenseCountdown: TextView
    internal lateinit var tvCardLicenseExpiryBox: TextView
    internal var isLicenseCountdownRunning = false

    internal val licenseCountdownRunnable = object : Runnable {
        override fun run() {
            try {
                updateLiveLicenseExpiryCountdownUI()
            } catch (_: Throwable) {}
            mainHandler.postDelayed(this, 2000L)
        }
    }





    internal val LIC_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    internal val DEV_WHATSAPP_NUMBER = "917275844786"
    internal val DEV_WHATSAPP_DISPLAY = "+917275844786"
    internal val DEV_WHATSAPP_PREFILL = "I need key J-Driver Autoaccpet"
    internal val DEV_TELEGRAM_CHANNEL_URL = "https://t.me/J_Driver"
    internal val DEV_TELEGRAM_USER_URL = "https://t.me/J_Drive1"
    internal val DEV_TELEGRAM_USER_HANDLE = "@J_Drive1"
    internal val REMOTE_CONTROL_URLS: List<String> get() = dev.saned.assistant.SecurityBridge.getRemoteControlUrls(this)


    @Volatile internal var cachedRuntimeHwId: String = ""


























    // =========================================================================
    // RENDER ORDERS IN ORDERS TAB (WITH PERMANENT POSITION LOCKING)
    // =========================================================================
    internal val ORDER_RANK_PREFS = "sanedhook_order_ranks"





    /**
     * Assigns each order a permanent integer rank the first time it is seen and locks it in SharedPreferences.
     * Existing orders NEVER change their rank when updated by Saned in the background or when reopening the app.
     */

    /**
     * Merges a batch of orders from Saned (ACTION_PONG or broadcast) strictly IN-PLACE without reordering existing orders.
     */



    internal val lastOrderRefreshReqMs = java.util.concurrent.ConcurrentHashMap<String, Long>()







    // =========================================================================
    // SETTINGS TAB CARDS (100% Pure Selected Language)
    // =========================================================================











    // =========================================================================
    // TAB 3: MAP & 2-POINT ROUTE SIMULATOR TAB (Point 1 -> Point 2 + Variable/Custom Speeds)
    // =========================================================================







    /**
     * Dialog supporting BOTH:
     * 1) Variable Multi-Speed Mode (بسرعات مختلفة بين حد أدنى وحد أقصى على طول الطريق من نقطة 1 إلى نقطة 2)
     * 2) Custom Speed Mode (سرعة مخصصة يحددها المستخدم بالرقم أو بشريط التمرير)
     */




    // =========================================================================
    // REAL-TIME 500ms 2-POINT STREET ROUTE SIMULATOR ENGINE (Variable Speeds + Custom Speed)
    // =========================================================================

    internal val routeSimTickRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed || !isRouteSimRunning || isRouteSimPaused || !SettingsStore.isFakeLocation(this@MainActivity) || routeWaypoints.size < 2 || routeTotalMeters <= 0.5) {
                if (!SettingsStore.isFakeLocation(this@MainActivity)) {
                    isRouteSimRunning = false
                    isRouteSimPaused = false
                    if (::btnPauseRouteSim.isInitialized) btnPauseRouteSim.visibility = View.GONE
                    if (::btnStartRouteSim.isInitialized) {
                        btnStartRouteSim.text = tr("🚗 توصيل الطلب", "🚗 DELIVER ORDER")
                    }
                    updateRouteSimBannerUI()
                }
                return
            }
            routeTickCounter++
            val tickSec = 0.5 // 500ms tick (2 updates per second)

            // Find current segment index first to evaluate upcoming road curvature
            var preSegIdx = 0
            while (preSegIdx < routeCumulativeMeters.size - 2 && routeCumulativeMeters[preSegIdx + 1] < routeTraveledMeters) {
                preSegIdx++
            }
            val currentSpdKmh = computeInstantSimulationSpeedKmh(preSegIdx)
            val speedMps = (currentSpdKmh / 3.6)
            val stepMeters = speedMps * tickSec

            if (isRouteSimForward) {
                routeTraveledMeters += stepMeters
                if (routeTraveledMeters >= routeTotalMeters) {
                    if (isRouteSimLooping) {
                        routeTraveledMeters = routeTotalMeters
                        isRouteSimForward = false
                    } else {
                        routeTraveledMeters = routeTotalMeters
                        val lastPt = routeWaypoints.last()
                        val prevPt = routeWaypoints[routeWaypoints.size - 2]
                        val finalBrg = computeCompassBearing(prevPt.first, prevPt.second, lastPt.first, lastPt.second)
                        SettingsStore.pushLiveLocationStep(
                            this@MainActivity,
                            lat = lastPt.first,
                            lng = lastPt.second,
                            speedKmh = 0.0f,
                            bearing = finalBrg,
                            simActive = false
                        )
                        isRouteSimRunning = false
                        isRouteSimPaused = false
                        if (::btnPauseRouteSim.isInitialized) btnPauseRouteSim.visibility = View.GONE
                        if (::btnStartRouteSim.isInitialized) {
                            btnStartRouteSim.text = tr("🚗 توصيل الطلب", "🚗 DELIVER ORDER")
                        }
                        updateSimCoordinateInputs(lastPt.first, lastPt.second, finalBrg)
                        updateRouteSimBannerUI()
                        updateRouteMetricsUI()
                        Toast.makeText(
                            this@MainActivity,
                            tr("🏁 تم الوصول إلى وجهة تسليم الطلب!", "🏁 Reached Order Delivery Destination!"),
                            Toast.LENGTH_LONG
                        ).show()
                        return
                    }
                }
            } else {
                routeTraveledMeters -= stepMeters
                if (routeTraveledMeters <= 0.0) {
                    routeTraveledMeters = 0.0
                    isRouteSimForward = true
                    val firstPt = routeWaypoints.first()
                    val secondPt = routeWaypoints[1]
                    val returnBrg = computeCompassBearing(secondPt.first, secondPt.second, firstPt.first, firstPt.second)
                    point1Lat = firstPt.first
                    point1Lng = firstPt.second
                    SettingsStore.setFakeLat(this@MainActivity, firstPt.first)
                    SettingsStore.setFakeLng(this@MainActivity, firstPt.second)
                    SettingsStore.setPoint1(this@MainActivity, firstPt.first, firstPt.second)
                    SettingsStore.setRouteSimActive(this@MainActivity, false)
                    if (SettingsStore.isFakeLocation(this@MainActivity)) {
                        SettingsStore.pushLiveLocationStep(
                            this@MainActivity,
                            lat = firstPt.first,
                            lng = firstPt.second,
                            speedKmh = 0.0f,
                            bearing = returnBrg,
                            simActive = false
                        )
                    }
                    isRouteSimRunning = false
                    isRouteSimPaused = false
                    if (::btnPauseRouteSim.isInitialized) btnPauseRouteSim.visibility = View.GONE
                    if (::btnStartRouteSim.isInitialized) {
                        btnStartRouteSim.text = tr("🚗 توصيل الطلب", "🚗 DELIVER ORDER")
                    }
                    updateSimCoordinateInputs(firstPt.first, firstPt.second, returnBrg)
                    updateRouteSimBannerUI()
                    updateRouteMetricsUI()
                    Toast.makeText(
                        this@MainActivity,
                        tr("🏁 اكتملت رحلة الذهاب والإياب وتم التوقف عند المطعم!", "🏁 Round-trip completed and stopped at restaurant!"),
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
            }

            // Interpolate exact (lat, lng) and street compass bearing at routeTraveledMeters
            var segIdx = 0
            while (segIdx < routeCumulativeMeters.size - 2 && routeCumulativeMeters[segIdx + 1] < routeTraveledMeters) {
                segIdx++
            }
            val segStartM = routeCumulativeMeters[segIdx]
            val segEndM = routeCumulativeMeters[segIdx + 1]
            val segLen = (segEndM - segStartM).coerceAtLeast(0.001)
            val frac = ((routeTraveledMeters - segStartM) / segLen).coerceIn(0.0, 1.0)

            val p1 = routeWaypoints[segIdx]
            val p2 = routeWaypoints[segIdx + 1]
            val curLat = p1.first + (p2.first - p1.first) * frac
            val curLng = p1.second + (p2.second - p1.second) * frac
            val segBearing = if (isRouteSimForward) {
                computeCompassBearing(p1.first, p1.second, p2.first, p2.second)
            } else {
                computeCompassBearing(p2.first, p2.second, p1.first, p1.second)
            }

            SettingsStore.pushLiveLocationStep(
                this@MainActivity,
                lat = curLat,
                lng = curLng,
                speedKmh = currentSpdKmh,
                bearing = segBearing,
                simActive = true
            )
            if (::btnStartRouteSim.isInitialized) {
                btnStartRouteSim.text = if (isAr) {
                    "🚗 يتحرك (${currentSpdKmh.toInt()} كم/س)"
                } else {
                    "🚗 Moving (${currentSpdKmh.toInt()} km/h)"
                }
            }
            updateSimCoordinateInputs(curLat, curLng, segBearing)
            updateRouteSimBannerUI()
            updateRouteMetricsUI()

            if (isRouteSimRunning && !isRouteSimPaused) {
                mainHandler.postDelayed(this, 500L)
            }
        }
    }










    inner class WebAppInterface {
        @JavascriptInterface
        fun getZoneStateJson(): String {
            return try {
                val obj = org.json.JSONObject().apply {
                    put("mode", SettingsStore.getZoneFilterMode(this@MainActivity))
                    put("pickupEnabled", SettingsStore.isZonePickupEnabled(this@MainActivity))
                    put("dropoffEnabled", SettingsStore.isZoneDropoffEnabled(this@MainActivity))
                    put("pickupPolygons", org.json.JSONArray(SettingsStore.getZonePickupPolygonsJson(this@MainActivity)))
                    put("dropoffPolygons", org.json.JSONArray(SettingsStore.getZoneDropoffPolygonsJson(this@MainActivity)))
                    put("isAr", SettingsStore.getAppLanguage(this@MainActivity) == "ar")
                }
                obj.toString()
            } catch (_: Throwable) {
                "{\"mode\":\"DISTANCE\",\"pickupEnabled\":false,\"dropoffEnabled\":false,\"pickupPolygons\":[],\"dropoffPolygons\":[],\"isAr\":true}"
            }
        }

        @JavascriptInterface
        fun setZoneFilterMode(mode: String) {
            runOnUiThread {
                SettingsStore.setZoneFilterMode(this@MainActivity, mode)
            }
        }

        @JavascriptInterface
        fun setZonePickupEnabled(enabled: Boolean) {
            runOnUiThread {
                SettingsStore.setZonePickupEnabled(this@MainActivity, enabled)
            }
        }

        @JavascriptInterface
        fun setZoneDropoffEnabled(enabled: Boolean) {
            runOnUiThread {
                SettingsStore.setZoneDropoffEnabled(this@MainActivity, enabled)
            }
        }

        @JavascriptInterface
        fun saveZonePolygons(type: String, json: String) {
            runOnUiThread {
                if (type.equals("pickup", ignoreCase = true)) {
                    SettingsStore.setZonePickupPolygonsJson(this@MainActivity, json)
                } else {
                    SettingsStore.setZoneDropoffPolygonsJson(this@MainActivity, json)
                }
            }
        }
        @JavascriptInterface
        fun onLocationMoved(lat: Double, lng: Double) {
            runOnUiThread {
                stopRouteSimulation()
                applyImmediateSpoofLocation(lat, lng, panMap = false)
            }
        }

        @JavascriptInterface
        fun onTwoPointsUpdated(p1Lat: Double, p1Lng: Double, p2Lat: Double, p2Lng: Double, autoSwitchToPoint2: Boolean) {
            runOnUiThread {
                point1Lat = p1Lat
                point1Lng = p1Lng
                point2Lat = p2Lat
                point2Lng = p2Lng
                SettingsStore.setPoint1(this@MainActivity, point1Lat, point1Lng)
                SettingsStore.setPoint2(this@MainActivity, point2Lat, point2Lng)
                updateTwoPointSummaryUI()
                applyImmediateSpoofLocation(point1Lat, point1Lng, panMap = false)
                if (autoSwitchToPoint2) {
                    setMapTapSelectionMode("point2")
                    Toast.makeText(
                        this@MainActivity,
                        tr("1️⃣ تم تحديد الاستلام • اضغط الآن على موقع التسليم", "1️⃣ Pickup set • Now tap Drop-off location"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun onRoutePathReady(coordsJson: String, promptSpeedDialog: Boolean) {
            runOnUiThread {
                try {
                    val arr = JSONArray(coordsJson)
                    if (arr.length() < 2) return@runOnUiThread
                    SettingsStore.setRouteWaypointsJson(this@MainActivity, coordsJson)
                    routeWaypoints.clear()
                    for (i in 0 until arr.length()) {
                        val pt = arr.optJSONArray(i) ?: continue
                        val lt = pt.optDouble(0, 0.0)
                        val lg = pt.optDouble(1, 0.0)
                        if (lt != 0.0 && lg != 0.0) {
                            routeWaypoints.add(lt to lg)
                        }
                    }
                    if (routeWaypoints.size < 2) return@runOnUiThread
                    val cum = DoubleArray(routeWaypoints.size)
                    var totalM = 0.0
                    cum[0] = 0.0
                    for (i in 1 until routeWaypoints.size) {
                        val prev = routeWaypoints[i - 1]
                        val curr = routeWaypoints[i]
                        totalM += computeDistanceMeters(prev.first, prev.second, curr.first, curr.second)
                        cum[i] = totalM
                    }
                    routeCumulativeMeters = cum
                    routeTotalMeters = totalM
                    routeTraveledMeters = 0.0
                    isRouteSimForward = true
                    val startPt = routeWaypoints.first()
                    val endPt = routeWaypoints.last()
                    point1Lat = startPt.first
                    point1Lng = startPt.second
                    point2Lat = endPt.first
                    point2Lng = endPt.second
                    SettingsStore.setPoint1(this@MainActivity, point1Lat, point1Lng)
                    SettingsStore.setPoint2(this@MainActivity, point2Lat, point2Lng)
                    updateTwoPointSummaryUI()
                    updateRouteMetricsUI()
                    if (promptSpeedDialog) {
                        showRouteSpeedCustomizationDialog(startImmediately = true)
                    }
                } catch (_: Throwable) {}
            }
        }
    }


    internal fun updateExtraOrderButtonUI() {
        if (!::btnExtraOrder.isInitialized) return
        if (isExtraOrderEnabled) {
            btnExtraOrder.text = tr("➕ طلب إضافي: مفعل ✅ (عدد الطلبات: 3)", "➕ Extra Order: ON ✅ (Orders: 3)")
            btnExtraOrder.setBackgroundColor(Color.parseColor("#059669"))
            btnExtraOrder.setTextColor(Color.WHITE)
        } else {
            btnExtraOrder.text = tr("➕ طلب إضافي: مغلق (عدد الطلبات: 2)", "➕ Extra Order: OFF (Orders: 2)")
            btnExtraOrder.setBackgroundColor(Color.parseColor("#475569"))
            btnExtraOrder.setTextColor(Color.WHITE)
        }
    }


    internal fun createStyledCard(): CardView {
        return CardView(this).apply {
            radius = 40f
            cardElevation = 3f
            setCardBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, 24)
            }
        }
    }

    internal fun createLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#1E293B"))
            setPadding(0, 18, 0, 8)
        }
    }

    internal fun createInput(initialValue: String): EditText {
        return EditText(this).apply {
            setText(if (initialValue == "0.0") "0" else initialValue)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#0F172A"))
            background = roundedBg("#F8FAFC", 12f, "#CBD5E1", 2)
            setPadding(24, 22, 24, 22)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            isFocusable = true
            isFocusableInTouchMode = true
            isEnabled = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
        }
    }

    internal fun generateRandomAndroidId(): String {
        val chars = "0123456789abcdef"
        val rnd = Random()
        val sb = StringBuilder(16)
        for (i in 0 until 16) {
            sb.append(chars[rnd.nextInt(chars.length)])
        }
        return sb.toString()
    }

    internal fun saveAllSettings(showToast: Boolean = true) {
        val master = swMaster.isChecked

        val customId = edtAndroidId.text.toString().trim()
        val spoofId = customId.isNotEmpty()

        val fixLoc = chkFixLoc.isChecked
        val fakeLoc = chkFakeLoc.isChecked
        val lat = SettingsStore.getFakeLat(this).takeIf { it != 0.0 } ?: edtLat.text.toString().toDoubleOrNull()?.takeIf { it != 0.0 } ?: point1Lat
        val lng = SettingsStore.getFakeLng(this).takeIf { it != 0.0 } ?: edtLng.text.toString().toDoubleOrNull()?.takeIf { it != 0.0 } ?: point1Lng

        val autoAccept = chkAutoAccept.isChecked
        val autoReject = chkAutoReject.isChecked
        val dryRun = false
        lastManualToggleMs = System.currentTimeMillis()
        val minPrice = parseLocalizedDouble(edtMinPrice.text.toString())
        val maxRest = parseLocalizedDouble(edtMaxDistRest.text.toString())
        val maxCust = parseLocalizedDouble(edtMaxDistCust.text.toString())

        val activePolling = true
        val pollInterval = 0.0f
        val parallelReqs = 3

        SettingsStore.setMasterRunning(this, master)
        composeMasterActive.value = master
        SettingsStore.setSpoofAndroidId(this, spoofId)
        SettingsStore.setSpoofedAndroidId(this, customId)

        SettingsStore.setFixLocation(this, fixLoc)
        SettingsStore.setFakeLocation(this, fakeLoc)
        SettingsStore.setFakeLat(this, lat)
        SettingsStore.setFakeLng(this, lng)
        SettingsStore.setPoint1(this, point1Lat, point1Lng)
        SettingsStore.setPoint2(this, point2Lat, point2Lng)
        SettingsStore.setVariableSpeedEnabled(this, isVariableSpeedMode)
        SettingsStore.setRouteSimMinSpeedKmh(this, routeSimMinSpeedKmh)
        SettingsStore.setRouteSimMaxSpeedKmh(this, routeSimMaxSpeedKmh)

        SettingsStore.setAutoAccept(this, autoAccept)
        SettingsStore.setAutoReject(this, autoReject)
        SettingsStore.setDryRun(this, dryRun)
        SettingsStore.setStayInBackground(this, true)
        SettingsStore.setSilenceAlertTone(this, true)
        SettingsStore.setSanedLiteMode(this, true)
        if (::chkFloatingHoldAccept.isInitialized) SettingsStore.setFloatingHoldAcceptEnabled(this, chkFloatingHoldAccept.isChecked)
        SettingsStore.setSoundEnabled(this, true)
        SettingsStore.setStrictVersionCheck(this, chkStrictVersionCheck.isChecked)
        if (::chkFloatingOverlay.isInitialized) SettingsStore.setFloatingOverlayEnabled(this, chkFloatingOverlay.isChecked)
        SettingsStore.setShowFoodPrice(this, true)
        SettingsStore.setExtraOrderEnabled(this, isExtraOrderEnabled)
        SettingsStore.setMinPrice(this, minPrice)
        SettingsStore.setMaxDistRest(this, maxRest)
        SettingsStore.setMaxDistCust(this, maxCust)

        SettingsStore.setActivePolling(this, activePolling)
        SettingsStore.setPollInterval(this, pollInterval)
        SettingsStore.setParallelRequests(this, parallelReqs)

        if (::chkHookEarlyCloaker.isInitialized) {
            SettingsStore.setHookEarlyCloaker(this, chkHookEarlyCloaker.isChecked)
            SettingsStore.setHookSecCloaker(this, chkHookSecCloaker.isChecked)
            SettingsStore.setHookLocation(this, chkHookLocation.isChecked)
            SettingsStore.setHookDeviceSpoofer(this, chkHookDeviceSpoofer.isChecked)
            SettingsStore.setHookOrders(this, chkHookOrders.isChecked)
            SettingsStore.setHookBootstrapLoop(this, chkHookBootstrapLoop.isChecked)
        }

        refreshOrdersLogUI()
        if (showToast) {
            Toast.makeText(
                this,
                tr("✅ تم حفظ وتطبيق جميع الإعدادات فوراً", "✅ All settings saved & applied immediately"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    internal val ordersUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                "dev.saned.assistant.UI_REFRESH_ORDERS" -> {
                    refreshOrdersLogUI()
                }
                "dev.saned.assistant.UI_SETTINGS_UPDATED" -> {
                    if (android.os.SystemClock.elapsedRealtime() - lastPushedLicenseElapsedMs > 1500L) {
                        reloadSettingsIntoUI()
                        refreshOrdersLogUI()
                    }
                }
                "dev.saned.assistant.UI_REFRESH_LOGS", "dev.saned.assistant.ACTION_DIAG_LOG" -> {
                    refreshDiagLogsUI()
                }
                "dev.jing.sanedhook.b" -> {
                    val ordersJson = intent.getStringExtra("o")
                    if (!ordersJson.isNullOrEmpty()) {
                        uiBgExecutor.execute {
                            mergeOrdersBatchInPlaceUi(ordersJson)
                        }
                    } else {
                        refreshOrdersLogUI()
                    }
                }
                "dev.saned.assistant.UI_PONG_RECEIVED", "dev.saned.assistant.ACTION_PONG" -> {
                    handlePongResponse(intent)
                }
                "dev.saned.assistant.UI_TEST_API_RESULT" -> {
                    handleTestApiResult(intent)
                }
            }
        }
    }

    internal fun handlePongResponse(intent: Intent) {
        val batchJson = intent.getStringExtra("orders_batch_json")
        if (!batchJson.isNullOrEmpty() && batchJson != "[]") {
            val bHash = batchJson.hashCode()
            if (bHash != lastReceivedBatchHash) {
                lastReceivedBatchHash = bHash
                uiBgExecutor.execute {
                    mergeOrdersBatchInPlaceUi(batchJson)
                }
            }
        }
        val pongDiagBatch = intent.getStringExtra("diag_logs_batch") ?: ""
        if (pongDiagBatch.isNotEmpty()) {
            uiBgExecutor.execute {
                io.github.libxposed.service.XposedProvider.mergeDiagLogsBatch(this@MainActivity, pongDiagBatch)
                if (currentTab == 2) {
                    runOnUiThread { refreshDiagLogsUI(force = true) }
                }
            }
        }
        val pongLedger = intent.getStringExtra("jdrv_trial_ledger_entry") ?: ""
        val pongHighClock = intent.getLongExtra("jdrv_highest_clock_ms", 0L)
        if (pongHighClock > 1700000000000L || pongLedger.isNotEmpty()) {
            uiBgExecutor.execute {
                try {
                    if (pongHighClock > 1700000000000L) {
                        dev.saned.assistant.SecurityBridge.ratchetHighestClockMs(this@MainActivity, pongHighClock)
                    }
                    if (pongLedger.isNotEmpty()) {
                        val devId = getHardwareDeviceId()
                        val (_, tTag) = deriveDeterministicDeviceTrialKey(devId)
                        val parsedTs = dev.saned.assistant.SecurityBridge.parseAndVerifyVaultEntry(this@MainActivity, pongLedger, tTag, devId)
                        if (parsedTs > 0L) {
                            val prevLocal = readVerifiedFirstActivationMs(tTag, devId)
                            dev.saned.assistant.SecurityBridge.saveImmortalActivationMs(this@MainActivity, tTag, devId, parsedTs)
                            if (prevLocal <= 0L || parsedTs < prevLocal) {
                                runOnUiThread { enforceLicenseGateUI() }
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        }
    val pingTime = intent.getLongExtra("ping_timestamp", 0L)
        val now = System.currentTimeMillis()
        val latency = if (pingTime > 0) (now - pingTime).coerceAtLeast(0L) else 0L
        lastPongTimestamp = now

        val hasToken = intent.getBooleanExtra("has_auth_token", false)
        val ordersCount = intent.getIntExtra("orders_count", 0)
        val httpCount = intent.getIntExtra("http_requests_count", 0)
        val pollCount = intent.getIntExtra("polling_hits", 0)
        val lastUrl = intent.getStringExtra("last_http_url") ?: tr("لا يوجد بعد", "None yet")
        val lastCode = intent.getIntExtra("last_http_code", 0)
        val lastEvent = intent.getStringExtra("last_order_event") ?: tr("جاهز", "Ready")

        runOnUiThread {
            if (::tvPingStatus.isInitialized) {
                tvPingStatus.text = tr(
                    "متصل بالتطبيق مباشرة (الاستجابة: ${latency} ملي ثانية) 🟢",
                    "Connected to Target App (Ping: ${latency} ms) 🟢"
                )
                tvPingStatus.setTextColor(Color.parseColor("#059669"))
                val tokenLabel = if (hasToken) {
                    tr("الجلسة متصلة ✅", "Token Cached ✅")
                } else {
                    tr("بانتظار تسجيل الدخول ⏳", "Waiting for Login ⏳")
                }
                tvPingDetails.text = tr(
                    "النظام: نشط  •  المصادقة: $tokenLabel  •  الطلبات المسجلة: $ordersCount",
                    "Hook: Active  •  Auth: $tokenLabel  •  Orders Logged: $ordersCount"
                )
            }

            if (::tvHttpRequestsCount.isInitialized) {
                tvHttpRequestsCount.text = tr(
                    "إجمالي طلبات الشبكة الملتقطة: $httpCount",
                    "Total Captured Network Requests: $httpCount"
                )
                tvPollingHits.text = tr(
                    "عمليات فحص السيرفر في الخلفية: $pollCount",
                    "Background Server Polling Hits: $pollCount"
                )
                tvLastHttpUrl.text = tr("آخر طلب: $lastUrl", "Last Request: $lastUrl") + (if (lastCode > 0) " (HTTP $lastCode)" else "")
                tvLastOrderEvent.text = tr("آخر حدث: $lastEvent", "Last Event: $lastEvent")
            }
        }
    }

    internal fun handleTestApiResult(intent: Intent) {
        val code = intent.getIntExtra("status_code", -1)
        val latency = intent.getLongExtra("latency_ms", 0L)
        val url = intent.getStringExtra("url") ?: ""
        val body = intent.getStringExtra("body_snippet") ?: ""
        val hasToken = intent.getBooleanExtra("has_token", false)

        runOnUiThread {
            val tokenStr = if (hasToken) {
                tr("موجود ومرفق ✅", "Attached ✅")
            } else {
                tr("غير متوفر ❌", "Missing ❌")
            }
            val message = if (isAr) {
                """
                رمز الاستجابة: HTTP $code (${latency} ملي ثانية)
                رمز الجلسة: $tokenStr
                الرابط: $url
                
                معاينة الرد:
                $body
                """.trimIndent()
            } else {
                """
                Status Code: HTTP $code (${latency}ms)
                Auth Token: $tokenStr
                Target URL: $url
                
                Response Preview:
                $body
                """.trimIndent()
            }

            AlertDialog.Builder(this)
                .setTitle(tr("🧪 نتيجة فحص اتصال السيرفر", "🧪 Server API Probe Result"))
                .setMessage(message)
                .setPositiveButton(tr("حسناً", "OK"), null)
                .show()
        }
    }

    internal fun reloadSettingsIntoUI() {
        if (System.currentTimeMillis() - lastManualToggleMs < 2000L) return
        isReloadingSettingsUi = true
        try {
            if (::swMaster.isInitialized) {
                val m = SettingsStore.isMasterRunning(this)
                if (swMaster.isChecked != m) swMaster.isChecked = m
                updateMasterStatusUI(m)
                refreshAndroidModeBtnCallback?.invoke()
            }
            if (::chkAutoAccept.isInitialized) chkAutoAccept.isChecked = SettingsStore.isAutoAccept(this)
            if (::chkAutoReject.isInitialized) chkAutoReject.isChecked = SettingsStore.isAutoReject(this)
            if (::chkStayInBackground.isInitialized) chkStayInBackground.isChecked = SettingsStore.isStayInBackground(this)
            if (::chkSilenceAlertTone.isInitialized) chkSilenceAlertTone.isChecked = SettingsStore.isSilenceAlertTone(this)
            if (::chkSanedLiteMode.isInitialized) chkSanedLiteMode.isChecked = SettingsStore.isSanedLiteMode(this)
            if (::chkFloatingHoldAccept.isInitialized) chkFloatingHoldAccept.isChecked = SettingsStore.isFloatingHoldAcceptEnabled(this)
            if (::chkSoundAlert.isInitialized) chkSoundAlert.isChecked = SettingsStore.isSoundEnabled(this)
            if (::chkFloatingOverlay.isInitialized) chkFloatingOverlay.isChecked = SettingsStore.isFloatingOverlayEnabled(this)
            if (::edtMinPrice.isInitialized && !edtMinPrice.hasFocus()) {
                val mp = SettingsStore.getMinPrice(this)
                val mpStr = if (mp <= 0.0) "" else if (mp == mp.toInt().toDouble()) mp.toInt().toString() else mp.toString()
                if (edtMinPrice.text.toString() != mpStr) edtMinPrice.setText(mpStr)
            }
            if (::edtMaxDistRest.isInitialized && !edtMaxDistRest.hasFocus()) {
                val mr = SettingsStore.getMaxDistRest(this)
                val mrStr = if (mr <= 0.0) "" else if (mr == mr.toInt().toDouble()) mr.toInt().toString() else mr.toString()
                if (edtMaxDistRest.text.toString() != mrStr) edtMaxDistRest.setText(mrStr)
            }
            if (::edtMaxDistCust.isInitialized && !edtMaxDistCust.hasFocus()) {
                val mc = SettingsStore.getMaxDistCust(this)
                val mcStr = if (mc <= 0.0) "" else if (mc == mc.toInt().toDouble()) mc.toInt().toString() else mc.toString()
                if (edtMaxDistCust.text.toString() != mcStr) edtMaxDistCust.setText(mcStr)
            }
            isExtraOrderEnabled = SettingsStore.isExtraOrderEnabled(this)
            updateExtraOrderButtonUI()
            if (::chkFakeLoc.isInitialized) {
                val fl = SettingsStore.isFakeLocation(this)
                if (chkFakeLoc.isChecked != fl) chkFakeLoc.isChecked = fl
            }
            if (::chkAndroidId.isInitialized) chkAndroidId.isChecked = SettingsStore.isSpoofAndroidId(this)
            if (::edtAndroidId.isInitialized) {
                val aid = SettingsStore.getSpoofedAndroidId(this)
                if (aid.isNotEmpty() && edtAndroidId.text.toString() != aid) edtAndroidId.setText(aid)
            }
            updateRouteSimBannerUI()
        } catch (_: Throwable) {} finally {
            isReloadingSettingsUi = false
        }
    }

    override fun onResume() {
        super.onResume()
        requestMaxDisplayRefreshRate()
        io.github.libxposed.service.XposedProvider.ensureServiceBinderConnected(this)
        enforceLicenseGateUI()
        syncRemoteKillSwitchAsync()
        reloadSettingsIntoUI()
        refreshOrdersLogUI()
        refreshDiagLogsUI()
        SettingsStore.broadcastSettings(this)

        try {
            val filter = IntentFilter().apply {
                addAction("dev.saned.assistant.UI_REFRESH_ORDERS")
                addAction("dev.saned.assistant.UI_SETTINGS_UPDATED")
                addAction("dev.saned.assistant.UI_REFRESH_LOGS")
                addAction("dev.saned.assistant.ACTION_DIAG_LOG")
                addAction("dev.jing.sanedhook.b")
                addAction("dev.saned.assistant.UI_PONG_RECEIVED")
                addAction("dev.saned.assistant.ACTION_PONG")
                addAction("dev.saned.assistant.UI_TEST_API_RESULT")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(ordersUpdateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(ordersUpdateReceiver, filter)
            }
        } catch (_: Throwable) {}

        mainHandler.post(pingRunnable)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(pingRunnable)
        try {
            unregisterReceiver(ordersUpdateReceiver)
        } catch (_: Throwable) {}
        saveAllSettings(showToast = false)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(routeSimTickRunnable)
        mainHandler.removeCallbacks(pingRunnable)
        super.onDestroy()
    }
}
