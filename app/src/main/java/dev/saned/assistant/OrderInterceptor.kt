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

object OrderInterceptor {

    // Master & Filter Controls
    @Volatile var isMasterRunning: Boolean = true
    @Volatile internal var activeModule: XposedModule? = null
    @Volatile var isAutoAccept: Boolean = false
    @Volatile var isAndroid17Mode: Boolean = Build.VERSION.SDK_INT >= 36
    @Volatile var isAutoReject: Boolean = false
    @Volatile var isDryRun: Boolean = false
    @Volatile var isStayInBackground: Boolean = true
    @Volatile var isSilenceAlertTone: Boolean = true
    @Volatile var isSanedLiteMode: Boolean = true
    @Volatile var isFloatingHoldAcceptEnabled: Boolean = true
    @Volatile var isStrictVersionCheck: Boolean = false
        @Volatile var licenseToken: String = ""
    @Volatile var licenseBoundId: String = ""
    @Volatile var jdrvLicKey: String = ""
    @Volatile var jdrvHwDeviceId: String = ""
    @Volatile var jdrvLicTokenSig: String = ""
    @Volatile var jdrvTrialLedgerEntry: String = ""
    @Volatile var jdrvLicActive: Boolean = false
    @Volatile var jdrvLicExpiryMs: Long = 0L
    @Volatile var jdrvLicFeatureMask: Int = 0x0F
    @Volatile var jdrvLicEpoch: Int = 1
    @Volatile var jdrvEngineMagic: Int = 0
    @Volatile var jdrvRemoteAppEnabled: Boolean = true
    @Volatile var jdrvRemoteAutoAccept: Boolean = true
    @Volatile var jdrvRemoteDeliverOrder: Boolean = true
    @Volatile var jdrvRemoteFloatingMenu: Boolean = true
    @Volatile var jdrvRemoteAndroidId: Boolean = true
    @Volatile var jdrvRemoteMinEpoch: Int = 1
    @Volatile var jdrvRemoteBlockedDevsCsv: String = ""
    @Volatile var jdrvRemoteBlockedKeysCsv: String = ""
    @Volatile var jdrvRemoteMsgAr: String = ""
    @Volatile var jdrvRemoteMsgEn: String = ""
    @Volatile internal var lastRemoteCtrlCheckRealtime: Long = 0L
    @Volatile internal var lastWarnedExpiryMsInSaned: Long = 0L
    @Volatile internal var cachedCryptoCacheKey: String = ""
    @Volatile internal var cachedCryptoValid: Boolean = false
    @Volatile internal var cachedApkSigVerified: Int = 0 // 0=unchecked, 1=valid, -1=tampered

    internal const val ENGINE_LIC_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"








    @Volatile internal var cachedLicenseOk: Boolean = false
    @Volatile internal var lastLicenseVerifyRealtime: Long = 0L







    @Volatile var detectedJahezVersionCode: Long = 0L
    @Volatile var isJahezVersionOfficiallySupported: Boolean = true
    internal val unsupportedVersionNotified = AtomicBoolean(false)

    fun checkJahezVersionSupport(versionCode: Long): Boolean {
        if (versionCode <= 0L) return true
        detectedJahezVersionCode = versionCode
        val supported = PackageCloaker.checkVersionSupported(versionCode)
        isJahezVersionOfficiallySupported = supported
        return supported
    }

    fun notifyUnsupportedVersion(versionCode: Long) {
        if (!unsupportedVersionNotified.compareAndSet(false, true)) return
        val msg = "⛔ إصدار سند $versionCode غير مدعوم بعد — يرجى تحديث أداة المساعد"
        lastOrderEvent = msg
        mainHandler.post {
  try {
      val ctx = resolveApplicationContext() ?: currentActivity
      if (ctx != null) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
  } catch (_: Throwable) {}
        }
    }

    data class HandledOrderEntry(val decision: String, val timestampRealtime: Long, val wasInBackground: Boolean)
    val handledOrdersMap = ConcurrentHashMap<Int, HandledOrderEntry>()

    @Volatile var minOrderPrice: Double = 0.0
    @Volatile var maxDistToRestaurant: Double = 0.0
    @Volatile var zoneFilterMode: String = "DISTANCE" // "DISTANCE" | "ZONE" | "BOTH"
    @Volatile var zonePickupEnabled: Boolean = false
    @Volatile var zoneDropoffEnabled: Boolean = false
    @Volatile var zonePickupPolygonsJson: String = "[]"
    @Volatile var zoneDropoffPolygonsJson: String = "[]"
    @Volatile var zonePickupPolygons: List<List<DoubleArray>> = emptyList()
    @Volatile var zoneDropoffPolygons: List<List<DoubleArray>> = emptyList()

    internal fun parseZonePolygons(json: String): List<List<DoubleArray>> {
        if (json.isBlank() || json == "[]") return emptyList()
        return try {
            val out = mutableListOf<List<DoubleArray>>()
            val arr = org.json.JSONArray(json)
            for (i in 0 until arr.length()) {
                val polyArr = arr.optJSONArray(i) ?: continue
                if (polyArr.length() < 3) continue
                val poly = mutableListOf<DoubleArray>()
                for (j in 0 until polyArr.length()) {
                    val pt = polyArr.optJSONArray(j) ?: continue
                    val lat = pt.optDouble(0, Double.NaN)
                    val lng = pt.optDouble(1, Double.NaN)
                    if (!lat.isNaN() && !lng.isNaN() && (lat != 0.0 || lng != 0.0)) {
                        poly.add(doubleArrayOf(lat, lng))
                    }
                }
                if (poly.size >= 3) out.add(poly)
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun isPointInPolygon(lat: Double, lng: Double, poly: List<DoubleArray>): Boolean {
        if (poly.size < 3) return false
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val yi = poly[i][0]
            val xi = poly[i][1]
            val yj = poly[j][0]
            val xj = poly[j][1]
            val intersect = ((yi > lat) != (yj > lat)) &&
                (lng < (xj - xi) * (lat - yi) / ((yj - yi).let { if (it == 0.0) 1e-12 else it }) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    private fun isPointInAnyPolygon(lat: Double, lng: Double, polys: List<List<DoubleArray>>): Boolean {
        for (poly in polys) {
            if (isPointInPolygon(lat, lng, poly)) return true
        }
        return false
    }
    @Volatile var maxDistCustomer: Double = 0.0
    @Volatile var isExtraOrderEnabled: Boolean = false
    @Volatile var maxOrdersLimit: Int = 2
    @Volatile var isSoundEnabled: Boolean = true
    @Volatile var isShowToasts: Boolean = false
    @Volatile var isFloatingOverlayEnabled: Boolean = true
    @Volatile var lastLocalOverlayModMs: Long = 0L
    @Volatile var appUiLanguage: String = "ar"

    // Active Server Polling & Parallel Acceptance
    @Volatile var isActivePolling: Boolean = true
    @Volatile var pollIntervalSec: Float = 0.0f
    @Volatile var parallelRequests: Int = 3
    @Volatile var lastOrdersListUrl: String = ""
    internal val isPollingRunning = AtomicBoolean(false)

    // Network & Session Diagnostics
    val httpRequestsCount = AtomicInteger(0)
    val pollingHits = AtomicInteger(0)
    @Volatile var lastInterceptedUrl: String = "None yet"
    @Volatile var lastHttpResponseCode: Int = 0
    @Volatile var lastOrderEvent: String = "Listening for orders..."
    @Volatile var isOkHttpHooked: Boolean = false

    // Network & Session Cache
    @Volatile var cachedAuthToken: String = ""
    @Volatile var secondaryAltJwt: String = ""
    @Volatile var hasLiveProcessToken: Boolean = false
    @Volatile var sanedPrefsConfirmedEmpty: Boolean = false
    @Volatile var cachedApiHost: String = ""
    internal val cachedHeaders = ConcurrentHashMap<String, String>()
    internal val postCreatedScheduledIds = ConcurrentHashMap.newKeySet<Int>()
    internal val serverAlreadyAcceptedPollIds = ConcurrentHashMap.newKeySet<Int>()

    // Candidate hosts verified for Jahez platform
    val candidateApiHosts = listOf(
        "https://api.jahez.net"
    )

    // DEEP_LOG_A17_V2
    // DEEP_LOG_A17_V3
    // DEEP_LOG_A17_V4
    // DEEP_LOG_A17_V5
    // DEEP_LOG_A17_V6
    // DEEP_LOG_A17_V7
    // DEEP_LOG_A17_V8
    @Volatile var capturedAppHttpClient: OkHttpClient? = null
    @Volatile var capturedRawAppHttpClient: Any? = null

    data class RawHttpResult(
        val code: Int,
        val body: String,
        val retryAfter: String,
        val headersSummary: String,
        val viaAppClient: Boolean
    )

    internal fun captureRawClientFromCall(callObj: Any?) {
        if (callObj == null || capturedRawAppHttpClient != null) return
        try {
            var cls: Class<*>? = callObj.javaClass
            while (cls != null && cls != Any::class.java) {
                for (f in cls.declaredFields) {
                    f.isAccessible = true
                    val v = f.get(callObj) ?: continue
                    val tn = v.javaClass.name
                    if ((tn == "okhttp3.OkHttpClient" || tn.endsWith(".OkHttpClient")) && v !== httpClient) {
                        capturedRawAppHttpClient = v
                        DiagnosticLogger.logStep("AppOkHttp", "Captured Jahez OkHttpClient from RealCall field '${f.name}' (${v.javaClass.name}, loader=${v.javaClass.classLoader?.javaClass?.simpleName})")
                        return
                    }
                }
                cls = cls.superclass
            }
        } catch (_: Throwable) {}
    }

    internal fun executeViaRawAppClient(
        rawClient: Any,
        urlStr: String,
        httpMethod: String,
        headersMap: Map<String, String>
    ): RawHttpResult? {
        return try {
            val cl = rawClient.javaClass.classLoader ?: return null
            val reqBuilderCls = Class.forName("okhttp3.Request\$Builder", false, cl)
            val reqBodyCls = Class.forName("okhttp3.RequestBody", false, cl)
            val mediaTypeCls = Class.forName("okhttp3.MediaType", false, cl)

            val rb = reqBuilderCls.getDeclaredConstructor().newInstance()
            reqBuilderCls.getMethod("url", String::class.java).invoke(rb, urlStr)

            if (httpMethod.equals("PUT", ignoreCase = true) || httpMethod.equals("POST", ignoreCase = true)) {
                val emptyBody = try {
                    val m1 = reqBodyCls.methods.firstOrNull {
                        it.name == "create" && it.parameterTypes.size == 2 &&
                            it.parameterTypes[0] == ByteArray::class.java && it.parameterTypes[1] == mediaTypeCls
                    }
                    val m2 = reqBodyCls.methods.firstOrNull {
                        it.name == "create" && it.parameterTypes.size == 2 &&
                            it.parameterTypes[0] == mediaTypeCls && it.parameterTypes[1] == ByteArray::class.java
                    }
                    when {
                        m1 != null -> m1.invoke(null, ByteArray(0), null)
                        m2 != null -> m2.invoke(null, null, ByteArray(0))
                        else -> null
                    }
                } catch (_: Throwable) { null }
                if (emptyBody != null) {
                    val mName = if (httpMethod.equals("POST", ignoreCase = true)) "post" else "put"
                    reqBuilderCls.getMethod(mName, reqBodyCls).invoke(rb, emptyBody)
                }
            } else {
                reqBuilderCls.getMethod("get").invoke(rb)
            }

            val headerM = reqBuilderCls.getMethod("header", String::class.java, String::class.java)
            for ((k, v) in headersMap) {
                if (k.isNotBlank() && v.isNotBlank()) {
                    headerM.invoke(rb, k, v)
                }
            }

            val reqObj = reqBuilderCls.getMethod("build").invoke(rb)
            val newCallM = rawClient.javaClass.methods.firstOrNull { it.name == "newCall" && it.parameterTypes.size == 1 }
                ?: return null
            val callObj = newCallM.invoke(rawClient, reqObj) ?: return null
            val executeM = callObj.javaClass.methods.firstOrNull { it.name == "execute" && it.parameterTypes.isEmpty() }
                ?: return null
            val respObj = executeM.invoke(callObj) ?: return null

            val code = respObj.javaClass.getMethod("code").invoke(respObj) as? Int ?: 0
            var retryAfter = ""
            var hdrsSummary = ""
            try {
                val headersObj = respObj.javaClass.getMethod("headers").invoke(respObj)
                if (headersObj != null) {
                    val getM = headersObj.javaClass.getMethod("get", String::class.java)
                    retryAfter = (getM.invoke(headersObj, "Retry-After") as? String) ?: ""
                    val cfRay = (getM.invoke(headersObj, "cf-ray") as? String) ?: ""
                    val srv = (getM.invoke(headersObj, "Server") as? String) ?: ""
                    val rlRem = (getM.invoke(headersObj, "x-ratelimit-remaining") as? String)
                        ?: (getM.invoke(headersObj, "ratelimit-remaining") as? String) ?: ""
                    val cfMit = (getM.invoke(headersObj, "cf-mitigated") as? String) ?: ""
                    hdrsSummary = "srv=$srv,cfRay=$cfRay,retryAfter=$retryAfter,rlRem=$rlRem,cfMit=$cfMit"
                }
            } catch (_: Throwable) {}

            var bodyStr = ""
            try {
                val bodyObj = respObj.javaClass.getMethod("body").invoke(respObj)
                if (bodyObj != null) {
                    bodyStr = (bodyObj.javaClass.getMethod("string").invoke(bodyObj) as? String) ?: ""
                }
            } catch (_: Throwable) {}
            try {
                respObj.javaClass.getMethod("close").invoke(respObj)
            } catch (_: Throwable) {}

            RawHttpResult(code, bodyStr, retryAfter, hdrsSummary, true)
        } catch (t: Throwable) {
            DiagnosticLogger.logWarn("AppOkHttp", "executeViaRawAppClient exception: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    fun buildCandidateUrl(baseOrFull: String, endpointPath: String): String {
        val clean = baseOrFull.trim().removeSuffix("/")
        if (clean.contains("/api/fleets/") || clean.contains("/api/orders/") || clean.contains("/api/driver/")) {
            return clean
        }
        val uri = try { java.net.URI(clean) } catch (_: Throwable) { null }
        val base = if (uri != null && !uri.host.isNullOrEmpty()) {
            val portPart = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
            "${uri.scheme}://${uri.host}$portPart"
        } else {
            clean
        }
        val cleanPath = if (endpointPath.startsWith("/")) endpointPath else "/$endpointPath"
        return "$base$cleanPath"
    }

    fun applyJahezHeaders(reqBuilder: Request.Builder, token: String) {
        if (token.isNotEmpty()) {
            val authVal = if (token.startsWith("Bearer ", ignoreCase = true)) token else "Bearer $token"
            reqBuilder.header("Authorization", authVal)
        }
        val osRel = Build.VERSION.RELEASE ?: "14"
        val devMod = Build.MODEL ?: "Device"
        val bldId = Build.ID ?: "BUILD"
        val defaultUa = "Jahez/6.1.0 (Linux; U; Android " + osRel + "; " + devMod + "; Build/" + bldId + ") okhttp/4.12.0"
        val ua = cachedHeaders["User-Agent"] ?: defaultUa
        reqBuilder.header("User-Agent", ua)
        reqBuilder.header("Accept", "application/json, text/plain, */*")
        reqBuilder.header("Accept-Language", cachedHeaders["accept-language"] ?: "ar-SA,ar;q=0.9,en-US;q=0.8,en;q=0.7")
        reqBuilder.header("Connection", "keep-alive")
        reqBuilder.header("x-app-version", "6.1.0")
        reqBuilder.header("x-platform", "android")
        reqBuilder.header("x-device-type", "mobile")

        for ((k, v) in cachedHeaders) {
            val lower = k.lowercase()
            if (lower != "authorization" && lower != "content-length" && lower != "user-agent" && lower != "host") {
                reqBuilder.header(k, v)
            }
        }
    }

    // Resilient SSL-Bypassing OkHttpClient for direct Jahez API calls (pre-initialized with HTTP/2 keep-alive & 15s pingInterval)
    internal val httpClient: OkHttpClient = createUnsafeOkHttpClient()
    internal val EMPTY_REQUEST_BODY: RequestBody = ByteArray(0).toRequestBody(null)
    internal val CACHED_INTENT_KEYS: Array<String> = Native.safeK()
    internal val CACHED_FCM_KEYS: Array<String> = Native.safeL()
    @Volatile internal var cachedRemoteMsgGetDataMethod: java.lang.reflect.Method? = null
    @Volatile internal var lastSocketTouchRealtime: Long = 0L

    // Dedicated pre-warmed 8-thread real-time executor (Process.setThreadPriority(-19)) for 0.0ms parallel burst API dispatch
    internal val fastApiExecutor: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newFixedThreadPool(8) { r ->
        Thread({
            try { Process.setThreadPriority(-19) } catch (_: Throwable) {
                try { Process.setThreadPriority(-8) } catch (_: Throwable) {}
            }
            r.run()
        }, "Saned-ZeroMs-Api").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }.also { exec ->
        // Pre-start all 8 core threads immediately so thread creation latency is 0.0ms
        repeat(8) { exec.submit {} }
    }

    internal val isAccepting = AtomicBoolean(false)
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal var remotePrefs: SharedPreferences? = null
    @Volatile var appContext: Context? = null
    @Volatile var currentActivity: Activity? = null
    internal var isScreenWatcherActive = false
    val loggedOrderIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile internal var lastHandledOrderSignature = ""
    @Volatile internal var lastHandledTimestamp = 0L

    fun onActivityPreCreated(activity: Activity): Int {
        currentActivity = activity
        return try {
  val intent = activity.intent
  if (intent != null) {
      val exactId = extractExactOrderIdFromIntent(intent)
      extractAndProcessOrderFromIntent(intent, activity)
      exactId
  } else 0
        } catch (t: Throwable) {
  DiagnosticLogger.logError("onActivityPreCreated", "Error inspecting activity intent", t)
  0
        }
    }

    fun onOrderActivityPostCreate(activity: Activity, orderIdInt: Int) {
        handlePostOrderActivityCreate(activity, orderIdInt)
    }

    internal fun extractExactOrderIdFromIntent(intent: Intent): Int = try {
        val reqIdKey = CACHED_INTENT_KEYS.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: "EXTRA_DISPATCH_REQUEST_ID"
        var idVal = intent.getIntExtra(reqIdKey, 0)
        if (idVal == 0) idVal = intent.getIntExtra("order_id", 0)
        if (idVal == 0) idVal = intent.getIntExtra("requestId", 0)
        if (idVal == 0) idVal = intent.getIntExtra("dispatchId", 0)
        if (idVal == 0) {
            val ex = intent.extras
            if (ex != null) {
                for (k in listOf(reqIdKey, "order_id", "requestId", "dispatchId", "id")) {
                    val v = ex.get(k) ?: continue
                    val parsed = when (v) {
                        is Number -> v.toInt()
                        else -> v.toString().trim().filter { it.isDigit() }.take(9).toIntOrNull() ?: 0
                    }
                    if (parsed != 0) {
                        idVal = parsed
                        break
                    }
                }
            }
        }
        idVal
    } catch (_: Throwable) { 0 }

    val apiConfirmedAcceptIds = ConcurrentHashMap.newKeySet<Int>()
    val apiInFlightIds = ConcurrentHashMap.newKeySet<Int>()

    fun handlePostOrderActivityCreate(activity: Activity, orderIdInt: Int) {
        if (orderIdInt == 0) return
        val entry = handledOrdersMap[orderIdInt] ?: return
        if ((entry.decision != "ACCEPT" && entry.decision != "REJECT") || isDryRun) return
        if (isSilenceAlertTone) {
            try {
                for (field in activity.javaClass.declaredFields) {
                    if (MediaPlayer::class.java.isAssignableFrom(field.type)) {
                        field.isAccessible = true
                        (field.get(activity) as? MediaPlayer)?.setVolume(0f, 0f)
                    }
                }
            } catch (_: Throwable) {}
        }
        if (entry.decision == "ACCEPT" && !apiConfirmedAcceptIds.contains(orderIdInt)) {
            if (!postCreatedScheduledIds.add(orderIdInt)) return
            if (isAndroid17Mode) {
                if (!apiConfirmedAcceptIds.contains(orderIdInt) && !apiInFlightIds.contains(orderIdInt) && !handledOrdersMap.containsKey(orderIdInt)) {
                    if (cachedAuthToken.isEmpty()) {
                        readExactJahezEncryptedPrefs(activity.applicationContext ?: activity)
                    }
                    if (cachedAuthToken.isNotEmpty()) {
                        executeDirectApiCall(orderIdInt.toString(), "ACCEPT")
                    }
                }
                DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt screen opened [mode=A17_SINGLE_CLEAN] (hasToken=${cachedAuthToken.isNotEmpty()}, inFlight=${apiInFlightIds.contains(orderIdInt)}) -> single 0.0ms API stream active")
                for (delayMs in listOf(120L, 350L, 950L)) {
                    mainHandler.postDelayed({
                        try {
                            if (apiConfirmedAcceptIds.contains(orderIdInt)) {
                                if (!activity.isFinishing && !activity.isDestroyed) {
                                    DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt confirmed via API at +${delayMs}ms -> closing IncomingDispatchActivity")
                                    closeDispatchActivitySafely(activity, entry.wasInBackground)
                                }
                            }
                        } catch (t: Throwable) {
                            DiagnosticLogger.logError("UiAcceptDiag", "Error in postDelayed UI check at +${delayMs}ms", t)
                        }
                    }, delayMs)
                }
            } else {
                DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt screen opened [mode=A16_FAST] (hasToken=${cachedAuthToken.isNotEmpty()}, inFlight=${apiInFlightIds.contains(orderIdInt)}) -> scheduling 0ms..1700ms API+UI auto-accept")
                for (delayMs in listOf(0L, 60L, 160L, 350L, 700L, 1200L, 1700L)) {
                    mainHandler.postDelayed({
                        try {
                            if (apiConfirmedAcceptIds.contains(orderIdInt)) {
                                if (!activity.isFinishing && !activity.isDestroyed) {
                                    DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt confirmed via API at +${delayMs}ms -> closing IncomingDispatchActivity")
                                    closeDispatchActivitySafely(activity, entry.wasInBackground)
                                }
                            } else if (!activity.isFinishing && !activity.isDestroyed) {
                                if (cachedAuthToken.isEmpty()) {
                                    readExactJahezEncryptedPrefs(activity.applicationContext ?: activity)
                                }
                                if (cachedAuthToken.isNotEmpty() && !apiInFlightIds.contains(orderIdInt)) {
                                    executeDirectApiCall(orderIdInt.toString(), "ACCEPT")
                                }
                                triggerIncomingDispatchAcceptUi(activity, orderIdInt, delayMs)
                            }
                        } catch (t: Throwable) {
                            DiagnosticLogger.logError("UiAcceptDiag", "Error in postDelayed UI accept at +${delayMs}ms", t)
                        }
                    }, delayMs)
                }
            }
            return
        }
        closeDispatchActivitySafely(activity, entry.wasInBackground)
    }

    internal fun closeDispatchActivitySafely(activity: Activity, wasInBackground: Boolean) {
        mainHandler.post {
            try {
                if (activity.javaClass.name.contains("MainActivity", ignoreCase = true)) return@post
                if (activity.isTaskRoot && !wasInBackground) {
                    val mainCls = PackageCloaker.getMainActivityClassName().ifEmpty { "net.jahez.fleets.MainActivity" }
                    val i = Intent().setClassName(activity.packageName, mainCls)
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    activity.startActivity(i)
                    mainHandler.postDelayed({
                        try { if (!activity.isFinishing && !activity.isDestroyed) activity.finish() } catch (_: Throwable) {}
                    }, 120L)
                    return@post
                }
                if (!activity.isFinishing && !activity.isDestroyed) activity.finish()
            } catch (_: Throwable) {}
        }
    }

    internal fun triggerIncomingDispatchAcceptUi(activity: Activity, orderIdInt: Int, delayTagMs: Long = 0L) {
        val decor = activity.window?.decorView ?: return
        // 1. Try standard View traversal first
        if (findAndTriggerOrder(decor, activity, System.currentTimeMillis())) {
            DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt (+${delayTagMs}ms): findAndTriggerOrder matched & triggered")
            return
        }

        // 2. Direct View search for Accept/Confirm button without requiring TextView price parsing (since orderIdInt is already approved!)
        var foundAcceptBtn: View? = null
        val viewSamples = mutableListOf<String>()
        fun searchViews(v: View) {
            val txt = ((v as? TextView)?.text?.toString() ?: "") + " " + (v.contentDescription?.toString() ?: "")
            val trimmed = txt.trim()
            if (trimmed.isNotEmpty() && viewSamples.size < 12) {
                viewSamples.add("${v.javaClass.simpleName}('$trimmed',click=${v.isClickable})")
            }
            val low = trimmed.lowercase(Locale.US)
            if (low.contains("accept") || low.contains("قبول") || low.contains("تأكيد") || low.contains("confirm") || low.contains("اسحب") || low.contains("swipe")) {
                if (foundAcceptBtn == null || v.isClickable) foundAcceptBtn = v
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val c = v.getChildAt(i) ?: continue
                    searchViews(c)
                }
            }
        }
        try { searchViews(decor) } catch (_: Throwable) {}
        if (foundAcceptBtn != null) {
            DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt (+${delayTagMs}ms): clicking accept View ${foundAcceptBtn!!.javaClass.simpleName}")
            simulateSwipe(foundAcceptBtn!!, decor, activity)
            return
        }

        // 3. Jetpack Compose / AccessibilityNodeInfo semantics search (works on AndroidComposeView!)
        val nodeSamples = mutableListOf<String>()
        try {
            val rootNode = decor.createAccessibilityNodeInfo()
            if (rootNode != null) {
                var clickedSemantics = false
                val rect = android.graphics.Rect()
                fun walkNode(node: android.view.accessibility.AccessibilityNodeInfo?) {
                    if (node == null || clickedSemantics) return
                    val nText = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).trim()
                    if (nText.isNotEmpty() && nodeSamples.size < 15) {
                        nodeSamples.add("'$nText'(click=${node.isClickable})")
                    }
                    val low = nText.lowercase(Locale.US)
                    if (low.contains("accept") || low.contains("قبول") || low.contains("تأكيد") || low.contains("confirm") || low.contains("موافقة")) {
                        var target: android.view.accessibility.AccessibilityNodeInfo? = node
                        while (target != null && !target.isClickable) {
                            target = target.parent
                        }
                        val clickNode = target ?: node
                        if (clickNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                            clickedSemantics = true
                            DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt (+${delayTagMs}ms): Compose/Accessibility ACTION_CLICK triggered on '$nText'")
                        }
                        clickNode.getBoundsInScreen(rect)
                        if (!rect.isEmpty) {
                            val cx = rect.exactCenterX()
                            val cy = rect.exactCenterY()
                            val downTime = SystemClock.uptimeMillis()
                            val dEv = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0)
                            val uEv = MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_UP, cx, cy, 0)
                            decor.dispatchTouchEvent(dEv)
                            decor.dispatchTouchEvent(uEv)
                            dEv.recycle()
                            uEv.recycle()
                            clickedSemantics = true
                            DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt (+${delayTagMs}ms): Compose bounds tap at ($cx,$cy) triggered on '$nText'")
                        }
                        return
                    }
                    for (i in 0 until node.childCount) {
                        walkNode(node.getChild(i))
                    }
                }
                walkNode(rootNode)
                if (clickedSemantics) return
            }
        } catch (_: Throwable) {}

        // 4. Activity / ViewModel reflection fallback for accept method
        val methodSamples = mutableListOf<String>()
        try {
            val candidates = mutableListOf<Any>(activity)
            var cls: Class<*>? = activity.javaClass
            while (cls != null && cls != Activity::class.java && cls != Any::class.java) {
                for (f in cls.declaredFields) {
                    try {
                        f.isAccessible = true
                        val v = f.get(activity) ?: continue
                        val vName = v.javaClass.name
                        if (v is Lazy<*>) {
                            val lv = v.value
                            if (lv != null) candidates.add(lv)
                        } else if (!vName.startsWith("android.") && !vName.startsWith("java.")) {
                            candidates.add(v)
                        }
                    } catch (_: Throwable) {}
                }
                cls = cls.superclass
            }
            for (obj in candidates) {
                for (m in obj.javaClass.declaredMethods) {
                    val mName = m.name.lowercase(Locale.US)
                    if (methodSamples.size < 20 && (m.parameterCount <= 2) && !mName.startsWith("$$")) {
                        methodSamples.add("${obj.javaClass.simpleName}.${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})")
                    }
                    if ((mName.contains("accept") && !mName.contains("reject")) &&
                        (m.parameterCount == 0 || (m.parameterCount == 1 && (m.parameterTypes[0] == Int::class.javaPrimitiveType || m.parameterTypes[0] == Long::class.javaPrimitiveType || m.parameterTypes[0] == String::class.java)))
                    ) {
                        m.isAccessible = true
                        when (m.parameterCount) {
                            0 -> m.invoke(obj)
                            1 -> when (m.parameterTypes[0]) {
                                Int::class.javaPrimitiveType -> m.invoke(obj, orderIdInt)
                                Long::class.javaPrimitiveType -> m.invoke(obj, orderIdInt.toLong())
                                String::class.java -> m.invoke(obj, orderIdInt.toString())
                            }
                        }
                        DiagnosticLogger.logStep("UiAcceptDiag", "Order #$orderIdInt (+${delayTagMs}ms): Invoked ${obj.javaClass.simpleName}.${m.name}")
                        return
                    }
                }
            }
        } catch (_: Throwable) {}

        if (delayTagMs <= 700L) {
            DiagnosticLogger.logStep(
                "UiAcceptDiag",
                "Order #$orderIdInt (+${delayTagMs}ms) UI snapshot: views=$viewSamples | composeNodes=$nodeSamples | methods=$methodSamples"
            )
        }
    }

    fun onActivityCreated(activity: Activity) {
        currentActivity = activity
    }

    fun onActivityResumed(activity: Activity) {
        currentActivity = activity
        attachFloatingOverlayToActivity(activity)
        reattachHoldPillToActivity(activity)
    }

    internal fun extractOrderIdFromActivity(activity: Activity): String {
        try {
            val extras = activity.intent?.extras
            if (extras != null) {
                for (k in extras.keySet()) {
                    val lk = k.lowercase()
                    val v = extras.get(k) ?: continue
                    val strVal = v.toString().trim()
                    if (lk.contains("order") || lk.contains("id") || lk.contains("offer") || lk.contains("number") || lk.contains("code") || lk.contains("trip")) {
                        val digits = strVal.filter { it.isDigit() }
                        if (digits.length in 5..12 && digits != "13524") {
                            return "#$digits"
                        }
                    }
                    if (v is Int && v in 10000..2147483647 && v != 13524) {
                        return "#$v"
                    }
                    if (v is Long && v in 10000L..999999999999L) {
                        return "#$v"
                    }
                }
            }
        } catch (_: Throwable) {}

        try {
            var cls: Class<*>? = activity.javaClass
            while (cls != null && cls != Activity::class.java && cls != Any::class.java) {
                for (f in cls.declaredFields) {
                    f.isAccessible = true
                    val fname = f.name.lowercase()
                    val fv = f.get(activity) ?: continue
                    if (fname.contains("order") || fname.contains("offer") || fname.contains("id")) {
                        val digits = fv.toString().filter { it.isDigit() }
                        if (digits.length in 6..12) return "#$digits"
                    }
                    if (fv is Int && fv in 100000..2147483647) return "#$fv"
                    if (fv is Long && fv in 100000L..999999999999L) return "#$fv"
                }
                cls = cls.superclass
            }
        } catch (_: Throwable) {}
        return ""
    }

    internal fun extractAndProcessOrderFromIntent(intent: Intent, activity: Activity) {
        try {
            val extras = intent.extras ?: return

            // 0. Exact SanedAssistant-98 Ls20.e & Ls20.c extraction via Lby1 (Native.k)
            try {
                val k = Native.safeK()
                if (k.size >= 12) {
                    val reqId = intent.getIntExtra(k[0], 0)
                    if (reqId != 0) {
                        val pLat = intent.getDoubleExtra(k[1], 0.0)
                        val pLng = intent.getDoubleExtra(k[2], 0.0)
                        val dLat = intent.getDoubleExtra(k[3], 0.0)
                        val dLng = intent.getDoubleExtra(k[4], 0.0)
                        val delivPrice = intent.getDoubleExtra(k[5], 0.0)
                        val dispType = intent.getStringExtra(k[6]) ?: ""
                        val distExtra = intent.getDoubleExtra(k[7], 0.0)
                        val counterMs = intent.getLongExtra(k[8], 0L)
                        val subName = intent.getStringExtra(k[9]) ?: ""
                        val bonusAmt = intent.getDoubleExtra(k[10], 0.0)
                        val curr = intent.getStringExtra(k[11]) ?: "SAR"

                        val drvLat = LocationEngine.getEffectiveDriverLat()
                        val drvLng = LocationEngine.getEffectiveDriverLng()
                        val calcRestDist = if (pLat != 0.0 && pLng != 0.0 && drvLat != 0.0 && drvLng != 0.0) {
                            LocationEngine.computeZoneRestaurantDistanceKm(pLat, pLng)
                        } else {
                            distExtra
                        }
                        val calcCustDist = if (pLat != 0.0 && pLng != 0.0 && dLat != 0.0 && dLng != 0.0) {
                            LocationEngine.calculateDistance(pLat, pLng, dLat, dLng)
                        } else {
                            0.0
                        }

                        cacheOrderCoords(reqId.toString(), pLat, pLng, dLat, dLng)
                        DiagnosticLogger.logStep(
                            "NavLog",
                            "IncomingDispatchActivity #$reqId: pickup=($pLat,$pLng) -> customer=($dLat,$dLng) restDist=${String.format(Locale.US, "%.2f", calcRestDist)}km custDist=${String.format(Locale.US, "%.2f", calcCustDist)}km"
                        )
                        val totalOfferPrice = delivPrice + bonusAmt
                        val cleanPrice = String.format(Locale.US, "%.2f", totalOfferPrice).toDoubleOrNull() ?: totalOfferPrice
                        lastOrderEvent = "Order #$reqId detected via IncomingDispatchActivity (Ls20)"
                        handleOrderViaApi(
                            orderId = "#$reqId",
                            price = cleanPrice,
                            dist = calcRestDist,
                            restaurant = subName,
                            custDist = calcCustDist,
                            pickupLat = pLat,
                            pickupLng = pLng,
                            destLat = dLat,
                            destLng = dLng,
                            sourceChannel = "SCREEN"
                        )
                        DiagnosticLogger.logStep(
                            "OrderCatch",
                            "Screen Intent (Ls20) #$reqId caught: price=$cleanPrice (deliv=$delivPrice, bonus=$bonusAmt), restDist=${String.format(Locale.US, "%.2f", calcRestDist)}km (rawExtra=$distExtra), custDist=${String.format(Locale.US, "%.2f", calcCustDist)}km, store='$subName', dispType='$dispType', counterMs=$counterMs"
                        )
                        handlePostOrderActivityCreate(activity, reqId)
                        return
                    }
                }
            } catch (_: Throwable) {}

            // 1. Check for embedded JSON strings in any extra
            for (k in extras.keySet()) {
                val v = extras.get(k) ?: continue
                val str = v.toString().trim()
                if (str.startsWith("{") && str.endsWith("}")) {
                    try {
                        val json = JSONObject(str)
                        extractAndProcessOrderJson(json, "Activity Intent ($k)")
                    } catch (_: Throwable) {}
                }
            }

            // 2. Direct bundle field extraction matching Ls20 / Jahez order intent
            var foundId = ""
            var foundPrice = 0.0
            var foundDist = 0.0
            var foundCustDist = 0.0
            var foundStore = ""
            var foundCustomer = ""
            var foundPhone = ""
            var foundAddress = ""
            var foundCash = 0.0

            for (k in extras.keySet()) {
                val lk = k.lowercase()
                val v = extras.get(k) ?: continue
                val strVal = v.toString().trim()

                if (foundId.isEmpty() && (lk == "order_id" || lk == "orderid" || lk == "id" || lk == "code" || lk == "trip_id" || lk == "tripid" || lk == "ordernumber" || lk == "order_number")) {
                    val digits = strVal.filter { it.isDigit() }
                    if (digits.length in 5..12) foundId = "#$digits"
                }

                if (foundPrice == 0.0 && (lk.contains("price") || lk.contains("fee") || lk.contains("cost") || lk.contains("earning") || lk.contains("amount") || lk == "total")) {
                    val p = when (v) {
                        is Number -> v.toDouble()
                        else -> strVal.toDoubleOrNull() ?: 0.0
                    }
                    if (p in 1.0..500.0) foundPrice = p
                }

                if (foundDist == 0.0 && (lk.contains("distance") || lk.contains("km") || lk.contains("dist"))) {
                    val d = when (v) {
                        is Number -> v.toDouble()
                        else -> strVal.toDoubleOrNull() ?: 0.0
                    }
                    if (d in 0.1..100.0) {
                        if (lk.contains("customer") || lk.contains("dropoff")) foundCustDist = d else foundDist = d
                    }
                }

                if (foundStore.isEmpty() && (lk.contains("store") || lk.contains("restaurant") || lk.contains("shop") || lk.contains("vendor"))) {
                    if (strVal.length > 1 && !strVal.startsWith("{") && !strVal.startsWith("[")) {
                        foundStore = strVal
                    }
                }

                if (foundCustomer.isEmpty() && (lk.contains("customer") || lk.contains("client") || lk.contains("recipient")) && !lk.contains("phone") && !lk.contains("address")) {
                    if (strVal.length > 1 && !strVal.startsWith("{")) foundCustomer = strVal
                }

                if (foundPhone.isEmpty() && (lk.contains("phone") || lk.contains("mobile"))) {
                    val digits = strVal.filter { it.isDigit() }
                    if (digits.length in 9..14) foundPhone = digits
                }

                if (foundAddress.isEmpty() && (lk.contains("address") || lk.contains("location") || lk.contains("dropoff"))) {
                    if (strVal.length > 3 && !strVal.startsWith("{")) foundAddress = strVal
                }

                if (foundCash == 0.0 && (lk.contains("cash") || lk.contains("cod"))) {
                    val c = when (v) {
                        is Number -> v.toDouble()
                        else -> strVal.toDoubleOrNull() ?: 0.0
                    }
                    if (c > 0.0) foundCash = c
                }
            }

            // Compute Haversine distances from coordinates if direct distance extra is 0.0 (matching Lqz.a & Ls20.e)
            if (foundDist == 0.0) {
                var pLat = 0.0
                var pLng = 0.0
                var dLat = 0.0
                var dLng = 0.0
                for (k in extras.keySet()) {
                    val lk = k.lowercase()
                    val v = extras.get(k) ?: continue
                    val d = (v as? Number)?.toDouble() ?: v.toString().toDoubleOrNull() ?: continue
                    if (d in 15.0..35.0) {
                        if (lk.contains("pickup") || lk.contains("store") || lk.contains("branch") || lk.contains("rest") || pLat == 0.0) {
                            if (pLat == 0.0) pLat = d else if (dLat == 0.0) dLat = d
                        } else if (dLat == 0.0) {
                            dLat = d
                        }
                    } else if (d in 34.0..56.0) {
                        if (lk.contains("pickup") || lk.contains("store") || lk.contains("branch") || lk.contains("rest") || pLng == 0.0) {
                            if (pLng == 0.0) pLng = d else if (dLng == 0.0) dLng = d
                        } else if (dLng == 0.0) {
                            dLng = d
                        }
                    }
                }
                val drvLat = LocationEngine.getEffectiveDriverLat()
                        val drvLng = LocationEngine.getEffectiveDriverLng()
                if (pLat != 0.0 && pLng != 0.0 && drvLat != 0.0 && drvLng != 0.0) {
                    foundDist = LocationEngine.computeZoneRestaurantDistanceKm(pLat, pLng)
                }
                if (foundCustDist == 0.0 && pLat != 0.0 && pLng != 0.0 && dLat != 0.0 && dLng != 0.0) {
                    foundCustDist = LocationEngine.calculateDistance(pLat, pLng, dLat, dLng)
                }
            }

            if (foundId.isNotEmpty() && (foundPrice > 0.0 || foundDist > 0.0 || foundStore.isNotEmpty())) {
                val cleanPrice = String.format(Locale.US, "%.2f", foundPrice).toDoubleOrNull() ?: foundPrice
                lastOrderEvent = "Order $foundId detected via Activity Intent"
                handleOrderViaApi(
                    orderId = foundId,
                    price = cleanPrice,
                    dist = foundDist,
                    restaurant = foundStore,
                    custDist = foundCustDist,
                    custAddr = foundAddress,
                    custName = foundCustomer,
                    custPhone = foundPhone,
                    cashAmt = foundCash
                )
            }
        } catch (_: Throwable) {}
    }

    fun onDialogShown(dialog: Dialog) {
        val act = currentActivity ?: dialog.ownerActivity
        if (act != null) {
            act.runOnUiThread {
                try {
                    scanAllRoots()
                } catch (_: Throwable) {}
            }
        } else {
            mainHandler.post {
                try {
                    scanAllRoots()
                } catch (_: Throwable) {}
            }
        }
        if (failedPollingCount < 100) failedPollingCount++
    }

    internal val settingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                "dev.saned.assistant.SETTINGS_UPDATE" -> {
                    applySettingsFromIntent(intent)
                }
                "dev.saned.assistant.ACTION_PING" -> {
                    respondToPing(intent)
                }
                "dev.saned.assistant.ACTION_TEST_API" -> {
                    performLiveApiProbe()
                }
                "dev.saned.assistant.ACTION_SIMULATE_ORDER" -> {
                    simulateTestOrder()
                }
                "dev.saned.assistant.ACTION_FORCE_STOP_SANED" -> {
                    try { currentActivity?.finishAndRemoveTask() } catch (_: Throwable) {}
                    try { currentActivity?.finishAffinity() } catch (_: Throwable) {}
                    android.os.Process.killProcess(android.os.Process.myPid())
                    System.exit(0)
                }
                "dev.saned.assistant.ACTION_CLEAR_TOKEN" -> {
                    clearPersistedToken()
                }
                "dev.saned.assistant.ACTION_CLEAR_ORDERS" -> {
                    synchronized(syncedOrdersCache) {
                        for ((k, v) in syncedOrdersCache) {
                            val ck = k.replace("#", "").trim()
                            if (ck.isNotEmpty()) deletedOrderIds.add(ck)
                            val eid = v.optString("id", "").replace("#", "").trim()
                            val eref = v.optString("reference", "").replace("#", "").trim()
                            if (eid.isNotEmpty() && eid != "0") deletedOrderIds.add(eid)
                            if (eref.isNotEmpty()) deletedOrderIds.add(eref)
                        }
                        syncedOrdersCache.clear()
                    }
                    deletedOrderIds.addAll(knownDbOrderIds)
                    liveActiveOrderMap.clear()
                }
                "dev.saned.assistant.ACTION_DELETE_ORDER" -> {
                    val oid = (intent.getStringExtra("order_id") ?: "").replace("#", "").trim()
                    val oref = (intent.getStringExtra("reference") ?: "").replace("#", "").trim()
                    if (oid.isNotEmpty() && oid != "0") deletedOrderIds.add(oid)
                    if (oref.isNotEmpty()) deletedOrderIds.add(oref)
                    synchronized(syncedOrdersCache) {
                        val toRem = mutableListOf<String>()
                        for ((k, v) in syncedOrdersCache) {
                            val eid = v.optString("id", "").replace("#", "").trim()
                            val eref = v.optString("reference", "").replace("#", "").trim()
                            if ((oid.isNotEmpty() && (k == oid || eid == oid || eref == oid)) ||
                                (oref.isNotEmpty() && (k == oref || eref == oref || eid == oref))) {
                                toRem.add(k)
                            }
                        }
                        for (k in toRem) syncedOrdersCache.remove(k)
                    }
                    if (oid.isNotEmpty()) removeOrderLiveActive(oid)
                    if (oref.isNotEmpty()) removeOrderLiveActive(oref)
                }
                "dev.saned.assistant.ACTION_CLEAR_REMOTE_LOGS" -> {
                    DiagnosticLogger.clearRamLogs()
                }
                "dev.saned.assistant.ACTION_FORCE_ACCEPT_ORDER" -> {
                    val oid = (intent.getStringExtra("order_id") ?: "").replace("#", "").trim()
                    if (oid.isNotEmpty() && oid != "0") {
                        val oidInt = oid.toIntOrNull() ?: 0
                        if (oidInt != 0) handledOrdersMap.remove(oidInt)
                        loggedOrderIds.remove("#$oid")
                        DiagnosticLogger.logStep("ForceAccept", "Manual Accept triggered from J-Driver UI for #$oid")
                        executeDirectApiCall(
                            orderIdNum = oid,
                            action = "ACCEPT",
                            price = intent.getDoubleExtra("price", 0.0),
                            dist = intent.getDoubleExtra("dist", 0.0),
                            restaurant = intent.getStringExtra("restaurant") ?: "",
                            custDist = intent.getDoubleExtra("cust_dist", 0.0),
                            pickupAddr = intent.getStringExtra("pickup_addr") ?: "",
                            custAddr = intent.getStringExtra("addr") ?: "",
                            custName = intent.getStringExtra("cust_name") ?: "",
                            custPhone = intent.getStringExtra("cust_phone") ?: "",
                            cashAmt = intent.getDoubleExtra("cash_amt", 0.0),
                            decisionReason = "Manual Accept (20-min bypass)",
                            pickupLat = intent.getDoubleExtra("pickup_lat", 0.0),
                            pickupLng = intent.getDoubleExtra("pickup_lng", 0.0),
                            destLat = intent.getDoubleExtra("dest_lat", 0.0),
                            destLng = intent.getDoubleExtra("dest_lng", 0.0),
                            foodPrice = intent.getDoubleExtra("food_price", 0.0),
                            paymentMethod = intent.getStringExtra("pay_method") ?: "",
                            reference = intent.getStringExtra("reference") ?: "",
                            orderStartNs = System.nanoTime()
                        )
                    }
                }
                "dev.saned.assistant.ACTION_REFRESH_ORDER_DETAILS" -> {
                    val oid = intent.getStringExtra("order_id") ?: ""
                    val oref = intent.getStringExtra("reference") ?: ""
                    val app = resolveApplicationContext() ?: currentActivity
                    CoroutineScope(Dispatchers.IO).launch {
                        if (app != null) {
                            try { scanJahezDatabases(app) } catch (_: Throwable) {}
                        }
                        val targetId = oid.ifEmpty { oref }
                        if (targetId.isNotEmpty() && apiInFlightIds.isEmpty()) fetchOrderCustomerDetailsAsync(targetId, force = false)
                    }
                }
            }
        }
    }

    internal val syncedOrdersCache = java.util.Collections.synchronizedMap(LinkedHashMap<String, JSONObject>())
    internal val deletedOrderIds = ConcurrentHashMap.newKeySet<String>()

    fun getSyncedOrdersBatchJson(): String {
        val arr = JSONArray()
        val seenKeys = HashSet<String>()
        synchronized(syncedOrdersCache) {
            for (obj in syncedOrdersCache.values) {
                val r = obj.optString("reference", "").replace("#", "").trim()
                val id = obj.optString("id", "").replace("#", "").trim()
                if ((r.isNotEmpty() && seenKeys.contains(r)) || (id.isNotEmpty() && id != "0" && seenKeys.contains(id))) {
                    continue
                }
                if (r.isNotEmpty()) seenKeys.add(r)
                if (id.isNotEmpty() && id != "0") seenKeys.add(id)
                arr.put(obj)
            }
        }
        return arr.toString()
    }

    internal var lastPingDbScanRealtime: Long = 0L

    internal fun respondToPing(intent: Intent) {
        val app = resolveApplicationContext() ?: currentActivity ?: return
        val pingTimestamp = intent.getLongExtra("timestamp", System.currentTimeMillis())

        CoroutineScope(Dispatchers.IO).launch {
            try { syncSettings(app.contentResolver) } catch (_: Throwable) {}
            val nowPingRt = SystemClock.elapsedRealtime()
            if (apiInFlightIds.isEmpty() && (nowPingRt - lastPingDbScanRealtime) >= 10_000L) {
                lastPingDbScanRealtime = nowPingRt
                try { scanJahezDatabases(app) } catch (_: Throwable) {}
            }

            if (cachedAuthToken.isEmpty()) {
                readPersistedToken()
                if (cachedAuthToken.isEmpty()) {
                    scanAllSharedPreferencesForTokens(app)
                }
            }
            if (cachedApiHost.isEmpty()) {
                readPersistedHost()
            }

            val batchStr = getSyncedOrdersBatchJson()
            val totalOrders = synchronized(syncedOrdersCache) { syncedOrdersCache.size }.coerceAtLeast(loggedOrderIds.size)

            try {
                val pongIntent = Intent("dev.saned.assistant.ACTION_PONG").apply {
                    component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    putExtra("ping_timestamp", pingTimestamp)
                    putExtra("pong_timestamp", System.currentTimeMillis())
                    putExtra("hook_active", true)
                    putExtra("has_auth_token", cachedAuthToken.isNotEmpty())
                    putExtra("orders_count", totalOrders)
                    putExtra("orders_batch_json", batchStr)
                    putExtra("api_host", if (cachedApiHost.isNotEmpty()) cachedApiHost else "Auto-Detecting")
                    putExtra("http_requests_count", httpRequestsCount.get())
                    putExtra("polling_hits", pollingHits.get())
                    putExtra("last_http_url", lastInterceptedUrl)
                    putExtra("last_http_code", lastHttpResponseCode)
                    putExtra("last_order_event", lastOrderEvent)
                    putExtra("okhttp_hooked", isOkHttpHooked)
                    putExtra("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)
                    putExtra("jdrv_highest_clock_ms", SecurityBridge.trustedNowMs(app))
                    putExtra("diag_logs_batch", DiagnosticLogger.getRecentLogsBatchText(280))
                    checkAndAutoRestartOnModuleUpdate(app)
                }
                app.sendBroadcast(pongIntent)
            } catch (_: Throwable) {}

            try {
                val gPong = Intent("dev.saned.assistant.ACTION_PONG").apply {
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    putExtra("ping_timestamp", pingTimestamp)
                    putExtra("pong_timestamp", System.currentTimeMillis())
                    putExtra("hook_active", true)
                    putExtra("has_auth_token", cachedAuthToken.isNotEmpty())
                    putExtra("orders_count", totalOrders)
                    putExtra("orders_batch_json", batchStr)
                    putExtra("api_host", if (cachedApiHost.isNotEmpty()) cachedApiHost else "Auto-Detecting")
                    putExtra("http_requests_count", httpRequestsCount.get())
                    putExtra("polling_hits", pollingHits.get())
                    putExtra("last_http_url", lastInterceptedUrl)
                    putExtra("last_http_code", lastHttpResponseCode)
                    putExtra("last_order_event", lastOrderEvent)
                    putExtra("okhttp_hooked", isOkHttpHooked)
                    putExtra("jdrv_trial_ledger_entry", jdrvTrialLedgerEntry)
                    putExtra("jdrv_highest_clock_ms", SecurityBridge.trustedNowMs(app))
                    putExtra("diag_logs_batch", DiagnosticLogger.getRecentLogsBatchText(280))
                }
                app.sendBroadcast(gPong)
            } catch (_: Throwable) {}
        }
    }

    internal fun performLiveApiProbe() {
        val app = resolveApplicationContext() ?: currentActivity ?: return
        if (cachedAuthToken.isEmpty()) readExactJahezEncryptedPrefs(app)
        var token = if (cachedAuthToken.isNotEmpty()) cachedAuthToken else readPersistedToken()
        if (token.isEmpty()) {
  val scanned = scanJahezSharedPreferencesForToken(app)
  if (scanned.isNotEmpty()) token = scanned
        }

        CoroutineScope(Dispatchers.IO).launch {
  if (token.isEmpty()) {
      val hint = "Waiting for Live Session Token ⏳\n\n👉 Please open Saned (Jahez Fleets) app and log in. Saned Assistant automatically reads your session token from ENCRYPTED_SANED_PREFERENCES!"
      val noTokenIntent = Intent("dev.saned.assistant.ACTION_TEST_API_RESULT").apply {
          component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
          putExtra("status_code", 0)
          putExtra("latency_ms", 0L)
          putExtra("url", "https://gateway.saned.io/api/v1/dispatch/active")
          putExtra("body_snippet", hint)
          putExtra("has_token", false)
      }
      app.sendBroadcast(noTokenIntent)
      return@launch
  }
  val startTime = System.currentTimeMillis()
  var code = -1
  var snippet = ""
  var targetUrl = "https://gateway.saned.io/api/v1/dispatch/active"
  try {
      val rawTok = if (token.startsWith("Bearer ", ignoreCase = true)) token.substring(7).trim() else token.trim()
      val spec = Native.safeB(2, 0, rawTok, cachedLanguage, capturedDriverCipherB64)
      if (spec.size >= 2 && spec[1].startsWith("http")) {
          targetUrl = spec[1]
          val rb = Request.Builder().url(targetUrl).get()
          var idx = 2
          while (idx + 1 < spec.size) { rb.header(spec[idx], spec[idx + 1]); idx += 2 }
          val resp = httpClient.newCall(rb.build()).execute()
          code = resp.code
          val rawBody = resp.body?.string() ?: ""
          resp.close()
          cachedApiHost = "https://gateway.saned.io"
          snippet = if (rawBody.length > 250) rawBody.substring(0, 250) + "..." else rawBody.ifEmpty { "HTTP $code OK (gateway.saned.io)" }
      }
  } catch (e: Throwable) {
      snippet = "Error: " + (e.message ?: e.javaClass.simpleName)
  }
  val latency = System.currentTimeMillis() - startTime
  val resultIntent = Intent("dev.saned.assistant.ACTION_TEST_API_RESULT").apply {
      component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
      putExtra("status_code", code)
      putExtra("latency_ms", latency)
      putExtra("url", targetUrl)
      putExtra("body_snippet", snippet)
      putExtra("has_token", token.isNotEmpty())
  }
  app.sendBroadcast(resultIntent)
        }
    }

    fun simulateTestOrder() {
        val testNum = (100000..999999).random()
        val testRef = "JH-$testNum"
        val testId = "#$testNum"
        val testPrice = 24.50
        val testDist = 2.8
        val testStore = "شاورما كلاسك (Al Classic Shawarma)"
        val testCustomer = "محمد العتيبي (Mohammed)"
        val testPhone = "0501234567"
        val testAddress = "حي الياسمين، شارع أنس بن مالك، الرياض"
        val testCash = 55.00
        val testStatus = "Accepted (Auto-Accept ⚡)"

        val simPLat = 24.8105
        val simPLng = 46.6251
        val simDLat = 24.8264
        val simDLng = 46.6412
        val simCustDist = LocationEngine.calculateDistance(simPLat, simPLng, simDLat, simDLng)

        lastOrderEvent = "Simulated Order $testId received"
        sendOrderToLog(
            orderId = testId,
            price = testPrice,
            dist = testDist,
            restaurant = testStore,
            status = testStatus,
            customerName = testCustomer,
            customerPhone = testPhone,
            address = testAddress,
            cashAmount = testCash,
            foodPrice = 65.00,
            paymentMethod = "CASH",
            currency = "SAR",
            reference = testRef,
            customerDistanceKm = simCustDist,
            pickupLat = simPLat,
            pickupLng = simPLng,
            destLat = simDLat,
            destLng = simDLng
        )
        playAlertSound()
        currentActivity?.let { showToast(it, "🧪 Simulated Order $testId: Processing auto-accept pipeline...") }

        handleOrderViaApi(testId, testPrice, testDist, testStore)
    }

    
    internal var wakeLock: PowerManager.WakeLock? = null

    /**
     * Acquire WakeLock matching Luc1.a from SanedAssistant:
     * Tag: sanedhook:keepalive
     * Keeps CPU and Jahez socket permanently active without Doze Mode timeout
     */
    fun acquireWakeLock(context: Context) {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sanedhook:keepalive").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {}
    }

    internal val isBootstrapRunning = AtomicBoolean(false)
    internal val isLifecycleCallbacksRegistered = AtomicBoolean(false)
    // Matches Ljw.a in SanedAssistant-98: caches (customerName, customerPhone, cashAmount) per orderId
    internal val customerDetailsCache = ConcurrentHashMap<String, Triple<String, String, Double>>()
    internal val vendorNameCache = ConcurrentHashMap<String, String>()
    // Caches Price Food (سعر الطعام / قيمة الطلب) for all orders (both Prepaid and Cash on Delivery)
    internal val foodPriceCache = ConcurrentHashMap<String, Double>()
    internal val paymentMethodCache = ConcurrentHashMap<String, String>()
    internal val fetchedDetailIds = ConcurrentHashMap.newKeySet<String>()
    internal val lastDetailFetchTimeMap = ConcurrentHashMap<String, Long>()
    // Caches [pickupLat, pickupLng, destLat, destLng] per orderId / referenceId (matching Luf1 h,i,j,k)
    internal val coordsCache = ConcurrentHashMap<String, DoubleArray>()

    fun cacheOrderPayment(idOrRef: String, foodPrice: Double, cashAmt: Double = 0.0, payMethod: String = "") {
        val key = idOrRef.replace("#", "").trim()
        if (key.isEmpty() || key == "0") return
        val effFood = if (!foodPrice.isNaN() && foodPrice > 0.0) foodPrice else if (!cashAmt.isNaN() && cashAmt > 0.0) cashAmt else 0.0
        if (effFood > 0.0) {
            val prev = foodPriceCache[key] ?: 0.0
            if (effFood >= prev) foodPriceCache[key] = effFood
        }
        if (payMethod.isNotEmpty() && payMethod != "null") {
            paymentMethodCache[key] = payMethod
        }
    }
    internal val knownDbOrderIds = ConcurrentHashMap.newKeySet<String>()
    internal val loggedNavOrderKeys = ConcurrentHashMap.newKeySet<String>()
    internal val loggedLocationSchema = AtomicBoolean(false)

    fun cacheOrderCoords(idOrRef: String, pLat: Double, pLng: Double, dLat: Double, dLng: Double) {
        val key = idOrRef.replace("#", "").trim()
        if (key.isEmpty() || key == "0") return
        val cleanPLat = if (pLat.isNaN() || pLat.isInfinite()) 0.0 else pLat
        val cleanPLng = if (pLng.isNaN() || pLng.isInfinite()) 0.0 else pLng
        val cleanDLat = if (dLat.isNaN() || dLat.isInfinite()) 0.0 else dLat
        val cleanDLng = if (dLng.isNaN() || dLng.isInfinite()) 0.0 else dLng
        if (cleanPLat == 0.0 && cleanPLng == 0.0 && cleanDLat == 0.0 && cleanDLng == 0.0) return
        val prev = coordsCache[key]
        val merged = doubleArrayOf(
            if (cleanPLat != 0.0) cleanPLat else (prev?.getOrNull(0) ?: 0.0),
            if (cleanPLng != 0.0) cleanPLng else (prev?.getOrNull(1) ?: 0.0),
            if (cleanDLat != 0.0) cleanDLat else (prev?.getOrNull(2) ?: 0.0),
            if (cleanDLng != 0.0) cleanDLng else (prev?.getOrNull(3) ?: 0.0)
        )
        coordsCache[key] = merged
    }

    fun getCachedCoords(idOrRef: String): DoubleArray? {
        val key = idOrRef.replace("#", "").trim()
        if (key.isEmpty() || key == "0") return null
        return coordsCache[key]
    }


    internal fun applyGlobalAnimatorScaleIfLite() {
        try {
            if (isSanedLiteMode) {
                val mScale = android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
                mScale.invoke(null, 0.0f)
            }
        } catch (_: Throwable) {}
    }

    internal fun applyMaxRefreshRateIfLite(activity: Activity) {
        if (!isSanedLiteMode) return
        try {
            val win = activity.window ?: return
            win.addFlags(android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display
            } else {
                @Suppress("DEPRECATION")
                activity.windowManager?.defaultDisplay
            }
            if (disp != null) {
                val curMode = disp.mode
                val bestMode = disp.supportedModes
                    .filter { it.physicalWidth == curMode.physicalWidth && it.physicalHeight == curMode.physicalHeight }
                    .maxByOrNull { it.refreshRate }
                    ?: disp.supportedModes.maxByOrNull { it.refreshRate }
                if (bestMode != null) {
                    val lp = win.attributes
                    if (lp.preferredDisplayModeId != bestMode.modeId || lp.preferredRefreshRate != bestMode.refreshRate) {
                        lp.preferredDisplayModeId = bestMode.modeId
                        lp.preferredRefreshRate = bestMode.refreshRate
                        win.attributes = lp
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun hookSanedLiteMode(module: XposedModule, classLoader: ClassLoader) {
        applyGlobalAnimatorScaleIfLite()
        // 1. Force 0ms duration on ValueAnimator, ObjectAnimator, ViewPropertyAnimator, Animation, and Transitions
        val durHook = object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                if (isSanedLiteMode) {
                    val args = chain.args.toTypedArray()
                    if (args.isNotEmpty() && args[0] is Long) {
                        args[0] = 0L
                        return chain.proceed(args)
                    }
                }
                return chain.proceed()
            }
        }
        val animClasses = mutableListOf<Class<*>>(
            android.animation.ValueAnimator::class.java,
            android.animation.ObjectAnimator::class.java,
            android.view.ViewPropertyAnimator::class.java,
            android.view.animation.Animation::class.java,
            android.transition.Transition::class.java
        )
        try {
            animClasses.add(Class.forName("androidx.transition.Transition", false, classLoader))
        } catch (_: Throwable) {}
        for (cls in animClasses) {
            try {
                val m = cls.getDeclaredMethod("setDuration", Long::class.javaPrimitiveType)
                module.hook(m).intercept(durHook)
            } catch (_: Throwable) {}
        }
        // 2. Disable Activity transition animations (legacy + Android 14+ overrideActivityTransition)
        try {
            val mTrans = android.app.Activity::class.java.getDeclaredMethod(
                "overridePendingTransition",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            module.hook(mTrans).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isSanedLiteMode) {
                        return chain.proceed(arrayOf(0, 0))
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                for (m in android.app.Activity::class.java.declaredMethods) {
                    if (m.name == "overrideActivityTransition" && m.parameterTypes.size >= 3) {
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                if (isSanedLiteMode) {
                                    val args = chain.args.toTypedArray()
                                    if (args.size >= 3) {
                                        args[1] = 0
                                        args[2] = 0
                                        return chain.proceed(args)
                                    }
                                }
                                return chain.proceed()
                            }
                        })
                    }
                }
            } catch (_: Throwable) {}
        }
        // 3. Disable Window animations (Dialogs, BottomSheets, Popups) & ViewGroup LayoutTransitions
        try {
            val mWinAnim = android.view.Window::class.java.getDeclaredMethod("setWindowAnimations", Int::class.javaPrimitiveType)
            module.hook(mWinAnim).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isSanedLiteMode) {
                        return chain.proceed(arrayOf(0))
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}
        try {
            val mLayoutTrans = android.view.ViewGroup::class.java.getDeclaredMethod("setLayoutTransition", android.animation.LayoutTransition::class.java)
            module.hook(mLayoutTrans).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isSanedLiteMode) {
                        return chain.proceed(arrayOf<Any?>(null))
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}
        // 4. Disable RecyclerView item animations + boost view cache & prefetch for silky 120Hz scrolling
        try {
            val rvCls = Class.forName("androidx.recyclerview.widget.RecyclerView", false, classLoader)
            for (m in rvCls.declaredMethods) {
                if (m.name == "setItemAnimator" && m.parameterTypes.size == 1) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            if (isSanedLiteMode) {
                                return chain.proceed(arrayOf<Any?>(null))
                            }
                            return chain.proceed()
                        }
                    })
                } else if (m.name == "setLayoutManager" && m.parameterTypes.size == 1) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val res = chain.proceed()
                            if (isSanedLiteMode) {
                                try {
                                    val rv = chain.thisObject
                                    if (rv != null) {
                                        rvCls.getMethod("setItemViewCacheSize", Int::class.javaPrimitiveType).invoke(rv, 20)
                                    }
                                    val lm = chain.args.firstOrNull()
                                    if (lm != null) {
                                        try {
                                            lm.javaClass.getMethod("setItemPrefetchEnabled", Boolean::class.javaPrimitiveType).invoke(lm, true)
                                        } catch (_: Throwable) {}
                                        try {
                                            lm.javaClass.getMethod("setInitialPrefetchItemCount", Int::class.javaPrimitiveType).invoke(lm, 6)
                                        } catch (_: Throwable) {}
                                    }
                                } catch (_: Throwable) {}
                            }
                            return res
                        }
                    })
                }
            }
        } catch (_: Throwable) {}
        // 5. Speed up / skip heavy Lottie animations
        try {
            val lottieCls = Class.forName("com.airbnb.lottie.LottieAnimationView", false, classLoader)
            for (m in lottieCls.declaredMethods) {
                if (m.name == "playAnimation" && m.parameterTypes.isEmpty()) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            if (isSanedLiteMode) {
                                try {
                                    val v = chain.thisObject
                                    lottieCls.getMethod("setSpeed", Float::class.javaPrimitiveType).invoke(v, 100.0f)
                                    lottieCls.getMethod("setRepeatCount", Int::class.javaPrimitiveType).invoke(v, 0)
                                } catch (_: Throwable) {}
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}
        DiagnosticLogger.logStep("OrderInterceptor", "Hooked Saned Ultra-Lite Mode (120Hz + Zero-Anim + Prefetch)")
    }

    internal val isAddingCustomerMarker = ThreadLocal<Boolean>()
    internal val mapAddedCustomerPins = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, MutableSet<String>>())


    @Volatile internal var mapPinHookInstalled: Boolean = false





    internal val mapPinCheckedActivities = java.util.Collections.synchronizedSet(java.util.WeakHashMap<android.app.Activity, Boolean>().keys)
    internal val mapPinHookedViewClasses = java.util.Collections.synchronizedSet(HashSet<String>())




    // Returns Triple(addMarkerMethod, markerOptionsClass, latLngClass)

    @Volatile internal var hookedDiscoveredAddMarkerKey: String = ""
    @Volatile internal var cachedBdfFromBitmapMethod: java.lang.reflect.Method? = null
    @Volatile internal var lastActiveGMapRef: java.lang.ref.WeakReference<Any>? = null
    @Volatile internal var lastActiveAddMarker: java.lang.reflect.Method? = null
    @Volatile internal var lastActiveMoCls: Class<*>? = null
    @Volatile internal var lastActiveLatLngCls: Class<*>? = null








    @Volatile internal var activeHoldOrderId: String = ""
    @Volatile internal var holdCancelRequested: Boolean = false
    @Volatile internal var holdImmediateWakeup: Boolean = false
    @Volatile internal var holdPillView: android.view.View? = null
    @Volatile internal var holdPillWindowMgr: android.view.WindowManager? = null


    @Volatile internal var autoDropOffTriggeredForHoldId: String = ""
    @Volatile internal var lastAutoDeliverSwipeMs: Long = 0L
    @Volatile internal var lastDropOffExpandMs: Long = 0L
    @Volatile internal var dropOffExpandAttempts: Int = 0
    @Volatile internal var lastAutoSwipeFinishedMs: Long = 0L









    fun resolveApplicationContext(): Context? {
        appContext?.let { return it }
        currentActivity?.applicationContext?.let {
            appContext = it
            return it
        }
        try {
            val atClass = Class.forName("android.app.ActivityThread")
            val app = atClass.getMethod("currentApplication").invoke(null) as? Application
            if (app != null && app.packageName == "net.jahez.fleets") {
                return app
            }
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
            if (currentAt != null) {
                val mGetApp = atClass.getMethod("getApplication")
                val app2 = mGetApp.invoke(currentAt) as? Application
                if (app2 != null && app2.packageName == "net.jahez.fleets") {
                    return app2
                }
            }
        } catch (_: Throwable) {}
        return null
    }

    /**
     * Matches Lst1.j() + Lji0.k() + Lb11.g() in SanedAssistant-98-7bac1ec.apk:
     * Immediately starts a background daemon loop from onPackageLoaded / onPackageReady,
     * resolves ActivityThread.currentApplication() without waiting for BootClassLoader Activity hooks,
     * registers Application.ActivityLifecycleCallbacks, and continuously syncs Jahez SQLite orders every 2s.
     */
    fun startBootstrapLoop(module: XposedModule, classLoader: ClassLoader) {
        if (!isBootstrapRunning.compareAndSet(false, true)) return
        Thread {
  DiagnosticLogger.logStep("BootstrapLoop", "Waiting for ActivityThread.currentApplication()...")
  var resolvedApp: Context? = null
  for (attempt in 0 until 200) {
      resolvedApp = resolveApplicationContext()
      if (resolvedApp != null) break
      try { Thread.sleep(150) } catch (_: Throwable) {}
  }
  if (resolvedApp != null) {
      DiagnosticLogger.logStep("BootstrapLoop", "Application context resolved: ${resolvedApp.javaClass.name}")
      try { initAppContext(resolvedApp) } catch (t: Throwable) {
          DiagnosticLogger.logError("BootstrapLoop", "Error in initAppContext", t)
      }
      val appObj = resolvedApp.applicationContext as? Application ?: (resolvedApp as? Application)
      if (appObj != null) {
          registerActivityCallbacksOnApp(appObj)
      }
  } else {
      DiagnosticLogger.logWarn("BootstrapLoop", "Timed out waiting for currentApplication()")
  }

  // Start server polling and HTTP/2 socket pre-warming after 700ms for ultra-instant readiness
  try { Thread.sleep(700) } catch (_: Throwable) {}
  if (DiagnosticLogger.hookBootstrapLoop) {
      startActiveServerPolling()
  }

  // Continuous background EncryptedSharedPreferences token sync + 8s HTTP/2 keep-alive loop
  while (true) {
      try {
          val ctx = resolveApplicationContext()
          if (ctx != null) {
              if (appContext == null) {
                  try { initAppContext(ctx) } catch (_: Throwable) {}
              }
              try { syncSettings(ctx.contentResolver) } catch (_: Throwable) {}
              try { checkRemoteKillSwitchFromSaned() } catch (_: Throwable) {}
              try { isLicenseActiveInsideSaned(forceRefresh = true) } catch (_: Throwable) {}
              if (!hasLiveProcessToken || cachedAuthToken.isEmpty()) {
                  readExactJahezEncryptedPrefs(ctx)
              }
              if (capturedDriverCipherB64.isEmpty()) {
                  readPersistedDriverCipher(ctx)
              }
              checkAndAutoRestartOnModuleUpdate(ctx)
              val nowRt = SystemClock.elapsedRealtime()
              val curNetHandle = getUnderlyingNonVpnNetworkHandle(ctx)
              if (curNetHandle != -1L && lastObservedNonVpnNetHandle != -1L && curNetHandle != lastObservedNonVpnNetHandle) {
                  lastObservedNonVpnNetHandle = curNetHandle
                  pinnedSanedEdgeAddrs = emptyList()
                  lastEdgeProbeRt = 0L
                  lastObservedCfPop = ""
                  try { httpClient.connectionPool.evictAll() } catch (_: Throwable) {}
                  DiagnosticLogger.logStep("EdgeRoute", "Physical non-VPN network changed -> evicted pool & re-probing Riyadh (-RUH) IPv4")
              } else if (curNetHandle != -1L && lastObservedNonVpnNetHandle == -1L) {
                  lastObservedNonVpnNetHandle = curNetHandle
              }
              if ((nowRt - lastSocketTouchRealtime) >= 3_800L && apiInFlightIds.isEmpty()) {
                  lastSocketTouchRealtime = nowRt
                  try {
                      val t0 = System.nanoTime()
                      val warmReq = Request.Builder().url("https://gateway.saned.io/").head()
                          .header("User-Agent", "okhttp/5.1.0")
                          .build()
                      httpClient.newCall(warmReq).execute().use { warmResp ->
                          val warmRtt = (System.nanoTime() - t0) / 1_000_000L
                          val cfRay = warmResp.header("cf-ray") ?: ""
                          val pop = cfRay.substringAfterLast("-", "").uppercase()
                          val vpnActive = isVpnTransportActive(ctx)
                          if (pop.isNotEmpty() && pop != lastObservedCfPop) {
                              lastObservedCfPop = pop
                              DiagnosticLogger.logStep("EdgeRoute", "Keep-alive gateway.saned.io -> POP -$pop (cfRay=$cfRay, rtt=${warmRtt}ms, vpnActive=$vpnActive, ver=A17_V9)")
                          }
                          // Never disturb an active Riyadh (-RUH) connection! Only probe when POP is NOT RUH.
                          val needRuhProbe = pop.isNotEmpty() && pop != "RUH"
                          if (needRuhProbe && (nowRt - lastEdgeProbeRt) > 20_000L) {
                              lastEdgeProbeRt = nowRt
                              val (bestIps, bestPop) = probeBestRiyadhEdgeIps("gateway.saned.io", ctx)
                              val gulfPops = setOf("RUH", "JED", "DMM", "KWI", "BAH", "DXB", "MCT")
                              if (bestIps.isNotEmpty() && bestPop in gulfPops) {
                                  val nextIps = bestIps.map { it.hostAddress }
                                  pinnedSanedEdgeAddrs = bestIps
                                  try { httpClient.connectionPool.evictAll() } catch (_: Throwable) {}
                                  try {
                                      val reWarmReq = Request.Builder().url("https://gateway.saned.io/").head()
                                          .header("User-Agent", "okhttp/5.1.0")
                                          .build()
                                      val rt0 = System.nanoTime()
                                      httpClient.newCall(reWarmReq).execute().use { rw ->
                                          val rwRtt = (System.nanoTime() - rt0) / 1_000_000L
                                          val rwRay = rw.header("cf-ray") ?: ""
                                          val rwPop = rwRay.substringAfterLast("-", "").uppercase()
                                          if (rwPop.isNotEmpty()) lastObservedCfPop = rwPop
                                          DiagnosticLogger.logStep("EdgeRoute", "Re-pinned IPv4 $nextIps -> POP -$rwPop (rtt=${rwRtt}ms, vpnActive=$vpnActive)")
                                      }
                                  } catch (_: Throwable) {}
                              }
                          }
                      }
                  } catch (_: Throwable) {}
              }
              // Do not scan historical SQLite DB in the 2.5s loop so old orders never shuffle active orders
          }
      } catch (t: Throwable) {
          DiagnosticLogger.logError("BootstrapLoop", "Error in background loop iteration", t)
      }
      try { Thread.sleep(2500) } catch (_: Throwable) { break }
  }
        }.apply {
  isDaemon = true
  name = "Saned-Bootstrap-Lb11"
  start()
        }
    }

    internal val startedActivityCount = AtomicInteger(0)

    internal fun registerActivityCallbacksOnApp(app: Application) {
        if (!isLifecycleCallbacksRegistered.compareAndSet(false, true)) return
        mainHandler.post {
  try {
      app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
          override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {
              if (activity.packageName == "net.jahez.fleets") {
                  currentActivity = activity
                  applyMaxRefreshRateIfLite(activity)
              }
          }
          override fun onActivityStarted(activity: Activity) {
              if (activity.packageName == "net.jahez.fleets") {
                  currentActivity = activity
                  if (activity.javaClass.name != Native.safeE()) {
                      startedActivityCount.incrementAndGet()
                  }
              }
          }
          override fun onActivityResumed(activity: Activity) {
                    try { scheduleCustomerMapPinCheck(activity) } catch (_: Throwable) {}
              if (activity.packageName == "net.jahez.fleets") {
                  currentActivity = activity
                  applyMaxRefreshRateIfLite(activity)
                  attachFloatingOverlayToActivity(activity)
                  reattachHoldPillToActivity(activity)
              }
          }
          override fun onActivityPaused(activity: Activity) {}
          override fun onActivityStopped(activity: Activity) {
              if (activity.packageName == "net.jahez.fleets") {
                  if (activity.javaClass.name != Native.safeE()) {
                      startedActivityCount.updateAndGet { (it - 1).coerceAtLeast(0) }
                  }
              }
          }
          override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
          override fun onActivityDestroyed(activity: Activity) {}
      })
      DiagnosticLogger.logStep("OrderInterceptor", "Registered Lji0 ActivityLifecycleCallbacks")
  } catch (t: Throwable) {
      DiagnosticLogger.logError("OrderInterceptor", "Failed registering ActivityLifecycleCallbacks", t)
  }
        }
    }

    internal fun scanExistingActivitiesInActivityThread() {
        try {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null) ?: return
            val mActivitiesField = atClass.getDeclaredField("mActivities").apply { isAccessible = true }
            val activitiesMap = mActivitiesField.get(currentAt) as? Map<*, *> ?: return
            for (record in activitiesMap.values) {
                if (record == null) continue
                val actField = record.javaClass.getDeclaredField("activity").apply { isAccessible = true }
                val pausedField = record.javaClass.getDeclaredField("paused").apply { isAccessible = true }
                val act = actField.get(record) as? Activity ?: continue
                val isPaused = pausedField.getBoolean(record)
                if (!isPaused && act.packageName == "net.jahez.fleets") {
                    if (currentActivity !== act) {
                        currentActivity = act
                        mainHandler.post { onActivityResumed(act) }
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    fun initAppContext(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext ?: context
        appContext = app
        DiagnosticLogger.cachedContext = app
        DiagnosticLogger.installCrashHandler(DiagnosticLogger.xposedModule, "initAppContext")
        DiagnosticLogger.logStep("OrderInterceptor", "initAppContext initialized (${app.javaClass.name})")

        try {
  val filter = IntentFilter().apply {
      addAction("dev.saned.assistant.SETTINGS_UPDATE")
      addAction("dev.saned.assistant.ACTION_PING")
      addAction("dev.saned.assistant.ACTION_TEST_API")
      addAction("dev.saned.assistant.ACTION_SIMULATE_ORDER")
      addAction("dev.saned.assistant.ACTION_FORCE_STOP_SANED")
      addAction("dev.saned.assistant.ACTION_CLEAR_TOKEN")
      addAction("dev.saned.assistant.ACTION_CLEAR_ORDERS")
      addAction("dev.saned.assistant.ACTION_DELETE_ORDER")
      addAction("dev.saned.assistant.ACTION_REFRESH_ORDER_DETAILS")
      addAction("dev.saned.assistant.ACTION_FORCE_ACCEPT_ORDER")
  }
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      app.registerReceiver(settingsReceiver, filter, Context.RECEIVER_EXPORTED)
  } else {
      app.registerReceiver(settingsReceiver, filter)
  }
        } catch (t: Throwable) {
  DiagnosticLogger.logError("initAppContext", "Failed registering settingsReceiver", t)
        }

        syncSettings(app.contentResolver)
        LocationEngine.syncLocationSettings()
        DeviceSpoofer.syncSettings()
        LocationEngine.seedLocationManager(app)
        if (isMasterRunning) acquireWakeLock(app)
        (app as? Application)?.let { registerActivityCallbacksOnApp(it) }
    }



















    @Volatile var cachedLanguage: String = "en"
    @Volatile internal var cachedEncPrefs: SharedPreferences? = null
    internal val tokenDiagLastLoggedMap = ConcurrentHashMap<String, Long>()




    /**
     * Zero-Tink Pure-AndroidKeyStore Decryptor for ENCRYPTED_SANED_PREFERENCES.xml:
     * Unwraps __androidx_security_crypto_encrypted_prefs_value_keyset__ using AndroidKeyStore's
     * "_androidx_security_master_key_" via AES/GCM/NoPadding, extracts the 32-byte AES-256-GCM subkey,
     * and decrypts preference values directly without relying on R8-obfuscated Tink protobuf reflection!
     */





    internal val isIncomingDispatchHooked = AtomicBoolean(false)

    internal fun hookIncomingDispatchActivity(module: XposedModule, classLoader: ClassLoader) {
        if (!isIncomingDispatchHooked.compareAndSet(false, true)) return
        try {
            val actClsName = Native.safeE()
            if (actClsName.isEmpty()) return
            val actCls = classLoader.loadClass(actClsName)
            val mOnCreate = actCls.getDeclaredMethod("onCreate", android.os.Bundle::class.java)
            module.hook(mOnCreate).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val act = chain.thisObject as? Activity
                    var reqId = 0
                    // 1. Fire 0.0ms order extraction & API accept BEFORE chain.proceed() (before UI & Map inflation!)
                    if (act != null) {
                        try {
                            currentActivity = act
                            initAppContext(act.applicationContext)
                            reqId = onActivityPreCreated(act)
                        } catch (t: Throwable) {
                            DiagnosticLogger.logError("IncomingDispatchActivity", "Error in pre-onCreate hook", t)
                        }
                    }
                    val res = chain.proceed()
                    // 2. Post-onCreate: silence tone, close if already accepted, or run rapid UI/Reflection backup
                    if (act != null) {
                        try {
                            if (reqId == 0) reqId = onActivityPreCreated(act)
                            handlePostOrderActivityCreate(act, reqId)
                        } catch (t: Throwable) {
                            DiagnosticLogger.logError("IncomingDispatchActivity", "Error in post-onCreate hook", t)
                        }
                    }
                    return res
                }
            })
            DiagnosticLogger.logStep("OrderInterceptor", "Hooked $actClsName.onCreate (0.0ms pre-proceed + post-proceed)")
        } catch (t: Throwable) {
            isIncomingDispatchHooked.set(false)
            DiagnosticLogger.logError("OrderInterceptor", "Failed hooking IncomingDispatchActivity", t)
        }
    }

    fun hook(module: XposedModule, classLoader: ClassLoader) {
        activeModule = module
        try { hookFirebase(module, classLoader) } catch (t: Throwable) { DiagnosticLogger.logError("hookFirebase", "Error", t) }
        try { hookIncomingDispatchActivity(module, classLoader) } catch (t: Throwable) { DiagnosticLogger.logError("hookIncomingDispatchActivity", "Error", t) }
        try { hookInstrumentation(module) } catch (t: Throwable) { DiagnosticLogger.logError("hookInstrumentation", "Error", t) }
        try { hookCipher(module) } catch (t: Throwable) { DiagnosticLogger.logError("hookCipher", "Error", t) }
        try { hookOkHttp(module, classLoader) } catch (t: Throwable) { DiagnosticLogger.logError("hookOkHttp", "Error", t) }
        // Old heavy hooks remain disabled to prevent ANR / navigation drops.
        // Lightweight read-only, rate-limited spy logs ONLY 401/403 HTTP codes and SANED_PREFERENCES.clear().
        if (BuildConfig.ENABLE_LOG_SPY) {
            try { hookLiteLogoutSpy(module) } catch (_: Throwable) {}
        }
        try { hookPassiveHttpHeaderBuilders(module, classLoader) } catch (t: Throwable) { DiagnosticLogger.logError("hookPassiveHeaders", "Error", t) }
        try { hookSharedPreferences(module, classLoader) } catch (t: Throwable) {}
        try { hookSanedLiteMode(module, classLoader) } catch (_: Throwable) {}
        try { hookCustomerMapMarkers(module, classLoader) } catch (t: Throwable) { DiagnosticLogger.logWarn("MapCustomerPin", "hookCustomerMapMarkers failed: ${t.javaClass.simpleName}: ${t.message}") }
        // hookJsonConstructors disabled to match SanedAssistant-98 (zero FCM JSONObject overhead & no Firebase JsonJwt interference)
        isOkHttpHooked = true
    }

    internal fun hookPassiveHttpHeaderBuilders(module: XposedModule, classLoader: ClassLoader) {
        var hookedCount = 0
        val headerHooker = object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                try {
                    val k = (chain.args.getOrNull(0) as? String)?.trim() ?: ""
                    val v = (chain.args.getOrNull(1) as? String)?.trim() ?: ""
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        cachedHeaders[k] = v
                        if (k.equals("Authorization", ignoreCase = true) ||
                            k.contains("token", ignoreCase = true) ||
                            v.startsWith("Bearer ", ignoreCase = true) ||
                            v.startsWith("eyJ")
                        ) {
                            val prev = cachedAuthToken
                            checkAndSetToken(v, k)
                            if (cachedAuthToken.isNotEmpty() && cachedAuthToken != prev) {
                                DiagnosticLogger.logStep("HttpHeaderHook", "Captured live Bearer token from $k (len=${cachedAuthToken.length})")
                            }
                        } else if (k.equals("x-unique-Identifier", ignoreCase = true)) {
                            if (v != capturedDriverCipherB64) {
                                capturedDriverCipherB64 = v
                                persistDriverCipher(v)
                            }
                        } else if (k.equals("Accept-Language", ignoreCase = true)) {
                            cachedLanguage = v
                        }
                    } else if (chain.args.size == 1) {
                        val line = (chain.args.getOrNull(0) as? String)?.trim() ?: ""
                        if (line.startsWith("Authorization:", ignoreCase = true)) {
                            val vPart = line.substringAfter(":").trim()
                            if (vPart.isNotEmpty()) checkAndSetToken(vPart, "Authorization")
                        }
                    }
                } catch (_: Throwable) {}
                return chain.proceed()
            }
        }
        val targets = listOf(
            "okhttp3.Headers\$Builder" to setOf("add", "set", "addUnsafeNonAscii"),
            "okhttp3.Request\$Builder" to setOf("header", "addHeader"),
            "java.net.URLConnection" to setOf("setRequestProperty", "addRequestProperty")
        )
        for ((clsName, methodNames) in targets) {
            try {
                val cls = try { Class.forName(clsName, false, classLoader) } catch (_: Throwable) { Class.forName(clsName) }
                for (m in cls.declaredMethods) {
                    if (m.name in methodNames && m.parameterTypes.size == 2 &&
                        m.parameterTypes[0] == String::class.java && m.parameterTypes[1] == String::class.java
                    ) {
                        module.hook(m).intercept(headerHooker)
                        hookedCount++
                    }
                }
            } catch (_: Throwable) {}
        }
        DiagnosticLogger.logStep("OrderInterceptor", "Hooked passive HTTP header builders ($hookedCount methods)")
    }

    internal fun hookOkHttp(module: XposedModule, classLoader: ClassLoader): Int {
        var hooksInstalled = 0

        // Hook OkHttpClient.newCall(Request)
        try {
            val clientClass = Class.forName("okhttp3.OkHttpClient", false, classLoader)
            for (m in clientClass.declaredMethods) {
                if (m.name == "newCall" && m.parameterTypes.size == 1) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val rawObj = chain.thisObject
                            if (rawObj != null && rawObj !== httpClient) {
                                if (capturedRawAppHttpClient == null) {
                                    DiagnosticLogger.logStep("AppOkHttp", "Captured live Jahez OkHttpClient in newCall: ${rawObj.javaClass.name}")
                                }
                                capturedRawAppHttpClient = rawObj
                            }
                            val client = rawObj as? OkHttpClient
                            if (client != null && client !== httpClient) {
                                capturedAppHttpClient = client
                            }
                            val req = chain.args.getOrNull(0)
                            if (req != null) {
                                captureRequestMetadata(req)
                            }
                            return chain.proceed()
                        }
                    })
                    hooksInstalled++
                }
            }
        } catch (_: Throwable) {}

        // Hook RealCall execution bottlenecks & async enqueue
        val realCallClasses = listOf(
            "okhttp3.internal.connection.RealCall",
            "okhttp3.RealCall"
        )
        for (clsName in realCallClasses) {
            try {
                val cls = Class.forName(clsName, false, classLoader)
                for (m in cls.declaredMethods) {
                    if (m.name == "execute" && m.parameterTypes.isEmpty()) {
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                try { captureRawClientFromCall(chain.thisObject) } catch (_: Throwable) {}
                                val resp = chain.proceed()
                                if (resp != null) {
                                    try { processHttpResponse(resp) } catch (_: Throwable) {}
                                }
                                return resp
                            }
                        })
                        hooksInstalled++
                    }
                    if (m.name == "enqueue" && m.parameterTypes.size == 1) {
                        try {
                            val callbackClass = Class.forName("okhttp3.Callback", false, classLoader)
                            module.hook(m).intercept(object : XposedInterface.Hooker {
                                override fun intercept(chain: XposedInterface.Chain): Any? {
                                    try {
                                        val callObj = chain.thisObject
                                        captureRawClientFromCall(callObj)
                                        val mReq = callObj.javaClass.getMethod("request")
                                        val req = mReq.invoke(callObj)
                                        if (req != null) captureRequestMetadata(req)
                                    } catch (_: Throwable) {}

                                    val originalCb = chain.args.getOrNull(0)
                                    if (originalCb != null) {
                                        val proxyCb = Proxy.newProxyInstance(classLoader, arrayOf(callbackClass)) { proxy, method, args ->
                                            when (method.name) {
                                                "equals" -> proxy === args?.getOrNull(0)
                                                "hashCode" -> System.identityHashCode(proxy)
                                                "toString" -> originalCb.toString()
                                                else -> {
                                                    if (method.name == "onResponse" && args != null && args.size >= 2) {
                                                        val resp = args[1]
                                                        if (resp != null) {
                                                            try { processHttpResponse(resp) } catch (_: Throwable) {}
                                                        }
                                                    }
                                                    method.invoke(originalCb, *(args ?: emptyArray()))
                                                }
                                            }
                                        }
                                        return chain.proceed(arrayOf(proxyCb))
                                    }
                                    return chain.proceed()
                                }
                            })
                            hooksInstalled++
                        } catch (_: Throwable) {}
                    }
                    if (m.name.startsWith("getResponseWithInterceptorChain")) {
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                val resp = chain.proceed()
                                if (resp != null) {
                                    try { processHttpResponse(resp) } catch (_: Throwable) {}
                                }
                                return resp
                            }
                        })
                        hooksInstalled++
                    }
                }
            } catch (_: Throwable) {}
        }

        // Hook RealInterceptorChain.proceed(Request)
        try {
            val chainClass = Class.forName("okhttp3.internal.http.RealInterceptorChain", false, classLoader)
            for (m in chainClass.declaredMethods) {
                if (m.name == "proceed" && m.parameterTypes.size == 1) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val req = chain.args.getOrNull(0)
                            if (req != null) captureRequestMetadata(req)
                            val resp = chain.proceed()
                            if (resp != null) {
                                try { processHttpResponse(resp) } catch (_: Throwable) {}
                            }
                            return resp
                        }
                    })
                    hooksInstalled++
                }
            }
        } catch (_: Throwable) {}

        // Hook OkHttpClient.build()
        try {
            val builderClass = Class.forName("okhttp3.OkHttpClient" + '$' + "Builder", false, classLoader)
            val interceptorClass = Class.forName("okhttp3.Interceptor", false, classLoader)
            val mBuild = builderClass.getDeclaredMethod("build")

            module.hook(mBuild).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val builder = chain.thisObject
                    try {
                        val mInterceptors = builder.javaClass.getMethod("interceptors")
                        val list = mInterceptors.invoke(builder) as? MutableList<Any>
                        if (list != null) {
                            val interceptorProxy = Proxy.newProxyInstance(classLoader, arrayOf(interceptorClass)) { proxy, method, args ->
                                when (method.name) {
                                    "equals" -> proxy === args?.getOrNull(0)
                                    "hashCode" -> System.identityHashCode(proxy)
                                    "toString" -> "SanedOkHttpInterceptor"
                                    "intercept" -> {
                                        if (args != null && args.isNotEmpty()) {
                                            val chainObj = args[0]
                                            val requestMethod = chainObj.javaClass.getMethod("request")
                                            val request = requestMethod.invoke(chainObj)
                                            captureRequestMetadata(request)

                                            val proceedMethod = chainObj.javaClass.getMethod("proceed", request.javaClass)
                                            val response = proceedMethod.invoke(chainObj, request)
                                            if (response != null) {
                                                try { processHttpResponse(response) } catch (_: Throwable) {}
                                            }
                                            response
                                        } else {
                                            null
                                        }
                                    }
                                    else -> null
                                }
                            }
                            if (!list.contains(interceptorProxy)) {
                                list.add(0, interceptorProxy)
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
            hooksInstalled++
        } catch (_: Throwable) {}

        return hooksInstalled
    }

    internal fun captureRequestMetadata(request: Any) {
        try {
            httpRequestsCount.incrementAndGet()
            val urlMethod = request.javaClass.getMethod("url")
            val url = urlMethod.invoke(request).toString()
            lastInterceptedUrl = url

            if (url.startsWith("http")) {
                val uri = java.net.URI(url)
                cachedApiHost = "${uri.scheme}://${uri.host}"
                persistHost(cachedApiHost)

                val lowerUrl = url.lowercase()
                if (lowerUrl.contains("order") || lowerUrl.contains("fleet") || lowerUrl.contains("dispatch")) {
                    if (!lowerUrl.contains("/accept") && !lowerUrl.contains("/reject")) {
                        lastOrdersListUrl = url
                    }
                }
            }

            val headersMethod = request.javaClass.getMethod("headers")
            val headersObj = headersMethod.invoke(request)
            try {
                val sizeMethod = headersObj.javaClass.getMethod("size")
                val nameMethod = headersObj.javaClass.getMethod("name", Int::class.javaPrimitiveType)
                val valMethod = headersObj.javaClass.getMethod("value", Int::class.javaPrimitiveType)
                val count = sizeMethod.invoke(headersObj) as Int
                for (i in 0 until count) {
                    val hName = nameMethod.invoke(headersObj, i) as String
                    val hVal = valMethod.invoke(headersObj, i) as String
                    cachedHeaders[hName] = hVal
                    if (hName.equals("Authorization", ignoreCase = true) || hName.contains("token", ignoreCase = true)) {
                        checkAndSetToken(hVal, hName)
                    } else if (hName.equals("x-unique-Identifier", ignoreCase = true) && hVal.isNotBlank()) {
                        val cleanC = hVal.trim()
                        if (cleanC != capturedDriverCipherB64) {
                            capturedDriverCipherB64 = cleanC
                            persistDriverCipher(cleanC)
                        }
                    }
                }
            } catch (_: Throwable) {
                val getMethod = headersObj.javaClass.getMethod("get", String::class.java)
                val auth = getMethod.invoke(headersObj, "Authorization") as? String
                if (!auth.isNullOrEmpty()) {
                    checkAndSetToken(auth, "Authorization")
                }
                val cookie = getMethod.invoke(headersObj, "Cookie") as? String
                if (!cookie.isNullOrEmpty()) cachedHeaders["Cookie"] = cookie
                val userAgent = getMethod.invoke(headersObj, "User-Agent") as? String
                if (!userAgent.isNullOrEmpty()) cachedHeaders["User-Agent"] = userAgent
            }
        } catch (_: Throwable) {}
    }

    internal fun hookWebSocket(module: XposedModule, classLoader: ClassLoader) {
        try {
            val listenerClass = Class.forName("okhttp3.WebSocketListener", false, classLoader)
            for (m in listenerClass.methods) {
                if (m.name == "onMessage") {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            for (arg in chain.args) {
                                when (arg) {
                                    is String -> if (arg.isNotEmpty()) findAndParseEmbeddedJson(arg, "WebSocket ⚡")
                                    is ByteArray -> if (arg.isNotEmpty()) findAndParseEmbeddedJson(String(arg, Charsets.UTF_8), "WebSocket (Binary) ⚡")
                                    else -> {
                                        try {
                                            val utf8Method = arg?.javaClass?.getMethod("utf8")
                                            val text = utf8Method?.invoke(arg) as? String
                                            if (!text.isNullOrEmpty()) findAndParseEmbeddedJson(text, "WebSocket (ByteString) ⚡")
                                        } catch (_: Throwable) {}
                                    }
                                }
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}

        try {
            val realWsClass = Class.forName("okhttp3.internal.ws.RealWebSocket", false, classLoader)
            for (m in realWsClass.declaredMethods) {
                if (m.name == "onReadMessage") {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            for (arg in chain.args) {
                                if (arg is String && arg.isNotEmpty()) {
                                    findAndParseEmbeddedJson(arg, "WebSocket ⚡")
                                }
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun hookSharedPreferences(module: XposedModule, classLoader: ClassLoader) {
        try {
            val editorClass = Class.forName("android.content.SharedPreferences\$Editor")
            for (m in editorClass.declaredMethods) {
                if (m.name == "putString") {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val key = chain.args.getOrNull(0) as? String
                            val value = chain.args.getOrNull(1) as? String
                            if (key != null && !key.startsWith("jdrv_") && key != "cached_jahez_auth_token") {
                                checkAndSetToken(value, key)
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}

        try {
            val spImplClass = Class.forName("android.app.SharedPreferencesImpl")
            for (m in spImplClass.declaredMethods) {
                if (m.name == "getString" && m.parameterTypes.size == 2) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val result = chain.proceed()
                            val key = chain.args.getOrNull(0) as? String
                            val s = result as? String
                            if (key != null && !key.startsWith("jdrv_") && key != "cached_jahez_auth_token") {
                                checkAndSetToken(s, key)
                            }
                            return result
                        }
                    })
                }
            }
        } catch (_: Throwable) {}
    }

    internal val isInstrumentationHooked = AtomicBoolean(false)

    /**
     * Matches Lfs0.d, Lfs0.c, Lfs0.e, and Lfs0$b in SanedAssistant-98-7bac1ec.apk:
     * Intercepts Instrumentation.execStartActivity to:
     * 1. BLOCK opening IncomingDispatchActivity if the order was already handled in background and stay_in_background_v2 is enabled.
     * 2. Strip Intent.FLAG_ACTIVITY_CLEAR_TASK (0x8000) via Lfs0.e so MainActivity stays alive in the task stack.
     */
    internal fun hookInstrumentation(module: XposedModule) {
        if (!isInstrumentationHooked.compareAndSet(false, true)) return
        try {
  val instClass = Class.forName("android.app.Instrumentation")
  var count = 0
  for (m in instClass.declaredMethods) {
      if (m.name == "execStartActivity") {
          val paramTypes = m.parameterTypes
          val intentIdx = paramTypes.indexOfFirst { it == Intent::class.java }
          val activityIdx = paramTypes.indexOfFirst { it.name == "android.app.Activity" }
          if (intentIdx >= 0 && activityIdx >= 0) {
              module.hook(m).intercept(object : XposedInterface.Hooker {
                  override fun intercept(chain: XposedInterface.Chain): Any? {
                      try {
                          val intent = chain.args.getOrNull(intentIdx) as? Intent
                          if (intent != null) {
                              val callerObj = chain.args.getOrNull(activityIdx)
                              val orderIdInt = extractExactOrderIdFromIntent(intent)
                              if (orderIdInt != 0 && !handledOrdersMap.containsKey(orderIdInt)) {
                                  // Fire 0.0ms order acceptance right inside execStartActivity BEFORE system_server even launches IncomingDispatchActivity!
                                  val actContext = (callerObj as? Activity) ?: currentActivity
                                  if (actContext != null) {
                                      try { extractAndProcessOrderFromIntent(intent, actContext) } catch (_: Throwable) {}
                                  }
                              }
                              val targetCls = intent.component?.className ?: ""
                              val isDispatchIntent = orderIdInt != 0 || targetCls.contains("IncomingDispatch", ignoreCase = true)
                              if (isDispatchIntent) {
                                  val curFlags = intent.flags
                                  if ((curFlags and Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0) {
                                      intent.flags = curFlags and Intent.FLAG_ACTIVITY_CLEAR_TASK.inv()
                                  }
                              }
                              if (orderIdInt != 0 && !isDryRun) {
                                  val entry = handledOrdersMap[orderIdInt]
                                  if (entry != null && (SystemClock.elapsedRealtime() - entry.timestampRealtime) <= 60_000L) {
                                      if (entry.decision == "REJECT") return null
                                      if (entry.decision == "ACCEPT") {
                                          if (apiConfirmedAcceptIds.contains(orderIdInt)) return null
                                          if (apiInFlightIds.contains(orderIdInt)) {
                                              val maxWaitMs = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) 420L else 700L
                                              val waitStart = SystemClock.elapsedRealtime()
                                              while ((SystemClock.elapsedRealtime() - waitStart) < maxWaitMs) {
                                                  if (apiConfirmedAcceptIds.contains(orderIdInt)) return null
                                                  if (!apiInFlightIds.contains(orderIdInt)) break
                                                  try { Thread.sleep(15L) } catch (_: Throwable) { break }
                                              }
                                              if (apiConfirmedAcceptIds.contains(orderIdInt)) return null
                                          }
                                      }
                                  }
                              }
                          }
                      } catch (_: Throwable) {}
                      return chain.proceed()
                  }
              })
              count++
          }
      }
  }
  DiagnosticLogger.logStep("OrderInterceptor", "Hooked Instrumentation.execStartActivity ($count overloads)")
        } catch (t: Throwable) {
  DiagnosticLogger.logError("hookInstrumentation", "Failed hooking Instrumentation", t)
        }
    }

    internal val hookedFcmClasses = ConcurrentHashMap.newKeySet<String>()

    /**
     * Matches Ls90.f, Ls90.e, Ls90.g, Ls90.b, and Ls90$a in SanedAssistant-98-7bac1ec.apk:
     * Hooks SanedFCMNotificationHandler (Native.d()), extracts order fields via Ldy1 (Native.l()),
     * and suppresses chain.proceed() (returns null) when an order is auto-rejected (not dry-run).
     */
    internal val recentFcmHandledRt = ConcurrentHashMap<String, Long>()

    private fun shouldProcessFcmOnce(dataMap: Map<*, *>): Boolean {
        val now = SystemClock.elapsedRealtime()
        val msgId = (dataMap["google.message_id"] as? String)?.trim().orEmpty()
        val reqKey = CACHED_FCM_KEYS.firstOrNull() ?: "requestId"
        val reqId = (dataMap[reqKey] as? String)?.trim().orEmpty()
        val dedupeKey = when {
            reqId.isNotEmpty() -> "r:$reqId"
            msgId.isNotEmpty() -> "m:$msgId"
            else -> return true
        }
        val prev = recentFcmHandledRt.put(dedupeKey, now)
        if (recentFcmHandledRt.size > 128) {
            val cutoff = now - 15_000L
            val it = recentFcmHandledRt.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value < cutoff) it.remove()
            }
        }
        return prev == null || (now - prev) > 5_000L
    }

    private fun hookFcmClassInternal(module: XposedModule, fmsClass: Class<*>): Pair<Int, Int> {
        var remoteMsgCount = 0
        var intentCount = 0
        for (m in fmsClass.declaredMethods) {
            if (m.parameterCount != 1 || java.lang.reflect.Modifier.isStatic(m.modifiers)) continue
            val paramCls = m.parameterTypes[0]
            if (paramCls == android.content.Intent::class.java) {
                try {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            var decisionAction = ""
                            try {
                                val thisObj = chain.thisObject
                                if (thisObj != null) {
                                    val subCls = thisObj.javaClass
                                    if (subCls !== fmsClass && hookedFcmClasses.add(subCls.name)) {
                                        val (rm, ic) = hookFcmClassInternal(module, subCls)
                                        if (rm + ic > 0) {
                                            DiagnosticLogger.logStep("OrderInterceptor", "Dynamically hooked FCM subclass ${subCls.name} (remoteMsg=$rm, intent=$ic)")
                                        }
                                    }
                                    if (thisObj is Context) initAppContext(thisObj.applicationContext)
                                }
                                val intent = chain.args.getOrNull(0) as? android.content.Intent
                                val extras = intent?.extras
                                if (extras != null && !extras.isEmpty) {
                                    val dataMap = HashMap<String, String>(extras.size())
                                    for (k in extras.keySet()) {
                                        val v = extras.get(k) ?: continue
                                        dataMap[k] = v.toString()
                                    }
                                    val reqKey = CACHED_FCM_KEYS.firstOrNull() ?: "requestId"
                                    if ((dataMap.containsKey(reqKey) ||
                                        dataMap.containsKey("dispatchPickupLat") ||
                                        dataMap.containsKey("dispatchId")) &&
                                        shouldProcessFcmOnce(dataMap)
                                    ) {
                                        decisionAction = processFcmMapWithLs90(dataMap)
                                    }
                                }
                            } catch (t: Throwable) {
                                DiagnosticLogger.logError("FCM", "Error in FCM Intent hook", t)
                            }
                            if (decisionAction == "REJECT" && !isDryRun) return null
                            return chain.proceed()
                        }
                    })
                    intentCount++
                } catch (_: Throwable) {}
                continue
            }
            val hasMapGetter = paramCls.methods.any { it.parameterCount == 0 && Map::class.java.isAssignableFrom(it.returnType) }
            if (!hasMapGetter) continue
            try {
                module.hook(m).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        var decisionAction = ""
                        try {
                            val svc = chain.thisObject as? Context
                            if (svc != null) initAppContext(svc.applicationContext)
                            val remoteMessage = chain.args.getOrNull(0)
                            if (remoteMessage != null) {
                                val getDataMethod = cachedRemoteMsgGetDataMethod ?: remoteMessage.javaClass.methods.firstOrNull {
                                    it.parameterCount == 0 && Map::class.java.isAssignableFrom(it.returnType)
                                }?.also { cachedRemoteMsgGetDataMethod = it }
                                val dataMap = getDataMethod?.invoke(remoteMessage) as? Map<*, *>
                                if (dataMap != null && dataMap.isNotEmpty() && shouldProcessFcmOnce(dataMap)) {
                                    decisionAction = processFcmMapWithLs90(dataMap)
                                }
                            }
                        } catch (t: Throwable) {
                            DiagnosticLogger.logError("FCM", "Error in FCM hook", t)
                        }
                        if (decisionAction == "REJECT" && !isDryRun) return null
                        return chain.proceed()
                    }
                })
                remoteMsgCount++
            } catch (_: Throwable) {}
        }
        return remoteMsgCount to intentCount
    }

    internal fun hookFirebase(module: XposedModule, classLoader: ClassLoader) {
        val candidates = LinkedHashSet<String>()
        val nativeCls = Native.safeD()
        if (nativeCls.isNotEmpty()) candidates.add(nativeCls)
        candidates.add("com.google.firebase.messaging.FirebaseMessagingService")
        candidates.add("com.google.firebase.messaging.EnhancedIntentService")
        candidates.add("net.saned.core.SanedFCMNotificationHandler")

        var totalHooks = 0
        for (clsName in candidates) {
            if (!hookedFcmClasses.add(clsName)) continue
            try {
                val fmsClass = Class.forName(clsName, false, classLoader)
                val (rmCount, intentCount) = hookFcmClassInternal(module, fmsClass)
                if (rmCount + intentCount > 0) {
                    totalHooks += rmCount + intentCount
                    DiagnosticLogger.logStep("OrderInterceptor", "Hooked FCM $clsName (remoteMsg=$rmCount, intent=$intentCount)")
                } else {
                    hookedFcmClasses.remove(clsName)
                }
            } catch (_: ClassNotFoundException) {
                hookedFcmClasses.remove(clsName)
            } catch (t: Throwable) {
                hookedFcmClasses.remove(clsName)
                DiagnosticLogger.logError("hookFirebase", "Failed hooking $clsName", t)
            }
        }
        if (totalHooks == 0) {
            DiagnosticLogger.logWarn("OrderInterceptor", "No FCM classes hooked (candidates=$candidates)")
        }
    }

    internal fun processFcmMapWithLs90(dataMap: Map<*, *>): String {
        val keys = CACHED_FCM_KEYS
        if (keys.size < 18) return ""
        val reqId = (dataMap[keys[0]] as? String)?.trim()?.toIntOrNull() ?: return ""
        if (reqId == 0) return ""
        fun mapDouble(k: String): Double = (dataMap[k] as? String)?.trim()?.toDoubleOrNull() ?: 0.0
        fun mapFirstStr(vararg ks: String): String {
            for (k in ks) { val v = (dataMap[k] as? String)?.trim(); if (!v.isNullOrEmpty()) return v }
            return ""
        }
        val pLat = mapDouble(keys[1]); val pLng = mapDouble(keys[2])
        val dLat = mapDouble(keys[3]); val dLng = mapDouble(keys[4])
        val delivPrice = mapDouble(keys[5]); val distVal = mapDouble(keys[7])
        val restName = mapFirstStr(keys[9], keys[10], keys[11], keys[12])
        val bonusAmt = mapFirstStr(keys[13], keys[14], keys[15]).toDoubleOrNull() ?: 0.0
        val fcmCashAmt = mapFirstStr("collectionAmount", "cashAmount", "cash_amount", "cod_amount").toDoubleOrNull() ?: 0.0
        val fcmFoodPrice = mapFirstStr("foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "subTotal", "collectionAmount").toDoubleOrNull() ?: fcmCashAmt
        val fcmPayMethod = mapFirstStr("paymentMethod", "payment_method", "paymentType", "type")
        val drvLat = LocationEngine.getEffectiveDriverLat()
                        val drvLng = LocationEngine.getEffectiveDriverLng()
        val calcRestDist = if (pLat != 0.0 && pLng != 0.0 && drvLat != 0.0 && drvLng != 0.0) LocationEngine.computeZoneRestaurantDistanceKm(pLat, pLng) else distVal
        val calcCustDist = if (pLat != 0.0 && pLng != 0.0 && dLat != 0.0 && dLng != 0.0) LocationEngine.calculateDistance(pLat, pLng, dLat, dLng) else 0.0
        val cleanPrice = kotlin.math.round((delivPrice + bonusAmt) * 100.0) / 100.0

        // FIRE ACCEPT/REJECT AT 0.0ms FIRST before any logging or string formatting!
        val decision = handleOrderViaApi(
            orderId = "#$reqId",
            price = cleanPrice,
            dist = calcRestDist,
            restaurant = restName,
            custDist = calcCustDist,
            cashAmt = fcmCashAmt,
            foodPrice = fcmFoodPrice,
            paymentMethod = fcmPayMethod,
            pickupLat = pLat,
            pickupLng = pLng,
            destLat = dLat,
            destLng = dLng,
            sourceChannel = "PUSH"
        )
        DiagnosticLogger.logStep(
            "OrderCatch",
            "FCM Push (Ls90) #$reqId caught -> decision=$decision | price=$cleanPrice (deliv=$delivPrice, bonus=$bonusAmt), restDist=${String.format(Locale.US, "%.2f", calcRestDist)}km (rawDist=$distVal), custDist=${String.format(Locale.US, "%.2f", calcCustDist)}km, store='$restName', foodPrice=$fcmFoodPrice, payMethod='$fcmPayMethod', keys=${dataMap.keys}"
        )
        DiagnosticLogger.logStep(
            "NavLog",
            "FCM Push Order #$reqId: pickup=($pLat,$pLng) -> customer=($dLat,$dLng) restDist=${String.format(Locale.US, "%.2f", calcRestDist)}km custDist=${String.format(Locale.US, "%.2f", calcCustDist)}km"
        )
        return decision
    }

    internal fun hookSQLite(module: XposedModule) {
        try {
            val dbClass = SQLiteDatabase::class.java
            for (m in dbClass.declaredMethods) {
                if (m.name in listOf("insert", "insertWithOnConflict", "insertOrThrow")) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            try {
                                val table = chain.args.getOrNull(0) as? String ?: ""
                                val values = chain.args.getOrNull(2) as? android.content.ContentValues
                                if (values != null && (table.contains("order", ignoreCase = true) || 
                                                       table.contains("trip", ignoreCase = true) || 
                                                       table.contains("dispatch", ignoreCase = true))) {
                                    val json = JSONObject()
                                    for (key in values.keySet()) {
                                        json.put(key, values.get(key))
                                    }
                                    extractAndProcessOrderJson(json, "SQLite ($table) 💾")
                                }
                            } catch (_: Throwable) {}
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * Proactive direct SQLite database scanner matching original app Lb11.f
     * Directly opens Jahez local SQLite/Room databases via SQLiteDatabase.openDatabase
     */
    // Matches Lnz.x(Cursor, int) in SanedAssistant-98-7bac1ec.apk
    internal fun cursorDoubleOrNull(cursor: Cursor, index: Int): Double? {
        if (index < 0 || index >= cursor.columnCount) return null
        return try {
            if (cursor.isNull(index)) null else cursor.getDouble(index)
        } catch (_: Throwable) { null }
    }

    // Matches Lnz.y(Cursor, int) in SanedAssistant-98-7bac1ec.apk
    internal fun cursorStringOrNull(cursor: Cursor, index: Int): String? {
        if (index < 0 || index >= cursor.columnCount) return null
        return try {
            if (cursor.isNull(index)) return null
            val s = cursor.getString(index)?.trim()
            if (s.isNullOrEmpty() || s == "null") null else s
        } catch (_: Throwable) { null }
    }

    fun normalizeOrderStatusDisplay(rawStatus: String): String {
        val u = rawStatus.trim().uppercase(Locale.US)
        return when {
            u.contains("DELIVERED") || u == "DELIVER" -> "Delivered"
            u.contains("COMPLETED") || u == "COMPLETE" -> "Completed"
            u.contains("PICKED") || u.contains("COLLECTED") -> "Picked Up"
            u.contains("ARRIVED") -> "Arrived"
            u.contains("WAY") || u.contains("PROGRESS") -> "In Progress"
            u.contains("ACCEPT") || u.contains("قبول") || u == "DISPATCHED" || u == "ASSIGNED" || u == "AUTO_DISPATCH" || u == "NEW_DISPATCH" -> "Accepted ✅"
            u.contains("CANCEL") -> "Cancelled"
            u.contains("REJECT") || u.contains("رفض") -> rawStatus
            u.contains("FAIL") || u.contains("MISSED") || u.contains("MANUAL") || u.contains("DRY") -> rawStatus
            rawStatus.isNotEmpty() -> rawStatus.lowercase(Locale.US).replaceFirstChar { it.uppercase() }
            else -> "Accepted ✅"
        }
    }

    fun isHistoricalOrActiveStatus(rawStatus: String): Boolean {
        val u = rawStatus.trim().uppercase(Locale.US)
        if (u.isEmpty()) return false
        // Note: "DISPATCHED" / "AUTO_DISPATCH" / "NEW_DISPATCH" is a NEW unaccepted order on /api/v1/dispatch/active and MUST be accepted!
        return u.contains("DELIVER") ||
               u.contains("COMPLET") ||
               u.contains("COLLECT") ||
               u.contains("PICKED") ||
               u.contains("ACCEPT") ||
               u.contains("ARRIV") ||
               u.contains("PROGRESS") ||
               u.contains("WAY") ||
               u.contains("CANCEL") ||
               u.contains("STARTED")
    }

    /**
     * Proactive direct SQLite database scanner matching original app Lb11.f & Lnz.w(Cursor):
     * Opens Jahez local SQLite/Room databases via SQLiteDatabase.openDatabase and reads both
     * active orders and old/delivered orders on login so they immediately appear in the Orders tab.
     */
    internal fun parseCursorRowWithLnzW(cursor: Cursor) {
        val colCount = cursor.columnCount
        if (colCount < 13) return
        val posIdDouble = cursorDoubleOrNull(cursor, 0)
        val posIdStr = cursorStringOrNull(cursor, 0)
        val posRef = cursorStringOrNull(cursor, 1)
        val posStatus = cursorStringOrNull(cursor, 2)
        val posRestAr = cursorStringOrNull(cursor, 3)
        val posRestEn = cursorStringOrNull(cursor, 4)
        val posCustName = cursorStringOrNull(cursor, 5)
        val posCustPhone = cursorStringOrNull(cursor, 6)
        val posPickupLat = cursorDoubleOrNull(cursor, 7) ?: 0.0
        val posPickupLng = cursorDoubleOrNull(cursor, 8) ?: 0.0
        val posDestLat = cursorDoubleOrNull(cursor, 9) ?: 0.0
        val posDestLng = cursorDoubleOrNull(cursor, 10) ?: 0.0
        val posDistKm = cursorDoubleOrNull(cursor, 11) ?: 0.0
        val posPrice = cursorDoubleOrNull(cursor, 12) ?: 0.0
        val posCash = cursorDoubleOrNull(cursor, 13) ?: 0.0
        val posCurrency = cursorStringOrNull(cursor, 14) ?: "SAR"
        val posPayMethod = cursorStringOrNull(cursor, 15) ?: ""

        val addrParts = mutableListOf<String>()
        for (cIdx in 16..minOf(27, colCount - 1)) {
            val part = cursorStringOrNull(cursor, cIdx)
            if (!part.isNullOrEmpty() && !part.startsWith("http")) {
                addrParts.add(part)
            }
        }
        val posAddr = addrParts.joinToString(", ")

        val idStr = when {
            posIdDouble != null && posIdDouble > 100.0 -> posIdDouble.toLong().toString()
            !posIdStr.isNullOrEmpty() && posIdStr.all { it.isDigit() } && posIdStr.length >= 3 -> posIdStr
            !posRef.isNullOrEmpty() && posRef.any { it.isDigit() } -> posRef
            else -> return
        }
        val rawRestFromCols = when {
            !posRestAr.isNullOrEmpty() && !posRestEn.isNullOrEmpty() && posRestAr != posRestEn && !posRestEn.equals("Jahez APP", ignoreCase = true) -> "$posRestEn - $posRestAr"
            !posRestAr.isNullOrEmpty() -> posRestAr
            !posRestEn.isNullOrEmpty() && !posRestEn.equals("Jahez APP", ignoreCase = true) -> posRestEn
            else -> ""
        }
        val refStrTmp = if (!posRef.isNullOrEmpty()) posRef else idStr
        val restName = rawRestFromCols.ifEmpty { vendorNameCache[idStr] ?: vendorNameCache[refStrTmp] ?: "" }
        if (restName.isNotEmpty()) {
            vendorNameCache[idStr] = restName
            if (refStrTmp.isNotEmpty()) vendorNameCache[refStrTmp] = restName
        }
        val refStr = if (!posRef.isNullOrEmpty()) posRef else idStr
        val rawStatus = posStatus ?: "Delivered"
        val cachedDetail = customerDetailsCache[idStr] ?: customerDetailsCache[refStr]
        val syncedPrev = synchronized(syncedOrdersCache) {
            syncedOrdersCache[refStr] ?: syncedOrdersCache[idStr]
        }
        val prevSyncedCash = syncedPrev?.optDouble("cashAmount", 0.0)?.takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val prevSyncedFood = syncedPrev?.optDouble("foodPrice", 0.0)?.takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val finalCustName = (posCustName ?: (if (posRestEn.equals("Jahez APP", ignoreCase = true)) posRestEn else null)) ?: cachedDetail?.first?.takeIf { it.isNotEmpty() } ?: syncedPrev?.optString("customerName", "") ?: ""
        val finalCustPhone = posCustPhone ?: cachedDetail?.second?.takeIf { it.isNotEmpty() } ?: syncedPrev?.optString("customerPhone", "") ?: ""
        val finalCash = when {
            posCash > 0.0 -> posCash
            (cachedDetail?.third ?: 0.0) > 0.0 -> cachedDetail!!.third
            prevSyncedCash > 0.0 -> prevSyncedCash
            else -> 0.0
        }
        val cachedFood = foodPriceCache[idStr] ?: foodPriceCache[refStr] ?: 0.0
        val effectiveFoodPrice = when {
            posCash > 0.0 -> posCash
            cachedFood > 0.0 -> cachedFood
            prevSyncedFood > 0.0 -> prevSyncedFood
            finalCash > 0.0 -> finalCash
            else -> 0.0
        }
        val effectivePayMethod = posPayMethod.ifEmpty {
            paymentMethodCache[idStr] ?: paymentMethodCache[refStr] ?: syncedPrev?.optString("paymentMethod", "") ?: ""
        }
        // Only treat as Cash on Delivery if paymentMethod indicates CASH/COD or if posCash > 0 and paymentMethod is not explicitly PREPAID/ONLINE
        val isExplicitlyPrepaid = effectivePayMethod.contains("PREPAID", ignoreCase = true) ||
            effectivePayMethod.contains("ONLINE", ignoreCase = true) ||
            effectivePayMethod.contains("CARD", ignoreCase = true) ||
            effectivePayMethod.contains("APPLE", ignoreCase = true) ||
            effectivePayMethod.contains("MADA", ignoreCase = true) ||
            effectivePayMethod.contains("WALLET", ignoreCase = true) ||
            effectivePayMethod.contains("STC", ignoreCase = true)
        val effectiveCash = if (isExplicitlyPrepaid && posCash <= 0.0) 0.0 else finalCash

        if (effectiveFoodPrice > 0.0 || finalCustPhone.isNotEmpty() || finalCustName.isNotEmpty()) {
            customerDetailsCache[idStr] = Triple(finalCustName, finalCustPhone, effectiveFoodPrice)
            if (refStr.isNotEmpty()) customerDetailsCache[refStr] = Triple(finalCustName, finalCustPhone, effectiveFoodPrice)
        }
        cacheOrderPayment(idStr, effectiveFoodPrice, effectiveCash, effectivePayMethod)
        if (refStr.isNotEmpty()) cacheOrderPayment(refStr, effectiveFoodPrice, effectiveCash, effectivePayMethod)

        cacheOrderCoords(idStr, posPickupLat, posPickupLng, posDestLat, posDestLng)
        if (refStr.isNotEmpty()) cacheOrderCoords(refStr, posPickupLat, posPickupLng, posDestLat, posDestLng)
        val cachedC = getCachedCoords(idStr) ?: getCachedCoords(refStr)
        val effPickupLat = if (posPickupLat != 0.0) posPickupLat else (cachedC?.getOrNull(0) ?: 0.0)
        val effPickupLng = if (posPickupLng != 0.0) posPickupLng else (cachedC?.getOrNull(1) ?: 0.0)
        val effDestLat = if (posDestLat != 0.0) posDestLat else (cachedC?.getOrNull(2) ?: 0.0)
        val effDestLng = if (posDestLng != 0.0) posDestLng else (cachedC?.getOrNull(3) ?: 0.0)

        var calcDist = posDistKm
        if (calcDist == 0.0 && effPickupLat != 0.0 && effPickupLng != 0.0) {
            val drvLat = LocationEngine.getEffectiveDriverLat()
                        val drvLng = LocationEngine.getEffectiveDriverLng()
            if (drvLat != 0.0 && drvLng != 0.0) {
                calcDist = LocationEngine.computeZoneRestaurantDistanceKm(effPickupLat, effPickupLng)
            }
        }
        var calcCustDist = 0.0
        if (effPickupLat != 0.0 && effPickupLng != 0.0 && effDestLat != 0.0 && effDestLng != 0.0) {
            calcCustDist = LocationEngine.calculateDistance(effPickupLat, effPickupLng, effDestLat, effDestLng)
        }

        val navSig = "$idStr:$rawStatus:${String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", effPickupLat, effPickupLng, effDestLat, effDestLng)}:$posAddr"
        val isDeliveredHist = rawStatus.contains("DELIVERED", ignoreCase = true) || rawStatus.contains("CANCEL", ignoreCase = true)
        if (!isDeliveredHist && loggedNavOrderKeys.add(navSig)) {
            DiagnosticLogger.logStep(
                "NavLog",
                "SQLite dispatches_db #$idStr (ref=$refStr) status=[$rawStatus] foodPrice=$effectiveFoodPrice payMethod=$effectivePayMethod: pickup=($effPickupLat,$effPickupLng) -> customer=($effDestLat,$effDestLng) custDist=${String.format(Locale.US, "%.2f", calcCustDist)}km addr='${posAddr.ifEmpty { "Location on map" }}'"
            )
        }

        knownDbOrderIds.add(idStr)
        if (refStr.isNotEmpty()) knownDbOrderIds.add(refStr)
        val uSt = rawStatus.uppercase(Locale.US)
        val isCompleteOrOld = uSt.contains("DELIVER") || uSt.contains("COMPLET") || uSt.contains("CANCEL") || uSt.contains("REJECT") || uSt.contains("EXPIRED")
        val isUserDeleted = deletedOrderIds.contains(idStr) || (refStr.isNotEmpty() && deletedOrderIds.contains(refStr))
        if (isCompleteOrOld || isUserDeleted) {
            removeOrderLiveActive(idStr)
            removeOrderLiveActive(refStr)
            synchronized(syncedOrdersCache) {
                syncedOrdersCache.remove(idStr)
                syncedOrdersCache.remove(refStr)
            }
            return
        }

        // Only enrich/sync SQLite row if it is currently active in liveActiveOrderMap or syncedOrdersCache
        val isCurrentlyActive = liveActiveOrderMap.containsKey(idStr) || liveActiveOrderMap.containsKey(refStr) ||
            synchronized(syncedOrdersCache) { syncedOrdersCache.containsKey(idStr) || syncedOrdersCache.containsKey(refStr) }
        if (isCurrentlyActive) {
            loggedOrderIds.add("#$idStr")
            val hasCoordFlag = (effDestLat != 0.0 && effDestLng != 0.0)
            val normStatus = normalizeOrderStatusDisplay(rawStatus)
            val syncSignature = "$idStr:$refStr:$normStatus:$restName:$finalCustName:$finalCustPhone:${effectiveCash.toInt()}:${effectiveFoodPrice.toInt()}:$effectivePayMethod:$hasCoordFlag"
            if (loggedOrderIds.add(syncSignature)) {
                sendOrderToLog(
                    orderId = "#$idStr",
                    price = posPrice,
                    dist = calcDist,
                    restaurant = restName,
                    status = normStatus,
                    customerName = finalCustName,
                    customerPhone = finalCustPhone,
                    address = posAddr.ifEmpty { if (effDestLat != 0.0) "Location on map" else "" },
                    cashAmount = effectiveCash,
                    foodPrice = effectiveFoodPrice,
                    paymentMethod = effectivePayMethod,
                    currency = posCurrency,
                    reference = refStr,
                    customerDistanceKm = calcCustDist,
                    pickupLat = effPickupLat,
                    pickupLng = effPickupLng,
                    destLat = effDestLat,
                    destLng = effDestLng,
                    notifyUser = false
                )
            }
        }
        if (isCurrentlyActive && apiInFlightIds.isEmpty() && (finalCustPhone.isEmpty() || effectiveFoodPrice <= 0.0) && !isCompleteOrOld) {
            fetchOrderCustomerDetailsAsync(idStr)
        }
    }

    internal fun invokeNativeInit(context: Context) {
        try { Native.safeA(context, "dev.jing.sanedhook") } catch (_: Throwable) {}
    }

    internal fun invokeNativeString(methodName: String): String = when (methodName) {
        "d" -> Native.safeD()
        "e" -> Native.safeE()
        "f" -> Native.safeF()
        "g" -> Native.safeG()
        "h" -> Native.safeH()
        "i" -> Native.safeI()
        "j" -> Native.safeJ()
        "q" -> Native.safeQ()
        else -> ""
    }

    fun scanJahezDatabases(context: Context) {
        try {
            val exactDbName = Native.safeF()
            val exactSql = Native.safeG()
            if (exactDbName.isEmpty() || exactSql.isEmpty()) return
            val dbFile = context.getDatabasePath(exactDbName)
            if (!dbFile.exists()) return
            var exactDb: SQLiteDatabase? = null
            var exactCursor: Cursor? = null
            try {
                val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                val openedDb = SQLiteDatabase.openDatabase(dbFile.path, null, flags)
                exactDb = openedDb
                // Pre-scan payment table for any food/order/collection amount & payment method columns so Accepted & Picked Up orders always show Price Food
                var payCursor: Cursor? = null
                try {
                    payCursor = openedDb.rawQuery("SELECT * FROM payment", null)
                    val colNames = payCursor.columnNames ?: emptyArray()
                    val idColIdx = colNames.indexOfFirst { it.equals("dispatchId", ignoreCase = true) || it.equals("id", ignoreCase = true) }
                    val payMethodIdx = colNames.indexOfFirst {
                        it.contains("method", ignoreCase = true) || it.contains("type", ignoreCase = true) || it.contains("mode", ignoreCase = true)
                    }
                    if (idColIdx >= 0) {
                        while (payCursor.moveToNext()) {
                            val dId = cursorStringOrNull(payCursor, idColIdx) ?: cursorDoubleOrNull(payCursor, idColIdx)?.toLong()?.toString() ?: continue
                            var bestFoodAmt = 0.0
                            val pMethod = if (payMethodIdx >= 0) (cursorStringOrNull(payCursor, payMethodIdx) ?: "") else ""
                            for (ci in colNames.indices) {
                                if (ci == idColIdx || ci == payMethodIdx) continue
                                val cn = colNames[ci].lowercase(Locale.US)
                                if (cn.contains("delivery") || cn.contains("driver") || cn.contains("bonus") || cn.contains("tip") || cn.contains("id")) continue
                                val dv = cursorDoubleOrNull(payCursor, ci) ?: cursorStringOrNull(payCursor, ci)?.toDoubleOrNull() ?: 0.0
                                if (dv > bestFoodAmt) bestFoodAmt = dv
                            }
                            if (bestFoodAmt > 0.0 || pMethod.isNotEmpty()) {
                                cacheOrderPayment(dId, bestFoodAmt, bestFoodAmt, pMethod)
                                if (bestFoodAmt > 0.0) {
                                    val prev = customerDetailsCache[dId]
                                    customerDetailsCache[dId] = Triple(prev?.first ?: "", prev?.second ?: "", bestFoodAmt)
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { payCursor?.close() } catch (_: Throwable) {}
                }
                // Pre-scan location table in dispatches_db so pickup & customer coordinates are always cached & logged in [NavLog]
                var locCursor: Cursor? = null
                try {
                    locCursor = openedDb.rawQuery("SELECT * FROM location", null)
                    val lCols = locCursor.columnNames ?: emptyArray()
                    if (loggedLocationSchema.compareAndSet(false, true)) {
                        DiagnosticLogger.logStep("NavLog", "dispatches_db.location columns: [${lCols.joinToString(", ")}]")
                    }
                    val dispIdIdx = lCols.indexOfFirst { it.equals("dispatchId", ignoreCase = true) || it.equals("id", ignoreCase = true) }
                    val pLatIdx = lCols.indexOfFirst { it.contains("pickupLat", ignoreCase = true) }
                    val pLngIdx = lCols.indexOfFirst { it.contains("pickupLong", ignoreCase = true) || it.contains("pickupLng", ignoreCase = true) }
                    val dLatIdx = lCols.indexOfFirst { it.contains("destLat", ignoreCase = true) || it.contains("destinationLat", ignoreCase = true) || it.contains("dropoffLat", ignoreCase = true) }
                    val dLngIdx = lCols.indexOfFirst { it.contains("destLong", ignoreCase = true) || it.contains("destinationLong", ignoreCase = true) || it.contains("destLng", ignoreCase = true) || it.contains("dropoffLong", ignoreCase = true) }
                    if (dispIdIdx >= 0) {
                        while (locCursor.moveToNext()) {
                            val dId = cursorStringOrNull(locCursor, dispIdIdx) ?: cursorDoubleOrNull(locCursor, dispIdIdx)?.toLong()?.toString() ?: continue
                            val pl = if (pLatIdx >= 0) (cursorDoubleOrNull(locCursor, pLatIdx) ?: 0.0) else 0.0
                            val pg = if (pLngIdx >= 0) (cursorDoubleOrNull(locCursor, pLngIdx) ?: 0.0) else 0.0
                            val dl = if (dLatIdx >= 0) (cursorDoubleOrNull(locCursor, dLatIdx) ?: 0.0) else 0.0
                            val dg = if (dLngIdx >= 0) (cursorDoubleOrNull(locCursor, dLngIdx) ?: 0.0) else 0.0
                            cacheOrderCoords(dId, pl, pg, dl, dg)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { locCursor?.close() } catch (_: Throwable) {}
                }
                // Pre-scan vendor table (SELECT * FROM vendor) so restaurant name (e.g. ALBAIK - البيك) is ALWAYS extracted regardless of column renames!
                var venCursor: Cursor? = null
                try {
                    venCursor = openedDb.rawQuery("SELECT * FROM vendor", null)
                    val vCols = venCursor.columnNames ?: emptyArray()
                    val vIdIdx = vCols.indexOfFirst { it.equals("dispatchId", ignoreCase = true) || it.equals("id", ignoreCase = true) || it.equals("vendorId", ignoreCase = true) }
                    if (vIdIdx >= 0) {
                        while (venCursor.moveToNext()) {
                            val dId = cursorStringOrNull(venCursor, vIdIdx) ?: cursorDoubleOrNull(venCursor, vIdIdx)?.toLong()?.toString() ?: continue
                            val nameParts = mutableListOf<String>()
                            for (ci in vCols.indices) {
                                if (ci == vIdIdx) continue
                                val cn = vCols[ci].lowercase(Locale.US)
                                if (cn.contains("name") || cn.contains("title") || cn.contains("vendor") || cn.contains("store") || cn.contains("branch") || cn.contains("rest")) {
                                    val s = cursorStringOrNull(venCursor, ci)
                                    if (!s.isNullOrEmpty() && !s.startsWith("http") && !s.all { it.isDigit() } && !nameParts.contains(s)) {
                                        nameParts.add(s)
                                    }
                                }
                            }
                            if (nameParts.isNotEmpty()) {
                                val combinedRest = nameParts.take(2).joinToString(" - ")
                                vendorNameCache[dId] = combinedRest
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { venCursor?.close() } catch (_: Throwable) {}
                }

                // Pre-scan client table (SELECT * FROM client) so customer phone (Call Customer / WhatsApp) & subscriberName are ALWAYS extracted!
                var cliCursor: Cursor? = null
                try {
                    cliCursor = openedDb.rawQuery("SELECT * FROM client", null)
                    val cCols = cliCursor.columnNames ?: emptyArray()
                    val cIdIdx = cCols.indexOfFirst { it.equals("dispatchId", ignoreCase = true) || it.equals("id", ignoreCase = true) || it.equals("clientId", ignoreCase = true) }
                    if (cIdIdx >= 0) {
                        while (cliCursor.moveToNext()) {
                            val dId = cursorStringOrNull(cliCursor, cIdIdx) ?: cursorDoubleOrNull(cliCursor, cIdIdx)?.toLong()?.toString() ?: continue
                            var cNameVal = ""
                            var cPhoneVal = ""
                            for (ci in cCols.indices) {
                                if (ci == cIdIdx) continue
                                val cn = cCols[ci].lowercase(Locale.US)
                                val s = cursorStringOrNull(cliCursor, ci) ?: continue
                                if (cn.contains("phone") || cn.contains("mobile") || cn.contains("contact") || cn.contains("tel")) {
                                    if (cPhoneVal.isEmpty() && s.any { it.isDigit() }) cPhoneVal = s
                                } else if (cn.contains("name") || cn.contains("subscriber") || cn.contains("client") || cn.contains("customer")) {
                                    if (cNameVal.isEmpty() && !s.startsWith("http")) cNameVal = s
                                }
                            }
                            if (cPhoneVal.isNotEmpty() || cNameVal.isNotEmpty()) {
                                val prev = customerDetailsCache[dId]
                                customerDetailsCache[dId] = Triple(
                                    cNameVal.ifEmpty { prev?.first ?: "" },
                                    cPhoneVal.ifEmpty { prev?.second ?: "" },
                                    prev?.third ?: 0.0
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { cliCursor?.close() } catch (_: Throwable) {}
                }

                // Try exactSql first, and also scan dispatch_info directly so even if exactSql fails on a column rename, all active orders get enriched!
                try {
                    val c = openedDb.rawQuery(exactSql, null)
                    exactCursor = c
                    while (c.moveToNext()) {
                        parseCursorRowWithLnzW(c)
                    }
                } catch (_: Throwable) {}

                var diCursor: Cursor? = null
                try {
                    refreshDispatchesDbTimestampsNow(context)
                    diCursor = openedDb.rawQuery("SELECT * FROM dispatch_info", null)
                    val dCols = diCursor.columnNames ?: emptyArray()
                    val dIdIdx = dCols.indexOfFirst { it.equals("dispatchId", ignoreCase = true) || it.equals("id", ignoreCase = true) }
                    val dRefIdx = dCols.indexOfFirst { it.contains("reference", ignoreCase = true) }
                    val dStIdx = dCols.indexOfFirst { it.contains("status", ignoreCase = true) || it.contains("state", ignoreCase = true) }
                    if (dIdIdx >= 0) {
                        while (diCursor.moveToNext()) {
                            val dId = cursorStringOrNull(diCursor, dIdIdx) ?: cursorDoubleOrNull(diCursor, dIdIdx)?.toLong()?.toString() ?: continue
                            val dRef = if (dRefIdx >= 0) (cursorStringOrNull(diCursor, dRefIdx) ?: dId) else dId
                            val dSt = if (dStIdx >= 0) (cursorStringOrNull(diCursor, dStIdx) ?: "Accepted ✅") else "Accepted ✅"
                            val vRest = vendorNameCache[dId] ?: vendorNameCache[dRef] ?: ""
                            val cDet = customerDetailsCache[dId] ?: customerDetailsCache[dRef]
                            if (vRest.isNotEmpty()) vendorNameCache[dRef] = vRest
                            if (cDet != null) customerDetailsCache[dRef] = cDet
                            val isAct = liveActiveOrderMap.containsKey(dId) || liveActiveOrderMap.containsKey(dRef) ||
                                synchronized(syncedOrdersCache) { syncedOrdersCache.containsKey(dId) || syncedOrdersCache.containsKey(dRef) }
                            if (isAct && (vRest.isNotEmpty() || cDet != null)) {
                                val existingObj = synchronized(syncedOrdersCache) { syncedOrdersCache[dRef] ?: syncedOrdersCache[dId] }
                                val prevM = if (existingObj != null) OrderModel.fromJson(existingObj) else null
                                val coords = getCachedCoords(dId) ?: getCachedCoords(dRef)
                                sendOrderToLog(
                                    orderId = "#$dId",
                                    price = prevM?.price ?: 0.0,
                                    dist = prevM?.distanceKm ?: 0.0,
                                    restaurant = vRest.ifEmpty { prevM?.restaurant ?: "" },
                                    status = normalizeOrderStatusDisplay(dSt),
                                    customerName = cDet?.first?.ifEmpty { prevM?.customerName ?: "" } ?: (prevM?.customerName ?: ""),
                                    customerPhone = cDet?.second?.ifEmpty { prevM?.customerPhone ?: "" } ?: (prevM?.customerPhone ?: ""),
                                    address = prevM?.address ?: "",
                                    cashAmount = prevM?.cashAmount ?: 0.0,
                                    foodPrice = if ((cDet?.third ?: 0.0) > 0.0) cDet!!.third else (prevM?.foodPrice ?: 0.0),
                                    paymentMethod = paymentMethodCache[dId] ?: paymentMethodCache[dRef] ?: (prevM?.paymentMethod ?: ""),
                                    currency = prevM?.currency ?: "SAR",
                                    reference = dRef,
                                    pickupLat = coords?.getOrNull(0) ?: (prevM?.pickupLat ?: 0.0),
                                    pickupLng = coords?.getOrNull(1) ?: (prevM?.pickupLng ?: 0.0),
                                    destLat = coords?.getOrNull(2) ?: (prevM?.destLat ?: 0.0),
                                    destLng = coords?.getOrNull(3) ?: (prevM?.destLng ?: 0.0),
                                    notifyUser = false
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { diCursor?.close() } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {
            } finally {
                try { exactCursor?.close() } catch (_: Throwable) {}
                try { exactDb?.close() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    internal fun fetchOrderCustomerDetailsAsync(orderId: String, force: Boolean = false) {
        val cleanId = orderId.replace("#", "").trim()
        val mappedDispatchId = synchronized(syncedOrdersCache) {
            val byKey = syncedOrdersCache[cleanId]?.optInt("id", 0) ?: 0
            if (byKey > 0 && byKey.toString() != cleanId) byKey
            else {
                var foundId = 0
                for (obj in syncedOrdersCache.values) {
                    val r = obj.optString("reference", "").replace("#", "").trim()
                    val i = obj.optInt("id", 0)
                    if (r == cleanId && i > 0) { foundId = i; break }
                }
                foundId
            }
        }
        val orderIdInt = if (mappedDispatchId > 0) mappedDispatchId else (cleanId.toIntOrNull() ?: cleanId.filter { it.isDigit() }.take(9).toIntOrNull() ?: 0)
        if (cleanId.isEmpty() || apiInFlightIds.isNotEmpty()) return
        val canonicalKey = if (orderIdInt > 0) orderIdInt.toString() else cleanId
        val now = SystemClock.elapsedRealtime()
        val lastFetch = kotlin.math.max(lastDetailFetchTimeMap[cleanId] ?: 0L, lastDetailFetchTimeMap[canonicalKey] ?: 0L)
        val hasCachedFood = (foodPriceCache[cleanId] ?: 0.0) > 0.0 || (foodPriceCache[canonicalKey] ?: 0.0) > 0.0
        val hasCachedPhone = !(customerDetailsCache[cleanId]?.second.isNullOrEmpty() && customerDetailsCache[canonicalKey]?.second.isNullOrEmpty())
        if (hasCachedFood && hasCachedPhone && (now - lastFetch) < 30_000L) return
        if ((now - lastFetch) < 10_000L) return
        lastDetailFetchTimeMap[cleanId] = now
        lastDetailFetchTimeMap[canonicalKey] = now
        fetchedDetailIds.add(cleanId)
        fetchedDetailIds.add(canonicalKey)

        val ctx = resolveApplicationContext() ?: currentActivity
        if (cachedAuthToken.isEmpty() && ctx != null) readExactJahezEncryptedPrefs(ctx)
        val token = if (cachedAuthToken.isNotEmpty()) cachedAuthToken else readPersistedToken()
        if (token.isEmpty()) return

        CoroutineScope(Dispatchers.IO).launch {
            val client = capturedAppHttpClient ?: httpClient
            val serverKeys = Native.safeM()
            val kClientPhone = serverKeys.getOrNull(5) ?: "clientPhone"
            val kContactNum = serverKeys.getOrNull(6) ?: "contactNumber"
            val rawTok = if (token.startsWith("Bearer ", ignoreCase = true)) token.substring(7).trim() else token.trim()

            var cPhone = customerDetailsCache[cleanId]?.second ?: ""
            var cName = customerDetailsCache[cleanId]?.first ?: ""
            var cCash = customerDetailsCache[cleanId]?.third ?: 0.0
            var cFoodPrice = foodPriceCache[cleanId] ?: cCash
            var cPayMethod = paymentMethodCache[cleanId] ?: ""
            var cRef = ""
            var cRest = vendorNameCache[cleanId] ?: vendorNameCache[orderIdInt.toString()] ?: ""

            if (orderIdInt > 0) {
                // 1. Exact Ljw.a endpoint via Native.safeB(3, orderIdInt, ...): GET https://gateway.saned.io/api/v1/dispatch-location/contact-number/{id}
                try {
                    val spec = Native.safeB(3, orderIdInt, rawTok, cachedLanguage, capturedDriverCipherB64)
                    if (spec.size >= 2 && spec[1].startsWith("http")) {
                        val rb = Request.Builder().url(spec[1]).get()
                        var idx = 2
                        while (idx + 1 < spec.size) { rb.header(spec[idx], spec[idx + 1]); idx += 2 }
                        val resp = client.newCall(rb.build()).execute()
                        val code = resp.code
                        val body = resp.body?.string() ?: ""
                        resp.close()
                        if (code in 200..299 && body.trim().startsWith("{")) {
                            val json = JSONObject(body)
                            val dataObj = json.optJSONObject("data") ?: json
                            val p = extractFirstString(dataObj, kClientPhone, kContactNum, "phone", "mobile", "customer_phone")
                            val n = extractFirstString(dataObj, "subscriberName", "customer_name", "client_name", "name")
                            val ca = extractFirstDouble(dataObj, "collectionAmount", "cash_amount", "cashAmount")
                            val fp = extractFirstDouble(dataObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "subTotal", "collectionAmount")
                            val pm = extractFirstString(dataObj, "paymentMethod", "payment_method", "paymentType", "type")
                            if (p.isNotEmpty()) cPhone = p
                            if (n.isNotEmpty()) cName = n
                            if (ca > 0.0) cCash = ca
                            if (fp > 0.0) cFoodPrice = fp
                            if (pm.isNotEmpty()) cPayMethod = pm
                        }
                    }
                } catch (_: Throwable) {}

                // 2. Fetch read-only dispatch details GET https://gateway.saned.io/api/v1/dispatch/{id} (works immediately on Accepted orders!)
                try {
                    val rb = Request.Builder().url("https://gateway.saned.io/api/v1/dispatch/$orderIdInt").get()
                        .header("Authorization", "Bearer $rawTok")
                        .header("Accept-Language", cachedLanguage.ifEmpty { "en" })
                        .header("User-Agent", "okhttp/5.1.0")
                    if (capturedDriverCipherB64.isNotEmpty()) rb.header("x-unique-Identifier", capturedDriverCipherB64)
                    val resp = client.newCall(rb.build()).execute()
                    val code = resp.code
                    val body = resp.body?.string() ?: ""
                    resp.close()
                    if (code in 200..299 && body.trim().startsWith("{")) {
                        val json = JSONObject(body)
                        val dataObj = json.optJSONObject("data") ?: json
                        val refVal = extractFirstString(dataObj, "referenceId", "reference", "order_number", "orderNumber")
                        if (refVal.isNotEmpty()) cRef = refVal
                        val venObj = dataObj.optJSONObject("vendor") ?: json.optJSONObject("vendor") ?: dataObj.optJSONObject("pickup") ?: dataObj.optJSONObject("store") ?: dataObj.optJSONObject("branch")
                        if (venObj != null) {
                            val vr = extractFirstString(venObj, "vendorName", "name", "nameAr", "nameEn", "store_name", "restaurant_name", "branchName")
                            if (vr.isNotEmpty() && !vr.equals("Jahez APP", ignoreCase = true)) cRest = vr
                        }
                        if (cRest.isEmpty()) {
                            val vr2 = extractFirstString(dataObj, "vendorName", "restaurantName", "storeName", "store_name", "restaurant_name", "branchName", "vendor_name")
                            if (vr2.isNotEmpty() && !vr2.equals("Jahez APP", ignoreCase = true)) cRest = vr2
                        }
                        if (cRest.isNotEmpty()) {
                            vendorNameCache[cleanId] = cRest
                            vendorNameCache[orderIdInt.toString()] = cRest
                            if (cRef.isNotEmpty()) vendorNameCache[cRef] = cRest
                        }
                        val payObj = dataObj.optJSONObject("payment") ?: json.optJSONObject("payment")
                        if (payObj != null) {
                            val ca = extractFirstDouble(payObj, "collectionAmount", "cash_amount", "cashAmount", "cod_amount")
                            val fp = extractFirstDouble(payObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "invoice_amount", "subTotal", "sub_total", "itemsAmount", "collectionAmount", "amount")
                            val pm = extractFirstString(payObj, "paymentMethod", "payment_method", "paymentType", "type", "mode")
                            if (ca > 0.0) cCash = ca
                            if (fp > 0.0) cFoodPrice = fp
                            if (pm.isNotEmpty()) cPayMethod = pm
                        }
                        if (cFoodPrice <= 0.0) {
                            cFoodPrice = extractFirstDouble(dataObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "subTotal", "collectionAmount", "cashAmount")
                        }
                        if (cCash <= 0.0) {
                            cCash = extractFirstDouble(dataObj, "collectionAmount", "cash_amount", "cashAmount")
                        }
                        if (cPayMethod.isEmpty()) {
                            cPayMethod = extractFirstString(dataObj, "paymentMethod", "payment_method", "paymentType")
                        }
                        val clObj = dataObj.optJSONObject("client") ?: dataObj.optJSONObject("customer")
                        if (cPhone.isEmpty()) {
                            cPhone = (if (clObj != null) extractFirstString(clObj, kClientPhone, kContactNum, "phone", "mobile") else "").ifEmpty {
                                extractFirstString(dataObj, kClientPhone, kContactNum, "phone", "mobile", "customer_phone")
                            }
                        }
                        if (cName.isEmpty()) {
                            cName = (if (clObj != null) extractFirstString(clObj, "subscriberName", "name", "customer_name") else "").ifEmpty {
                                extractFirstString(dataObj, "subscriberName", "customer_name", "client_name", "name")
                            }
                        }
                        val locObj = dataObj.optJSONObject("location") ?: json.optJSONObject("location")
                        val pickObj = dataObj.optJSONObject("pickup") ?: locObj?.optJSONObject("pickup")
                        val dstObj = dataObj.optJSONObject("destination") ?: dataObj.optJSONObject("dropoff") ?: locObj?.optJSONObject("destination")
                        var apiPLat = extractFirstDouble(locObj ?: dataObj, "pickupLatitude", "pickupLat", "dispatchPickupLat")
                        var apiPLng = extractFirstDouble(locObj ?: dataObj, "pickupLongitude", "pickupLng", "dispatchPickupLng")
                        var apiDLat = extractFirstDouble(locObj ?: dataObj, "destinationLatitude", "destLat", "dispatchDestLat")
                        var apiDLng = extractFirstDouble(locObj ?: dataObj, "destinationLongitude", "destLng", "dispatchDestLng")
                        if (apiPLat == 0.0 && pickObj != null) {
                            apiPLat = extractFirstDouble(pickObj, "lat", "latitude")
                            apiPLng = extractFirstDouble(pickObj, "lng", "lon", "longitude")
                            val pc = pickObj.optJSONArray("coordinates")
                            if (pc != null && pc.length() >= 2) {
                                val c0 = pc.optDouble(0, 0.0); val c1 = pc.optDouble(1, 0.0)
                                if (c1 in 15.0..35.0) { apiPLng = c0; apiPLat = c1 } else { apiPLat = c0; apiPLng = c1 }
                            }
                        }
                        if (apiDLat == 0.0 && dstObj != null) {
                            apiDLat = extractFirstDouble(dstObj, "lat", "latitude")
                            apiDLng = extractFirstDouble(dstObj, "lng", "lon", "longitude")
                            val dc = dstObj.optJSONArray("coordinates")
                            if (dc != null && dc.length() >= 2) {
                                val c0 = dc.optDouble(0, 0.0); val c1 = dc.optDouble(1, 0.0)
                                if (c1 in 15.0..35.0) { apiDLng = c0; apiDLat = c1 } else { apiDLat = c0; apiDLng = c1 }
                            }
                        }
                        if (apiPLat != 0.0 || apiDLat != 0.0) {
                            cacheOrderCoords(cleanId, apiPLat, apiPLng, apiDLat, apiDLng)
                            if (cRef.isNotEmpty()) cacheOrderCoords(cRef, apiPLat, apiPLng, apiDLat, apiDLng)
                            DiagnosticLogger.logStep("NavLog", "API /dispatch/$orderIdInt coords: pickup=($apiPLat,$apiPLng) -> customer=($apiDLat,$apiDLng)")
                        }
                    }
                } catch (_: Throwable) {}
            }

            // 3. Also check active dispatches endpoint (/api/v1/dispatch/active) if foodPrice or referenceId is still missing
            if (cFoodPrice <= 0.0 || cRef.isEmpty()) {
                try {
                    val spec2 = Native.safeB(2, 0, rawTok, cachedLanguage, capturedDriverCipherB64)
                    val activeUrl = if (spec2.size >= 2 && spec2[1].startsWith("http")) spec2[1] else "https://gateway.saned.io/api/v1/dispatch/active"
                    val rb2 = Request.Builder().url(activeUrl).get()
                    if (spec2.size >= 4) {
                        var idx = 2
                        while (idx + 1 < spec2.size) { rb2.header(spec2[idx], spec2[idx + 1]); idx += 2 }
                    } else {
                        rb2.header("Authorization", "Bearer $rawTok")
                           .header("Accept-Language", cachedLanguage.ifEmpty { "en" })
                           .header("User-Agent", "okhttp/5.1.0")
                        if (capturedDriverCipherB64.isNotEmpty()) rb2.header("x-unique-Identifier", capturedDriverCipherB64)
                    }
                    val resp2 = client.newCall(rb2.build()).execute()
                    val code2 = resp2.code
                    val body2 = resp2.body?.string() ?: ""
                    resp2.close()
                    if (code2 in 200..299 && body2.isNotEmpty()) {
                        findAndParseEmbeddedJson(body2, "Active Dispatches Sync 🔄")
                    }
                } catch (_: Throwable) {}
            }

            if (cFoodPrice <= 0.0 && cCash > 0.0) cFoodPrice = cCash
            if (cRest.isNotEmpty() || cPhone.isNotEmpty() || cName.isNotEmpty() || cFoodPrice > 0.0 || cCash > 0.0 || cPayMethod.isNotEmpty() || cRef.isNotEmpty() || getCachedCoords(cleanId) != null) {
                if (cPhone.isNotEmpty() || cName.isNotEmpty() || cFoodPrice > 0.0) {
                    customerDetailsCache[cleanId] = Triple(cName, cPhone, if (cFoodPrice > 0.0) cFoodPrice else cCash)
                    if (cRef.isNotEmpty()) customerDetailsCache[cRef] = Triple(cName, cPhone, if (cFoodPrice > 0.0) cFoodPrice else cCash)
                }
                cacheOrderPayment(cleanId, cFoodPrice, cCash, cPayMethod)
                if (cRef.isNotEmpty()) cacheOrderPayment(cRef, cFoodPrice, cCash, cPayMethod)
                DiagnosticLogger.logStep("ContactFetch", "Fetched details for #$cleanId (ref=$cRef, phone=${cPhone.isNotEmpty()}, foodPrice=$cFoodPrice, cash=$cCash, method=$cPayMethod)")

                // Immediately push updated order to Orders tab so Accepted card shows Price Food without waiting!
                val existingJson = synchronized(syncedOrdersCache) {
                    syncedOrdersCache[cRef] ?: syncedOrdersCache[cleanId] ?: syncedOrdersCache[orderIdInt.toString()]
                }
                if (existingJson != null) {
                    val prevModel = OrderModel.fromJson(existingJson)
                    sendOrderToLog(
                        orderId = "#${if (prevModel.id != 0) prevModel.id else cleanId}",
                        price = prevModel.price,
                        dist = prevModel.distanceKm,
                        restaurant = cRest.ifEmpty { prevModel.restaurant },
                        status = prevModel.status,
                        customerName = cName.ifEmpty { prevModel.customerName },
                        customerPhone = cPhone.ifEmpty { prevModel.customerPhone },
                        address = prevModel.address,
                        cashAmount = if (cCash > 0.0) cCash else prevModel.cashAmount,
                        foodPrice = if (cFoodPrice > 0.0) cFoodPrice else prevModel.foodPrice,
                        paymentMethod = cPayMethod.ifEmpty { prevModel.paymentMethod },
                        currency = prevModel.currency,
                        reference = cRef.ifEmpty { prevModel.reference },
                        pickupAddress = prevModel.pickupAddress,
                        customerDistanceKm = prevModel.customerDistanceKm,
                        pickupLat = prevModel.pickupLat,
                        pickupLng = prevModel.pickupLng,
                        destLat = prevModel.destLat,
                        destLng = prevModel.destLng,
                        decisionReason = prevModel.decisionReason,
                        notifyUser = false
                    )
                }
                if (ctx != null) scanJahezDatabases(ctx)
            }
        }
    }

    @Volatile var capturedDriverCipherB64: String = ""

    internal val DRIVER_ID_PREFIX = "driverId : ".toByteArray(Charsets.UTF_8)

    internal fun startsWithDriverIdPrefix(bytes: ByteArray, offset: Int = 0, len: Int = bytes.size): Boolean {
        if (len < DRIVER_ID_PREFIX.size || offset < 0 || offset + DRIVER_ID_PREFIX.size > bytes.size) return false
        for (i in DRIVER_ID_PREFIX.indices) if (bytes[offset + i] != DRIVER_ID_PREFIX[i]) return false
        return true
    }

    internal fun persistDriverCipher(cipherB64: String) {
        if (cipherB64.isBlank()) return
        try {
            val ctx = resolveApplicationContext() ?: appContext ?: currentActivity
            if (ctx != null) {
                File(ctx.filesDir, "saned_driver_cipher.txt").writeText(cipherB64.trim())
            }
        } catch (_: Throwable) {}
    }

    internal fun readPersistedDriverCipher(ctx: Context?): String {
        if (capturedDriverCipherB64.isNotEmpty()) return capturedDriverCipherB64
        try {
            val c = ctx ?: resolveApplicationContext() ?: appContext ?: currentActivity
            if (c != null) {
                val f = File(c.filesDir, "saned_driver_cipher.txt")
                if (f.exists()) {
                    val s = f.readText().trim()
                    if (s.isNotEmpty()) {
                        capturedDriverCipherB64 = s
                        return s
                    }
                }
            }
        } catch (_: Throwable) {}
        return ""
    }

    internal fun isJwtChar(b: Byte): Boolean {
        val c = b.toInt() and 0xFF
        return (c in 65..90) || (c in 97..122) || (c in 48..57) || c == 45 || c == 95 || c == 46
    }

    internal fun extractJwtFromByteSlice(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): String {
        val start = offset.coerceAtLeast(0)
        val end = (offset + length).coerceAtMost(bytes.size)
        if (end - start < 60) return ""
        var i = start
        while (i <= end - 3) {
            // Look for ASCII "eyJ" (0x65, 0x79, 0x4A)
            if (bytes[i] == 0x65.toByte() && bytes[i + 1] == 0x79.toByte() && bytes[i + 2] == 0x4A.toByte()) {
                var j = i + 3
                var dotCount = 0
                while (j < end && isJwtChar(bytes[j])) {
                    if (bytes[j] == 0x2E.toByte()) dotCount++
                    j++
                }
                val tokenLen = j - i
                if (dotCount >= 2 && tokenLen >= 60) {
                    val candidate = String(bytes, i, tokenLen, Charsets.US_ASCII)
                    if (isPlausibleJwt(candidate)) {
                        return candidate
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return ""
    }

    internal fun extractJwtFromString(s: String): String {
        if (s.length < 60) return ""
        var searchFrom = 0
        while (searchFrom <= s.length - 60) {
            val idx = s.indexOf("eyJ", searchFrom)
            if (idx < 0) break
            var end = idx + 3
            var dots = 0
            while (end < s.length) {
                val ch = s[end]
                if (ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.') {
                    if (ch == '.') dots++
                    end++
                } else {
                    break
                }
            }
            val candidate = s.substring(idx, end)
            if (dots >= 2 && candidate.length >= 60 && isPlausibleJwt(candidate)) {
                return candidate
            }
            searchFrom = end + 1
        }
        return ""
    }

    internal fun isPlausibleJwt(jwt: String): Boolean {
        return try {
            val parts = jwt.split('.')
            if (parts.size < 3 || parts[0].length < 8 || parts[1].length < 20 || parts[2].length < 10) return false
            val hPad = parts[0] + "=".repeat((4 - parts[0].length % 4) % 4)
            val hStr = String(Base64.decode(hPad, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8).trim()
            hStr.startsWith("{") && hStr.contains("alg", ignoreCase = true)
        } catch (_: Throwable) {
            false
        }
    }

    internal val loggedDriverIdStack = AtomicBoolean(false)
    internal val hookedCallerClasses = ConcurrentHashMap.newKeySet<String>()

    internal fun scanObjectGraphForJwt(rootObj: Any?, sourceTag: String, maxDepth: Int = 4, visited: MutableSet<Int> = HashSet()) {
        if (rootObj == null || maxDepth < 0) return
        val id = System.identityHashCode(rootObj)
        if (!visited.add(id) || visited.size > 80) return
        try {
            when (rootObj) {
                is String -> {
                    if (rootObj.length in 60..8192 && rootObj.contains("eyJ")) {
                        val jwt = extractJwtFromString(rootObj)
                        if (jwt.isNotEmpty()) {
                            val norm = "Bearer $jwt"
                            if (cachedAuthToken != norm) {
                                DiagnosticLogger.logStep("CallerHook", "Extracted live JWT via $sourceTag (len=${jwt.length})")
                            }
                            checkAndSetToken(jwt, sourceTag)
                        }
                    }
                }
                is Array<*> -> {
                    for (elem in rootObj) {
                        if (elem is String && elem.length in 60..8192 && elem.contains("eyJ")) {
                            val jwt = extractJwtFromString(elem)
                            if (jwt.isNotEmpty()) {
                                val norm = "Bearer $jwt"
                                if (cachedAuthToken != norm) {
                                    DiagnosticLogger.logStep("CallerHook", "Extracted live JWT from String[] in $sourceTag (len=${jwt.length})")
                                }
                                checkAndSetToken(jwt, sourceTag)
                                return
                            }
                        } else if (elem != null && maxDepth > 0) {
                            scanObjectGraphForJwt(elem, sourceTag, maxDepth - 1, visited)
                        }
                    }
                }
                is Iterable<*> -> {
                    var count = 0
                    for (elem in rootObj) {
                        if (++count > 25) break
                        scanObjectGraphForJwt(elem, sourceTag, maxDepth - 1, visited)
                    }
                }
                is Map<*, *> -> {
                    for ((k, v) in rootObj) {
                        scanObjectGraphForJwt(k, sourceTag, maxDepth - 1, visited)
                        scanObjectGraphForJwt(v, sourceTag, maxDepth - 1, visited)
                    }
                }
                else -> {
                    if (maxDepth <= 0) return
                    val clsName = rootObj.javaClass.name
                    if (clsName.startsWith("java.") || clsName.startsWith("javax.") ||
                        clsName.startsWith("android.") || clsName.startsWith("kotlin.") ||
                        clsName.startsWith("dalvik.") || clsName.startsWith("dev.saned.")
                    ) return
                    var cls: Class<*>? = rootObj.javaClass
                    var levels = 0
                    while (cls != null && cls != Any::class.java && levels < 2) {
                        for (f in cls.declaredFields) {
                            if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                            val ft = f.type
                            if (ft.isPrimitive) continue
                            try {
                                f.isAccessible = true
                                val fv = f.get(rootObj) ?: continue
                                scanObjectGraphForJwt(fv, "$sourceTag.${f.name}", maxDepth - 1, visited)
                            } catch (_: Throwable) {}
                        }
                        cls = cls.superclass
                        levels++
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun hookDriverIdCallerStack(module: XposedModule) {
        try {
            val stack = Thread.currentThread().stackTrace
            val appFrames = stack.filter { frame ->
                val cn = frame.className
                !cn.startsWith("java.") && !cn.startsWith("javax.") &&
                    !cn.startsWith("android.") && !cn.startsWith("com.android.") &&
                    !cn.startsWith("dalvik.") && !cn.startsWith("kotlin.") &&
                    !cn.startsWith("kotlinx.") && !cn.startsWith("dev.saned.") &&
                    !cn.startsWith("dev.jing.") && !cn.startsWith("io.github.libxposed.") &&
                    !cn.startsWith("de.robv.") && !cn.startsWith("org.lsposed.") &&
                    !cn.startsWith("com.google.crypto.tink.")
            }
            if (loggedDriverIdStack.compareAndSet(false, true)) {
                val summary = appFrames.take(8).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                DiagnosticLogger.logStep("CipherHook", "driverId encryption caller stack: $summary")
            }
            val cl = appContext?.classLoader ?: currentActivity?.classLoader ?: return
            for (frame in appFrames.take(5)) {
                val clsName = frame.className
                if (!hookedCallerClasses.add(clsName)) continue
                try {
                    val cls = Class.forName(clsName, false, cl)
                    var mCount = 0
                    for (m in cls.declaredMethods) {
                        if (java.lang.reflect.Modifier.isAbstract(m.modifiers)) continue
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                val res = chain.proceed()
                                if (!hasLiveProcessToken || cachedAuthToken.isEmpty()) {
                                    try {
                                        scanObjectGraphForJwt(chain.thisObject, "${cls.simpleName}.this", 3)
                                        for (arg in chain.args) {
                                            scanObjectGraphForJwt(arg, "${cls.simpleName}.arg", 4)
                                        }
                                        scanObjectGraphForJwt(res, "${cls.simpleName}.ret", 4)
                                    } catch (_: Throwable) {}
                                }
                                return res
                            }
                        })
                        mCount++
                    }
                    DiagnosticLogger.logStep("CallerHook", "Hooked driverId caller class $clsName ($mCount methods) for live token extraction")
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    internal fun hookCipher(module: XposedModule) {
        try {
            var count = 0
            for (m in Cipher::class.java.declaredMethods) {
                if (m.name == "doFinal" && m.parameterTypes.none { it.name.contains("ByteBuffer") }) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val result = chain.proceed()
                            try {
                                val args = chain.args
                                // Distinguish 2-arg doFinal(byte[] output, int outputOffset): int from input-buffer overloads
                                val isTwoArgOutputOverload = (args.size == 2 && args[0] is ByteArray && args[1] is Int && result is Int)
                                val inputBytes = if (!isTwoArgOutputOverload) (args.getOrNull(0) as? ByteArray) else null
                                val inOff = if (!isTwoArgOutputOverload && args.size >= 3) ((args.getOrNull(1) as? Int) ?: 0) else 0
                                val inLen = if (inputBytes != null) {
                                    if (args.size >= 3) ((args.getOrNull(2) as? Int) ?: (inputBytes.size - inOff)) else inputBytes.size
                                } else 0

                                val outputBytes: ByteArray?
                                val outOff: Int
                                val outLen: Int
                                if (result is ByteArray) {
                                    outputBytes = result
                                    outOff = 0
                                    outLen = result.size
                                } else if (isTwoArgOutputOverload) {
                                    outputBytes = args[0] as ByteArray
                                    outOff = args[1] as Int
                                    outLen = result as Int
                                } else if (result is Int && args.size >= 4 && args[3] is ByteArray) {
                                    outputBytes = args[3] as ByteArray
                                    outOff = (args.getOrNull(4) as? Int) ?: 0
                                    outLen = result
                                } else {
                                    outputBytes = null
                                    outOff = 0
                                    outLen = 0
                                }

                                // 1. Check driverId RSA encryption
                                if (inputBytes != null && outputBytes != null && outLen > 0 && startsWithDriverIdPrefix(inputBytes, inOff, inLen)) {
                                    val slice = if (outOff == 0 && outLen == outputBytes.size) outputBytes else outputBytes.copyOfRange(outOff, (outOff + outLen).coerceAtMost(outputBytes.size))
                                    val newB64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                                    if (newB64.isNotEmpty() && newB64 != capturedDriverCipherB64 && (newB64.length >= 40 || capturedDriverCipherB64.isEmpty())) {
                                        capturedDriverCipherB64 = newB64
                                        persistDriverCipher(newB64)
                                        DiagnosticLogger.logStep("CipherHook", "Captured encrypted driverId header (len=${newB64.length}, ${capturedDriverCipherB64.take(12)}...)")
                                    }
                                    if (!hasLiveProcessToken || cachedAuthToken.isEmpty()) {
                                        hookDriverIdCallerStack(module)
                                        val ctx = appContext ?: currentActivity ?: resolveApplicationContext()
                                        if (ctx != null) readExactJahezEncryptedPrefs(ctx)
                                    }
                                    return result
                                }

                                // 2. Check Cipher.doFinal.in (when Tink encrypts JWT into EncryptedSharedPreferences)
                                if (inputBytes != null && inLen in 60..8192) {
                                    val jwtIn = extractJwtFromByteSlice(inputBytes, inOff, inLen)
                                    if (jwtIn.isNotEmpty()) {
                                        val norm = "Bearer $jwtIn"
                                        if (cachedAuthToken != norm) {
                                            DiagnosticLogger.logStep("EncryptedPrefs", "Auth JWT extracted from Cipher.doFinal.in (len=${jwtIn.length})")
                                        }
                                        checkAndSetToken(jwtIn, "Cipher.doFinal.in")
                                        return result
                                    }
                                }

                                // 3. Check Cipher.doFinal.out (when Tink decrypts JWT from EncryptedSharedPreferences)
                                if (outputBytes != null && outLen in 60..8192) {
                                    val jwtOut = extractJwtFromByteSlice(outputBytes, outOff, outLen)
                                    if (jwtOut.isNotEmpty()) {
                                        val norm = "Bearer $jwtOut"
                                        if (cachedAuthToken != norm) {
                                            DiagnosticLogger.logStep("EncryptedPrefs", "Auth JWT extracted from Cipher.doFinal.out (len=${jwtOut.length})")
                                        }
                                        checkAndSetToken(jwtOut, "Cipher.doFinal.out")
                                    }
                                }
                            } catch (_: Throwable) {}
                            return result
                        }
                    })
                    count++
                }
            }
            DiagnosticLogger.logStep("OrderInterceptor", "Hooked Cipher.doFinal ($count overloads)")
        } catch (t: Throwable) {
            DiagnosticLogger.logError("hookCipher", "Failed hooking Cipher.doFinal", t)
        }
    }

    internal val recentLogoutGuard401Count = AtomicInteger(0)
    @Volatile internal var lastLogoutGuardBlockRt: Long = 0L
    @Volatile internal var lastReal401Rt: Long = 0L

    private fun isKnownAutoLogoutStack(stack: String): Boolean {
        return stack.contains("hhf\$a.invokeSuspend") ||
            stack.contains("xJ3\$a.invokeSuspend") ||
            stack.contains("xa1\$a.r") ||
            stack.contains("ot40.clear") ||
            stack.contains("s2b.clear") ||
            stack.contains("N05.clear")
    }

    private fun shouldBlockAutoLogout(): Pair<Boolean, String> {
        val nowRt = SystemClock.elapsedRealtime()
        if (nowRt - lastReal401Rt > 30_000L) {
            recentLogoutGuard401Count.set(0)
        }
        val liveInfo = if (cachedAuthToken.isNotEmpty()) inspectJwtClaims(cachedAuthToken) else null
        val tokenValid = liveInfo != null && liveInfo.isSanedDriverToken && !liveInfo.isExpired
        val err401s = recentLogoutGuard401Count.get()
        if (tokenValid && err401s < 2) {
            return true to "exp=${liveInfo?.exp}, 401s=$err401s"
        }
        val reason = when {
            !tokenValid -> "token_missing_or_expired"
            else -> "real_401s=$err401s"
        }
        return false to reason
    }

    private val liteLogoutSpyLastLogMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun hookLiteLogoutSpy(module: XposedModule) {
        // 1. Read-only SharedPreferences.Editor.clear() watcher ONLY for ENCRYPTED_SANED_PREFERENCES / SANED_PREFERENCES
        try {
            val editorCls = Class.forName("android.app.SharedPreferencesImpl\$EditorImpl")
            val mClear = editorCls.getDeclaredMethod("clear")
            val outerField = editorCls.getDeclaredField("this\$0").apply { isAccessible = true }
            val fileField = Class.forName("android.app.SharedPreferencesImpl").getDeclaredField("mFile").apply { isAccessible = true }
            module.hook(mClear).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    try {
                        val ed = chain.thisObject
                        val prefsObj = ed?.let { outerField.get(it) }
                        val prefName = (prefsObj?.let { fileField.get(it) } as? File)?.name.orEmpty()
                        if (prefName.contains("SANED_PREFERENCES", ignoreCase = true)) {
                            val now = SystemClock.elapsedRealtime()
                            val last = liteLogoutSpyLastLogMs[prefName] ?: 0L
                            if (now - last >= 5_000L) {
                                liteLogoutSpyLastLogMs[prefName] = now
                                val caller = Throwable().stackTrace
                                    .drop(1)
                                    .filterNot { it.className.startsWith("dev.saned.") || it.className.startsWith("org.matrix.") }
                                    .take(10)
                                    .joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                DiagnosticLogger.logWarn("LogoutSpy", "clear() on '$prefName' | caller=$caller")
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
            // 1b. Read-only EditorImpl.remove(key) watcher ONLY for token-related keys in SANED_PREFERENCES
            val mRemove = editorCls.getDeclaredMethod("remove", String::class.java)
            module.hook(mRemove).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    try {
                        val remKey = (chain.args.getOrNull(0) as? String).orEmpty()
                        if (remKey.equals("token", ignoreCase = true) ||
                            remKey.contains("token", ignoreCase = true) ||
                            remKey.contains("session", ignoreCase = true)
                        ) {
                            val ed = chain.thisObject
                            val prefsObj = ed?.let { outerField.get(it) }
                            val prefName = (prefsObj?.let { fileField.get(it) } as? File)?.name.orEmpty()
                            if (prefName.contains("SANED_PREFERENCES", ignoreCase = true)) {
                                val now = SystemClock.elapsedRealtime()
                                val rateKey = "REM:$prefName:$remKey"
                                val last = liteLogoutSpyLastLogMs[rateKey] ?: 0L
                                if (now - last >= 5_000L) {
                                    liteLogoutSpyLastLogMs[rateKey] = now
                                    val caller = Throwable().stackTrace
                                        .drop(1)
                                        .filterNot { it.className.startsWith("dev.saned.") || it.className.startsWith("org.matrix.") }
                                        .take(10)
                                        .joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                    DiagnosticLogger.logWarn("LogoutSpy", "remove('$remKey') on '$prefName' | caller=$caller")
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        // 1c. Read-only ContextImpl.deleteSharedPreferences(name) watcher ONLY for SANED_PREFERENCES
        try {
            val ctxImplCls = Class.forName("android.app.ContextImpl")
            val mDelPrefs = ctxImplCls.getDeclaredMethod("deleteSharedPreferences", String::class.java)
            module.hook(mDelPrefs).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    try {
                        val delName = (chain.args.getOrNull(0) as? String).orEmpty()
                        if (delName.contains("SANED_PREFERENCES", ignoreCase = true)) {
                            val now = SystemClock.elapsedRealtime()
                            val rateKey = "DEL:$delName"
                            val last = liteLogoutSpyLastLogMs[rateKey] ?: 0L
                            if (now - last >= 5_000L) {
                                liteLogoutSpyLastLogMs[rateKey] = now
                                val caller = Throwable().stackTrace
                                    .drop(1)
                                    .filterNot { it.className.startsWith("dev.saned.") || it.className.startsWith("org.matrix.") }
                                    .take(10)
                                    .joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                DiagnosticLogger.logWarn("LogoutSpy", "deleteSharedPreferences('$delName') | caller=$caller")
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        // 2. Read-only HttpURLConnection 401/403 watcher (never blocks or alters response)
        try {
            val hucCls = Class.forName("java.net.HttpURLConnection")
            val mCode = hucCls.getDeclaredMethod("getResponseCode")
            module.hook(mCode).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val res = chain.proceed()
                    val code = (res as? Int) ?: return res
                    if (code == 401 || code == 403) {
                        try {
                            val conn = chain.thisObject as? java.net.HttpURLConnection
                            val url = conn?.url?.toString().orEmpty()
                            val host = conn?.url?.host.orEmpty()
                            val key = "$host:$code"
                            val now = SystemClock.elapsedRealtime()
                            if (code == 401 && (host.contains("saned", ignoreCase = true) || host.contains("jahez", ignoreCase = true))) {
                                lastReal401Rt = now
                                recentLogoutGuard401Count.incrementAndGet()
                            }
                            val last = liteLogoutSpyLastLogMs[key] ?: 0L
                            if (now - last >= 10_000L) {
                                liteLogoutSpyLastLogMs[key] = now
                                DiagnosticLogger.logWarn("LogoutSpy", "HTTP $code on ${url.take(140)}")
                            }
                        } catch (_: Throwable) {}
                    }
                    return res
                }
            })
        } catch (_: Throwable) {}
    }

    internal fun hookSharedPrefsClearDiagnostics(module: XposedModule, classLoader: ClassLoader) {
        var hooked = 0
        try {
            val editorCls = Class.forName("android.app.SharedPreferencesImpl\$EditorImpl")
            val mClear = editorCls.getDeclaredMethod("clear")
            module.hook(mClear).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    try {
                        val ed = chain.thisObject
                        var prefFileName = ""
                        try {
                            val outerField = ed?.javaClass?.getDeclaredField("this\$0")?.apply { isAccessible = true }
                            val prefsObj = outerField?.get(ed)
                            val fileField = prefsObj?.javaClass?.getDeclaredField("mFile")?.apply { isAccessible = true }
                            prefFileName = (fileField?.get(prefsObj) as? File)?.name ?: ""
                        } catch (_: Throwable) {}
                        val stack = Throwable().stackTrace.drop(1).take(12).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                        if (prefFileName.contains("SANED", ignoreCase = true) ||
                            prefFileName.contains("STREAM", ignoreCase = true) ||
                            prefFileName.contains("jahez", ignoreCase = true) ||
                            stack.contains("xgyqlw", ignoreCase = true) ||
                            stack.contains("jahez", ignoreCase = true) ||
                            stack.contains("saned", ignoreCase = true)
                        ) {
                            val triggerCtx = logoutCoroutineContext.get()
                            val ctxSuffix = if (!triggerCtx.isNullOrEmpty()) " | trigger=$triggerCtx" else ""
                            DiagnosticLogger.logWarn("LogoutDiag", "SharedPrefs.Editor.clear() on '$prefFileName'$ctxSuffix | stack=$stack")
                            val nowRt = SystemClock.elapsedRealtime()
                            if (prefFileName.contains("stream", ignoreCase = true) &&
                                (nowRt - lastLogoutGuardBlockRt < 1_500L)
                            ) {
                                val (canBlock, info) = shouldBlockAutoLogout()
                                if (canBlock) {
                                    DiagnosticLogger.logWarn(
                                        "LogoutGuard",
                                        "Blocked follow-up clear() on '$prefFileName' after premature logout ($info) | stack=$stack"
                                    )
                                    return ed
                                }
                            }
                            if (
                                !prefFileName.contains("stream", ignoreCase = true) &&
                                (prefFileName.contains("net.jahez.fleets.SharedPreferences", ignoreCase = true) ||
                                 prefFileName.contains("SANED_PREFERENCES", ignoreCase = true))
                            ) {
                                val (canBlock, info) = shouldBlockAutoLogout()
                                val isAutoClear = isKnownAutoLogoutStack(stack)
                                if (isAutoClear && canBlock) {
                                    lastLogoutGuardBlockRt = nowRt
                                    DiagnosticLogger.logWarn(
                                        "LogoutGuard",
                                        "Blocked premature clear() on '$prefFileName' (token valid, $info) | stack=$stack"
                                    )
                                    return ed
                                }
                                val allowReason = if (!isAutoClear) "manual_or_other_caller" else info
                                recentLogoutGuard401Count.set(0)
                                sanedPrefsConfirmedEmpty = true
                                hasLiveProcessToken = false
                                clearPersistedToken()
                                DiagnosticLogger.logWarn("LogoutGuard", "Allowed clear() on '$prefFileName' (reason=$allowReason) -> cleared cachedAuthToken & XposedProvider token")
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
            hooked++
        } catch (_: Throwable) {}
        try {
            val editorCls = Class.forName("android.app.SharedPreferencesImpl\$EditorImpl")
            val mRemove = editorCls.getDeclaredMethod("remove", String::class.java)
            module.hook(mRemove).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    try {
                        val keyArg = chain.args.firstOrNull()?.toString() ?: ""
                        if (keyArg.contains("token", ignoreCase = true) ||
                            keyArg.contains("refresh", ignoreCase = true) ||
                            keyArg.contains("auth", ignoreCase = true) ||
                            keyArg.contains("session", ignoreCase = true)
                        ) {
                            val ed = chain.thisObject
                            var prefFileName = ""
                            try {
                                val outerField = ed?.javaClass?.getDeclaredField("this\$0")?.apply { isAccessible = true }
                                val prefsObj = outerField?.get(ed)
                                val fileField = prefsObj?.javaClass?.getDeclaredField("mFile")?.apply { isAccessible = true }
                                prefFileName = (fileField?.get(prefsObj) as? File)?.name ?: ""
                            } catch (_: Throwable) {}
                            if (!prefFileName.contains("stream", ignoreCase = true) &&
                                (prefFileName.contains("SANED", ignoreCase = true) ||
                                 prefFileName.contains("jahez", ignoreCase = true))
                            ) {
                                val stack = Throwable().stackTrace.drop(1).take(10).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                val triggerCtx = logoutCoroutineContext.get()
                                val ctxSuffix = if (!triggerCtx.isNullOrEmpty()) " | trigger=$triggerCtx" else ""
                                DiagnosticLogger.logWarn("LogoutDiag", "SharedPrefs.Editor.remove(key='$keyArg') on '$prefFileName'$ctxSuffix | stack=$stack")
                                val nowRt = SystemClock.elapsedRealtime()
                                if (isKnownAutoLogoutStack(stack) || (nowRt - lastLogoutGuardBlockRt < 5_000L)) {
                                    val (canBlock, info) = shouldBlockAutoLogout()
                                    if (canBlock) {
                                        lastLogoutGuardBlockRt = nowRt
                                        DiagnosticLogger.logWarn("LogoutGuard", "Blocked premature remove(key='$keyArg') on '$prefFileName' ($info)")
                                        return ed
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {}
                    return chain.proceed()
                }
            })
            hooked++
        } catch (_: Throwable) {}
        try {
            val encEdCls = Class.forName("androidx.security.crypto.EncryptedSharedPreferences\$Editor", false, classLoader)
            for (mName in listOf("clear", "remove")) {
                val m = if (mName == "clear") encEdCls.getDeclaredMethod("clear") else encEdCls.getDeclaredMethod("remove", String::class.java)
                module.hook(m).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        try {
                            val keyArg = if (mName == "remove") chain.args.firstOrNull()?.toString() ?: "" else "*"
                            if (mName == "clear" || keyArg.contains("token", ignoreCase = true) || keyArg.contains("auth", ignoreCase = true) || keyArg.contains("session", ignoreCase = true)) {
                                val stack = Throwable().stackTrace.drop(1).take(12).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                DiagnosticLogger.logWarn("LogoutDiag", "EncryptedPrefs.Editor.$mName(key='$keyArg') | stack=$stack")
                                if (mName == "clear" || keyArg.equals("token", ignoreCase = true)) {
                                    sanedPrefsConfirmedEmpty = true
                                    hasLiveProcessToken = false
                                    clearPersistedToken()
                                }
                            }
                        } catch (_: Throwable) {}
                        return chain.proceed()
                    }
                })
                hooked++
            }
        } catch (_: Throwable) {}
        if (hooked > 0) {
            DiagnosticLogger.logStep("LogoutDiag", "Hooked SharedPrefs/EncryptedPrefs clear & token-remove diagnostics ($hooked)")
        }
    }

    internal val logoutCoroutineContext = ThreadLocal<String?>()

    private fun sanitizeDiagText(raw: String, maxLen: Int = 220): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace(Regex("Bearer\\s+[A-Za-z0-9._-]+", RegexOption.IGNORE_CASE), "Bearer <redacted>")
            .replace(Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*"), "<jwt>")
            .replace("\n", " ")
            .replace("\r", "")
            .take(maxLen)
    }

    private fun describeCoroutineArgAndFields(contObj: Any?, arg0: Any?): String {
        val parts = ArrayList<String>()
        if (arg0 != null && arg0 !== Unit) {
            val clsName = arg0.javaClass.name
            val rawStr = try { arg0.toString() } catch (_: Throwable) { "" }
            val extra = if (arg0 is Throwable) {
                val causeStr = arg0.cause?.let { "${it.javaClass.simpleName}:${it.message}" } ?: ""
                "err=${arg0.javaClass.name}:${arg0.message ?: ""} cause=$causeStr"
            } else {
                "arg=$clsName(${sanitizeDiagText(rawStr, 140)})"
            }
            parts.add(extra)
        }
        if (contObj != null) {
            try {
                for (f in contObj.javaClass.declaredFields) {
                    if (f.name == "label" || f.name.startsWith("L\$")) {
                        f.isAccessible = true
                        val v = f.get(contObj) ?: continue
                        val s = sanitizeDiagText(v.toString(), 80)
                        if (s.isNotEmpty()) parts.add("${f.name}=${v.javaClass.simpleName}($s)")
                    }
                }
            } catch (_: Throwable) {}
        }
        return parts.joinToString("; ")
    }

    internal fun hookLogoutNetworkDiagnostics(module: XposedModule, classLoader: ClassLoader) {
        var hooked = 0

        // 1. Hook HttpURLConnection.getResponseCode() for non-OkHttp calls
        try {
            val hucCls = Class.forName("java.net.HttpURLConnection")
            val mCode = hucCls.getDeclaredMethod("getResponseCode")
            module.hook(mCode).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val res = chain.proceed()
                    try {
                        val code = res as? Int ?: return res
                        val conn = chain.thisObject as? java.net.HttpURLConnection ?: return res
                        val urlStr = conn.url?.toString() ?: ""
                        if ((urlStr.contains("saned.io", ignoreCase = true) || urlStr.contains("jahez.net", ignoreCase = true)) &&
                            (code >= 400 || urlStr.contains("logout", ignoreCase = true) || urlStr.contains("auth", ignoreCase = true) || urlStr.contains("refresh", ignoreCase = true))
                        ) {
                            val respMsg = try { sanitizeDiagText(conn.responseMessage ?: "", 120) } catch (_: Throwable) { "" }
                            DiagnosticLogger.logWarn("LogoutDiag", "HttpURLConnection HTTP $code ($respMsg) on $urlStr")
                        }
                    } catch (_: Throwable) {}
                    return res
                }
            })
            hooked++
        } catch (_: Throwable) {}

        // 2. Hook Retrofit HttpException with R8-safe reflection on fields & nested raw Response
        try {
            val httpExCls = Class.forName("retrofit2.HttpException", false, classLoader)
            for (ctor in httpExCls.declaredConstructors) {
                if (ctor.parameterTypes.size == 1) {
                    module.hook(ctor).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val res = chain.proceed()
                            try {
                                val exObj = chain.thisObject
                                val exMsg = try { (exObj as? Throwable)?.message ?: "" } catch (_: Throwable) { "" }
                                val resp = chain.args.firstOrNull()
                                val details = StringBuilder()
                                if (exMsg.isNotEmpty()) details.append("exMsg='").append(sanitizeDiagText(exMsg, 120)).append("' ")
                                if (resp != null) {
                                    val rStr = try { sanitizeDiagText(resp.toString(), 180) } catch (_: Throwable) { "" }
                                    if (rStr.isNotEmpty()) details.append("resp=").append(rStr).append(" ")
                                    try {
                                        for (f in resp.javaClass.declaredFields) {
                                            f.isAccessible = true
                                            val fv = f.get(resp) ?: continue
                                            val fs = sanitizeDiagText(fv.toString(), 140)
                                            if (fs.contains("http", ignoreCase = true) ||
                                                fs.contains("Response{", ignoreCase = true) ||
                                                fs.contains("401") || fs.contains("403") || fs.contains("400") || fs.contains("500")
                                            ) {
                                                details.append(f.name).append("=").append(fs).append(" ")
                                            }
                                        }
                                    } catch (_: Throwable) {}
                                }
                                val stack = Throwable().stackTrace.drop(1).take(6).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                                val detailsStr = details.toString().trim()
                                if (detailsStr.contains("HTTP 401") && detailsStr.contains("gateway.saned.io") && !detailsStr.contains("active/-1")) {
                                    val nowRt = SystemClock.elapsedRealtime()
                                    lastReal401Rt = nowRt
                                    if (nowRt - lastLogoutGuardBlockRt < 30_000L) {
                                        val c = recentLogoutGuard401Count.incrementAndGet()
                                        DiagnosticLogger.logWarn("LogoutGuard", "Real HTTP 401 after blocked clear (count=$c/2) | $detailsStr")
                                    }
                                }
                                DiagnosticLogger.logWarn("LogoutDiag", "Retrofit HttpException | $detailsStr | stack=$stack")
                            } catch (_: Throwable) {}
                            return res
                        }
                    })
                    hooked++
                }
            }
        } catch (_: Throwable) {}



        // 3. Hook known logout-clear coroutine entrypoints (hhf$a for v40110, xa1$a for v40104)
        val coroutineTargets = listOf(
            "hhf\$a" to "invokeSuspend",
            "xa1\$a" to "r"
        )
        for ((clsName, methodName) in coroutineTargets) {
            try {
                val cls = Class.forName(clsName, false, classLoader)
                for (m in cls.declaredMethods) {
                    if (m.name == methodName && m.parameterTypes.size == 1) {
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                val prev = logoutCoroutineContext.get()
                                val desc = try {
                                    describeCoroutineArgAndFields(chain.thisObject, chain.args.firstOrNull())
                                } catch (_: Throwable) { "" }
                                if (desc.isNotEmpty()) {
                                    logoutCoroutineContext.set("$clsName.$methodName -> $desc")
                                }
                                // Do NOT abort hhf$a.invokeSuspend / xa1$a.r outright; it breaks normal Home/tab lifecycle.
                                // LogoutGuard enforces protection specifically at EditorImpl.clear() on SANED_PREFERENCES.xml.
                                return try {
                                    chain.proceed()
                                } finally {
                                    logoutCoroutineContext.set(prev)
                                }
                            }
                        })
                        hooked++
                    }
                }
            } catch (_: Throwable) {}
        }

        DiagnosticLogger.logStep("LogoutDiag", "Hooked logout network & coroutine diagnostics ($hooked)")
    }

    internal val isInsideJsonHook = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    internal val recentMemoryJsonHashes = java.util.Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    internal var lastUiResumeSyncRealtime: Long = 0L
    internal val cachedWmgInstance: Any? by lazy {
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            wmgClass.getMethod("getInstance").invoke(null)
        } catch (_: Throwable) { null }
    }
    internal val cachedWmgViewsField: java.lang.reflect.Field? by lazy {
        try {
            Class.forName("android.view.WindowManagerGlobal").getDeclaredField("mViews").apply { isAccessible = true }
        } catch (_: Throwable) { null }
    }

    internal fun hookJsonConstructors(module: XposedModule) {
        try {
            val jsonConst = JSONObject::class.java.getConstructor(String::class.java)
            module.hook(jsonConst).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val res = chain.proceed()
                    if (isInsideJsonHook.get() == true) return res
                    val str = chain.args.getOrNull(0) as? String ?: return res
                    if (str.length in 60..65536 && str.contains("eyJ")) {
                        try {
                            val jwt = extractJwtFromString(str)
                            if (jwt.isNotEmpty()) {
                                checkAndSetToken(jwt, "JsonJwt")
                            }
                        } catch (_: Throwable) {}
                    }
                    if (str.length in 25..65536) {
                        val hasOrderKeyword = str.contains("dispatch", ignoreCase = true) ||
                            str.contains("order", ignoreCase = true) ||
                            str.contains("pickup", ignoreCase = true) ||
                            str.contains("referenceId", ignoreCase = true)
                        if (hasOrderKeyword) {
                            val h = str.hashCode()
                            if (recentMemoryJsonHashes.size > 400) recentMemoryJsonHashes.clear()
                            if (recentMemoryJsonHashes.add(h)) {
                                CoroutineScope(Dispatchers.Default).launch {
                                    isInsideJsonHook.set(true)
                                    try {
                                        findAndParseEmbeddedJson(str, "Memory JSON 🧠")
                                    } catch (_: Throwable) {
                                    } finally {
                                        isInsideJsonHook.set(false)
                                    }
                                }
                            }
                        }
                    }
                    return res
                }
            })
        } catch (_: Throwable) {}
    }

    internal fun hookDialogShow(module: XposedModule) {
        try {
            val mShow = Dialog::class.java.getDeclaredMethod("show")
            module.hook(mShow).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val res = chain.proceed()
                    val dialog = chain.thisObject as? Dialog
                    if (dialog != null) {
                        mainHandler.postDelayed({
                            try {
                                val dView = dialog.window?.decorView
                                val act = currentActivity
                                if (dView != null && act != null) {
                                    findAndTriggerOrder(dView, act, System.currentTimeMillis())
                                }
                            } catch (_: Throwable) {}
                        }, 50)
                    }
                    return res
                }
            })
        } catch (_: Throwable) {}
    }

    internal fun onTargetActivityActive(act: Activity) {
        currentActivity = act
        val appCtx = act.applicationContext ?: act
        initAppContext(appCtx)
        attachFloatingOverlayToActivity(act)
        startScreenWatcher()
        startActiveServerPolling()

        val actName = act.javaClass.name
        if (actName.contains("Dispatch", ignoreCase = true) || actName.contains("Order", ignoreCase = true)) {
            scanAllRoots()
        }

        val nowRt = SystemClock.elapsedRealtime()
        if (nowRt - lastUiResumeSyncRealtime > 6000L) {
            lastUiResumeSyncRealtime = nowRt
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    if (cachedAuthToken.isEmpty()) {
                        scanAllSharedPreferencesForTokens(appCtx)
                    }
                    requestSettingsFromAssistant()
                } catch (_: Throwable) {}
            }
        }
    }

    internal fun hookUI(module: XposedModule, classLoader: ClassLoader) {
        try {
            val mResume = Activity::class.java.getDeclaredMethod("onResume")
            module.hook(mResume).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    val act = chain.thisObject as? Activity
                    if (act != null && (act.packageName == "net.jahez.fleets" || act.packageName.contains("jahez"))) {
                        onTargetActivityActive(act)
                    }
                    return result
                }
            })
        } catch (_: Throwable) {}

        try {
            val mFocus = Activity::class.java.getDeclaredMethod("onWindowFocusChanged", Boolean::class.javaPrimitiveType)
            module.hook(mFocus).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    val hasFocus = chain.args[0] as? Boolean ?: false
                    val act = chain.thisObject as? Activity
                    if (hasFocus && act != null && (act.packageName == "net.jahez.fleets" || act.packageName.contains("jahez"))) {
                        onTargetActivityActive(act)
                    }
                    return result
                }
            })
        } catch (_: Throwable) {}
    }

    fun getAllRootViews(): List<View> {
        val result = mutableListOf<View>()
        try {
            val wmg = cachedWmgInstance
            val fViews = cachedWmgViewsField
            if (wmg != null && fViews != null) {
                val list = fViews.get(wmg) as? List<*>
                if (list != null) {
                    synchronized(list) {
                        for (item in list) {
                            if (item is View) {
                                result.add(item)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        if (result.isEmpty()) {
            currentActivity?.window?.decorView?.let { result.add(it) }
        }
        return result
    }

    fun startScreenWatcher() {
        if (isScreenWatcherActive) return
        isScreenWatcherActive = true

        mainHandler.post(object : Runnable {
            override fun run() {
                var nextDelayMs = 1200L
                try {
                    val act = currentActivity
                    if (isMasterRunning && act != null && !act.isFinishing && !act.isDestroyed) {
                        val actName = act.javaClass.name
                        val isOrderScreen = actName == Native.safeE() || actName.contains("Dispatch", ignoreCase = true) || actName.contains("Order", ignoreCase = true)
                        if (isOrderScreen) {
                            if (isAndroid17Mode) {
                                nextDelayMs = 250L
                                if (apiInFlightIds.isEmpty()) {
                                    currentActivity?.window?.decorView?.rootView?.let { dismissTwentyMinuteWarningIfPresent(it) }
                                    scanAllRoots()
                                }
                            } else {
                                nextDelayMs = 80L
                                scanAllRoots()
                            }
                        } else {
                            nextDelayMs = 1500L
                            val roots = getAllRootViews()
                            if (roots.size > 2) {
                                nextDelayMs = 600L
                                scanAllRoots(roots)
                            }
                        }
                    }
                } catch (_: Throwable) {}
                mainHandler.postDelayed(this, nextDelayMs)
            }
        })
    }

    fun scanAllRoots(preFetchedRoots: List<View>? = null) {
        val act = currentActivity ?: return
        if (act.isFinishing || act.isDestroyed) return
        val roots = preFetchedRoots ?: getAllRootViews()
        val startTime = System.currentTimeMillis()

        for (root in roots.reversed()) {
            try {
                if (root.isShown && root.visibility == View.VISIBLE) {
                    val handled = findAndTriggerOrder(root, act, startTime)
                    if (handled) return
                }
            } catch (_: Throwable) {}
        }

        for (root in roots) {
            try {
                if (root.isShown && root.visibility == View.VISIBLE) {
                    val clicked = scanHomeScreenOrderCards(root, act)
                    if (clicked) return
                }
            } catch (_: Throwable) {}
        }
    }

    @Volatile internal var pollRateLimitCooldownUntil: Long = 0L

    fun startActiveServerPolling() {
        if (!isPollingRunning.compareAndSet(false, true)) return
        CoroutineScope(Dispatchers.IO).launch {
            while (true) {
                try {
                    val nowRt = SystemClock.elapsedRealtime()
                    if (isMasterRunning && isActivePolling && apiInFlightIds.isEmpty() && nowRt >= pollRateLimitCooldownUntil) {
                        if (cachedAuthToken.isEmpty()) {
                            readPersistedToken()
                        }
                        if (cachedAuthToken.isNotEmpty()) {
                            pollServerForAvailableOrders()
                        }
                    }
                } catch (_: Throwable) {}
                val delayMs = if (pollIntervalSec <= 0.55f) 550L else (pollIntervalSec * 1000).toLong().coerceAtMost(1200L)
                delay(delayMs)
            }
        }
    }

    internal var failedPollingCount = 0

    internal fun pollServerForAvailableOrders() {
        if (!DiagnosticLogger.hookBootstrapLoop) return
        if (apiInFlightIds.isNotEmpty() || SystemClock.elapsedRealtime() < pollRateLimitCooldownUntil) return
        val ctx = resolveApplicationContext() ?: currentActivity
        if (cachedAuthToken.isEmpty() && ctx != null) readExactJahezEncryptedPrefs(ctx)
        var token = cachedAuthToken
        if (token.isNotEmpty() && inspectJwtClaims(token)?.isExpired == true && ctx != null) {
            readExactJahezEncryptedPrefs(ctx)
            token = cachedAuthToken
        }
        if (token.isEmpty() || inspectJwtClaims(token)?.isExpired == true) return
        val clientToUse = httpClient

        if (Native.isLoaded) {
  try {
      if (ctx != null) Native.safeA(ctx, "dev.jing.sanedhook")
      val effCipher = capturedDriverCipherB64.ifEmpty { cachedHeaders["x-unique-Identifier"] ?: cachedHeaders["X-Unique-Identifier"] ?: "" }
      val rawTok = if (token.startsWith("Bearer ", ignoreCase = true)) token.substring(7).trim() else token.trim()
      val spec = Native.safeB(2, 0, rawTok, cachedLanguage, effCipher)
      if (spec.size >= 2 && spec[1].startsWith("http")) {
          pollingHits.incrementAndGet()
          val rb = Request.Builder().url(spec[1]).get()
          var idx = 2
          while (idx + 1 < spec.size) { rb.header(spec[idx], spec[idx + 1]); idx += 2 }
          if (effCipher.isNotEmpty()) rb.header("x-unique-Identifier", effCipher)
          lastSocketTouchRealtime = SystemClock.elapsedRealtime()
          val resp = clientToUse.newCall(rb.build()).execute()
          val code = resp.code
          val pollCfRay = resp.header("cf-ray") ?: ""
          lastHttpResponseCode = code
          val body = resp.body?.string() ?: ""
          resp.close()
          if (code == 429 || code == 503) {
              pollRateLimitCooldownUntil = SystemClock.elapsedRealtime() + 1200L
              DiagnosticLogger.logWarn("429-DIAG", "Background Poll GET ${spec[1]} returned HTTP $code -> pausing poll for 20s | cipherLen=${effCipher.length} | body=${body.take(220).replace("\n", " ")}")
              return
          }
          if (code == 401 || code == 403) {
              DiagnosticLogger.logWarn("LogoutDiag", "Background Poll HTTP $code on ${spec[1]} (cfRay=$pollCfRay) | body=${body.take(220).replace("\n", " ")}")
              // Never blindly blank cachedAuthToken to "" before replacement is loaded, preventing hasToken=false race!
              val prevTok = cachedAuthToken
              cachedEncPrefs = null
              if (ctx != null) readExactJahezEncryptedPrefs(ctx)
              if (cachedAuthToken.isEmpty() && prevTok.isNotEmpty()) {
                  val claims = inspectJwtClaims(prevTok)
                  if (claims != null && !claims.isExpired && claims.isSanedDriverToken) {
                      cachedAuthToken = prevTok
                  }
              }
          } else if (code in 200..299 && body.isNotEmpty()) {
              failedPollingCount = 0
              findAndParseEmbeddedJson(body, "Server Polling (POLL) ⚡")
              reconcileLiveActiveOrdersFromServer(body)
              return
          }
      }
  } catch (_: Throwable) {}
        }
    }

    internal fun processHttpResponse(response: Any) {
        try {
            val requestMethod = response.javaClass.getMethod("request")
            val request = requestMethod.invoke(response) ?: return
            captureRequestMetadata(request)

            val codeMethod = response.javaClass.getMethod("code")
            val code = codeMethod.invoke(response) as? Int ?: 200
            lastHttpResponseCode = code

            val urlMethod = request.javaClass.getMethod("url")
            val url = urlMethod.invoke(request).toString()

            var json = ""
            try {
                val peekBodyMethod = response.javaClass.getMethod("peekBody", Long::class.javaPrimitiveType)
                val bodyCopy = peekBodyMethod.invoke(response, 1024L * 1024L)
                if (bodyCopy != null) {
                    val stringMethod = bodyCopy.javaClass.getMethod("string")
                    json = stringMethod.invoke(bodyCopy) as? String ?: ""
                }
            } catch (_: Throwable) {}

            if ((url.contains("saned.io", ignoreCase = true) || url.contains("jahez.net", ignoreCase = true)) &&
                (code == 401 || code == 403 || url.contains("logout", ignoreCase = true) ||
                    (code >= 400 && (url.contains("auth", ignoreCase = true) || url.contains("token", ignoreCase = true) || url.contains("refresh", ignoreCase = true))))
            ) {
                val cfRayHdr = try {
                    response.javaClass.getMethod("header", String::class.java).invoke(response, "cf-ray")?.toString() ?: ""
                } catch (_: Throwable) { "" }
                DiagnosticLogger.logWarn(
                    "LogoutDiag",
                    "Saned App HTTP $code on $url (cfRay=$cfRayHdr) | body=${json.take(220).replace("\n", " ")}"
                )
            }
            if (url.contains("dispatch", ignoreCase = true) && (code >= 400 || url.contains("accept", ignoreCase = true) || url.contains("reject", ignoreCase = true))) {
                DiagnosticLogger.logStep(
                    "OkHttp-Hook",
                    "Intercepted Jahez HTTP $code on $url | cipherLen=${capturedDriverCipherB64.length} | body=${json.take(260).replace("\n", " ")}"
                )
                if (url.contains("accept-dispatch", ignoreCase = true) && code in 200..299) {
                    val oid = url.substringAfterLast("/").filter { it.isDigit() }.take(9).toIntOrNull() ?: 0
                    if (oid > 0) {
                        apiConfirmedAcceptIds.add(oid)
                        markOrderLiveActive(oid.toString())
                        playAlertSound()
                    }
                }
            }
            if (json.isNotEmpty() && (url.contains("order", ignoreCase = true) || 
                                     url.contains("dispatch", ignoreCase = true) || 
                                     url.contains("fleet", ignoreCase = true) || 
                                     url.contains("trip", ignoreCase = true) || 
                                     json.contains("order", ignoreCase = true) || 
                                     json.contains("price", ignoreCase = true))) {
                findAndParseEmbeddedJson(json, "HTTP (OkHttp) 🌐")
            }
        } catch (_: Throwable) {}
    }

    fun findAndParseEmbeddedJson(text: String, source: String) {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseOrderJson(trimmed, source)
            return
        }

        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace != -1 && lastBrace > firstBrace) {
            parseOrderJson(trimmed.substring(firstBrace, lastBrace + 1), source)
        }

        val firstBracket = trimmed.indexOf('[')
        val lastBracket = trimmed.lastIndexOf(']')
        if (firstBracket != -1 && lastBracket > firstBracket) {
            parseOrderJson(trimmed.substring(firstBracket, lastBracket + 1), source)
        }
    }

    internal fun parseOrderJson(rawJson: String, channelSource: String) {
        try {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return

            if (trimmed.startsWith("[")) {
                val array = JSONArray(trimmed)
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i)
                    if (item != null) {
                        extractAndProcessOrderJson(item, channelSource)
                    }
                }
                return
            }

            val json = JSONObject(trimmed)
            extractAndProcessOrderJson(json, channelSource)

            val dispatchesKey = Native.safeM().getOrNull(0) ?: "dispatches"
            val dataArray = json.optJSONArray(dispatchesKey) ?: json.optJSONArray("data") ?: json.optJSONArray("orders") ?: json.optJSONArray("result")
            if (dataArray != null) {
                for (i in 0 until dataArray.length()) {
                    val item = dataArray.optJSONObject(i)
                    if (item != null) {
                        extractAndProcessOrderJson(item, channelSource)
                    }
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun extractFirstString(json: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val v = json.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        // Case-insensitive & normalized underscore fallback for SQLite/Room columns
        val keyMap = HashMap<String, String>()
        val it = json.keys()
        while (it.hasNext()) {
            val actualKey = it.next()
            keyMap[actualKey.lowercase(Locale.US)] = actualKey
            keyMap[actualKey.lowercase(Locale.US).replace("_", "")] = actualKey
        }
        for (k in keys) {
            val lk = k.lowercase(Locale.US)
            val matchedKey = keyMap[lk] ?: keyMap[lk.replace("_", "")]
            if (matchedKey != null) {
                val v = json.optString(matchedKey, "").trim()
                if (v.isNotEmpty() && v != "null") return v
            }
        }
        return ""
    }

    internal fun extractFirstDouble(json: JSONObject, vararg keys: String): Double {
        for (k in keys) {
            if (json.has(k)) {
                val d = json.optDouble(k, 0.0)
                if (!d.isNaN() && d > 0.0) return d
            }
        }
        val keyMap = HashMap<String, String>()
        val it = json.keys()
        while (it.hasNext()) {
            val actualKey = it.next()
            keyMap[actualKey.lowercase(Locale.US)] = actualKey
            keyMap[actualKey.lowercase(Locale.US).replace("_", "")] = actualKey
        }
        for (k in keys) {
            val lk = k.lowercase(Locale.US)
            val matchedKey = keyMap[lk] ?: keyMap[lk.replace("_", "")]
            if (matchedKey != null) {
                val d = json.optDouble(matchedKey, 0.0)
                if (!d.isNaN() && d > 0.0) return d
            }
        }
        return 0.0
    }

    internal fun extractAndProcessOrderJson(json: JSONObject, channelSource: String, isFromLocalDb: Boolean = false) {
        try {
            var orderId = extractFirstString(json, "requestId", "dispatchId", "order_number", "order_id", "orderNumber", "orderId", "id", "referenceId", "code", "trip_id", "tripId")
            var reference = extractFirstString(json, "referenceId", "reference", "requestId", "order_number", "orderNumber", "order_code", "code", "id")
            var price = extractFirstDouble(json, "deliveryPrice", "price", "delivery_cost", "delivery_fee", "deliveryFee", "deliveryCost", "driver_fee", "driverFee", "earning", "amount", "total")
            val bonusVal = extractFirstDouble(json, "bonus", "bonusAmount", "extraBonus")
            if (bonusVal > 0.0) price += bonusVal
            var dist = extractFirstDouble(json, "distance", "km", "distance_to_pickup", "distance_in_km", "distanceInKm", "distanceKm")
            var restaurant = extractFirstString(json, "vendorName", "restaurantName", "storeName", "store_name", "restaurant_name", "store_name_ar", "store_name_en", "restaurant_name_ar", "restaurant_name_en", "branch_name", "branchName", "vendor_name", "merchant_name", "merchantName", "shop_name", "shopName", "pickup_name", "pickupName", "restaurant", "store")
            var customerName = extractFirstString(json, "customer_name", "client_name", "customerName", "clientName", "recipient_name", "user_name", "customer")
            var customerPhone = extractFirstString(json, "clientPhone", "contactNumber", "customer_phone", "client_phone", "customerPhone", "phone", "mobile", "contact_number")
            var address = extractFirstString(json, "customer_address", "delivery_address", "dropoff_address", "address", "dropoffLocation", "destination_address", "location_address")
            var cashAmount = extractFirstDouble(json, "collectionAmount", "cash_amount", "cashAmount", "collect_cash", "cod_amount", "cod", "cash", "cash_to_collect")
            var foodPrice = extractFirstDouble(json, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "invoice_amount", "subTotal", "sub_total", "itemsAmount", "items_amount", "collectionAmount", "cashAmount")
            var paymentMethod = extractFirstString(json, "paymentMethod", "payment_method", "paymentType", "payment_type", "paymentMode")
            var currency = extractFirstString(json, "currency", "currencyCode", "curr").ifEmpty { "SAR" }
            var status = extractFirstString(json, "dispatchType", "status", "order_status", "state").ifEmpty { "Accepted ✅" }

            val dataObj = json.optJSONObject("data") ?: json.optJSONObject("order") ?: json.optJSONObject("trip") ?: json.optJSONObject("payload")
            if (dataObj != null) {
                if (orderId.isEmpty()) orderId = extractFirstString(dataObj, "requestId", "dispatchId", "order_number", "order_id", "orderNumber", "orderId", "id", "code", "trip_id", "tripId")
                if (reference.isEmpty()) reference = extractFirstString(dataObj, "referenceId", "reference", "order_number", "orderNumber", "order_code", "code", "id")
                if (price == 0.0) price = extractFirstDouble(dataObj, "deliveryPrice", "price", "delivery_cost", "delivery_fee", "deliveryFee", "deliveryCost", "driver_fee", "driverFee", "earning", "amount", "total")
                if (dist == 0.0) dist = extractFirstDouble(dataObj, "distance", "km", "distance_to_pickup", "distance_in_km", "distanceInKm", "distanceKm")
                if (restaurant.isEmpty()) restaurant = extractFirstString(dataObj, "vendorName", "store_name", "restaurant_name", "storeName", "restaurantName", "vendor_name", "vendorName", "shop_name", "shopName", "name", "restaurant")
                if (customerName.isEmpty()) customerName = extractFirstString(dataObj, "customer_name", "client_name", "customerName", "clientName", "recipient_name", "user_name", "customer")
                if (customerPhone.isEmpty()) customerPhone = extractFirstString(dataObj, "clientPhone", "contactNumber", "customer_phone", "client_phone", "customerPhone", "phone", "mobile", "contact_number")
                if (address.isEmpty()) address = extractFirstString(dataObj, "customer_address", "delivery_address", "dropoff_address", "address", "dropoffLocation", "destination_address", "location_address")
                if (cashAmount == 0.0) cashAmount = extractFirstDouble(dataObj, "collectionAmount", "cash_amount", "cashAmount", "collect_cash", "cod_amount", "cod", "cash", "cash_to_collect")
                if (foodPrice == 0.0) foodPrice = extractFirstDouble(dataObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "invoice_amount", "subTotal", "sub_total", "itemsAmount", "items_amount", "collectionAmount")
                if (paymentMethod.isEmpty()) paymentMethod = extractFirstString(dataObj, "paymentMethod", "payment_method", "paymentType", "payment_type")
                val s = extractFirstString(dataObj, "status", "order_status", "state")
                if (s.isNotEmpty()) status = s
            }

            val custObj = json.optJSONObject("customer") ?: dataObj?.optJSONObject("customer") ?: json.optJSONObject("client") ?: dataObj?.optJSONObject("client")
            if (custObj != null) {
                if (customerName.isEmpty()) customerName = extractFirstString(custObj, "subscriberName", "name", "full_name", "customer_name")
                if (customerPhone.isEmpty()) customerPhone = extractFirstString(custObj, "clientPhone", "contactNumber", "phone", "mobile", "phone_number")
            }

            val dropoffObj = json.optJSONObject("dropoff") ?: dataObj?.optJSONObject("dropoff") ?: json.optJSONObject("delivery") ?: dataObj?.optJSONObject("delivery")
            if (dropoffObj != null) {
                if (address.isEmpty()) address = extractFirstString(dropoffObj, "address", "location_name", "formatted_address", "name")
            }

            val pickupObj = json.optJSONObject("pickup") ?: dataObj?.optJSONObject("pickup") ?: json.optJSONObject("store") ?: dataObj?.optJSONObject("store") ?: json.optJSONObject("branch") ?: dataObj?.optJSONObject("branch") ?: json.optJSONObject("vendor") ?: dataObj?.optJSONObject("vendor")
            if (pickupObj != null) {
                if (restaurant.isEmpty()) restaurant = extractFirstString(pickupObj, "vendorName", "name", "store_name", "restaurant_name")
            }

            val paymentObj = json.optJSONObject("payment") ?: dataObj?.optJSONObject("payment")
            if (paymentObj != null) {
                if (price == 0.0) price = extractFirstDouble(paymentObj, "deliveryPrice", "price", "delivery_cost", "delivery_fee", "deliveryFee", "deliveryCost", "driver_fee", "driverFee")
                if (cashAmount == 0.0) cashAmount = extractFirstDouble(paymentObj, "collectionAmount", "cash_amount", "cashAmount", "collect_cash", "cod_amount", "cod", "cash", "cash_to_collect")
                if (foodPrice == 0.0) foodPrice = extractFirstDouble(paymentObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "invoice_amount", "subTotal", "sub_total", "itemsAmount", "items_amount", "collectionAmount", "cashAmount", "amount")
                if (paymentMethod.isEmpty()) paymentMethod = extractFirstString(paymentObj, "paymentMethod", "payment_method", "paymentType", "type", "mode")
                val pCurr = extractFirstString(paymentObj, "currencyCode", "currency", "curr")
                if (pCurr.isNotEmpty()) currency = pCurr
            }
            if (foodPrice == 0.0 && cashAmount > 0.0) {
                foodPrice = cashAmount
            }

            // Coordinate-based Haversine distance calculation matching Lb11.e, Ls90.g, and Lqz.a
            var custDist = 0.0
            var pLat = extractFirstDouble(json, "dispatchPickupLat", "pickupLatitude", "pickup_lat", "pickupLat", "store_lat", "branch_lat", "restaurant_lat")
            var pLng = extractFirstDouble(json, "dispatchPickupLng", "pickupLongitude", "pickup_lng", "pickupLng", "pickup_lon", "store_lng", "branch_lng", "restaurant_lng")
            var dLat = extractFirstDouble(json, "dispatchDestLat", "destinationLatitude", "dest_lat", "destLat", "dropoff_lat", "customer_lat")
            var dLng = extractFirstDouble(json, "dispatchDestLng", "destinationLongitude", "dest_lng", "destLng", "dropoff_lng", "customer_lng")
            run {
                if (pLat == 0.0 && pickupObj != null) {
                    val pLocObj = pickupObj.optJSONObject("location")
                    pLat = extractFirstDouble(pickupObj, "lat", "latitude").let { if (it != 0.0) it else if (pLocObj != null) extractFirstDouble(pLocObj, "lat", "latitude") else 0.0 }
                    pLng = extractFirstDouble(pickupObj, "lng", "lon", "longitude").let { if (it != 0.0) it else if (pLocObj != null) extractFirstDouble(pLocObj, "lng", "lon", "longitude") else 0.0 }
                    val coords = pickupObj.optJSONArray("coordinates") ?: pickupObj.optJSONArray("location") ?: pLocObj?.optJSONArray("coordinates")
                    if (coords != null && coords.length() >= 2) {
                        val c0 = coords.optDouble(0, 0.0)
                        val c1 = coords.optDouble(1, 0.0)
                        if (c1 in 15.0..35.0 && c0 in 34.0..56.0) { pLng = c0; pLat = c1 }
                        else if (c0 in 15.0..35.0) { pLat = c0; pLng = c1 }
                        else { pLng = c0; pLat = c1 }
                    }
                }
                val destObj = json.optJSONObject("destination") ?: dataObj?.optJSONObject("destination") ?: dropoffObj
                if (dLat == 0.0 && destObj != null) {
                    val dLocObj = destObj.optJSONObject("location")
                    dLat = extractFirstDouble(destObj, "lat", "latitude").let { if (it != 0.0) it else if (dLocObj != null) extractFirstDouble(dLocObj, "lat", "latitude") else 0.0 }
                    dLng = extractFirstDouble(destObj, "lng", "lon", "longitude").let { if (it != 0.0) it else if (dLocObj != null) extractFirstDouble(dLocObj, "lng", "lon", "longitude") else 0.0 }
                    val dCoords = destObj.optJSONArray("coordinates") ?: destObj.optJSONArray("location") ?: dLocObj?.optJSONArray("coordinates")
                    if (dCoords != null && dCoords.length() >= 2) {
                        val c0 = dCoords.optDouble(0, 0.0)
                        val c1 = dCoords.optDouble(1, 0.0)
                        if (c1 in 15.0..35.0 && c0 in 34.0..56.0) { dLng = c0; dLat = c1 }
                        else if (c0 in 15.0..35.0) { dLat = c0; dLng = c1 }
                        else { dLng = c0; dLat = c1 }
                    }
                }

                val drvLat = LocationEngine.getEffectiveDriverLat()
                        val drvLng = LocationEngine.getEffectiveDriverLng()
                if (dist == 0.0 && pLat != 0.0 && pLng != 0.0 && drvLat != 0.0 && drvLng != 0.0) {
                    dist = LocationEngine.computeZoneRestaurantDistanceKm(pLat, pLng)
                }
                if (pLat != 0.0 && pLng != 0.0 && dLat != 0.0 && dLng != 0.0) {
                    custDist = LocationEngine.calculateDistance(pLat, pLng, dLat, dLng)
                }
            }

            val rawStatusFromJson = extractFirstString(json, "status", "order_status", "state", "orderStatus")
                .ifEmpty { if (dataObj != null) extractFirstString(dataObj, "status", "order_status", "state", "orderStatus") else "" }

            val hasExplicitOrderIdKey = extractFirstString(json, "requestId", "dispatchId", "order_number", "order_id", "orderNumber", "orderId", "trip_id", "tripId", "reference", "referenceId").isNotEmpty() ||
                (dataObj != null && extractFirstString(dataObj, "requestId", "dispatchId", "order_number", "order_id", "orderNumber", "orderId", "trip_id", "tripId", "reference", "referenceId").isNotEmpty())
            val hasOrderAttributes = restaurant.isNotEmpty() || price > 0.0 || dist > 0.0 || isHistoricalOrActiveStatus(rawStatusFromJson)

            if ((hasExplicitOrderIdKey && (hasOrderAttributes || !isFromLocalDb)) || (orderId.isNotEmpty() && hasOrderAttributes) || (price > 0.0 && restaurant.isNotEmpty())) {
                if (orderId.isEmpty()) {
                    orderId = if (reference.isNotEmpty()) "#$reference" else if (restaurant.isNotEmpty()) "#$restaurant" else return
                }
                if (reference.isEmpty()) reference = orderId.replace("#", "")
                val cleanPrice = String.format(Locale.US, "%.2f", price).toDoubleOrNull() ?: price

                val rawOrderIdClean = orderId.replace("#", "").trim()
                cacheOrderCoords(rawOrderIdClean, pLat, pLng, dLat, dLng)
                if (reference.isNotEmpty()) cacheOrderCoords(reference, pLat, pLng, dLat, dLng)
                cacheOrderPayment(rawOrderIdClean, foodPrice, cashAmount, paymentMethod)
                if (reference.isNotEmpty()) cacheOrderPayment(reference, foodPrice, cashAmount, paymentMethod)

                val cachedCoords = getCachedCoords(rawOrderIdClean) ?: getCachedCoords(reference)
                if (pLat == 0.0) pLat = cachedCoords?.getOrNull(0) ?: 0.0
                if (pLng == 0.0) pLng = cachedCoords?.getOrNull(1) ?: 0.0
                if (dLat == 0.0) dLat = cachedCoords?.getOrNull(2) ?: 0.0
                if (dLng == 0.0) dLng = cachedCoords?.getOrNull(3) ?: 0.0
                if ((pLat != 0.0 || dLat != 0.0) && loggedNavOrderKeys.add("json:$rawOrderIdClean:$pLat:$dLat")) {
                    DiagnosticLogger.logStep(
                        "NavLog",
                        "JSON [$channelSource] #$rawOrderIdClean (ref=$reference) foodPrice=$foodPrice: pickup=($pLat,$pLng) -> customer=($dLat,$dLng) custDist=${String.format(Locale.US, "%.2f", custDist)}km"
                    )
                }
                if (cashAmount <= 0.0) {
                    val cachedC = customerDetailsCache[rawOrderIdClean]?.third ?: customerDetailsCache[reference]?.third ?: 0.0
                    val syncedC = synchronized(syncedOrdersCache) {
                        (syncedOrdersCache[reference] ?: syncedOrdersCache[rawOrderIdClean])?.optDouble("cashAmount", 0.0) ?: 0.0
                    }
                    cashAmount = if (cachedC > 0.0) cachedC else if (!syncedC.isNaN() && syncedC > 0.0) syncedC else 0.0
                }
                if (foodPrice <= 0.0) {
                    val cachedF = foodPriceCache[rawOrderIdClean] ?: foodPriceCache[reference] ?: 0.0
                    val syncedF = synchronized(syncedOrdersCache) {
                        (syncedOrdersCache[reference] ?: syncedOrdersCache[rawOrderIdClean])?.optDouble("foodPrice", 0.0) ?: 0.0
                    }
                    foodPrice = when {
                        cachedF > 0.0 -> cachedF
                        !syncedF.isNaN() && syncedF > 0.0 -> syncedF
                        cashAmount > 0.0 -> cashAmount
                        else -> 0.0
                    }
                }
                val rawOrderIdInt = rawOrderIdClean.toIntOrNull() ?: 0
                val isPollDispatchedActive = channelSource.contains("POLL", ignoreCase = true) &&
                    (serverAlreadyAcceptedPollIds.contains(rawOrderIdInt) ||
                        (rawStatusFromJson.equals("DISPATCHED", ignoreCase = true) && dist == 0.0 && custDist == 0.0 && restaurant.isEmpty()))
                if (isPollDispatchedActive && rawOrderIdInt > 0) {
                    markOrderLiveActive(rawOrderIdClean)
                }
                if (isFromLocalDb || isHistoricalOrActiveStatus(rawStatusFromJson) || isPollDispatchedActive || knownDbOrderIds.contains(rawOrderIdClean) || channelSource.contains("Active Dispatches", ignoreCase = true)) {
                    val normStatus = normalizeOrderStatusDisplay(rawStatusFromJson.ifEmpty { if (isFromLocalDb) "Delivered" else status })
                    val hasCoords = (dLat != 0.0 && dLng != 0.0)
                    val dedupKey = "${orderId.replace("#", "")}:$reference:$normStatus:$restaurant:$customerName:$customerPhone:${cashAmount.toInt()}:${foodPrice.toInt()}:$hasCoords"
                    if (loggedOrderIds.add(dedupKey)) {
                        lastOrderEvent = "Order $orderId synced ($normStatus) via $channelSource"
                        sendOrderToLog(
                            orderId = orderId,
                            price = cleanPrice,
                            dist = dist,
                            restaurant = restaurant,
                            status = normStatus,
                            customerName = customerName,
                            customerPhone = customerPhone,
                            address = address,
                            cashAmount = cashAmount,
                            foodPrice = foodPrice,
                            paymentMethod = paymentMethod,
                            currency = currency,
                            reference = reference,
                            customerDistanceKm = custDist,
                            pickupLat = pLat,
                            pickupLng = pLng,
                            destLat = dLat,
                            destLng = dLng,
                            notifyUser = false
                        )
                    }
                    return
                }

                val normOrderId = if (orderId.startsWith("#")) orderId else "#$orderId"
                orderId = normOrderId
                if (loggedOrderIds.add(normOrderId)) {
                    lastOrderEvent = "Order $orderId detected via $channelSource"
                    DiagnosticLogger.logStep(
                        "OrderCatch",
                        "JSON [$channelSource] $orderId (ref=$reference, rawStatus='$rawStatusFromJson') caught: price=$cleanPrice, restDist=${String.format(Locale.US, "%.2f", dist)}km, custDist=${String.format(Locale.US, "%.2f", custDist)}km, store='$restaurant'"
                    )
                    handleOrderViaApi(
                        orderId = orderId,
                        price = cleanPrice,
                        dist = dist,
                        restaurant = restaurant,
                        custDist = custDist,
                        custAddr = address,
                        custName = customerName,
                        custPhone = customerPhone,
                        cashAmt = cashAmount,
                        foodPrice = foodPrice,
                        paymentMethod = paymentMethod,
                        reference = reference,
                        pickupLat = pLat,
                        pickupLng = pLng,
                        destLat = dLat,
                        destLng = dLng,
                        sourceChannel = if (channelSource.contains("POLL", ignoreCase = true)) "POLL" else "PUSH"
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * Exact gate evaluation matching Lqz.a in SanedAssistant-98-7bac1ec.apk:
     * Evaluates price, restaurant distance, and customer distance gates FIRST,
     * then returns ("ACCEPT", "ok"), ("REJECT", reason), ("DRY_RUN", reason), or ("MANUAL", reason).
     */
    // Tracks only genuinely active live orders (orderId -> elapsedRealtimeMs when confirmed active),
    // automatically pruning completed/delivered orders and entries older than 12 minutes so stale cache entries NEVER block new orders!
    internal val liveActiveOrderMap = ConcurrentHashMap<String, Long>()

    fun markOrderLiveActive(orderIdOrRef: String) {
        val clean = orderIdOrRef.replace("#", "").trim()
        if (clean.isEmpty() || clean == "0") return
        liveActiveOrderMap[clean] = SystemClock.elapsedRealtime()
    }

    fun removeOrderLiveActive(orderIdOrRef: String) {
        val clean = orderIdOrRef.replace("#", "").trim()
        if (clean.isEmpty()) return
        liveActiveOrderMap.remove(clean)
    }

    fun reconcileLiveActiveOrdersFromServer(rawJson: String) {
        try {
            val trimmed = rawJson.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optJSONArray("data") ?: obj.optJSONArray("dispatches") ?: obj.optJSONArray("orders") ?: return
                }
                else -> return
            }
            val now = SystemClock.elapsedRealtime()
            val serverActiveIds = HashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val st = (item.optString("status", "") + " " + item.optString("dispatchStatus", "") + " " + item.optString("orderStatus", "")).uppercase(Locale.US)
                // GET /api/v1/dispatch/active returns the driver's currently assigned orders with status="DISPATCHED" (as well as ACCEPTED/PICKED/ARRIVED/IN_PROGRESS/COLLECTED)
                val idValCheck = item.optInt("requestId", item.optInt("dispatchId", item.optInt("id", 0)))
                val isOfferWithPrice = st.contains("DISPATCH") && !apiConfirmedAcceptIds.contains(idValCheck) &&
                    (item.has("deliveryPrice") || item.has("pickup") || item.has("dispatchPickupLat"))
                val isTerminal = st.contains("DELIVER") || st.contains("CANCEL") || st.contains("REJECT") || st.contains("EXPIR") || st.contains("COMPLET") || st.contains("FAIL")
                val isAssignedActive = !isTerminal && !isOfferWithPrice && (st.contains("DISPATCH") || st.contains("ACCEPT") || st.contains("PICKED") || st.contains("ARRIV") || st.contains("PROGRESS") || st.contains("COLLECT"))
                if (isAssignedActive) {
                    val idVal = item.optInt("requestId", item.optInt("dispatchId", item.optInt("id", 0)))
                    if (idVal > 0) {
                        val key = idVal.toString()
                        serverActiveIds.add(key)
                        liveActiveOrderMap[key] = now
                        serverAlreadyAcceptedPollIds.add(idVal)
                    }
                }
            }
            // Remove any entry in liveActiveOrderMap that was accepted > 20s ago if the server says it is no longer active
            val iter = liveActiveOrderMap.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (!serverActiveIds.contains(e.key) && (now - e.value) > 20_000L) {
                    iter.remove()
                }
            }
        } catch (_: Throwable) {}
    }

    fun countCurrentActiveOrders(): Int {
        val now = SystemClock.elapsedRealtime()
        val iter = liveActiveOrderMap.entries.iterator()
        var activeCount = 0
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value > 12 * 60_000L) {
                iter.remove()
            } else {
                activeCount++
            }
        }
        return activeCount
    }

    fun evaluateOrderDecision(
        price: Double,
        distRest: Double,
        distCust: Double,
        pickupLat: Double = 0.0,
        pickupLng: Double = 0.0,
        destLat: Double = 0.0,
        destLng: Double = 0.0
    ): Pair<String, String> {
        if (!jdrvLicActive || jdrvLicKey.isBlank() || jdrvEngineMagic != 0x4A44) {
            try { syncSettings() } catch (_: Throwable) {}
        }
        if (!isAutoAcceptFeatureAllowed()) {
            return "MANUAL" to "License inactive or remote stop (${lastLocalGuardFailReason.ifEmpty { "UNKNOWN" }})"
        }
        if (!isMasterRunning) {
            return "MANUAL" to "Master switch off"
        }

        val effectiveMaxOrders = if (isExtraOrderEnabled || maxOrdersLimit >= 3) 3 else 2
        val currentActive = countCurrentActiveOrders()
        if (currentActive >= effectiveMaxOrders) {
            return "MANUAL" to "Reached max orders limit ($currentActive / $effectiveMaxOrders)"
        }

        val failedReasons = mutableListOf<String>()
        if (minOrderPrice > 0.0) {
            if (price <= 0.0) {
                failedReasons.add("price unknown")
            } else if (price < minOrderPrice) {
                val fmtP = String.format(Locale.US, "%.2f", price)
                failedReasons.add("Price ($fmtP SAR) < min ($minOrderPrice SAR)")
            }
        }
        val hasEnabledPickupZone = zonePickupEnabled && zonePickupPolygons.isNotEmpty()
        val hasEnabledDropoffZone = zoneDropoffEnabled && zoneDropoffPolygons.isNotEmpty()
        val hasAnyEnabledZone = (hasEnabledPickupZone || hasEnabledDropoffZone) && isZoneFeatureAllowed()
        // Fail-safe: if user leaves mode on ZONE/BOTH after disabling or clearing zones,
        // fall back cleanly to DISTANCE mode so Auto-Accept & Auto-Reject never deadlock.
        val effectiveMode = if ((zoneFilterMode == "ZONE" || zoneFilterMode == "BOTH") && !hasAnyEnabledZone) {
            "DISTANCE"
        } else {
            zoneFilterMode
        }
        val useDistGate = (effectiveMode != "ZONE")
        val useZoneGate = (effectiveMode != "DISTANCE") && hasAnyEnabledZone

        // Truncate distances to 1 decimal place to match Saned's IncomingDispatchActivity UI display (e.g., 1.73 km displays as 1.7 km on screen)
        val uiDistRest = if (distRest > 0.0) (kotlin.math.floor((distRest + 1e-9) * 10.0) / 10.0) else 0.0
        val uiDistCust = if (distCust > 0.0) (kotlin.math.floor((distCust + 1e-9) * 10.0) / 10.0) else 0.0

        if (useDistGate) {
            if (maxDistToRestaurant > 0.0) {
                if (distRest <= 0.0) {
                    if (!LocationEngine.isFixLocationUnknownEnabled) {
                        failedReasons.add("location unknown")
                    }
                } else if (uiDistRest > maxDistToRestaurant + 1e-6) {
                    val fmtD = String.format(Locale.US, "%.2f", distRest)
                    failedReasons.add("Pickup distance ($fmtD km / UI $uiDistRest km) > max ($maxDistToRestaurant km)")
                }
            }
            if (maxDistCustomer > 0.0) {
                if (distCust <= 0.0) {
                    if (!LocationEngine.isFixLocationUnknownEnabled) {
                        if (!failedReasons.contains("location unknown")) failedReasons.add("location unknown")
                    }
                } else if (uiDistCust > maxDistCustomer + 1e-6) {
                    val fmtC = String.format(Locale.US, "%.2f", distCust)
                    failedReasons.add("Drop-off distance ($fmtC km / UI $uiDistCust km) > max ($maxDistCustomer km)")
                }
            }
        }

        if (useZoneGate) {
            if (zonePickupEnabled && zonePickupPolygons.isNotEmpty()) {
                if (pickupLat != 0.0 && pickupLng != 0.0) {
                    if (!isPointInAnyPolygon(pickupLat, pickupLng, zonePickupPolygons)) {
                        failedReasons.add("Pickup outside drawn zone")
                    }
                } else if (!LocationEngine.isFixLocationUnknownEnabled) {
                    failedReasons.add("pickup coords unknown")
                }
            }
            if (zoneDropoffEnabled && zoneDropoffPolygons.isNotEmpty()) {
                if (destLat != 0.0 && destLng != 0.0) {
                    if (!isPointInAnyPolygon(destLat, destLng, zoneDropoffPolygons)) {
                        failedReasons.add("Drop-off outside drawn zone")
                    }
                } else if (!LocationEngine.isFixLocationUnknownEnabled) {
                    failedReasons.add("drop-off coords unknown")
                }
            }
        }

        if (failedReasons.isNotEmpty()) {
            val reasonStr = failedReasons.joinToString(", ")
            return if (isAutoReject) {
                if (isDryRun) "DRY_RUN" to "Dry-Run (Would Reject: $reasonStr)"
                else "REJECT" to reasonStr
            } else {
                "MANUAL" to reasonStr
            }
        }

        if (isDryRun) {
            return "DRY_RUN" to "All gates passed (Dry-Run)"
        }

        val hasActiveDistGate = useDistGate && (maxDistToRestaurant > 0.0 || maxDistCustomer > 0.0)
        val hasActiveZoneGate = useZoneGate && hasAnyEnabledZone
        if (isAutoAccept && !hasActiveDistGate && !hasActiveZoneGate) {
            return "MANUAL" to "Auto-accept blocked: set distance limit or draw & enable a zone first"
        }

        return if (isAutoAccept) {
            "ACCEPT" to "All gates passed"
        } else {
            "MANUAL" to "All gates passed; auto-accept off"
        }
    }

    internal fun isAppInBackground(): Boolean {
        return startedActivityCount.get() <= 0
    }

    internal fun handleOrderViaApi(
        orderId: String,
        price: Double,
        dist: Double,
        restaurant: String,
        custDist: Double = 0.0,
        pickupAddr: String = "",
        custAddr: String = "",
        custName: String = "",
        custPhone: String = "",
        cashAmt: Double = 0.0,
        foodPrice: Double = 0.0,
        paymentMethod: String = "",
        reference: String = "",
        pickupLat: Double = 0.0,
        pickupLng: Double = 0.0,
        destLat: Double = 0.0,
        destLng: Double = 0.0,
        sourceChannel: String = "PUSH"
    ): String {
        val startNs = System.nanoTime()
        val rawId = orderId.replace("#", "").trim()
        if (rawId.isEmpty()) return ""
        val normOrderId = "#$rawId"
        val orderIdInt = rawId.toIntOrNull() ?: rawId.filter { it.isDigit() }.take(9).toIntOrNull() ?: 0
        val nowRealtime = SystemClock.elapsedRealtime()

        if (orderIdInt != 0) {
            val existing = handledOrdersMap[orderIdInt]
            if (existing != null && (nowRealtime - existing.timestampRealtime) < 60_000L) {
                val ageMs = nowRealtime - existing.timestampRealtime
                val isConfirmed = apiConfirmedAcceptIds.contains(orderIdInt)
                val isInFlight = apiInFlightIds.contains(orderIdInt)
                DiagnosticLogger.logStep(
                    "OrderDecision",
                    "Order $normOrderId [$sourceChannel] follow-up after ${ageMs}ms: prevDecision=${existing.decision}, apiConfirmed=$isConfirmed, inFlight=$isInFlight, hasToken=${cachedAuthToken.isNotEmpty()}"
                )
                if (existing.decision == "ACCEPT" && !isConfirmed && !isInFlight) {
                    val effFood = if (foodPrice > 0.0) foodPrice else cashAmt
                    executeDirectApiCall(rawId, "ACCEPT", price, dist, restaurant, custDist, pickupAddr, custAddr, custName, custPhone, cashAmt, "Retry on $sourceChannel", pickupLat, pickupLng, destLat, destLng, effFood, paymentMethod, reference, startNs)
                }
                return existing.decision
            }
        }

        val (action, reason) = evaluateOrderDecision(price, dist, custDist, pickupLat, pickupLng, destLat, destLng)

        if (orderIdInt != 0) {
            val wasInBg = isStayInBackground && !isDryRun && isAppInBackground()
            synchronized(handledOrdersMap) {
                val prev = handledOrdersMap[orderIdInt]
                if (prev != null && (nowRealtime - prev.timestampRealtime) < 60_000L) {
                    return prev.decision
                }
                handledOrdersMap[orderIdInt] = HandledOrderEntry(action, nowRealtime, wasInBg)
            }
        }

        val effFoodPrice = if (foodPrice > 0.0) foodPrice else cashAmt

        // 1. FIRE DIRECT API CALL AT 0.0ms IMMEDIATELY BEFORE ANY LOGGING OR IPC!
        if (action == "ACCEPT") {
            lastOrderEvent = "⚡ جاري قبول الطلب $normOrderId..."
            executeDirectApiCall(rawId, "ACCEPT", price, dist, restaurant, custDist, pickupAddr, custAddr, custName, custPhone, cashAmt, reason, pickupLat, pickupLng, destLat, destLng, effFoodPrice, paymentMethod, reference, startNs)
        } else if (action == "REJECT") {
            lastOrderEvent = "Order $normOrderId auto-rejected ($reason)"
            executeDirectApiCall(rawId, "REJECT", price, dist, restaurant, custDist, pickupAddr, custAddr, custName, custPhone, cashAmt, reason, pickupLat, pickupLng, destLat, destLng, effFoodPrice, paymentMethod, reference, startNs)
        }

        // 2. Cache coordinates & payment and log AFTER the API call is already in flight on the wire!
        cacheOrderCoords(rawId, pickupLat, pickupLng, destLat, destLng)
        if (reference.isNotEmpty()) cacheOrderCoords(reference, pickupLat, pickupLng, destLat, destLng)
        cacheOrderPayment(rawId, effFoodPrice, cashAmt, paymentMethod)
        if (reference.isNotEmpty()) cacheOrderPayment(reference, effFoodPrice, cashAmt, paymentMethod)
        val uiRest = if (dist > 0.0) (kotlin.math.floor((dist + 1e-9) * 10.0) / 10.0) else 0.0
        val uiCust = if (custDist > 0.0) (kotlin.math.floor((custDist + 1e-9) * 10.0) / 10.0) else 0.0
        DiagnosticLogger.logStep(
            "OrderDecision",
            "Order $normOrderId [$sourceChannel] -> $action ($reason) | price=$price (min=$minOrderPrice), restDist=${String.format(Locale.US, "%.2f", dist)}km [ui=${uiRest}km, max=$maxDistToRestaurant], custDist=${String.format(Locale.US, "%.2f", custDist)}km [ui=${uiCust}km, max=$maxDistCustomer], active=${countCurrentActiveOrders()}/${if (isExtraOrderEnabled || maxOrdersLimit >= 3) 3 else 2}, master=$isMasterRunning, autoAccept=$isAutoAccept, autoReject=$isAutoReject, dryRun=$isDryRun, licOk=${isLicenseActiveInsideSaned()}, hasToken=${cachedAuthToken.isNotEmpty()} (len=${cachedAuthToken.length}), hasCipher=${capturedDriverCipherB64.isNotEmpty()} (len=${capturedDriverCipherB64.length}), fakeLoc=${LocationEngine.isFakeLocationEnabled}, drv=(${LocationEngine.getEffectiveDriverLat()},${LocationEngine.getEffectiveDriverLng()})"
        )

        when (action) {
            "REJECT" -> {
                showAutoRejectToast(normOrderId, dist, custDist)
                sendOrderToLog(orderId = normOrderId, price = price, dist = dist, restaurant = restaurant, status = "Rejected ❌ · $reason", customerName = custName, customerPhone = custPhone, address = custAddr, cashAmount = cashAmt, foodPrice = effFoodPrice, paymentMethod = paymentMethod, reference = reference, pickupAddress = pickupAddr, customerDistanceKm = custDist, pickupLat = pickupLat, pickupLng = pickupLng, destLat = destLat, destLng = destLng, decisionReason = reason, notifyUser = false)
            }
            "DRY_RUN" -> {
                lastOrderEvent = "Order $normOrderId dry-run ($reason)"
                currentActivity?.let { act -> showToast(act, "🔍 [Dry-Run]: $normOrderId ($reason)") }
                sendOrderToLog(orderId = normOrderId, price = price, dist = dist, restaurant = restaurant, status = "Dry-Run 🔍 · $reason", customerName = custName, customerPhone = custPhone, address = custAddr, cashAmount = cashAmt, foodPrice = effFoodPrice, paymentMethod = paymentMethod, reference = reference, pickupAddress = pickupAddr, customerDistanceKm = custDist, pickupLat = pickupLat, pickupLng = pickupLng, destLat = destLat, destLng = destLng, decisionReason = reason, notifyUser = false)
            }
            "ACCEPT" -> {
                // Already fired at 0.0ms above
            }
            else -> {
                lastOrderEvent = "Order $normOrderId left for manual review ($reason)"
                currentActivity?.let { act -> showToast(act, "↩️ تُرك $normOrderId لك: $reason") }
                sendOrderToLog(orderId = normOrderId, price = price, dist = dist, restaurant = restaurant, status = "Missed / Manual · $reason", customerName = custName, customerPhone = custPhone, address = custAddr, cashAmount = cashAmt, foodPrice = effFoodPrice, paymentMethod = paymentMethod, reference = reference, pickupAddress = pickupAddr, customerDistanceKm = custDist, pickupLat = pickupLat, pickupLng = pickupLng, destLat = destLat, destLng = destLng, decisionReason = reason, notifyUser = false)
            }
        }
        return action
    }

    fun scanJahezSharedPreferencesForToken(context: Context): String {
        try {
            val dataDir = context.applicationInfo?.dataDir ?: context.filesDir?.parentFile?.absolutePath ?: return ""
            val prefsDir = File(dataDir, "shared_prefs")
            if (prefsDir.exists() && prefsDir.isDirectory) {
                val xmlFiles = prefsDir.listFiles { _, name -> name.endsWith(".xml") } ?: emptyArray()
                var masterKey: MasterKey? = null
                for (xmlFile in xmlFiles) {
                    val prefName = xmlFile.nameWithoutExtension
                    if (prefName == "sanedhook_settings" || prefName == "saned_floating_overlay_pos") continue
                    try {
                        val rawXml = if (xmlFile.length() in 60..524288) xmlFile.readText() else ""
                        if (rawXml.contains("eyJ")) {
                            val jwt = extractJwtFromString(rawXml)
                            if (jwt.isNotEmpty()) {
                                logTokenDiagOnce("sp_raw:$prefName", "TokenScan found raw JWT in shared_prefs/$prefName.xml (len=${jwt.length})")
                                checkAndSetToken(jwt, prefName)
                                if (cachedAuthToken.isNotEmpty()) return cachedAuthToken
                            }
                        }
                        if (false && rawXml.contains("__androidx_security_crypto_encrypted_prefs__") && xmlFile.length() > 220L) {
                            try {
                                val mk = masterKey ?: MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build().also { masterKey = it }
                                val encSp = EncryptedSharedPreferences.create(
                                    context, prefName, mk,
                                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                                )
                                for ((k, v) in encSp.all) {
                                    val s = v?.toString()?.trim() ?: continue
                                    val jwt = extractJwtFromString(s)
                                    if (jwt.isNotEmpty()) {
                                        DiagnosticLogger.logStep("EncryptedPrefs", "Auth token found in $prefName[$k] (len=${jwt.length})")
                                        checkAndSetToken(jwt, k)
                                        if (cachedAuthToken.isNotEmpty()) return cachedAuthToken
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                        val sp = context.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                        for ((key, value) in sp.all) {
                            val strVal = value?.toString()?.trim() ?: continue
                            val jwt = extractJwtFromString(strVal)
                            if (jwt.isNotEmpty()) {
                                logTokenDiagOnce("sp_key:$prefName:$key", "TokenScan found JWT in $prefName[$key] (len=${jwt.length})")
                                checkAndSetToken(jwt, key)
                                if (cachedAuthToken.isNotEmpty()) return cachedAuthToken
                            } else if (key.contains("token", ignoreCase = true) || key.contains("auth", ignoreCase = true) || key.contains("session", ignoreCase = true)) {
                                checkAndSetToken(strVal, key)
                                if (cachedAuthToken.isNotEmpty()) return cachedAuthToken
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
            // Also scan DataStore / filesDir for any unencrypted protobuf/json containing eyJ
            for (dir in listOfNotNull(context.filesDir, File(context.filesDir, "datastore"))) {
                if (dir.exists() && dir.isDirectory) {
                    val files = dir.listFiles() ?: emptyArray()
                    for (f in files) {
                        if (f.isFile && f.length() in 60..262144 && !f.name.startsWith("saned_")) {
                            try {
                                val jwt = extractJwtFromByteSlice(f.readBytes())
                                if (jwt.isNotEmpty()) {
                                    DiagnosticLogger.logStep("TokenScan", "Auth JWT found in file ${f.name} (len=${jwt.length})")
                                    checkAndSetToken(jwt, f.name)
                                    if (cachedAuthToken.isNotEmpty()) return cachedAuthToken
                                }
                            } catch (_: Throwable) {}
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
        return cachedAuthToken
    }

    /**
     * Matches Ljx.h, Ljx$c.s, Ljh.a, and Ly0 in SanedAssistant-98-7bac1ec.apk:
     * - Boosts thread priority to -8 (THREAD_PRIORITY_URGENT_DISPLAY) on ACCEPT
     * - Queries Native.b(kind, orderIdInt, token, lang, driverCipher) if available
     * - Immediately parses accept response & triggers fetchOrderCustomerDetailsAsync so Accepted orders always display Price Food
     */
    @Volatile var verifiedAcceptMethod: String = ""
    @Volatile var verifiedAcceptUrlTemplate: String = ""

    @Volatile internal var lastHttp400RefreshRealtime: Long = 0L

    internal fun refreshConnectionOnHttp400(ctx: Context?) {
        val nowRt = SystemClock.elapsedRealtime()
        if (nowRt - lastHttp400RefreshRealtime < 3500L) return
        lastHttp400RefreshRealtime = nowRt
        CoroutineScope(Dispatchers.IO).launch {
            try {
                httpClient.connectionPool.evictAll()
                if (ctx != null) {
                    readExactJahezEncryptedPrefs(ctx)
                }
                val tok = cachedAuthToken
                if (tok.isNotEmpty()) {
                    val rawTok = if (tok.startsWith("Bearer ", ignoreCase = true)) tok.substring(7).trim() else tok.trim()
                    val rb = Request.Builder()
                        .url("https://gateway.saned.io/api/v1/dispatch/active")
                        .get()
                        .header("Authorization", "Bearer $rawTok")
                        .header("Accept-Language", cachedLanguage.ifEmpty { "en" })
                        .header("User-Agent", "okhttp/5.1.0")
                    if (capturedDriverCipherB64.isNotEmpty()) {
                        rb.header("x-unique-Identifier", capturedDriverCipherB64)
                    }
                    lastSocketTouchRealtime = SystemClock.elapsedRealtime()
                    httpClient.newCall(rb.build()).execute().use { resp ->
                        val body = resp.body?.string() ?: ""
                        if (resp.code in 200..299 && body.isNotEmpty()) {
                            reconcileLiveActiveOrdersFromServer(body)
                        }
                        DiagnosticLogger.logStep("DirectApi", "Refreshed HTTP/2 connection pool after HTTP 400 (warm GET active -> HTTP ${resp.code})")
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    internal fun executeDirectApiCall(
        orderIdNum: String,
        action: String,
        price: Double = 0.0,
        dist: Double = 0.0,
        restaurant: String = "",
        custDist: Double = 0.0,
        pickupAddr: String = "",
        custAddr: String = "",
        custName: String = "",
        custPhone: String = "",
        cashAmt: Double = 0.0,
        decisionReason: String = "",
        pickupLat: Double = 0.0,
        pickupLng: Double = 0.0,
        destLat: Double = 0.0,
        destLng: Double = 0.0,
        foodPrice: Double = 0.0,
        paymentMethod: String = "",
        reference: String = "",
        orderStartNs: Long = System.nanoTime()
    ) {
        val ctx = appContext ?: currentActivity ?: resolveApplicationContext()
        // Use pre-cached RAM token immediately (0.0ms); only read EncryptedPrefs synchronously if RAM cache is empty!
        var token = cachedAuthToken
        if (token.isEmpty()) {
            if (ctx != null) readExactJahezEncryptedPrefs(ctx)
            token = if (cachedAuthToken.isNotEmpty()) cachedAuthToken else readPersistedToken()
        }
        val isAccept = (action == "ACCEPT")
        val orderIdInt = orderIdNum.toIntOrNull() ?: orderIdNum.filter { it.isDigit() }.take(9).toIntOrNull() ?: 0

        if (token.isEmpty() && ctx != null) {
            token = scanJahezSharedPreferencesForToken(ctx)
        }
        if (token.isEmpty()) {
            if (orderIdInt != 0) {
                // Allow retry when IncomingDispatchActivity opens or when token becomes available
                loggedOrderIds.remove("#$orderIdNum")
            }
            DiagnosticLogger.logWarn("DirectApi", "Cannot $action #$orderIdNum: not logged in (token empty) -> triggering UI backup if screen open")
            if (isAccept) {
                currentActivity?.let { act ->
                    if (!act.isFinishing && !act.isDestroyed) {
                        act.runOnUiThread {
                            try { triggerIncomingDispatchAcceptUi(act, orderIdInt) } catch (_: Throwable) {}
                        }
                    }
                }
            }
            return
        }

        if (orderIdInt != 0 && !apiInFlightIds.add(orderIdInt)) {
            DiagnosticLogger.logStep("DirectApi", "Skipping duplicate in-flight $action for #$orderIdNum")
            return
        }
        if (capturedDriverCipherB64.isEmpty()) {
            readPersistedDriverCipher(ctx)
        }
        val clientToUse = httpClient
        val appClient = capturedAppHttpClient
        fastApiExecutor.execute {
            try { processThreadPriorityBoost() } catch (_: Throwable) {}
            try {
                val primaryUrl = if (isAccept) {
                    "https://gateway.saned.io/api/v1/dispatch/accept-dispatch/$orderIdInt"
                } else {
                    "https://gateway.saned.io/api/v1/dispatch/reject/$orderIdInt"
                }
                val langHeader = cachedLanguage.ifEmpty { "en" }
                val cipherHeader = capturedDriverCipherB64.ifEmpty {
                    cachedHeaders["x-unique-Identifier"] ?: cachedHeaders["X-Unique-Identifier"] ?: ""
                }
                val capturedUa = cachedHeaders["User-Agent"]?.takeIf { it.isNotBlank() } ?: "okhttp/5.1.0"
                val capturedCookie = cachedHeaders["Cookie"]?.takeIf { it.isNotBlank() } ?: ""

                fun buildFastRequest(urlStr: String, tok: String, httpMethod: String = "PUT"): Request {
                    val rawTok = if (tok.startsWith("Bearer ", ignoreCase = true)) tok.substring(7).trim() else tok.trim()
                    val rb = Request.Builder().url(urlStr)
                    if (httpMethod.equals("POST", ignoreCase = true)) {
                        rb.post(EMPTY_REQUEST_BODY)
                    } else {
                        rb.put(EMPTY_REQUEST_BODY)
                    }
                    rb.header("Authorization", "Bearer $rawTok")
                        .header("Accept-Language", langHeader)
                        .header("User-Agent", capturedUa)
                    if (cipherHeader.isNotEmpty()) {
                        rb.header("x-unique-Identifier", cipherHeader)
                    }
                    if (capturedCookie.isNotEmpty()) {
                        rb.header("Cookie", capturedCookie)
                    }
                    return rb.build()
                }

                // Pre-build initial immutable Request once so stream#0 has 0.0ms allocation overhead!
                val initialFastReq = buildFastRequest(primaryUrl, token, "PUT")

                val wonAtom = AtomicBoolean(false)
                val rateLimitedAtom = AtomicBoolean(false)
                val winCodeRef = AtomicReference<Int?>(null)
                val winBodyRef = AtomicReference<String>("")
                val lastErrCodeAtom = AtomicInteger(0)
                val lastErrBodyRef = AtomicReference<String>("")
                val lastDiagMetaRef = AtomicReference<String>("")
                // Use single clean A17 stream (0ms overhead, no 4-stream contention or false already-accepted warnings)
                val useA17Engine = true
                val streamCount = 1
                val doneLatch = CountDownLatch(1)
                val finishedStreams = AtomicInteger(0)

                val rawAppCli = capturedRawAppHttpClient

                fun runSingleStream(streamIdx: Int, delayMs: Long) {
                    val streamTask = Runnable {
                        try { processThreadPriorityBoost() } catch (_: Throwable) {}
                        if (delayMs > 0L) {
                            try { Thread.sleep(delayMs) } catch (_: Throwable) {}
                        }
                        if (wonAtom.get()) {
                            if (finishedStreams.incrementAndGet() >= streamCount) doneLatch.countDown()
                            return@Runnable
                        }
                        var localToken = token
                        var retried401 = false
                        var retries429 = 0
                        var attempt = 0
                        val maxAttempts = if (isAccept) 3 else 2
                        while (attempt < maxAttempts && !wonAtom.get()) {
                            attempt++
                            try {
                                httpRequestsCount.incrementAndGet()
                                lastInterceptedUrl = primaryUrl
                                lastSocketTouchRealtime = SystemClock.elapsedRealtime()
                                val rawTok = if (localToken.startsWith("Bearer ", ignoreCase = true)) localToken.substring(7).trim() else localToken.trim()
                                val effCipher = capturedDriverCipherB64.ifEmpty { cipherHeader }
                                val hdrMap = LinkedHashMap<String, String>()
                                hdrMap["Authorization"] = "Bearer $rawTok"
                                hdrMap["Accept-Language"] = langHeader
                                hdrMap["User-Agent"] = capturedUa
                                if (effCipher.isNotEmpty()) hdrMap["x-unique-Identifier"] = effCipher
                                if (capturedCookie.isNotEmpty()) hdrMap["Cookie"] = capturedCookie

                                val callStartNs = System.nanoTime()
                                // Try Jahez's own OkHttpClient first on attempt 1; if it fails or isn't available, try direct httpClient
                                val rawClientCandidate = if (attempt != 2) capturedRawAppHttpClient else null
                                val rawRes = if (rawClientCandidate != null) {
                                    executeViaRawAppClient(rawClientCandidate, primaryUrl, "PUT", hdrMap)
                                } else null

                                val code: Int
                                val bodyStr: String
                                val retryAfterHeader: String
                                val hdrsSummary: String
                                val viaApp: Boolean

                                if (rawRes != null && rawRes.code > 0) {
                                    code = rawRes.code
                                    bodyStr = rawRes.body
                                    retryAfterHeader = rawRes.retryAfter
                                    hdrsSummary = rawRes.headersSummary
                                    viaApp = true
                                } else {
                                    val req = if (attempt == 1 && localToken === token) initialFastReq else buildFastRequest(primaryUrl, localToken, "PUT")
                                    val streamClient = appClient ?: clientToUse
                                    val resp = streamClient.newCall(req).execute()
                                    code = resp.code
                                    retryAfterHeader = resp.header("Retry-After") ?: ""
                                    val cfRay = resp.header("cf-ray") ?: ""
                                    val srv = resp.header("Server") ?: ""
                                    val rlRem = resp.header("x-ratelimit-remaining") ?: resp.header("ratelimit-remaining") ?: ""
                                    val cfMit = resp.header("cf-mitigated") ?: ""
                                    hdrsSummary = "srv=$srv,cfRay=$cfRay,retryAfter=$retryAfterHeader,rlRem=$rlRem,cfMit=$cfMit"
                                    bodyStr = try { resp.body?.string() ?: "" } catch (_: Throwable) { "" }
                                    resp.close()
                                    viaApp = false
                                }

                                val rttMs = (System.nanoTime() - callStartNs) / 1_000_000L
                                lastHttpResponseCode = code
                                val diagMeta = "via=${if (viaApp) "AppClient" else "Direct"},rtt=${rttMs}ms,cipher=${effCipher.length},$hdrsSummary"
                                lastDiagMetaRef.set(diagMeta)

                                if (code in 200..299) {
                                    cachedApiHost = "https://gateway.saned.io"
                                    if (wonAtom.compareAndSet(false, true)) {
                                        winCodeRef.set(code)
                                        winBodyRef.set(bodyStr)
                                        if (isAccept && orderIdInt != 0) {
                                            apiConfirmedAcceptIds.add(orderIdInt)
                                            if (orderIdInt > 0) markOrderLiveActive(orderIdInt.toString())
                                            val openAct = currentActivity
                                            if (openAct != null && openAct.javaClass.name.contains("IncomingDispatch", ignoreCase = true)) {
                                                closeDispatchActivitySafely(openAct, handledOrdersMap[orderIdInt]?.wasInBackground ?: false)
                                            }
                                            verifiedAcceptMethod = "PUT"
                                            verifiedAcceptUrlTemplate = "https://gateway.saned.io/api/v1/dispatch/accept-dispatch/{id}"
                                        }
                                        DiagnosticLogger.logStep(
                                            "DirectApi",
                                            "$action #$orderIdNum [attempt#$attempt] SUCCEEDED ($diagMeta) | HTTP $code | body=${bodyStr.take(260).replace("\n", " ")}"
                                        )
                                        doneLatch.countDown()
                                    }
                                    break
                                }

                                lastErrCodeAtom.set(code)
                                lastErrBodyRef.set(bodyStr)
                                DiagnosticLogger.logWarn(
                                    "429-DIAG",
                                    "$action #$orderIdNum [attempt#$attempt] FAILED HTTP $code ($diagMeta, tokLen=${rawTok.length}) | body=${bodyStr.take(350).replace("\n", " ")}"
                                )

                                if (code == 429 || code == 503) {
                                    rateLimitedAtom.set(true)
                                    pollRateLimitCooldownUntil = SystemClock.elapsedRealtime() + 1200L
                                    if (retries429 < 1 && !wonAtom.get() && !bodyStr.contains("1015")) {
                                        retries429++
                                        val parsedRetrySec = retryAfterHeader.trim().toLongOrNull() ?: 0L
                                        val wait429Ms = when {
                                            parsedRetrySec in 1L..3L -> (parsedRetrySec * 450L).coerceIn(350L, 1100L)
                                            retries429 == 1 -> 420L
                                            else -> 850L
                                        }
                                        DiagnosticLogger.logStep("429-DIAG", "Waiting ${wait429Ms}ms before retry #$retries429 on #$orderIdNum (switching client=${attempt == 1})")
                                        try { Thread.sleep(wait429Ms) } catch (_: Throwable) {}
                                        if (capturedDriverCipherB64.isEmpty()) readPersistedDriverCipher(ctx)
                                        continue
                                    }
                                    break
                                }

                                if ((code == 401 || code == 403 || bodyStr.contains("TokenExpired", ignoreCase = true)) && !retried401) {
                                    retried401 = true
                                    val alt = secondaryAltJwt
                                    if (alt.isNotEmpty() && alt != localToken) {
                                        DiagnosticLogger.logStep("DirectApi", "Retrying $action #$orderIdNum with secondaryAltJwt (len=${alt.length}) after HTTP $code")
                                        localToken = alt
                                        continue
                                    } else if ((code == 401 || bodyStr.contains("TokenExpired", ignoreCase = true)) && ctx != null) {
                                        cachedAuthToken = ""
                                        hasLiveProcessToken = false
                                        cachedEncPrefs = null
                                        readExactJahezEncryptedPrefs(ctx)
                                        if (cachedAuthToken.isNotEmpty()) {
                                            localToken = cachedAuthToken
                                            token = cachedAuthToken
                                            continue
                                        }
                                    }
                                }
                                break
                            } catch (t: Throwable) {
                                if (t is java.net.SocketTimeoutException) {
                                    markEdgeIpTimedOut(t.message)
                                }
                                lastErrCodeAtom.compareAndSet(0, -1)
                                lastErrBodyRef.set(t.message ?: t.javaClass.simpleName)
                                DiagnosticLogger.logError("DirectApi", "$action #$orderIdNum [attempt#$attempt] network exception", t)
                            }
                        }
                        if (finishedStreams.incrementAndGet() >= streamCount) {
                            doneLatch.countDown()
                        }
                    }
                    if (useA17Engine) {
                        streamTask.run()
                    } else {
                        fastApiExecutor.execute(streamTask)
                    }
                }

                if (useA17Engine) {
                    runSingleStream(0, 0L)
                    DiagnosticLogger.logStep(
                        "HTTP-TRACE",
                        "START $action #$orderIdNum (ver=A17_V9, mode=A17, orderIdInt=$orderIdInt, sdk=${Build.VERSION.SDK_INT}) | hasRawAppClient=${rawAppCli != null} (${rawAppCli?.javaClass?.name ?: "null"}) | tokLen=${token.length} | cipherLen=${cipherHeader.length} (${cipherHeader.take(10)}...) | ua='$capturedUa' | lang='$langHeader' | cookieLen=${capturedCookie.length} | allCachedHdrKeys=${cachedHeaders.keys}"
                    )
                } else {
                    if (isAccept) {
                        runSingleStream(0, 0L)
                        runSingleStream(1, 6L)
                        runSingleStream(2, 14L)
                        runSingleStream(3, 24L)
                    } else {
                        runSingleStream(0, 0L)
                    }
                    DiagnosticLogger.logStep(
                        "HTTP-TRACE",
                        "START $action #$orderIdNum (ver=A17_V9, mode=A16_4STREAM, orderIdInt=$orderIdInt, sdk=${Build.VERSION.SDK_INT}) | streams=$streamCount | tokLen=${token.length} | cipherLen=${cipherHeader.length}"
                    )
                    try { doneLatch.await(3200L, TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
                }
                if (orderIdInt != 0) apiInFlightIds.remove(orderIdInt)

                val winCode = winCodeRef.get()
                val winBodyStr = winBodyRef.get() ?: ""
                val lastErrCode = lastErrCodeAtom.get()
                val lastErrBody = lastErrBodyRef.get() ?: ""


                if (winCode != null) {
                    if (isAccept) {
                        var parsedFood = if (foodPrice > 0.0) foodPrice else cashAmt
                        var parsedCash = cashAmt
                        var parsedPayMethod = paymentMethod
                        var parsedRef = reference
                        var parsedPhone = custPhone
                        var parsedName = custName
                        var parsedAddr = custAddr
                        if (winBodyStr.trim().startsWith("{")) {
                            try {
                                val j = JSONObject(winBodyStr)
                                val dObj = j.optJSONObject("data") ?: j
                                val pObj = dObj.optJSONObject("payment") ?: j.optJSONObject("payment")
                                val r = extractFirstString(dObj, "referenceId", "reference", "order_number", "orderNumber")
                                if (r.isNotEmpty()) parsedRef = r
                                val ca = if (pObj != null) extractFirstDouble(pObj, "collectionAmount", "cash_amount", "cashAmount") else extractFirstDouble(dObj, "collectionAmount", "cash_amount", "cashAmount")
                                val fp = if (pObj != null) {
                                    extractFirstDouble(pObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "subTotal", "collectionAmount", "amount")
                                } else {
                                    extractFirstDouble(dObj, "foodPrice", "food_price", "orderAmount", "order_amount", "totalAmount", "total_amount", "invoiceAmount", "subTotal", "collectionAmount")
                                }
                                val pm = if (pObj != null) extractFirstString(pObj, "paymentMethod", "payment_method", "paymentType", "type") else extractFirstString(dObj, "paymentMethod", "payment_method", "paymentType")
                                if (ca > 0.0) parsedCash = ca
                                if (fp > 0.0) parsedFood = fp
                                if (pm.isNotEmpty()) parsedPayMethod = pm
                                val ph = extractFirstString(dObj, "clientPhone", "contactNumber", "customer_phone", "phone")
                                if (ph.isNotEmpty()) parsedPhone = ph
                            } catch (_: Throwable) {}
                        }
                        if (parsedFood <= 0.0 && parsedCash > 0.0) parsedFood = parsedCash
                        cacheOrderPayment(orderIdNum, parsedFood, parsedCash, parsedPayMethod)
                        if (parsedRef.isNotEmpty()) cacheOrderPayment(parsedRef, parsedFood, parsedCash, parsedPayMethod)

                        lastOrderEvent = "✅ تم قبول الطلب #$orderIdNum (HTTP $winCode)"
                        if (ctx != null) showToast(ctx, "✅ تم قبول الطلب #$orderIdNum")
                        sendOrderToLog(
                            orderId = "#$orderIdNum",
                            price = price,
                            dist = dist,
                            restaurant = restaurant,
                            status = "Accepted ✅",
                            customerName = parsedName,
                            customerPhone = parsedPhone,
                            address = parsedAddr,
                            cashAmount = parsedCash,
                            foodPrice = parsedFood,
                            paymentMethod = parsedPayMethod,
                            reference = parsedRef,
                            pickupAddress = pickupAddr,
                            customerDistanceKm = custDist,
                            pickupLat = pickupLat,
                            pickupLng = pickupLng,
                            destLat = destLat,
                            destLng = destLng,
                            decisionReason = decisionReason.ifEmpty { "Accepted (HTTP $winCode)" },
                            notifyUser = true
                        )
                        playAlertSound()
                        // Fetch Price Food & customer details cleanly without flooding gateway.saned.io rate limits
                        for (delayMs in listOf(280L, 1800L)) {
                            CoroutineScope(Dispatchers.IO).launch {
                                delay(delayMs)
                                if (ctx != null && apiInFlightIds.isEmpty()) {
                                    try { scanJahezDatabases(ctx) } catch (_: Throwable) {}
                                }
                                if (apiInFlightIds.isEmpty()) {
                                    fetchOrderCustomerDetailsAsync(orderIdNum, force = (delayMs <= 500L))
                                }
                            }
                        }
                        currentActivity?.let { act ->
                            if (act.javaClass.name == Native.safeE()) {
                                handlePostOrderActivityCreate(act, orderIdInt)
                            }
                        }
                    }
                } else if (isAccept) {
                    var errMsg = ""
                    if (lastErrBody.trim().startsWith("{")) {
                        try {
                            val j = JSONObject(lastErrBody)
                            errMsg = extractFirstString(j, "message", "error", "title").trim()
                        } catch (_: Throwable) {}
                    }
                    if (errMsg.isEmpty()) errMsg = if (lastErrCode > 0) "HTTP $lastErrCode" else "Network timeout"
                    val isTakenByOtherDriver = errMsg.contains("already accepted", ignoreCase = true) ||
                        errMsg.contains("already assigned", ignoreCase = true) ||
                        errMsg.contains("not available", ignoreCase = true)

                    if (isTakenByOtherDriver) {
                        if (orderIdInt > 0) {
                            serverAlreadyAcceptedPollIds.add(orderIdInt)
                        }
                        val takenToast = "⚠️ تعذر القبول عبر API للطلب #$orderIdNum ($errMsg) — جاري المحاولة عبر الشاشة"
                        val takenReason = "HTTP $lastErrCode: $errMsg"
                        lastOrderEvent = takenToast
                        DiagnosticLogger.logWarn("DirectApi", "Accept #$orderIdNum returned '$errMsg' (HTTP $lastErrCode) -> keeping screen open & triggering UI auto-accept")
                        if (ctx != null) showToast(ctx, takenToast)
                        sendOrderToLog(
                            orderId = "#$orderIdNum",
                            price = price,
                            dist = dist,
                            restaurant = restaurant,
                            status = "تم قبوله من سائق آخر ⚠️",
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
                            decisionReason = takenReason,
                            notifyUser = true
                        )
                        // Lhs1 connection pool refresh (matching SanedAssistant-98 Lhs1.b): evict stale HTTP/2 connections & re-warm active socket!
                        if (!errMsg.contains("already accepted", ignoreCase = true)) {
                            refreshConnectionOnHttp400(ctx)
                        }
                        // CRITICAL: Do NOT add to apiConfirmedAcceptIds or close IncomingDispatchActivity on HTTP 400!
                        // Instead, immediately trigger UI button click on IncomingDispatchActivity if open!
                        currentActivity?.let { act ->
                            if (!act.isFinishing && !act.isDestroyed && act.javaClass.name == Native.safeE()) {
                                act.runOnUiThread {
                                    try { triggerIncomingDispatchAcceptUi(act, orderIdInt, 50L) } catch (_: Throwable) {}
                                }
                            }
                        }
                    } else {
                        if (orderIdInt != 0 && (lastErrCode <= 0 || lastErrCode == 401 || lastErrCode == 429 || lastErrCode in 500..599)) {
                            handledOrdersMap.remove(orderIdInt)
                            loggedOrderIds.remove("#$orderIdNum")
                        }
                        if (action == "ACCEPT" && isFloatingHoldAcceptEnabled && (lastErrCode == 400 || lastErrCode == 403 || lastErrCode == 409 || lastErrCode == 422 || lastErrCode == 429)) {
                            startFloatingHoldAcceptLoop(
                                orderIdNum = orderIdNum,
                                price = price,
                                dist = dist,
                                custDist = custDist,
                                restaurant = restaurant,
                                pickupAddr = pickupAddr,
                                custAddr = custAddr,
                                custName = custName,
                                custPhone = custPhone,
                                cashAmt = cashAmt,
                                foodPrice = foodPrice,
                                paymentMethod = paymentMethod,
                                reference = reference,
                                pickupLat = pickupLat,
                                pickupLng = pickupLng,
                                destLat = destLat,
                                destLng = destLng
                            )
                        }
                        val failToast = "❌ تعذر قبول الطلب #$orderIdNum ($errMsg)"
                        val diagMetaStr = lastDiagMetaRef.get() ?: ""
                        val cleanErrMsg = if (errMsg == "HTTP $lastErrCode") "" else " ($errMsg)"
                        val failReason = if (lastErrCode > 0) "HTTP $lastErrCode$cleanErrMsg [$diagMetaStr]" else errMsg
                        DiagnosticLogger.logWarn("DirectApi", "Accept #$orderIdNum failed: $errMsg (HTTP $lastErrCode) -> UI backup active if screen opens")
                        lastOrderEvent = failToast
                        if (ctx != null) showToast(ctx, failToast)
                        sendOrderToLog(
                            orderId = "#$orderIdNum",
                            price = price,
                            dist = dist,
                            restaurant = restaurant,
                            status = "فشل القبول ❌",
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
                            decisionReason = failReason,
                            notifyUser = true
                        )
                        // Trigger full 4-layer UI/Compose/ViewModel auto-accept immediately if IncomingDispatchActivity is open!
                        currentActivity?.let { act ->
                            if (!act.isFinishing && !act.isDestroyed) {
                                act.runOnUiThread {
                                    try {
                                        if (lastErrCode != 400 && lastErrCode != 429) triggerIncomingDispatchAcceptUi(act, orderIdInt, 30L)
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    internal fun processThreadPriorityBoost() {
        try { Process.setThreadPriority(-19) } catch (_: Throwable) {
            try { Process.setThreadPriority(-8) } catch (_: Throwable) {}
        }
    }

    fun sendOrderToLog(
        orderId: String,
        price: Double,
        dist: Double,
        restaurant: String,
        status: String,
        customerName: String = "",
        customerPhone: String = "",
        address: String = "",
        cashAmount: Double = 0.0,
        foodPrice: Double = 0.0,
        paymentMethod: String = "",
        currency: String = "SAR",
        reference: String = "",
        pickupAddress: String = "",
        customerDistanceKm: Double = 0.0,
        pickupLat: Double = 0.0,
        pickupLng: Double = 0.0,
        destLat: Double = 0.0,
        destLng: Double = 0.0,
        decisionReason: String = "",
        notifyUser: Boolean = true
    ) {
        val ctx = resolveApplicationContext() ?: currentActivity
        val cleanOrderId = orderId.replace("#", "").trim()
        val rawRef = if (reference.isNotEmpty()) reference.replace("#", "").trim() else cleanOrderId
        val intId = cleanOrderId.filter { it.isDigit() }.take(9).toIntOrNull() ?: 0
        val idKey = if (intId != 0) intId.toString() else cleanOrderId
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

        val prevJson = synchronized(syncedOrdersCache) {
            var found = syncedOrdersCache[rawRef] ?: syncedOrdersCache[idKey] ?: syncedOrdersCache[cleanOrderId]
            if (found == null) {
                for (entry in syncedOrdersCache.values) {
                    val eId = entry.optString("id", "").replace("#", "").trim()
                    val eRef = entry.optString("reference", "").replace("#", "").trim()
                    if ((idKey.isNotEmpty() && (eId == idKey || eRef == idKey)) ||
                        (rawRef.isNotEmpty() && (eRef == rawRef || eId == rawRef))) {
                        found = entry
                        break
                    }
                }
            }
            found
        }

        val prevRef = prevJson?.optString("reference", "")?.replace("#", "")?.trim() ?: ""
        // Prefer 10-digit referenceId (e.g. 6088542571) over 9-digit dispatchId (e.g. 518628148) when merging
        val ref = when {
            rawRef.length >= 10 && rawRef != idKey -> rawRef
            prevRef.length >= 10 && prevRef != idKey -> prevRef
            rawRef.isNotEmpty() && rawRef != idKey -> rawRef
            prevRef.isNotEmpty() && prevRef != idKey -> prevRef
            rawRef.isNotEmpty() -> rawRef
            prevRef.isNotEmpty() -> prevRef
            else -> cleanOrderId
        }
        val cacheKey = ref.ifEmpty { cleanOrderId }

        cacheOrderCoords(idKey, pickupLat, pickupLng, destLat, destLng)
        if (cacheKey != idKey) cacheOrderCoords(cacheKey, pickupLat, pickupLng, destLat, destLng)

        val cachedTriple = customerDetailsCache[idKey] ?: customerDetailsCache[cacheKey] ?: customerDetailsCache[cleanOrderId]
        val cachedCoords = getCachedCoords(idKey) ?: getCachedCoords(cacheKey) ?: getCachedCoords(cleanOrderId)

        val mergedRestaurant = restaurant.ifEmpty { vendorNameCache[idKey] ?: vendorNameCache[cacheKey] ?: vendorNameCache[cleanOrderId] ?: prevJson?.optString("restaurant", "") ?: "" }
        val mergedPickupAddr = pickupAddress.ifEmpty { prevJson?.optString("pickupAddress", "") ?: "" }
        val mergedCustName = customerName.ifEmpty { cachedTriple?.first?.takeIf { it.isNotEmpty() } ?: prevJson?.optString("customerName", "") ?: "" }
        val mergedCustPhone = customerPhone.ifEmpty { cachedTriple?.second?.takeIf { it.isNotEmpty() } ?: prevJson?.optString("customerPhone", "") ?: "" }
        val prevAddr = prevJson?.optString("address", "") ?: ""
        val mergedAddress = when {
            address.isNotEmpty() && address != "Location on map" -> address
            prevAddr.isNotEmpty() && prevAddr != "Location on map" -> prevAddr
            address.isNotEmpty() -> address
            else -> prevAddr
        }
        val prevPrice = prevJson?.optDouble("price", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val mergedPrice = if (price > 0.0) price else prevPrice
        val prevCash = prevJson?.optDouble("cashAmount", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val cachedCash = cachedTriple?.third ?: 0.0
        val mergedCash = when {
            cashAmount > 0.0 -> cashAmount
            cachedCash > 0.0 -> cachedCash
            prevCash > 0.0 -> prevCash
            else -> 0.0
        }
        val prevFoodPrice = prevJson?.optDouble("foodPrice", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val cachedFoodPrice = foodPriceCache[idKey] ?: foodPriceCache[cacheKey] ?: foodPriceCache[cleanOrderId] ?: 0.0
        val mergedFoodPrice = when {
            foodPrice > 0.0 -> foodPrice
            cachedFoodPrice > 0.0 -> cachedFoodPrice
            prevFoodPrice > 0.0 -> prevFoodPrice
            mergedCash > 0.0 -> mergedCash
            else -> 0.0
        }
        val mergedPaymentMethod = paymentMethod.ifEmpty {
            paymentMethodCache[idKey] ?: paymentMethodCache[cacheKey] ?: prevJson?.optString("paymentMethod", "") ?: ""
        }
        cacheOrderPayment(idKey, mergedFoodPrice, mergedCash, mergedPaymentMethod)
        if (cacheKey != idKey) cacheOrderPayment(cacheKey, mergedFoodPrice, mergedCash, mergedPaymentMethod)

        val prevDist = prevJson?.optDouble("distanceKm", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val mergedDist = if (dist > 0.0) dist else prevDist
        val prevCustDist = prevJson?.optDouble("customerDistanceKm", 0.0)?.takeIf { !it.isNaN() } ?: 0.0

        val prevPLat = prevJson?.optDouble("pickupLat", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val prevPLng = prevJson?.optDouble("pickupLng", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val prevDLat = prevJson?.optDouble("destLat", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
        val prevDLng = prevJson?.optDouble("destLng", 0.0)?.takeIf { !it.isNaN() } ?: 0.0

        val mergedPLat = when {
            pickupLat != 0.0 -> pickupLat
            (cachedCoords?.getOrNull(0) ?: 0.0) != 0.0 -> cachedCoords!![0]
            else -> prevPLat
        }
        val mergedPLng = when {
            pickupLng != 0.0 -> pickupLng
            (cachedCoords?.getOrNull(1) ?: 0.0) != 0.0 -> cachedCoords!![1]
            else -> prevPLng
        }
        val mergedDLat = when {
            destLat != 0.0 -> destLat
            (cachedCoords?.getOrNull(2) ?: 0.0) != 0.0 -> cachedCoords!![2]
            else -> prevDLat
        }
        val mergedDLng = when {
            destLng != 0.0 -> destLng
            (cachedCoords?.getOrNull(3) ?: 0.0) != 0.0 -> cachedCoords!![3]
            else -> prevDLng
        }

        val calcFromMergedCoords = if (mergedPLat != 0.0 && mergedPLng != 0.0 && mergedDLat != 0.0 && mergedDLng != 0.0) {
            LocationEngine.calculateDistance(mergedPLat, mergedPLng, mergedDLat, mergedDLng)
        } else 0.0
        val mergedCustDist = when {
            customerDistanceKm > 0.0 -> customerDistanceKm
            prevCustDist > 0.0 -> prevCustDist
            else -> calcFromMergedCoords
        }

        val normalizedStatus = if (status.equals("Dispatched", ignoreCase = true) || status.equals("DISPATCHED", ignoreCase = true) || status.equals("Accepted", ignoreCase = true)) {
            "Accepted ✅"
        } else {
            status
        }

        val order = OrderModel(
            id = intId,
            reference = ref,
            status = normalizedStatus,
            restaurant = mergedRestaurant,
            pickupAddress = mergedPickupAddr,
            customerName = mergedCustName,
            customerPhone = mergedCustPhone,
            address = mergedAddress,
            price = mergedPrice,
            currency = currency,
            cashAmount = mergedCash,
            foodPrice = mergedFoodPrice,
            paymentMethod = mergedPaymentMethod,
            distanceKm = mergedDist,
            customerDistanceKm = mergedCustDist,
            pickupLat = mergedPLat,
            pickupLng = mergedPLng,
            destLat = mergedDLat,
            destLng = mergedDLng,
            decisionReason = decisionReason,
            time = timeStr
        )

        if ((idKey.isNotEmpty() && deletedOrderIds.contains(idKey)) ||
            (rawRef.isNotEmpty() && deletedOrderIds.contains(rawRef)) ||
            (cacheKey.isNotEmpty() && deletedOrderIds.contains(cacheKey))) {
            return
        }

        val lowNormSt = normalizedStatus.lowercase(Locale.US)
        val isDeadOrder = lowNormSt.contains("deliver") || lowNormSt.contains("توصيل") ||
            lowNormSt.contains("complet") || lowNormSt.contains("cancel") ||
            lowNormSt.contains("ملغ") || lowNormSt.contains("expired")
        if (isDeadOrder) {
            synchronized(syncedOrdersCache) {
                val keysToRem = mutableListOf<String>()
                for ((k, v) in syncedOrdersCache) {
                    val eId = v.optString("id", "").replace("#", "").trim()
                    val eRef = v.optString("reference", "").replace("#", "").trim()
                    if ((idKey.isNotEmpty() && (k == idKey || eId == idKey || eRef == idKey)) ||
                        (cacheKey.isNotEmpty() && (k == cacheKey || eRef == cacheKey || eId == cacheKey))) {
                        keysToRem.add(k)
                    }
                }
                for (k in keysToRem) syncedOrdersCache.remove(k)
            }
            return
        }

        synchronized(syncedOrdersCache) {
            val matchingKeys = mutableListOf<String>()
            for ((k, v) in syncedOrdersCache) {
                val eId = v.optString("id", "").replace("#", "").trim()
                val eRef = v.optString("reference", "").replace("#", "").trim()
                if ((idKey.isNotEmpty() && (k == idKey || eId == idKey || eRef == idKey)) ||
                    (cacheKey.isNotEmpty() && (k == cacheKey || eRef == cacheKey || eId == cacheKey))) {
                    matchingKeys.add(k)
                }
            }
            if (matchingKeys.isNotEmpty()) {
                // Update IN-PLACE at existing key so LinkedHashMap order never changes!
                val primaryExistingKey = matchingKeys[0]
                syncedOrdersCache[primaryExistingKey] = order.toJson()
                for (idx in 1 until matchingKeys.size) {
                    syncedOrdersCache.remove(matchingKeys[idx])
                }
            } else {
                val primaryKey = cacheKey.ifEmpty { idKey }
                if (primaryKey.isNotEmpty()) {
                    syncedOrdersCache[primaryKey] = order.toJson()
                }
            }
        }
        recordOrderForPopupHistory(order.toJson())
        refreshFloatingAppOrdersIfVisible()

        val isUnchangedExisting = prevJson != null &&
            prevJson.optString("status", "") == order.status &&
            prevJson.optString("restaurant", "") == order.restaurant &&
            prevJson.optString("customerName", "") == order.customerName &&
            prevJson.optString("customerPhone", "") == order.customerPhone &&
            prevJson.optString("address", "") == order.address &&
            Math.abs(prevJson.optDouble("price", 0.0) - order.price) < 0.01 &&
            Math.abs(prevJson.optDouble("foodPrice", 0.0) - order.foodPrice) < 0.01 &&
            Math.abs(prevJson.optDouble("cashAmount", 0.0) - order.cashAmount) < 0.01 &&
            Math.abs(prevJson.optDouble("pickupLat", 0.0) - order.pickupLat) < 0.00001 &&
            Math.abs(prevJson.optDouble("destLat", 0.0) - order.destLat) < 0.00001

        if (ctx != null && (!isUnchangedExisting || notifyUser)) {
            // 1. Direct synchronous ContentProvider IPC to XposedProvider (never blocked by background broadcast rules)
            try {
                val uri = android.net.Uri.parse("content://dev.jing.sanedhook.XposedService")
                val extras = android.os.Bundle().apply {
                    putString("order_json", order.toJson().toString())
                    putBoolean("notify_user", notifyUser)
                }
                ctx.contentResolver.call(uri, "logOrder", null, extras)
            } catch (_: Throwable) {}

            // 2. Explicit broadcast with FLAG_INCLUDE_STOPPED_PACKAGES and FLAG_RECEIVER_FOREGROUND
            try {
                val logIntent = Intent("dev.saned.assistant.ACTION_LOG_ORDER").apply {
                    component = ComponentName("dev.jing.sanedhook", "dev.saned.assistant.SanedReceiver")
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    putExtra("order_id", orderId)
                    putExtra("reference", ref)
                    putExtra("price", order.price)
                    putExtra("distance", order.distanceKm)
                    putExtra("customer_distance", order.customerDistanceKm)
                    putExtra("pickup_lat", order.pickupLat)
                    putExtra("pickup_lng", order.pickupLng)
                    putExtra("dest_lat", order.destLat)
                    putExtra("dest_lng", order.destLng)
                    putExtra("restaurant", order.restaurant)
                    putExtra("pickup_address", order.pickupAddress)
                    putExtra("status", order.status)
                    putExtra("decision_reason", order.decisionReason)
                    putExtra("customer_name", order.customerName)
                    putExtra("customer_phone", order.customerPhone)
                    putExtra("address", order.address)
                    putExtra("cash_amount", order.cashAmount)
                    putExtra("food_price", order.foodPrice)
                    putExtra("payment_method", order.paymentMethod)
                    putExtra("currency", currency)
                    putExtra("notify_user", notifyUser)
                }
                ctx.sendBroadcast(logIntent)
            } catch (_: Throwable) {}

            // 3. Also send original SanedAssistant Lvf1.run() broadcast ("dev.jing.sanedhook.b")
            try {
                val arr = JSONArray().apply { put(order.toJson()) }
                val bIntent = Intent("dev.jing.sanedhook.b").apply {
                    setPackage("dev.jing.sanedhook")
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                    putExtra("o", arr.toString())
                    putExtra("k", isMasterRunning)
                }
                ctx.sendBroadcast(bIntent)
            } catch (_: Throwable) {}

            // 4. Instant System Notification from host context when notifyUser == true
            if (notifyUser) {
                try {
                    val isAccepted = !order.isMissedOrRejected &&
                        (order.status.contains("Accept", ignoreCase = true) || order.status.contains("قبول"))
                    NotificationHelper.showOrderNotification(ctx, order, isAccepted = isAccepted)
                } catch (_: Throwable) {}
            }
        }

        try {
            val f = File("/data/local/tmp/saned_orders.json")
            val existing = if (f.exists()) f.readText() else "[]"
            val array = try { JSONArray(existing) } catch (_: Throwable) { JSONArray() }

            val newArray = JSONArray()
            newArray.put(order.toJson())
            val normRef = ref.replace("#", "").trim()
            val normId = idKey.replace("#", "").trim()
            for (i in 0 until array.length()) {
                if (newArray.length() >= 50) break
                val obj = array.optJSONObject(i) ?: continue
                val oldRef = obj.optString("reference", "").replace("#", "").trim()
                val oldId = obj.optString("id", "").replace("#", "").trim()
                if ((normRef.isNotEmpty() && (oldRef == normRef || oldId == normRef)) ||
                    (normId.isNotEmpty() && normId != "0" && (oldId == normId || oldRef == normId))) {
                    continue
                }
                newArray.put(obj)
            }
            f.writeText(newArray.toString())
            f.setReadable(true, false)
            f.setWritable(true, false)
        } catch (_: Throwable) {}
    }

    internal fun findAndTriggerOrder(root: View, activity: Activity, startTime: Long): Boolean {
        var acceptView: View? = null
        var rejectView: View? = null
        var confirmDialogBtn: View? = null
        var orderPrice = 0.0
        var distToRestaurant = 0.0
        var distToCustomer = 0.0
        var storeName = ""
        var pickupAddress = ""
        var orderId = ""
        var isNewOrderScreen = false

        val allTexts = mutableListOf<String>()
        val clickableCandidates = mutableListOf<View>()

        fun traverse(v: View) {
            val desc = v.contentDescription?.toString() ?: ""
            val text = (v as? TextView)?.text?.toString() ?: ""

            if (text.isNotEmpty()) allTexts.add(text)
            if (desc.isNotEmpty()) allTexts.add(desc)

            val combined = (text + " " + desc).trim().lowercase()

            if (v.isClickable || v.width > 180) {
                clickableCandidates.add(v)
            }

            if (combined.contains("accept") || combined.contains("قبول") ||
                combined.contains("تأكيد") || combined.contains("confirm") ||
                combined.contains("slide") || combined.contains("swipe") ||
                combined.contains(">>") || combined.contains("اسحب")) {
                if (acceptView == null || combined.contains("accept") || combined.contains("قبول")) {
                    acceptView = v
                }
            }

            if (combined.contains("reject") || combined.contains("رفض") || combined.contains("dismiss") || combined.contains("تجاهل") || combined.contains("إلغاء")) {
                if (rejectView == null || combined.equals("reject") || combined.equals("رفض")) {
                    rejectView = v
                }
            }

            if (combined.equals("confirm") || combined.equals("yes") ||
                combined.equals("تأكيد") || combined.equals("نعم")) {
                confirmDialogBtn = v
            }

            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    traverse(v.getChildAt(i))
                }
            }
        }

        traverse(root)

        if (confirmDialogBtn != null && confirmDialogBtn!!.isShown) {
            triggerClick(confirmDialogBtn!!)
        }

        var customerPhone = ""
        var customerName = ""
        var customerAddress = ""
        var cashAmount = 0.0
        var brandTitle = ""
        val decimalCandidates = mutableListOf<Double>()
        val integerPriceCandidates = mutableListOf<Double>()

        for (raw in allTexts) {
            val t = normalizeArabicNumerals(raw).trim()
            if (t.isEmpty()) continue

            if (t.contains("New Order", ignoreCase = true) || t.contains("طلب جديد", ignoreCase = true) ||
                t.contains("New Offer", ignoreCase = true) || t.contains("عرض جديد", ignoreCase = true) ||
                t.contains("Pick-up from", ignoreCase = true) || t.contains("Pickup from", ignoreCase = true) ||
                t.contains("Drop off at", ignoreCase = true) || t.contains("Drop-off at", ignoreCase = true) ||
                t.contains("Km From You", ignoreCase = true) || t.contains("Km From Pickup", ignoreCase = true) ||
                t.contains("كم منك", ignoreCase = true) || t.contains("نقطة الاستلام", ignoreCase = true)) {
                isNewOrderScreen = true
            }

            val mDistRest = Regex("""(\d+(?:\.\d+)?)\s*(?:Km\s*From\s*You|كم\s*منك|كم\s*عنك)""", RegexOption.IGNORE_CASE).find(t)
            if (mDistRest != null && distToRestaurant == 0.0) {
                distToRestaurant = mDistRest.groupValues[1].toDoubleOrNull() ?: 0.0
                continue
            }

            val mDistCust = Regex("""(\d+(?:\.\d+)?)\s*(?:Km\s*From\s*Pickup|Km\s*From\s*Store|كم\s*من\s*نقطة\s*الاستلام|كم\s*من\s*المتجر|كم\s*من\s*المطعم)""", RegexOption.IGNORE_CASE).find(t)
            if (mDistCust != null && distToCustomer == 0.0) {
                distToCustomer = mDistCust.groupValues[1].toDoubleOrNull() ?: 0.0
                continue
            }

            val mPickup = Regex("""(?:Pick-?up\s*from|استلام\s*من|الاستلام\s*من)\s*(.+)""", RegexOption.IGNORE_CASE).find(t)
            if (mPickup != null && pickupAddress.isEmpty()) {
                pickupAddress = mPickup.groupValues[1].trim()
                continue
            }

            val mDrop = Regex("""(?:Drop-?off\s*at|Deliver\s*to|توصيل\s*إلى|التوصيل\s*إلى|تسليم\s*في|نقطة\s*التسليم)\s*(.+)""", RegexOption.IGNORE_CASE).find(t)
            if (mDrop != null && customerAddress.isEmpty()) {
                customerAddress = mDrop.groupValues[1].trim()
                continue
            }

            val mPhone = Regex("""(?:\+?966|0)?5\d{8}""").find(t)
            if (mPhone != null && customerPhone.isEmpty()) {
                customerPhone = mPhone.value
            }

            val mCash = Regex("""(?:استلم نقداً|استلام نقدي|كاش|نقدا|نقداً|Collect\s*Cash|COD)[\s:]*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(t)
            if (mCash != null && cashAmount == 0.0) {
                cashAmount = mCash.groupValues[1].toDoubleOrNull() ?: 0.0
            }

            val isAddressOrMetaLine = t.contains("Pick-up", ignoreCase = true) ||
                t.contains("Pickup", ignoreCase = true) ||
                t.contains("Drop off", ignoreCase = true) ||
                t.contains("Drop-off", ignoreCase = true) ||
                t.contains("From You", ignoreCase = true) ||
                t.contains("From Pickup", ignoreCase = true) ||
                t.contains("Km", ignoreCase = true) ||
                t.contains("كم", ignoreCase = true) ||
                t.contains("Riyadh", ignoreCase = true) ||
                t.contains("Saudi", ignoreCase = true) ||
                t.contains("Prince", ignoreCase = true) ||
                t.contains("+")

            if (!isAddressOrMetaLine && !t.contains(".")) {
                val mId = Regex("""#?\s*(\d{6,12})""").find(t)
                if (mId != null && orderId.isEmpty()) {
                    orderId = "#" + mId.groupValues[1]
                }
            }

            if (!isAddressOrMetaLine &&
                !t.equals("New Order", ignoreCase = true) &&
                !t.equals("Reject", ignoreCase = true) &&
                !t.equals("Accept", ignoreCase = true) &&
                !t.equals(">>", ignoreCase = true) &&
                !t.equals("Google", ignoreCase = true)) {

                // Check for decimal price first (e.g. "10.002" in 68.jpg)
                val mDec = Regex("""(\d+\.\d+)""").find(t)
                if (mDec != null) {
                    val p = mDec.groupValues[1].toDoubleOrNull() ?: 0.0
                    if (p in 1.0..1000.0 && p != distToRestaurant && p != distToCustomer) {
                        decimalCandidates.add(p)
                    }
                } else {
                    val mCurr = Regex("""(?:[#﷼\$€£]|SAR|رس|ر\.س|ريال)\s*(\d+(?:\.\d+)?)|(\d+(?:\.\d+)?)\s*(?:[#﷼\$€£]|SAR|رس|ر\.س|ريال)""", RegexOption.IGNORE_CASE).find(t)
                    if (mCurr != null) {
                        val numStr = mCurr.groupValues[1].ifEmpty { mCurr.groupValues[2] }
                        val p = numStr.toDoubleOrNull() ?: 0.0
                        if (p in 1.0..1000.0) decimalCandidates.add(p)
                    } else if (t.any { it.isLetter() } && brandTitle.isEmpty() && t.length in 2..40) {
                        brandTitle = t
                    }
                }
            }
        }

        if (orderPrice == 0.0) {
            if (decimalCandidates.isNotEmpty()) {
                orderPrice = decimalCandidates.first()
            } else if (integerPriceCandidates.isNotEmpty()) {
                orderPrice = integerPriceCandidates.first()
            }
        }

        if (storeName.isEmpty()) {
            storeName = when {
                brandTitle.isNotEmpty() && pickupAddress.isNotEmpty() -> "$brandTitle — $pickupAddress"
                pickupAddress.isNotEmpty() -> pickupAddress
                brandTitle.isNotEmpty() -> brandTitle
                else -> ""
            }
        }

        // Try extracting real numeric Order ID from the Activity / Intent if not shown as text on screen
        if (orderId.isEmpty()) {
            orderId = extractOrderIdFromActivity(activity)
        }

        // Geometry-based slider detection (for Canvas / Custom Slider views)
        if (acceptView == null && isNewOrderScreen) {
            val dm = activity.resources.displayMetrics
            val screenW = dm.widthPixels
            val screenH = dm.heightPixels

            val sliderList = mutableListOf<View>()
            fun findSliderCandidates(v: View) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                if (v.width > (screenW * 0.45) && v.height in 35..220 && loc[1] > (screenH * 0.65)) {
                    sliderList.add(v)
                }
                if (v is ViewGroup) {
                    for (idx in 0 until v.childCount) {
                        findSliderCandidates(v.getChildAt(idx))
                    }
                }
            }
            findSliderCandidates(root)

            acceptView = sliderList.maxByOrNull {
                val loc = IntArray(2)
                it.getLocationOnScreen(loc)
                loc[1]
            } ?: clickableCandidates.maxByOrNull {
                val loc = IntArray(2)
                it.getLocationOnScreen(loc)
                loc[1]
            }
        }

        val hasOrderDetails = isNewOrderScreen || (orderPrice > 0.0 && (distToRestaurant > 0.0 || storeName.isNotEmpty()))
        if (!hasOrderDetails) {
            return false
        }

        if (orderId.isEmpty()) {
            // Deterministic ID for NewOrderScreen when numeric ID is not displayed in TextViews (as in 68.jpg)
            val pTag = (orderPrice * 1000).toInt()
            val rTag = (distToRestaurant * 10).toInt()
            val cTag = (distToCustomer * 10).toInt()
            orderId = "#JH-$pTag-$rTag-$cTag"
        }

        if (acceptView != null && hasOrderDetails) {
            val signature = "$orderId-$orderPrice-$distToRestaurant-$distToCustomer"
            val now = System.currentTimeMillis()
            if (signature == lastHandledOrderSignature && (now - lastHandledTimestamp) < 4000L) {
                return true
            }

            lastHandledOrderSignature = signature
            lastHandledTimestamp = now

            evaluateAndProcessOrder(
                act = activity,
                dialogRoot = root,
                btnAccept = acceptView!!,
                btnReject = rejectView,
                price = orderPrice,
                distRest = distToRestaurant,
                distCust = distToCustomer,
                orderId = orderId,
                storeName = storeName,
                pickupAddr = pickupAddress,
                custAddr = customerAddress,
                custName = customerName,
                custPhone = customerPhone,
                cashAmt = cashAmount,
                startTime = startTime
            )
            return true
        }

        return false
    }

    internal fun scanHomeScreenOrderCards(root: View, activity: Activity): Boolean {
        var newOrderCardView: View? = null
        var foundOrderId = ""
        var foundStore = ""

        fun traverseList(v: View) {
            val text = (v as? TextView)?.text?.toString() ?: ""
            val desc = v.contentDescription?.toString() ?: ""
            val combined = "$text $desc".trim()

            if (combined.equals("New", ignoreCase = true) || combined.equals("جديد", ignoreCase = true) ||
                combined.contains("طلب متاح", ignoreCase = true)) {
                var parent = v.parent as? View
                while (parent != null) {
                    if (parent.width > 300 && parent.height in 80..600) {
                        newOrderCardView = parent
                        break
                    }
                    parent = parent.parent as? View
                }
                if (newOrderCardView == null) newOrderCardView = v
            }

            val mId = Regex("""\b(\d{7,10})\b""").find(combined)
            if (mId != null && foundOrderId.isEmpty()) {
                foundOrderId = "#" + mId.groupValues[1]
            }

            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    traverseList(v.getChildAt(i))
                }
            }
        }

        traverseList(root)

        if (newOrderCardView != null && foundOrderId.isNotEmpty()) {
            val signature = "home-$foundOrderId"
            val now = System.currentTimeMillis()
            if (signature == lastHandledOrderSignature && (now - lastHandledTimestamp) < 3000L) {
                return false
            }

            lastHandledOrderSignature = signature
            lastHandledTimestamp = now

            if (loggedOrderIds.add(foundOrderId)) {
                lastOrderEvent = "Order $foundOrderId available in orders list"
                sendOrderToLog(foundOrderId, 0.0, 0.0, foundStore, "Order List Card 📋")
            }

            if (isAutoAccept && isMasterRunning) {
                mainHandler.post {
                    triggerClick(newOrderCardView!!)
                }
                return true
            }
        }

        return false
    }

    internal fun evaluateAndProcessOrder(
        act: Activity,
        dialogRoot: View,
        btnAccept: View,
        btnReject: View?,
        price: Double,
        distRest: Double,
        distCust: Double,
        orderId: String,
        storeName: String,
        pickupAddr: String,
        custAddr: String,
        custName: String,
        custPhone: String,
        cashAmt: Double,
        startTime: Long
    ) {
        val cleanPrice = String.format(Locale.US, "%.2f", price).toDoubleOrNull() ?: price
        val (decision, reason) = evaluateOrderDecision(cleanPrice, distRest, distCust)

        when (decision) {
            "REJECT" -> {
                executeDirectApiCall(orderId.replace("#", ""), "REJECT")
                if (btnReject != null) {
                    triggerClick(btnReject)
                }
                lastOrderEvent = "Order $orderId auto-rejected ($reason)"
                showAutoRejectToast(orderId, distRest, distCust)
                sendOrderToLog(
                    orderId = orderId,
                    price = cleanPrice,
                    dist = distRest,
                    restaurant = storeName,
                    status = "Rejected ❌ · $reason",
                    customerName = custName,
                    customerPhone = custPhone,
                    address = custAddr,
                    cashAmount = cashAmt,
                    pickupAddress = pickupAddr,
                    customerDistanceKm = distCust,
                    decisionReason = reason
                )
                if (btnReject != null) {
                    triggerClick(btnReject)
                }
                act.runOnUiThread {
                    try {
                        if (dialogRoot is ViewGroup && dialogRoot !== act.window?.decorView) {
                            dialogRoot.visibility = View.GONE
                        }
                        if (act.javaClass.name.contains("IncomingDispatch", ignoreCase = true)) {
                            closeDispatchActivitySafely(act, false)
                        }
                    } catch (_: Throwable) {}
                }
                executeDirectApiCall(orderId.replace("#", ""), "REJECT")
            }

            "DRY_RUN" -> {
                lastOrderEvent = "Order $orderId dry-run ($reason)"
                showToast(act, "🔍 [Dry-Run]: Would accept $orderId ($cleanPrice SAR, $distRest km)")
                sendOrderToLog(
                    orderId = orderId,
                    price = cleanPrice,
                    dist = distRest,
                    restaurant = storeName,
                    status = "Dry-Run 🔍 · Would Accept",
                    customerName = custName,
                    customerPhone = custPhone,
                    address = custAddr,
                    cashAmount = cashAmt,
                    pickupAddress = pickupAddr,
                    customerDistanceKm = distCust,
                    decisionReason = reason
                )
            }

            "ACCEPT" -> {
                executeDirectApiCall(orderId.replace("#", ""), "ACCEPT")
                if (isAccepting.compareAndSet(false, true)) {
                    val latency = 0L
                    CoroutineScope(Dispatchers.Main).launch {
                        try {
                            simulateSwipe(btnAccept, dialogRoot, act)

                            lastOrderEvent = "Order $orderId accepted in ${latency}ms"
                            showToast(act, "✅ Accepted $orderId ($cleanPrice SAR · $distRest km) in ${latency}ms!")
                            sendOrderToLog(
                                orderId = orderId,
                                price = cleanPrice,
                                dist = distRest,
                                restaurant = storeName,
                                status = "Accepted ✅",
                                customerName = custName,
                                customerPhone = custPhone,
                                address = custAddr,
                                cashAmount = cashAmt,
                                pickupAddress = pickupAddr,
                                customerDistanceKm = distCust,
                                decisionReason = "Accepted in ${latency}ms"
                            )
                            playAlertSound()
                        } finally {
                            delay(600)
                            isAccepting.set(false)
                        }
                    }
                }
            }

            else -> {
                // MANUAL: Log the order to Orders list with full details even when auto-accept/reject is off or skipped!
                lastOrderEvent = "Order $orderId logged ($reason)"
                showToast(act, "↩️ Order $orderId: $reason")
                sendOrderToLog(
                    orderId = orderId,
                    price = cleanPrice,
                    dist = distRest,
                    restaurant = storeName,
                    status = "Missed / Manual · $reason",
                    customerName = custName,
                    customerPhone = custPhone,
                    address = custAddr,
                    cashAmount = cashAmt,
                    pickupAddress = pickupAddr,
                    customerDistanceKm = distCust,
                    decisionReason = reason
                )
            }
        }
    }

    internal fun simulateSwipe(view: View, dialogRoot: View, activity: Activity) {
        val targetView = findSliderRoot(view)

        val targetLoc = IntArray(2)
        targetView.getLocationOnScreen(targetLoc)

        val rootLoc = IntArray(2)
        dialogRoot.getLocationOnScreen(rootLoc)

        val decorLoc = IntArray(2)
        activity.window?.decorView?.getLocationOnScreen(decorLoc)

        val viewLoc = IntArray(2)
        view.getLocationOnScreen(viewLoc)

        val viewW = targetView.width.toFloat().coerceAtLeast(200f)
        val viewH = targetView.height.toFloat().coerceAtLeast(50f)

        val isRtl = (activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)

        // 1. Local coordinates relative to targetView
        val localY = (viewH / 2f).coerceAtLeast(15f)
        val localStartX = if (isRtl) (viewW - 40f).coerceAtLeast(20f) else 40f.coerceAtMost(viewW - 20f)
        val localEndX = if (isRtl) 20f.coerceAtMost(viewW - 20f) else (viewW - 40f).coerceAtLeast(20f)

        // 2. Relative coordinates for dialogRoot (bounds-safe)
        val rootOffsetX = targetLoc[0] - rootLoc[0]
        val rootOffsetY = targetLoc[1] - rootLoc[1]
        val rootY = rootOffsetY + localY
        val rootStartX = rootOffsetX + localStartX
        val rootEndX = rootOffsetX + localEndX

        // 3. Relative coordinates for decorView
        val decorOffsetX = targetLoc[0] - decorLoc[0]
        val decorOffsetY = targetLoc[1] - decorLoc[1]
        val decorY = decorOffsetY + localY
        val decorStartX = decorOffsetX + localStartX
        val decorEndX = decorOffsetX + localEndX

        // Immediate direct clicks and reflection callback triggers
        triggerClick(view)
        triggerClick(targetView)

        var curr: View? = targetView
        while (curr != null) {
            try {
                for (m in curr.javaClass.declaredMethods) {
                    val name = m.name.lowercase()
                    if (name.contains("complete") || name.contains("slide") || name.contains("swipe") || name.contains("accept") || name.contains("confirm")) {
                        m.isAccessible = true
                        if (m.parameterTypes.isEmpty()) {
                            m.invoke(curr)
                        } else if (m.parameterTypes.size == 1 && m.parameterTypes[0] == Boolean::class.javaPrimitiveType) {
                            m.invoke(curr, true)
                        }
                    }
                }
            } catch (_: Throwable) {}
            curr = curr.parent as? View
        }

        CoroutineScope(Dispatchers.Main).launch {
            try {
                val downTime = SystemClock.uptimeMillis()

                fun dispatchEvent(action: Int, eventTime: Long, progress: Float) {
                    val curLocalX = localStartX + (localEndX - localStartX) * progress
                    val curRootX = rootStartX + (rootEndX - rootStartX) * progress
                    val curDecorX = decorStartX + (decorEndX - decorStartX) * progress

                    // A) targetView dispatch (in targetView local coordinates)
                    try {
                        val ev = MotionEvent.obtain(downTime, eventTime, action, curLocalX, localY, 0)
                        targetView.dispatchTouchEvent(ev)
                        ev.recycle()
                    } catch (_: Throwable) {}

                    // B) dialogRoot dispatch (in dialogRoot relative coordinates)
                    try {
                        val ev = MotionEvent.obtain(downTime, eventTime, action, curRootX, rootY, 0)
                        dialogRoot.dispatchTouchEvent(ev)
                        ev.recycle()
                    } catch (_: Throwable) {}

                    // C) view dispatch (if separate child)
                    if (view !== targetView) {
                        try {
                            val vLocalX = (targetLoc[0] - viewLoc[0]) + curLocalX
                            val vLocalY = (targetLoc[1] - viewLoc[1]) + localY
                            val ev = MotionEvent.obtain(downTime, eventTime, action, vLocalX, vLocalY, 0)
                            view.dispatchTouchEvent(ev)
                            ev.recycle()
                        } catch (_: Throwable) {}
                    }

                    // D) decorView dispatch (in decorView relative coordinates)
                    try {
                        val decor = activity.window?.decorView
                        if (decor != null && decor !== dialogRoot) {
                            val ev = MotionEvent.obtain(downTime, eventTime, action, curDecorX, decorY, 0)
                            decor.dispatchTouchEvent(ev)
                            ev.recycle()
                        }
                    } catch (_: Throwable) {}
                }

                // 1. ACTION_DOWN
                dispatchEvent(MotionEvent.ACTION_DOWN, downTime, 0f)
                delay(2)

                // 2. Ultra-fast ACTION_MOVE (6 steps x 2ms = 12ms total swipe time)
                val steps = 6
                for (step in 1..steps) {
                    val progress = step.toFloat() / steps.toFloat()
                    val eventTime = downTime + (step * 4L)
                    dispatchEvent(MotionEvent.ACTION_MOVE, eventTime, progress)
                    delay(2)
                }

                // 3. ACTION_UP
                val upTime = SystemClock.uptimeMillis()
                dispatchEvent(MotionEvent.ACTION_UP, upTime, 1.0f)

                delay(30)
                // Post-swipe clicks
                try { targetView.performClick() } catch (_: Throwable) {}
                try { view.performClick() } catch (_: Throwable) {}
            } catch (_: Throwable) {}
        }
    }

    internal fun triggerClick(view: View) {
        try {
            view.performClick()
            view.callOnClick()
        } catch (_: Throwable) {}

        try {
            val cx = (view.width / 2f).coerceAtLeast(10f)
            val cy = (view.height / 2f).coerceAtLeast(10f)
            val downTime = SystemClock.uptimeMillis()

            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0)
            view.dispatchTouchEvent(down)
            down.recycle()

            val up = MotionEvent.obtain(downTime, downTime + 30, MotionEvent.ACTION_UP, cx, cy, 0)
            view.dispatchTouchEvent(up)
            up.recycle()
        } catch (_: Throwable) {}
    }

    internal fun findSliderRoot(v: View): View {
        var curr = v
        while (curr.parent is View) {
            val p = curr.parent as View
            if (p.width > 260 && p.height in 50..300) {
                return p
            }
            curr = p
        }
        return v
    }

    internal fun normalizeArabicNumerals(str: String): String {
        return str.replace('٠', '0')
            .replace('١', '1')
            .replace('٢', '2')
            .replace('٣', '3')
            .replace('٤', '4')
            .replace('٥', '5')
            .replace('٦', '6')
            .replace('٧', '7')
            .replace('٨', '8')
            .replace('٩', '9')
    }

    @Volatile internal var activeRejectToast: Toast? = null
    @Volatile internal var lastRejectToastOrderId: String = ""
    @Volatile internal var lastRejectToastMs: Long = 0L

    internal fun showAutoRejectToast(orderId: String, distRest: Double, distCust: Double) {
        val now = SystemClock.elapsedRealtime()
        if (orderId == lastRejectToastOrderId && (now - lastRejectToastMs) < 1800L) return
        lastRejectToastOrderId = orderId
        lastRejectToastMs = now
        val ctx = currentActivity ?: appContext ?: return
        val rStr = String.format(Locale.US, "%.1f", distRest)
        val cStr = String.format(Locale.US, "%.1f", distCust)
        val msg = if (appUiLanguage == "ar") {
            "❌ تم رفض الطلب • $orderId (${rStr}كم / ${cStr}كم)"
        } else {
            "❌ ORDER REJECTED • $orderId (${rStr}km / ${cStr}km)"
        }
        mainHandler.post {
            try {
                activeRejectToast?.cancel()
                val t = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT)
                activeRejectToast = t
                t.show()
            } catch (_: Throwable) {}
        }
    }

    internal fun showToast(context: Context, message: String) {
        // In-app Toasts inside net.jahez.fleets are hidden except explicit ORDER REJECTED bottom alert
    }

    @Volatile internal var lastAlertSoundElapsedMs: Long = 0L

    internal fun playAlertSound() {
        if (!isSoundEnabled) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastAlertSoundElapsedMs < 1200L) return
        lastAlertSoundElapsedMs = now
        mainHandler.post {
            try {
                val ctx = currentActivity?.applicationContext ?: appContext
                val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val stream = if ((am?.getStreamVolume(AudioManager.STREAM_NOTIFICATION) ?: 1) > 0) {
                    AudioManager.STREAM_NOTIFICATION
                } else {
                    AudioManager.STREAM_ALARM
                }
                val toneGen = ToneGenerator(stream, 100)
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
                mainHandler.postDelayed({
                    try { toneGen.release() } catch (_: Throwable) {}
                }, 700L)
            } catch (_: Throwable) {}
        }
    }
    @Volatile internal var pinnedSanedEdgeAddrs: List<java.net.InetAddress> = emptyList()
    private val deadEdgeIpCooldownUntilRt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun markEdgeIpTimedOut(errMsg: String?) {
        if (errMsg.isNullOrBlank()) return
        val m = Regex("/(\\d{1,3}(?:\\.\\d{1,3}){3})").find(errMsg) ?: return
        val ip = m.groupValues[1]
        if (ip == "192.0.0.2" || ip.startsWith("127.")) return
        val until = SystemClock.elapsedRealtime() + 15_000L
        deadEdgeIpCooldownUntilRt[ip] = until
        val cur = pinnedSanedEdgeAddrs
        if (cur.any { it.hostAddress == ip }) {
            pinnedSanedEdgeAddrs = cur.filterNot { it.hostAddress == ip }
            DiagnosticLogger.logWarn("FastEdge", "Evicted timed-out edge IP $ip for 15s (remaining=${pinnedSanedEdgeAddrs.size})")
        }
    }
    @Volatile internal var lastEdgeProbeRt: Long = 0L
    @Volatile internal var lastObservedCfPop: String = ""
    @Volatile internal var lastObservedNonVpnNetHandle: Long = -1L
    @Volatile internal var initialModuleApkStamp: String = ""

    internal fun checkAndAutoRestartOnModuleUpdate(ctx: Context) {
        if (ctx.packageName != "net.jahez.fleets") return
        try {
            val ai = ctx.packageManager.getApplicationInfo("dev.jing.sanedhook", 0)
            val f = File(ai.sourceDir)
            val curStamp = "${f.lastModified()}_${f.length()}"
            if (curStamp.isEmpty() || f.length() <= 0L) return
            if (initialModuleApkStamp.isEmpty()) {
                initialModuleApkStamp = curStamp
                return
            }
            if (curStamp != initialModuleApkStamp) {
                initialModuleApkStamp = curStamp
                DiagnosticLogger.logWarn(
                    "OrderInterceptor",
                    "Detected updated J-Driver APK on disk ($curStamp) while Saned was running -> auto-restarting net.jahez.fleets to activate DEEP_LOG_A17_V7!"
                )
                try {
                    showToast(ctx, "🔄 تم تحديث J-Driver — جاري إعادة تشغيل ساند لتفعيل التحديث الجديد...")
                } catch (_: Throwable) {}
                mainHandler.postDelayed({
                    try {
                        val launchIntent = ctx.packageManager.getLaunchIntentForPackage("net.jahez.fleets")?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        if (launchIntent != null) ctx.startActivity(launchIntent)
                    } catch (_: Throwable) {}
                    android.os.Process.killProcess(android.os.Process.myPid())
                }, 350L)
            }
        } catch (_: Throwable) {}
    }

    internal fun isVpnTransportActive(ctx: Context?): Boolean {
        if (ctx == null) return false
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = cm.activeNetwork
                val caps = if (active != null) cm.getNetworkCapabilities(active) else null
                if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return true
            }
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return true
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    internal fun findUnderlyingNonVpnNetwork(ctx: Context?): android.net.Network? {
        if (ctx == null) return null
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = cm.activeNetwork
                if (active != null) {
                    val activeCaps = cm.getNetworkCapabilities(active)
                    if (activeCaps != null &&
                        activeCaps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        !activeCaps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
                    ) {
                        return active
                    }
                }
            }
            var bestNet: android.net.Network? = null
            var bestScore = -1
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue
                var score = 1
                if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 10
                if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) score += 4
                else if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) score += 3
                if (score > bestScore) {
                    bestScore = score
                    bestNet = net
                }
            }
            bestNet
        } catch (_: Throwable) {
            null
        }
    }

    internal fun getUnderlyingNonVpnNetworkHandle(ctx: Context?): Long {
        val net = findUnderlyingNonVpnNetwork(ctx) ?: return -1L
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) net.networkHandle else net.hashCode().toLong()
        } catch (_: Throwable) {
            -1L
        }
    }

    internal fun createBypassVpnSocketFactory(): javax.net.SocketFactory {
        return object : javax.net.SocketFactory() {
            private fun getTargetFactory(): javax.net.SocketFactory {
                val nonVpnNet = findUnderlyingNonVpnNetwork(appContext)
                return try {
                    nonVpnNet?.socketFactory ?: getDefault()
                } catch (_: Throwable) {
                    getDefault()
                }
            }

            override fun createSocket(): java.net.Socket {
                return try {
                    getTargetFactory().createSocket()
                } catch (_: Throwable) {
                    getDefault().createSocket()
                }
            }

            override fun createSocket(host: String, port: Int): java.net.Socket {
                return try {
                    getTargetFactory().createSocket(host, port)
                } catch (_: Throwable) {
                    getDefault().createSocket(host, port)
                }
            }

            override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int): java.net.Socket {
                return try {
                    getTargetFactory().createSocket(host, port, localHost, localPort)
                } catch (_: Throwable) {
                    getDefault().createSocket(host, port, localHost, localPort)
                }
            }

            override fun createSocket(host: java.net.InetAddress, port: Int): java.net.Socket {
                return try {
                    getTargetFactory().createSocket(host, port)
                } catch (_: Throwable) {
                    getDefault().createSocket(host, port)
                }
            }

            override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int): java.net.Socket {
                return try {
                    getTargetFactory().createSocket(address, port, localAddress, localPort)
                } catch (_: Throwable) {
                    getDefault().createSocket(address, port, localAddress, localPort)
                }
            }
        }
    }

    internal fun parseIpv4Literal(ipStr: String, hostname: String): java.net.InetAddress? {
        val clean = ipStr.trim()
        if (clean.count { it == '.' } != 3) return null
        return try {
            val parts = clean.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for (idx in 0..3) {
                val v = parts[idx].toInt()
                if (v < 0 || v > 255) return null
                bytes[idx] = v.toByte()
            }
            java.net.InetAddress.getByAddress(hostname, bytes)
        } catch (_: Throwable) {
            null
        }
    }

    private fun createRawIpTransportClient(dnsOverride: okhttp3.Dns? = null): OkHttpClient {
        val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAllCerts, SecureRandom())
        val builder = OkHttpClient.Builder()
            .socketFactory(createBypassVpnSocketFactory())
            .sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectionPool(ConnectionPool(2, 10, TimeUnit.SECONDS))
            .connectTimeout(1600, TimeUnit.MILLISECONDS)
            .readTimeout(1600, TimeUnit.MILLISECONDS)
            .writeTimeout(1600, TimeUnit.MILLISECONDS)
        if (dnsOverride != null) builder.dns(dnsOverride)
        return builder.build()
    }

    internal fun resolveSaudiEdgeIpsViaDoh(hostname: String): List<java.net.InetAddress> {
        val out = ArrayList<java.net.InetAddress>()
        // Use raw IPv4 DoH servers directly so Android Private DNS & carrier IPv6 are completely bypassed
        val dohUrls = listOf(
            "https://8.8.8.8/resolve?name=$hostname&type=A&edns_client_subnet=212.118.0.0/16",
            "https://1.1.1.1/dns-query?name=$hostname&type=A",
            "https://8.8.4.4/resolve?name=$hostname&type=A&edns_client_subnet=212.118.0.0/16",
            "https://1.0.0.1/dns-query?name=$hostname&type=A"
        )
        val rawIpDns = object : okhttp3.Dns {
            override fun lookup(host: String): List<java.net.InetAddress> {
                val parsed = parseIpv4Literal(host, host)
                if (parsed != null) return listOf(parsed)
                return okhttp3.Dns.SYSTEM.lookup(host).filterIsInstance<java.net.Inet4Address>()
            }
        }
        val dohClient = try { createRawIpTransportClient(rawIpDns) } catch (_: Throwable) { null } ?: return out
        for (u in dohUrls) {
            try {
                val req = Request.Builder()
                    .url(u)
                    .get()
                    .header("Accept", "application/dns-json")
                    .build()
                dohClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val txt = resp.body?.string() ?: ""
                        val ans = JSONObject(txt).optJSONArray("Answer")
                        if (ans != null) {
                            for (i in 0 until ans.length()) {
                                val obj = ans.optJSONObject(i) ?: continue
                                if (obj.optInt("type") == 1) {
                                    val addr = parseIpv4Literal(obj.optString("data", ""), hostname)
                                    if (addr != null) out.add(addr)
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return out.distinctBy { it.hostAddress }
    }

    internal fun probeBestRiyadhEdgeIps(hostname: String, ctx: Context?): Pair<List<java.net.InetAddress>, String> {
        val sysV4 = try {
            okhttp3.Dns.SYSTEM.lookup(hostname).filterIsInstance<java.net.Inet4Address>()
        } catch (_: Throwable) {
            emptyList()
        }
        val dohAddrs = resolveSaudiEdgeIpsViaDoh(hostname)
        val candidates = (sysV4 + dohAddrs).distinctBy { it.hostAddress }.take(6)
        if (candidates.isEmpty()) return Pair(emptyList(), "")

        data class ProbeResult(val addr: java.net.InetAddress, val pop: String, val rttMs: Long)
        val results = ArrayList<ProbeResult>()

        for (cand in candidates) {
            try {
                val singleIpDns = object : okhttp3.Dns {
                    override fun lookup(host: String): List<java.net.InetAddress> = listOf(cand)
                }
                val probeClient = createRawIpTransportClient(singleIpDns)
                val t0 = System.nanoTime()
                val req = Request.Builder()
                    .url("https://$hostname/")
                    .head()
                    .header("User-Agent", "okhttp/5.1.0")
                    .header("Connection", "close")
                    .build()
                probeClient.newCall(req).execute().use { resp ->
                    val rtt = (System.nanoTime() - t0) / 1_000_000L
                    val pop = (resp.header("cf-ray") ?: "").substringAfterLast("-", "").uppercase()
                    results.add(ProbeResult(cand, pop, rtt))
                }
                try { probeClient.connectionPool.evictAll() } catch (_: Throwable) {}
            } catch (_: Throwable) {}
        }

        if (results.isEmpty()) return Pair(candidates, "")
        val ruhFirst = results.sortedWith(
            compareBy<ProbeResult>(
                { if (it.pop == "RUH") 0 else if (it.pop in setOf("JED", "DMM", "KWI", "BAH", "DXB", "MCT")) 1 else 2 },
                { it.rttMs }
            )
        )
        val summary = ruhFirst.joinToString { "${it.addr.hostAddress}->-${it.pop}(${it.rttMs}ms)" }
        val vpnActive = isVpnTransportActive(ctx)
        val hasNonVpn = findUnderlyingNonVpnNetwork(ctx) != null
        DiagnosticLogger.logStep("EdgeRoute", "Probe IPv4 candidates: [$summary] | vpnActive=$vpnActive, nonVpnBypass=$hasNonVpn")
        val bestPop = ruhFirst.first().pop
        val orderedWithFallback = ruhFirst.map { it.addr }.distinctBy { it.hostAddress }
        return Pair(orderedWithFallback, bestPop)
    }

    internal fun createUnsafeOkHttpClient(): OkHttpClient {
        return try {
            val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            })
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, trustAllCerts, SecureRandom())
            val sslSocketFactory = sslContext.socketFactory
            val fastIpv4Dns = object : okhttp3.Dns {
                @Volatile private var cachedSanedAddrs: List<java.net.InetAddress> = emptyList()
                @Volatile private var lastDnsResolveRt: Long = 0L

                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    return try {
                        val isSaned = hostname.contains("saned.io", ignoreCase = true) || hostname.contains("jahez.net", ignoreCase = true)
                        val sysAll = try { okhttp3.Dns.SYSTEM.lookup(hostname) } catch (_: Throwable) { emptyList() }
                        val v6Fallback = sysAll.filterIsInstance<java.net.Inet6Address>()
                        val nowCooldownRt = SystemClock.elapsedRealtime()
                        fun applyCooldown(list: List<java.net.InetAddress>): List<java.net.InetAddress> {
                            if (deadEdgeIpCooldownUntilRt.isEmpty()) return list
                            val healthy = list.filter { (deadEdgeIpCooldownUntilRt[it.hostAddress] ?: 0L) <= nowCooldownRt }
                            return healthy.ifEmpty { list }
                        }
                        if (isSaned && pinnedSanedEdgeAddrs.isNotEmpty()) {
                            val fallbackV4 = sysAll.filterIsInstance<java.net.Inet4Address>()
                            // Prefer pinned IPv4 (-RUH) first, keep other IPv4 + IPv6 (for 192.0.0.2 CLAT networks) as fallback
                            val combined = applyCooldown((pinnedSanedEdgeAddrs + fallbackV4 + v6Fallback).distinctBy { it.hostAddress })
                            if (combined.isNotEmpty()) return combined
                        }
                        val nowRt = SystemClock.elapsedRealtime()
                        if (isSaned && cachedSanedAddrs.isNotEmpty() && (nowRt - lastDnsResolveRt) < 120_000L) {
                            return (cachedSanedAddrs + v6Fallback).distinctBy { it.hostAddress }
                        }
                        // Prefer IPv4 first for lowest latency, but keep IPv6 fallback so CLAT/464XLAT (192.0.0.2) never times out
                        val v4Only = sysAll.filterIsInstance<java.net.Inet4Address>()
                        val resolved = if (isSaned) {
                            applyCooldown((v4Only.ifEmpty { resolveSaudiEdgeIpsViaDoh(hostname) } + v6Fallback).distinctBy { it.hostAddress })
                        } else {
                            (v4Only + v6Fallback).ifEmpty { sysAll }.distinctBy { it.hostAddress }
                        }
                        if (isSaned && resolved.isNotEmpty()) {
                            cachedSanedAddrs = resolved
                            lastDnsResolveRt = nowRt
                        }
                        resolved.ifEmpty { sysAll }
                    } catch (_: Throwable) {
                        val fallbackDoh = if (hostname.contains("saned.io", ignoreCase = true) || hostname.contains("jahez.net", ignoreCase = true)) {
                            resolveSaudiEdgeIpsViaDoh(hostname)
                        } else emptyList()
                        fallbackDoh.ifEmpty { okhttp3.Dns.SYSTEM.lookup(hostname).filterIsInstance<java.net.Inet4Address>() }
                    }
                }
            }

            // Match my-saned clean OkHttp config: system DNS, default socketFactory, 15s ping, 2500ms timeouts
            OkHttpClient.Builder()
                .sslSocketFactory(sslSocketFactory, trustAllCerts[0] as X509TrustManager)
                .hostnameVerifier { _, _ -> true }
                .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
                .pingInterval(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .writeTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
        } catch (_: Throwable) {
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
                .pingInterval(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .writeTimeout(2500, TimeUnit.MILLISECONDS)
                .build()
        }
    }

    // =========================================================================
    // FLOATING OVERLAY ICON (EXACT 10.JPG) & COMPACT J-DRIVER QUICK MENU (12.JPG)
    // =========================================================================
    internal const val FLOATING_BUBBLE_TAG = "JDRIVER_FLOATING_BUBBLE_V3"
    internal const val LEGACY_BUBBLE_TAG_1 = "SANED_FLOATING_OVERLAY_BUBBLE"
    internal const val LEGACY_BUBBLE_TAG_2 = "SANED_FLOATING_FULL_APP_WINDOW"
    internal const val FLOATING_DOT_TAG = "JDRIVER_FLOATING_STATUS_DOT_V3"
    internal const val FLOATING_ICON_B64 = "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"

    @Volatile internal var cachedFloatingBitmap: android.graphics.Bitmap? = null
    @Volatile internal var savedBubbleX: Int = -1
    @Volatile internal var savedBubbleY: Int = -1
    @Volatile internal var activeQuickDialog: Dialog? = null
    @Volatile internal var lastQuickDialogOpenUptime: Long = 0L
    @Volatile internal var isPopupRecentOrdersExpanded: Boolean = false
    @Volatile internal var activePopupOrdersRefreshCallback: (() -> Unit)? = null
    internal val popupRecentOrdersHistory = java.util.Collections.synchronizedList(ArrayList<JSONObject>())















}
