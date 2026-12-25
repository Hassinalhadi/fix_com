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

fun OrderInterceptor.requestSettingsFromAssistant() {
    val app = appContext ?: return
    try {
        val reqIntent = Intent("dev.saned.assistant.REQUEST_SETTINGS").apply {
            component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
        }
        app.sendBroadcast(reqIntent)
    } catch (_: Throwable) {}

    try {
        val gIntent = Intent("dev.saned.assistant.REQUEST_SETTINGS")
        app.sendBroadcast(gIntent)
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.persistLicenseFieldsLocally(ctx: Context?) {
    val targetCtx = ctx ?: appContext ?: currentActivity ?: return
    if (jdrvLicKey.isBlank()) return
    try {
        targetCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE).edit()
            .putString("jdrv_lic_key", jdrvLicKey)
            .putString("jdrv_hw_device_id", jdrvHwDeviceId)
            .putString("jdrv_lic_token_sig", jdrvLicTokenSig)
            .putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)
            .putBoolean("jdrv_lic_active", jdrvLicActive)
            .putLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
            .putInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
            .putInt("jdrv_lic_epoch", jdrvLicEpoch)
            .putInt("jdrv_engine_magic", jdrvEngineMagic)
            .putBoolean("jdrv_remote_app_enabled_v2", jdrvRemoteAppEnabled)
            .putBoolean("jdrv_remote_auto_accept_v2", jdrvRemoteAutoAccept)
            .putBoolean("jdrv_remote_deliver_order_v2", jdrvRemoteDeliverOrder)
            .putBoolean("jdrv_remote_floating_menu_v2", jdrvRemoteFloatingMenu)
            .putBoolean("jdrv_remote_android_id_v2", jdrvRemoteAndroidId)
            .putInt("jdrv_remote_min_epoch_v2", jdrvRemoteMinEpoch)
            .putString("jdrv_remote_blocked_devs_csv_v2", jdrvRemoteBlockedDevsCsv)
            .putString("jdrv_remote_blocked_keys_csv_v2", jdrvRemoteBlockedKeysCsv)
            .putString("jdrv_remote_msg_ar_v2", jdrvRemoteMsgAr)
            .putString("jdrv_remote_msg_en_v2", jdrvRemoteMsgEn)
            .commit()
    } catch (_: Throwable) {}
}

fun OrderInterceptor.applySettingsFromIntent(intent: Intent) {
    val intentMod = intent.getLongExtra("last_settings_mod_ms", System.currentTimeMillis())
    if (intentMod >= lastLocalOverlayModMs) lastLocalOverlayModMs = intentMod
    isMasterRunning = intent.getBooleanExtra("master_running", isMasterRunning)
    isAutoAccept = intent.getBooleanExtra("auto_accept", isAutoAccept)
    isAndroid17Mode = true
    isAutoReject = intent.getBooleanExtra("auto_reject", isAutoReject)
    isDryRun = intent.getBooleanExtra("dry_run", isDryRun)
    isStayInBackground = intent.getBooleanExtra("stay_in_background_v2", isStayInBackground)
    isSilenceAlertTone = intent.getBooleanExtra("silence_alert_tone", isSilenceAlertTone)
    isSanedLiteMode = intent.getBooleanExtra("saned_lite_mode", isSanedLiteMode)
    isFloatingHoldAcceptEnabled = intent.getBooleanExtra("floating_hold_accept_enabled", isFloatingHoldAcceptEnabled)
    applyGlobalAnimatorScaleIfLite()
    isStrictVersionCheck = intent.getBooleanExtra("strict_version_check", isStrictVersionCheck)
    isActivePolling = true
    pollIntervalSec = 0.0f
    parallelRequests = 4
    minOrderPrice = intent.getDoubleExtra("min_price", minOrderPrice)
    maxDistToRestaurant = intent.getDoubleExtra("max_dist_rest", maxDistToRestaurant)
    maxDistCustomer = intent.getDoubleExtra("max_dist_cust", maxDistCustomer)
    intent.getStringExtra("zone_filter_mode")?.let { zoneFilterMode = it.uppercase() }
    zonePickupEnabled = intent.getBooleanExtra("zone_pickup_enabled", zonePickupEnabled)
    zoneDropoffEnabled = intent.getBooleanExtra("zone_dropoff_enabled", zoneDropoffEnabled)
    intent.getStringExtra("zone_pickup_polygons")?.let { if (it != zonePickupPolygonsJson) { zonePickupPolygonsJson = it; zonePickupPolygons = parseZonePolygons(it) } }
    intent.getStringExtra("zone_dropoff_polygons")?.let { if (it != zoneDropoffPolygonsJson) { zoneDropoffPolygonsJson = it; zoneDropoffPolygons = parseZonePolygons(it) } }
    isExtraOrderEnabled = intent.getBooleanExtra("extra_order_enabled", isExtraOrderEnabled)
    maxOrdersLimit = if (isExtraOrderEnabled) 3 else intent.getIntExtra("max_orders_limit", 2).coerceIn(2, 3)
    try {
        val rcvMod = intent.getLongExtra("last_settings_mod_ms", System.currentTimeMillis())
        if (rcvMod > lastLocalOverlayModMs) lastLocalOverlayModMs = rcvMod
        (appContext ?: currentActivity)?.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)?.edit()
            ?.putLong("last_settings_mod_ms", rcvMod)
            ?.putBoolean("extra_order_enabled", isExtraOrderEnabled)
            ?.putInt("max_orders_limit", maxOrdersLimit)
            ?.putString("max_orders_limit_str", maxOrdersLimit.toString())
            ?.commit()
    } catch (_: Throwable) {}
    isSoundEnabled = intent.getBooleanExtra("sound_enabled", isSoundEnabled)
    isShowToasts = false
    isFloatingOverlayEnabled = intent.getBooleanExtra("floating_overlay_enabled", isFloatingOverlayEnabled)
    intent.getStringExtra("app_ui_language")?.let { if (it.isNotBlank()) appUiLanguage = it }
    val incIntentLicActive = intent.getBooleanExtra("jdrv_lic_active", false)
    val keepLocalIntentLic = (!incIntentLicActive && jdrvLicActive && jdrvEngineMagic == 0x4A44 && jdrvLicKey.isNotBlank())
    if (!keepLocalIntentLic) {
        intent.getStringExtra("jdrv_lic_key")?.let { if (it.isNotBlank()) jdrvLicKey = it }
        intent.getStringExtra("jdrv_lic_token_sig")?.let { if (it.isNotBlank()) jdrvLicTokenSig = it }
    }
    intent.getStringExtra("jdrv_hw_device_id")?.let { if (it.isNotBlank()) jdrvHwDeviceId = it }
    intent.getStringExtra("jdrv_trial_ledger_entry")?.let { incoming ->
        if (incoming.isNotBlank()) {
            val existingTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L
            val incomingTs = incoming.split("|").getOrNull(2)?.toLongOrNull() ?: 0L
            if (existingTs <= 0L || (incomingTs in 1L until existingTs)) {
                jdrvTrialLedgerEntry = incoming
            } else if (existingTs > 0L && jdrvTrialLedgerEntry != incoming) {
                respondToPing(intent)
            }
        }
    }
    if (!keepLocalIntentLic) {
        if (intent.hasExtra("jdrv_lic_active")) jdrvLicActive = intent.getBooleanExtra("jdrv_lic_active", jdrvLicActive)
        if (intent.hasExtra("jdrv_lic_expiry_ms")) jdrvLicExpiryMs = intent.getLongExtra("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
        if (intent.hasExtra("jdrv_lic_feature_mask")) jdrvLicFeatureMask = intent.getIntExtra("jdrv_lic_feature_mask", jdrvLicFeatureMask)
        if (intent.hasExtra("jdrv_lic_epoch")) jdrvLicEpoch = intent.getIntExtra("jdrv_lic_epoch", jdrvLicEpoch)
        if (intent.hasExtra("jdrv_engine_magic")) jdrvEngineMagic = intent.getIntExtra("jdrv_engine_magic", jdrvEngineMagic)
    }
    if (intent.hasExtra("jdrv_remote_app_enabled_v2")) jdrvRemoteAppEnabled = intent.getBooleanExtra("jdrv_remote_app_enabled_v2", jdrvRemoteAppEnabled)
    if (intent.hasExtra("jdrv_remote_auto_accept_v2")) jdrvRemoteAutoAccept = intent.getBooleanExtra("jdrv_remote_auto_accept_v2", jdrvRemoteAutoAccept)
    if (intent.hasExtra("jdrv_remote_deliver_order_v2")) jdrvRemoteDeliverOrder = intent.getBooleanExtra("jdrv_remote_deliver_order_v2", jdrvRemoteDeliverOrder)
    if (intent.hasExtra("jdrv_remote_floating_menu_v2")) jdrvRemoteFloatingMenu = intent.getBooleanExtra("jdrv_remote_floating_menu_v2", jdrvRemoteFloatingMenu)
    if (intent.hasExtra("jdrv_remote_android_id_v2")) jdrvRemoteAndroidId = intent.getBooleanExtra("jdrv_remote_android_id_v2", jdrvRemoteAndroidId)
    if (intent.hasExtra("jdrv_remote_min_epoch_v2")) jdrvRemoteMinEpoch = intent.getIntExtra("jdrv_remote_min_epoch_v2", jdrvRemoteMinEpoch)
    intent.getStringExtra("jdrv_remote_blocked_devs_csv_v2")?.let { jdrvRemoteBlockedDevsCsv = it }
    intent.getStringExtra("jdrv_remote_blocked_keys_csv_v2")?.let { jdrvRemoteBlockedKeysCsv = it }
    intent.getStringExtra("jdrv_remote_msg_ar_v2")?.let { if (it.isNotBlank()) jdrvRemoteMsgAr = it }
    intent.getStringExtra("jdrv_remote_msg_en_v2")?.let { if (it.isNotBlank()) jdrvRemoteMsgEn = it }
    persistLicenseFieldsLocally(appContext ?: currentActivity)
    currentActivity?.let { attachFloatingOverlayToActivity(it) }
    LocationEngine.isMasterRunning = isMasterRunning
    val newFakeLoc = intent.getBooleanExtra("fake_location_enabled", LocationEngine.isFakeLocationEnabled)
    LocationEngine.isFakeLocationEnabled = newFakeLoc
    LocationEngine.isFixLocationUnknownEnabled = intent.getBooleanExtra("fix_location_unknown", true)
    val lat = intent.getDoubleExtra("fake_lat", LocationEngine.currentLat)
    val lng = intent.getDoubleExtra("fake_lng", LocationEngine.currentLng)
    val simAct = intent.getBooleanExtra("route_sim_active", false) && newFakeLoc
    val simSpd = intent.getFloatExtra("route_sim_speed_kmh", LocationEngine.simulatedSpeedKmh)
    val simBrg = intent.getFloatExtra("route_sim_bearing", LocationEngine.currentBearing)
    LocationEngine.configureAutonomousRoute(
        intent.getStringExtra("route_waypoints_json"),
        intent.getBooleanExtra("route_loop_once", LocationEngine.bgRouteLoopOnce),
        intent.getBooleanExtra("route_var_speed", LocationEngine.bgRouteVarSpeed),
        intent.getFloatExtra("route_min_spd", LocationEngine.bgRouteMinSpdKmh),
        intent.getFloatExtra("route_max_spd", LocationEngine.bgRouteMaxSpdKmh)
    )
    LocationEngine.updateLiveRouteState(lat, lng, simSpd, simBrg, simAct)
    try {
        (appContext ?: currentActivity)?.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)?.edit()
            ?.putLong("last_settings_mod_ms", intentMod)
            ?.putBoolean("fake_location_enabled", newFakeLoc)
            ?.putBoolean("route_sim_active", simAct)
            ?.putString("fake_lat", lat.toString())
            ?.putString("fake_lng", lng.toString())
            ?.putFloat("route_sim_speed_kmh", simSpd)
            ?.putFloat("route_sim_bearing", simBrg)
            ?.putBoolean("android_17_mode", isAndroid17Mode)
            ?.commit()
    } catch (_: Throwable) {}
    DeviceSpoofer.isMasterRunning = isMasterRunning
    if (intent.hasExtra("spoofed_android_id")) {
        val sId = intent.getStringExtra("spoofed_android_id")?.trim() ?: ""
        DeviceSpoofer.spoofedAndroidId = sId
        DeviceSpoofer.isSpoofAndroidId = sId.isNotEmpty()
    }
}

