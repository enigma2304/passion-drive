# Passion Drive ProGuard / R8 Keep Rules

# Preserve source file & line numbers for crash diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Core domain & telemetry models (shared contracts & serialization DTOs)
-keep class com.passiondrive.app.core.model.** { *; }
-keep class com.passiondrive.app.telemetry.** { *; }

# Android platform entry points
-keep public class com.passiondrive.app.PassionDriveApp { *; }
-keep public class com.passiondrive.app.MainActivity { *; }
-keep public class com.passiondrive.app.platform.MediaProjectionConsentActivity { *; }
-keep public class com.passiondrive.app.platform.PassionDriveForegroundService { *; }
-keep public class com.passiondrive.app.platform.PassionAccessibilityService { *; }
-keep public class com.passiondrive.app.platform.PassionQuickSettingsTile { *; }
-keep public class com.passiondrive.app.widget.PassionDriveWidgetProvider { *; }

# Keep subclasses of Android AccessibilityService, TileService, and AppWidgetProvider
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.service.quicksettings.TileService
-keep public class * extends android.appwidget.AppWidgetProvider

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.passiondrive.app.**$$serializer { *; }
-keepclassmembers class com.passiondrive.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.passiondrive.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Google Tink (via androidx.security:security-crypto) compile-only ErrorProne annotations
-dontwarn com.google.errorprone.annotations.**
