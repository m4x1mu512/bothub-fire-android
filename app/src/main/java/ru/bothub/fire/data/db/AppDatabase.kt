package ru.bothub.fire.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import ru.bothub.fire.data.model.AlertCondition
import ru.bothub.fire.data.model.PriceAlert

@Entity(tableName = "quotes")
data class QuoteEntity(
    @PrimaryKey val key: String,
    val price: Double,
    val changePct: Double?,
    val direction: Int,
    val currency: String?,
    val updatedAt: Long
)

@Entity(tableName = "candles", primaryKeys = ["symbolKey", "timeframe", "time"])
data class CandleEntity(
    val symbolKey: String,
    val timeframe: String,
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double
)

@Entity(tableName = "alerts")
data class AlertEntity(
    @PrimaryKey val id: String,
    val symbolKey: String,
    val symbolName: String,
    val condition: String,
    val targetPrice: Double,
    val changePct: Double?,
    val enabled: Boolean,
    val repeat: Boolean,
    val note: String?,
    val createdAt: Long,
    val lastTriggeredAt: Long?
) {
    fun toModel(): PriceAlert = PriceAlert(
        id = id,
        symbolKey = symbolKey,
        symbolName = symbolName,
        condition = runCatching { AlertCondition.valueOf(condition) }.getOrDefault(AlertCondition.ABOVE),
        targetPrice = targetPrice,
        changePct = changePct,
        enabled = enabled,
        repeat = repeat,
        note = note,
        createdAt = createdAt,
        lastTriggeredAt = lastTriggeredAt
    )

    companion object {
        fun fromModel(a: PriceAlert) = AlertEntity(
            id = a.id,
            symbolKey = a.symbolKey,
            symbolName = a.symbolName,
            condition = a.condition.name,
            targetPrice = a.targetPrice,
            changePct = a.changePct,
            enabled = a.enabled,
            repeat = a.repeat,
            note = a.note,
            createdAt = a.createdAt,
            lastTriggeredAt = a.lastTriggeredAt
        )
    }
}

@Entity(tableName = "watchlist")
data class WatchlistEntity(
    @PrimaryKey val symbolKey: String,
    val symbolName: String,
    val addedAt: Long
)

@Entity(tableName = "news")
data class NewsEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val summary: String,
    val importance: Int,
    val topic: String,
    val region: String,
    val tickers: String,
    val url: String?,
    val firstAt: Long
)

/** Снимок веб-страницы для офлайн-режима: файл лежит в файловом хранилище приложения. */
@Entity(tableName = "snapshots")
data class SnapshotEntity(
    @PrimaryKey val url: String,
    val fileName: String,
    val title: String,
    val savedAt: Long,
    val bytes: Long
)

@Dao
interface QuoteDao {
    @Query("SELECT * FROM quotes")
    fun all(): List<QuoteEntity>

    @Query("SELECT * FROM quotes WHERE `key` IN (:keys)")
    fun byKeys(keys: List<String>): List<QuoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(items: List<QuoteEntity>)

    @Query("DELETE FROM quotes")
    fun clear()
}

@Dao
interface CandleDao {
    @Query("SELECT * FROM candles WHERE symbolKey = :key AND timeframe = :tf ORDER BY time ASC")
    fun series(key: String, tf: String): List<CandleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(items: List<CandleEntity>)

    @Query("DELETE FROM candles WHERE symbolKey = :key AND timeframe = :tf AND time < :before")
    fun prune(key: String, tf: String, before: Long)

    @Query("DELETE FROM candles")
    fun clear()
}

@Dao
interface AlertDao {
    @Query("SELECT * FROM alerts ORDER BY createdAt DESC")
    fun all(): List<AlertEntity>

    @Query("SELECT * FROM alerts WHERE enabled = 1")
    fun enabled(): List<AlertEntity>

    @Query("SELECT * FROM alerts WHERE symbolKey = :key")
    fun bySymbol(key: String): List<AlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: AlertEntity)

    @Query("DELETE FROM alerts WHERE id = :id")
    fun delete(id: String)

    @Query("UPDATE alerts SET lastTriggeredAt = :at WHERE id = :id")
    fun markTriggered(id: String, at: Long)
}

@Dao
interface WatchlistDao {
    @Query("SELECT * FROM watchlist ORDER BY addedAt ASC")
    fun all(): List<WatchlistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: WatchlistEntity)

    @Query("DELETE FROM watchlist WHERE symbolKey = :key")
    fun delete(key: String)
}

@Dao
interface NewsDao {
    @Query("SELECT * FROM news ORDER BY firstAt DESC LIMIT :limit")
    fun recent(limit: Int = 100): List<NewsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(items: List<NewsEntity>)

    @Query("DELETE FROM news")
    fun clear()
}

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM snapshots ORDER BY savedAt DESC")
    fun all(): List<SnapshotEntity>

    @Query("SELECT * FROM snapshots WHERE url = :url LIMIT 1")
    fun byUrl(url: String): SnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(item: SnapshotEntity)

    @Query("DELETE FROM snapshots")
    fun clear()
}

@Database(
    entities = [
        QuoteEntity::class,
        CandleEntity::class,
        AlertEntity::class,
        WatchlistEntity::class,
        NewsEntity::class,
        SnapshotEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun quoteDao(): QuoteDao
    abstract fun candleDao(): CandleDao
    abstract fun alertDao(): AlertDao
    abstract fun watchlistDao(): WatchlistDao
    abstract fun newsDao(): NewsDao
    abstract fun snapshotDao(): SnapshotDao
}