internal fun OrderInterceptor.loadFallbackConfigFile() {
    try {
        val f = File("/data/local/tmp/saned_config.json")
        if (f.exists()) {
            val json = JSONObject(f.readText())
            isMasterRunning = json.optBoolean("master_running", isMasterRunning)
            isAutoAccept = if (json.optBoolean("auto_accept_default_off_v2", false)) json.optBoolean("auto_accept", false) else false
            isAndroid17Mode = true
            isAutoReject = json.optBoolean("auto_reject", isAutoReject)
            isDryRun = json.optBoolean("dry_run", isDryRun)
            isStayInBackground = json.optBoolean("stay_in_background_v2", isStayInBackground)
            isSilenceAlertTone = json.optBoolean("silence_alert_tone", isSilenceAlertTone)
            isSanedLiteMode = json.optBoolean("saned_lite_mode", isSanedLiteMode)
            isFloatingHoldAcceptEnabled = json.optBoolean("floating_hold_accept_enabled", isFloatingHoldAcceptEnabled)
            applyGlobalAnimatorScaleIfLite()
            isActivePolling = true
            pollIntervalSec = 0.0f
            parallelRequests = 4
            minOrderPrice = json.optDouble("min_price", minOrderPrice)
            maxDistToRestaurant = json.optDouble("max_dist_rest", maxDistToRestaurant)
            maxDistCustomer = json.optDouble("max_dist_cust", maxDistCustomer)
            json.optString("zone_filter_mode", zoneFilterMode).takeIf { it.isNotBlank() }?.let { zoneFilterMode = it.uppercase() }
            zonePickupEnabled = json.optBoolean("zone_pickup_enabled", zonePickupEnabled)
            zoneDropoffEnabled = json.optBoolean("zone_dropoff_enabled", zoneDropoffEnabled)
            if (json.has("zone_pickup_polygons")) { val zp = json.optString("zone_pickup_polygons", "[]"); if (zp != zonePickupPolygonsJson) { zonePickupPolygonsJson = zp; zonePickupPolygons = parseZonePolygons(zp) } }
            if (json.has("zone_dropoff_polygons")) { val zd = json.optString("zone_dropoff_polygons", "[]"); if (zd != zoneDropoffPolygonsJson) { zoneDropoffPolygonsJson = zd; zoneDropoffPolygons = parseZonePolygons(zd) } }
            isExtraOrderEnabled = json.optBoolean("extra_order_enabled", isExtraOrderEnabled)
            maxOrdersLimit = if (isExtraOrderEnabled) 3 else json.optInt("max_orders_limit", 2).coerceIn(2, 3)
            val fbKeepLocalLic = (!json.optBoolean("jdrv_lic_active", false) && jdrvLicActive && jdrvEngineMagic == 0x4A44 && jdrvLicKey.isNotBlank())
            val hd = json.optString("jdrv_hw_device_id", "")
            if (hd.isNotBlank()) jdrvHwDeviceId = hd
            val tl = json.optString("jdrv_trial_ledger_entry", "")
            if (tl.isNotBlank()) { val exTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; val inTs = tl.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; if (exTs <= 0L || (inTs in 1L until exTs)) jdrvTrialLedgerEntry = tl }
            if (!fbKeepLocalLic) {
                val lk = json.optString("jdrv_lic_key", "")
                if (lk.isNotBlank()) jdrvLicKey = lk
                val ts = json.optString("jdrv_lic_token_sig", "")
                if (ts.isNotBlank()) jdrvLicTokenSig = ts
                if (json.has("jdrv_lic_active")) jdrvLicActive = json.optBoolean("jdrv_lic_active", jdrvLicActive)
                if (json.has("jdrv_lic_expiry_ms")) jdrvLicExpiryMs = json.optLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
                if (json.has("jdrv_lic_feature_mask")) jdrvLicFeatureMask = json.optInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
                if (json.has("jdrv_lic_epoch")) jdrvLicEpoch = json.optInt("jdrv_lic_epoch", jdrvLicEpoch)
                if (json.has("jdrv_engine_magic")) jdrvEngineMagic = json.optInt("jdrv_engine_magic", jdrvEngineMagic)
            }
            if (json.has("fake_location_enabled")) {
                LocationEngine.isFakeLocationEnabled = json.optBoolean("fake_location_enabled", LocationEngine.isFakeLocationEnabled)
            }
            if (json.has("route_sim_active") && !LocationEngine.isRouteSteppingRecently()) {
                LocationEngine.isTripSimulationActive = json.optBoolean("route_sim_active", false) && LocationEngine.isFakeLocationEnabled
            }
            val fLat = json.optDouble("fake_lat", LocationEngine.currentLat)
            val fLng = json.optDouble("fake_lng", LocationEngine.currentLng)
            LocationEngine.applySyncedPositionIfAllowed(fLat, fLng)
            LocationEngine.configureAutonomousRoute(
                json.optString("route_waypoints_json", ""),
                json.optBoolean("route_loop_once", LocationEngine.bgRouteLoopOnce),
                json.optBoolean("route_var_speed", LocationEngine.bgRouteVarSpeed),
                json.optDouble("route_min_spd", LocationEngine.bgRouteMinSpdKmh.toDouble()).toFloat(),
                json.optDouble("route_max_spd", LocationEngine.bgRouteMaxSpdKmh.toDouble()).toFloat()
            )
        }
    } catch (_: Throwable) {}
}

