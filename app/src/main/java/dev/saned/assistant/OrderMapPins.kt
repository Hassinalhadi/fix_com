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

internal fun OrderInterceptor.createCustomerPinBitmap(): android.graphics.Bitmap {
    val size = 112
    val bmp = android.graphics.Bitmap.createBitmap(size, size + 20, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    // Outer dark green teardrop/circle
    p.color = android.graphics.Color.parseColor("#0F5132")
    c.drawCircle(size / 2f, size / 2f, 42f, p)
    val path = android.graphics.Path().apply {
        moveTo(size / 2f - 22f, size / 2f + 30f)
        lineTo(size / 2f + 22f, size / 2f + 30f)
        lineTo(size / 2f, size.toFloat() + 14f)
        close()
    }
    c.drawPath(path, p)
    // Inner white circle
    p.color = android.graphics.Color.WHITE
    c.drawCircle(size / 2f, size / 2f, 28f, p)
    // Orange house icon
    p.color = android.graphics.Color.parseColor("#EA580C")
    p.style = android.graphics.Paint.Style.STROKE
    p.strokeWidth = 5f
    val roof = android.graphics.Path().apply {
        moveTo(size / 2f - 16f, size / 2f - 1f)
        lineTo(size / 2f, size / 2f - 15f)
        lineTo(size / 2f + 16f, size / 2f - 1f)
    }
    c.drawPath(roof, p)
    c.drawRect(size / 2f - 11f, size / 2f - 1f, size / 2f + 11f, size / 2f + 14f, p)
    return bmp
}

internal fun OrderInterceptor.findMapClassInLoader(cl: ClassLoader, name: String): Class<*>? {
    return try { Class.forName(name, false, cl) } catch (_: Throwable) { null }
}

internal fun OrderInterceptor.scanDexForMapClasses(cl: ClassLoader): List<String> {
    val found = ArrayList<String>()
    try {
        var cur: ClassLoader? = cl
        while (cur != null) {
            if (cur is dalvik.system.BaseDexClassLoader) {
                val fPathList = dalvik.system.BaseDexClassLoader::class.java.getDeclaredField("pathList")
                fPathList.isAccessible = true
                val pathList = fPathList.get(cur)
                val fDexElems = pathList.javaClass.getDeclaredField("dexElements")
                fDexElems.isAccessible = true
                val elems = fDexElems.get(pathList) as? Array<*> ?: emptyArray<Any?>()
                for (elem in elems) {
                    if (elem == null) continue
                    val fDexFile = elem.javaClass.getDeclaredField("dexFile")
                    fDexFile.isAccessible = true
                    @Suppress("DEPRECATION")
                    val df = fDexFile.get(elem) as? dalvik.system.DexFile ?: continue
                    @Suppress("DEPRECATION")
                    val entries = df.entries()
                    while (entries.hasMoreElements()) {
                        val cn = entries.nextElement()
                        if (cn.contains("GoogleMap") || cn.contains("MarkerOptions") ||
                            cn.contains("MapboxMap") || cn.contains("HuaweiMap") ||
                            cn.contains("IGoogleMapDelegate")) {
                            found.add(cn)
                        }
                    }
                }
            }
            cur = cur.parent
        }
    } catch (t: Throwable) {
        DiagnosticLogger.logWarn("MapCustomerPin", "Dex scan error: ${t.message}")
    }
    return found
}

internal fun OrderInterceptor.hookCustomerMapMarkers(module: XposedModule, classLoader: ClassLoader) {
    if (mapPinHookInstalled) return
    val gmCls = findMapClassInLoader(classLoader, "com.google.android.gms.maps.GoogleMap")
    val moCls = findMapClassInLoader(classLoader, "com.google.android.gms.maps.model.MarkerOptions")
    val latLngCls = findMapClassInLoader(classLoader, "com.google.android.gms.maps.model.LatLng")
    val bdfCls = findMapClassInLoader(classLoader, "com.google.android.gms.maps.model.BitmapDescriptorFactory")
    if (gmCls == null) {
        val ic5Cls = findMapClassInLoader(classLoader, "ic5")
        if (ic5Cls != null) {
            val cand = findAddMarkerMethod(ic5Cls)
            if (cand != null) {
                mapPinHookedViewClasses.add("ic5")
                hookDiscoveredAddMarkerOnce(cand.first, cand.second, cand.third)
                mapPinHookInstalled = true
                DiagnosticLogger.logWarn("MapCustomerPin", "Direct startup hook installed on ic5.${cand.first.name}(${cand.second.simpleName})")
                return
            }
        }
    }
    if (gmCls == null || moCls == null || latLngCls == null || bdfCls == null) {
        Thread {
            try {
                Thread.sleep(2500L)
                val appCl = appContext?.classLoader ?: currentActivity?.classLoader ?: classLoader
                val gm2 = findMapClassInLoader(appCl, "com.google.android.gms.maps.GoogleMap")
                if (gm2 != null && !mapPinHookInstalled) {
                    hookCustomerMapMarkers(module, appCl)
                    return@Thread
                }
                val candidates = scanDexForMapClasses(appCl)
                DiagnosticLogger.logStep("MapCustomerPin", "Map class scan (${candidates.size}): ${candidates.take(15).joinToString(", ")}")
                // Also check if GoogleMap was R8-renamed while MarkerOptions stayed
                val mo2 = findMapClassInLoader(appCl, "com.google.android.gms.maps.model.MarkerOptions")
                if (mo2 != null) {
                    DiagnosticLogger.logStep("MapCustomerPin", "MarkerOptions exists in appCl! Searching for addMarker(MarkerOptions)...")
                }
            } catch (_: Throwable) {}
        }.apply { isDaemon = true; start() }
        throw ClassNotFoundException("GoogleMap deferred to async scan (gm=${gmCls != null}, mo=${moCls != null})")
    }
    mapPinHookInstalled = true
    val mAddMarker = gmCls.declaredMethods.firstOrNull { it.parameterTypes.size == 1 && it.parameterTypes[0] == moCls } ?: gmCls.getMethod("addMarker", moCls)
    module.hook(mAddMarker).intercept(object : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val res = chain.proceed()
            if (isAddingCustomerMarker.get() == true) return res
            try {
                val gMap = chain.thisObject ?: return res
                val mo = chain.args.getOrNull(0) ?: return res
                val pos = moCls.getMethod("getPosition").invoke(mo) ?: return res
                val mLat = latLngCls.getField("latitude").getDouble(pos)
                val mLng = latLngCls.getField("longitude").getDouble(pos)
                val cachedList = synchronized(syncedOrdersCache) { syncedOrdersCache.values.toList() }
                val match = cachedList.firstOrNull { j ->
                    val pLat = j.optDouble("pickupLat", 0.0)
                    val pLng = j.optDouble("pickupLng", 0.0)
                    val dLat = j.optDouble("destLat", 0.0)
                    val dLng = j.optDouble("destLng", 0.0)
                    pLat != 0.0 && pLng != 0.0 && dLat != 0.0 && dLng != 0.0 &&
                        LocationEngine.calculateDistance(mLat, mLng, pLat, pLng) <= 0.35
                } ?: return res
                val matchId = match.optString("id", "").ifEmpty { match.optString("reference", "") }
                val dLat = match.optDouble("destLat", 0.0)
                val dLng = match.optDouble("destLng", 0.0)
                val cName = match.optString("customerName", "")
                val addedSet = mapAddedCustomerPins.getOrPut(gMap) { java.util.Collections.synchronizedSet(mutableSetOf()) }
                if (!addedSet.add(matchId)) return res

                val custMo = moCls.getConstructor().newInstance()
                val custPos = latLngCls.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                    .newInstance(dLat, dLng)
                moCls.getMethod("position", latLngCls).invoke(custMo, custPos)
                val titleTxt = "🏠 Customer (#" + matchId + ")"
                moCls.getMethod("title", String::class.java).invoke(custMo, titleTxt)
                if (cName.isNotEmpty()) {
                    moCls.getMethod("snippet", String::class.java).invoke(custMo, cName)
                }
                try {
                    val bmp = createCustomerPinBitmap()
                    val desc = bdfCls.getMethod("fromBitmap", android.graphics.Bitmap::class.java).invoke(null, bmp)
                    if (desc != null) {
                        moCls.getMethod("icon", Class.forName("com.google.android.gms.maps.model.BitmapDescriptor", false, classLoader))
                            .invoke(custMo, desc)
                    }
                } catch (_: Throwable) {}

                isAddingCustomerMarker.set(true)
                try {
                    mAddMarker.invoke(gMap, custMo)
                    DiagnosticLogger.logStep("MapCustomerPin", "Added customer pin for #$matchId at ($dLat,$dLng)")
                } finally {
                    isAddingCustomerMarker.set(false)
                }
            } catch (_: Throwable) {}
            return res
        }
    })
    DiagnosticLogger.logStep("OrderInterceptor", "Hooked GoogleMap.addMarker (Customer Map Pin)")
}

