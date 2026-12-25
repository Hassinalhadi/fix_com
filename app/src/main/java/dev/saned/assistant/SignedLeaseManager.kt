package dev.saned.assistant

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import okhttp3.CertificatePinner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object SignedLeaseManager {

    // Set your deployed Cloudflare Worker URL here (e.g. "https://jdriver-lease-server.xxx.workers.dev")
    // When empty, local ECDSA offline mode remains active until you deploy your server.
    internal const val SERVER_BASE_URL = "https://jdriver-lease-server.jdriver-pro-api.workers.dev"

    // Certificate Pinning for Cloudflare Workers (WE1 + Let's Encrypt YE2 + GTS Root R4)
    internal const val PIN_HOST = "jdriver-lease-server.jdriver-pro-api.workers.dev"
    internal const val PIN_PRIMARY_SHA256 = "sha256/kIdp6NNEd8wsugYyyIYFsi1ylMCED3hZbSR8ZFsa/A4="
    internal const val PIN_BACKUP_SHA256 = "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y="
    internal const val PIN_ROOT_SHA256 = "sha256/mEflZT5enoR1FuXLgYYGqnVEoZvmf9c2bVBpiOjYQ0c="

    private const val OFFICIAL_CERT_HEX = "3884b766498a974598f523351f43cc4a7e0dadb405d3e88218a81693efb3420f"
    private const val APP_VERSION_CODE = 311

    @Volatile var leaseActive: Boolean = false
    @Volatile var leaseServerTs: Long = 0L
    @Volatile var leaseExpMs: Long = 0L
    @Volatile var leaseFetchedRt: Long = 0L
    @Volatile var lastLeaseError: String = ""

    // Server-delivered runtime config (held in RAM only)
    @Volatile var acceptDispatchPath: String = ""
    @Volatile var holdRetryMs: Long = 250L
    @Volatile var serverAutoAcceptEnabled: Boolean = true
    @Volatile var serverAutoDeliverEnabled: Boolean = true
    @Volatile var serverFloatingMenuEnabled: Boolean = true
    @Volatile var serverZoneEnabled: Boolean = true
    @Volatile var serverFeatureMask: Int = 0x0F

    private const val LEASE_PREFS_NAME = "jdrv_lease_cache"
    private const val LEASE_PREFS_KEY = "signed_lease_v1"
    private const val OFFLINE_GRACE_MS = 6L * 60L * 60L * 1000L

    private val isRefreshing = AtomicBoolean(false)
    @Volatile private var lastAttemptRt: Long = 0L
    @Volatile private var lastRestoreKeyPair: String = ""

    private val leaseClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
        if (PIN_HOST.isNotEmpty() && PIN_PRIMARY_SHA256.isNotEmpty()) {
            val pinnerBuilder = CertificatePinner.Builder()
                .add(PIN_HOST, PIN_PRIMARY_SHA256)
            if (PIN_BACKUP_SHA256.isNotEmpty()) {
                pinnerBuilder.add(PIN_HOST, PIN_BACKUP_SHA256)
            }
            if (PIN_ROOT_SHA256.isNotEmpty()) {
                pinnerBuilder.add(PIN_HOST, PIN_ROOT_SHA256)
            }
            builder.certificatePinner(pinnerBuilder.build())
        }
        builder.build()
    }

    fun isServerEnforced(): Boolean = SERVER_BASE_URL.isNotBlank()

    fun isLeaseActive(ctx: Context?, licenseKey: String = "", deviceId: String = ""): Boolean {
        if (!isServerEnforced()) return true
        val nowRt = SystemClock.elapsedRealtime()
        if (!leaseActive && ctx != null && licenseKey.isNotBlank() && deviceId.isNotBlank()) {
            val pairKey = "${licenseKey.trim().uppercase(Locale.US)}|${deviceId.trim().uppercase(Locale.US)}"
            if (pairKey != lastRestoreKeyPair) {
                lastRestoreKeyPair = pairKey
                tryRestorePersistedLease(ctx, licenseKey, deviceId)
            }
        }
        if (leaseActive && leaseFetchedRt > 0L && leaseServerTs > 0L && leaseExpMs > leaseServerTs) {
            val elapsedSinceFetch = (nowRt - leaseFetchedRt).coerceAtLeast(0L)
            val trustedCurrentMs = leaseServerTs + elapsedSinceFetch
            if (trustedCurrentMs <= leaseExpMs) {
                // Proactive background renewal when <= 2 hours remaining
                if (leaseExpMs - trustedCurrentMs <= 7_200_000L && licenseKey.isNotEmpty() && deviceId.isNotEmpty()) {
                    refreshLeaseAsyncIfNeeded(ctx, licenseKey, deviceId)
                }
                return true
            }
            // Offline grace window: keep working for up to 6h past leaseExpMs while retrying renewal silently
            if (trustedCurrentMs <= leaseExpMs + OFFLINE_GRACE_MS) {
                if (licenseKey.isNotEmpty() && deviceId.isNotEmpty()) {
                    refreshLeaseAsyncIfNeeded(ctx, licenseKey, deviceId)
                }
                return true
            }
            // Grace period exhausted -> wipe in-memory & persisted lease
            clearInMemoryLease(ctx)
        }
        if (licenseKey.isNotEmpty() && deviceId.isNotEmpty()) {
            refreshLeaseAsyncIfNeeded(ctx, licenseKey, deviceId)
        }
        return false
    }

    fun clearInMemoryLease(ctx: Context? = null) {
        leaseActive = false
        leaseServerTs = 0L
        leaseExpMs = 0L
        leaseFetchedRt = 0L
        acceptDispatchPath = ""
        serverFeatureMask = 0
        serverAutoAcceptEnabled = false
        serverAutoDeliverEnabled = false
        serverFloatingMenuEnabled = false
        serverZoneEnabled = false
        if (ctx != null) {
            try {
                ctx.getSharedPreferences(LEASE_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().remove(LEASE_PREFS_KEY).apply()
            } catch (_: Throwable) {}
        }
    }

    private fun persistVerifiedLease(ctx: Context?, rawJson: String) {
        if (ctx == null || rawJson.isBlank()) return
        try {
            ctx.getSharedPreferences(LEASE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(LEASE_PREFS_KEY, rawJson).apply()
        } catch (_: Throwable) {}
    }

    private fun tryRestorePersistedLease(ctx: Context, licenseKey: String, deviceId: String): Boolean {
        return try {
            val raw = ctx.getSharedPreferences(LEASE_PREFS_NAME, Context.MODE_PRIVATE)
                .getString(LEASE_PREFS_KEY, "") ?: ""
            if (raw.isBlank()) return false
            val j = JSONObject(raw)
            val rKey = j.optString("license_key", "").uppercase(Locale.US)
            val rDev = j.optString("device_id", "").uppercase(Locale.US)
            val srvTs = j.optLong("server_ts", 0L)
            val expMs = j.optLong("lease_exp_ms", 0L)
            val minVer = j.optInt("min_version", 0)
            val status = j.optString("status", "")
            val encCfg = j.optString("config_enc", "")
            val sigEc = j.optString("sig_ec", "")
            val wantKey = licenseKey.trim().uppercase(Locale.US)
            val wantDev = deviceId.trim().uppercase(Locale.US)
            val nowMs = System.currentTimeMillis()
            val badRestoreReason = when {
                rKey != wantKey -> "KEY_MISMATCH"
                rDev != wantDev -> "DEV_MISMATCH"
                status != "ACTIVE" -> "STATUS_${status.ifEmpty { "UNKNOWN" }}"
                APP_VERSION_CODE < minVer -> "MIN_VER_$minVer"
                srvTs <= 1700000000000L || expMs <= srvTs -> "BAD_TS"
                nowMs > expMs + OFFLINE_GRACE_MS -> "LEASE_EXPIRED"
                else -> ""
            }
            if (badRestoreReason.isNotEmpty()) {
                DiagnosticLogger.logWarn("SignedLease", "Restore rejected: $badRestoreReason")
                clearInMemoryLease(ctx)
                return false
            }
            val canonical = "$rKey|$rDev|$srvTs|$expMs|$minVer|$status|$encCfg"
            if (sigEc.isEmpty() || !SecurityBridge.verifyAsymmetricRemoteSig(canonical, sigEc)) {
                DiagnosticLogger.logWarn("SignedLease", "Restore rejected: BAD_LEASE_SIG")
                clearInMemoryLease(ctx)
                return false
            }
            val certHex = SecurityBridge.expectedCertSha256()
                .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
            if (encCfg.isNotEmpty()) {
                val decJson = decryptRuntimeConfig(encCfg, rDev, certHex.ifEmpty { OFFICIAL_CERT_HEX }, srvTs)
                val cfgObj = JSONObject(decJson)
                val ap = cfgObj.optString("accept_path", "")
                if (ap.isNotEmpty()) acceptDispatchPath = ap
                val hr = cfgObj.optLong("hold_retry_ms", 0L)
                if (hr > 0L) holdRetryMs = hr
                serverAutoAcceptEnabled = cfgObj.optBoolean("auto_accept_enabled", true)
                serverAutoDeliverEnabled = cfgObj.optBoolean("auto_deliver_enabled", true)
                serverFloatingMenuEnabled = cfgObj.optBoolean("floating_menu_enabled", true)
                serverZoneEnabled = cfgObj.optBoolean("zone_enabled", true)
                serverFeatureMask = if (cfgObj.has("feature_mask")) cfgObj.optInt("feature_mask", 0x0F) else 0x0F
            }
            leaseServerTs = nowMs.coerceAtLeast(srvTs)
            leaseExpMs = expMs
            leaseFetchedRt = SystemClock.elapsedRealtime()
            leaseActive = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshLeaseAsyncIfNeeded(ctx: Context?, licenseKey: String, deviceId: String) {
        if (!isServerEnforced()) return
        val nowRt = SystemClock.elapsedRealtime()
        if (nowRt - lastAttemptRt < 30_000L) return
        if (!isRefreshing.compareAndSet(false, true)) return
        lastAttemptRt = nowRt
        Thread {
            try {
                refreshLeaseSync(ctx, licenseKey, deviceId)
            } catch (_: Throwable) {
            } finally {
                isRefreshing.set(false)
            }
        }.apply {
            isDaemon = true
            name = "JDrv-Lease"
            start()
        }
    }

    fun refreshLeaseSync(ctx: Context?, licenseKey: String, deviceId: String): Boolean {
        if (!isServerEnforced()) return true
        if (licenseKey.isBlank()) {
            lastLeaseError = "EMPTY_KEY"
            DiagnosticLogger.logWarn("SignedLease", "Lease check failed: EMPTY_KEY")
            return false
        }
        if (deviceId.isBlank()) {
            lastLeaseError = "EMPTY_DEVICE_ID"
            DiagnosticLogger.logWarn("SignedLease", "Lease check failed: EMPTY_DEVICE_ID")
            return false
        }
        if (!SecurityBridge.isEnvironmentSafe()) {
            lastLeaseError = "ENV_UNSAFE"
            DiagnosticLogger.logWarn("SignedLease", "Lease check failed: ENV_UNSAFE")
            clearInMemoryLease(ctx)
            return false
        }
        return try {
            val certHex = SecurityBridge.expectedCertSha256()
                .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
            val reqNonceBytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(reqNonceBytes)
            val reqNonce = reqNonceBytes.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
            val payload = JSONObject().apply {
                put("license_key", licenseKey.trim().uppercase(Locale.US))
                put("device_id", deviceId.trim().uppercase(Locale.US))
                put("cert_sha256", certHex.ifEmpty { OFFICIAL_CERT_HEX })
                put("app_version", APP_VERSION_CODE)
                put("nonce", reqNonce)
            }.toString()

            val url = "${SERVER_BASE_URL.trimEnd('/')}/v1/lease"
            val req = Request.Builder()
                .url(url)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            leaseClient.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string() ?: ""
                if (!resp.isSuccessful || bodyStr.isEmpty()) {
                    lastLeaseError = try { JSONObject(bodyStr).optString("error", "HTTP_${resp.code}") } catch (_: Throwable) { "HTTP_${resp.code}" }
                    DiagnosticLogger.logWarn("SignedLease", "Lease HTTP error: code=${resp.code}, err=$lastLeaseError")
                    if (resp.code == 403) clearInMemoryLease(ctx)
                    return@use false
                }
                val j = JSONObject(bodyStr)
                if (!j.optBoolean("ok", false)) {
                    lastLeaseError = j.optString("error", "REJECTED")
                    DiagnosticLogger.logWarn("SignedLease", "Lease server rejected: $lastLeaseError")
                    clearInMemoryLease(ctx)
                    return@use false
                }
                val rKey = j.optString("license_key", "").uppercase(Locale.US)
                val rDev = j.optString("device_id", "").uppercase(Locale.US)
                val srvTs = j.optLong("server_ts", 0L)
                val expMs = j.optLong("lease_exp_ms", 0L)
                val minVer = j.optInt("min_version", 0)
                val status = j.optString("status", "")
                val encCfg = j.optString("config_enc", "")
                val sigEc = j.optString("sig_ec", "")
                val rNonce = j.optString("nonce", "")

                val wantKey = licenseKey.trim().uppercase(Locale.US)
                val wantDev = deviceId.trim().uppercase(Locale.US)
                val badFieldReason = when {
                    rKey != wantKey -> "KEY_MISMATCH"
                    rDev != wantDev -> "DEV_MISMATCH"
                    rNonce.isNotEmpty() && rNonce != reqNonce -> "NONCE_MISMATCH"
                    status != "ACTIVE" -> "STATUS_${status.ifEmpty { "UNKNOWN" }}"
                    APP_VERSION_CODE < minVer -> "MIN_VER_$minVer"
                    srvTs <= 1700000000000L || expMs <= srvTs -> "BAD_TS"
                    else -> ""
                }
                if (badFieldReason.isNotEmpty()) {
                    lastLeaseError = if (BuildConfig.ENABLE_LOG_SPY) badFieldReason else "DENIED"
                    DiagnosticLogger.logWarn("SignedLease", "Lease response invalid: $badFieldReason")
                    clearInMemoryLease(ctx)
                    return@use false
                }

                val canonical = "$rKey|$rDev|$srvTs|$expMs|$minVer|$status|$encCfg"
                if (sigEc.isEmpty() || !SecurityBridge.verifyAsymmetricRemoteSig(canonical, sigEc)) {
                    lastLeaseError = if (BuildConfig.ENABLE_LOG_SPY) "BAD_LEASE_SIG" else "DENIED"
                    DiagnosticLogger.logWarn("SignedLease", "Lease signature invalid: BAD_LEASE_SIG")
                    clearInMemoryLease(ctx)
                    return@use false
                }

                if (encCfg.isNotEmpty()) {
                    val decJson = decryptRuntimeConfig(encCfg, rDev, certHex.ifEmpty { OFFICIAL_CERT_HEX }, srvTs)
                    val cfgObj = JSONObject(decJson)
                    val cfgNonce = cfgObj.optString("nonce", "")
                    if (cfgNonce.isNotEmpty() && cfgNonce != reqNonce) {
                        lastLeaseError = if (BuildConfig.ENABLE_LOG_SPY) "NONCE_MISMATCH" else "DENIED"
                        clearInMemoryLease(ctx)
                        return@use false
                    }
                    val ap = cfgObj.optString("accept_path", "")
                    if (ap.isNotEmpty()) acceptDispatchPath = ap
                    val hr = cfgObj.optLong("hold_retry_ms", 0L)
                    if (hr > 0L) holdRetryMs = hr
                    serverAutoAcceptEnabled = cfgObj.optBoolean("auto_accept_enabled", true)
                    serverAutoDeliverEnabled = cfgObj.optBoolean("auto_deliver_enabled", true)
                    serverFloatingMenuEnabled = cfgObj.optBoolean("floating_menu_enabled", true)
                    serverZoneEnabled = cfgObj.optBoolean("zone_enabled", true)
                    serverFeatureMask = if (cfgObj.has("feature_mask")) cfgObj.optInt("feature_mask", 0x0F) else 0x0F
                }

                leaseServerTs = srvTs
                leaseExpMs = expMs
                leaseFetchedRt = SystemClock.elapsedRealtime()
                leaseActive = true
                lastLeaseError = ""
                persistVerifiedLease(ctx, bodyStr)
                DiagnosticLogger.logStep("SignedLease", "Lease refreshed ok (expMs=$expMs)")
                true
            }
        } catch (t: Throwable) {
            lastLeaseError = t.javaClass.simpleName
            DiagnosticLogger.logWarn("SignedLease", "Lease refresh exception: $lastLeaseError")
            false
        }
    }

    private fun decryptRuntimeConfig(encB64: String, deviceId: String, certHex: String, serverTs: Long): String {
        val encBytes = Base64.decode(encB64, Base64.DEFAULT)
        val seed = "JDRV_LEASE_V1|$deviceId|$certHex|$serverTs".toByteArray(Charsets.UTF_8)
        val keyHash = MessageDigest.getInstance("SHA-256").digest(seed)
        val plain = ByteArray(encBytes.size)
        for (i in encBytes.indices) {
            plain[i] = (encBytes[i].toInt() xor (keyHash[i % keyHash.size].toInt() and 0xFF)).toByte()
        }
        return String(plain, Charsets.UTF_8)
    }
}