fun OrderInterceptor.initRemotePrefs(prefs: SharedPreferences) {
    remotePrefs = prefs
    syncSettings()
    try {
        prefs.registerOnSharedPreferenceChangeListener { _, _ ->
            syncSettings()
        }
    } catch (_: Throwable) {}
}

internal fun OrderInterceptor.readDoubleFromPrefs(p: SharedPreferences, key1: String, key2: String, fallback: Double): Double {
    return try {
        val raw1 = p.all[key1]
        val raw2 = p.all[key2]
        val v = (raw1 ?: raw2)?.toString()?.trim()?.toDoubleOrNull()
        if (v != null && !v.isNaN() && v >= 0.0) v else fallback
    } catch (_: Throwable) { fallback }
}

internal fun OrderInterceptor.readDoubleFromBundle(b: android.os.Bundle, key1: String, key2: String, fallback: Double): Double {
    return try {
        val raw1 = b.get(key1)
        val raw2 = b.get(key2)
        val v = (raw1 ?: raw2)?.toString()?.trim()?.toDoubleOrNull()
        if (v != null && !v.isNaN() && v >= 0.0) v else fallback
    } catch (_: Throwable) { fallback }
}

internal fun OrderInterceptor.applyPrefsSnapshot(p: SharedPreferences) {
    isMasterRunning = p.getBoolean("master_running", p.getBoolean("enabled", isMasterRunning))
    isAutoAccept = if (p.getBoolean("auto_accept_default_off_v2", false)) p.getBoolean("auto_accept", false) else false
    isAndroid17Mode = true
    isAutoReject = p.getBoolean("auto_reject", isAutoReject)
    isSanedLiteMode = p.getBoolean("saned_lite_mode", isSanedLiteMode)
    isFloatingHoldAcceptEnabled = p.getBoolean("floating_hold_accept_enabled", isFloatingHoldAcceptEnabled)
    applyGlobalAnimatorScaleIfLite()
    isDryRun = false
    isStayInBackground = p.getBoolean("stay_in_background_v2", isStayInBackground)
    isSilenceAlertTone = p.getBoolean("silence_alert_tone", isSilenceAlertTone)
    isStrictVersionCheck = false
    licenseToken = p.getString("license_token_v1", licenseToken) ?: licenseToken
    licenseBoundId = p.getString("license_bound_id_v1", licenseBoundId) ?: licenseBoundId
    val snapKeepLocalLic = (!p.getBoolean("jdrv_lic_active", false) && jdrvLicActive && jdrvEngineMagic == 0x4A44 && jdrvLicKey.isNotBlank())
    if (!snapKeepLocalLic) {
        p.getString("jdrv_lic_key", null)?.let { if (it.isNotBlank()) jdrvLicKey = it }
        p.getString("jdrv_lic_token_sig", null)?.let { if (it.isNotBlank()) jdrvLicTokenSig = it }
    }
    p.getString("jdrv_hw_device_id", null)?.let { if (it.isNotBlank()) jdrvHwDeviceId = it }
    p.getString("jdrv_trial_ledger_entry", null)?.let { tl -> if (tl.isNotBlank()) { val exTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; val inTs = tl.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; if (exTs <= 0L || (inTs in 1L until exTs)) jdrvTrialLedgerEntry = tl } }
    if (!snapKeepLocalLic) {
        if (p.contains("jdrv_lic_active")) jdrvLicActive = p.getBoolean("jdrv_lic_active", jdrvLicActive)
        if (p.contains("jdrv_lic_expiry_ms")) jdrvLicExpiryMs = p.getLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
        if (p.contains("jdrv_lic_feature_mask")) jdrvLicFeatureMask = p.getInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
        if (p.contains("jdrv_lic_epoch")) jdrvLicEpoch = p.getInt("jdrv_lic_epoch", jdrvLicEpoch)
        if (p.contains("jdrv_engine_magic")) jdrvEngineMagic = p.getInt("jdrv_engine_magic", jdrvEngineMagic)
    }
    if (p.contains("jdrv_remote_min_epoch_v2")) jdrvRemoteMinEpoch = p.getInt("jdrv_remote_min_epoch_v2", jdrvRemoteMinEpoch)
    if (p.contains("jdrv_remote_blocked_devs_csv_v2")) jdrvRemoteBlockedDevsCsv = p.getString("jdrv_remote_blocked_devs_csv_v2", jdrvRemoteBlockedDevsCsv) ?: jdrvRemoteBlockedDevsCsv
    if (p.contains("jdrv_remote_blocked_keys_csv_v2")) jdrvRemoteBlockedKeysCsv = p.getString("jdrv_remote_blocked_keys_csv_v2", jdrvRemoteBlockedKeysCsv) ?: jdrvRemoteBlockedKeysCsv
    if (p.contains("jdrv_remote_app_enabled_v2")) jdrvRemoteAppEnabled = p.getBoolean("jdrv_remote_app_enabled_v2", jdrvRemoteAppEnabled)
    if (p.contains("jdrv_remote_auto_accept_v2")) jdrvRemoteAutoAccept = p.getBoolean("jdrv_remote_auto_accept_v2", jdrvRemoteAutoAccept)
    if (p.contains("jdrv_remote_deliver_order_v2")) jdrvRemoteDeliverOrder = p.getBoolean("jdrv_remote_deliver_order_v2", jdrvRemoteDeliverOrder)
    if (p.contains("jdrv_remote_floating_menu_v2")) jdrvRemoteFloatingMenu = p.getBoolean("jdrv_remote_floating_menu_v2", jdrvRemoteFloatingMenu)
    if (p.contains("jdrv_remote_android_id_v2")) jdrvRemoteAndroidId = p.getBoolean("jdrv_remote_android_id_v2", jdrvRemoteAndroidId)
    isActivePolling = true
    pollIntervalSec = 0.0f
    parallelRequests = 3
    minOrderPrice = readDoubleFromPrefs(p, "min_price", "min_order_price", minOrderPrice)
    maxDistToRestaurant = readDoubleFromPrefs(p, "max_dist_rest", "max_dist_to_restaurant", maxDistToRestaurant)
    maxDistCustomer = readDoubleFromPrefs(p, "max_dist_cust", "max_dist_restaurant_to_customer", maxDistCustomer)
    p.getString("zone_filter_mode", null)?.takeIf { it.isNotBlank() }?.let { zoneFilterMode = it.uppercase() }
    if (p.contains("zone_pickup_enabled")) zonePickupEnabled = p.getBoolean("zone_pickup_enabled", zonePickupEnabled)
    if (p.contains("zone_dropoff_enabled")) zoneDropoffEnabled = p.getBoolean("zone_dropoff_enabled", zoneDropoffEnabled)
    p.getString("zone_pickup_polygons", null)?.let { if (it != zonePickupPolygonsJson) { zonePickupPolygonsJson = it; zonePickupPolygons = parseZonePolygons(it) } }
    p.getString("zone_dropoff_polygons", null)?.let { if (it != zoneDropoffPolygonsJson) { zoneDropoffPolygonsJson = it; zoneDropoffPolygons = parseZonePolygons(it) } }
    val pMax = p.all["max_orders_limit_str"]?.toString()?.toIntOrNull()
        ?: (p.all["max_orders_limit"] as? Int) ?: 0
    isExtraOrderEnabled = p.getBoolean("extra_order_enabled", pMax >= 3)
    maxOrdersLimit = if (isExtraOrderEnabled || pMax >= 3) 3 else 2
    isSoundEnabled = p.getBoolean("sound_enabled", isSoundEnabled)
    isShowToasts = false
    isFloatingOverlayEnabled = p.getBoolean("floating_overlay_enabled", isFloatingOverlayEnabled)
    p.getString("app_ui_language", null)?.let { if (it.isNotBlank()) appUiLanguage = it }
}

