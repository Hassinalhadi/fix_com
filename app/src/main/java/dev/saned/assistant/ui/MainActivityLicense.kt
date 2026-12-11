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

internal fun MainActivity.startLicenseExpiryCountdownLoop() {
    if (isLicenseCountdownRunning) return
    isLicenseCountdownRunning = true
    mainHandler.post(licenseCountdownRunnable)
}

internal fun MainActivity.buildTopLicenseExpiryBanner(): LinearLayout {
    val banner = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg("#0F172A", 0f, "#1E293B", 2)
        setPadding(28, 16, 28, 16)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener {
            val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
            val expMs = mainPrefs.getLong("jdrv_lic_expiry_ms", 0L)
            val remMs = if (expMs > 0L) expMs - nowAntiRollbackMs() else Long.MAX_VALUE
            if (expMs > 0L && remMs in 1L..86_400_000L) {
                openWhatsAppBuyKey()
            } else {
                switchTab(1) // Open Settings tab where License card is located
            }
        }
    }

    tvTopLicenseExpiryDate = TextView(this).apply {
        text = "📅 Expires: --"
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#E2E8F0"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    banner.addView(tvTopLicenseExpiryDate)

    tvTopLicenseCountdown = TextView(this).apply {
        text = "⏳ Remaining: --"
        textSize = 12f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#34D399"))
    }
    banner.addView(tvTopLicenseCountdown)

    return banner
}

internal fun MainActivity.updateLiveLicenseExpiryCountdownUI() {
    val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
    val isActive = mainPrefs.getBoolean("jdrv_lic_active", false)
    val expiryMs = mainPrefs.getLong("jdrv_lic_expiry_ms", 0L)
    if (!isActive) {
        if (isInit { licenseTopBanner }) {
            licenseTopBanner.visibility = View.GONE
        }
        if (currentTab == 1 && isInit { tvCardLicenseExpiryBox }) {
            tvCardLicenseExpiryBox.text = "📅 Expiry Date: Not Activated\n⏳ Remaining: 00d 00h 00m 00s"
            tvCardLicenseExpiryBox.setTextColor(Color.parseColor("#DC2626"))
        }
        return
    }

    if (isInit { licenseTopBanner }) {
        licenseTopBanner.visibility = View.VISIBLE
    }

    if (expiryMs == 0L) {
        if (isInit { licenseTopBanner } && lastBannerOneDayState != false) {
            lastBannerOneDayState = false
            licenseTopBanner.background = roundedBg("#064E3B", 0f, "#10B981", 2)
        }
        if (isInit { tvTopLicenseExpiryDate }) {
            tvTopLicenseExpiryDate.text = "📅 Expiry Date: Lifetime ♾️"
            tvTopLicenseExpiryDate.setTextColor(Color.WHITE)
        }
        if (isInit { tvTopLicenseCountdown }) {
            tvTopLicenseCountdown.text = "⏳ Never Expires"
            tvTopLicenseCountdown.setTextColor(Color.parseColor("#6EE7B7"))
        }
        if (isInit { tvCardLicenseExpiryBox }) {
            tvCardLicenseExpiryBox.text = "📅 Expiry Date: Lifetime ♾️ (Never Expires)\n⏳ Remaining Time: Unlimited"
            tvCardLicenseExpiryBox.setTextColor(Color.parseColor("#047857"))
        }
        return
    }

    val nowMs = nowAntiRollbackMs()
    val remMs = expiryMs - nowMs
    if (remMs <= 0L) {
        enforceLicenseGateUI()
        return
    }

    val expDateStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(expiryMs))
    val totalSecs = remMs / 1000L
    val days = totalSecs / 86400L
    val hours = (totalSecs % 86400L) / 3600L
    val mins = (totalSecs % 3600L) / 60L
    val secs = totalSecs % 60L
    val countdownStr = String.format(Locale.US, "%02dd %02dh %02dm %02ds", days, hours, mins, secs)

    val isOneDayOrLess = remMs <= 86_400_000L

    if (isInit { licenseTopBanner } && lastBannerOneDayState != isOneDayOrLess) {
        lastBannerOneDayState = isOneDayOrLess
        licenseTopBanner.background = if (isOneDayOrLess) {
            roundedBg("#7F1D1D", 0f, "#EF4444", 2)
        } else {
            roundedBg("#0F172A", 0f, "#1E293B", 2)
        }
    }
    if (isInit { tvTopLicenseExpiryDate }) {
        tvTopLicenseExpiryDate.text = if (isOneDayOrLess) {
            "⚠️ ONLY 1 DAY LEFT! (Exp: $expDateStr)"
        } else {
            "📅 Expires: $expDateStr"
        }
        tvTopLicenseExpiryDate.setTextColor(if (isOneDayOrLess) Color.parseColor("#FCA5A5") else Color.parseColor("#E2E8F0"))
    }
    if (isInit { tvTopLicenseCountdown }) {
        tvTopLicenseCountdown.text = "⏳ $countdownStr"
        tvTopLicenseCountdown.setTextColor(if (isOneDayOrLess) Color.parseColor("#FDE047") else Color.parseColor("#34D399"))
    }
    if (isInit { tvCardLicenseExpiryBox }) {
        tvCardLicenseExpiryBox.text = if (isOneDayOrLess) {
            "⚠️ WARNING: ONLY 1 DAY REMAINING!\n📅 Expiry Date: $expDateStr\n⏳ Live Countdown: $countdownStr"
        } else {
            "📅 Expiry Date: $expDateStr\n⏳ Live Countdown: $countdownStr"
        }
        tvCardLicenseExpiryBox.setTextColor(if (isOneDayOrLess) Color.parseColor("#DC2626") else Color.parseColor("#0F172A"))
    }

    if (isOneDayOrLess) {
        triggerOneDayExpiryWarningIfNeeded(expiryMs, remMs, expDateStr)
    }
}

internal fun MainActivity.triggerOneDayExpiryWarningIfNeeded(expiryMs: Long, remMs: Long, expDateStr: String) {
    val rankPrefs = getOrderRankPrefs()
    val warnPrefKey = "jdrv_warned_24h_notified_$expiryMs"
    if (!rankPrefs.getBoolean(warnPrefKey, false)) {
        rankPrefs.edit().putBoolean(warnPrefKey, true).apply()
        NotificationHelper.showLicenseExpiryWarningNotification(this, expiryMs, remMs)
        val totalMins = (remMs / 60_000L).coerceAtLeast(1L)
        val hrs = totalMins / 60L
        val mns = totalMins % 60L
        try {
            AlertDialog.Builder(this)
                .setTitle("⚠️ License Expiring Soon (1 Day Left!)")
                .setMessage(
                    "Only 1 day (${hrs}h ${mns}m) remains before your J-Driver license key expires on $expDateStr.\n\n" +
                    "تنبيه: متبقي يوم واحد فقط (${hrs} ساعة و ${mns} دقيقة) على انتهاء صلاحية مفتاح التفعيل الخاص بك!\n" +
                    "يرجى تجديد المفتاح لضمان استمرار عمل التطبيق دون توقف."
                )
                .setPositiveButton("💬 Renew on WhatsApp") { dlg, _ ->
                    dlg.dismiss()
                    openWhatsAppBuyKey()
                }
                .setNegativeButton("OK") { dlg, _ ->
                    dlg.dismiss()
                }
                .show()
        } catch (_: Throwable) {}
    }
}

