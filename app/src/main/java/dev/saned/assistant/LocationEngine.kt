package dev.saned.assistant

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

object LocationEngine {

    @Volatile var isMasterRunning: Boolean = true
    @Volatile var isFakeLocationEnabled: Boolean = false
    @Volatile var isFixLocationUnknownEnabled: Boolean = true
    @Volatile var isTripSimulationActive: Boolean = false
    @Volatile var simulatedSpeedKmh: Float = 45.0f
    @Volatile var currentBearing: Float = 0.0f
    @Volatile var currentAccuracy: Float = 4.2f
    @Volatile var currentLat: Double = 0.0
    @Volatile var currentLng: Double = 0.0
    @Volatile var lastRealLat: Double = 0.0
    @Volatile var lastRealLng: Double = 0.0
    @Volatile var lastExternalStepRealtime: Long = 0L
    @Volatile var bgRouteLoopOnce: Boolean = false
    @Volatile var bgRouteVarSpeed: Boolean = true
    @Volatile var bgRouteMinSpdKmh: Float = 30.0f
    @Volatile var bgRouteMaxSpdKmh: Float = 75.0f
    @Volatile private var bgRouteDynSpdKmh: Float = 45.0f
    @Volatile private var bgRouteTickCounter: Int = 0
    @Volatile private var lastBgStepRealtimeMs: Long = 0L
    @Volatile private var bgRouteForward: Boolean = true
    @Volatile private var bgRouteTraveledM: Double = 0.0
    @Volatile private var bgRouteTotalM: Double = 0.0
    private val bgRouteWaypoints = java.util.concurrent.CopyOnWriteArrayList<Pair<Double, Double>>()
    @Volatile private var bgRouteCumMeters: DoubleArray = DoubleArray(0)
    @Volatile private var lastLoadedWaypointsSig: String = ""

    fun configureAutonomousRoute(
        waypointsJson: String?,
        loopOnce: Boolean,
        varSpeed: Boolean,
        minSpd: Float,
        maxSpd: Float
    ) {
        bgRouteLoopOnce = loopOnce
        bgRouteVarSpeed = varSpeed
        if (!minSpd.isNaN() && minSpd > 0f) bgRouteMinSpdKmh = minSpd
        if (!maxSpd.isNaN() && maxSpd >= bgRouteMinSpdKmh) bgRouteMaxSpdKmh = maxSpd
        if (waypointsJson.isNullOrBlank() || waypointsJson == "[]" || waypointsJson == lastLoadedWaypointsSig) return
        try {
            val arr = org.json.JSONArray(waypointsJson)
            if (arr.length() < 2) return
            val pts = ArrayList<Pair<Double, Double>>(arr.length())
            for (i in 0 until arr.length()) {
                val pt = arr.optJSONArray(i) ?: continue
                val lt = pt.optDouble(0, 0.0)
                val lg = pt.optDouble(1, 0.0)
                if (lt != 0.0 && lg != 0.0) pts.add(lt to lg)
            }
            if (pts.size < 2) return
            val cum = DoubleArray(pts.size)
            var total = 0.0
            cum[0] = 0.0
            for (i in 1 until pts.size) {
                val a = pts[i - 1]
                val b = pts[i]
                total += calculateDistance(a.first, a.second, b.first, b.second) * 1000.0
                cum[i] = total
            }
            bgRouteWaypoints.clear()
            bgRouteWaypoints.addAll(pts)
            bgRouteCumMeters = cum
            bgRouteTotalM = total
            bgRouteTraveledM = 0.0
            bgRouteForward = true
            lastLoadedWaypointsSig = waypointsJson
        } catch (_: Throwable) {}
    }