internal fun OrderInterceptor.scheduleCustomerMapPinCheck(act: android.app.Activity) {
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        try { scanViewsAndAttachCustomerPin(act) } catch (_: Throwable) {}
    }, 800L)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        try { scanViewsAndAttachCustomerPin(act) } catch (_: Throwable) {}
    }, 2000L)
}

internal fun OrderInterceptor.scanViewsAndAttachCustomerPin(act: android.app.Activity) {
    if (act.isFinishing || act.isDestroyed) return
    val root = act.window?.decorView ?: return
    val queue = ArrayDeque<android.view.View>()
    queue.add(root)
    var mapViewFound = false
    while (queue.isNotEmpty()) {
        val v = queue.removeFirst()
        val cd = v.contentDescription?.toString() ?: ""
        val vName = v.javaClass.name
        val isCandMap = cd.contains("Google Map", ignoreCase = true) || vName.contains("Map", ignoreCase = true) || (v is android.widget.FrameLayout && !vName.startsWith("android.") && !vName.startsWith("androidx.") && !vName.startsWith("com.google.android.material."))
        if (isCandMap) {
            mapViewFound = true
            if (mapPinHookedViewClasses.add(vName)) {
                DiagnosticLogger.logWarn("MapCustomerPin", "Found Map view: $vName (cd='$cd') in ${act.javaClass.simpleName}")
            }
            tryAttachViaGetMapAsync(v)
            (v.parent as? android.view.View)?.let { p1 -> tryAttachViaGetMapAsync(p1) }
        }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                queue.add(v.getChildAt(i))
            }
        }
    }
    if (!mapViewFound) {
        // Also try FragmentManager fragments for SupportMapFragment
        try {
            val mGetFm = act.javaClass.methods.firstOrNull { it.name == "getSupportFragmentManager" && it.parameterCount == 0 }
            val fm = mGetFm?.invoke(act)
            if (fm != null) {
                val mGetFrags = fm.javaClass.methods.firstOrNull { it.name == "getFragments" && it.parameterCount == 0 }
                val frags = mGetFrags?.invoke(fm) as? List<*>
                frags?.forEach { frag ->
                    if (frag != null) tryAttachViaGetMapAsync(frag)
                }
            }
        } catch (_: Throwable) {}
    }
}

