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

internal fun MainActivity.buildLogsTabView(): ScrollView {
    val _act = this
    val scroll = ScrollView(this).apply {
        setBackgroundColor(Color.parseColor("#F4F6F9"))
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 60)
    }

    val logCard = createStyledCard()
    val logLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }

    val title = TextView(this).apply {
        text = tr("📋 نافذة السجل التشخيصي ورصد الأعطال", "📋 Live Diagnostic & Crash Logs")
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 6)
    }
    logLayout.addView(title)

    tvDiagLogSummary = TextView(this).apply {
        text = tr(
            "جاهز لالتقاط جميع الأحداث والأخطاء فور فتح تطبيق ساند...",
            "Ready to capture all events and errors as soon as the target app opens..."
        )
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#059669"))
        setPadding(0, 0, 0, 12)
    }
    logLayout.addView(tvDiagLogSummary)

    val btnRow1 = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, 10)
    }

    val btnFilterToggle = Button(this).apply {
        text = tr("🔎 كل السجلات (اضغط للفلترة)", "🔎 All Logs (Tap to Filter)")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f).apply {
            setMargins(0, 0, 8, 0)
        }
        setBackgroundColor(Color.parseColor("#4F46E5"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            logFilterMode = (logFilterMode + 1) % 3
            filterErrorsOnly = (logFilterMode == 2)
            text = when (logFilterMode) {
                1 -> tr("🎯 صيد وقبول الطلبات فقط", "🎯 Order Catch & Accept Only")
                2 -> tr("🚨 الأخطاء والتنبيهات فقط", "🚨 Errors & Warnings Only")
                else -> tr("🔎 عرض كل السجلات", "🔎 Show All Logs")
            }
            refreshDiagLogsUI(force = true)
        }
    }
    btnRow1.addView(btnFilterToggle)

    val btnCopyLogs = Button(this).apply {
        text = tr("📋 نسخ السجل", "📋 Copy Logs")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 0, 4, 0)
        }
        setBackgroundColor(Color.parseColor("#059669"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            val fullLogs = SettingsStore.getDiagLogs(_act)
            val copyPayload = if (fullLogs.isEmpty()) {
                tr("لا توجد سجلات بعد", "No logs yet")
            } else if (logFilterMode != 0) {
                tvDiagLogConsole.text.toString()
            } else {
                val allLines = fullLogs.lines()
                val priorityTags = listOf(
                    "[AutoDeliver]", "[HoldAccept]", "[OrderCatch]", "[OrderDecision]", "[FCM-RAW]",
                    "[No20MinGuard]", "[DirectApi]", "[HTTP-TRACE]", "[429-DIAG]", "[OkHttp-Hook]",
                    "[AppOkHttp]", "[UiAcceptDiag]", "[CipherHook]", "[TokenDiag]", "[LocationEngine]",
                    "[MapCustomerPin]", "[NavLog]", "[ContactFetch]", "[EdgeRoute]", "[BlockedActivity]",
                    "[CRASH-GUARD]", "[CRASH]", "[ERR]", "[WARN]"
                )
                val priorityLines = allLines.filter { ln -> priorityTags.any { ln.contains(it) } }
                val pSlice = priorityLines.takeLast(450)
                val tailLines = allLines.takeLast(350)
                val sb = StringBuilder()
                sb.append("=== ⚙️ EXPANDED DIAGNOSTIC LOG ===\n")
                sb.append("TotalStoredLines=").append(allLines.size)
                    .append(" | PriorityEvents=").append(priorityLines.size)
                    .append(" | SDK=").append(android.os.Build.VERSION.SDK_INT).append("\n\n")
                sb.append("=== 🎯 PRIORITY EVENTS (Last ").append(pSlice.size).append(" of ").append(priorityLines.size).append(") ===\n")
                for (pl in pSlice) {
                    sb.append(pl).append("\n")
                }
                sb.append("\n=== 📋 RECENT FULL LOGS (Last ").append(tailLines.size).append(" of ").append(allLines.size).append(") ===\n")
                for (tl in tailLines) {
                    sb.append(tl).append("\n")
                }
                val combined = sb.toString()
                if (combined.length > 180000) combined.substring(0, 88000) + "\n...\n" + combined.takeLast(90000) else combined
            }
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clip.setPrimaryClip(
                ClipData.newPlainText(
                    tr("سجل التشخيص", "Diagnostic Logs"),
                    copyPayload
                )
            )
            Toast.makeText(
                _act,
                tr("✅ تم نسخ السجل التشخيصي بالكامل إلى الحافظة", "✅ Diagnostic logs copied to clipboard"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    btnRow1.addView(btnCopyLogs)

    val btnClearLogs = Button(this).apply {
        text = tr("🗑️ مسح", "🗑️ Clear")
        textSize = 11.5f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f).apply {
            setMargins(8, 0, 0, 0)
        }
        setBackgroundColor(Color.parseColor("#DC2626"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            SettingsStore.clearDiagLogs(_act)
            try {
                sendBroadcast(Intent("dev.saned.assistant.ACTION_CLEAR_REMOTE_LOGS").apply {
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                })
            } catch (_: Throwable) {}
            refreshDiagLogsUI()
            Toast.makeText(
                _act,
                tr("تم مسح السجل", "Logs cleared"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    btnRow1.addView(btnClearLogs)
    logLayout.addView(btnRow1)

    val hScroll = HorizontalScrollView(this).apply {
        background = roundedBg("#0F172A", 14f, "#334155", 2)
        setPadding(20, 20, 20, 20)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    tvDiagLogConsole = TextView(this).apply {
        text = tr(
            "لا توجد سجلات بعد.\nافتح تطبيق ساند الآن وسيظهر هنا كل حدث يتم تفعيله مع تفاصيل الطلبات والأخطاء بالكامل.",
            "No logs recorded yet.\nOpen the target app now and every active hook, version detail, and stacktrace will appear here."
        )
        textSize = 11.5f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#E2E8F0"))
        setTextIsSelectable(true)
        setLineSpacing(6f, 1.0f)
    }
    hScroll.addView(tvDiagLogConsole)
    logLayout.addView(hScroll)
    logCard.addView(logLayout)
    container.addView(logCard)

    // Card 2: Per-Hook Group Isolation Toggles (Pure Arabic / Pure English)
    val isoCard = createStyledCard()
    val isoLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(24, 24, 24, 24)
    }

    val isoTitle = TextView(this).apply {
        text = tr("🛠️ التحكم في وحدات النظام فردياً", "🛠️ Individual Module Isolation")
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 4)
    }
    isoLayout.addView(isoTitle)

    val isoSub = TextView(this).apply {
        text = tr(
            "يمكنك إيقاف أو تشغيل أي وحدة نظام على حدة ثم إعادة فتح التطبيق لتجربة كل ميزة بشكل مستقل:",
            "You can enable or disable any module individually and restart the target app to test each feature independently:"
        )
        textSize = 12f
        setTextColor(Color.parseColor("#64748B"))
        setPadding(0, 0, 0, 12)
    }
    isoLayout.addView(isoSub)

    chkHookEarlyCloaker = CheckBox(this).apply {
        text = tr("1. حماية المكتبات الأصلية المبكرة", "1. Early Native Library Cloaker")
        isChecked = SettingsStore.isHookEarlyCloaker(_act)
    }
    isoLayout.addView(chkHookEarlyCloaker)

    chkHookSecCloaker = CheckBox(this).apply {
        text = tr("2. إخفاء الروت وأدوات الفحص الأمني", "2. Root & Security Detection Cloaker")
        isChecked = SettingsStore.isHookSecCloaker(_act)
    }
    isoLayout.addView(chkHookSecCloaker)

    chkHookLocation = CheckBox(this).apply {
        text = tr("3. وحدة توجيه وتوصيل الطلبات", "3. Order Delivery Navigation Module")
        isChecked = SettingsStore.isHookLocation(_act)
    }
    isoLayout.addView(chkHookLocation)

    chkHookDeviceSpoofer = CheckBox(this).apply {
        text = tr("4. وحدة معرف الجهاز", "4. Device Identifier Module")
        isChecked = SettingsStore.isHookDeviceSpoofer(_act)
    }
    isoLayout.addView(chkHookDeviceSpoofer)

    chkHookOrders = CheckBox(this).apply {
        text = tr("5. اعتراض وقبول الطلبات الفوري", "5. Instant Order Interceptor Module")
        isChecked = SettingsStore.isHookOrders(_act)
    }
    isoLayout.addView(chkHookOrders)

    chkHookBootstrapLoop = CheckBox(this).apply {
        text = tr("6. فحص السيرفر وقاعدة البيانات في الخلفية", "6. Background Database & Server Polling Module")
        isChecked = SettingsStore.isHookBootstrapLoop(_act)
    }
    isoLayout.addView(chkHookBootstrapLoop)

    val btnSaveIso = Button(this).apply {
        text = tr("💾 حفظ إعدادات الوحدات وتطبيقها", "💾 Save & Apply Module Settings")
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setBackgroundColor(Color.parseColor("#059669"))
        setTextColor(Color.WHITE)
        setOnClickListener {
            saveAllSettings()
            Toast.makeText(
                _act,
                tr("✅ تم حفظ إعدادات الوحدات بنجاح", "✅ Module settings saved and applied"),
                Toast.LENGTH_LONG
            ).show()
        }
    }
    isoLayout.addView(btnSaveIso)

    isoCard.addView(isoLayout)
    container.addView(isoCard)

    scroll.addView(container)
    return scroll
}

internal fun MainActivity.refreshDiagLogsUI(force: Boolean = false) {
    if (!isInit { tvDiagLogConsole }) return
    if (!force && currentTab != 2) return
    val filterSnap = logFilterMode
    uiBgExecutor.execute {
        val rawLogs = SettingsStore.getDiagLogs(this)
        val logSig = "${rawLogs.hashCode()}:${rawLogs.length}:$filterSnap:$isAr"
        if (!force && logSig == lastRenderedLogsSignature) return@execute
        if (rawLogs.isBlank()) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                lastRenderedLogsSignature = logSig
                tvDiagLogSummary.text = tr(
                    "🟢 جاهز لالتقاط سجل صيد وقبول الطلبات — افتح تطبيق ساند الآن",
                    "🟢 Ready to capture order catching & acceptance logs — Open Saned now"
                )
                tvDiagLogSummary.setTextColor(Color.parseColor("#059669"))
                tvDiagLogConsole.text = tr(
                    "لا توجد سجلات بعد.\nافتح تطبيق ساند الآن وسيظهر هنا فوراً كيف يتم صيد الطلبات (FCM / شاشة الطلب / السيرفر) وكيف يعمل نظام القبول خطوة بخطوة.",
                    "No logs recorded yet.\nOpen the target app now and every order catch, decision gate, and API response will appear here."
                )
                tvDiagLogConsole.setTextColor(Color.parseColor("#94A3B8"))
            }
            return@execute
        }

    val lines = rawLogs.lines()
    val crashCount = lines.count { it.contains("[CRASH]") }
    val errCount = lines.count { it.contains("[ERR]") }
    val warnCount = lines.count { it.contains("[WARN]") }
    val orderEventCount = lines.count {
        it.contains("[OrderCatch]") || it.contains("[OrderDecision]") || it.contains("[DirectApi]") || it.contains("[HTTP-TRACE]") || it.contains("[429-DIAG]") || it.contains("[OkHttp-Hook]") || it.contains("[AppOkHttp]") || it.contains("[UiAcceptDiag]") || it.contains("[FCM]") || it.contains("[IncomingDispatchActivity]")
    }

    val summaryText = if (crashCount > 0 || errCount > 0) {
        tr(
            "📊 أحداث الطلبات: $orderEventCount | ⚠️ تنبيهات: $warnCount | 🚨 أخطاء: ${errCount + crashCount} (إجمالي ${lines.size} سطر)",
            "📊 Order events: $orderEventCount | ⚠️ Warnings: $warnCount | 🚨 Errors: ${errCount + crashCount} (Total ${lines.size} lines)"
        )
    } else {
        tr(
            "✅ السجل نشط (أحداث الطلبات: $orderEventCount | تنبيهات: $warnCount | إجمالي ${lines.size} سطر)",
            "✅ Logger active (Order events: $orderEventCount | Warnings: $warnCount | Total ${lines.size} lines)"
        )
    }
    val summaryColor = if (crashCount > 0 || errCount > 0) Color.parseColor("#DC2626") else Color.parseColor("#059669")

    val displayText = when (logFilterMode) {
        1 -> {
            val filtered = mutableListOf<String>()
            var includeContinuation = false
            for (line in lines) {
                if (line.startsWith("[")) {
                    includeContinuation = line.contains("[OrderCatch]") ||
                        line.contains("[OrderDecision]") ||
                        line.contains("[DirectApi]") ||
                        line.contains("[HTTP-TRACE]") ||
                        line.contains("[429-DIAG]") ||
                        line.contains("[OkHttp-Hook]") ||
                        line.contains("[AppOkHttp]") ||
                        line.contains("[UiAcceptDiag]") ||
                        line.contains("[FCM]") ||
                        line.contains("[IncomingDispatchActivity]") ||
                        line.contains("[NavLog]") ||
                        line.contains("[CipherHook]") ||
                        line.contains("[LocationEngine]") ||
                        line.contains("[EdgeRoute]") ||
                        line.contains("[EncryptedPrefs]") ||
                        line.contains("[ContactFetch]")
                }
                if (includeContinuation) filtered.add(line)
            }
            if (filtered.isEmpty()) {
                tr("لا توجد أحداث صيد أو قبول طلبات مسجلة بعد — انتظر وصول طلب في ساند أو اضغط (محاكاة طلب)", "No order catching or acceptance events recorded yet.")
            } else {
                filtered.joinToString("\n")
            }
        }
        2 -> {
            val filtered = mutableListOf<String>()
            var includeContinuation = false
            for (line in lines) {
                if (line.startsWith("[")) {
                    includeContinuation = line.contains("[CRASH]") || line.contains("[ERR]") || line.contains("[WARN]") || line.contains("[429-DIAG]") || line.contains("HTTP 429") || line.contains("[HTTP-TRACE]")
                }
                if (includeContinuation) filtered.add(line)
            }
            if (filtered.isEmpty()) {
                tr("لا توجد أخطاء أو تنبيهات في السجل الحالي ✅", "No errors or warnings in current log ✅")
            } else {
                filtered.joinToString("\n")
            }
        }
        else -> rawLogs
    }

    runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        lastRenderedLogsSignature = logSig
        tvDiagLogSummary.text = summaryText
        tvDiagLogSummary.setTextColor(summaryColor)
        tvDiagLogConsole.text = displayText
        tvDiagLogConsole.setTextColor(
            if (crashCount > 0) Color.parseColor("#FCA5A5") else Color.parseColor("#38BDF8")
        )
    }
    }
}
