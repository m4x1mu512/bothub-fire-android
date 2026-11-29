package ru.bothub.fire.auth

import android.app.Activity
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.gms.auth.api.identity.GoogleIdCredential
import com.google.android.gms.identity.GetGoogleIdOption
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.suspendCancellableCoroutine
import ru.bothub.fire.BuildConfig
import kotlin.coroutines.resume

/**
 * Вход через Google-аккаунт.
 *
 * Схема: Credential Manager показывает системный выбор аккаунта → id-токен
 * обменивается на credential Firebase Auth → пользователь считается
 * залогиненным, и данные синхронизируются между устройствами.
 *
 * Если Firebase не настроен (нет ключей в BuildConfig), вход недоступен —
 * приложение продолжает работать полностью офлайн.
 */
class AuthManager(private val context: Context) {

    val firebase = FirebaseController(context)

    private val credentialManager: CredentialManager by lazy { CredentialManager.create(context) }

    val currentUser: FirebaseUser? get() = firebase.auth?.currentUser

    val isSignedIn: Boolean get() = currentUser != null

    val isAvailable: Boolean get() = firebase.configured && firebase.auth != null &&
            BuildConfig.GOOGLE_CLIENT_ID.isNotBlank()

    suspend fun signIn(activity: Activity): Result<FirebaseUser> {
        val auth = firebase.auth ?: return Result.failure(
            IllegalStateException("Firebase не настроен: укажите FIREBASE_APP_ID и FIREBASE_API_KEY")
        )
        if (BuildConfig.GOOGLE_CLIENT_ID.isBlank()) {
            return Result.failure(
                IllegalStateException("Не задан GOOGLE_CLIENT_ID — окно выбора аккаунта отключено")
            )
        }
        return runCatching {
            val response = requestGoogleCredential(activity)
            val credential = response.credential
            val bundle = (credential as? androidx.credentials.CustomCredential)?.data
                ?: error("Ожидался Google-credential, получен ${credential::class.java.simpleName}")

            val googleCredential = runCatching { GoogleIdCredential.createFromBundle(bundle) }.getOrNull()
            val idToken = googleCredential?.idToken
                ?: bundle.getString("idToken")
                ?: bundle.getString("id_token")
                ?: error("В credential нет id-токена")

            val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
            val result = auth.signInWithCredential(firebaseCredential).await()
            result.user ?: error("Firebase не вернул пользователя")
        }
    }

    fun signOut() {
        firebase.auth?.signOut()
    }

    private suspend fun requestGoogleCredential(activity: Activity): GetCredentialResponse {
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(BuildConfig.GOOGLE_CLIENT_ID)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()

        return suspendCancellableCoroutine { cont ->
            credentialManager.getCredentialAsync(
                request,
                null,
                ContextCompat.getMainExecutor(activity),
                object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                    override fun onResult(result: GetCredentialResponse) {
                        cont.resume(result)
                    }

                    override fun onError(e: GetCredentialException) {
                        cont.resumeWithException(e)
                    }
                }
            )
        }
    }
}

internal suspend fun <T> com.google.android.gms.tasks.Task<T>.await(): T =
    suspendCancellableCoroutine { cont ->
        addOnCompleteListener { task ->
            if (task.isSuccessful) cont.resume(task.result)
            else cont.resumeWithException(task.exception ?: IllegalStateException("задача не выполнена"))
        }
    }