internal fun OrderInterceptor.tryAttachViaGetMapAsync(target: Any) {
    val cls = target.javaClass
    val excludedParams = setOf(
        "android.view.View", "android.view.MotionEvent", "android.os.Bundle",
        "android.graphics.Canvas", "android.util.AttributeSet", "android.content.Context",
        "android.graphics.Rect", "java.lang.Runnable"
    )
    for (m in cls.methods) {
        if (m.parameterCount != 1 || m.returnType != Void.TYPE) continue
        val cbIface = m.parameterTypes[0]
        if (!cbIface.isInterface || cbIface.name in excludedParams) continue
        if (cbIface.name.startsWith("android.") || cbIface.name.startsWith("java.")) continue
        val ifaceMethods = cbIface.declaredMethods.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        if (ifaceMethods.size != 1) continue
        val cbMethod = ifaceMethods[0]
        if (cbMethod.parameterCount != 1 || cbMethod.returnType != Void.TYPE) continue
        val gmParamType = cbMethod.parameterTypes[0]
        if (gmParamType.isPrimitive || gmParamType.name.startsWith("android.") || gmParamType.name.startsWith("java.")) continue

        // Check if gmParamType looks like GoogleMap (has addMarker-like method)
        val addMarkerCand = findAddMarkerMethod(gmParamType) ?: continue
        DiagnosticLogger.logWarn("MapCustomerPin", "Matched MapAsync: ${cls.simpleName}.${m.name}(${cbIface.simpleName}) -> ${gmParamType.simpleName}.${addMarkerCand.first.name}(${addMarkerCand.second.simpleName})")
        try {
            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                cbIface.classLoader,
                arrayOf(cbIface)
            ) { _, method, args ->
                if (method.name == cbMethod.name && args != null && args.isNotEmpty() && args[0] != null) {
                    val gMap = args[0]!!
                    injectCustomerPinsIntoGoogleMap(gMap, addMarkerCand.first, addMarkerCand.second, addMarkerCand.third)
                }
                null
            }
            m.invoke(target, proxy)
        } catch (t: Throwable) {
            DiagnosticLogger.logWarn("MapCustomerPin", "getMapAsync invoke err: ${t.message}")
        }
    }
}

