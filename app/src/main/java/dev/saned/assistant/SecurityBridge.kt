package dev.saned.assistant

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaDrm
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import android.util.Base64
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

object SecurityBridge {
    private const val MODULE_PKG = "dev.jing.sanedhook"
    private const val TARGET_PKG = "net.jahez.fleets"
    private const val LIC_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    @Volatile private var nativeLoaded = false
    @Volatile private var nativeLoadFailed = false
    @Volatile private var cachedHwTrialId: String = ""
    @Volatile private var cachedCertResolved: Boolean = false
    @Volatile private var cachedCertPair: Pair<ByteArray?, Boolean> = (null to true)
    @Volatile private var cachedMasterKeyBytes: ByteArray? = null
    @Volatile private var cachedTrialPair: Pair<String, String>? = null
    @Volatile private var cachedTrialPairDevId: String = ""
    @Volatile private var cachedPubDirVaultMs: Long = -2L
    @Volatile private var ratchetLoadedFromDisk: Boolean = false
    @Volatile private var lastPersistedRatchetMs: Long = 0L
    @Volatile private var cachedAutoTimeOk: Boolean = true
    @Volatile private var cachedAutoTimeRt: Long = 0L
    @Volatile private var cachedKillLockKey: String = ""
    @Volatile private var cachedKillLockRes: Boolean = false
    @Volatile private var cachedKillLockRt: Long = 0L
    private val slotCache = ConcurrentHashMap<Int, String>()
    private val firstActRamCache = ConcurrentHashMap<String, Long>()

    // Monotonic Network-Anchored Clock Reference (immune to Settings Date/Time rollback)
    private val lastVerifiedNetWallMs = AtomicLong(0L)
    private val lastVerifiedNetElapsedMs = AtomicLong(0L)
    private val highestObservedWallMs = AtomicLong(0L)
    private val firstActBootAnchorWallMs = AtomicLong(0L)
    private val firstActBootAnchorElapsedMs = AtomicLong(0L)