internal fun OrderInterceptor.applyLicenseFromPrefsUnconditionally(p: SharedPreferences) {
    try {
        val pMod = try { p.getLong("last_settings_mod_ms", 0L) } catch (_: Throwable) { 0L }
        val pActive = p.getBoolean("jdrv_lic_active", false)
        if (!pActive && jdrvLicActive && jdrvEngineMagic == 0x4A44 && jdrvLicKey.isNotBlank()) {
            return
        }
        val k = p.getString("jdrv_lic_key", "") ?: ""
        if (k.isNotBlank()) jdrvLicKey = k
        val d = p.getString("jdrv_hw_device_id", "") ?: ""
        if (d.isNotBlank()) jdrvHwDeviceId = d
        val s = p.getString("jdrv_lic_token_sig", "") ?: ""
        if (s.isNotBlank()) jdrvLicTokenSig = s
        val tl = p.getString("jdrv_trial_ledger_entry", "") ?: ""
        if (tl.isNotBlank()) { val exTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; val inTs = tl.split("|").getOrNull(2)?.toLongOrNull() ?: 0L; if (exTs <= 0L || (inTs in 1L until exTs)) jdrvTrialLedgerEntry = tl }
        if (p.contains("jdrv_lic_active")) jdrvLicActive = p.getBoolean("jdrv_lic_active", jdrvLicActive)
        if (p.contains("jdrv_lic_expiry_ms")) jdrvLicExpiryMs = p.getLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
        if (p.contains("jdrv_lic_feature_mask")) jdrvLicFeatureMask = p.getInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
        if (p.contains("jdrv_lic_epoch")) jdrvLicEpoch = p.getInt("jdrv_lic_epoch", jdrvLicEpoch)
        if (p.contains("jdrv_engine_magic")) jdrvEngineMagic = p.getInt("jdrv_engine_magic", jdrvEngineMagic)
    } catch (_: Throwable) {}
}

