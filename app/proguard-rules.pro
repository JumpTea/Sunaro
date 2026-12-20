-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*

# kotlinx.serialization
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class io.sunaro.app.core.**$$serializer { *; }
-keep,includedescriptorclasses class io.sunaro.app.appearance.**$$serializer { *; }
-keepclassmembers class io.sunaro.app.core.** { *** Companion; }
-keepclassmembers class io.sunaro.app.appearance.** { *** Companion; }

# Jetpack Glance AppWidget & Receivers
-keep class io.sunaro.app.surface.widget.** { *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidget
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver
-keep class * implements androidx.glance.appwidget.action.ActionCallback

# Shizuku
-keep class rikka.shizuku.** { *; }

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# Vosk registers native entry points through JNA.
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }

# Desktop-only JNA window helpers are unreachable on Android.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
