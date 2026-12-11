package dev.saned.assistant

import android.content.Context
import android.content.SharedPreferences
import io.github.libxposed.api.XposedModule
import java.util.concurrent.atomic.AtomicBoolean

object DiagnosticLogger {

    @Volatile var xposedModule: XposedModule? = null
    @Volatile var cachedContext: Context? = null

    @Volatile var hookEarlyCloaker: Boolean = true
    @Volatile var hookSecCloaker: Boolean = true
    @Volatile var hookLocation: Boolean = true
    @Volatile var hookDeviceSpoofer: Boolean = true
    @Volatile var hookOrders: Boolean = true
    @Volatile var hookBootstrapLoop: Boolean = true

    private val crashHandlerInstalled = AtomicBoolean(false)

    @JvmStatic
    fun getRecentLogsBatchText(maxLines: Int = 120): String = ""

    @JvmStatic
    fun clearRamLogs() {}

    fun resolveAnyContext(): Context? {
        OrderInterceptor.appContext?.let {
            cachedContext = it
            return it
        }
        OrderInterceptor.currentActivity?.let {
            val app = it.applicationContext ?: it
            cachedContext = app
            return app
        }
        cachedContext?.let { return it }
        return try {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
            val sysCtx = atClass.getMethod("getSystemContext").invoke(currentAt) as? Context
            if (sysCtx != null) cachedContext = sysCtx
            sysCtx
        } catch (_: Throwable) { null }
    }

    fun syncHookToggles(module: XposedModule? = null, prefs: SharedPreferences? = null) {
        if (module != null) xposedModule = module
        if (prefs != null) {
            try {
                hookEarlyCloaker = prefs.getBoolean("hook_early_cloaker", true)
                hookSecCloaker = prefs.getBoolean("hook_sec_cloaker", true)
                hookLocation = prefs.getBoolean("hook_location", true)
                hookDeviceSpoofer = prefs.getBoolean("hook_device_spoofer", true)
                hookOrders = prefs.getBoolean("hook_orders", true)
                hookBootstrapLoop = prefs.getBoolean("hook_bootstrap_loop", true)
            } catch (_: Throwable) {}
        }
    }

    fun installCrashHandler(module: XposedModule? = null, phase: String = "init") {
        if (module != null) xposedModule = module
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        try {
            val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    if (PackageCloaker.isPromonThrowable(throwable) && thread.name != "main") {
                        return@setDefaultUncaughtExceptionHandler
                    }
                } catch (_: Throwable) {}
                prevHandler?.uncaughtException(thread, throwable)
            }
        } catch (_: Throwable) {}
    }

    @JvmStatic fun logStep(tag: String, msg: String) {}
    @JvmStatic fun logWarn(tag: String, msg: String) {}
    @JvmStatic fun logError(tag: String, msg: String, err: Throwable? = null) {}
    @JvmStatic fun logHook(tag: String, msg: String) {}
}
