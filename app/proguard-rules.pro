# Aggressive R8 Obfuscation for J-Driver

-repackageclasses 'o'

-allowaccessmodification

-overloadaggressively

-renamesourcefileattribute SourceFile

-dontwarn okhttp3.**

-dontwarn okio.**

-dontwarn javax.annotation.**

-dontwarn org.conscrypt.**

-dontwarn kotlinx.coroutines.**

-dontwarn com.google.crypto.tink.**

-dontwarn androidx.security.crypto.**



# Keep Tink & AndroidX Security Crypto protobuf/keyset classes intact for EncryptedSharedPreferences reflection

-keep class com.google.crypto.tink.** { *; }

-keep interface com.google.crypto.tink.** { *; }

-keep class androidx.security.crypto.** { *; }

-keep interface androidx.security.crypto.** { *; }



-keepattributes JavascriptInterface

-keepclassmembers class * {

    @android.webkit.JavascriptInterface &lt;methods&gt;;

}



-keep public class dev.saned.assistant.HookEntry {

    public &lt;init&gt;(...);

    public void onModuleLoaded(...);

    public void onPackageLoaded(...);

    public void onPackageReady(...);

    public void onSystemServerLoaded(...);

}

-keep public class dev.saned.assistant.ui.MainActivity {

    public &lt;init&gt;();

}

-keep public class dev.saned.assistant.SanedReceiver {

    public &lt;init&gt;();

    public void onReceive(android.content.Context, android.content.Intent);

}

-keep public class io.github.libxposed.service.XposedProvider {

    public &lt;init&gt;();

    public boolean onCreate();

    public android.os.Bundle call(java.lang.String, java.lang.String, android.os.Bundle);

    public android.database.Cursor query(...);

    public java.lang.String getType(android.net.Uri);

    public android.net.Uri insert(android.net.Uri, android.content.ContentValues);

    public int delete(android.net.Uri, java.lang.String, java.lang.String[]);

    public int update(android.net.Uri, android.content.ContentValues, java.lang.String, java.lang.String[]);

}

-keep class io.github.libxposed.api.** { *; }

-keep interface io.github.libxposed.api.** { *; }



-obfuscationdictionary obf-dictionary.txt

-classobfuscationdictionary obf-dictionary.txt

-packageobfuscationdictionary obf-dictionary.txt

-keep class dev.saned.assistant.SecurityBridge {

    public static native &lt;methods&gt;;

}



# Strip all diagnostic & android.util.Log calls + their string literals from release DEX

-assumenosideeffects class android.util.Log {

    public static boolean isLoggable(java.lang.String, int);

    public static int v(...);

    public static int d(...);

    public static int i(...);

    public static int w(...);

    public static int e(...);

    public static int wtf(...);

}

-assumenosideeffects class dev.saned.assistant.DiagnosticLogger {

    public static void logStep(...);

    public static void logWarn(...);

    public static void logError(...);

    public static void logHook(...);

}

# Strip Kotlin parameter-name check strings from release DEX

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {

    public static void checkNotNullParameter(...);

    public static void checkExpressionValueIsNotNull(...);

    public static void checkReturnedValueIsNotNull(...);

    public static void checkFieldIsNotNull(...);

}

