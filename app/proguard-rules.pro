# Room
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-dontwarn androidx.room.paging.**

# Модели Room-таблиц: имена полей сохраняем, чтобы миграции были предсказуемыми
-keep class ru.bothub.fire.data.db.** { *; }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-keepnamesource okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Firebase
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**
-keep class com.google.android.gms.** { *; }

# Мост WebView: методы помечены @JavascriptInterface
-keepclassmembers class ru.bothub.fire.web.FireBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Модели и служебные классы, к которым обращается код по имени
-keep class ru.bothub.fire.data.model.** { *; }

# kotlinx.coroutines
-dontwarn kotlinx.coroutines.**
