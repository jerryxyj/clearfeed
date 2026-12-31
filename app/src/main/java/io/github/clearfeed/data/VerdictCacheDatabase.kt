package io.github.clearfeed.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.LruCache
import io.github.clearfeed.model.AuthorNormalization
import io.github.clearfeed.model.BlockedAuthor
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterStats
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.TokenUsage
import io.github.clearfeed.model.UsageStats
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
    fun isAuthorBlocked(platform: SocialPlatform, author: String): Boolean
    fun recordAuthorAdHit(
        platform: SocialPlatform,
        author: String,
        threshold: Int,
        enableAutoBlock: Boolean
    ): Boolean
    fun unblockAuthor(platform: SocialPlatform, author: String)
    fun importBlockedAuthors(authors: List<Pair<SocialPlatform, String>>): Int
    fun getBlockedAuthors(limit: Int = 100): List<BlockedAuthor>
    fun recordTokenUsage(usage: TokenUsage)
    fun getUsageStats(): UsageStats
    fun resetUsageStats()
    fun clearAll()
}

class VerdictCacheDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION), VerdictStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(STATS_PREFS, Context.MODE_PRIVATE)
    private val hotCache = LruCache<String, FilterVerdict>(512)
    private val authorBlockCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val cacheHitsCounter = java.util.concurrent.atomic.AtomicInteger(prefs.getInt(KEY_CACHE_HITS, 0))

    private val _statsFlow = MutableStateFlow(readStats())
    val statsFlow: StateFlow<FilterStats> = _statsFlow.asStateFlow()

    private val _usageStatsFlow = MutableStateFlow(readUsageStats())
    val usageStatsFlow: StateFlow<UsageStats> = _usageStatsFlow.asStateFlow()

    private val _historyVersion = MutableStateFlow(0L)
    val historyVersion: StateFlow<Long> = _historyVersion.asStateFlow()

    private val _blockedAuthorsVersion = MutableStateFlow(0L)
    val blockedAuthorsVersion: StateFlow<Long> = _blockedAuthorsVersion.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        createVerdictsTable(db)
        createAuthorBlocksTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Non-destructive migration from v1 -> v2 preserving existing verdicts cache
        if (oldVersion < 2) {
            createAuthorBlocksTable(db)
        }
    }

    private fun createVerdictsTable(db: SQLiteDatabase) {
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

    private fun createAuthorBlocksTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_AUTHOR_BLOCKS (
                author_key TEXT PRIMARY KEY,
                platform TEXT NOT NULL,
                author TEXT NOT NULL,
                ad_hits INTEGER NOT NULL DEFAULT 0,
                is_blocked INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_author_blocks_updated ON $TABLE_AUTHOR_BLOCKS(updated_at DESC)")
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
        if (existing != null) {
            unblockAuthor(existing.platform, existing.author)
        }
        val updated = FilterVerdict(
            postIdHash = postHash,
            category = FilterCategory.NORMAL,
            confidence = 1.0f,
            reason = "Whitelisted by user",
            source = VerdictSource.USER_WHITELIST,
            platform = existing?.platform ?: SocialPlatform.X,
            previewText = existing?.previewText ?: "",
            author = existing?.author ?: "",
            timestampMs = System.currentTimeMillis()
        )
        putAll(listOf(updated))
    }

    override fun isAuthorBlocked(platform: SocialPlatform, author: String): Boolean {
        val key = AuthorNormalization.normalizeKey(platform, author) ?: return false
        authorBlockCache[key]?.let { return it }
        val blocked = readableDatabase.query(
            TABLE_AUTHOR_BLOCKS,
            arrayOf("is_blocked"),
            "author_key = ?",
            arrayOf(key),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) == 1 else false
        }
        authorBlockCache[key] = blocked
        return blocked
    }

    override fun recordAuthorAdHit(
        platform: SocialPlatform,
        author: String,
        threshold: Int,
        enableAutoBlock: Boolean
    ): Boolean {
        val key = AuthorNormalization.normalizeKey(platform, author) ?: return false
        val safeThreshold = threshold.coerceIn(2, 10)
        val db = writableDatabase
        var currentHits = 0
        var alreadyBlocked = false

        db.query(
            TABLE_AUTHOR_BLOCKS,
            arrayOf("ad_hits", "is_blocked"),
            "author_key = ?",
            arrayOf(key),
            null,
            null,
            null,
            "1"
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                currentHits = cursor.getInt(0)
                alreadyBlocked = cursor.getInt(1) == 1
            }
        }

        val nextHits = currentHits + 1
        val nowBlocked = alreadyBlocked || (enableAutoBlock && nextHits >= safeThreshold)
        val values = ContentValues().apply {
            put("author_key", key)
            put("platform", platform.name)
            put("author", author.trim().take(80))
            put("ad_hits", nextHits)
            put("is_blocked", if (nowBlocked) 1 else 0)
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(TABLE_AUTHOR_BLOCKS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        authorBlockCache[key] = nowBlocked
        _blockedAuthorsVersion.value = _blockedAuthorsVersion.value + 1L
        return nowBlocked
    }

    override fun unblockAuthor(platform: SocialPlatform, author: String) {
        val key = AuthorNormalization.normalizeKey(platform, author) ?: return
        writableDatabase.delete(TABLE_AUTHOR_BLOCKS, "author_key = ?", arrayOf(key))
        authorBlockCache.remove(key)
        _blockedAuthorsVersion.value = _blockedAuthorsVersion.value + 1L
    }

    override fun importBlockedAuthors(authors: List<Pair<SocialPlatform, String>>): Int {
        if (authors.isEmpty()) return 0
        val db = writableDatabase
        val now = System.currentTimeMillis()
        var imported = 0
        db.beginTransaction()
        try {
            for ((platform, author) in authors) {
                val key = AuthorNormalization.normalizeKey(platform, author) ?: continue
                var existingHits = 0
                db.query(
                    TABLE_AUTHOR_BLOCKS,
                    arrayOf("ad_hits"),
                    "author_key = ?",
                    arrayOf(key),
                    null,
                    null,
                    null,
                    "1"
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        existingHits = cursor.getInt(0)
                    }
                }
                val values = ContentValues().apply {
                    put("author_key", key)
                    put("platform", platform.name)
                    put("author", author.trim().take(80))
                    put("ad_hits", maxOf(existingHits, 3))
                    put("is_blocked", 1)
                    put("updated_at", now)
                }
                db.insertWithOnConflict(TABLE_AUTHOR_BLOCKS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                authorBlockCache[key] = true
                imported++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (imported > 0) {
            _blockedAuthorsVersion.value = _blockedAuthorsVersion.value + 1L
        }
        return imported
    }

    override fun getBlockedAuthors(limit: Int): List<BlockedAuthor> {
        val result = mutableListOf<BlockedAuthor>()
        readableDatabase.query(
            TABLE_AUTHOR_BLOCKS,
            null,
            null,
            null,
            null,
            null,
            "is_blocked DESC, ad_hits DESC, updated_at DESC",
            limit.coerceIn(1, 200).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val platform = runCatching {
                    SocialPlatform.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("platform")))
                }.getOrDefault(SocialPlatform.X)
                result.add(
                    BlockedAuthor(
                        authorKey = cursor.getString(cursor.getColumnIndexOrThrow("author_key")),
                        platform = platform,
                        author = cursor.getString(cursor.getColumnIndexOrThrow("author")),
                        adHits = cursor.getInt(cursor.getColumnIndexOrThrow("ad_hits")),
                        isBlocked = cursor.getInt(cursor.getColumnIndexOrThrow("is_blocked")) == 1,
                        updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at"))
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    override fun recordTokenUsage(usage: TokenUsage) {
        if (usage.totalTokens <= 0L) return
        val current = readUsageStats()
        val next = UsageStats(
            totalRequests = current.totalRequests + 1,
            totalInputTokens = current.totalInputTokens + usage.inputTokens.coerceAtLeast(0L),
            totalOutputTokens = current.totalOutputTokens + usage.outputTokens.coerceAtLeast(0L),
            totalThoughtTokens = current.totalThoughtTokens + usage.thoughtTokens.coerceAtLeast(0L),
            estimatedCostUsd = current.estimatedCostUsd + usage.estimatedCostUsd.coerceAtLeast(0.0)
        )
        prefs.edit()
            .putInt(KEY_USAGE_REQUESTS, next.totalRequests)
            .putLong(KEY_USAGE_INPUT_TOKENS, next.totalInputTokens)
            .putLong(KEY_USAGE_OUTPUT_TOKENS, next.totalOutputTokens)
            .putLong(KEY_USAGE_THOUGHT_TOKENS, next.totalThoughtTokens)
            .putString(KEY_USAGE_COST_USD, next.estimatedCostUsd.toString())
            .apply()
        _usageStatsFlow.value = next
    }

    override fun getUsageStats(): UsageStats = readUsageStats()

    @Synchronized
    override fun resetUsageStats() {
        prefs.edit()
            .putInt(KEY_USAGE_REQUESTS, 0)
            .putLong(KEY_USAGE_INPUT_TOKENS, 0L)
            .putLong(KEY_USAGE_OUTPUT_TOKENS, 0L)
            .putLong(KEY_USAGE_THOUGHT_TOKENS, 0L)
            .putString(KEY_USAGE_COST_USD, "0.0")
            .apply()
        _usageStatsFlow.value = UsageStats()
    }

    private fun readUsageStats(): UsageStats {
        val cost = prefs.getString(KEY_USAGE_COST_USD, "0.0")?.toDoubleOrNull() ?: 0.0
        return UsageStats(
            totalRequests = prefs.getInt(KEY_USAGE_REQUESTS, 0),
            totalInputTokens = prefs.getLong(KEY_USAGE_INPUT_TOKENS, 0L),
            totalOutputTokens = prefs.getLong(KEY_USAGE_OUTPUT_TOKENS, 0L),
            totalThoughtTokens = prefs.getLong(KEY_USAGE_THOUGHT_TOKENS, 0L),
            estimatedCostUsd = cost
        )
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
        val cacheHits = cacheHitsCounter.get()
        return FilterStats(
            totalScanned = total,
            adsFlagged = ads,
            misinfoFlagged = misinfo,
            cacheHits = cacheHits
        )
    }

    private fun incrementCacheHits() {
        val updated = cacheHitsCounter.incrementAndGet()
        prefs.edit().putInt(KEY_CACHE_HITS, updated).apply()
        _statsFlow.value = _statsFlow.value.copy(cacheHits = updated)
    }

    override fun clearAll() {
        writableDatabase.delete(TABLE_VERDICTS, null, null)
        writableDatabase.delete(TABLE_AUTHOR_BLOCKS, null, null)
        hotCache.evictAll()
        authorBlockCache.clear()
        cacheHitsCounter.set(0)
        prefs.edit().putInt(KEY_CACHE_HITS, 0).apply()
        resetUsageStats()
        _statsFlow.value = FilterStats()
        _historyVersion.value = _historyVersion.value + 1L
        _blockedAuthorsVersion.value = _blockedAuthorsVersion.value + 1L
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
        private const val DB_VERSION = 2
        private const val TABLE_VERDICTS = "verdicts"
        private const val TABLE_AUTHOR_BLOCKS = "author_blocks"
        private const val STATS_PREFS = "clearfeed_stats"
        private const val KEY_CACHE_HITS = "cache_hits"
        private const val KEY_USAGE_REQUESTS = "usage_requests"
        private const val KEY_USAGE_INPUT_TOKENS = "usage_input_tokens"
        private const val KEY_USAGE_OUTPUT_TOKENS = "usage_output_tokens"
        private const val KEY_USAGE_THOUGHT_TOKENS = "usage_thought_tokens"
        private const val KEY_USAGE_COST_USD = "usage_cost_usd"

        @Volatile
        private var instance: VerdictCacheDatabase? = null

        fun getInstance(context: Context): VerdictCacheDatabase {
            return instance ?: synchronized(this) {
                instance ?: VerdictCacheDatabase(context).also { instance = it }
            }
        }
    }
}