fun OrderInterceptor.syncSettings(resolver: ContentResolver? = null) {
    // 1. Check remotePrefs FIRST
    remotePrefs?.let { p ->
        applyLicenseFromPrefsUnconditionally(p)
        val pMod = try { p.getLong("last_settings_mod_ms", 0L) } catch (_: Throwable) { 0L }
        if (lastLocalOverlayModMs == 0L || pMod >= lastLocalOverlayModMs) {
            applyPrefsSnapshot(p)
            if (pMod > lastLocalOverlayModMs) lastLocalOverlayModMs = pMod
        }
    }

    // 2. Check local SharedPreferences inside target app (authoritative in Non-Root --embed mode or after overlay edits)
    try {
        val ctx = appContext ?: currentActivity
        if (ctx != null) {
            val localSp = ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
            applyLicenseFromPrefsUnconditionally(localSp)
            val localMod = localSp.getLong("last_settings_mod_ms", 0L)
            if (localMod > 0L && localMod >= lastLocalOverlayModMs) {
                applyPrefsSnapshot(localSp)
                lastLocalOverlayModMs = localMod
                LocationEngine.isMasterRunning = isMasterRunning
                LocationEngine.isFakeLocationEnabled = localSp.getBoolean("fake_location_enabled", LocationEngine.isFakeLocationEnabled)
                LocationEngine.isTripSimulationActive = localSp.getBoolean("route_sim_active", LocationEngine.isTripSimulationActive) && LocationEngine.isFakeLocationEnabled
                val lLat = localSp.getString("fake_lat", null)?.toDoubleOrNull()
                val lLng = localSp.getString("fake_lng", null)?.toDoubleOrNull()
                if (lLat != null && lLng != null) LocationEngine.applySyncedPositionIfAllowed(lLat, lLng)
            }
        }
    } catch (_: Throwable) {}

    // 3. Check XposedProvider ContentProvider (ALWAYS sync license fields unconditionally even if overlay modified filters!)
    val activeResolver = resolver ?: appContext?.contentResolver ?: currentActivity?.contentResolver
    if (activeResolver != null) {
        try {
            val uri = android.net.Uri.parse("content://dev.jing.sanedhook.XposedService")
            val syncExtras = Bundle().apply {
                    val batchLogs = DiagnosticLogger.getRecentLogsBatchText(180)
                    if (batchLogs.isNotEmpty()) putString("diag_logs_batch", batchLogs)
                }
                val bundle = activeResolver.call(uri, "getSettings", null, syncExtras)
            if (bundle != null && !bundle.isEmpty) {
                // Always read license & remote control state from J-Driver ContentProvider regardless of lastLocalOverlayModMs!
                val bModPre = bundle.getLong("last_settings_mod_ms", 0L)
                val bLicActivePre = bundle.getBoolean("jdrv_lic_active", false)
                val keepLocalActiveLic = (!bLicActivePre && jdrvLicActive && jdrvEngineMagic == 0x4A44 && jdrvLicKey.isNotBlank())
                val bKey = bundle.getString("jdrv_lic_key", "") ?: ""
                if (!keepLocalActiveLic && bKey.isNotBlank()) jdrvLicKey = bKey
                val bDev = bundle.getString("jdrv_hw_device_id", "") ?: ""
                if (bDev.isNotBlank()) jdrvHwDeviceId = bDev
                val bSig = bundle.getString("jdrv_lic_token_sig", "") ?: ""
                if (!keepLocalActiveLic && bSig.isNotBlank()) jdrvLicTokenSig = bSig
                val bLedger = bundle.getString("jdrv_trial_ledger_entry", "") ?: ""
                if (bLedger.isNotEmpty()) {
                    val existingTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L
                    val incomingTs = bLedger.split("|").getOrNull(2)?.toLongOrNull() ?: 0L
                    if (existingTs <= 0L || (incomingTs in 1L until existingTs)) {
                        jdrvTrialLedgerEntry = bLedger
                    } else if (existingTs > 0L && jdrvTrialLedgerEntry != bLedger) {
                        try {
                            val ex = android.os.Bundle().apply { putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry) }
                            activeResolver.call(uri, "updateSettingsFromFloating", null, ex)
                        } catch (_: Throwable) {}
                    }
                    try {
                        (appContext ?: currentActivity)?.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                            ?.edit()?.putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)?.apply()
                    } catch (_: Throwable) {}
                } else if (jdrvTrialLedgerEntry.isNotEmpty()) {
                    try {
                        val ex = android.os.Bundle().apply { putString("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry) }
                        activeResolver.call(uri, "updateSettingsFromFloating", null, ex)
                    } catch (_: Throwable) {}
                }
                if (!keepLocalActiveLic) {
                    if (bundle.containsKey("jdrv_lic_active")) jdrvLicActive = bundle.getBoolean("jdrv_lic_active", jdrvLicActive)
                    if (bundle.containsKey("jdrv_lic_expiry_ms")) jdrvLicExpiryMs = bundle.getLong("jdrv_lic_expiry_ms", jdrvLicExpiryMs)
                    if (bundle.containsKey("jdrv_lic_feature_mask")) jdrvLicFeatureMask = bundle.getInt("jdrv_lic_feature_mask", jdrvLicFeatureMask)
                    if (bundle.containsKey("jdrv_lic_epoch")) jdrvLicEpoch = bundle.getInt("jdrv_lic_epoch", jdrvLicEpoch)
                    if (bundle.containsKey("jdrv_engine_magic")) jdrvEngineMagic = bundle.getInt("jdrv_engine_magic", jdrvEngineMagic)
                } else {
                    (appContext ?: currentActivity)?.let { pushQuickSettingsUpdateToProvider(it) }
                }
                if (bundle.containsKey("jdrv_remote_min_epoch_v2")) jdrvRemoteMinEpoch = bundle.getInt("jdrv_remote_min_epoch_v2", jdrvRemoteMinEpoch)
                if (bundle.containsKey("jdrv_remote_blocked_devs_csv_v2")) jdrvRemoteBlockedDevsCsv = bundle.getString("jdrv_remote_blocked_devs_csv_v2", jdrvRemoteBlockedDevsCsv) ?: jdrvRemoteBlockedDevsCsv
                if (bundle.containsKey("jdrv_remote_blocked_keys_csv_v2")) jdrvRemoteBlockedKeysCsv = bundle.getString("jdrv_remote_blocked_keys_csv_v2", jdrvRemoteBlockedKeysCsv) ?: jdrvRemoteBlockedKeysCsv
                if (bundle.containsKey("jdrv_remote_app_enabled_v2")) jdrvRemoteAppEnabled = bundle.getBoolean("jdrv_remote_app_enabled_v2", jdrvRemoteAppEnabled)
                if (bundle.containsKey("jdrv_remote_auto_accept_v2")) jdrvRemoteAutoAccept = bundle.getBoolean("jdrv_remote_auto_accept_v2", jdrvRemoteAutoAccept)
                if (bundle.containsKey("jdrv_remote_deliver_order_v2")) jdrvRemoteDeliverOrder = bundle.getBoolean("jdrv_remote_deliver_order_v2", jdrvRemoteDeliverOrder)
                if (bundle.containsKey("jdrv_remote_floating_menu_v2")) jdrvRemoteFloatingMenu = bundle.getBoolean("jdrv_remote_floating_menu_v2", jdrvRemoteFloatingMenu)
                if (bundle.containsKey("jdrv_remote_android_id_v2")) jdrvRemoteAndroidId = bundle.getBoolean("jdrv_remote_android_id_v2", jdrvRemoteAndroidId)
                if (bundle.containsKey("jdrv_remote_msg_ar_v2")) jdrvRemoteMsgAr = bundle.getString("jdrv_remote_msg_ar_v2", jdrvRemoteMsgAr) ?: jdrvRemoteMsgAr
                if (bundle.containsKey("jdrv_remote_msg_en_v2")) jdrvRemoteMsgEn = bundle.getString("jdrv_remote_msg_en_v2", jdrvRemoteMsgEn) ?: jdrvRemoteMsgEn
                persistLicenseFieldsLocally(appContext ?: currentActivity)
                isAndroid17Mode = true
                if (bundle.containsKey("fake_location_enabled")) {
                    LocationEngine.isMasterRunning = bundle.getBoolean("master_running", bundle.getBoolean("enabled", isMasterRunning))
                    LocationEngine.isFakeLocationEnabled = bundle.getBoolean("fake_location_enabled", LocationEngine.isFakeLocationEnabled)
                    if (!LocationEngine.isRouteSteppingRecently()) {
                        LocationEngine.isTripSimulationActive = bundle.getBoolean("route_sim_active", LocationEngine.isTripSimulationActive) && LocationEngine.isFakeLocationEnabled
                    }
                    val bLat = bundle.getString("fake_lat", null)?.toDoubleOrNull()
                    val bLng = bundle.getString("fake_lng", null)?.toDoubleOrNull()
                    if (bLat != null && bLng != null) LocationEngine.applySyncedPositionIfAllowed(bLat, bLng)
                    LocationEngine.configureAutonomousRoute(
                        bundle.getString("route_waypoints_json", null),
                        bundle.getBoolean("route_loop_once", LocationEngine.bgRouteLoopOnce),
                        bundle.getBoolean("variable_speed_enabled", LocationEngine.bgRouteVarSpeed),
                        bundle.getFloat("route_sim_min_speed_kmh", LocationEngine.bgRouteMinSpdKmh),
                        bundle.getFloat("route_sim_max_speed_kmh", LocationEngine.bgRouteMaxSpdKmh)
                    )
                    try {
                        (appContext ?: currentActivity)?.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)?.edit()
                            ?.putBoolean("fake_location_enabled", LocationEngine.isFakeLocationEnabled)
                            ?.putBoolean("route_sim_active", LocationEngine.isTripSimulationActive)
                            ?.putString("fake_lat", LocationEngine.currentLat.toString())
                            ?.putString("fake_lng", LocationEngine.currentLng.toString())
                            ?.apply()
                    } catch (_: Throwable) {}
                }

                val bMod = bundle.getLong("last_settings_mod_ms", 0L)
                if (lastLocalOverlayModMs == 0L || bMod >= lastLocalOverlayModMs) {
                    if (bMod > lastLocalOverlayModMs) lastLocalOverlayModMs = bMod
                    isMasterRunning = bundle.getBoolean("master_running", bundle.getBoolean("enabled", isMasterRunning))
                    isAutoAccept = if (bundle.getBoolean("auto_accept_default_off_v2", false)) bundle.getBoolean("auto_accept", false) else false
                    isAndroid17Mode = true
                    isAutoReject = bundle.getBoolean("auto_reject", isAutoReject)
                    isDryRun = false
                    isStayInBackground = bundle.getBoolean("stay_in_background_v2", isStayInBackground)
                    isSilenceAlertTone = bundle.getBoolean("silence_alert_tone", isSilenceAlertTone)
                    isStrictVersionCheck = false
                    licenseToken = bundle.getString("license_token_v1", licenseToken) ?: licenseToken
                    licenseBoundId = bundle.getString("license_bound_id_v1", licenseBoundId) ?: licenseBoundId
                    isActivePolling = true
                    pollIntervalSec = 0.0f
                    parallelRequests = 4
                    minOrderPrice = readDoubleFromBundle(bundle, "min_price", "min_order_price", minOrderPrice)
                    maxDistToRestaurant = readDoubleFromBundle(bundle, "max_dist_rest", "max_dist_to_restaurant", maxDistToRestaurant)
                    maxDistCustomer = readDoubleFromBundle(bundle, "max_dist_cust", "max_dist_restaurant_to_customer", maxDistCustomer)
                    bundle.getString("zone_filter_mode")?.takeIf { it.isNotBlank() }?.let { zoneFilterMode = it.uppercase() }
                    if (bundle.containsKey("zone_pickup_enabled")) zonePickupEnabled = bundle.getBoolean("zone_pickup_enabled", zonePickupEnabled)
                    if (bundle.containsKey("zone_dropoff_enabled")) zoneDropoffEnabled = bundle.getBoolean("zone_dropoff_enabled", zoneDropoffEnabled)
                    bundle.getString("zone_pickup_polygons")?.let { if (it != zonePickupPolygonsJson) { zonePickupPolygonsJson = it; zonePickupPolygons = parseZonePolygons(it) } }
                    bundle.getString("zone_dropoff_polygons")?.let { if (it != zoneDropoffPolygonsJson) { zoneDropoffPolygonsJson = it; zoneDropoffPolygons = parseZonePolygons(it) } }
                    val bMax = bundle.get("max_orders_limit_str")?.toString()?.toIntOrNull() ?: bundle.getInt("max_orders_limit", 0)
                    isExtraOrderEnabled = bundle.getBoolean("extra_order_enabled", bMax >= 3)
                    maxOrdersLimit = if (isExtraOrderEnabled || bMax >= 3) 3 else 2
                    isSoundEnabled = bundle.getBoolean("sound_enabled", isSoundEnabled)
                    isShowToasts = false
                    isFloatingOverlayEnabled = bundle.getBoolean("floating_overlay_enabled", isFloatingOverlayEnabled)
                    bundle.getString("app_ui_language", null)?.let { if (it.isNotBlank()) appUiLanguage = it }
                    LocationEngine.applySettingsBundle(bundle)
                    DeviceSpoofer.applySettingsBundle(bundle)
                } else {
                    // Our local overlay settings are newer than XposedProvider -> push them to XposedProvider!
                    (appContext ?: currentActivity)?.let { pushQuickSettingsUpdateToProvider(it) }
                }
                if (cachedAuthToken.isEmpty() && !sanedPrefsConfirmedEmpty) {
                    val savedTok = bundle.getString("cached_jahez_auth_token", "")?.trim() ?: ""
                    if (savedTok.isNotEmpty()) {
                        val info = inspectJwtClaims(savedTok)
                        if (info != null && !info.isExpired && info.isSanedDriverToken) {
                            val norm = "Bearer ${info.rawJwt}"
                            cachedAuthToken = norm
                            cachedHeaders["Authorization"] = norm
                            logTokenDiagOnce("loaded_provider_jwt:${info.rawJwt.length}", "Loaded non-expired Saned JWT from XposedProvider (${info.claimsSummary})")
                        } else if (info != null) {
                            logTokenDiagOnce("skip_provider_jwt:${info.rawJwt.length}", "Skipped provider JWT (${info.claimsSummary})")
                        }
                    }
                }
                if (cachedApiHost.isEmpty()) {
                    val savedHost = bundle.getString("cached_jahez_api_host", "")?.trim() ?: ""
                    if (savedHost.isNotEmpty() && isValidJahezHost(savedHost)) {
                        cachedApiHost = savedHost
                    }
                }
            }
        } catch (_: Throwable) {}
    }
    if (lastLocalOverlayModMs == 0L || !jdrvLicActive || jdrvLicKey.isBlank()) {
        loadFallbackConfigFile()
    }
}

