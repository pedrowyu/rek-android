# Poise Android ProGuard Rules

# Keep JNI methods
-keepclasseswithmembers class * {
    native <methods>;
}

# Keep Kotlin coroutines
-keepclassmembers class kotlinx.coroutines.** { *; }

# Shizuku constructs the user service by reflection in a separate shell process.
# R8 must preserve its identity and both public constructors (API v13 prefers Context).
-keep class com.poise.android.rek.RekShellService {
    public <init>();
    public <init>(android.content.Context);
}