internal fun MainActivity.reconstructMasterKey(): ByteArray {
    return dev.saned.assistant.SecurityBridge.deriveMasterKey(this)
}

internal fun MainActivity.getHardwareDeviceId(): String {
    if (cachedRuntimeHwId.isNotEmpty()) return cachedRuntimeHwId
    val androidId = try {
        android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
    } catch (_: Throwable) { "" }
    val hwRaw = buildString {
        append(androidId).append('|')
        append(Build.BOARD).append('|')
        append(Build.BRAND).append('|')
        append(Build.DEVICE).append('|')
        append(Build.HARDWARE).append('|')
        append(Build.MANUFACTURER).append('|')
        append(Build.MODEL).append('|')
        append(Build.PRODUCT)
    }
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(hwRaw.toByteArray(Charsets.UTF_8))
    val chars = CharArray(8)
    for (i in 0 until 8) {
        val b = digest[i].toInt() and 0xFF
        chars[i] = LIC_ALPHABET[b % LIC_ALPHABET.length]
    }
    val formatted = "JID-${String(chars, 0, 4)}-${String(chars, 4, 4)}"
    cachedRuntimeHwId = formatted
    getOrderRankPrefs().edit().putString("jdrv_hw_device_id", formatted).apply()
    getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE).edit().putString("jdrv_hw_device_id", formatted).apply()
    return formatted
}

internal fun MainActivity.computeDeviceHashInt(deviceId: String): Int {
    val clean = deviceId.trim().uppercase(Locale.US).replace("-", "").replace(" ", "")
    if (clean.isEmpty() || clean == "*" || clean == "ANY" || clean == "ALL" || clean == "JID00000000") {
        return 0
    }
    val d = java.security.MessageDigest.getInstance("SHA-256")
        .digest(("JDRV_DEV:$clean").toByteArray(Charsets.UTF_8))
    val v = ((d[0].toInt() and 0xFF) shl 24) or
        ((d[1].toInt() and 0xFF) shl 16) or
        ((d[2].toInt() and 0xFF) shl 8) or
        (d[3].toInt() and 0xFF)
    return if (v != 0) v else 1
}

internal fun MainActivity.encodeBase32KeyBytes(data: ByteArray): String {
    var bits = 0
    var value = 0
    val sb = StringBuilder()
    for (b in data) {
        value = (value shl 8) or (b.toInt() and 0xFF)
        bits += 8
        while (bits >= 5) {
            sb.append(LIC_ALPHABET[(value ushr (bits - 5)) and 31])
            bits -= 5
        }
    }
    if (bits > 0) {
        sb.append(LIC_ALPHABET[(value shl (5 - bits)) and 31])
    }
    val raw = sb.toString()
    val groups = mutableListOf<String>()
    var i = 0
    while (i < raw.length) {
        val end = (i + 4).coerceAtMost(raw.length)
        groups.add(raw.substring(i, end))
        i += 4
    }
    return "JDRV-" + groups.joinToString("-")
}

internal fun MainActivity.deriveDeterministicDeviceTrialKey(myDevId: String): Pair<String, String> {
    return dev.saned.assistant.SecurityBridge.generateTrialKeyPair(this, myDevId, computeDeviceHashInt(myDevId))
}

internal fun MainActivity.computeActivationStampHmac(tagHex: String, myDevId: String, firstActMs: Long): String {
    return dev.saned.assistant.SecurityBridge.computeHmacHex(this, "ACT_STAMP|$tagHex|$myDevId|$firstActMs", 32)
}

internal fun MainActivity.getHiddenLedgerFiles(tagHex: String): List<File> {
    val list = mutableListOf<File>()
    try { list.add(File(noBackupFilesDir, ".jdrv_act_$tagHex.dat")) } catch (_: Throwable) {}
    try { list.add(File(filesDir, ".jdrv_act_$tagHex.dat")) } catch (_: Throwable) {}
    try {
        externalCacheDirs?.forEach { dir ->
            if (dir != null) list.add(File(dir, ".jdrv_act_$tagHex.dat"))
        }
    } catch (_: Throwable) {}
    try {
        @Suppress("DEPRECATION")
        externalMediaDirs?.forEach { dir ->
            if (dir != null) list.add(File(dir, ".jdrv_act_$tagHex.dat"))
        }
    } catch (_: Throwable) {}
    return list
}

internal fun MainActivity.parseAndVerifyLedgerLine(line: String, expectedTagHex: String, myDevId: String): Long {
    val parts = line.trim().split("|")
    if (parts.size != 4) return 0L
    val tHex = parts[0]
    val dId = parts[1]
    val ts = parts[2].toLongOrNull() ?: return -1L
    val sig = parts[3]
    if (tHex != expectedTagHex || dId != myDevId || ts <= 0L) return 0L
    val expectedSig = computeActivationStampHmac(expectedTagHex, myDevId, ts)
    return if (sig.equals(expectedSig, ignoreCase = true)) ts else -1L
}

internal fun MainActivity.readVerifiedFirstActivationMs(tagHex: String, myDevId: String): Long {
    return dev.saned.assistant.SecurityBridge.readEarliestVerifiedActivationMs(this, tagHex, myDevId)
}

internal fun MainActivity.saveVerifiedFirstActivationMs(tagHex: String, myDevId: String, firstActMs: Long) {
    dev.saned.assistant.SecurityBridge.saveImmortalActivationMs(this, tagHex, myDevId, firstActMs)
}

internal fun MainActivity.isOneDayTrialAlreadyExpiredOnDevice(): Boolean {
    val myDevId = getHardwareDeviceId()
    val (_, trialTagHex) = deriveDeterministicDeviceTrialKey(myDevId)
    val firstAct = readVerifiedFirstActivationMs(trialTagHex, myDevId)
    if (firstAct == -1L || firstAct == 1700000000001L) return true
    if (firstAct > 0L) {
        if (dev.saned.assistant.SecurityBridge.isTrialReinstalledAfterActivation(this, firstAct)) {
            return true
        }
        val nowMs = nowAntiRollbackMs()
        if (nowMs > firstAct + 1440L * 60_000L) {
            return true
        }
    }
    return false
}

internal fun MainActivity.decodeBase32Key(keyStr: String): ByteArray? {
    var clean = keyStr.trim().uppercase(Locale.US).replace(" ", "")
    if (clean.startsWith("JDRV-")) clean = clean.substring(5)
    clean = clean.replace("-", "")
    if (clean.length != 32) return null
    var bits = 0
    var value = 0
    val out = ByteArray(20)
    var outIdx = 0
    for (i in 0 until clean.length) {
        val idx = LIC_ALPHABET.indexOf(clean[i])
        if (idx < 0) return null
        value = (value shl 5) or idx
        bits += 5
        if (bits >= 8) {
            if (outIdx < 20) {
                out[outIdx++] = ((value ushr (bits - 8)) and 0xFF).toByte()
            }
            bits -= 8
        }
    }
    return if (outIdx == 20) out else null
}