fun OrderInterceptor.persistToken(token: String) {
    val clean = token.trim()
    if (clean.isEmpty()) return
    try {
        val ctx = resolveApplicationContext() ?: appContext
        if (ctx != null) {
            File(ctx.filesDir, "saned_auth_token.txt").writeText(clean)
            val extras = android.os.Bundle().apply { putString("auth_token", clean) }
            ctx.contentResolver.call(
                android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                "saveAuthToken",
                clean,
                extras
            )
        }
    } catch (_: Throwable) {}
    try {
        val f = File("/data/local/tmp/saned_auth_token.txt")
        f.writeText(clean)
        f.setReadable(true, false)
        f.setWritable(true, false)
    } catch (_: Throwable) {}
}

fun OrderInterceptor.readPersistedToken(): String {
    if (sanedPrefsConfirmedEmpty) return ""
    try {
        val ctx = resolveApplicationContext() ?: appContext
        if (ctx != null) {
            val localFile = File(ctx.filesDir, "saned_auth_token.txt")
            if (localFile.exists()) {
                val t = localFile.readText().trim()
                val info = inspectJwtClaims(t)
                if (info != null && !info.isExpired && info.isSanedDriverToken) {
                    val norm = "Bearer ${info.rawJwt}"
                    cachedAuthToken = norm
                    cachedHeaders["Authorization"] = norm
                    extractHostFromJwt(norm)
                    return norm
                } else if (info != null && info.isExpired) {
                    localFile.delete()
                }
            }
            val b = ctx.contentResolver.call(
                android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                "getSettings",
                null,
                null
            )
            val pTok = b?.getString("cached_jahez_auth_token", "")?.trim() ?: ""
            if (pTok.isNotEmpty()) {
                val info = inspectJwtClaims(pTok)
                if (info != null && !info.isExpired && info.isSanedDriverToken) {
                    val norm = "Bearer ${info.rawJwt}"
                    cachedAuthToken = norm
                    cachedHeaders["Authorization"] = norm
                    extractHostFromJwt(norm)
                    return norm
                }
            }
        }
    } catch (_: Throwable) {}
    try {
        val f = File("/data/local/tmp/saned_auth_token.txt")
        if (f.exists()) {
            val t = f.readText().trim()
            val info = inspectJwtClaims(t)
            if (info != null && !info.isExpired && info.isSanedDriverToken) {
                val norm = "Bearer ${info.rawJwt}"
                cachedAuthToken = norm
                cachedHeaders["Authorization"] = norm
                extractHostFromJwt(norm)
                return norm
            } else if (info != null && info.isExpired) {
                f.delete()
            }
        }
    } catch (_: Throwable) {}
    return ""
}

fun OrderInterceptor.isValidJahezHost(host: String): Boolean {
    return try {
        val uri = java.net.URI(host)
        val h = uri.host?.lowercase() ?: ""
        h == "api.jahez.net" || h.endsWith(".jahez.net") || h == "gateway.saned.io" || h.endsWith(".saned.io")
    } catch (_: Throwable) {
        false
    }
}

fun OrderInterceptor.persistHost(host: String) {
    val clean = host.trim()
    if (!isValidJahezHost(clean)) return
    try {
        val ctx = resolveApplicationContext() ?: appContext
        if (ctx != null) {
            File(ctx.filesDir, "saned_api_host.txt").writeText(clean)
            val extras = android.os.Bundle().apply { putString("api_host", clean) }
            ctx.contentResolver.call(
                android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                "saveAuthToken",
                null,
                extras
            )
        }
    } catch (_: Throwable) {}
    try {
        val f = File("/data/local/tmp/saned_api_host.txt")
        f.writeText(clean)
        f.setReadable(true, false)
        f.setWritable(true, false)
    } catch (_: Throwable) {}
}

fun OrderInterceptor.readPersistedHost(): String {
    try {
        val ctx = resolveApplicationContext() ?: appContext
        if (ctx != null) {
            val localFile = File(ctx.filesDir, "saned_api_host.txt")
            if (localFile.exists()) {
                val h = localFile.readText().trim()
                if (isValidJahezHost(h)) {
                    cachedApiHost = h
                    return h
                }
            }
        }
    } catch (_: Throwable) {}
    try {
        val f = File("/data/local/tmp/saned_api_host.txt")
        if (f.exists()) {
            val h = f.readText().trim()
            if (isValidJahezHost(h)) {
                cachedApiHost = h
                return h
            } else {
                f.delete()
            }
        }
    } catch (_: Throwable) {}
    cachedApiHost = "https://api.jahez.net"
    return cachedApiHost
}

internal data class JwtInfo(
    val rawJwt: String,
    val iss: String,
    val sub: String,
    val aud: String,
    val exp: Long,
    val isExpired: Boolean,
    val isSanedDriverToken: Boolean,
    val claimsSummary: String
)

