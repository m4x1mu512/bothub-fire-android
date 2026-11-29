package ru.bothub.fire.auth

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.suspendCancellableCoroutine
import ru.bothub.fire.BuildConfig
import kotlin.coroutines.resume

/**
 * Инициализация Firebase без файла `google-services.json`.
 *
 * Ключи берутся из BuildConfig (то есть из gradle.properties, local.properties
 * или переменных окружения в CI). Если ключей нет — Firebase просто не
 * подключается: приложение продолжает работать офлайн, локальные оповещения
 * и графики не зависят от него.
 */
class FirebaseController(context: Context) {

    val configured: Boolean = BuildConfig.FIREBASE_CONFIGURED

    private val app: FirebaseApp? = runCatching {
        if (!configured) {
            null
        } else {
            val existing = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            existing ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .setDatabaseUrl(BuildConfig.FIREBASE_DATABASE_URL.ifBlank { null })
                    .build()
            )
        }
    }.getOrNull()

    val auth: FirebaseAuth? = app?.let { runCatching { FirebaseAuth.getInstance(it) }.getOrNull() }

    val database: FirebaseDatabase? = app?.let { runCatching { FirebaseDatabase.getInstance(it) }.getOrNull() }

    /** Токен для push-уведомлений; null, если Firebase не настроен. */
    suspend fun messagingToken(): String? = runCatching {
        com.google.firebase.messaging.FirebaseMessaging.getInstance().token.await()
    }.getOrNull()
}