    private fun stepAutonomousRouteIfAppMinimized() {
        if (!isSpoofingActive() || !isTripSimulationActive) return
        val nowRt = SystemClock.elapsedRealtime()
        // Only step autonomously inside Saned if J-Driver is minimized/throttled and hasn't pushed a step in the last 900ms
        if (lastExternalStepRealtime > 0L && (nowRt - lastExternalStepRealtime) < 900L) return
        val pts = bgRouteWaypoints
        val cum = bgRouteCumMeters
        val totalM = bgRouteTotalM
        if (pts.size < 2 || cum.size < 2 || totalM <= 0.5) return

        bgRouteTickCounter++
        var preIdx = 0
        while (preIdx < cum.size - 2 && cum[preIdx + 1] < bgRouteTraveledM) preIdx++

        val spdKmh = if (!bgRouteVarSpeed) {
            simulatedSpeedKmh.coerceIn(2.0f, 240.0f)
        } else {
            val minS = bgRouteMinSpdKmh.coerceIn(2.0f, 220.0f)
            val maxS = bgRouteMaxSpdKmh.coerceIn(minS, 240.0f)
            val wave = (kotlin.math.sin(bgRouteTickCounter * 0.18) + 1.0) * 0.5
            val target = (minS + (maxS - minS) * wave).toFloat()
            bgRouteDynSpdKmh = (bgRouteDynSpdKmh * 0.65f + target * 0.35f).coerceIn(minS, maxS)
            bgRouteDynSpdKmh
        }
        simulatedSpeedKmh = spdKmh
        val dtSec = if (lastBgStepRealtimeMs > 0L) ((nowRt - lastBgStepRealtimeMs) / 1000.0).coerceIn(0.05, 1.5) else 0.5
        lastBgStepRealtimeMs = nowRt
        val stepM = (spdKmh / 3.6) * dtSec

        if (bgRouteForward) {
            bgRouteTraveledM += stepM
            if (bgRouteTraveledM >= totalM) {
                if (bgRouteLoopOnce) {
                    bgRouteTraveledM = totalM
                    bgRouteForward = false
                } else {
                    bgRouteTraveledM = totalM
                    val lastPt = pts.last()
                    val prevPt = pts[pts.size - 2]
                    currentLat = lastPt.first
                    currentLng = lastPt.second
                    currentBearing = calculateBearing(prevPt.first, prevPt.second, lastPt.first, lastPt.second)
                    isTripSimulationActive = false
                    persistAutonomousPosition(currentLat, currentLng, false)
                    return
                }
            }
        } else {
            bgRouteTraveledM -= stepM
            if (bgRouteTraveledM <= 0.0) {
                bgRouteTraveledM = 0.0
                bgRouteForward = true
                val firstPt = pts.first()
                val secondPt = pts[1]
                currentLat = firstPt.first
                currentLng = firstPt.second
                currentBearing = calculateBearing(secondPt.first, secondPt.second, firstPt.first, firstPt.second)
                isTripSimulationActive = false
                persistAutonomousPosition(currentLat, currentLng, false)
                return
            }
        }

        var segIdx = 0
        while (segIdx < cum.size - 2 && cum[segIdx + 1] < bgRouteTraveledM) segIdx++
        val segStart = cum[segIdx]
        val segEnd = cum[segIdx + 1]
        val segLen = (segEnd - segStart).coerceAtLeast(0.001)
        val frac = ((bgRouteTraveledM - segStart) / segLen).coerceIn(0.0, 1.0)
        val p1 = pts[segIdx]
        val p2 = pts[segIdx + 1]
        currentLat = p1.first + (p2.first - p1.first) * frac
        currentLng = p1.second + (p2.second - p1.second) * frac
        currentBearing = if (bgRouteForward) {
            calculateBearing(p1.first, p1.second, p2.first, p2.second)
        } else {
            calculateBearing(p2.first, p2.second, p1.first, p1.second)
        }
    }

