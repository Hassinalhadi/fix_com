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

internal fun OrderInterceptor.reconstructEngineMasterKey(): ByteArray {
    return SecurityBridge.deriveMasterKey(appContext ?: currentActivity)
}

internal fun OrderInterceptor.reconstructExpectedCertSha256(): ByteArray {
    return SecurityBridge.expectedCertSha256()
}

internal fun OrderInterceptor.verifyOfficialModuleApkSignature(): Boolean {
    val cached = cachedApkSigVerified
    if (cached != 0) return cached == 1
    val ctx = appContext ?: currentActivity ?: return true
    try {
        @Suppress("DEPRECATION")
        val pkgInfo = ctx.packageManager.getPackageInfo("dev.jing.sanedhook", android.content.pm.PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        val sigs = pkgInfo.signatures
        if (sigs != null && sigs.isNotEmpty() && sigs[0] != null) {
            val actualDigest = java.security.MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray())
            val expectedDigest = reconstructExpectedCertSha256()
            val ok = java.security.MessageDigest.isEqual(actualDigest, expectedDigest)
            cachedApkSigVerified = if (ok) 1 else -1
            return ok
        }
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        // Module is embedded in non-root integrated mode without standalone package installed
        cachedApkSigVerified = 1
        return true
    } catch (_: Throwable) {}
    return true
}