internal fun OrderInterceptor.findAddMarkerMethod(gmCls: Class<*>): Triple<java.lang.reflect.Method, Class<*>, Class<*>>? {
    for (m in gmCls.methods) {
        if (m.parameterCount != 1) continue
        val pCls = m.parameterTypes[0]
        if (pCls.isPrimitive || pCls.isInterface || pCls.name.startsWith("android.") || pCls.name.startsWith("java.")) continue
        // Check if pCls is MarkerOptions: has 0-arg constructor + a method taking (LatLng) where LatLng has (double, double) ctor + a method taking (String)
        val hasZeroCtor = try { pCls.getConstructor(); true } catch (_: Throwable) { false }
        if (!hasZeroCtor) continue
        val hasStrMethod = pCls.methods.any { it.parameterCount == 1 && it.parameterTypes[0] == String::class.java }
        if (!hasStrMethod) continue
        var latLngCls: Class<*>? = null
        for (pm in pCls.methods) {
            if (pm.parameterCount != 1) continue
            val cand = pm.parameterTypes[0]
            if (cand.isPrimitive || cand.isInterface || cand.name.startsWith("android.") || cand.name.startsWith("java.")) continue
            val hasDoubleCtor = try {
                cand.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                true
            } catch (_: Throwable) { false }
            if (hasDoubleCtor) {
                latLngCls = cand
                break
            }
        }
        if (latLngCls != null) {
            return Triple(m, pCls, latLngCls)
        }
    }
    return null
}

internal fun OrderInterceptor.isOrderActiveForMapPin(j: org.json.JSONObject): Boolean {
    val dLat = j.optDouble("destLat", 0.0)
    val dLng = j.optDouble("destLng", 0.0)
    if (dLat == 0.0 || dLng == 0.0) return false
    val m = OrderModel.fromJson(j)
    if (!isPopupOrderAcceptedOnly(m)) return false
    val st = m.status.uppercase(Locale.US)
    if (st.contains("DELIVER") || st.contains("CANCEL") || st.contains("REJECT") ||
        st.contains("EXPIR") || st.contains("COMPLET") || st.contains("FAIL") ||
        st.contains("MANUAL") || st.contains("MISSED")) {
        return false
    }
    val oid = j.optString("id", "").replace("#", "").trim()
    val ref = j.optString("reference", "").replace("#", "").trim()
    return (oid.isNotEmpty() && liveActiveOrderMap.containsKey(oid)) ||
        (ref.isNotEmpty() && liveActiveOrderMap.containsKey(ref)) ||
        st.contains("ACCEPT") || st.contains("PICKED") || st.contains("ARRIV") ||
        st.contains("DISPATCH") || st.contains("PROGRESS") || st.contains("COLLECT") ||
        st.contains("مقبول") || st.contains("استلام")
}