    private fun persistAutonomousPosition(lat: Double, lng: Double, simActive: Boolean) {
        try {
            val ctx = OrderInterceptor.appContext ?: OrderInterceptor.currentActivity ?: return
            ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE).edit()
                .putString("fake_lat", lat.toString())
                .putString("fake_lng", lng.toString())
                .putBoolean("route_sim_active", simActive)
                .apply()
            val ex = Bundle().apply {
                putString("fake_lat", lat.toString())
                putString("fake_lng", lng.toString())
                putBoolean("route_sim_active", simActive)
            }
            ctx.contentResolver.call(Uri.parse("content://dev.jing.sanedhook.XposedService"), "updateSettingsFromFloating", null, ex)
        } catch (_: Throwable) {}
    }

    fun isSpoofingActive(): Boolean = isMasterRunning && isFakeLocationEnabled && OrderInterceptor.isDeliverOrderFeatureAllowed()
    fun ensureZoneLoadedFromPrefs() {
        if (currentLat != 0.0 && currentLng != 0.0 && !currentLat.isNaN() && !currentLng.isNaN()) return
        try {
            val ctx = OrderInterceptor.appContext ?: OrderInterceptor.currentActivity
            if (ctx != null) {
                val sp = ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                val sLat = sp.getString("fake_lat", null)?.toDoubleOrNull()
                    ?: sp.getString("point1_lat", null)?.toDoubleOrNull() ?: 0.0
                val sLng = sp.getString("fake_lng", null)?.toDoubleOrNull()
                    ?: sp.getString("point1_lng", null)?.toDoubleOrNull() ?: 0.0
                if (!sLat.isNaN() && !sLng.isNaN() && sLat != 0.0 && sLng != 0.0) {
                    currentLat = sLat
                    currentLng = sLng
                    return
                }
            }
            val cfgF = java.io.File("/data/local/tmp/saned_config.json")
            if (cfgF.exists() && cfgF.canRead()) {
                val j = org.json.JSONObject(cfgF.readText())
                val fLat = j.optDouble("fake_lat", j.optDouble("point1_lat", 0.0))
                val fLng = j.optDouble("fake_lng", j.optDouble("point1_lng", 0.0))
                if (!fLat.isNaN() && !fLng.isNaN() && fLat != 0.0 && fLng != 0.0) {
                    currentLat = fLat
                    currentLng = fLng
                }
            }
        } catch (_: Throwable) {}
    }

    fun getEffectiveDriverLat(): Double {
        if (isSpoofingActive()) {
            ensureZoneLoadedFromPrefs()
            if (currentLat != 0.0 && !currentLat.isNaN()) return currentLat
        }
        if (lastRealLat != 0.0 && !lastRealLat.isNaN()) return lastRealLat
        ensureZoneLoadedFromPrefs()
        return currentLat
    }

    fun getEffectiveDriverLng(): Double {
        if (isSpoofingActive()) {
            ensureZoneLoadedFromPrefs()
            if (currentLng != 0.0 && !currentLng.isNaN()) return currentLng
        }
        if (lastRealLng != 0.0 && !lastRealLng.isNaN()) return lastRealLng
        ensureZoneLoadedFromPrefs()
        return currentLng
    }

    fun computeZoneRestaurantDistanceKm(pickupLat: Double, pickupLng: Double): Double {
        if (pickupLat == 0.0 || pickupLng == 0.0 || pickupLat.isNaN() || pickupLng.isNaN()) return 0.0
        if (isSpoofingActive()) {
            ensureZoneLoadedFromPrefs()
            val zLat = currentLat
            val zLng = currentLng
            if (zLat != 0.0 && zLng != 0.0 && !zLat.isNaN() && !zLng.isNaN()) {
                return calculateDistance(zLat, zLng, pickupLat, pickupLng)
            }
        }
        val rLat = lastRealLat
        val rLng = lastRealLng
        if (rLat != 0.0 && rLng != 0.0 && !rLat.isNaN() && !rLng.isNaN()) {
            return calculateDistance(rLat, rLng, pickupLat, pickupLng)
        }
        ensureZoneLoadedFromPrefs()
        val fLat = currentLat
        val fLng = currentLng
        if (fLat != 0.0 && fLng != 0.0 && !fLat.isNaN() && !fLng.isNaN()) {
            return calculateDistance(fLat, fLng, pickupLat, pickupLng)
        }
        return 0.0
    }

    private var remotePrefs: SharedPreferences? = null
    private val reentrancyDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }
    @Volatile private var isSeeded = false
    private val isActivePusherRunning = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    // Cached reflection fields & methods (resolved ONCE to eliminate reflection overhead & GC pauses on the UI thread)
    private val cachedMockField1: Field? by lazy {
        try { Location::class.java.getDeclaredField("mIsFromMockProvider").apply { isAccessible = true } } catch (_: Throwable) { null }
    }
    private val cachedMockField2: Field? by lazy {
        try { Location::class.java.getDeclaredField("mMock").apply { isAccessible = true } } catch (_: Throwable) { null }
    }
    private val cachedFieldsMaskField: Field? by lazy {
        try { Location::class.java.getDeclaredField("mFieldsMask").apply { isAccessible = true } } catch (_: Throwable) { null }
    }
    private val gmsListenerMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val gmsCallbackMethodCache = ConcurrentHashMap<Class<*>, Method>()

    // Captured Android LocationListeners & Google Play Services FusedLocation callbacks inside net.jahez.fleets
    private val capturedLocationListeners = CopyOnWriteArraySet<LocationListener>()
    private val capturedGmsLocationCallbacks = CopyOnWriteArraySet<Any>()
    private val capturedGmsLocationListeners = CopyOnWriteArraySet<Any>()
    @Volatile private var gmsLocationResultCreateMethod: Method? = null

    fun initRemotePrefs(prefs: SharedPreferences) {
        remotePrefs = prefs
        syncFromPrefs()
        try {
            prefs.registerOnSharedPreferenceChangeListener { _, _ ->
                syncFromPrefs()
            }
        } catch (_: Throwable) {}
    }

    fun isRouteSteppingRecently(): Boolean {
        val nowRt = SystemClock.elapsedRealtime()
        return isTripSimulationActive && (
            (lastBgStepRealtimeMs > 0L && (nowRt - lastBgStepRealtimeMs) < 15_000L) ||
            (lastExternalStepRealtime > 0L && (nowRt - lastExternalStepRealtime) < 15_000L)
        )
    }

    fun applySyncedPositionIfAllowed(lat: Double, lng: Double) {
        if (lat.isNaN() || lng.isNaN() || lat == 0.0 || lng == 0.0) return
        val nowRt = SystemClock.elapsedRealtime()
        if (isFakeLocationEnabled && currentLat != 0.0 && currentLng != 0.0) {
            if (isRouteSteppingRecently()) return
            if (lastExternalStepRealtime > 0L && (nowRt - lastExternalStepRealtime) < 120_000L) return
            if (lastBgStepRealtimeMs > 0L && (nowRt - lastBgStepRealtimeMs) < 120_000L) return
        }
        if (isTripSimulationActive && isFakeLocationEnabled && currentLat != 0.0 && currentLng != 0.0) {
            if (isRouteSteppingRecently()) {
                return
            }
            val pts = bgRouteWaypoints
            val cum = bgRouteCumMeters
            if (pts.size >= 2 && cum.size == pts.size && bgRouteForward) {
                var chkIdx = 0
                var chkDist = Double.MAX_VALUE
                for (i in pts.indices) {
                    val d = calculateDistance(lat, lng, pts[i].first, pts[i].second)
                    if (d < chkDist) {
                        chkDist = d
                        chkIdx = i
                    }
                }
                if (cum[chkIdx] + 30.0 < bgRouteTraveledM) return
            }
        }
        if (currentLat != 0.0 && currentLng != 0.0 && (lat != currentLat || lng != currentLng)) {
            val computedBrg = calculateBearing(currentLat, currentLng, lat, lng)
            if (computedBrg > 0f) currentBearing = computedBrg
        }
        currentLat = lat
        currentLng = lng
    }

    private fun syncFromPrefs() {
        remotePrefs?.let { p ->
            val pMod = p.getLong("last_settings_mod_ms", 0L)
            if (OrderInterceptor.lastLocalOverlayModMs > 0L && pMod < OrderInterceptor.lastLocalOverlayModMs) {
                return
            }
            isMasterRunning = p.getBoolean("master_running", p.getBoolean("enabled", isMasterRunning))
            isFakeLocationEnabled = p.getBoolean("fake_location_enabled", isFakeLocationEnabled)
            isFixLocationUnknownEnabled = p.getBoolean("fix_location_unknown", p.getBoolean("high_accuracy_location", isFixLocationUnknownEnabled))
            if (!(isTripSimulationActive && lastBgStepRealtimeMs > 0L && (SystemClock.elapsedRealtime() - lastBgStepRealtimeMs) < 15_000L)) isTripSimulationActive = p.getBoolean("route_sim_active", isTripSimulationActive)
            simulatedSpeedKmh = p.getFloat("route_sim_speed_kmh", simulatedSpeedKmh).coerceIn(1.0f, 220.0f)
            currentBearing = p.getFloat("route_sim_bearing", currentBearing)
            val lat = p.getString("fake_lat", null)?.toDoubleOrNull()
            val lng = p.getString("fake_lng", null)?.toDoubleOrNull()
            if (lat != null && lng != null) applySyncedPositionIfAllowed(lat, lng)
        }
    }

    fun applySettingsBundle(b: Bundle) {
        val bMod = b.getLong("last_settings_mod_ms", 0L)
        if (OrderInterceptor.lastLocalOverlayModMs > 0L && bMod < OrderInterceptor.lastLocalOverlayModMs) {
            return
        }
        isMasterRunning = b.getBoolean("master_running", b.getBoolean("enabled", isMasterRunning))
        isFakeLocationEnabled = b.getBoolean("fake_location_enabled", isFakeLocationEnabled)
        isFixLocationUnknownEnabled = b.getBoolean("fix_location_unknown", isFixLocationUnknownEnabled)
        if (!(isTripSimulationActive && lastBgStepRealtimeMs > 0L && (SystemClock.elapsedRealtime() - lastBgStepRealtimeMs) < 15_000L)) isTripSimulationActive = b.getBoolean("route_sim_active", isTripSimulationActive)
        val spd = b.getFloat("route_sim_speed_kmh", simulatedSpeedKmh)
        if (!spd.isNaN() && spd > 0f) simulatedSpeedKmh = spd.coerceIn(1.0f, 220.0f)
        val brg = b.getFloat("route_sim_bearing", currentBearing)
        if (!brg.isNaN()) currentBearing = brg
        val lat = b.getString("fake_lat", null)?.toDoubleOrNull()
        val lng = b.getString("fake_lng", null)?.toDoubleOrNull()
        if (lat != null && lng != null) applySyncedPositionIfAllowed(lat, lng)
    }

    fun syncLocationSettings() {
        syncFromPrefs()
        try {
            val ctx = DiagnosticLogger.resolveAnyContext()
            if (ctx != null) {
                val b = ctx.contentResolver.call(Uri.parse("content://dev.jing.sanedhook.XposedService"), "getSettings", null, null)
                if (b != null && !b.isEmpty) {
                    applySettingsBundle(b)
                }
            }
        } catch (_: Throwable) {}
        try {
            val f = File("/data/local/tmp/saned_config.json")
            if (f.exists()) {
                val json = JSONObject(f.readText())
                isMasterRunning = json.optBoolean("master_running", json.optBoolean("enabled", isMasterRunning))
                if (isRouteSteppingRecently() || OrderInterceptor.lastLocalOverlayModMs > 0L) return
                isFakeLocationEnabled = json.optBoolean("fake_location_enabled", isFakeLocationEnabled)
                isFixLocationUnknownEnabled = json.optBoolean("fix_location_unknown", isFixLocationUnknownEnabled)
                if (!isRouteSteppingRecently()) isTripSimulationActive = json.optBoolean("route_sim_active", isTripSimulationActive)
                val spd = json.optDouble("route_sim_speed_kmh", simulatedSpeedKmh.toDouble())
                if (!spd.isNaN() && spd > 0.0) simulatedSpeedKmh = spd.toFloat().coerceIn(1.0f, 220.0f)
                val brg = json.optDouble("route_sim_bearing", currentBearing.toDouble())
                if (!brg.isNaN()) currentBearing = brg.toFloat()
                val lat = json.optDouble("fake_lat", currentLat)
                val lng = json.optDouble("fake_lng", currentLng)
                applySyncedPositionIfAllowed(lat, lng)
            }
        } catch (_: Throwable) {}
    }

    fun updateLiveRouteState(lat: Double, lng: Double, speedKmh: Float, bearing: Float, simActive: Boolean) {
        val wasSimActive = isTripSimulationActive
        val nextSimActive = simActive && isFakeLocationEnabled
        var allowPosUpdate = true
        if (wasSimActive && nextSimActive && bgRouteWaypoints.size >= 2 && bgRouteCumMeters.size == bgRouteWaypoints.size && lat != 0.0 && lng != 0.0) {
            var chkIdx = 0
            var chkDist = Double.MAX_VALUE
            val ptsChk = bgRouteWaypoints
            for (i in ptsChk.indices) {
                val d = calculateDistance(lat, lng, ptsChk[i].first, ptsChk[i].second)
                if (d < chkDist) {
                    chkDist = d
                    chkIdx = i
                }
            }
            val incomingM = bgRouteCumMeters[chkIdx]
            bgRouteTraveledM = incomingM
        }
        if (allowPosUpdate && !lat.isNaN() && lat != 0.0 && !lng.isNaN() && lng != 0.0) {
            if (currentLat != 0.0 && currentLng != 0.0 && bearing == 0.0f && (lat != currentLat || lng != currentLng)) {
                currentBearing = calculateBearing(currentLat, currentLng, lat, lng)
            } else if (!bearing.isNaN() && bearing >= 0.0f) {
                currentBearing = bearing
            }
            currentLat = lat
            currentLng = lng
        }
        if (!speedKmh.isNaN() && speedKmh > 0.0f) {
            simulatedSpeedKmh = speedKmh.coerceIn(1.0f, 220.0f)
            if (simulatedSpeedKmh > bgRouteMaxSpdKmh || simulatedSpeedKmh < bgRouteMinSpdKmh) {
                bgRouteVarSpeed = false
            }
        }
        if (allowPosUpdate) {
            lastExternalStepRealtime = SystemClock.elapsedRealtime()
        }
        isTripSimulationActive = nextSimActive
        if (!nextSimActive) {
            lastBgStepRealtimeMs = 0L
        }
        if (isFakeLocationEnabled) {
            // Sync bgRouteTraveledM approximately to external progress so handover on minimize is seamless
            val pts = bgRouteWaypoints
            val cum = bgRouteCumMeters
            if (allowPosUpdate && pts.size >= 2 && cum.size == pts.size && lat != 0.0 && lng != 0.0) {
                var bestIdx = 0
                var bestDist = Double.MAX_VALUE
                for (i in pts.indices) {
                    val d = calculateDistance(lat, lng, pts[i].first, pts[i].second)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = i
                    }
                }
                bgRouteTraveledM = cum[bestIdx]
            }
            pushSpoofedLocationToAllCallbacks()
        } else {
            pushRealLocationToAllCallbacksOnce()
        }
    }

    private fun getEffectiveSpeedMps(): Float {
        if (!isTripSimulationActive) return 0.0f
        val baseMps = (simulatedSpeedKmh / 3.6f).coerceAtLeast(0.5f)
        return try {
            val jitter = ThreadLocalRandom.current().nextDouble(0.97, 1.03).toFloat()
            baseMps * jitter
        } catch (_: Throwable) {
            baseMps
        }
    }

    private fun getRealisticAccuracy(): Float {
        return try {
            ThreadLocalRandom.current().nextDouble(3.4, 5.6).toFloat()
        } catch (_: Throwable) {
            4.2f
        }
    }

    private fun getMicroJitteredLat(): Double {
        if (currentLat == 0.0) return 0.0
        return try {
            if (isTripSimulationActive) currentLat
            else currentLat + ThreadLocalRandom.current().nextDouble(-0.0000025, 0.0000025)
        } catch (_: Throwable) {
            currentLat
        }
    }

    private fun getMicroJitteredLng(): Double {
        if (currentLng == 0.0) return 0.0
        return try {
            if (isTripSimulationActive) currentLng
            else currentLng + ThreadLocalRandom.current().nextDouble(-0.0000025, 0.0000025)
        } catch (_: Throwable) {
            currentLng
        }
    }

    fun buildSpoofedLocation(provider: String = "gps", template: Location? = null): Location {
        val loc = if (template != null) Location(template) else Location(provider)
        val depth = reentrancyDepth.get() ?: 0
        reentrancyDepth.set(depth + 1)
        try {
            loc.provider = provider
            loc.latitude = getMicroJitteredLat()
            loc.longitude = getMicroJitteredLng()
            loc.altitude = 612.0
            loc.accuracy = getRealisticAccuracy()
            loc.time = System.currentTimeMillis()
            loc.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                loc.verticalAccuracyMeters = 3.5f
                loc.speedAccuracyMetersPerSecond = 0.4f
                loc.bearingAccuracyDegrees = 5.0f
            }
            if (isTripSimulationActive) {
                loc.speed = getEffectiveSpeedMps()
                loc.bearing = currentBearing
            } else {
                loc.speed = 0.0f
                loc.bearing = currentBearing
            }
            stripMockFlagOnLocation(loc)
        } catch (_: Throwable) {
        } finally {
            reentrancyDepth.set(depth)
        }
        return loc
    }

    private fun stripMockFlagOnLocation(loc: Location) {
        try {
            cachedMockField1?.setBoolean(loc, false)
            cachedMockField2?.setBoolean(loc, false)
            cachedFieldsMaskField?.let { fFields ->
                val mask = fFields.getInt(loc)
                fFields.setInt(loc, mask and 0xFFFFFFEF.toInt())
            }
        } catch (_: Throwable) {}
    }

    private fun recordRealLocation(loc: Location?) {
        if (loc == null) return
        val depth = reentrancyDepth.get() ?: 0
        reentrancyDepth.set(depth + 1)
        try {
            val lat = loc.latitude
            val lng = loc.longitude
            if (lat != 0.0 && lng != 0.0) {
                val wasZero = (lastRealLat == 0.0 && lastRealLng == 0.0)
                lastRealLat = lat
                lastRealLng = lng
                if (wasZero) {
                    DiagnosticLogger.logStep("LocationEngine", "Recorded initial real GPS location: ($lat, $lng) provider=${loc.provider}")
                }
            }
        } catch (_: Throwable) {
        } finally {
            reentrancyDepth.set(depth)
        }
    }

    fun startActiveLocationPusher() {
        if (!isActivePusherRunning.compareAndSet(false, true)) return
        val tickRunnable = object : Runnable {
            override fun run() {
                try {
                    if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                        stepAutonomousRouteIfAppMinimized()
                        pushSpoofedLocationToAllCallbacks()
                    }
                } catch (_: Throwable) {}
                val intervalMs = if (isTripSimulationActive) 500L else 2500L
                mainHandler.postDelayed(this, intervalMs)
            }
        }
        mainHandler.post(tickRunnable)
    }

    fun pushRealLocationToAllCallbacksOnce() {
        if (lastRealLat == 0.0 || lastRealLng == 0.0) return
        if (capturedLocationListeners.isEmpty() && capturedGmsLocationListeners.isEmpty() && capturedGmsLocationCallbacks.isEmpty()) return
        mainHandler.post {
            val depth = reentrancyDepth.get() ?: 0
            reentrancyDepth.set(depth + 1)
            try {
                val realGps = Location("gps").apply {
                    latitude = lastRealLat
                    longitude = lastRealLng
                    accuracy = 6.5f
                    speed = 0.0f
                    bearing = 0.0f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                val realFused = Location("fused").apply {
                    latitude = lastRealLat
                    longitude = lastRealLng
                    accuracy = 6.5f
                    speed = 0.0f
                    bearing = 0.0f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                for (listener in capturedLocationListeners) {
                    try { listener.onLocationChanged(realGps) } catch (_: Throwable) {}
                }
                for (gmsListener in capturedGmsLocationListeners) {
                    try {
                        val cls = gmsListener.javaClass
                        val m = gmsListenerMethodCache[cls] ?: cls.getMethod("onLocationChanged", Location::class.java).also { gmsListenerMethodCache[cls] = it }
                        m.invoke(gmsListener, realFused)
                    } catch (_: Throwable) {}
                }
                if (capturedGmsLocationCallbacks.isNotEmpty()) {
                    for (cb in capturedGmsLocationCallbacks) {
                        try {
                            val createMethod = gmsLocationResultCreateMethod ?: run {
                                val lrCls = Class.forName("com.google.android.gms.location.LocationResult", false, cb.javaClass.classLoader)
                                lrCls.getMethod("create", List::class.java).also { gmsLocationResultCreateMethod = it }
                            }
                            val locResult = createMethod.invoke(null, listOf(realFused))
                            if (locResult != null) {
                                val cbCls = cb.javaClass
                                val mOnRes = gmsCallbackMethodCache[cbCls] ?: cbCls.getMethod("onLocationResult", locResult.javaClass).also { gmsCallbackMethodCache[cbCls] = it }
                                mOnRes.invoke(cb, locResult)
                            }
                        } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {
            } finally {
                reentrancyDepth.set(depth)
            }
        }
    }

    fun pushSpoofedLocationToAllCallbacks() {
        if (!isSpoofingActive() || currentLat == 0.0 || currentLng == 0.0) return
        if (capturedLocationListeners.isEmpty() && capturedGmsLocationListeners.isEmpty() && capturedGmsLocationCallbacks.isEmpty()) return
        mainHandler.post {
            try {
                val gpsLoc = buildSpoofedLocation("gps")
                val fusedLoc = buildSpoofedLocation("fused")

                // 1. Push to all captured Android LocationListeners
                for (listener in capturedLocationListeners) {
                    try {
                        listener.onLocationChanged(gpsLoc)
                    } catch (_: Throwable) {}
                }

                // 2. Push to all captured Google Play Services FusedLocation Listeners (using cached Method)
                for (gmsListener in capturedGmsLocationListeners) {
                    try {
                        val cls = gmsListener.javaClass
                        val m = gmsListenerMethodCache[cls] ?: cls.getMethod("onLocationChanged", Location::class.java).also {
                            gmsListenerMethodCache[cls] = it
                        }
                        m.invoke(gmsListener, fusedLoc)
                    } catch (_: Throwable) {}
                }

                // 3. Push to all captured Google Play Services FusedLocation LocationCallbacks (using cached Method)
                if (capturedGmsLocationCallbacks.isNotEmpty()) {
                    for (cb in capturedGmsLocationCallbacks) {
                        try {
                            val createMethod = gmsLocationResultCreateMethod ?: run {
                                val lrCls = Class.forName("com.google.android.gms.location.LocationResult", false, cb.javaClass.classLoader)
                                lrCls.getMethod("create", List::class.java).also { gmsLocationResultCreateMethod = it }
                            }
                            val locResult = createMethod.invoke(null, listOf(fusedLoc))
                            if (locResult != null) {
                                val cbCls = cb.javaClass
                                val mOnRes = gmsCallbackMethodCache[cbCls] ?: cbCls.getMethod("onLocationResult", locResult.javaClass).also {
                                    gmsCallbackMethodCache[cbCls] = it
                                }
                                mOnRes.invoke(cb, locResult)
                            }
                        } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    fun seedLocationManager(context: Context) {
        startActiveLocationPusher()
        if (isSeeded) return
        isSeeded = true
        Handler(Looper.getMainLooper()).post {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@post
                val providers = listOf("fused", "gps", "network")
                val enabledProviders = providers.filter {
                    try { lm.isProviderEnabled(it) } catch (_: Throwable) { false }
                }

                val depth = reentrancyDepth.get() ?: 0
                reentrancyDepth.set(depth + 1)
                try {
                    var bestLoc: Location? = null
                    for (prov in providers) {
                        val l = try { lm.getLastKnownLocation(prov) } catch (_: Throwable) { null }
                        if (l != null && (bestLoc == null || l.time > bestLoc.time)) {
                            bestLoc = l
                        }
                    }
                    if (bestLoc != null) {
                        recordRealLocation(bestLoc)
                    }
                } finally {
                    reentrancyDepth.set(depth)
                }

                val passiveListener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        if (!isFakeLocationEnabled) recordRealLocation(location)
                    }
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                try {
                    lm.requestLocationUpdates("passive", 2000L, 0f, passiveListener, Looper.getMainLooper())
                } catch (_: Throwable) {}

                if (isMasterRunning && isFixLocationUnknownEnabled && enabledProviders.isNotEmpty()) {
                    val activeListener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (!isFakeLocationEnabled) recordRealLocation(location)
                        }
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    for (prov in enabledProviders) {
                        try {
                            lm.requestLocationUpdates(prov, 3000L, 0f, activeListener, Looper.getMainLooper())
                        } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    fun calculateDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    fun calculateBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        val brg = (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        return if (brg.isNaN()) 0.0f else brg.toFloat()
    }

    fun hook(module: XposedModule, classLoader: ClassLoader) {
        startActiveLocationPusher()

        // 1. Anti-Mock Detection Cloaking: Location.isFromMockProvider() & Location.isMock() -> ALWAYS false
        for (mockMethodName in listOf("isFromMockProvider", "isMock")) {
            try {
                val mMock = Location::class.java.getDeclaredMethod(mockMethodName)
                module.hook(mMock).intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        return false
                    }
                })
            } catch (_: Throwable) {}
        }

        // 2. Hook Location.getLatitude() & getLongitude()
        try {
            val mLat = Location::class.java.getDeclaredMethod("getLatitude")
            module.hook(mLat).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if ((reentrancyDepth.get() ?: 0) > 0) return chain.proceed()
                    if (isSpoofingActive() && currentLat != 0.0) {
                        return getMicroJitteredLat()
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        try {
            val mLng = Location::class.java.getDeclaredMethod("getLongitude")
            module.hook(mLng).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if ((reentrancyDepth.get() ?: 0) > 0) return chain.proceed()
                    if (isSpoofingActive() && currentLng != 0.0) {
                        return getMicroJitteredLng()
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        // 3. Hook Location.getSpeed(), hasSpeed(), getBearing(), hasBearing(), getAccuracy()
        try {
            val mSpeed = Location::class.java.getDeclaredMethod("getSpeed")
            module.hook(mSpeed).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if ((reentrancyDepth.get() ?: 0) > 0) return chain.proceed()
                    if (isSpoofingActive()) {
                        return getEffectiveSpeedMps()
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        try {
            val mHasSpeed = Location::class.java.getDeclaredMethod("hasSpeed")
            module.hook(mHasSpeed).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isSpoofingActive()) return true
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        try {
            val mBearing = Location::class.java.getDeclaredMethod("getBearing")
            module.hook(mBearing).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if ((reentrancyDepth.get() ?: 0) > 0) return chain.proceed()
                    if (isSpoofingActive()) return currentBearing
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        try {
            val mHasBearing = Location::class.java.getDeclaredMethod("hasBearing")
            module.hook(mHasBearing).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isSpoofingActive()) return true
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        try {
            val mAcc = Location::class.java.getDeclaredMethod("getAccuracy")
            module.hook(mAcc).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if ((reentrancyDepth.get() ?: 0) > 0) return chain.proceed()
                    if (isSpoofingActive()) return getRealisticAccuracy()
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}

        // 4. Hook LocationManager.getLastKnownLocation & requestLocationUpdates
        try {
            val mLastLoc = LocationManager::class.java.getDeclaredMethod("getLastKnownLocation", String::class.java)
            module.hook(mLastLoc).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val orig = chain.proceed() as? Location
                    if ((reentrancyDepth.get() ?: 0) > 0) return orig
                    if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                        val prov = (chain.args.getOrNull(0) as? String) ?: "gps"
                        return buildSpoofedLocation(prov, orig)
                    }
                    if (orig != null) recordRealLocation(orig)
                    return orig
                }
            })
        } catch (_: Throwable) {}

        try {
            for (m in LocationManager::class.java.declaredMethods) {
                if (m.name == "requestLocationUpdates") {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            for (arg in chain.args) {
                                if (arg is LocationListener) {
                                    capturedLocationListeners.add(arg)
                                    if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                                        mainHandler.post {
                                            try { arg.onLocationChanged(buildSpoofedLocation("gps")) } catch (_: Throwable) {}
                                        }
                                    }
                                }
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}

        // 5. Hook Google Play Services FusedLocationProviderClient & LocationResult
        try {
            val lrCls = Class.forName("com.google.android.gms.location.LocationResult", false, classLoader)
            for (m in lrCls.declaredMethods) {
                if (m.name == "getLastLocation" && m.parameterCount == 0) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            val orig = chain.proceed() as? Location
                            if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                                return buildSpoofedLocation("fused", orig)
                            }
                            if (orig != null) recordRealLocation(orig)
                            return orig
                        }
                    })
                } else if (m.name == "getLocations" && m.parameterCount == 0) {
                    module.hook(m).intercept(object : XposedInterface.Hooker {
                        override fun intercept(chain: XposedInterface.Chain): Any? {
                            if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                                return listOf(buildSpoofedLocation("fused"))
                            }
                            return chain.proceed()
                        }
                    })
                }
            }
        } catch (_: Throwable) {}

        for (fusedClsName in listOf(
            "com.google.android.gms.location.FusedLocationProviderClient",
            "com.google.android.gms.internal.location.zzbp",
            "com.google.android.gms.internal.location.zzau"
        )) {
            try {
                val fCls = Class.forName(fusedClsName, false, classLoader)
                for (m in fCls.declaredMethods) {
                    if (m.name == "requestLocationUpdates") {
                        module.hook(m).intercept(object : XposedInterface.Hooker {
                            override fun intercept(chain: XposedInterface.Chain): Any? {
                                for (arg in chain.args) {
                                    if (arg == null) continue
                                    val clsName = arg.javaClass.name
                                    val superName = arg.javaClass.superclass?.name ?: ""
                                    if (superName.contains("LocationCallback") || clsName.contains("LocationCallback")) {
                                        capturedGmsLocationCallbacks.add(arg)
                                    } else if (arg.javaClass.interfaces.any { it.name.contains("LocationListener") }) {
                                        capturedGmsLocationListeners.add(arg)
                                    }
                                }
                                val res = chain.proceed()
                                if (isSpoofingActive() && currentLat != 0.0 && currentLng != 0.0) {
                                    pushSpoofedLocationToAllCallbacks()
                                }
                                return res
                            }
                        })
                    }
                }
            } catch (_: Throwable) {}
        }
    }
}