internal fun OrderInterceptor.computeEngineDeviceHashInt(deviceId: String): Int {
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

internal fun OrderInterceptor.decodeEngineBase32Key(keyStr: String): ByteArray? {
    var clean = keyStr.trim().uppercase(Locale.US).replace(" ", "")
    if (clean.startsWith("JDRV-")) clean = clean.substring(5)
    clean = clean.replace("-", "")
    if (clean.length != 32) return null
    var bits = 0
    var value = 0
    val out = ByteArray(20)
    var outIdx = 0
    for (i in 0 until clean.length) {
        val idx = ENGINE_LIC_ALPHABET.indexOf(clean[i])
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

internal fun OrderInterceptor.verifyCryptographicKeyAndTokenInEngine(): Boolean {
    val rawKey = jdrvLicKey.trim().uppercase(Locale.US).replace(" ", "")
    if (rawKey.isEmpty()) return false
    val devId = jdrvHwDeviceId.trim().uppercase(Locale.US)
    val minEp = jdrvRemoteMinEpoch
    val blkDevs = jdrvRemoteBlockedDevsCsv
    val blkKeys = jdrvRemoteBlockedKeysCsv
    val sigTok = jdrvLicTokenSig
    val stateSnapshot = "$rawKey|$devId|$jdrvLicExpiryMs|$jdrvLicFeatureMask|$jdrvLicEpoch|$minEp|$blkDevs|$blkKeys|$sigTok"
    if (stateSnapshot == cachedCryptoCacheKey) {
        return cachedCryptoValid
    }

    val valid = try {
        if (blkDevs.isNotEmpty() && devId.isNotEmpty()) {
            val setDevs = blkDevs.split(",").map { it.trim().uppercase(Locale.US) }.toSet()
            if (setDevs.contains(devId) || setDevs.contains(devId.replace("-", ""))) {
                cachedCryptoCacheKey = stateSnapshot
                cachedCryptoValid = false
                return false
            }
        }
        if (blkKeys.isNotEmpty()) {
            val setKeys = blkKeys.split(",").map { it.trim().uppercase(Locale.US) }.toSet()
            if (setKeys.contains(rawKey)) {
                cachedCryptoCacheKey = stateSnapshot
                cachedCryptoValid = false
                return false
            }
        }

        val plain12: ByteArray?
        val tag6: ByteArray
        if (rawKey.startsWith("JDRV2-")) {
            plain12 = SecurityBridge.verifyAsymmetricLicenseKey(rawKey)
            tag6 = java.security.MessageDigest.getInstance("SHA-256")
                .digest(rawKey.toByteArray(Charsets.UTF_8))
                .copyOfRange(0, 6)
        } else {
            val ctxForTrial = appContext ?: currentActivity
            if (!SecurityBridge.isOneDayTrialKey(ctxForTrial, rawKey, devId)) {
                plain12 = null
                tag6 = ByteArray(6)
            } else {
                val decoded = decodeEngineBase32Key(rawKey)
                if (decoded == null) {
                    plain12 = null
                    tag6 = ByteArray(6)
                } else {
                    val mk = reconstructEngineMasterKey()
                    val enc12 = decoded.copyOfRange(0, 12)
                    val nonce2 = decoded.copyOfRange(12, 14)
                    tag6 = decoded.copyOfRange(14, 20)
                    val mac = javax.crypto.Mac.getInstance("HmacSHA256")
                    mac.init(javax.crypto.spec.SecretKeySpec(mk, "HmacSHA256"))
                    mac.update(enc12)
                    mac.update(nonce2)
                    val expectedTag = mac.doFinal().copyOfRange(0, 6)
                    if (!java.security.MessageDigest.isEqual(tag6, expectedTag)) {
                        plain12 = null
                    } else {
                        val sha = java.security.MessageDigest.getInstance("SHA-256")
                        sha.update(mk)
                        sha.update(nonce2)
                        val stream = sha.digest()
                        plain12 = ByteArray(12) { i -> (enc12[i].toInt() xor stream[i].toInt()).toByte() }
                    }
                }
            }
        }
        if (plain12 == null) {
            false
        } else {
            val devHash = ((plain12[0].toInt() and 0xFF) shl 24) or
                ((plain12[1].toInt() and 0xFF) shl 16) or
                ((plain12[2].toInt() and 0xFF) shl 8) or
                (plain12[3].toInt() and 0xFF)
            val keyEpoch = plain12[8].toInt() and 0xFF
            val featureMask = plain12[9].toInt() and 0xFF
            val magic = ((plain12[10].toInt() and 0xFF) shl 8) or (plain12[11].toInt() and 0xFF)

            if (magic != 0x4A44 || (keyEpoch < 200 && keyEpoch < minEp)) {
                false
            } else if (devHash != 0 && devId.isNotEmpty() && devHash != computeEngineDeviceHashInt(devId)) {
                false
            } else {
                // Enforce authentic featureMask & epoch decrypted directly from key
                val expCode = ((plain12[4].toInt() and 0xFF) shl 24) or
            ((plain12[5].toInt() and 0xFF) shl 16) or
            ((plain12[6].toInt() and 0xFF) shl 8) or
            (plain12[7].toInt() and 0xFF)
        if (expCode == -1) {
            jdrvLicExpiryMs = 0L
            jdrvLicFeatureMask = featureMask
            jdrvLicEpoch = keyEpoch
            jdrvEngineMagic = 0x4A44
            true
        } else if ((expCode and -0x80000000) == 0) {
            val absExpMs = (expCode.toLong() and 0xFFFFFFFFL) * 60_000L
            jdrvLicExpiryMs = absExpMs
            jdrvLicFeatureMask = featureMask
            jdrvLicEpoch = keyEpoch
            jdrvEngineMagic = 0x4A44
            SecurityBridge.trustedNowMs(appContext ?: currentActivity) <= absExpMs
        } else {
            val durMins = (expCode and 0x7FFFFFFF).toLong()
            if (jdrvLicExpiryMs <= 0L && durMins > 0L) {
                val actCtx = appContext ?: currentActivity
                val tagHex = tag6.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
                val firstAct = if (actCtx != null) SecurityBridge.readEarliestVerifiedActivationMs(actCtx, tagHex, devId) else 0L
                val baseAct = if (firstAct > 1700000000000L) firstAct else System.currentTimeMillis()
                jdrvLicExpiryMs = baseAct + durMins * 60_000L
            }
            if (jdrvLicExpiryMs <= 0L) {
                false
            } else {
                jdrvLicFeatureMask = featureMask
                jdrvLicEpoch = keyEpoch
                jdrvEngineMagic = 0x4A44
                SecurityBridge.trustedNowMs(appContext ?: currentActivity) <= jdrvLicExpiryMs
            }
        }
            }
        }
    } catch (_: Throwable) {
        false
    }

    cachedCryptoCacheKey = stateSnapshot
    cachedCryptoValid = valid
    return valid
}

internal fun OrderInterceptor.verifyRemoteControlSignatureInEngine(json: JSONObject): Boolean {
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
        return SecurityBridge.verifyAsymmetricRemoteSig(canonical, sigEc)
    }
    val mk = reconstructEngineMasterKey()
    val mac = javax.crypto.Mac.getInstance("HmacSHA256")
    mac.init(javax.crypto.spec.SecretKeySpec(mk, "HmacSHA256"))
    val fullHex = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
        .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    return fullHex.take(32) == sig
}

fun OrderInterceptor.isLicenseActiveInsideSaned(forceRefresh: Boolean = false): Boolean {
    val nowRt = SystemClock.elapsedRealtime()
    if (!forceRefresh && cachedLicenseOk && (nowRt - lastLicenseVerifyRealtime) in 0L..8_000L) {
        if (jdrvLicExpiryMs <= 0L || System.currentTimeMillis() < jdrvLicExpiryMs) {
            return true
        }
    }
    val res = computeLicenseActiveInsideSanedSlow()
    cachedLicenseOk = res
    lastLicenseVerifyRealtime = nowRt
    return res
}

@Volatile internal var lastLocalGuardFailReason: String = ""

internal fun OrderInterceptor.computeLicenseActiveInsideSanedSlow(): Boolean {
    val ctx = appContext ?: currentActivity
    if (!jdrvRemoteAppEnabled) { lastLocalGuardFailReason = "REMOTE_DISABLED"; return false }
    if (!verifyOfficialModuleApkSignature()) { lastLocalGuardFailReason = "APK_SIG_FAIL"; return false }
    if (SecurityBridge.isImmortalKillLocked(ctx, jdrvHwDeviceId, jdrvLicKey, jdrvLicEpoch)) { lastLocalGuardFailReason = "KILL_LOCKED"; return false }
    if (!jdrvLicActive || jdrvEngineMagic != 0x4A44 || jdrvLicKey.isBlank()) { lastLocalGuardFailReason = "STATE_INVALID(act=$jdrvLicActive,mag=$jdrvEngineMagic)"; return false }
    if (jdrvLicExpiryMs > 0L && !SecurityBridge.isAutoTimeEnabled(ctx)) { lastLocalGuardFailReason = "AUTO_TIME_OFF"; return false }
    val nowMs = SecurityBridge.trustedNowMs(ctx)
    if (jdrvLicEpoch == 1 && jdrvTrialLedgerEntry.isNotEmpty() && SecurityBridge.isOneDayTrialKey(ctx, jdrvLicKey, jdrvHwDeviceId)) {
        val savedTrialTs = jdrvTrialLedgerEntry.split("|").getOrNull(2)?.toLongOrNull() ?: 0L
        if (savedTrialTs == 1700000000001L) { lastLocalGuardFailReason = "TRIAL_LOCKED"; return false }
        if (savedTrialTs > 1700000000000L && nowMs > savedTrialTs + 1440L * 60_000L) { lastLocalGuardFailReason = "TRIAL_EXPIRED"; return false }
    }
    if (jdrvLicExpiryMs > 0L && nowMs > jdrvLicExpiryMs) { lastLocalGuardFailReason = "KEY_EXPIRED"; return false }
    if (!SignedLeaseManager.isLeaseActive(ctx, jdrvLicKey, jdrvHwDeviceId)) { lastLocalGuardFailReason = "LEASE_INACTIVE(${SignedLeaseManager.lastLeaseError.ifEmpty { "NONE" }})"; return false }
    val ok = verifyCryptographicKeyAndTokenInEngine()
    if (!ok) { lastLocalGuardFailReason = "CRYPTO_VERIFY_FAIL"; return false }
    lastLocalGuardFailReason = ""
    if (jdrvLicExpiryMs > 0L) {
        val remMs = jdrvLicExpiryMs - nowMs
        if (remMs in 1L..86_400_000L && lastWarnedExpiryMsInSaned != jdrvLicExpiryMs) {
            lastWarnedExpiryMsInSaned = jdrvLicExpiryMs
            if (ctx != null) {
                NotificationHelper.showLicenseExpiryWarningNotification(ctx, jdrvLicExpiryMs, remMs)
            }
        }
    }
    return true
}

fun OrderInterceptor.isAutoAcceptFeatureAllowed(): Boolean =
    isLicenseActiveInsideSaned() && jdrvRemoteAutoAccept && SignedLeaseManager.serverAutoAcceptEnabled &&
        ((jdrvLicFeatureMask and SignedLeaseManager.serverFeatureMask) and 1) != 0

fun OrderInterceptor.isDeliverOrderFeatureAllowed(): Boolean =
    isLicenseActiveInsideSaned() && jdrvRemoteDeliverOrder && SignedLeaseManager.serverAutoDeliverEnabled &&
        ((jdrvLicFeatureMask and SignedLeaseManager.serverFeatureMask) and 2) != 0

fun OrderInterceptor.isFloatingMenuFeatureAllowed(): Boolean =
    isLicenseActiveInsideSaned() && jdrvRemoteFloatingMenu && SignedLeaseManager.serverFloatingMenuEnabled &&
        ((jdrvLicFeatureMask and SignedLeaseManager.serverFeatureMask) and 4) != 0

fun OrderInterceptor.isAndroidIdFeatureAllowed(): Boolean =
    isLicenseActiveInsideSaned() && jdrvRemoteAndroidId &&
        ((jdrvLicFeatureMask and SignedLeaseManager.serverFeatureMask) and 8) != 0

fun OrderInterceptor.isZoneFeatureAllowed(): Boolean =
    isLicenseActiveInsideSaned() && SignedLeaseManager.serverZoneEnabled &&
        ((jdrvLicFeatureMask and SignedLeaseManager.serverFeatureMask) and 1) != 0

internal fun OrderInterceptor.checkRemoteKillSwitchFromSaned() {
    val nowRt = SystemClock.elapsedRealtime()
    if (nowRt - lastRemoteCtrlCheckRealtime < 45_000L) return
    lastRemoteCtrlCheckRealtime = nowRt
    CoroutineScope(Dispatchers.IO).launch {
        val urls = SecurityBridge.getRemoteControlUrls(appContext ?: currentActivity)
        var anyReached = false
        for (u in urls) {
            try {
                val req = Request.Builder()
                    .url("$u?t=${System.currentTimeMillis()}")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()
                val resp = httpClient.newCall(req).execute()
                val code = resp.code
                val body = resp.body?.string() ?: ""
                resp.close()
                if (code in 200..299 && body.trim().startsWith("{")) {
                    val json = JSONObject(body)
                    if (verifyRemoteControlSignatureInEngine(json)) {
                        val bDevs = mutableListOf<String>()
                        val devArr = json.optJSONArray("blocked_devices")
                        if (devArr != null) {
                            for (i in 0 until devArr.length()) {
                                val s = devArr.optString(i, "").trim().uppercase(Locale.US)
                                if (s.isNotEmpty()) bDevs.add(s)
                            }
                        }
                        val bKeys = mutableListOf<String>()
                        val keyArr = json.optJSONArray("blocked_keys")
                        if (keyArr != null) {
                            for (i in 0 until keyArr.length()) {
                                val s = keyArr.optString(i, "").trim().uppercase(Locale.US)
                                if (s.isNotEmpty()) bKeys.add(s)
                            }
                        }
                        jdrvRemoteAppEnabled = json.optBoolean("app_enabled", true)
                        jdrvRemoteAutoAccept = json.optBoolean("allow_auto_accept", true)
                        jdrvRemoteDeliverOrder = json.optBoolean("allow_deliver_order", true)
                        jdrvRemoteFloatingMenu = json.optBoolean("allow_floating_menu", true)
                        jdrvRemoteAndroidId = json.optBoolean("allow_android_id", true)
                        jdrvRemoteMinEpoch = json.optInt("min_key_epoch", 1)
                        jdrvRemoteBlockedDevsCsv = bDevs.joinToString(",")
                        jdrvRemoteBlockedKeysCsv = bKeys.joinToString(",")
                        jdrvRemoteMsgAr = json.optString("kill_message_ar", "")
                        jdrvRemoteMsgEn = json.optString("kill_message_en", "")
                        anyReached = true
                        SecurityBridge.recordRemoteControlSuccess(appContext ?: currentActivity)
                        SecurityBridge.saveImmortalKillState(
                            appContext ?: currentActivity,
                            jdrvRemoteAppEnabled,
                            jdrvRemoteMinEpoch,
                            jdrvRemoteBlockedDevsCsv,
                            jdrvRemoteBlockedKeysCsv,
                            jdrvRemoteMsgAr,
                            jdrvRemoteMsgEn
                        )
                        if (!isDeliverOrderFeatureAllowed()) {
                            LocationEngine.isFakeLocationEnabled = false
                            LocationEngine.isTripSimulationActive = false
                        }
                        break
                    } else {
                        anyReached = true
                        jdrvRemoteAppEnabled = false
                        SecurityBridge.recordRemoteControlSignatureTamper(appContext ?: currentActivity)
                        break
                    }
                } else if (code == 404) {
                    anyReached = true
                    SecurityBridge.recordRemoteControlSuccess(appContext ?: currentActivity)
                }
            } catch (_: Throwable) {}
        }
        if (!anyReached) {
            SecurityBridge.recordRemoteControlAllUnreachable(appContext ?: currentActivity)
        }
    }
}
