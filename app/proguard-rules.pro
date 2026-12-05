# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.

# 1. General Code Hardening
-repackageclasses ''
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes SourceFile,LineNumberTable

# 2. Firebase & Firestore Protection (Prevents JSON/Serialization crashes)
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

# 3. Preserve Data Models / Firestore Entities
-keepclassmembers class * {
    @com.google.firebase.firestore.PropertyName <fields>;
    @com.google.firebase.firestore.PropertyName <methods>;
}

# 4. Android Core & Services (VPN & FileProvider must not be renamed)
-keep class * extends android.app.Service { *; }
-keep class * extends android.net.VpnService { *; }
-keep class androidx.core.content.FileProvider { *; }

# 5. Keep Entry Points & Activities
-keep class * extends android.app.Activity { *; }
-keep class * extends android.app.Application { *; }

# 6. Additional Component & Data Protection
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.content.ContentProvider { *; }
-keep class com.tension.idk.data.** { *; }
-keepclassmembers class com.tension.idk.data.** { *; }

# 7. Coroutines & Network
-keepclassmembers class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