internal fun OrderInterceptor.findBdfFromBitmapMethod(moCls: Class<*>, latLngCls: Class<*>): Pair<java.lang.reflect.Method, java.lang.reflect.Method>? {
    for (pm in moCls.methods) {
        if (pm.parameterCount == 1 && pm.returnType == moCls) {
            val pt = pm.parameterTypes[0]
            if (!pt.isPrimitive && pt != String::class.java && pt != latLngCls && !pt.name.startsWith("java.")) {
                val cached = cachedBdfFromBitmapMethod
                if (cached != null && cached.returnType == pt) {
                    return pm to cached
                }
                val bdfCand = try { Class.forName("${pt.`package`?.name}.BitmapDescriptorFactory", false, pt.classLoader) } catch (_: Throwable) { null }
                val m1 = bdfCand?.methods?.firstOrNull {
                    java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 1 && it.parameterTypes[0] == android.graphics.Bitmap::class.java &&
                    it.returnType == pt
                }
                if (m1 != null) {
                    cachedBdfFromBitmapMethod = m1
                    return pm to m1
                }
                try {
                    val cl = pt.classLoader
                    if (cl is dalvik.system.BaseDexClassLoader) {
                        val fPathList = dalvik.system.BaseDexClassLoader::class.java.getDeclaredField("pathList").apply { isAccessible = true }
                        val pathList = fPathList.get(cl)
                        val fDexElems = pathList.javaClass.getDeclaredField("dexElements").apply { isAccessible = true }
                        val elems = fDexElems.get(pathList) as? Array<*> ?: emptyArray<Any?>()
                        val ptPkg = pt.`package`?.name ?: ""
                        for (elem in elems) {
                            if (elem == null) continue
                            val fDexFile = elem.javaClass.getDeclaredField("dexFile").apply { isAccessible = true }
                            @Suppress("DEPRECATION")
                            val df = fDexFile.get(elem) as? dalvik.system.DexFile ?: continue
                            @Suppress("DEPRECATION")
                            val entries = df.entries()
                            while (entries.hasMoreElements()) {
                                val cn = entries.nextElement()
                                if (ptPkg.isNotEmpty() && !cn.startsWith(ptPkg)) continue
                                if (ptPkg.isEmpty() && cn.contains(".")) continue
                                val c = try { Class.forName(cn, false, cl) } catch (_: Throwable) { null } ?: continue
                                val m2 = c.declaredMethods.firstOrNull {
                                    java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                                    it.parameterCount == 1 && it.parameterTypes[0] == android.graphics.Bitmap::class.java &&
                                    it.returnType == pt
                                }
                                if (m2 != null) {
                                    m2.isAccessible = true
                                    cachedBdfFromBitmapMethod = m2
                                    return pm to m2
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        }
    }
    return null
}

internal fun OrderInterceptor.extractLatLngFromMarkerOptions(mo: Any, moCls: Class<*>, latLngCls: Class<*>): Pair<Double, Double>? {
    try {
        var llObj: Any? = null
        for (m in moCls.methods) {
            if (m.parameterCount == 0 && m.returnType == latLngCls) {
                llObj = m.invoke(mo)
                if (llObj != null) break
            }
        }
        if (llObj == null) {
            for (f in moCls.declaredFields) {
                if (f.type == latLngCls) {
                    f.isAccessible = true
                    llObj = f.get(mo)
                    if (llObj != null) break
                }
            }
        }
        if (llObj == null) return null
        val dFields = latLngCls.fields.filter { it.type == Double::class.javaPrimitiveType }
            .ifEmpty { latLngCls.declaredFields.filter { it.type == Double::class.javaPrimitiveType }.onEach { it.isAccessible = true } }
        if (dFields.size < 2) return null
        val lat = dFields[0].getDouble(llObj)
        val lng = dFields[1].getDouble(llObj)
        return lat to lng
    } catch (_: Throwable) {
        return null
    }
}

internal fun OrderInterceptor.hookDiscoveredAddMarkerOnce(
    mAddMarker: java.lang.reflect.Method,
    moCls: Class<*>,
    latLngCls: Class<*>
) {
    val key = "${mAddMarker.declaringClass.name}.${mAddMarker.name}"
    if (hookedDiscoveredAddMarkerKey == key) return
    val mod = activeModule ?: return
    hookedDiscoveredAddMarkerKey = key
    try {
        mod.hook(mAddMarker).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                val res = chain.proceed()
                if (isAddingCustomerMarker.get() == true) return res
                try {
                    val gMap = chain.thisObject ?: return res
                    val mo = chain.args.getOrNull(0) ?: return res
                    lastActiveGMapRef = java.lang.ref.WeakReference(gMap)
                    lastActiveAddMarker = mAddMarker
                    lastActiveMoCls = moCls
                    lastActiveLatLngCls = latLngCls
                    val coords = extractLatLngFromMarkerOptions(mo, moCls, latLngCls) ?: return res
                    val mLat = coords.first
                    val mLng = coords.second
                    val activeOrders = synchronized(syncedOrdersCache) {
                        syncedOrdersCache.values.filter { isOrderActiveForMapPin(it) }
                    }
                    val match = activeOrders.firstOrNull { j ->
                        val pLat = j.optDouble("pickupLat", 0.0)
                        val pLng = j.optDouble("pickupLng", 0.0)
                        pLat != 0.0 && pLng != 0.0 && LocationEngine.calculateDistance(mLat, mLng, pLat, pLng) <= 0.35
                    } ?: return res
                    addSingleCustomerPinToMap(gMap, mAddMarker, moCls, latLngCls, match)
                } catch (_: Throwable) {}
                return res
            }
        })
        DiagnosticLogger.logWarn("MapCustomerPin", "Hooked obfuscated addMarker: $key")
    } catch (t: Throwable) {
        DiagnosticLogger.logWarn("MapCustomerPin", "Hook obfuscated addMarker failed: ${t.message}")
    }
}

internal fun OrderInterceptor.addSingleCustomerPinToMap(
    gMap: Any,
    mAddMarker: java.lang.reflect.Method,
    moCls: Class<*>,
    latLngCls: Class<*>,
    j: org.json.JSONObject
) {
    if (currentActivity?.javaClass?.name?.contains("IncomingDispatch", ignoreCase = true) == true) return
    val oid = j.optString("id", "").ifEmpty { j.optString("reference", "") }
    val dLat = j.optDouble("destLat", 0.0)
    val dLng = j.optDouble("destLng", 0.0)
    if (oid.isEmpty() || dLat == 0.0 || dLng == 0.0) return
    val addedSet = mapAddedCustomerPins.getOrPut(gMap) { java.util.Collections.synchronizedSet(mutableSetOf()) }
    if (!addedSet.add(oid)) return

    val mPos = moCls.methods.firstOrNull { it.parameterCount == 1 && it.parameterTypes[0] == latLngCls && it.returnType == moCls }
        ?: moCls.methods.firstOrNull { it.parameterCount == 1 && it.parameterTypes[0] == latLngCls } ?: return
    val strMethods = moCls.methods.filter { it.parameterCount == 1 && it.parameterTypes[0] == String::class.java && it.returnType == moCls }
    val mTitle = strMethods.firstOrNull { it.name.contains("title", ignoreCase = true) } ?: strMethods.firstOrNull()

    val custMo = moCls.getConstructor().newInstance()
    val custPos = latLngCls.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
        .newInstance(dLat, dLng)
    mPos.invoke(custMo, custPos)
    mTitle?.invoke(custMo, "🏠 Customer (#$oid)")
    try {
        val iconPair = findBdfFromBitmapMethod(moCls, latLngCls)
        if (iconPair != null) {
            val desc = iconPair.second.invoke(null, createCustomerPinBitmap())
            if (desc != null) iconPair.first.invoke(custMo, desc)
        }
    } catch (_: Throwable) {}

    isAddingCustomerMarker.set(true)
    try {
        mAddMarker.invoke(gMap, custMo)
        DiagnosticLogger.logWarn("MapCustomerPin", "Injected ACCEPTED customer pin for #$oid at ($dLat,$dLng)")
    } finally {
        isAddingCustomerMarker.set(false)
    }
}

internal fun OrderInterceptor.injectCustomerPinsIntoGoogleMap(
    gMap: Any,
    mAddMarker: java.lang.reflect.Method,
    moCls: Class<*>,
    latLngCls: Class<*>
) {
    try {
        lastActiveGMapRef = java.lang.ref.WeakReference(gMap)
        lastActiveAddMarker = mAddMarker
        lastActiveMoCls = moCls
        lastActiveLatLngCls = latLngCls
        hookDiscoveredAddMarkerOnce(mAddMarker, moCls, latLngCls)

        val activeList = synchronized(syncedOrdersCache) {
            syncedOrdersCache.values.filter { isOrderActiveForMapPin(it) }
        }
        for (j in activeList) {
            addSingleCustomerPinToMap(gMap, mAddMarker, moCls, latLngCls, j)
        }
    } catch (t: Throwable) {
        DiagnosticLogger.logWarn("MapCustomerPin", "injectCustomerPins err: ${t.message}")
    }
}
