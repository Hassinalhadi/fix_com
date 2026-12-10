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

internal fun MainActivity.buildSettingsTabView(): ScrollView {
    val scroll = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor("#F4F6F9"))
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }

    val mainLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(28, 24, 28, 60)
    }

    mainLayout.addView(createLicenseAndRightsCard())
    mainLayout.addView(createLanguageCard())
    mainLayout.addView(createConnectionPingCard().apply { visibility = View.GONE })
    mainLayout.addView(createDiagnosticsCard().apply { visibility = View.GONE })
    mainLayout.addView(createMasterSwitchCard())
    mainLayout.addView(createFiltersCard())
    // Server Polling card is kept initialized in memory (locked to ON, Interval=0, Parallel=3) but hidden from Settings UI
    val hiddenPollingCard = createPollingCard().apply { visibility = View.GONE }
    mainLayout.addView(hiddenPollingCard)
    mainLayout.addView(createAndroidIdCard())
    // Location Shortcut card is kept in memory with camouflaged title but hidden from Settings UI
    val hiddenLocShortcutCard = createLocationShortcutCard().apply { visibility = View.GONE }
    mainLayout.addView(hiddenLocShortcutCard)

    val btnSave = Button(this).apply {
        text = tr("💾 حفظ وتطبيق جميع الإعدادات", "💾 Save & Apply All Settings")
        textSize = 16.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#059669"))
        setPadding(32, 36, 32, 36)
        setOnClickListener { saveAllSettings() }
    }
    mainLayout.addView(btnSave)

    scroll.addView(mainLayout)
    return scroll
}

internal fun MainActivity.createLanguageCard(): CardView {
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
        setBackgroundColor(Color.parseColor("#FFFFFF"))
    }

    val title = TextView(this).apply {
        text = tr("🌐 لغة التطبيق", "🌐 Application Language")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 6)
    }
    layout.addView(title)

    val desc = TextView(this).apply {
        text = tr(
            "اختر لغة واجهة التطبيق بالكامل (عربي خالص أو إنجليزي خالص بدون دمج بين اللغتين):",
            "Select the application interface language (pure Arabic or pure English without mixing languages):"
        )
        textSize = 12f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 14)
    }
    layout.addView(desc)

    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    val btnArabic = Button(this).apply {
        text = if (isAr) "✅ العربية" else "العربية"
        textSize = 15.5f
        setPadding(24, 28, 24, 28)
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor(if (isAr) "#4F46E5" else "#E2E8F0"))
        setTextColor(if (isAr) Color.WHITE else Color.parseColor("#1E293B"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 8, 0)
        }
        setOnClickListener {
            switchLanguage("ar")
        }
    }
    btnRow.addView(btnArabic)

    val btnEnglish = Button(this).apply {
        text = if (!isAr) "✅ English" else "English"
        textSize = 15.5f
        setPadding(24, 28, 24, 28)
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor(if (!isAr) "#4F46E5" else "#E2E8F0"))
        setTextColor(if (!isAr) Color.WHITE else Color.parseColor("#1E293B"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(8, 0, 0, 0)
        }
        setOnClickListener {
            switchLanguage("en")
        }
    }
    btnRow.addView(btnEnglish)

    layout.addView(btnRow)
    card.addView(layout)
    return card
}

