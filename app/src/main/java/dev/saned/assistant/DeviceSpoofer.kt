package dev.saned.assistant

import android.content.ContentResolver
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.io.File

object DeviceSpoofer {

    @Volatile var isMasterRunning: Boolean = true
    @Volatile var isSpoofAndroidId: Boolean = false
    @Volatile var spoofedAndroidId: String = ""

    private var remotePrefs: SharedPreferences? = null

    fun initRemotePrefs(prefs: SharedPreferences) {
        remotePrefs = prefs
        syncFromPrefs()
        try {
            prefs.registerOnSharedPreferenceChangeListener { _, _ ->
                syncFromPrefs()
            }
        } catch (_: Throwable) {}
    }

    private fun syncFromPrefs() {
        remotePrefs?.let { p ->
            isMasterRunning = p.getBoolean("master_running", p.getBoolean("enabled", isMasterRunning))
            val sId = p.getString("spoofed_android_id", "")?.trim() ?: ""
            spoofedAndroidId = sId
            isSpoofAndroidId = sId.isNotEmpty()
        }
    }

    fun applySettingsBundle(b: Bundle) {
        isMasterRunning = b.getBoolean("master_running", b.getBoolean("enabled", isMasterRunning))
        if (b.containsKey("spoofed_android_id")) {
            val sId = b.getString("spoofed_android_id", "")?.trim() ?: ""
            spoofedAndroidId = sId
            isSpoofAndroidId = sId.isNotEmpty()
        }
    }

    fun syncSettings(resolver: ContentResolver? = null) {
        syncFromPrefs()
        try {
            val activeResolver = resolver ?: DiagnosticLogger.resolveAnyContext()?.contentResolver
            if (activeResolver != null) {
                val b = activeResolver.call(Uri.parse("content://dev.jing.sanedhook.XposedService"), "getSettings", null, null)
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
                if (json.has("spoofed_android_id")) {
                    val sId = json.optString("spoofed_android_id", "").trim()
                    spoofedAndroidId = sId
                    isSpoofAndroidId = sId.isNotEmpty()
                }
            }
        } catch (_: Throwable) {}
    }

    fun getEffectiveAndroidId(resolver: ContentResolver? = null): String {
        val clean = spoofedAndroidId.trim()
        return if (clean.isNotEmpty()) clean else "7a8b9c0d1e2f3456"
    }

    fun hook(module: XposedModule, classLoader: ClassLoader) {
        try {
            val mGetString = Settings.Secure::class.java.getDeclaredMethod(
                "getString",
                ContentResolver::class.java,
                String::class.java
            )
            module.hook(mGetString).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val key = chain.args.getOrNull(1) as? String
                    val curId = spoofedAndroidId.trim()
                    if ("android_id" == key && isMasterRunning && isSpoofAndroidId && curId.isNotEmpty() && OrderInterceptor.isAndroidIdFeatureAllowed()) {
                        return curId
                    }
                    return chain.proceed()
                }
            })
        } catch (_: Throwable) {}
    }
}
