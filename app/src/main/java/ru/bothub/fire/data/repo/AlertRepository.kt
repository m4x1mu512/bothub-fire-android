package ru.bothub.fire.data.repo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.bothub.fire.data.db.AlertEntity
import ru.bothub.fire.data.db.AppDatabase
import ru.bothub.fire.data.model.PriceAlert
import java.util.UUID

/** Хранилище пользовательских ценовых оповещений. */
class AlertRepository(private val db: AppDatabase) {
    suspend fun all(): List<PriceAlert> = withContext(Dispatchers.IO) {
        db.alertDao().all().map { it.toModel() }
    }

    suspend fun enabled(): List<PriceAlert> = withContext(Dispatchers.IO) {
        db.alertDao().enabled().map { it.toModel() }
    }

    suspend fun bySymbol(symbolKey: String): List<PriceAlert> = withContext(Dispatchers.IO) {
        db.alertDao().bySymbol(symbolKey).map { it.toModel() }
    }

    suspend fun save(alert: PriceAlert) = withContext(Dispatchers.IO) {
        db.alertDao().upsert(AlertEntity.fromModel(alert))
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        db.alertDao().delete(id)
    }

    suspend fun markTriggered(id: String, at: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            db.alertDao().markTriggered(id, at)
        }

    /** Заменяет весь набор — используется при синхронизации с облаком. */
    suspend fun replaceAll(alerts: List<PriceAlert>) = withContext(Dispatchers.IO) {
        alerts.forEach { db.alertDao().upsert(AlertEntity.fromModel(it)) }
    }

    fun newId(): String = UUID.randomUUID().toString()
}