internal fun MainActivity.nowAntiRollbackMs(): Long {
    return dev.saned.assistant.SecurityBridge.trustedNowMs(this)
}

internal fun MainActivity.reconstructOfficialCertSha256(): ByteArray {
    return dev.saned.assistant.SecurityBridge.expectedCertSha256()
}

internal fun MainActivity.verifyOfficialApkSignature(): Boolean {
    try {
        @Suppress("DEPRECATION")
        val pkgInfo = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        val sigs = pkgInfo.signatures
        if (sigs != null && sigs.isNotEmpty() && sigs[0] != null) {
            val actual = java.security.MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray())
            val expected = reconstructOfficialCertSha256()
            return java.security.MessageDigest.isEqual(actual, expected)
        }
    } catch (_: Throwable) {}
    return false
}

internal fun MainActivity.isEnvironmentTampered(): Boolean {
    return try {
        packageName != "dev.jing.sanedhook" || !verifyOfficialApkSignature() || android.os.Debug.isDebuggerConnected()
    } catch (_: Throwable) {
        true
    }
}

internal data class LicenseStatusResult(
    val isValid: Boolean,
    val reasonAr: String,
    val reasonEn: String,
    val expiryMs: Long = 0L,
    val featureMask: Int = 0x0F,
    val keyEpoch: Int = 1
)