internal fun OrderInterceptor.inspectJwtClaims(token: String): JwtInfo? {
    val prevFlag = isInsideJsonHook.get() ?: false
    isInsideJsonHook.set(true)
    return try {
        val clean = if (token.startsWith("Bearer ", ignoreCase = true)) token.substring(7).trim() else token.trim()
        val parts = clean.split(".")
        if (parts.size < 3) return null
        val payloadB64 = parts[1] + "=".repeat((4 - parts[1].length % 4) % 4)
        val jsonStr = String(Base64.decode(payloadB64, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
        val json = JSONObject(jsonStr)
        val iss = json.optString("iss", "")
        val sub = json.optString("sub", "")
        val aud = json.optString("aud", "")
        val exp = json.optLong("exp", 0L)
        val nowSec = System.currentTimeMillis() / 1000L
        val isExpired = (exp in 1_000_000_000L..(nowSec - 30L))
        val keysList = mutableListOf<String>()
        val it = json.keys()
        while (it.hasNext()) keysList.add(it.next())
        val lowJson = jsonStr.lowercase(Locale.US)
        val isSaned = clean.length >= 400 ||
            lowJson.contains("saned") ||
            lowJson.contains("jahez") ||
            lowJson.contains("driver") ||
            lowJson.contains("fleet") ||
            lowJson.contains("preferred_username") ||
            lowJson.contains("realm_access")
        val summary = "len=${clean.length}, iss='$iss', sub='${sub.take(24)}', aud='$aud', exp=$exp, expired=$isExpired, saned=$isSaned, keys=$keysList"
        JwtInfo(clean, iss, sub, aud, exp, isExpired, isSaned, summary)
    } catch (_: Throwable) {
        null
    } finally {
        isInsideJsonHook.set(prevFlag)
    }
}

internal fun OrderInterceptor.extractHostFromJwt(token: String) {
    val prevFlag = isInsideJsonHook.get() ?: false
    isInsideJsonHook.set(true)
    try {
        val clean = if (token.startsWith("Bearer ", ignoreCase = true)) token.substring(7).trim() else token.trim()
        val parts = clean.split(".")
        if (parts.size >= 2) {
            val payloadB64 = parts[1] + "=".repeat((4 - parts[1].length % 4) % 4)
            val jsonStr = String(Base64.decode(payloadB64, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            val json = JSONObject(jsonStr)

            val iss = json.optString("iss", "")
            val aud = json.optString("aud", "")
            for (candidate in listOf(iss, aud)) {
                if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                    val uri = java.net.URI(candidate)
                    cachedApiHost = "${uri.scheme}://${uri.host}"
                    persistHost(cachedApiHost)
                    break
                }
            }
        }
    } catch (_: Throwable) {
    } finally {
        isInsideJsonHook.set(prevFlag)
    }
}

internal fun OrderInterceptor.logTokenDiagOnce(sig: String, msg: String) {
    val now = SystemClock.elapsedRealtime()
    val prev = tokenDiagLastLoggedMap[sig] ?: 0L
    if (prev == 0L || (now - prev) > 180_000L) {
        tokenDiagLastLoggedMap[sig] = now
        DiagnosticLogger.logStep("TokenDiag", msg)
    }
}

internal fun OrderInterceptor.hexToBytes(hex: String): ByteArray {
    val clean = hex.trim()
    if (clean.isEmpty() || clean.length % 2 != 0) return ByteArray(0)
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(clean[i * 2], 16)
        val lo = Character.digit(clean[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return ByteArray(0)
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

internal fun OrderInterceptor.extractProtobufLengthDelimitedField(proto: ByteArray, targetFieldNum: Int): ByteArray? {
    var idx = 0
    while (idx < proto.size) {
        var tag = 0
        var shift = 0
        while (idx < proto.size) {
            val b = proto[idx++].toInt() and 0xFF
            tag = tag or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        val wireType = tag and 0x07
        val fieldNum = tag ushr 3
        when (wireType) {
            0 -> {
                while (idx < proto.size && (proto[idx++].toInt() and 0x80) != 0) {}
            }
            1 -> idx += 8
            2 -> {
                var len = 0
                var lShift = 0
                while (idx < proto.size) {
                    val b = proto[idx++].toInt() and 0xFF
                    len = len or ((b and 0x7F) shl lShift)
                    if ((b and 0x80) == 0) break
                    lShift += 7
                }
                if (len < 0 || idx + len > proto.size) return null
                if (fieldNum == targetFieldNum) {
                    return proto.copyOfRange(idx, idx + len)
                }
                idx += len
            }
            5 -> idx += 4
            else -> return null
        }
    }
    return null
}

internal fun OrderInterceptor.decryptSanedPrefsDirectlyWithKeystore(context: Context): String {
    try {
        val dataDir = context.applicationInfo?.dataDir ?: context.filesDir?.parentFile?.absolutePath ?: ""
        val prefsDir = if (dataDir.isNotEmpty()) File(dataDir, "shared_prefs") else null
        val candidatePrefNames = LinkedHashSet<String>()
        candidatePrefNames.add(Native.safeH().ifEmpty { "ENCRYPTED_SANED_PREFERENCES" })
        if (prefsDir != null && prefsDir.exists()) {
            val xmlList = prefsDir.listFiles { _, name -> name.endsWith(".xml") } ?: emptyArray()
            val summary = xmlList.joinToString(", ") { "${it.nameWithoutExtension}(${it.length()}B)" }
            logTokenDiagOnce("prefs_dir_inventory:${xmlList.size}", "shared_prefs inventory: [$summary]")
            for (f in xmlList) {
                if (f.nameWithoutExtension != "sanedhook_settings" && f.nameWithoutExtension != "saned_floating_overlay_pos") {
                    candidatePrefNames.add(f.nameWithoutExtension)
                }
            }
        }

        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val aliases = ks.aliases().toList()
        for (prefFileName in candidatePrefNames) {
            val rawSp = context.getSharedPreferences(prefFileName, Context.MODE_PRIVATE)
            val allEntries = rawSp.all
            if (allEntries.isEmpty()) continue
            val nonReservedCount = allEntries.keys.count { !it.startsWith("__androidx_security_crypto_encrypted_prefs_") }
            val valueKeysetHex = allEntries["__androidx_security_crypto_encrypted_prefs_value_keyset__"] as? String ?: continue
            if (nonReservedCount == 0) {
                logTokenDiagOnce("ks_empty_entries:$prefFileName", "KeyStoreDirect: $prefFileName has Tink keysets but 0 encrypted value entries")
                continue
            }
            val encryptedKeysetProto = hexToBytes(valueKeysetHex)
            if (encryptedKeysetProto.size < 30) continue
            val encKeysetCiphertext = extractProtobufLengthDelimitedField(encryptedKeysetProto, 2) ?: continue
            if (encKeysetCiphertext.size <= 28) continue

            for (alias in listOf("_androidx_security_master_key_") + aliases) {
                val masterKey = (try { ks.getKey(alias, null) } catch (_: Throwable) { null }) as? javax.crypto.SecretKey ?: continue
                val keysetPlain = try {
                    val mkCipher = Cipher.getInstance("AES/GCM/NoPadding")
                    mkCipher.init(Cipher.DECRYPT_MODE, masterKey, javax.crypto.spec.GCMParameterSpec(128, encKeysetCiphertext, 0, 12))
                    mkCipher.updateAAD(ByteArray(0))
                    mkCipher.doFinal(encKeysetCiphertext, 12, encKeysetCiphertext.size - 12)
                } catch (_: Throwable) { null } ?: continue

                val aesKeys = mutableListOf<ByteArray>()
                for (i in 0..(keysetPlain.size - 34)) {
                    val t = keysetPlain[i].toInt() and 0xFF
                    val l = keysetPlain[i + 1].toInt() and 0xFF
                    if ((t == 0x12 || t == 0x1A) && l == 0x20) {
                        aesKeys.add(keysetPlain.copyOfRange(i + 2, i + 34))
                    }
                }
                if (aesKeys.isEmpty()) continue

                for ((encKeyStr, rawValObj) in allEntries) {
                    if (encKeyStr.startsWith("__androidx_security_crypto_encrypted_prefs_")) continue
                    val b64Val = rawValObj as? String ?: continue
                    val valBytes = try {
                        Base64.decode(b64Val, Base64.DEFAULT)
                    } catch (_: Throwable) {
                        try { Base64.decode(b64Val, Base64.URL_SAFE) } catch (_: Throwable) { continue }
                    }
                    if (valBytes.size <= 33 || valBytes[0] != 0x01.toByte()) continue
                    val aadBytes = encKeyStr.toByteArray(Charsets.UTF_8)
                    for (aesKey in aesKeys) {
                        try {
                            val valCipher = Cipher.getInstance("AES/GCM/NoPadding")
                            valCipher.init(
                                Cipher.DECRYPT_MODE,
                                javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
                                javax.crypto.spec.GCMParameterSpec(128, valBytes, 5, 12)
                            )
                            valCipher.updateAAD(aadBytes)
                            val plainBytes = valCipher.doFinal(valBytes, 17, valBytes.size - 17)
                            val jwt = extractJwtFromByteSlice(plainBytes)
                            if (jwt.isNotEmpty()) {
                                hasLiveProcessToken = true
                                val norm = "Bearer $jwt"
                                if (cachedAuthToken != norm) {
                                    DiagnosticLogger.logStep("TokenDiag", "KeyStoreDirect extracted live JWT from $prefFileName (len=${jwt.length})")
                                }
                                checkAndSetToken(jwt, "KeyStoreDirect")
                                return jwt
                            }
                            if (plainBytes.size in 10..12) {
                                val strPart = String(plainBytes, 8, plainBytes.size - 8, Charsets.UTF_8).trim()
                                if (strPart == "ar" || strPart == "en") {
                                    cachedLanguage = strPart
                                }
                            }
                        } catch (_: Throwable) {}
                    }
                }
            }
        }
    } catch (t: Throwable) {
        logTokenDiagOnce("ks_err:${t.javaClass.simpleName}", "KeyStoreDirect error: ${t.javaClass.simpleName}: ${t.message}")
    }
    return ""
}

fun OrderInterceptor.readExactJahezEncryptedPrefs(context: Context) {
    // Fast path (0.05ms): Check plain SANED_PREFERENCES first (where Jahez vCode=40104 stores its 5-min refreshed 'token'!)
    try {
        val plainSp = context.getSharedPreferences("SANED_PREFERENCES", Context.MODE_PRIVATE)
        val plainTok = plainSp.getString(Native.safeI(), "") ?: plainSp.getString("token", "") ?: ""
        if (plainTok.isNotEmpty()) {
            val claims = inspectJwtClaims(plainTok)
            if (claims != null && !claims.isExpired && claims.isSanedDriverToken) {
                hasLiveProcessToken = true
                checkAndSetToken(plainTok, Native.safeI())
                val plainLang = plainSp.getString(Native.safeJ(), "") ?: plainSp.getString("language", "") ?: ""
                if (plainLang.isNotEmpty()) cachedLanguage = plainLang
                return
            }
        }
    } catch (_: Throwable) {}
    val prefFileName = Native.safeH().ifEmpty { "ENCRYPTED_SANED_PREFERENCES" }
    val dataDir = context.applicationInfo?.dataDir ?: context.filesDir?.parentFile?.absolutePath ?: ""
    val encXmlFile = if (dataDir.isNotEmpty()) File(dataDir, "shared_prefs/$prefFileName.xml") else null
    var tinkConfirmedEmpty = false
    val encXmlLen: Long = if (encXmlFile?.exists() == true) encXmlFile.length() else -1L
    try {
        val xmlExists = encXmlFile?.exists() == true
        val xmlLen = if (xmlExists) (encXmlFile?.length() ?: 0L) else -1L
        if (!xmlExists || xmlLen <= 220L) {
            logTokenDiagOnce("xml_missing:$xmlExists:$xmlLen", "EncryptedPrefs XML status: exists=$xmlExists, len=$xmlLen, path=${encXmlFile?.absolutePath}")
        } else {
            // Read-only mode: avoid EncryptedSharedPreferences.create() so host app keyset/session is never modified
            val prefs: SharedPreferences? = null
            var tok = prefs?.getString(Native.safeI(), "") ?: ""
            if (tok.isEmpty()) {
                try {
                    for ((k, v) in (prefs?.all ?: emptyMap())) {
                        val s = v?.toString()?.trim() ?: continue
                        val jwt = extractJwtFromString(s)
                        if (jwt.isNotEmpty()) {
                            tok = jwt
                            break
                        }
                        if (k.contains("token", ignoreCase = true) || k.contains("auth", ignoreCase = true)) {
                            if (s.length > 25) {
                                tok = s
                                break
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
            if (tok.isNotEmpty()) {
                sanedPrefsConfirmedEmpty = false
                hasLiveProcessToken = true
                val normNew = if (tok.startsWith("Bearer ", ignoreCase = true)) tok.trim() else "Bearer ${tok.trim()}"
                if (cachedAuthToken != normNew) {
                    DiagnosticLogger.logStep("EncryptedPrefs", "Auth token read successfully via Tink (len=${tok.length})")
                }
                checkAndSetToken(tok, Native.safeI())
            } else {
                tinkConfirmedEmpty = true
                cachedEncPrefs = null
                logTokenDiagOnce("tink_empty:$xmlLen", "EncryptedPrefs opened (xmlLen=$xmlLen) but token key '${Native.safeI()}' was empty (keys=${prefs?.all?.keys})")
            }
            val lang = try { prefs?.getString(Native.safeJ(), "en") ?: "en" } catch (_: Throwable) { "en" }
            if (lang.isNotEmpty()) cachedLanguage = lang
        }
    } catch (t: Throwable) {
        cachedEncPrefs = null
        logTokenDiagOnce("tink_ex:${t.javaClass.simpleName}", "EncryptedPrefs Tink exception: ${t.javaClass.name}: ${t.message} -> falling back to KeyStoreDirect")
    }

    // Fallback 1: Pure AndroidKeyStore direct decryptor (runs whenever live token hasn't been verified yet!)
    if (!hasLiveProcessToken || cachedAuthToken.isEmpty()) {
        decryptSanedPrefsDirectlyWithKeystore(context)
    }

    // Fallback 2: Scan all shared_prefs & datastore files whenever live token hasn't been verified yet
    if (!hasLiveProcessToken || cachedAuthToken.isEmpty()) {
        try { scanJahezSharedPreferencesForToken(context) } catch (_: Throwable) {}
    }
    if (tinkConfirmedEmpty && !hasLiveProcessToken) {
        sanedPrefsConfirmedEmpty = true
        // Match my-saned stability: never wipe a still-valid, non-expired Saned JWT just because
        // ENCRYPTED_SANED_PREFERENCES temporarily has 0 Tink entries on process start.
        if (cachedAuthToken.isNotEmpty()) {
            val claims = inspectJwtClaims(cachedAuthToken)
            val stillValid = claims != null && claims.isSanedDriverToken && !claims.isExpired
            if (!stillValid) {
                DiagnosticLogger.logWarn("LogoutDiag", "ENCRYPTED_SANED_PREFERENCES empty & cached JWT expired/invalid -> clearing cachedAuthToken")
                clearPersistedToken()
            }
        }
    }
}

fun OrderInterceptor.scanAllSharedPreferencesForTokens(context: Context) {
    readExactJahezEncryptedPrefs(context)
}

fun OrderInterceptor.clearPersistedToken() {
    try {
        val ctx = resolveApplicationContext() ?: appContext
        if (ctx != null) {
            File(ctx.filesDir, "saned_auth_token.txt").delete()
            try {
                ctx.contentResolver.call(
                    android.net.Uri.parse("content://dev.jing.sanedhook.XposedService"),
                    "clearAuthToken",
                    null,
                    null
                )
            } catch (_: Throwable) {}
        }
    } catch (_: Throwable) {}
    try {
        File("/data/local/tmp/saned_auth_token.txt").delete()
    } catch (_: Throwable) {}
    cachedAuthToken = ""
    secondaryAltJwt = ""
    cachedHeaders.remove("Authorization")
}

fun OrderInterceptor.checkAndSetToken(value: String?, key: String? = null) {
    if (value.isNullOrEmpty()) return
    if (key != null) {
        val lk = key.lowercase(Locale.US)
        if (lk == "cached_jahez_auth_token" || lk.startsWith("jdrv_") || lk == "license_token_v1") {
            return
        }
    }
    val str = value.trim()
    val rawCandidate = if (str.startsWith("Bearer ", ignoreCase = true)) str.substring(7).trim() else str
    if (rawCandidate.startsWith("ey") && rawCandidate.contains(".") && rawCandidate.length > 40) {
        val info = inspectJwtClaims(rawCandidate)
        if (info != null) {
            logTokenDiagOnce("jwt_seen:${key ?: "raw"}:${info.rawJwt.length}:${info.rawJwt.takeLast(10)}", "JWT candidate from '${key ?: "raw"}': ${info.claimsSummary}")
            if (info.isExpired) {
                logTokenDiagOnce("jwt_expired:${info.rawJwt.takeLast(10)}", "Rejected EXPIRED JWT from '${key ?: "raw"}' (exp=${info.exp})")
                return
            }
            val normBearer = "Bearer ${info.rawJwt}"
            val isAuthoritativeSource = key == "Authorization" || key == "KeyStoreDirect" ||
                key == Native.safeI() || key == "Cipher.doFinal.in" || key == "Cipher.doFinal.out"
            if (isAuthoritativeSource) {
                hasLiveProcessToken = true
                if (info.isSanedDriverToken) sanedPrefsConfirmedEmpty = false
            }
            if (!info.isSanedDriverToken) {
                // Reject non-Saned tokens (e.g. Firebase Installations fid JWT len=306) so they NEVER poison secondaryAltJwt or cachedAuthToken!
                return
            }
            if (cachedAuthToken.isNotEmpty() && cachedAuthToken != normBearer) {
                secondaryAltJwt = cachedAuthToken
            }
            cachedAuthToken = normBearer
            cachedHeaders["Authorization"] = normBearer
            persistToken(normBearer)
            extractHostFromJwt(normBearer)
            return
        }
    }

    // 1. Direct Bearer header (highest priority, verified from live network call)
    if (str.startsWith("Bearer ", ignoreCase = true)) {
        val tokenPart = str.substring(7).trim()
        if (tokenPart.length > 20) {
            hasLiveProcessToken = true
            cachedAuthToken = str
            cachedHeaders["Authorization"] = str
            persistToken(str)
            extractHostFromJwt(str)
            return
        }
    }

    // 3. Key-based token filtering for SharedPreferences
    if (key != null) {
        val lowerKey = key.lowercase()
        val isExcluded = lowerKey.contains("device") || lowerKey.contains("install") ||
                lowerKey.contains("fcm") || lowerKey.contains("firebase") ||
                lowerKey.contains("admob") || lowerKey.contains("analytics") ||
                lowerKey.contains("fingerprint") || lowerKey.contains("signature") ||
                lowerKey.contains("push") || lowerKey.contains("notification") ||
                lowerKey.contains("hash") || lowerKey.contains("id")

        val isTokenKey = lowerKey.contains("token") || lowerKey.contains("auth") ||
                lowerKey.contains("access") || lowerKey.contains("jwt") ||
                lowerKey.contains("bearer") || lowerKey.contains("session")

        if (isTokenKey && !isExcluded && str.length in 20..2048 && str.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) {
            if (cachedAuthToken.isEmpty() || !cachedAuthToken.contains("ey")) {
                val t = "Bearer $str"
                cachedAuthToken = t
                cachedHeaders["Authorization"] = t
                persistToken(t)
            }
        }
    }
}