internal fun MainActivity.createConnectionPingCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
        setBackgroundColor(Color.parseColor("#FFFFFF"))
    }

    val title = TextView(this).apply {
        text = tr("📡 حالة الاتصال المباشر بالتطبيق", "📡 Live App Connection Status")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(title)

    tvPingStatus = TextView(this).apply {
        text = tr("جاري فحص الاتصال بتطبيق ساند... ⏳", "Checking connection to target app... ⏳")
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#D97706"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(tvPingStatus)

    tvPingDetails = TextView(this).apply {
        text = tr(
            "النظام: قيد التهيئة  •  المصادقة: بانتظار تسجيل الدخول  •  الطلبات: 0",
            "Hook: Initializing  •  Auth: Waiting for login  •  Orders: 0"
        )
        textSize = 12f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 12)
    }
    layout.addView(tvPingDetails)

    val btnPing = Button(this).apply {
        text = tr("⚡ فحص الاتصال الآن", "⚡ Test Connection Now")
        textSize = 12.5f
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor("#2563EB"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            sendPing()
            Toast.makeText(
                _act,
                tr("تم إرسال نبضة فحص الاتصال", "Connection ping request sent"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    layout.addView(btnPing)

    card.addView(layout)
    return card
}

internal fun MainActivity.createDiagnosticsCard(): CardView {
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
        setBackgroundColor(Color.parseColor("#FFFFFF"))
    }

    val title = TextView(this).apply {
        text = tr("🌐 تشخيص الشبكة والاتصال المباشر بالسيرفر", "🌐 Network & Direct Server Diagnostics")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(title)

    val sub = TextView(this).apply {
        text = tr(
            "مراقبة حية لحركة الشبكة، وعدد عمليات السحب في الخلفية، واختبار الاتصال الفوري:",
            "Live inspection of network traffic, background polling hits, and direct server probe:"
        )
        textSize = 11.5f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 10)
    }
    layout.addView(sub)

    tvOkHttpHookStatus = TextView(this).apply {
        text = tr("حالة معترض الشبكة: نشط ويعترض الطلبات 🟢", "Network Interceptor: Active & Intercepting 🟢")
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#059669"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(tvOkHttpHookStatus)

    tvHttpRequestsCount = TextView(this).apply {
        text = tr("إجمالي طلبات الشبكة الملتقطة: 0", "Total Captured Network Requests: 0")
        textSize = 12.5f
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(tvHttpRequestsCount)

    tvPollingHits = TextView(this).apply {
        text = tr("عمليات فحص السيرفر في الخلفية: 0", "Background Server Polling Hits: 0")
        textSize = 12.5f
        setTextColor(Color.parseColor("#334155"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(tvPollingHits)

    tvLastHttpUrl = TextView(this).apply {
        text = tr("آخر طلب شبكة: بانتظار حركة البيانات...", "Last Request: Waiting for network traffic...")
        textSize = 11.5f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 4)
    }
    layout.addView(tvLastHttpUrl)

    tvLastOrderEvent = TextView(this).apply {
        text = tr("آخر حدث: جاهز لاستقبال الطلبات", "Last Event: Ready for orders")
        textSize = 11.5f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 12)
    }
    layout.addView(tvLastOrderEvent)

    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }

    val btnTestApi = Button(this).apply {
        text = tr("🧪 فحص اتصال السيرفر", "🧪 Test Server API")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
        setBackgroundColor(Color.parseColor("#0D9488"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            sendTestApiProbe()
        }
    }
    btnRow.addView(btnTestApi)

    val spacer = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(16, 1)
    }
    btnRow.addView(spacer)

    val btnSimOrder = Button(this).apply {
        text = tr("⚡ محاكاة طلب تجريبي", "⚡ Simulate Test Order")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setBackgroundColor(Color.parseColor("#7C3AED"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            sendSimulateOrder()
        }
    }
    btnRow.addView(btnSimOrder)

    layout.addView(btnRow)

    val btnRow2 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 10, 0, 0)
    }
    val btnClearToken = Button(this).apply {
        text = tr("🗑️ مسح رمز الجلسة المخزن", "🗑️ Clear Cached Session Token")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setBackgroundColor(Color.parseColor("#475569"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            sendClearToken()
        }
    }
    btnRow2.addView(btnClearToken)
    layout.addView(btnRow2)

    card.addView(layout)
    return card
}

internal fun MainActivity.sendTestApiProbe() {
    Toast.makeText(
        this,
        tr("جاري اختبار الاتصال المباشر بالسيرفر...", "Testing direct server connection..."),
        Toast.LENGTH_SHORT
    ).show()
    val intent = Intent("dev.saned.assistant.ACTION_TEST_API").apply {
        setPackage("net.jahez.fleets")
    }
    sendBroadcast(intent)
    try {
        sendBroadcast(Intent("dev.saned.assistant.ACTION_TEST_API"))
    } catch (_: Throwable) {}
}

internal fun MainActivity.sendSimulateOrder() {
    val _act = this
    Toast.makeText(
        this,
        tr("جاري إنشاء طلب تجريبي...", "Simulating test order..."),
        Toast.LENGTH_SHORT
    ).show()
    val intent = Intent("dev.saned.assistant.ACTION_SIMULATE_ORDER").apply {
        setPackage("net.jahez.fleets")
    }
    sendBroadcast(intent)
    try {
        sendBroadcast(Intent("dev.saned.assistant.ACTION_SIMULATE_ORDER"))
    } catch (_: Throwable) {}

    mainHandler.postDelayed({
        val testNum = (100000000..999999999).random()
        val simOrder = OrderModel(
            id = testNum,
            reference = "#$testNum",
            status = if (isAr) "مقبول ✅" else "Accepted ✅",
            restaurant = if (isAr) "ماكدونالدز - فرع الملقا" else "McDonald's - Al Malqa Branch",
            pickupAddress = if (isAr) "حي الملقا، الرياض 13524" else "Al Malqa District, Riyadh 13524",
            customerName = if (isAr) "عبدالله الشمري" else "Abdullah Al-Shammari",
            customerPhone = "0551234567",
            address = if (isAr) "حي حطين، الرياض" else "Hittin District, Riyadh",
            pickupLat = 24.803508,
            pickupLng = 46.604578,
            destLat = 24.774265,
            destLng = 46.618340,
            price = 7.00,
            currency = "SAR",
            cashAmount = 0.0,
            foodPrice = 65.00,
            paymentMethod = if (isAr) "مدفوع مسبقاً" else "Prepaid",
            distanceKm = 0.5,
            customerDistanceKm = 2.8,
            decisionReason = if (isAr) "تم القبول (0.5 كم / 2.8 كم)" else "Accepted (0.5 km / 2.8 km)",
            isMissedOrRejected = false,
            time = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())
        )

        io.github.libxposed.service.XposedProvider.saveOrderAndNotify(
            _act,
            simOrder
        )
        switchTab(0)
        refreshOrdersLogUI()
    }, 150)
}

internal fun MainActivity.sendClearToken() {
    val intent = Intent("dev.saned.assistant.ACTION_CLEAR_TOKEN").apply {
        setPackage("net.jahez.fleets")
    }
    sendBroadcast(intent)
    try {
        sendBroadcast(Intent("dev.saned.assistant.ACTION_CLEAR_TOKEN"))
    } catch (_: Throwable) {}
    Toast.makeText(
        this,
        tr("تم مسح رمز الجلسة المخزن! افتح التطبيق لتحديث الجلسة.", "Session token cache cleared! Open the target app to refresh."),
        Toast.LENGTH_LONG
    ).show()
    sendPing()
}

internal fun MainActivity.sendPing() {
    val pingTime = System.currentTimeMillis()
    try {
        val intent = Intent("dev.saned.assistant.ACTION_PING").apply {
            setPackage("net.jahez.fleets")
            putExtra("timestamp", pingTime)
        }
        sendBroadcast(intent)
    } catch (_: Throwable) {}

    try {
        val gIntent = Intent("dev.saned.assistant.ACTION_PING").apply {
            putExtra("timestamp", pingTime)
        }
        sendBroadcast(gIntent)
    } catch (_: Throwable) {}
}

internal fun MainActivity.checkPingTimeout() {
    val now = System.currentTimeMillis()
    if (lastPongTimestamp > 0 && (now - lastPongTimestamp) > 4000L) {
        if (isInit { tvPingStatus }) {
            tvPingStatus.text = tr("🔴 غير متصل (التطبيق مغلق أو غير نشط)", "🔴 Disconnected (Target App Closed or Inactive)")
            tvPingStatus.setTextColor(Color.parseColor("#DC2626"))
            tvPingDetails.text = tr("افتح تطبيق ساند لتفعيل الربط المباشر", "Open the target app to establish real-time link")
        }
    }
}

internal fun MainActivity.createMasterSwitchCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
        setBackgroundColor(Color.parseColor("#FFFFFF"))
    }

    val title = TextView(this).apply {
        text = tr("🔘 مفتاح التشغيل الرئيسي", "🔘 Master Control Switch")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(title)

    tvMasterStatus = TextView(this).apply {
        textSize = 13f
        setPadding(0, 0, 0, 16)
    }

    swMaster = Switch(this).apply {
        text = tr("تفعيل جميع ميزات J-Driver (تشغيل / إيقاف شامل)", "Enable All J-Driver Functions (Master ON / OFF)")
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        setPadding(12, 22, 12, 22)
        isChecked = SettingsStore.isMasterRunning(_act)
        setOnCheckedChangeListener { _, isChecked ->
            updateMasterStatusUI(isChecked)
            SettingsStore.setMasterRunning(_act, isChecked)
        }
    }
    layout.addView(swMaster)
    layout.addView(tvMasterStatus)

    val btnAndroidModeSwitch = TextView(this).apply {
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        setTextColor(Color.WHITE)
        setPadding(24, 22, 24, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 14, 0, 4)
        }
        fun updateModeBtnUI() {
            val a17 = SettingsStore.isAndroid17Mode(_act)
            text = if (a17) {
                tr("📲 وضع النظام: أندرويد 17 (A17 V8) ⚡  [اضغط للتحويل لأندرويد 16 فما تحت]", "📲 System Mode: Android 17 (A17 V8) ⚡  [Tap for Android 16 & Below]")
            } else {
                tr("📲 وضع النظام: أندرويد 16 فما تحت 🚀  [اضغط للتحويل لأندرويد 17]", "📲 System Mode: Android 16 & Below 🚀  [Tap for Android 17]")
            }
            background = roundedBg(if (a17) "#0284C7" else "#059669", 12f)
        }
        refreshAndroidModeBtnCallback = { updateModeBtnUI() }
        updateModeBtnUI()
        setOnClickListener {
            val next = !SettingsStore.isAndroid17Mode(_act)
            SettingsStore.setAndroid17Mode(_act, next)
            updateModeBtnUI()
            Toast.makeText(
                _act,
                if (next) {
                    tr("⚡ تم التبديل إلى وضع أندرويد 17 (DEEP_LOG_A17_V8)", "⚡ Switched to Android 17 Mode (DEEP_LOG_A17_V8)")
                } else {
                    tr("🚀 تم التبديل إلى وضع أندرويد 16 فما تحت (السرعة القصوى)", "🚀 Switched to Android 16 & Below Mode")
                },
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    btnAndroidModeSwitch.visibility = View.GONE

    updateMasterStatusUI(swMaster.isChecked)
    card.addView(layout)
    return card
}

internal fun MainActivity.updateMasterStatusUI(isRunning: Boolean) {
    if (isRunning) {
        tvMasterStatus.text = tr("الحالة: 🟢 نشط وجاهز لالتقاط الطلبات فوراً", "Status: 🟢 Active & Ready for Orders")
        tvMasterStatus.setTextColor(Color.parseColor("#059669"))
    } else {
        tvMasterStatus.text = tr("الحالة: 🔴 متوقف (يستمر عرض الطلبات في تبويب الطلبات)", "Status: 🔴 Stopped (Orders are still logged in Orders tab)")
        tvMasterStatus.setTextColor(Color.parseColor("#DC2626"))
    }
}

internal fun MainActivity.createAndroidIdCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }

    val title = TextView(this).apply {
        text = tr("📱 تغيير معرف الجهاز (Change Android ID)", "📱 Change Android ID")
        textSize = 16.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(title)

    val note = TextView(this).apply {
        text = tr(
            "يتيح لك هذا الخيار تفعيل أو توليد معرف جهاز (Android ID) جديد لتسجيل الدخول بدون حظر الجهاز:",
            "Enable or generate a custom 16-character Android ID reported to the target app on login:"
        )
        textSize = 12.5f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 12)
    }
    layout.addView(note)

    chkAndroidId = CheckBox(this).apply {
        text = tr("تفعيل تغيير معرف الجهاز (Change Android ID)", "Enable Custom Android ID")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isSpoofAndroidId(_act)
        setOnCheckedChangeListener { _, isChecked ->
            SettingsStore.setSpoofAndroidId(_act, isChecked)
        }
    }
    chkAndroidId.visibility = View.GONE
    layout.addView(chkAndroidId)

    edtAndroidId = EditText(this).apply {
        hint = tr("أدخل أي معرف لتفعيله تلقائياً (اتركه فارغاً للإيقاف)", "Enter any ID to auto-enable (leave empty to disable)")
        setText(SettingsStore.getSpoofedAndroidId(_act))
        textSize = 15.5f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#0F172A"))
        background = roundedBg("#F8FAFC", 12f, "#CBD5E1", 2)
        setPadding(24, 22, 24, 22)
        setSingleLine(true)
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val v = s?.toString()?.trim() ?: ""
                val active = v.isNotEmpty()
                if (isInit { chkAndroidId }) chkAndroidId.isChecked = active
                SettingsStore.setSpoofAndroidId(_act, active)
                SettingsStore.setSpoofedAndroidId(_act, v)
            }
        })
    }
    layout.addView(edtAndroidId)

    val btnRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 14, 0, 0)
    }

    val btnGen = Button(this).apply {
        text = tr("📋 لصق IMEI", "📋 Paste IMEI")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#4F46E5"))
        setPadding(16, 26, 16, 26)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 8, 0)
        }
        setOnClickListener {
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val pasted = clip.primaryClip?.getItemAt(0)?.coerceToText(_act)?.toString()?.trim() ?: ""
            if (pasted.isNotEmpty()) {
                edtAndroidId.setText(pasted)
                chkAndroidId.isChecked = true
                SettingsStore.setSpoofAndroidId(_act, true)
                SettingsStore.setSpoofedAndroidId(_act, pasted)
                Toast.makeText(
                    _act,
                    tr("✅ تم لصق وتفعيل المعرف: " + pasted, "✅ Pasted & enabled IMEI: " + pasted),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    _act,
                    tr("⚠️ الحافظة فارغة، يرجى نسخ IMEI أولاً", "⚠️ Clipboard is empty, please copy IMEI first"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
    btnRow.addView(btnGen)

    val btnCopy = Button(this).apply {
        text = tr("🛑 إيقاف إجباري لساند", "🛑 Force Stop Saned")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#DC2626"))
        setPadding(16, 26, 16, 26)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(8, 0, 0, 0)
        }
        setOnClickListener {
            saveAllSettings()
            try {
                sendBroadcast(Intent("dev.saned.assistant.ACTION_FORCE_STOP_SANED").apply {
                    setPackage("net.jahez.fleets")
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                })
                sendBroadcast(Intent("dev.saned.assistant.ACTION_FORCE_STOP_SANED"))
            } catch (_: Throwable) {}
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                am.killBackgroundProcesses("net.jahez.fleets")
            } catch (_: Throwable) {}
            uiBgExecutor.execute {
                try {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", "am force-stop net.jahez.fleets")).waitFor()
                } catch (_: Throwable) {}
            }
            Toast.makeText(
                _act,
                tr("🛑 تم إيقاف تطبيق ساند إجبارياً (Force Stop)", "🛑 Force stopped Saned successfully"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    btnRow.addView(btnCopy)

    layout.addView(btnRow)
    card.addView(layout)
    return card
}

internal fun MainActivity.createLocationShortcutCard(): CardView {
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }
    val title = TextView(this).apply {
        text = tr("📦 توصيل الطلب", "📦 DELIVER ORDER")
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 6)
    }
    layout.addView(title)
    val sub = TextView(this).apply {
        text = tr(
            "انتقل إلى تبويب الخريطة لإدارة مسار توصيل الطلب.",
            "Open the Map tab to manage order delivery navigation."
        )
        textSize = 12f
        setTextColor(Color.parseColor("#475569"))
        setPadding(0, 0, 0, 14)
    }
    layout.addView(sub)
    val btnOpenMap = Button(this).apply {
        text = tr("📦 توصيل الطلب", "📦 DELIVER ORDER")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor("#2563EB"))
        setTextColor(Color.WHITE)
        setOnClickListener { switchTab(3) }
    }
    layout.addView(btnOpenMap)
    card.addView(layout)
    return card
}

internal fun MainActivity.createFiltersCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }

    val title = TextView(this).apply {
        text = tr("⚡ القبول التلقائي وفلاتر المسافة والسعر", "⚡ Auto-Accept & Distance / Price Filters")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(title)

    chkAutoAccept = CheckBox(this).apply {
        text = tr("🚀 تفعيل القبول التلقائي الفوري للطلبات المطابقة", "🚀 Enable Instant Auto-Accept for Matching Orders")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isAutoAccept(_act)
        setOnCheckedChangeListener { _, isChecked ->
            if (!isReloadingSettingsUi) {
                lastManualToggleMs = System.currentTimeMillis()
                SettingsStore.setAutoAccept(_act, isChecked)
            }
        }
    }
    layout.addView(chkAutoAccept)

    chkAutoReject = CheckBox(this).apply {
        text = tr("🛡️ تفعيل الرفض التلقائي للطلبات خارج حدود المسافة والسعر", "🛡️ Enable Instant Auto-Reject for Orders Outside Limits")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isAutoReject(_act)
        setOnCheckedChangeListener { _, isChecked ->
            if (!isReloadingSettingsUi) {
                lastManualToggleMs = System.currentTimeMillis()
                SettingsStore.setAutoReject(_act, isChecked)
            }
        }
    }
    layout.addView(chkAutoReject)

    // Dry-Run testing mode is permanently disabled and hidden for final production driver release
    chkDryRun = CheckBox(this).apply {
        isChecked = false
        visibility = View.GONE
    }
    layout.addView(chkDryRun)

    chkStayInBackground = CheckBox(this).apply {
        text = tr("📱 البقاء في الخلفية عند قبول الطلب تلقائياً", "📱 Keep App in Background When Orders Are Auto-Accepted")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isStayInBackground(_act)
    }
    layout.addView(chkStayInBackground)

    chkSilenceAlertTone = CheckBox(this).apply {
        text = tr("🔕 كتم صوت رنين الطلب المزعج عند القبول التلقائي", "🔕 Silence Loud Order Alert Tone on Auto-Accept")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isSilenceAlertTone(_act)
    }
    layout.addView(chkSilenceAlertTone)

    chkSanedLiteMode = CheckBox(this).apply {
        text = tr("⚡ وضع سانيد الخفيف والسرعة القصوى (Lite Mode)", "⚡ Saned Ultra-Lite Mode (Max Speed & Smoothness)")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#047857"))
        setPadding(12, 16, 12, 16)
        isChecked = SettingsStore.isSanedLiteMode(_act)
    }
    layout.addView(chkSanedLiteMode)

    chkSoundAlert = CheckBox(this).apply {
        text = tr("🔔 تشغيل نغمة خفيفة عند قبول الطلب", "🔔 Play Short Beep When an Order Is Accepted")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isSoundEnabled(_act)
    }
    layout.addView(chkSoundAlert)

    // Strict version check hidden in production UI
    chkStrictVersionCheck = CheckBox(this).apply {
        isChecked = false
        visibility = View.GONE
    }
    layout.addView(chkStrictVersionCheck)

    chkFloatingOverlay = CheckBox(this).apply {
        text = tr("⚡ إظهار الأيقونة الطائفة فوق شاشة ساند للتحكم السريع", "⚡ Show Floating Quick Control Icon Over Saned Screen")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setPadding(12, 18, 12, 18)
        isChecked = SettingsStore.isFloatingOverlayEnabled(_act)
        setOnCheckedChangeListener { _, isChecked ->
            if (!isReloadingSettingsUi) {
                lastManualToggleMs = System.currentTimeMillis()
                SettingsStore.setFloatingOverlayEnabled(_act, isChecked)
            }
        }
    }
    layout.addView(chkFloatingOverlay)
    chkFloatingHoldAccept = CheckBox(this).apply {
        text = tr(
            "⏳ زر القبول المعلّق العائم (إعادة المحاولة عند قيد 20 دقيقة)",
            "⏳ Floating Hold-Accept Button (Auto-Retry on 20-Min Limit)"
        )
        textSize = 14f
        setTextColor(Color.parseColor("#0F172A"))
        isChecked = SettingsStore.isFloatingHoldAcceptEnabled(_act)
        setPadding(8, 12, 8, 12)
        setOnCheckedChangeListener { _, isChecked ->
            if (!isReloadingSettingsUi) {
                lastManualToggleMs = System.currentTimeMillis()
                SettingsStore.setFloatingHoldAcceptEnabled(_act, isChecked)
            }
        }
    }
    layout.addView(chkFloatingHoldAccept)
    chkStayInBackground.visibility = View.GONE
    chkStayInBackground.isChecked = true
    chkSilenceAlertTone.visibility = View.GONE
    chkSilenceAlertTone.isChecked = true
    chkSanedLiteMode.visibility = View.GONE
    chkSanedLiteMode.isChecked = true
    chkSoundAlert.visibility = View.GONE
    chkSoundAlert.isChecked = true
    chkFloatingOverlay.visibility = View.VISIBLE
    chkFloatingOverlay.isChecked = SettingsStore.isFloatingOverlayEnabled(this)

    layout.addView(
        createLabel(
            tr(
                "الحد الأدنى لسعر التوصيل (ضع 0 لإلغاء الشرط):",
                "Minimum Delivery Price (Set 0 to disable limit):"
            )
        )
    )
    edtMinPrice = createInput(SettingsStore.getMinPrice(this).let { if (it <= 0.0) "" else it.toString() })
    layout.addView(edtMinPrice)

    layout.addView(
        createLabel(
            tr(
                "الحد الأقصى لبعد المطعم عنك بالكيلومتر (ضع 0 لإلغاء الشرط):",
                "Max Distance to Restaurant in km (Set 0 to disable limit):"
            )
        )
    )
    edtMaxDistRest = createInput(SettingsStore.getMaxDistRest(this).let { if (it <= 0.0) "" else it.toString() })
    layout.addView(edtMaxDistRest)

    layout.addView(
        createLabel(
            tr(
                "الحد الأقصى لبعد العميل عن المطعم بالكيلومتر (ضع 0 لإلغاء الشرط):",
                "Max Distance to Customer in km (Set 0 to disable limit):"
            )
        )
    )
    edtMaxDistCust = createInput(SettingsStore.getMaxDistCust(this).let { if (it <= 0.0) "" else it.toString() })
    layout.addView(edtMaxDistCust)

    val filterWatcher = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) {
            if (isReloadingSettingsUi) return
            lastManualToggleMs = System.currentTimeMillis()
            filterAutoSaveRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                try {
                    val mp = parseLocalizedDouble(edtMinPrice.text.toString())
                    val mr = parseLocalizedDouble(edtMaxDistRest.text.toString())
                    val mc = parseLocalizedDouble(edtMaxDistCust.text.toString())
                    SettingsStore.setMinPrice(_act, mp)
                    SettingsStore.setMaxDistRest(_act, mr)
                    SettingsStore.setMaxDistCust(_act, mc)
                } catch (_: Throwable) {}
            }
            filterAutoSaveRunnable = r
            mainHandler.postDelayed(r, 350L)
        }
    }
    edtMinPrice.addTextChangedListener(filterWatcher)
    edtMaxDistRest.addTextChangedListener(filterWatcher)
    edtMaxDistCust.addTextChangedListener(filterWatcher)

    isExtraOrderEnabled = SettingsStore.isExtraOrderEnabled(this)
    layout.addView(
        createLabel(
            tr(
                "عدد الطلبات المسموح بها (مغلق = 2 طلبات • مفعل = 3 طلبات):",
                "Allowed Orders Count (OFF = 2 Orders • ON = 3 Orders):"
            )
        )
    )
    btnExtraOrder = Button(this).apply {
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(28, 32, 28, 32)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 6, 0, 4)
        }
        setOnClickListener {
            isExtraOrderEnabled = !isExtraOrderEnabled
            SettingsStore.setExtraOrderEnabled(_act, isExtraOrderEnabled)
            updateExtraOrderButtonUI()
            refreshOrdersLogUI()
            val msg = if (isExtraOrderEnabled) {
                tr("✅ تم تفعيل طلب إضافي (عدد الطلبات الآن: 3)", "✅ Extra Order enabled (Orders count is now: 3)")
            } else {
                tr("⚪ تم إغلاق طلب إضافي (العدد الافتراضي للطلبات: 2)", "⚪ Extra Order disabled (Default orders count: 2)")
            }
            Toast.makeText(_act, msg, Toast.LENGTH_SHORT).show()
        }
    }
    updateExtraOrderButtonUI()
    layout.addView(btnExtraOrder)

    card.addView(layout)
    return card
}