internal fun MainActivity.evaluateLicenseKey(rawKey: String, activateIfNew: Boolean): LicenseStatusResult {
    if (isEnvironmentTampered()) {
        return LicenseStatusResult(
            false,
            "⛔ تم اكتشاف محاولة تعديل أو فحص غير مصرح به للتطبيق",
            "⛔ Unauthorized debugging or package tampering detected"
        )
    }
    val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
    val rankPrefs = getOrderRankPrefs()

    // 1. Check Remote Kill-Switch, Anti-DNS/Hosts Shield & Immortal Kill Vault
    if (dev.saned.assistant.SecurityBridge.isHostsOrFirewallTampered(this)) {
        return LicenseStatusResult(
            false,
            "⛔ تم اكتشاف حجب لخوادم التحكم (Hosts / DNS Firewall). يرجى إزالة الحجب لإعادة تفعيل التطبيق.",
            "⛔ Network control server block detected (Hosts / Firewall). Please remove the block to use the app."
        )
    }
    val remoteEnabled = mainPrefs.getBoolean("jdrv_remote_app_enabled_v2", true)
    if (!remoteEnabled) {
        val msgAr = mainPrefs.getString("jdrv_remote_msg_ar_v2", null)
            ?: "⚠️ تم إيقاف التطبيق عن بُعد من قِبل المطور. تواصل عبر واتساب $DEV_WHATSAPP_DISPLAY أو تليجرام $DEV_TELEGRAM_USER_HANDLE"
        val msgEn = mainPrefs.getString("jdrv_remote_msg_en_v2", null)
            ?: "⚠️ App has been remotely disabled by the developer. Please use the buttons below to contact support."
        return LicenseStatusResult(false, msgAr, msgEn)
    }

    val myDevId = getHardwareDeviceId()
    val blockedDevs = mainPrefs.getStringSet("jdrv_remote_blocked_devs_v2", emptySet()) ?: emptySet()
    if (blockedDevs.contains(myDevId) || blockedDevs.contains(myDevId.replace("-", ""))) {
        return LicenseStatusResult(
            false,
            "⛔ تم إيقاف ترخيص هذا الجهاز ($myDevId) من قِبل المطور. تواصل عبر واتساب $DEV_WHATSAPP_DISPLAY",
            "⛔ This device ($myDevId) has been blocked by the developer."
        )
    }

    if (rawKey.isBlank()) {
        return LicenseStatusResult(
            false,
            "🔑 التطبيق محمي بنظام ترخيص رسمي. يرجى إدخال مفتاح التفعيل أو التواصل لشراء مفتاح",
            "🔑 J-Driver requires an active license key. Please enter your license key or contact us to purchase one"
        )
    }

    val cleanKeyNorm = rawKey.replace(Regex("\\s+"), "").uppercase(Locale.US)
    val blockedKeys = mainPrefs.getStringSet("jdrv_remote_blocked_keys_v2", emptySet()) ?: emptySet()
    if (blockedKeys.contains(cleanKeyNorm)) {
        return LicenseStatusResult(
            false,
            "⛔ تم إلغاء هذا المفتاح عن بُعد من قِبل المطور",
            "⛔ This license key has been revoked by the developer"
        )
    }

    val mk = reconstructMasterKey()
    val plain12: ByteArray
    val tag6: ByteArray
    if (cleanKeyNorm.startsWith("JDRV2-")) {
        val verifiedP12 = dev.saned.assistant.SecurityBridge.verifyAsymmetricLicenseKey(cleanKeyNorm)
            ?: return LicenseStatusResult(
                false,
                "❌ مفتاح التفعيل غير صالح أو تم التلاعب بتوقيعه الرقمي",
                "❌ Invalid or forged ECDSA license key signature"
            )
        plain12 = verifiedP12
        tag6 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(cleanKeyNorm.toByteArray(Charsets.UTF_8))
            .copyOfRange(0, 6)
    } else {
        if (!dev.saned.assistant.SecurityBridge.isOneDayTrialKey(this, cleanKeyNorm, myDevId)) {
            return LicenseStatusResult(
                false,
                "❌ يرجى استخدام مفتاح تفعيل رسمي حديث (JDRV2-...)",
                "❌ Please use a valid V2 asymmetric license key (JDRV2-...)"
            )
        }
        val decoded = decodeBase32Key(cleanKeyNorm)
            ?: return LicenseStatusResult(
                false,
                "❌ صيغة مفتاح التفعيل غير صحيحة. تأكد من نسخ المفتاح بالكامل",
                "❌ Invalid license key format. Make sure you copied the full key"
            )
        val enc12 = decoded.copyOfRange(0, 12)
        val nonce2 = decoded.copyOfRange(12, 14)
        tag6 = decoded.copyOfRange(14, 20)

        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(mk, "HmacSHA256"))
        mac.update(enc12)
        mac.update(nonce2)
        val expectedTag = mac.doFinal().copyOfRange(0, 6)
        if (!java.security.MessageDigest.isEqual(tag6, expectedTag)) {
            return LicenseStatusResult(
                false,
                "❌ مفتاح التفعيل غير صالح أو تم التلاعب به",
                "❌ Invalid or forged license key signature"
            )
        }

        val sha = java.security.MessageDigest.getInstance("SHA-256")
        sha.update(mk)
        sha.update(nonce2)
        val stream = sha.digest()
        plain12 = ByteArray(12) { i -> (enc12[i].toInt() xor stream[i].toInt()).toByte() }
    }

    val devHash = ((plain12[0].toInt() and 0xFF) shl 24) or
        ((plain12[1].toInt() and 0xFF) shl 16) or
        ((plain12[2].toInt() and 0xFF) shl 8) or
        (plain12[3].toInt() and 0xFF)
    val expCode = ((plain12[4].toInt() and 0xFF) shl 24) or
        ((plain12[5].toInt() and 0xFF) shl 16) or
        ((plain12[6].toInt() and 0xFF) shl 8) or
        (plain12[7].toInt() and 0xFF)
    val keyEpoch = plain12[8].toInt() and 0xFF
    val featureMask = plain12[9].toInt() and 0xFF
    val magic = ((plain12[10].toInt() and 0xFF) shl 8) or (plain12[11].toInt() and 0xFF)

    if (magic != 0x4A44) {
        return LicenseStatusResult(
            false,
            "❌ مفتاح التفعيل غير متوافق مع هذه النسخة",
            "❌ License key magic header mismatch"
        )
    }

    val myHash = computeDeviceHashInt(myDevId)
    if (devHash != 0 && devHash != myHash) {
        return LicenseStatusResult(
            false,
            "⛔ هذا المفتاح مخصص لجهاز آخر ولا يعمل على جهازك ($myDevId)",
            "⛔ This license key is bound to another device and cannot be used on ($myDevId)"
        )
    }

    if (dev.saned.assistant.SecurityBridge.isImmortalKillLocked(this, myDevId, cleanKeyNorm, keyEpoch)) {
        val msgAr = mainPrefs.getString("jdrv_remote_msg_ar_v2", null)?.takeIf { it.isNotBlank() }
            ?: "⛔ تم إيقاف هذا الجهاز أو الاشتراك عن بُعد من قِبل المطور."
        val msgEn = mainPrefs.getString("jdrv_remote_msg_en_v2", null)?.takeIf { it.isNotBlank() }
            ?: "⛔ This device or license key has been remotely disabled by the developer."
        return LicenseStatusResult(false, msgAr, msgEn)
    }
    val minRemoteEpoch = mainPrefs.getInt("jdrv_remote_min_epoch_v2", 1)
    if (keyEpoch < 200 && keyEpoch < minRemoteEpoch) {
        return LicenseStatusResult(
            false,
            "⚠️ انتهت صلاحية إصدار هذا المفتاح. يرجى التواصل مع المطور للحصول على مفتاح محدّث",
            "⚠️ This key version has been superseded. Please contact the developer for an updated key"
        )
    }

    val tagHex = tag6.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    val actKeyPref = "jdrv_first_act_$tagHex"
    val nowMs = nowAntiRollbackMs()

    if (expCode != -1 && !dev.saned.assistant.SecurityBridge.isAutoTimeEnabled(this)) {
        return LicenseStatusResult(
            false,
            "⛔ يرجى تفعيل (التاريخ والوقت التلقائي) من إعدادات الهاتف لمنع التلاعب بوقت الاشتراك",
            "⛔ Please enable Automatic Date & Time in your phone Settings to use time-limited licenses"
        )
    }
    val expiryMs: Long = when {
        expCode == -1 -> 0L // 0xFFFFFFFF = Lifetime
        (expCode and -0x80000000) != 0 -> {
            val durationMinutes = (expCode and 0x7FFFFFFF).toLong()
            var firstAct = readVerifiedFirstActivationMs(tagHex, myDevId)
            if (firstAct == -1L) {
                return LicenseStatusResult(
                    false,
                    "⛔ تم اكتشاف تلاعب ببيانات وقت التفعيل على هذا الجهاز",
                    "⛔ Activation timestamp tampering detected on this device"
                )
            }
            val (_, trialTagHexCheck) = deriveDeterministicDeviceTrialKey(myDevId)
            val isTrialKey = (tagHex == trialTagHexCheck)
            if (isTrialKey && firstAct > 0L && (firstAct == 1700000000001L || dev.saned.assistant.SecurityBridge.isTrialReinstalledAfterActivation(this, firstAct))) {
                saveVerifiedFirstActivationMs(tagHex, myDevId, 1700000000001L)
                return LicenseStatusResult(
                    false,
                    "⛔ الفترة التجريبية استُخدمت مسبقاً على هذا الجهاز ولا يمكن تفعيلها مجدداً بعد حذف التطبيق وإعادة تثبيته",
                    "⛔ One Day Trial has already been used on this device and cannot be reactivated after reinstalling."
                )
            }
            if (firstAct <= 0L) {
                if (isTrialKey && !activateIfNew) {
                    return LicenseStatusResult(false, "🔑 يرجى تفعيل المفتاح أولاً", "🔑 Please activate the license key first")
                }
                firstAct = nowMs
                if (isTrialKey) {
                    mainPrefs.edit().putBoolean("jdrv_trial_local_session_active", true).commit()
                }
                saveVerifiedFirstActivationMs(tagHex, myDevId, firstAct)
            }
            firstAct + durationMinutes * 60_000L
        }
        else -> {
            (expCode.toLong() and 0xFFFFFFFFL) * 60_000L
        }
    }

    if (expiryMs > 0L && nowMs > expiryMs) {
        return LicenseStatusResult(
            false,
            "⏰ انتهت مدة صلاحية مفتاح التفعيل الخاص بك. تواصل عبر واتساب $DEV_WHATSAPP_DISPLAY لتجديد الاشتراك",
            "⏰ Your license key has expired. Please buy a new key via WhatsApp or Telegram below.",
            expiryMs = expiryMs,
            featureMask = featureMask,
            keyEpoch = keyEpoch
        )
    }

    val formattedKey = if (cleanKeyNorm.startsWith("JDRV2-") || cleanKeyNorm.startsWith("JDRV-")) cleanKeyNorm else "JDRV-$cleanKeyNorm"
    val tokenCanonical = "$formattedKey|$myDevId|$expiryMs|$featureMask|$keyEpoch|19012"
    val tokMac = javax.crypto.Mac.getInstance("HmacSHA256")
    tokMac.init(javax.crypto.spec.SecretKeySpec(mk, "HmacSHA256"))
    val tokenSigHex = tokMac.doFinal(tokenCanonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
        .take(32)

    if (activateIfNew || !mainPrefs.getBoolean("jdrv_lic_active", false) || mainPrefs.getString("jdrv_lic_key", "") != formattedKey || mainPrefs.getString("jdrv_lic_token_sig", "") != tokenSigHex) {
        mainPrefs.edit()
            .putString("jdrv_lic_key", formattedKey)
            .putString("jdrv_hw_device_id", myDevId)
            .putString("jdrv_lic_token_sig", tokenSigHex)
            .putBoolean("jdrv_lic_active", true)
            .putLong("jdrv_lic_expiry_ms", expiryMs)
            .putInt("jdrv_lic_feature_mask", featureMask)
            .putInt("jdrv_lic_epoch", keyEpoch)
            .putInt("jdrv_engine_magic", 0x4A44)
            .commit()
        pushLicenseStateToSaned()
    }

    val remTextAr = if (expiryMs == 0L) {
        if (keyEpoch >= 200) "👑 المفتاح الرئيسي الخاص (Master Key) مفعّل مدى الحياة ♾️" else "🟢 ترخيص مدى الحياة مفعّل بنجاح ♾️"
    } else {
        val remMins = ((expiryMs - nowMs) / 60_000L).coerceAtLeast(1L)
        val days = remMins / 1440L
        val hours = (remMins % 1440L) / 60L
        val mins = remMins % 60L
        if (days > 0) "🟢 الترخيص نشط (متبقي $days يوم و $hours ساعة)"
        else "🟢 الترخيص نشط (متبقي $hours ساعة و $mins دقيقة)"
    }
    val remTextEn = if (expiryMs == 0L) {
        if (keyEpoch >= 200) "👑 Developer Master Key Active (Lifetime) ♾️" else "🟢 Lifetime License Active ♾️"
    } else {
        val remMins = ((expiryMs - nowMs) / 60_000L).coerceAtLeast(1L)
        val days = remMins / 1440L
        val hours = (remMins % 1440L) / 60L
        val mins = remMins % 60L
        if (days > 0) "🟢 License Active (${days}d ${hours}h remaining)"
        else "🟢 License Active (${hours}h ${mins}m remaining)"
    }

    return LicenseStatusResult(
        true,
        remTextAr,
        remTextEn,
        expiryMs = expiryMs,
        featureMask = featureMask,
        keyEpoch = keyEpoch
    )
}

