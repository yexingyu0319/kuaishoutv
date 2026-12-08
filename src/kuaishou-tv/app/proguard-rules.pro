# Keep OkHttp / Media3 internals used reflectively
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class androidx.media3.** { *; }
-keep class com.kstv.player.data.** { *; }