    private fun resolveSafeContext(ctx: Context?): Context? {
        if (ctx != null) return ctx
        return try {
            OrderInterceptor.resolveApplicationContext() ?: OrderInterceptor.currentActivity
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun tryLoadNative(ctx: Context?): Boolean {
        if (nativeLoaded) return true
        if (!nativeLoadFailed) {
            try {
                System.loadLibrary("jdriver_sec")
                nativeLoaded = true
                return true
            } catch (_: Throwable) {
                nativeLoadFailed = true
            }
        }
        // 1. Direct load from module's own BaseDexClassLoader (works at 0ms in LSPosed & LSPatch without Context!)
        try {
            val cl = SecurityBridge::class.java.classLoader
            if (cl is dalvik.system.BaseDexClassLoader) {
                val found = cl.findLibrary("jdriver_sec")
                if (!found.isNullOrEmpty() && File(found).exists()) {
                    System.load(found)
                    nativeLoaded = true
                    return true
                }
            }
        } catch (_: Throwable) {}
        // 2. Direct load from XposedModule.getApplicationInfo().nativeLibraryDir (no PackageManager visibility needed!)
        var modSourceDir: String? = null
        try {
            val mod = DiagnosticLogger.xposedModule
            if (mod != null) {
                val modAppInfo = try {
                    mod.javaClass.getMethod("getApplicationInfo").invoke(mod) as? android.content.pm.ApplicationInfo
                } catch (_: Throwable) { null }
                modSourceDir = modAppInfo?.sourceDir
                val modLibDir = modAppInfo?.nativeLibraryDir
                if (!modLibDir.isNullOrEmpty()) {
                    val soFile = File(modLibDir, "libjdriver_sec.so")
                    if (soFile.exists()) {
                        System.load(soFile.absolutePath)
                        nativeLoaded = true
                        return true
                    }
                }
            }
        } catch (_: Throwable) {}
        // 3. PackageManager lookup via active Context
        val activeCtx = resolveSafeContext(ctx)
        if (activeCtx != null) {
            try {
                val mInfo = activeCtx.packageManager.getApplicationInfo(MODULE_PKG, 0)
                if (modSourceDir.isNullOrEmpty()) modSourceDir = mInfo.sourceDir
                val libDir = mInfo.nativeLibraryDir
                if (!libDir.isNullOrEmpty()) {
                    val soFile = File(libDir, "libjdriver_sec.so")
                    if (soFile.exists()) {
                        System.load(soFile.absolutePath)
                        nativeLoaded = true
                        return true
                    }
                }
            } catch (_: Throwable) {}
            // 4. LSPatch Embedded mode fallback: extract lib/<abi>/libjdriver_sec.so from module APK into codeCacheDir
            try {
                val apkCandidates = ArrayList<String>()
                if (!modSourceDir.isNullOrEmpty()) apkCandidates.add(modSourceDir)
                val clStr = SecurityBridge::class.java.classLoader?.toString() ?: ""
                val apkRegex = Regex("(/[^\\s,\\]\"']+\\.apk)")
                for (m in apkRegex.findAll(clStr)) {
                    apkCandidates.add(m.groupValues[1])
                }
                val abis = Build.SUPPORTED_ABIS ?: arrayOf("arm64-v8a", "armeabi-v7a")
                val outFile = File(activeCtx.codeCacheDir, "libjdriver_sec.so")
                for (apkPath in apkCandidates) {
                    val apkFile = File(apkPath)
                    if (!apkFile.exists() || !apkFile.canRead()) continue
                    var extracted = false
                    java.util.zip.ZipFile(apkFile).use { zf ->
                        for (abi in abis) {
                            val entry = zf.getEntry("lib/$abi/libjdriver_sec.so") ?: continue
                            if (!outFile.exists() || outFile.length() != entry.size) {
                                zf.getInputStream(entry).use { ins ->
                                    outFile.outputStream().use { outs -> ins.copyTo(outs) }
                                }
                                outFile.setReadable(true, true)
                            }
                            extracted = true
                            break
                        }
                    }
                    if (extracted && outFile.exists()) {
                        System.load(outFile.absolutePath)
                        nativeLoaded = true
                        return true
                    }
                }
            } catch (_: Throwable) {}
        }
        return false
    }

    @JvmStatic external fun nativeExpectedCertSha256(): ByteArray
    @JvmStatic external fun nativeDeriveMasterKey(certSha256: ByteArray?, allowEmbedded: Boolean): ByteArray
    @JvmStatic external fun nativeDecryptSlot(certSha256: ByteArray?, allowEmbedded: Boolean, slotIdx: Int): ByteArray?
    @JvmStatic external fun nativeComputeHmacSha256(certSha256: ByteArray?, allowEmbedded: Boolean, msg: ByteArray): ByteArray?
    @JvmStatic external fun nativeBuildTrialPayload20(certSha256: ByteArray?, devHash: Int, nonceSeed: ByteArray): ByteArray?
    @JvmStatic external fun nativeVerifyEnvironment(): Boolean

    @JvmStatic
    fun isEnvironmentSafe(): Boolean {
        try {
            if (android.os.Debug.isDebuggerConnected() || android.os.Debug.waitingForDebugger()) {
                return false
            }
        } catch (_: Throwable) {}
        if (tryLoadNative(null)) {
            try {
                if (!nativeVerifyEnvironment()) return false
            } catch (_: Throwable) {}
        }
        return true
    }

    // Kotlin crypto fallback secrets removed — native libjdriver_sec.so only

    private val publicCertSha256 = byteArrayOf(0x38.toByte(), 0x84.toByte(), 0xb7.toByte(), 0x66.toByte(), 0x49.toByte(), 0x8a.toByte(), 0x97.toByte(), 0x45.toByte(), 0x98.toByte(), 0xf5.toByte(), 0x23.toByte(), 0x35.toByte(), 0x1f.toByte(), 0x43.toByte(), 0xcc.toByte(), 0x4a.toByte(), 0x7e.toByte(), 0x0d.toByte(), 0xad.toByte(), 0xb4.toByte(), 0x05.toByte(), 0xd3.toByte(), 0xe8.toByte(), 0x82.toByte(), 0x18.toByte(), 0xa8.toByte(), 0x16.toByte(), 0x93.toByte(), 0xef.toByte(), 0xb3.toByte(), 0x42.toByte(), 0x0f.toByte())

    @JvmStatic
    fun expectedCertSha256(): ByteArray {
        if (tryLoadNative(null)) {
            try { return nativeExpectedCertSha256() } catch (_: Throwable) {}
        }
        return publicCertSha256.copyOf()
    }

    @JvmStatic
    fun extractCert(ctx: Context?): Pair<ByteArray?, Boolean> {
        if (cachedCertResolved) return cachedCertPair
        val activeCtx = resolveSafeContext(ctx) ?: return null to true
        val currentPkg = try { activeCtx.packageName } catch (_: Throwable) { "" }
        val inTargetProcess = (currentPkg == TARGET_PKG)
        if (inTargetProcess) {
            val pair = null to true
            cachedCertPair = pair
            cachedCertResolved = true
            return pair
        }
        return try {
            @Suppress("DEPRECATION")
            val pkgInfo = activeCtx.packageManager.getPackageInfo(MODULE_PKG, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            val sigs = pkgInfo.signatures
            if (sigs != null && sigs.isNotEmpty() && sigs[0] != null) {
                val digest = MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray())
                val pair = digest to false
                cachedCertPair = pair
                cachedCertResolved = true
                pair
            } else {
                null to false
            }
        } catch (_: Throwable) {
            null to false
        }
    }

    @JvmStatic
    fun deriveMasterKey(ctx: Context?): ByteArray {
        cachedMasterKeyBytes?.let { return it }
        val loaded = tryLoadNative(ctx)
        val (actualCert, isEmbedded) = extractCert(ctx)
        if (loaded) {
            try {
                val nmk = nativeDeriveMasterKey(actualCert, isEmbedded)
                if (nmk.size == 32 && cachedCertResolved) {
                    cachedMasterKeyBytes = nmk
                }
                return nmk
            } catch (_: Throwable) {}
        }
        return ByteArray(32)
    }

    @JvmStatic
    fun decryptSlot(slotIdx: Int, ctx: Context? = null): String {
        if (slotIdx !in 0..18) return ""
        slotCache[slotIdx]?.let { return it }
        val loaded = tryLoadNative(ctx)
        val (actualCert, isEmbedded) = extractCert(ctx)
        if (loaded) {
            try {
                val decBytes = nativeDecryptSlot(actualCert, isEmbedded, slotIdx)
                if (decBytes != null && decBytes.isNotEmpty()) {
                    val str = String(decBytes, Charsets.UTF_8)
                    slotCache[slotIdx] = str
                    return str
                }
            } catch (_: Throwable) {}
        }
        return ""
    }

    @JvmStatic
    fun computeHmacHex(ctx: Context?, data: String, takeChars: Int = 32): String {
        val msgBytes = data.toByteArray(Charsets.UTF_8)
        val loaded = tryLoadNative(ctx)
        val (actualCert, isEmbedded) = extractCert(ctx)
        val macBytes: ByteArray = (if (loaded) {
            try {
                nativeComputeHmacSha256(actualCert, isEmbedded, msgBytes)
            } catch (_: Throwable) { null }
        } else null) ?: return ""
        return macBytes.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }.take(takeChars)
    }

    // =========================================================================
    // IMMUTABLE HARDWARE WIDEVINE TEE ID + ANTI-UNINSTALL & ANTI-CLOCK VAULT
    // =========================================================================

    /**
     * Hardware-fused Widevine TEE DRM Unique ID + SoC Board Fingerprint.
     * Cannot be reset by uninstalling the app, clearing data, or spoofing ANDROID_ID!
     */
    @JvmStatic
    fun getImmutableHardwareTrialId(): String {
        if (cachedHwTrialId.isNotEmpty()) return cachedHwTrialId
        var drmHex = ""
        try {
            val widevineUuid = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)
            val drm = MediaDrm(widevineUuid)
            try {
                val devUniqueBytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
                if (devUniqueBytes != null && devUniqueBytes.isNotEmpty()) {
                    drmHex = MessageDigest.getInstance("SHA-256").digest(devUniqueBytes)
                        .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
                }
            } finally {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    try { drm.close() } catch (_: Throwable) {}
                } else {
                    @Suppress("DEPRECATION")
                    try { drm.release() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        val socRaw = buildString {
            append(drmHex).append('|')
            append(Build.BOARD).append('|')
            append(Build.BRAND).append('|')
            append(Build.DEVICE).append('|')
            append(Build.HARDWARE).append('|')
            append(Build.MANUFACTURER).append('|')
            append(Build.MODEL).append('|')
            append(Build.PRODUCT).append('|')
            append(Build.BOOTLOADER)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(socRaw.toByteArray(Charsets.UTF_8))
        val chars = CharArray(8)
        for (i in 0 until 8) {
            chars[i] = LIC_ALPHABET[(digest[i].toInt() and 0xFF) % LIC_ALPHABET.length]
        }
        val hwId = "HW-" + String(chars, 0, 4) + "-" + String(chars, 4, 4)
        cachedHwTrialId = hwId
        return hwId
    }

    /**
     * Checks if Android's Automatic Network Date & Time is enabled in System Settings.
     */
    @JvmStatic
    fun isAutoTimeEnabled(ctx: Context?): Boolean {
        val nowRt = SystemClock.elapsedRealtime()
        if (cachedAutoTimeRt > 0L && (nowRt - cachedAutoTimeRt) in 0L..10_000L) {
            return cachedAutoTimeOk
        }
        val activeCtx = resolveSafeContext(ctx) ?: return true
        val ok = try {
            val autoTime = Settings.Global.getInt(activeCtx.contentResolver, Settings.Global.AUTO_TIME, 1)
            autoTime != 0
        } catch (_: Throwable) {
            true
        }
        cachedAutoTimeOk = ok
        cachedAutoTimeRt = nowRt
        return ok
    }

    /**
     * Records a verified network UTC timestamp (from HTTPS Date header) and anchors it to SystemClock.elapsedRealtime().
     */
    @JvmStatic
    fun recordVerifiedNetworkTime(ctx: Context?, netUtcMs: Long) {
        if (netUtcMs < 1700000000000L) return
        val elapsed = SystemClock.elapsedRealtime()
        lastVerifiedNetWallMs.set(netUtcMs)
        lastVerifiedNetElapsedMs.set(elapsed)
        ratchetHighestClockMs(ctx, netUtcMs)
    }

    /**
     * Fetches live UTC network time from trusted HTTPS servers to block offline date manipulation before activating Trial.
     */
    @JvmStatic
    fun fetchLiveNetworkTimeSync(ctx: Context?): Long {
        val cachedWall = lastVerifiedNetWallMs.get()
        val cachedElapsed = lastVerifiedNetElapsedMs.get()
        if (cachedWall > 1700000000000L && cachedElapsed > 0L) {
            val delta = SystemClock.elapsedRealtime() - cachedElapsed
            if (delta in 0L..600_000L) {
                return cachedWall + delta
            }
        }
        val endpoints = listOf(
            "https://www.google.com/generate_204",
            "https://cp.cloudflare.com/generate_204",
            "https://www.microsoft.com"
        )
        for (ep in endpoints) {
            try {
                val conn = (URL(ep).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3500
                    readTimeout = 3500
                    requestMethod = "HEAD"
                    instanceFollowRedirects = false
                    useCaches = false
                }
                val d = conn.date
                conn.disconnect()
                if (d > 1700000000000L) {
                    recordVerifiedNetworkTime(ctx, d)
                    return d
                }
            } catch (_: Throwable) {}
        }
        return 0L
    }

    private fun getImmortalVaultFiles(ctx: Context?, tagHex: String): List<File> {
        val hwId = getImmutableHardwareTrialId()
        val list = mutableListOf<File>()
        // 1. System-wide /data/local/tmp files (survive J-Driver uninstall & Clear Data 100%)
        try { list.add(File("/data/local/tmp/.jdrv_vault_" + hwId + ".dat")) } catch (_: Throwable) {}
        try { list.add(File("/data/local/tmp/.jdrv_act_" + tagHex + ".dat")) } catch (_: Throwable) {}
        // 2. Shared external storage hidden markers (survive uninstall)
        for (base in listOf("/sdcard/Android", "/sdcard/Download", "/storage/emulated/0/Android", "/storage/emulated/0/Download")) {
            try {
                val d = File(base)
                if (d.exists() && d.canWrite()) {
                    list.add(File(d, ".jdrv_vault_" + hwId + ".dat"))
                }
            } catch (_: Throwable) {}
        }
        // 3. App-local & External Media/Cache dirs
        if (ctx != null) {
            try { list.add(File(ctx.noBackupFilesDir, ".jdrv_vault_" + hwId + ".dat")) } catch (_: Throwable) {}
            try { list.add(File(ctx.noBackupFilesDir, ".jdrv_act_" + tagHex + ".dat")) } catch (_: Throwable) {}
            try { list.add(File(ctx.filesDir, ".jdrv_act_" + tagHex + ".dat")) } catch (_: Throwable) {}
            try {
                ctx.externalCacheDirs?.forEach { dir ->
                    if (dir != null) list.add(File(dir, ".jdrv_vault_" + hwId + ".dat"))
                }
            } catch (_: Throwable) {}
            try {
                @Suppress("DEPRECATION")
                ctx.externalMediaDirs?.forEach { dir ->
                    if (dir != null) list.add(File(dir, ".jdrv_vault_" + hwId + ".dat"))
                }
            } catch (_: Throwable) {}
        }
        return list
    }

    @JvmStatic
    fun ratchetHighestClockMs(ctx: Context?, candidateMs: Long): Long {
        var best = highestObservedWallMs.get()
        if (candidateMs > best) {
            highestObservedWallMs.set(candidateMs)
            best = candidateMs
        }
        if (!ratchetLoadedFromDisk) {
            ratchetLoadedFromDisk = true
            try {
                val f = File("/data/local/tmp/.jdrv_clock_ratchet.dat")
                if (f.exists() && f.canRead()) {
                    val parts = f.readText(Charsets.UTF_8).trim().split("|")
                    if (parts.size == 2) {
                        val savedTs = parts[0].toLongOrNull() ?: 0L
                        val savedSig = parts[1]
                        if (savedTs > 1700000000000L && savedSig == computeHmacHex(ctx, "CLK_RATCHET|$savedTs", 24)) {
                            if (savedTs > best) {
                                best = savedTs
                                highestObservedWallMs.set(best)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
            if (ctx != null) {
                try {
                    val sp = ctx.getSharedPreferences("jdrv_order_rank_prefs", Context.MODE_PRIVATE)
                    val spHigh = sp.getLong("jdrv_highest_clock_ms", 0L)
                    if (spHigh > best) {
                        best = spHigh
                        highestObservedWallMs.set(best)
                    }
                } catch (_: Throwable) {}
                try {
                    val msp = ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                    val mHigh = msp.getLong("jdrv_highest_clock_ms", 0L)
                    if (mHigh > best) {
                        best = mHigh
                        highestObservedWallMs.set(best)
                    }
                } catch (_: Throwable) {}
            }
            lastPersistedRatchetMs = best
        }
        if (best > 1700000000000L && (best - lastPersistedRatchetMs) >= 60_000L) {
            lastPersistedRatchetMs = best
            if (ctx != null) {
                try {
                    ctx.getSharedPreferences("jdrv_order_rank_prefs", Context.MODE_PRIVATE)
                        .edit().putLong("jdrv_highest_clock_ms", best).apply()
                    ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                        .edit().putLong("jdrv_highest_clock_ms", best).apply()
                } catch (_: Throwable) {}
            }
        }
        return best
    }

    /**
     * Tamper-proof current timestamp combining:
     * 1. System.currentTimeMillis()
     * 2. Persistent HMAC-signed Clock Ratchet (/data/local/tmp + SharedPreferences)
     * 3. Monotonic SystemClock.elapsedRealtime() delta from last verified HTTPS Date header
     * 4. Monotonic SystemClock.elapsedRealtime() delta from activation anchor
     */
    @JvmStatic
    fun trustedNowMs(ctx: Context?): Long {
        val sysNow = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()
        var effective = sysNow

        // Only ratchet forward from sysNow if AUTO_TIME is enabled and sysNow is not artificially set to a far-future year
        val netWall = lastVerifiedNetWallMs.get()
        val netElapsed = lastVerifiedNetElapsedMs.get()
        if (netWall > 1700000000000L && netElapsed > 0L && elapsedNow >= netElapsed) {
            val netProjected = netWall + (elapsedNow - netElapsed)
            if (netProjected > effective) effective = netProjected
            ratchetHighestClockMs(ctx, netProjected)
        } else if (isAutoTimeEnabled(ctx)) {
            ratchetHighestClockMs(ctx, sysNow)
        }

        val ratchet = ratchetHighestClockMs(ctx, 0L)
        if (ratchet > effective) effective = ratchet

        val actWall = firstActBootAnchorWallMs.get()
        val actElapsed = firstActBootAnchorElapsedMs.get()
        if (actWall > 1700000000000L && actElapsed > 0L && elapsedNow >= actElapsed) {
            val monoProjected = actWall + (elapsedNow - actElapsed)
            if (monoProjected > effective) effective = monoProjected
        }
        return effective
    }

    @JvmStatic
    fun parseAndVerifyVaultEntry(ctx: Context?, line: String, expectedTagHex: String, myDevId: String): Long {
        val parts = line.trim().split("|")
        if (parts.size < 4) return 0L
        val tHex = parts[0]
        val dId = parts[1]
        val ts = parts[2].toLongOrNull() ?: return 0L
        val sig = parts[3]
        if (ts <= 0L) return 0L
        val hwId = getImmutableHardwareTrialId()
        val expectedSigDev = computeHmacHex(ctx, "ACT_STAMP|$tHex|$dId|$ts", 32)
        if (!sig.equals(expectedSigDev, ignoreCase = true)) return 0L
        if (tHex == expectedTagHex && dId == myDevId) return ts
        if (dId == hwId || tHex == "HW_TRIAL") return ts
        return 0L
    }

    private fun getPublicSharedRoots(): List<File> {
        val out = ArrayList<File>(2)
        for (p in listOf("/storage/emulated/0/Download", "/storage/emulated/0/Documents")) {
            try {
                val f = File(p)
                if (f.exists() && f.isDirectory) out.add(f)
            } catch (_: Throwable) {}
        }
        return out
    }

    private fun saveCrossUidPublicDirVault(ctx: Context?, hwId: String, tagHex: String, isTrial: Boolean, firstActMs: Long) {
        if (firstActMs <= 0L) return
        if (isTrial) cachedPubDirVaultMs = firstActMs
        firstActRamCache[tagHex] = firstActMs
        try {
            val dirA = ".jdrv_v3_" + computeHmacHex(ctx, "PUB_DIR_A|$hwId", 16)
            val keySig = computeHmacHex(ctx, "KEY_DIR_STAMP|$hwId|$tagHex|$firstActMs", 20)
            val keyChild = "k_${tagHex}_${firstActMs}_$keySig"
            for (root in getPublicSharedRoots()) {
                try {
                    val parent = File(root, dirA)
                    File(parent, keyChild).mkdirs()
                    if (isTrial) {
                        val stampSig = computeHmacHex(ctx, "DIR_STAMP|$hwId|$firstActMs", 20)
                        File(parent, "t_${firstActMs}_$stampSig").mkdirs()
                        File(parent, "lk_" + computeHmacHex(ctx, "DIR_LOCK|$hwId", 16)).mkdirs()
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun readCrossUidPublicDirKeyMs(ctx: Context?, hwId: String, tagHex: String): Long {
        var bestTs = 0L
        try {
            val dirA = ".jdrv_v3_" + computeHmacHex(ctx, "PUB_DIR_A|$hwId", 16)
            val prefix = "k_${tagHex}_"
            for (root in getPublicSharedRoots()) {
                try {
                    val parent = File(root, dirA)
                    if (!parent.exists()) continue
                    val names = parent.list() ?: continue
                    for (name in names) {
                        if (name.startsWith(prefix)) {
                            val parts = name.split("_")
                            if (parts.size == 4) {
                                val ts = parts[2].toLongOrNull() ?: 0L
                                val sig = parts[3]
                                if (ts > 1700000000000L) {
                                    val exp = computeHmacHex(ctx, "KEY_DIR_STAMP|$hwId|$tagHex|$ts", 20)
                                    if (exp.equals(sig, ignoreCase = true)) {
                                        if (bestTs == 0L || ts < bestTs) bestTs = ts
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
        return bestTs
    }

    private fun readCrossUidPublicDirVaultMs(ctx: Context?, hwId: String): Long {
        val cached = cachedPubDirVaultMs
        if (cached != -2L) return cached
        var bestTs = 0L
        var lockSeen = false
        try {
            val dirA = ".jdrv_v3_" + computeHmacHex(ctx, "PUB_DIR_A|$hwId", 16)
            val lockChild = "lk_" + computeHmacHex(ctx, "DIR_LOCK|$hwId", 16)
            for (root in getPublicSharedRoots()) {
                try {
                    val parent = File(root, dirA)
                    if (!parent.exists()) continue
                    if (File(parent, lockChild).exists()) {
                        lockSeen = true
                    }
                    val names = parent.list()
                    if (names != null) {
                        for (name in names) {
                            if (name.startsWith("t_")) {
                                val parts = name.split("_")
                                if (parts.size == 3) {
                                    val ts = parts[1].toLongOrNull() ?: 0L
                                    val sig = parts[2]
                                    if (ts > 1700000000000L) {
                                        val exp = computeHmacHex(ctx, "DIR_STAMP|$hwId|$ts", 20)
                                        if (exp.equals(sig, ignoreCase = true)) {
                                            if (bestTs == 0L || ts < bestTs) bestTs = ts
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
        val res = if (bestTs == 0L && lockSeen) 1700000000001L else bestTs
        cachedPubDirVaultMs = res
        return res
    }

    @JvmStatic
    fun isTrialReinstalledAfterActivation(ctx: Context?, firstActMs: Long): Boolean {
        if (firstActMs <= 0L) return false
        if (firstActMs == 1700000000001L) return true
        val activeCtx = resolveSafeContext(ctx) ?: return false
        if (activeCtx.packageName != MODULE_PKG) return false
        try {
            val pkgInfo = activeCtx.packageManager.getPackageInfo(MODULE_PKG, 0)
            if (pkgInfo.firstInstallTime > firstActMs + 10_000L) {
                return true
            }
        } catch (_: Throwable) {}
        try {
            val mainPrefs = activeCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
            if (!mainPrefs.getBoolean("jdrv_trial_local_session_active", false)) {
                return true
            }
        } catch (_: Throwable) {}
        return false
    }

    @JvmStatic
    fun isOneDayTrialKey(ctx: Context?, rawKey: String, myDevId: String): Boolean {
        val clean = rawKey.trim().uppercase(Locale.US).replace(" ", "")
        if (clean.isEmpty()) return false
        val formatted = if (clean.startsWith("JDRV-")) clean else "JDRV-$clean"
        val activeCtx = resolveSafeContext(ctx) ?: return false
        val effDevId = myDevId.trim().uppercase(Locale.US).ifEmpty { getImmutableHardwareTrialId() }
        val (trialKey, _) = generateTrialKeyPair(activeCtx, effDevId, computeDeviceHashStatic(effDevId))
        return formatted.equals(trialKey, ignoreCase = true)
    }

    @JvmStatic
    fun readEarliestVerifiedActivationMs(ctx: Context, tagHex: String, myDevId: String): Long {
        val (_, trialTagHex) = generateTrialKeyPair(ctx, myDevId, computeDeviceHashStatic(myDevId))
        val isCheckingTrial = (tagHex == trialTagHex)
        val hwId = getImmutableHardwareTrialId()
        var earliestTs = 0L
        var tampered = false

        fun considerTs(candidate: Long) {
            if (candidate == -1L) {
                tampered = true
            } else if (candidate > 0L) {
                if (earliestTs == 0L || candidate < earliestTs) {
                    earliestTs = candidate
                }
            }
        }

        if (!isCheckingTrial) {
            firstActRamCache[tagHex]?.let { if (it > 0L) return it }
        }
        val rankPrefs = ctx.getSharedPreferences("jdrv_order_rank_prefs", Context.MODE_PRIVATE)
        val mainPrefs = ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        val actKeyPref = "jdrv_first_act_$tagHex"
        if (rankPrefs.contains(actKeyPref)) {
            val ts = rankPrefs.getLong(actKeyPref, 0L)
            if (ts > 0L) considerTs(ts)
        }

        for (prefKey in listOf("jdrv_ledger_$tagHex", "jdrv_trial_ledger_entry", "jdrv_hw_trial_ledger")) {
            val line = mainPrefs.getString(prefKey, null)
            if (!line.isNullOrEmpty()) {
                if (isCheckingTrial || line.startsWith("$tagHex|")) {
                    considerTs(parseAndVerifyVaultEntry(ctx, line, tagHex, myDevId))
                }
            }
        }

        // 2. Check /data/local/tmp/saned_config.json (survives J-Driver uninstall!)
        try {
            val cfgFile = File("/data/local/tmp/saned_config.json")
            if (cfgFile.exists() && cfgFile.canRead()) {
                val j = org.json.JSONObject(cfgFile.readText(Charsets.UTF_8))
                val cfgLedger = j.optString("jdrv_trial_ledger_entry", "")
                if (cfgLedger.isNotEmpty() && (isCheckingTrial || cfgLedger.startsWith("$tagHex|"))) {
                    considerTs(parseAndVerifyVaultEntry(ctx, cfgLedger, tagHex, myDevId))
                }
                val cfgHwLedger = j.optString("jdrv_hw_trial_ledger", "")
                if (cfgHwLedger.isNotEmpty() && isCheckingTrial) {
                    considerTs(parseAndVerifyVaultEntry(ctx, cfgHwLedger, "HW_TRIAL", hwId))
                }
            }
        } catch (_: Throwable) {}

        // 3. Check XposedProvider ContentProvider
        try {
            val b = ctx.contentResolver.call(
                Uri.parse("content://dev.jing.sanedhook.XposedService"),
                "getSettings",
                null,
                null
            )
            val remLedger = b?.getString("jdrv_trial_ledger_entry", null)
            if (!remLedger.isNullOrEmpty() && (isCheckingTrial || remLedger.startsWith("$tagHex|"))) {
                considerTs(parseAndVerifyVaultEntry(ctx, remLedger, tagHex, myDevId))
            }
        } catch (_: Throwable) {}

        // 4. Check all Immortal Vault Files (/data/local/tmp/.jdrv_vault_HW-..., /sdcard/Android/..., etc.)
        for (f in getImmortalVaultFiles(ctx, tagHex)) {
            try {
                if (f.exists() && f.canRead()) {
                    for (rawLine in f.readLines(Charsets.UTF_8)) {
                        if (rawLine.isNotBlank()) {
                            if (isCheckingTrial || rawLine.startsWith("$tagHex|")) {
                                considerTs(parseAndVerifyVaultEntry(ctx, rawLine, tagHex, myDevId))
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }

        considerTs(readCrossUidPublicDirKeyMs(ctx, hwId, tagHex))
        if (isCheckingTrial) {
            considerTs(readCrossUidPublicDirVaultMs(ctx, hwId))
        }
        if (earliestTs > 0L) {
            if (isCheckingTrial && isTrialReinstalledAfterActivation(ctx, earliestTs)) {
                return 1700000000001L
            }
            firstActRamCache[tagHex] = earliestTs
            return earliestTs
        }
        return 0L
    }

    @JvmStatic
    fun saveImmortalActivationMs(ctx: Context, tagHex: String, myDevId: String, firstActMs: Long) {
        if (firstActMs <= 0L) return
        if (firstActBootAnchorWallMs.get() == 0L) {
            firstActBootAnchorWallMs.set(firstActMs)
            firstActBootAnchorElapsedMs.set(SystemClock.elapsedRealtime())
        }
        val (_, trialTagHex) = generateTrialKeyPair(ctx, myDevId, computeDeviceHashStatic(myDevId))
        val isTrial = (tagHex == trialTagHex)
        val hwId = getImmutableHardwareTrialId()

        val sig = computeHmacHex(ctx, "ACT_STAMP|$tagHex|$myDevId|$firstActMs", 32)
        val entryLine = "$tagHex|$myDevId|$firstActMs|$sig"

        val hwSig = computeHmacHex(ctx, "ACT_STAMP|HW_TRIAL|$hwId|$firstActMs", 32)
        val hwEntryLine = "HW_TRIAL|$hwId|$firstActMs|$hwSig"

        val rankSp = ctx.getSharedPreferences("jdrv_order_rank_prefs", Context.MODE_PRIVATE)
        val existingRankTs = rankSp.getLong("jdrv_first_act_$tagHex", 0L)
        if (existingRankTs <= 0L || firstActMs <= existingRankTs) {
            rankSp.edit()
                .putLong("jdrv_first_act_$tagHex", firstActMs)
                .putString("jdrv_first_act_sig_$tagHex", sig)
                .commit()
        }

        val mainPrefs = ctx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
        val mainEd = mainPrefs.edit().putString("jdrv_ledger_$tagHex", entryLine)
        if (isTrial) {
            // Never overwrite an older trial timestamp!
            val existingLine = mainPrefs.getString("jdrv_trial_ledger_entry", "") ?: ""
            val existingTs = if (existingLine.isNotEmpty()) parseAndVerifyVaultEntry(ctx, existingLine, tagHex, myDevId) else 0L
            if (existingTs <= 0L || firstActMs <= existingTs) {
                mainEd.putString("jdrv_trial_ledger_entry", entryLine)
                mainEd.putString("jdrv_hw_trial_ledger", hwEntryLine)
            }
        }
        mainEd.commit()

        firstActRamCache[tagHex] = firstActMs
        saveCrossUidPublicDirVault(ctx, hwId, tagHex, isTrial, firstActMs)
        val vaultPayload = if (isTrial) entryLine + "\n" + hwEntryLine else entryLine
        for (f in getImmortalVaultFiles(ctx, tagHex)) {
            try {
                if (!isTrial && f.name.startsWith(".jdrv_vault_")) continue
                f.parentFile?.mkdirs()
                f.writeText(vaultPayload, Charsets.UTF_8)
                f.setReadable(true, false)
                f.setWritable(true, false)
            } catch (_: Throwable) {}
        }
    }

    private fun computeDeviceHashStatic(deviceId: String): Int {
        val clean = deviceId.trim().uppercase(Locale.US).replace("-", "").replace(" ", "")
        if (clean.isEmpty() || clean == "*" || clean == "ANY" || clean == "ALL" || clean == "JID00000000") return 0
        val d = MessageDigest.getInstance("SHA-256").digest(("JDRV_DEV:$clean").toByteArray(Charsets.UTF_8))
        val v = ((d[0].toInt() and 0xFF) shl 24) or ((d[1].toInt() and 0xFF) shl 16) or ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        return if (v != 0) v else 1
    }

    private fun encodeBase32(data: ByteArray): String {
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
        if (bits > 0) sb.append(LIC_ALPHABET[(value shl (5 - bits)) and 31])
        val raw = sb.toString()
        val groups = mutableListOf<String>()
        var i = 0
        while (i < raw.length) {
            groups.add(raw.substring(i, (i + 4).coerceAtMost(raw.length)))
            i += 4
        }
        return "JDRV-" + groups.joinToString("-")
    }

    @JvmStatic
    fun generateTrialKeyPair(ctx: Context, myDevId: String, devHash: Int): Pair<String, String> {
        val cached = cachedTrialPair
        if (cached != null && cachedTrialPairDevId == myDevId) return cached
        val loaded = tryLoadNative(ctx)
        val (actualCert, _) = extractCert(ctx)
        // Bind the trial key nonce to the Immutable Hardware Widevine TEE ID so spoofing ANDROID_ID produces the SAME trial tag!
        val hwId = getImmutableHardwareTrialId()
        val nonceSeed = MessageDigest.getInstance("SHA-256")
            .digest(("JDRV_ONE_TIME_TRIAL_2026:$hwId").toByteArray(Charsets.UTF_8))
        val full20: ByteArray = (if (loaded) {
            try {
                nativeBuildTrialPayload20(actualCert, devHash, nonceSeed)
            } catch (_: Throwable) { null }
        } else null) ?: return ("" to "")
        val tag6 = full20.copyOfRange(14, 20)
        val tagHex = tag6.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
        val res = encodeBase32(full20) to tagHex
        cachedTrialPair = res
        cachedTrialPairDevId = myDevId
        return res
    }

    // =========================================================================
    // ENCRYPTED MULTI-CDN REMOTE KILL-SWITCH & ANTI-DNS/FIREWALL HEARTBEAT SHIELD
    // =========================================================================
    private val lastCtrlHandshakeElapsedMs = AtomicLong(0L)
    private val consecutiveSelectiveBlocks = AtomicLong(0L)
    @Volatile private var remoteSignatureSpoofDetected = false
    private const val HEARTBEAT_MAX_ONLINE_TTL_MS = 12L * 3600_000L // 12 hours max without control handshake

    @JvmStatic
    fun getRemoteControlUrls(ctx: Context? = null): List<String> {
        val out = ArrayList<String>(6)
        for (idx in 9..14) {
            val u = decryptSlot(idx, ctx).trim()
            if (u.startsWith("https://")) out.add(u)
        }
        return out
    }

    @JvmStatic
    fun isHostsOrFirewallTampered(ctx: Context? = null): Boolean {
        if (remoteSignatureSpoofDetected) return true
        val d1 = decryptSlot(15, ctx).lowercase(Locale.US)
        val d2 = decryptSlot(16, ctx).lowercase(Locale.US)
        val d3 = decryptSlot(17, ctx).lowercase(Locale.US)
        val h1 = decryptSlot(18, ctx)
        val hostPaths = arrayOf(h1, "/etc/hosts", "/system/etc/hosts")
        for (hp in hostPaths) {
            try {
                val f = File(hp)
                if (f.exists() && f.canRead()) {
                    val lines = f.readLines(Charsets.UTF_8)
                    for (rawLine in lines) {
                        val line = rawLine.substringBefore("#").trim().lowercase(Locale.US)
                        if (line.isEmpty()) continue
                        if ((d1.isNotEmpty() && line.contains(d1)) ||
                            (d2.isNotEmpty() && line.contains(d2)) ||
                            (d3.isNotEmpty() && line.contains(d3))) {
                            return true
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return false
    }

    private fun getKillVaultFiles(ctx: Context?): List<File> {
        val files = ArrayList<File>()
        files.add(File("/data/local/tmp/.jdrv_kill_vault_v2.dat"))
        val activeCtx = resolveSafeContext(ctx)
        if (activeCtx != null) {
            try { files.add(File(activeCtx.filesDir, ".jdrv_kill_vault_v2.dat")) } catch (_: Throwable) {}
            try { activeCtx.externalCacheDir?.let { files.add(File(it, ".jdrv_kill_vault_v2.dat")) } } catch (_: Throwable) {}
        }
        return files
    }

    @JvmStatic
    fun saveImmortalKillState(
        ctx: Context?,
        appEnabled: Boolean,
        minEpoch: Int,
        blockedDevsCsv: String,
        blockedKeysCsv: String,
        msgAr: String,
        msgEn: String
    ) {
        val enBit = if (appEnabled) 1 else 0
        val normDevs = blockedDevsCsv.trim().uppercase(Locale.US)
        val normKeys = blockedKeysCsv.trim().uppercase(Locale.US)
        val payload = "KILL_V2|" + enBit + "|" + minEpoch + "|" + normDevs + "|" + normKeys
        val sig = computeHmacHex(ctx, payload, 32)
        val line = payload + "|" + sig
        for (f in getKillVaultFiles(ctx)) {
            try {
                f.parentFile?.mkdirs()
                f.writeText(line, Charsets.UTF_8)
                f.setReadable(true, false)
            } catch (_: Throwable) {}
        }
        val activeCtx = resolveSafeContext(ctx)
        if (activeCtx != null) {
            try {
                activeCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE).edit()
                    .putString("jdrv_immortal_kill_line_v2", line)
                    .putString("jdrv_remote_msg_ar_v2", msgAr)
                    .putString("jdrv_remote_msg_en_v2", msgEn)
                    .commit()
            } catch (_: Throwable) {}
        }
    }

    @JvmStatic
    fun isImmortalKillLocked(ctx: Context?, myDevId: String, activeKey: String, keyEpoch: Int): Boolean {
        val nowRt = SystemClock.elapsedRealtime()
        val cacheKey = "$myDevId|$activeKey|$keyEpoch"
        if (cachedKillLockRt > 0L && (nowRt - cachedKillLockRt) in 0L..10_000L && cachedKillLockKey == cacheKey) {
            return cachedKillLockRes
        }
        val res = evaluateImmortalKillLockedUncached(ctx, myDevId, activeKey, keyEpoch)
        cachedKillLockKey = cacheKey
        cachedKillLockRes = res
        cachedKillLockRt = nowRt
        return res
    }

    private fun evaluateImmortalKillLockedUncached(ctx: Context?, myDevId: String, activeKey: String, keyEpoch: Int): Boolean {
        if (isHostsOrFirewallTampered(ctx)) {
            DiagnosticLogger.logWarn("KillGuard", "KILL_LOCKED reason=HOSTS_OR_SPOOF")
            return true
        }
        // Do NOT kill an active valid license on transient mobile network timeouts to control URLs.
        // The SignedLeaseManager ECDSA lease already enforces real expiration/revocation fail-closed.
        val candidates = ArrayList<String>()
        val activeCtx = resolveSafeContext(ctx)
        if (activeCtx != null) {
            try {
                val sp = activeCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                sp.getString("jdrv_immortal_kill_line_v2", null)?.let { if (it.isNotEmpty()) candidates.add(it) }
            } catch (_: Throwable) {}
        }
        for (f in getKillVaultFiles(ctx)) {
            try {
                if (f.exists() && f.canRead()) {
                    val t = f.readText(Charsets.UTF_8).trim()
                    if (t.isNotEmpty()) candidates.add(t)
                }
            } catch (_: Throwable) {}
        }
        val normMyDev = myDevId.trim().uppercase(Locale.US)
        val normMyDevCompact = normMyDev.replace("-", "")
        val normKey = activeKey.trim().uppercase(Locale.US).replace(" ", "")
        for (line in candidates) {
            val parts = line.split("|")
            if (parts.size == 6 && parts[0] == "KILL_V2") {
                val enBit = parts[1].toIntOrNull() ?: 1
                val minEp = parts[2].toIntOrNull() ?: 1
                val bDevs = parts[3]
                val bKeys = parts[4]
                val sig = parts[5]
                val expectedSig = computeHmacHex(ctx, "KILL_V2|" + enBit + "|" + minEp + "|" + bDevs + "|" + bKeys, 32)
                if (expectedSig.equals(sig, ignoreCase = true)) {
                    if (enBit == 0) return true
                    if (keyEpoch < 200 && keyEpoch in 1 until minEp) return true
                    if (normMyDev.isNotEmpty() && bDevs.split(",").any { val d = it.trim(); d.isNotEmpty() && (d == normMyDev || d == normMyDevCompact) }) return true
                    if (normKey.isNotEmpty() && bKeys.split(",").any { val k = it.trim(); k.isNotEmpty() && k == normKey }) return true
                }
            }
        }
        // Enforce 12-hour signed heartbeat lease if the user has been running online without any control server response
        if (activeCtx != null) {
            try {
                val sp = activeCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE)
                val lastHbMs = sp.getLong("jdrv_ctrl_hb_ms", 0L)
                val lastHbSig = sp.getString("jdrv_ctrl_hb_sig", "") ?: ""
                if (lastHbMs > 1700000000000L) {
                    val expSig = computeHmacHex(ctx, "CTRL_HB|" + lastHbMs, 24)
                    if (!expSig.equals(lastHbSig, ignoreCase = true)) return true
                    val nowMs = trustedNowMs(activeCtx)
                    val rtNow = SystemClock.elapsedRealtime()
                    val rtHb = lastCtrlHandshakeElapsedMs.get()
                    if (nowMs - lastHbMs > HEARTBEAT_MAX_ONLINE_TTL_MS && (rtHb == 0L || rtNow - rtHb > HEARTBEAT_MAX_ONLINE_TTL_MS)) {
                        if (consecutiveSelectiveBlocks.get() >= 10L) {
                            DiagnosticLogger.logWarn("KillGuard", "KILL_LOCKED reason=HB_TTL_BLOCKS_${consecutiveSelectiveBlocks.get()}")
                            return true
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        return false
    }

    @JvmStatic
    fun recordRemoteControlSuccess(ctx: Context?) {
        consecutiveSelectiveBlocks.set(0L)
        lastCtrlHandshakeElapsedMs.set(SystemClock.elapsedRealtime())
        val activeCtx = resolveSafeContext(ctx) ?: return
        try {
            val nowMs = trustedNowMs(activeCtx)
            val sig = computeHmacHex(activeCtx, "CTRL_HB|" + nowMs, 24)
            activeCtx.getSharedPreferences("sanedhook_settings", Context.MODE_PRIVATE).edit()
                .putLong("jdrv_ctrl_hb_ms", nowMs)
                .putString("jdrv_ctrl_hb_sig", sig)
                .commit()
        } catch (_: Throwable) {}
    }

    @JvmStatic
    fun recordRemoteControlSignatureTamper(ctx: Context?) {
        remoteSignatureSpoofDetected = true
        saveImmortalKillState(ctx, false, 999, "", "", "⛔ تم إيقاف التطبيق بسبب التلاعب باستجابة الخادم", "⛔ App disabled due to server response tampering")
    }

    @JvmStatic
    fun recordRemoteControlAllUnreachable(ctx: Context?) {
        val netNow = fetchLiveNetworkTimeSync(ctx)
        if (netNow > 1700000000000L) {
            consecutiveSelectiveBlocks.incrementAndGet()
        }
    }

    // =========================================================================
    // ASYMMETRIC ECDSA P-256 PUBLIC-KEY VERIFIER (PUBLIC KEY ONLY — NO SIGNING POSSIBLE)
    // =========================================================================
    private const val EC_PUBLIC_KEY_SPKI_B64 = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEDX/yv/hCPRoqC7HJ1e2ZHA2CTsD7Wa0dxsacKSDTu/yIIXSUFT7VTvDdB7W/SlFhY/d05K707Kf2EO8A9yuRIg=="

    private fun decodeBase32KeyV2(keyStr: String): ByteArray? {
        var clean = keyStr.trim().uppercase(Locale.US).replace(" ", "")
        if (!clean.startsWith("JDRV2-")) return null
        clean = clean.substring(6).replace("-", "")
        if (clean.length != 122) return null
        var bits = 0
        var value = 0
        val out = ByteArray(76)
        var outIdx = 0
        for (i in 0 until clean.length) {
            val idx = LIC_ALPHABET.indexOf(clean[i])
            if (idx < 0) return null
            value = (value shl 5) or idx
            bits += 5
            if (bits >= 8) {
                if (outIdx < 76) {
                    out[outIdx++] = ((value ushr (bits - 8)) and 0xFF).toByte()
                }
                bits -= 8
            }
        }
        return if (outIdx == 76) out else null
    }

    private fun raw64ToDer(raw64: ByteArray): ByteArray {
        fun encodeInt(src: ByteArray, offset: Int, len: Int): ByteArray {
            var s = offset
            val end = offset + len
            while (s < end - 1 && src[s].toInt() == 0) s++
            val needPad = (src[s].toInt() and 0x80) != 0
            val outLen = (end - s) + if (needPad) 1 else 0
            val res = ByteArray(2 + outLen)
            res[0] = 0x02
            res[1] = outLen.toByte()
            var dst = 2
            if (needPad) res[dst++] = 0x00
            System.arraycopy(src, s, res, dst, end - s)
            return res
        }
        val rDer = encodeInt(raw64, 0, 32)
        val sDer = encodeInt(raw64, 32, 32)
        val total = rDer.size + sDer.size
        val out = ByteArray(2 + total)
        out[0] = 0x30
        out[1] = total.toByte()
        System.arraycopy(rDer, 0, out, 2, rDer.size)
        System.arraycopy(sDer, 0, out, 2 + rDer.size, sDer.size)
        return out
    }

    @JvmStatic
    fun verifyEcPublicSignature(data: ByteArray, derSig: ByteArray): Boolean {
        return try {
            val pubBytes = Base64.decode(EC_PUBLIC_KEY_SPKI_B64, Base64.DEFAULT)
            val kf = KeyFactory.getInstance("EC")
            val pubKey = kf.generatePublic(X509EncodedKeySpec(pubBytes))
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initVerify(pubKey)
            sig.update(data)
            sig.verify(derSig)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun verifyAsymmetricLicenseKey(rawKey: String): ByteArray? {
        val raw76 = decodeBase32KeyV2(rawKey) ?: return null
        val plain12 = raw76.copyOfRange(0, 12)
        val sig64 = raw76.copyOfRange(12, 76)
        return if (verifyEcPublicSignature(plain12, raw64ToDer(sig64))) plain12 else null
    }

    @JvmStatic
    fun verifyAsymmetricRemoteSig(canonical: String, sigEcB64: String): Boolean {
        if (sigEcB64.isBlank()) return false
        return try {
            val derSig = Base64.decode(sigEcB64, Base64.DEFAULT)
            verifyEcPublicSignature(canonical.toByteArray(Charsets.UTF_8), derSig)
        } catch (_: Throwable) {
            false
        }
    }

}