internal fun MainActivity.pushLicenseStateToSaned() {
    lastPushedLicenseElapsedMs = android.os.SystemClock.elapsedRealtime()
    uiBgExecutor.execute {
    try {
        val nowMod = System.currentTimeMillis()
        val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        mainPrefs.edit().putLong("last_settings_mod_ms", nowMod).apply()
        val bDevsSet = mainPrefs.getStringSet("jdrv_remote_blocked_devs_v2", emptySet()) ?: emptySet()
        val bKeysSet = mainPrefs.getStringSet("jdrv_remote_blocked_keys_v2", emptySet()) ?: emptySet()
        val extras = Bundle().apply {
            putLong("last_settings_mod_ms", nowMod)
            putString("jdrv_lic_key", mainPrefs.getString("jdrv_lic_key", "") ?: "")
            putString("jdrv_hw_device_id", getHardwareDeviceId())
            putString("jdrv_trial_ledger_entry", mainPrefs.getString("jdrv_trial_ledger_entry", "") ?: "")
            putString("jdrv_lic_token_sig", mainPrefs.getString("jdrv_lic_token_sig", "") ?: "")
            putBoolean("jdrv_lic_active", mainPrefs.getBoolean("jdrv_lic_active", false))
            putLong("jdrv_lic_expiry_ms", mainPrefs.getLong("jdrv_lic_expiry_ms", 0L))
            putInt("jdrv_lic_feature_mask", mainPrefs.getInt("jdrv_lic_feature_mask", 0x0F))
            putInt("jdrv_lic_epoch", mainPrefs.getInt("jdrv_lic_epoch", 1))
            putInt("jdrv_engine_magic", mainPrefs.getInt("jdrv_engine_magic", 0))
            putBoolean("jdrv_remote_app_enabled_v2", mainPrefs.getBoolean("jdrv_remote_app_enabled_v2", true))
            putBoolean("jdrv_remote_auto_accept_v2", mainPrefs.getBoolean("jdrv_remote_auto_accept_v2", true))
            putBoolean("jdrv_remote_deliver_order_v2", mainPrefs.getBoolean("jdrv_remote_deliver_order_v2", true))
            putBoolean("jdrv_remote_floating_menu_v2", mainPrefs.getBoolean("jdrv_remote_floating_menu_v2", true))
            putBoolean("jdrv_remote_android_id_v2", mainPrefs.getBoolean("jdrv_remote_android_id_v2", true))
            putInt("jdrv_remote_min_epoch_v2", mainPrefs.getInt("jdrv_remote_min_epoch_v2", 1))
            putString("jdrv_remote_blocked_devs_csv_v2", bDevsSet.joinToString(","))
            putString("jdrv_remote_blocked_keys_csv_v2", bKeysSet.joinToString(","))
            putString("jdrv_remote_msg_ar_v2", mainPrefs.getString("jdrv_remote_msg_ar_v2", "") ?: "")
            putString("jdrv_remote_msg_en_v2", mainPrefs.getString("jdrv_remote_msg_en_v2", "") ?: "")
        }
        contentResolver.call(
            Uri.parse("content://dev.jing.sanedhook.XposedService"),
            "updateSettingsFromFloating",
            null,
            extras
        )
        SettingsStore.broadcastSettings(this@pushLicenseStateToSaned)
    } catch (_: Throwable) {}
    }
}

internal fun MainActivity.verifyRemoteControlSignature(json: JSONObject): Boolean {
    val sig = json.optString("sig", "").trim().lowercase(Locale.US)
    if (sig.length != 32) return false
    val appEn = if (json.optBoolean("app_enabled", true)) 1 else 0
    val accEn = if (json.optBoolean("allow_auto_accept", true)) 1 else 0
    val delEn = if (json.optBoolean("allow_deliver_order", true)) 1 else 0
    val fltEn = if (json.optBoolean("allow_floating_menu", true)) 1 else 0
    val aidEn = if (json.optBoolean("allow_android_id", true)) 1 else 0
    val minEp = json.optInt("min_key_epoch", 1)

    val bDevs = mutableListOf<String>()
    val devArr = json.optJSONArray("blocked_devices")
    if (devArr != null) {
        for (i in 0 until devArr.length()) {
            val s = devArr.optString(i, "").trim().uppercase(Locale.US)
            if (s.isNotEmpty()) bDevs.add(s)
        }
    }
    bDevs.sort()

    val bKeys = mutableListOf<String>()
    val keyArr = json.optJSONArray("blocked_keys")
    if (keyArr != null) {
        for (i in 0 until keyArr.length()) {
            val s = keyArr.optString(i, "").trim().uppercase(Locale.US)
            if (s.isNotEmpty()) bKeys.add(s)
        }
    }
    bKeys.sort()

    val canonical = "$appEn|$accEn|$delEn|$fltEn|$aidEn|$minEp|${bDevs.joinToString(",")}|${bKeys.joinToString(",")}"
    val sigEc = json.optString("sig_ec", "").trim()
    if (sigEc.isNotEmpty()) {
        return dev.saned.assistant.SecurityBridge.verifyAsymmetricRemoteSig(canonical, sigEc)
    }
    val mk = reconstructMasterKey()
    val mac = javax.crypto.Mac.getInstance("HmacSHA256")
    mac.init(javax.crypto.spec.SecretKeySpec(mk, "HmacSHA256"))
    val fullHex = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    return fullHex.take(32) == sig
}

