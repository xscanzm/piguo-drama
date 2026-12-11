# Keep kotlinx.serialization, core models, Media3 UI & OkHttp rules
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep @kotlinx.serialization.Serializable class io.github.hongguo.mobile.** { *; }
-keepclassmembers class io.github.hongguo.mobile.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers,includedescriptorclasses class io.github.hongguo.mobile.**$$serializer { *; }
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep class androidx.media3.ui.PlayerView { <init>(...); }
-keep class androidx.media3.ui.AspectRatioFrameLayout { <init>(...); }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.**
