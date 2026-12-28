package io.github.clearfeed.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.LruCache
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterStats
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface VerdictStore {
    fun get(postHash: String): FilterVerdict?
    fun putAll(verdicts: List<FilterVerdict>)
    fun markWhitelisted(postHash: String)
    fun getRecentFlagged(limit: Int = 100): List<FilterVerdict>
    fun getStats(): FilterStats
    fun clearAll()
}

class VerdictCacheDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION), VerdictStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(STATS_PREFS, Context.MODE_PRIVATE)
    private val hotCache = LruCache<String, FilterVerdict>(512)

    private val _statsFlow = MutableStateFlow(readStats())
    val statsFlow: StateFlow<FilterStats> = _statsFlow.asStateFlow()

    private val _historyVersion = MutableStateFlow(0L)
    val historyVersion: StateFlow<Long> = _historyVersion.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_VERDICTS (
                post_hash TEXT PRIMARY KEY,
                platform TEXT NOT NULL,
                author TEXT NOT NULL,
                preview_text TEXT NOT NULL,
                category TEXT NOT NULL,
                confidence REAL NOT NULL,
                reason TEXT NOT NULL,
                source TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_verdicts_created ON $TABLE_VERDICTS(created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_VERDICTS")
        onCreate(db)
    }

    override fun get(postHash: String): FilterVerdict? {
        hotCache.get(postHash)?.let { cached ->
            if (cached.category.isFlagged) {
                incrementCacheHits()
            }
            return cached.copy(source = VerdictSource.CACHE)
        }

        val db = readableDatabase
        db.query(
            TABLE_VERDICTS,
            null,
            "post_hash = ?",
            arrayOf(postHash),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val verdict = cursor.toVerdict()
                hotCache.put(postHash, verdict)
                if (verdict.category.isFlagged) {
                    incrementCacheHits()
                }
                return verdict.copy(source = VerdictSource.CACHE)
            }
        }
        return null
    }

    override fun putAll(verdicts: List<FilterVerdict>) {
        if (verdicts.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            verdicts.forEach { verdict ->
                val values = ContentValues().apply {
                    put("post_hash", verdict.postIdHash)
                    put("platform", verdict.platform.name)
                    put("author", verdict.author.take(80))
                    put("preview_text", verdict.previewText.take(260))
                    put("category", verdict.category.name)
                    put("confidence", verdict.confidence)
                    put("reason", verdict.reason.take(80))
                    put("source", verdict.source.name)
                    put("created_at", verdict.timestampMs)
                }
                db.insertWithOnConflict(TABLE_VERDICTS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                hotCache.put(verdict.postIdHash, verdict)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _statsFlow.value = readStats()
        _historyVersion.value = _historyVersion.value + 1L
    }

    override fun markWhitelisted(postHash: String) {
        val existing = getWithoutCounting(postHash)
        val updated = FilterVerdict(
            postIdHash = postHash,
            category = FilterCategory.NORMAL,
            confidence = 1.0f,
            reason = "已手动加入白名单",
            source = VerdictSource.USER_WHITELIST,
            platform = existing?.platform ?: SocialPlatform.X,
            previewText = existing?.previewText ?: "",
            author = existing?.author ?: "",
            timestampMs = System.currentTimeMillis()
        )
        putAll(listOf(updated))
    }

    private fun getWithoutCounting(postHash: String): FilterVerdict? {
        hotCache.get(postHash)?.let { return it }
        readableDatabase.query(
            TABLE_VERDICTS,
            null,
            "post_hash = ?",
            arrayOf(postHash),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.toVerdict()
        }
        return null
    }

    override fun getRecentFlagged(limit: Int): List<FilterVerdict> {
        val result = mutableListOf<FilterVerdict>()
        readableDatabase.query(
            TABLE_VERDICTS,
            null,
            "category != ?",
            arrayOf(FilterCategory.NORMAL.name),
            null,
            null,
            "created_at DESC",
            limit.coerceIn(1, 500).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.toVerdict())
            }
        }
        return result
    }

    override fun getStats(): FilterStats = readStats()

    private fun readStats(): FilterStats {
        var total = 0
        var ads = 0
        var misinfo = 0
        readableDatabase.rawQuery(
            "SELECT category, COUNT(*) FROM $TABLE_VERDICTS GROUP BY category",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val categoryName = cursor.getString(0)
                val count = cursor.getInt(1)
                total += count
                val category = runCatching { FilterCategory.valueOf(categoryName) }.getOrNull()
                if (category != null) {
                    if (category.isAdOrBait) ads += count
                    if (category == FilterCategory.SUSPECTED_MISINFO) misinfo += count
                }
            }
        }
        val cacheHits = prefs.getInt(KEY_CACHE_HITS, 0)
        return FilterStats(
            totalScanned = total,
            adsFlagged = ads,
            misinfoFlagged = misinfo,
            cacheHits = cacheHits
        )
    }

    private fun incrementCacheHits() {
        val updated = prefs.getInt(KEY_CACHE_HITS, 0) + 1
        prefs.edit().putInt(KEY_CACHE_HITS, updated).apply()
        _statsFlow.value = _statsFlow.value.copy(cacheHits = updated)
    }

    override fun clearAll() {
        writableDatabase.delete(TABLE_VERDICTS, null, null)
        hotCache.evictAll()
        prefs.edit().putInt(KEY_CACHE_HITS, 0).apply()
        _statsFlow.value = FilterStats()
        _historyVersion.value = _historyVersion.value + 1L
    }

    private fun android.database.Cursor.toVerdict(): FilterVerdict {
        val platform = runCatching {
            SocialPlatform.valueOf(getString(getColumnIndexOrThrow("platform")))
        }.getOrDefault(SocialPlatform.X)
        val category = runCatching {
            FilterCategory.valueOf(getString(getColumnIndexOrThrow("category")))
        }.getOrDefault(FilterCategory.NORMAL)
        val source = runCatching {
            VerdictSource.valueOf(getString(getColumnIndexOrThrow("source")))
        }.getOrDefault(VerdictSource.CACHE)

        return FilterVerdict(
            postIdHash = getString(getColumnIndexOrThrow("post_hash")),
            platform = platform,
            author = getString(getColumnIndexOrThrow("author")),
            previewText = getString(getColumnIndexOrThrow("preview_text")),
            category = category,
            confidence = getFloat(getColumnIndexOrThrow("confidence")),
            reason = getString(getColumnIndexOrThrow("reason")),
            source = source,
            timestampMs = getLong(getColumnIndexOrThrow("created_at"))
        )
    }

    companion object {
        private const val DB_NAME = "clearfeed_verdicts.db"
        private const val DB_VERSION = 1
        private const val TABLE_VERDICTS = "verdicts"
        private const val STATS_PREFS = "clearfeed_stats"
        private const val KEY_CACHE_HITS = "cache_hits"

        @Volatile
        private var instance: VerdictCacheDatabase? = null

        fun getInstance(context: Context): VerdictCacheDatabase {
            return instance ?: synchronized(this) {
                instance ?: VerdictCacheDatabase(context).also { instance = it }
            }
        }
    }
}