internal fun MainActivity.syncRemoteKillSwitchAsync() {
    val _act = this
    uiBgExecutor.execute {
        val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        val customUrl = mainPrefs.getString("jdrv_custom_ctrl_url", "")?.trim() ?: ""
        val urls = mutableListOf<String>()
        if (customUrl.startsWith("http")) urls.add(customUrl)
        urls.addAll(REMOTE_CONTROL_URLS)

        var anyControlServerReached = false
        for (baseUrl in urls) {
            try {
                val sep = if (baseUrl.contains("?")) "&" else "?"
                val url = java.net.URL("${baseUrl}${sep}t=${System.currentTimeMillis()}")
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    requestMethod = "GET"
                    setRequestProperty("Cache-Control", "no-cache")
                }
                val dateHdr = conn.date
                if (dateHdr > 1700000000000L) {
                    dev.saned.assistant.SecurityBridge.recordVerifiedNetworkTime(_act, dateHdr)
                    val rankPrefs = getOrderRankPrefs()
                    val prevHigh = rankPrefs.getLong("jdrv_highest_clock_ms", 0L)
                    if (dateHdr > prevHigh) {
                        rankPrefs.edit().putLong("jdrv_highest_clock_ms", dateHdr).apply()
                    }
                }
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    conn.disconnect()
                    val json = JSONObject(body)
                    if (verifyRemoteControlSignature(json)) {
                        val bDevs = HashSet<String>()
                        val devArr = json.optJSONArray("blocked_devices")
                        if (devArr != null) {
                            for (i in 0 until devArr.length()) {
                                val s = devArr.optString(i, "").trim().uppercase(Locale.US)
                                if (s.isNotEmpty()) bDevs.add(s)
                            }
                        }
                        val bKeys = HashSet<String>()
                        val keyArr = json.optJSONArray("blocked_keys")
                        if (keyArr != null) {
                            for (i in 0 until keyArr.length()) {
                                val s = keyArr.optString(i, "").trim().uppercase(Locale.US)
                                if (s.isNotEmpty()) bKeys.add(s)
                            }
                        }
                        mainPrefs.edit()
                            .putBoolean("jdrv_remote_app_enabled_v2", json.optBoolean("app_enabled", true))
                            .putBoolean("jdrv_remote_auto_accept_v2", json.optBoolean("allow_auto_accept", true))
                            .putBoolean("jdrv_remote_deliver_order_v2", json.optBoolean("allow_deliver_order", true))
                            .putBoolean("jdrv_remote_floating_menu_v2", json.optBoolean("allow_floating_menu", true))
                            .putBoolean("jdrv_remote_android_id_v2", json.optBoolean("allow_android_id", true))
                            .putInt("jdrv_remote_min_epoch_v2", json.optInt("min_key_epoch", 1))
                            .putStringSet("jdrv_remote_blocked_devs_v2", bDevs)
                            .putStringSet("jdrv_remote_blocked_keys_v2", bKeys)
                            .putString("jdrv_remote_blocked_devs_csv_v2", bDevs.joinToString(","))
                            .putString("jdrv_remote_blocked_keys_csv_v2", bKeys.joinToString(","))
                            .putString("jdrv_remote_msg_ar_v2", json.optString("kill_message_ar", ""))
                            .putString("jdrv_remote_msg_en_v2", json.optString("kill_message_en", ""))
                            .commit()
                        anyControlServerReached = true
                        dev.saned.assistant.SecurityBridge.recordRemoteControlSuccess(_act)
                        dev.saned.assistant.SecurityBridge.saveImmortalKillState(
                            _act,
                            json.optBoolean("app_enabled", true),
                            json.optInt("min_key_epoch", 1),
                            bDevs.joinToString(","),
                            bKeys.joinToString(","),
                            json.optString("kill_message_ar", ""),
                            json.optString("kill_message_en", "")
                        )
                        pushLicenseStateToSaned()
                        runOnUiThread { enforceLicenseGateUI() }
                        break
                    } else {
                        anyControlServerReached = true
                        dev.saned.assistant.SecurityBridge.recordRemoteControlSignatureTamper(_act)
                        runOnUiThread { enforceLicenseGateUI() }
                        break
                    }
                } else if (conn.responseCode == 404) {
                    anyControlServerReached = true
                    dev.saned.assistant.SecurityBridge.recordRemoteControlSuccess(_act)
                    conn.disconnect()
                } else {
                    conn.disconnect()
                }
            } catch (_: Throwable) {}
        }
        if (!anyControlServerReached) {
            dev.saned.assistant.SecurityBridge.recordRemoteControlAllUnreachable(_act)
            runOnUiThread { enforceLicenseGateUI() }
        }
    }
}

internal fun MainActivity.openWhatsAppBuyKey() {
    val devId = getHardwareDeviceId()
    val msg = "Hi, I need to buy a J-Driver key\nDevice ID: $devId"
    val encodedMsg = Uri.encode(msg)
    try {
        val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$DEV_WHATSAPP_NUMBER&text=$encodedMsg")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(waIntent)
    } catch (_: Throwable) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$DEV_WHATSAPP_NUMBER?text=$encodedMsg")))
        } catch (_: Throwable) {
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }
}

internal fun MainActivity.openTelegramUrl(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    } catch (_: Throwable) {
        Toast.makeText(this, url, Toast.LENGTH_LONG).show()
    }
}

internal fun MainActivity.enforceLicenseGateUI() {
    val mainPrefs = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
    val savedKey = mainPrefs.getString("jdrv_lic_key", "") ?: ""
    val status = evaluateLicenseKey(savedKey, activateIfNew = false)
    val newLicSig = "${status.isValid}|${status.expiryMs}|${status.featureMask}|$savedKey"
    val licChanged = (newLicSig != lastPushedLicenseSig)
    if (!status.isValid) {
        if (licChanged) {
            lastPushedLicenseSig = newLicSig
            mainPrefs.edit()
                .putBoolean("jdrv_lic_active", false)
                .putInt("jdrv_engine_magic", 0)
                .apply()
            pushLicenseStateToSaned()
        }
        if (isInit { licenseGateOverlay }) {
            isManualKeyChangeOpen = false
            licenseGateOverlay.visibility = View.VISIBLE
            licenseGateOverlay.bringToFront()
            btnCloseLicenseOverlay?.visibility = View.GONE
            tvLicenseGateStatus.text = status.reasonEn
        }
    } else {
        if (licChanged) {
            lastPushedLicenseSig = newLicSig
            mainPrefs.edit()
                .putBoolean("jdrv_lic_active", true)
                .putLong("jdrv_lic_expiry_ms", status.expiryMs)
                .putInt("jdrv_lic_feature_mask", status.featureMask)
                .putInt("jdrv_engine_magic", 0x4A44)
                .apply()
            pushLicenseStateToSaned()
        }
        if (isInit { licenseGateOverlay }) {
            if (!isManualKeyChangeOpen) {
                licenseGateOverlay.visibility = View.GONE
            }
            btnCloseLicenseOverlay?.visibility = View.VISIBLE
        }
    }
    if (isInit { tvSettingsLicenseSummary }) {
        tvSettingsLicenseSummary.text = if (status.isValid) {
            status.reasonEn
        } else {
            "🔴 Not Activated — ${status.reasonEn}"
        }
        tvSettingsLicenseSummary.setTextColor(
            Color.parseColor(if (status.isValid) "#059669" else "#DC2626")
        )
    }
    updateLiveLicenseExpiryCountdownUI()
}