internal fun MainActivity.createPollingCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }

    val title = TextView(this).apply {
        text = tr("🌐 السحب النشط للطلبات من السيرفر في الخلفية", "🌐 Active Background Server Polling")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 6)
    }
    layout.addView(title)

    val desc = TextView(this).apply {
        text = tr(
            "يفحص السيرفر بشكل متكرر لالتقاط الطلبات المتاحة فوراً قبل وصولها لبقية السائقين.",
            "Repeatedly checks the backend server to capture available orders immediately."
        )
        textSize = 12f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 12)
    }
    layout.addView(desc)

    chkActivePolling = CheckBox(this).apply {
        text = tr("تفعيل السحب النشط من السيرفر", "Enable Active Server Polling")
        isChecked = SettingsStore.isActivePolling(_act)
        textSize = 14f
    }
    layout.addView(chkActivePolling)

    layout.addView(createLabel(tr("الفاصل الزمني للفحص بالثواني (مثال 0.8):", "Polling Interval in Seconds (e.g. 0.8):")))
    edtPollInterval = createInput(SettingsStore.getPollInterval(this).toString())
    layout.addView(edtPollInterval)

    layout.addView(createLabel(tr("عدد محاولات القبول المتوازية الفورية:", "Parallel Instant Acceptance Attempts:")))
    edtParallelRequests = createInput(SettingsStore.getParallelRequests(this).toString())
    layout.addView(edtParallelRequests)

    card.addView(layout)
    return card
}
