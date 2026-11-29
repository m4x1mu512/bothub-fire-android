package ru.bothub.fire.sync

import android.content.Context
import androidx.core.content.edit
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.App
import ru.bothub.fire.auth.FirebaseController
import ru.bothub.fire.auth.await
import ru.bothub.fire.data.model.AlertCondition
import ru.bothub.fire.data.model.PriceAlert

/**
 * Синхронизация данных между устройствами через Firebase Realtime Database.
 *
 * В облаке хранятся два набора: оповещения и список наблюдения.
 * Путь: `users/{uid}/alerts/{alertId}` и `users/{uid}/watchlist/{symbolKey}`.
 *
 * Конфликты разрешаются по метке времени: у каждой записи есть `updatedAt`,
 * побеждает более свежая версия. Без входа синхронизация просто не работает —
 * локальные данные при этом остаются нетронутыми.
 */
class SyncManager(private val context: Context) {

    private val firebase = FirebaseController(context)
    private val prefs = context.applicationContext.getSharedPreferences("fire_sync", Context.MODE_PRIVATE)

    private val uid: String? get() = firebase.auth?.currentUser?.uid

    val isEnabled: Boolean get() = firebase.configured && uid != null

    private fun ref(path: String): DatabaseReference? {
        val user = uid ?: return null
        return firebase.database?.reference?.child("users")?.child(user)?.child(path)
    }

    /** Отправляет локальные изменения в облако. */
    suspend fun push(): Boolean = withContext(Dispatchers.IO) {
        val alertsRef = ref("alerts") ?: return@withContext false
        val watchRef = ref("watchlist") ?: return@withContext false
        val app = context.applicationContext as? App ?: return@withContext false
        val container = app.container

        runCatching {
            val alerts = container.alerts.all()
            val map = HashMap<String, Any>()
            alerts.forEach { alert ->
                val updatedAt = touch(alert.id)
                map[alert.id] = hashMapOf(
                    "symbolKey" to alert.symbolKey,
                    "symbolName" to alert.symbolName,
                    "condition" to alert.condition.name,
                    "targetPrice" to alert.targetPrice,
                    "changePct" to (alert.changePct ?: 0.0),
                    "enabled" to alert.enabled,
                    "repeat" to alert.repeat,
                    "note" to (alert.note ?: ""),
                    "createdAt" to alert.createdAt,
                    "lastTriggeredAt" to (alert.lastTriggeredAt ?: 0L),
                    "updatedAt" to updatedAt
                )
            }
            alertsRef.setValue(map).await()

            val watch = container.market.watchlist()
            val watchMap = HashMap<String, Any>()
            watch.forEach { item ->
                watchMap[item.symbolKey] = hashMapOf(
                    "symbolName" to item.symbolName,
                    "addedAt" to item.addedAt
                )
            }
            watchRef.setValue(watchMap).await()
        }.isSuccess
    }

    /** Забирает облачные изменения, которых ещё нет на устройстве. */
    suspend fun pull(): Boolean = withContext(Dispatchers.IO) {
        val alertsRef = ref("alerts") ?: return@withContext false
        val watchRef = ref("watchlist") ?: return@withContext false
        val app = context.applicationContext as? App ?: return@withContext false
        val container = app.container

        runCatching {
            val snapshot: DataSnapshot = alertsRef.get().await()
            val remote = snapshot.value as? Map<*, *> ?: emptyMap<Any, Any>()
            remote.forEach { (key, raw) ->
                val id = key.toString()
                val map = raw as? Map<*, *> ?: return@forEach
                val updatedAt = (map["updatedAt"] as? Number)?.toLong() ?: 0L
                if (updatedAt <= localStamp(id)) return@forEach
                val alert = PriceAlert(
                    id = id,
                    symbolKey = map["symbolKey"]?.toString().orEmpty(),
                    symbolName = map["symbolName"]?.toString().orEmpty(),
                    condition = runCatching {
                        AlertCondition.valueOf(map["condition"]?.toString().orEmpty())
                    }.getOrDefault(AlertCondition.ABOVE),
                    targetPrice = (map["targetPrice"] as? Number)?.toDouble() ?: 0.0,
                    changePct = (map["changePct"] as? Number)?.toDouble(),
                    enabled = map["enabled"] as? Boolean ?: true,
                    repeat = map["repeat"] as? Boolean ?: false,
                    note = map["note"]?.toString()?.ifBlank { null },
                    createdAt = (map["createdAt"] as? Number)?.toLong() ?: System.currentTimeMillis(),
                    lastTriggeredAt = (map["lastTriggeredAt"] as? Number)?.toLong()?.takeIf { it > 0 }
                )
                container.alerts.save(alert)
                saveStamp(id, updatedAt)
            }

            val watchSnapshot: DataSnapshot = watchRef.get().await()
            val watchMap = watchSnapshot.value as? Map<*, *> ?: emptyMap<Any, Any>()
            watchMap.forEach { (key, raw) ->
                val symbolKey = key.toString()
                val map = raw as? Map<*, *> ?: return@forEach
                val name = map["symbolName"]?.toString().orEmpty()
                val addedAt = (map["addedAt"] as? Number)?.toLong() ?: System.currentTimeMillis()
                container.market.addToWatchlist(symbolKey, name)
            }
        }.isSuccess
    }

    /** Полный цикл: сначала забираем из облака, затем отправляем своё. */
    suspend fun sync(): Boolean {
        if (!isEnabled) return false
        pull()
        val ok = push()
        val app = context.applicationContext as? App
        app?.container?.settings?.lastSyncAt = System.currentTimeMillis()
        return ok
    }

    private fun touch(id: String): Long {
        val now = System.currentTimeMillis()
        saveStamp(id, now)
        return now
    }

    private fun saveStamp(id: String, value: Long) {
        prefs.edit { putLong("stamp_$id", value) }
    }

    private fun localStamp(id: String): Long = prefs.getLong("stamp_$id", 0L)
}