internal fun MainActivity.buildLicenseLockOverlay(): FrameLayout {
    val _act = this
    val overlay = FrameLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setBackgroundColor(Color.parseColor("#0F172A"))
        isClickable = true
        isFocusable = true
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }

    val scroll = ScrollView(this).apply {
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
    }

    val col = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(40, 72, 40, 72)
    }

    val badgeTv = TextView(this).apply {
        text = "🔐"
        textSize = 38f
        gravity = Gravity.CENTER
        background = roundedBg("#1E293B", 40f, "#3B82F6", 3)
        setPadding(42, 32, 42, 32)
    }
    col.addView(badgeTv)

    val titleTv = TextView(this).apply {
        text = "J-Driver Official License Activation"
        textSize = 21f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(0, 28, 0, 10)
    }
    col.addView(titleTv)

    tvLicenseGateStatus = TextView(this).apply {
        text = "🔑 Protected by cryptographic licensing. Enter your license key or contact the developer to buy a key."
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#FBBF24"))
        gravity = Gravity.CENTER
        background = roundedBg("#1E293B", 18f, "#334155", 2)
        setPadding(32, 24, 32, 24)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 12, 0, 28)
        }
    }
    col.addView(tvLicenseGateStatus)

    // Card 1: Hardware Device ID + License Key Activation
    val actCard = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.VERTICAL
        background = roundedBg("#1E293B", 24f, "#334155", 2)
        setPadding(34, 32, 34, 32)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 28)
        }
    }

    val devIdTitle = TextView(this).apply {
        text = "🆔 Your Device ID (Send to developer to get a key):"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#94A3B8"))
    }
    actCard.addView(devIdTitle)

    val myDeviceId = getHardwareDeviceId()
    val devIdRow = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = roundedBg("#0F172A", 16f, "#475569", 2)
        setPadding(28, 22, 22, 22)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 14, 0, 24)
        }
    }

    val tvDevIdValue = TextView(this).apply {
        text = myDeviceId
        textSize = 17f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#38BDF8"))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    devIdRow.addView(tvDevIdValue)

    val btnCopyDevId = TextView(this).apply {
        text = "📋 Copy"
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        background = roundedBg("#2563EB", 12f)
        setPadding(28, 16, 28, 16)
        setOnClickListener {
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clip.setPrimaryClip(ClipData.newPlainText("J-Driver Device ID", myDeviceId))
            Toast.makeText(
                _act,
                "✅ Device ID copied: $myDeviceId",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    devIdRow.addView(btnCopyDevId)
    actCard.addView(devIdRow)

    val btnCloseOv = TextView(this).apply {
        text = "✕ Close / Keep Current Key"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#E2E8F0"))
        background = roundedBg("#334155", 12f)
        setPadding(20, 16, 20, 16)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 18)
        }
        visibility = View.GONE
        setOnClickListener {
            isManualKeyChangeOpen = false
            if (isInit { licenseGateOverlay }) {
                licenseGateOverlay.visibility = View.GONE
            }
        }
    }
    btnCloseLicenseOverlay = btnCloseOv
    actCard.addView(btnCloseOv)

    val keyLabel = TextView(this).apply {
        text = "🔑 License Key (JDRV2-XXXX-...):"
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#E2E8F0"))
        setPadding(0, 0, 0, 10)
    }
    actCard.addView(keyLabel)

    edtLicenseGateKey = EditText(this).apply {
        hint = "JDRV2-XXXX-XXXX-..."
        setHintTextColor(Color.parseColor("#64748B"))
        setTextColor(Color.WHITE)
        textSize = 14.5f
        typeface = Typeface.MONOSPACE
        background = roundedBg("#0F172A", 16f, "#475569", 2)
        setPadding(28, 28, 28, 28)
        val savedKey = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
            .getString("jdrv_lic_key", "") ?: ""
        if (savedKey.isNotEmpty()) setText(savedKey)
    }
    actCard.addView(edtLicenseGateKey)

    val keyActionsRow = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 20, 0, 0)
        }
    }

    val btnPasteKey = TextView(this).apply {
        text = "📋 Paste Key"
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#334155", 16f)
        setPadding(26, 28, 26, 28)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 14, 0)
        }
        setOnClickListener {
            try {
                val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val pasted = clip.primaryClip?.getItemAt(0)?.coerceToText(_act)?.toString()?.trim() ?: ""
                if (pasted.isNotEmpty()) {
                    edtLicenseGateKey.setText(pasted)
                }
            } catch (_: Throwable) {}
        }
    }
    keyActionsRow.addView(btnPasteKey)

    val btnActivateNow = TextView(this).apply {
        text = "✅ Activate Key & Unlock App"
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#10B981", 16f)
        setPadding(28, 28, 28, 28)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener {
            val inputKey = edtLicenseGateKey.text.toString().replace(Regex("\\s+"), "")
            val res = evaluateLicenseKey(inputKey, activateIfNew = true)
            if (res.isValid) {
                isManualKeyChangeOpen = false
                Toast.makeText(
                    _act,
                    res.reasonEn,
                    Toast.LENGTH_LONG
                ).show()
                enforceLicenseGateUI()
            } else {
                tvLicenseGateStatus.text = res.reasonEn
                Toast.makeText(
                    _act,
                    res.reasonEn,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
    keyActionsRow.addView(btnActivateNow)
    actCard.addView(keyActionsRow)

    val btnOneDayTrial = TextView(this).apply {
        val trialExpired = isOneDayTrialAlreadyExpiredOnDevice()
        text = if (trialExpired) {
            "⛔   One Day Trial (Already Used on This Device)"
        } else {
            "🎁   One Day Trial"
        }
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg(if (trialExpired) "#475569" else "#D97706", 16f)
        setPadding(28, 26, 28, 26)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 16, 0, 0)
        }
        setOnClickListener {
            if (!dev.saned.assistant.SecurityBridge.isAutoTimeEnabled(_act)) {
                val msg = "⛔ Please enable Automatic Date & Time in Android Settings before activating One Day Trial."
                tvLicenseGateStatus.text = msg
                Toast.makeText(_act, msg, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val devId = getHardwareDeviceId()
            val (trialKey, trialTagHex) = deriveDeterministicDeviceTrialKey(devId)
            val prevAct = readVerifiedFirstActivationMs(trialTagHex, devId)
            val nowMs = nowAntiRollbackMs()
            if (prevAct != 0L) {
                text = "⛔   One Day Trial (Already Used on This Device)"
                background = roundedBg("#475569", 16f)
                val msg = "⛔ One Day Trial has already been used and expired on this device ($devId). Please buy a license key below."
                tvLicenseGateStatus.text = msg
                Toast.makeText(_act, msg, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            tvLicenseGateStatus.text = "⏳ Verifying live server time & hardware trial eligibility..."
            uiBgExecutor.execute {
                val netNow = dev.saned.assistant.SecurityBridge.fetchLiveNetworkTimeSync(_act)
                val sysNow = System.currentTimeMillis()
                runOnUiThread {
                    if (netNow <= 1700000000000L) {
                        val msg = "⛔ Internet connection is required to verify server time for One Day Trial."
                        tvLicenseGateStatus.text = msg
                        Toast.makeText(_act, msg, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (kotlin.math.abs(sysNow - netNow) > 180_000L) {
                        val msg = "⛔ Phone clock does not match real server time! Enable Automatic Date & Time in Settings."
                        tvLicenseGateStatus.text = msg
                        Toast.makeText(_act, msg, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val verifiedPrev = readVerifiedFirstActivationMs(trialTagHex, devId)
                    if (verifiedPrev != 0L) {
                        text = "⛔   One Day Trial (Already Used on This Device)"
                        background = roundedBg("#475569", 16f)
                        val msg = "⛔ One Day Trial has already been used and expired on this device ($devId)."
                        tvLicenseGateStatus.text = msg
                        Toast.makeText(_act, msg, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    edtLicenseGateKey.setText(trialKey)
                    val res = evaluateLicenseKey(trialKey, activateIfNew = true)
                    if (res.isValid) {
                        Toast.makeText(
                            _act,
                            "🎁 One Day Trial Activated! (${res.reasonEn})",
                            Toast.LENGTH_LONG
                        ).show()
                        enforceLicenseGateUI()
                    } else {
                        tvLicenseGateStatus.text = res.reasonEn
                        Toast.makeText(_act, res.reasonEn, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    actCard.addView(btnOneDayTrial)
    col.addView(actCard)

    // Card 2: Official Developer Contact & Buy Key Links (WhatsApp +966505812141 & Telegram)
    val rightsCard = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.VERTICAL
        background = roundedBg("#1E293B", 24f, "#334155", 2)
        setPadding(34, 32, 34, 32)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    val rightsTitle = TextView(this).apply {
        text = "👑 Buy License Key & Official Updates"
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, 18)
    }
    rightsCard.addView(rightsTitle)

    val btnBuyWhatsApp = TextView(this).apply {
        text = "💬   Buy Key via WhatsApp"
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#16A34A", 18f)
        setPadding(28, 30, 28, 30)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 16)
        }
        setOnClickListener { openWhatsAppBuyKey() }
    }
    rightsCard.addView(btnBuyWhatsApp)

    val btnTgPersonal = TextView(this).apply {
        text = "🛒   Buy Key via Telegram"
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#4F46E5", 18f)
        setPadding(28, 28, 28, 28)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 16)
        }
        setOnClickListener { openTelegramUrl("$DEV_TELEGRAM_USER_URL?text=" + Uri.encode("I need key J-Driver Autoaccpet ${getHardwareDeviceId()}")) }
    }
    rightsCard.addView(btnTgPersonal)

    val btnTgChannel = TextView(this).apply {
        text = "📢   Join Telegram for Update"
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#0284C7", 18f)
        setPadding(28, 28, 28, 28)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { openTelegramUrl(DEV_TELEGRAM_CHANNEL_URL) }
    }
    rightsCard.addView(btnTgChannel)

    col.addView(rightsCard)
    scroll.addView(col)
    overlay.addView(scroll)
    return overlay
}

internal fun MainActivity.createLicenseAndRightsCard(): CardView {
    val _act = this
    val card = createStyledCard()
    val layout = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.VERTICAL
        setPadding(26, 26, 26, 26)
        setBackgroundColor(Color.WHITE)
    }

    val title = TextView(this).apply {
        text = "👑 Official License & Developer Rights (J-Driver)"
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor("#0F172A"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(title)

    val myDevId = getHardwareDeviceId()
    val savedKey = getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        .getString("jdrv_lic_key", "") ?: ""
    val status = evaluateLicenseKey(savedKey, activateIfNew = false)

    tvSettingsLicenseSummary = TextView(this).apply {
        text = status.reasonEn
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.parseColor(if (status.isValid) "#059669" else "#DC2626"))
        setPadding(0, 0, 0, 8)
    }
    layout.addView(tvSettingsLicenseSummary)

    tvCardLicenseExpiryBox = TextView(this).apply {
        text = "📅 Expiry Date: --\n⏳ Live Countdown: --"
        textSize = 13f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#0F172A"))
        background = roundedBg("#ECFDF5", 12f, "#10B981", 2)
        setPadding(22, 18, 22, 18)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 4, 0, 10)
        }
    }
    layout.addView(tvCardLicenseExpiryBox)
    updateLiveLicenseExpiryCountdownUI()

    val devIdLine = TextView(this).apply {
        text = "🆔 Device ID: $myDevId (Tap to copy)"
        textSize = 13f
        typeface = Typeface.MONOSPACE
        setTextColor(Color.parseColor("#1E293B"))
        background = roundedBg("#F1F5F9", 12f, "#CBD5E1", 1)
        setPadding(20, 14, 20, 14)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 4, 0, 14)
        }
        setOnClickListener {
            val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clip.setPrimaryClip(ClipData.newPlainText("Device ID", myDevId))
            Toast.makeText(_act, "✅ Copied $myDevId", Toast.LENGTH_SHORT).show()
        }
    }
    layout.addView(devIdLine)

    val btnBuyWa = TextView(this).apply {
        text = "💬 Buy Key via WhatsApp"
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#16A34A", 14f)
        setPadding(24, 24, 24, 24)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 12)
        }
        setOnClickListener { openWhatsAppBuyKey() }
    }
    layout.addView(btnBuyWa)

    val tgRow = LinearLayout(this).apply {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, 12)
        }
    }

    val btnPersonal = TextView(this).apply {
        text = "🛒 Buy Key via Telegram"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#4F46E5", 14f)
        setPadding(16, 22, 16, 22)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(0, 0, 8, 0)
        }
        setOnClickListener { openTelegramUrl("$DEV_TELEGRAM_USER_URL?text=" + Uri.encode("I need key J-Driver Autoaccpet ${getHardwareDeviceId()}")) }
    }
    tgRow.addView(btnPersonal)

    val btnChannel = TextView(this).apply {
        text = "📢 Join Telegram for Update"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = roundedBg("#0284C7", 14f)
        setPadding(16, 22, 16, 22)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(8, 0, 0, 0)
        }
        setOnClickListener { openTelegramUrl(DEV_TELEGRAM_CHANNEL_URL) }
    }
    tgRow.addView(btnChannel)
    layout.addView(tgRow)

    val btnChangeKey = TextView(this).apply {
        text = "🔑 Enter or Change License Key"
        textSize = 13.5f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor("#1E293B"))
        background = roundedBg("#E2E8F0", 14f)
        setPadding(20, 20, 20, 20)
        setOnClickListener {
            if (isInit { licenseGateOverlay }) {
                isManualKeyChangeOpen = true
                btnCloseLicenseOverlay?.visibility = View.VISIBLE
                if (isInit { edtLicenseGateKey }) {
                    edtLicenseGateKey.setText("")
                    edtLicenseGateKey.requestFocus()
                }
                licenseGateOverlay.visibility = View.VISIBLE
                licenseGateOverlay.bringToFront()
            }
        }
    }
    layout.addView(btnChangeKey)

    card.addView(layout)
    return card
}
