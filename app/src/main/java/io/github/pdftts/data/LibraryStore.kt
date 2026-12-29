package io.github.pdftts.data

import android.content.Context
import io.github.pdftts.text.RewriteMode
import io.github.pdftts.text.RewriteResult
import io.github.pdftts.text.Segment
import io.github.pdftts.web.SourceType
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saved paragraph/sentence bookmark so students can revisit tricky parts after commuting. */
data class MomentBookmark(
    val id: String,
    val segmentIndex: Int,
    val snippet: String,
    val page: Int,
    val createdAtMs: Long,
)

/** One item shown in the offline ListenNote Library. */
data class LibraryItem(
    val key: String,
    val title: String,
    val sourceType: SourceType,
    val sourceLabel: String,
    val pageCount: Int,
    val segmentCount: Int,
    val totalChars: Int,
    val lastSegmentIndex: Int = 0,
    val addedAtMs: Long = System.currentTimeMillis(),
    val lastOpenedAtMs: Long = System.currentTimeMillis(),
    val lastMode: RewriteMode = RewriteMode.FULL_READ,
    val bookmarks: List<MomentBookmark> = emptyList(),
) {
    val estimatedMinutes: Int
        get() = ((totalChars / 15f) / 60f).toInt().coerceAtLeast(1)

    val progressFraction: Float
        get() = if (segmentCount <= 1) 0f else (lastSegmentIndex.toFloat() / (segmentCount - 1)).coerceIn(0f, 1f)
}

/**
 * Lightweight JSON-backed offline library storing metadata, cached extracted
 * text (for instant offline replay on commutes!), reading progress, and bookmarks.
 */
class LibraryStore(context: Context) {
    private val dir = File(context.filesDir, "library").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val lock = Any()
    @Volatile private var cachedItems: List<LibraryItem>? = null

    fun loadAll(): List<LibraryItem> = synchronized(lock) {
        cachedItems?.let { return it }
        val loaded = if (!indexFile.exists()) {
            emptyList()
        } else {
            runCatching {
                val arr = JSONArray(indexFile.readText())
                buildList {
                    for (i in 0 until arr.length()) {
                        parseItem(arr.getJSONObject(i))?.let(::add)
                    }
                }.sortedByDescending { it.lastOpenedAtMs }
            }.getOrDefault(emptyList())
        }
        cachedItems = loaded
        loaded
    }

    fun upsert(item: LibraryItem, paragraphsByPage: List<List<String>>? = null) {
        synchronized(lock) {
            val current = loadAll().toMutableList()
            val idx = current.indexOfFirst { it.key == item.key }
            if (idx >= 0) current[idx] = item else current.add(0, item)
            saveAll(current.sortedByDescending { it.lastOpenedAtMs })
        }
        if (paragraphsByPage != null) saveCachedPages(item.key, paragraphsByPage)
    }

    fun loadCachedPages(key: String): List<List<String>>? {
        val file = cacheFile(key)
        if (!file.exists()) return null
        return runCatching {
            val root = JSONArray(file.readText())
            buildList {
                for (p in 0 until root.length()) {
                    val pageArr = root.getJSONArray(p)
                    add(buildList {
                        for (j in 0 until pageArr.length()) add(pageArr.getString(j))
                    })
                }
            }
        }.getOrNull()
    }

    fun updateProgress(key: String, segmentIndex: Int) {
        synchronized(lock) {
            val current = loadAll().toMutableList()
            val idx = current.indexOfFirst { it.key == key }
            if (idx < 0 || current[idx].lastSegmentIndex == segmentIndex) return
            current[idx] = current[idx].copy(lastSegmentIndex = segmentIndex, lastOpenedAtMs = System.currentTimeMillis())
            saveAll(current.sortedByDescending { it.lastOpenedAtMs })
        }
    }

    fun updateMode(key: String, mode: RewriteMode) {
        synchronized(lock) {
            val current = loadAll().toMutableList()
            val idx = current.indexOfFirst { it.key == key }
            if (idx < 0) return
            current[idx] = current[idx].copy(lastMode = mode)
            saveAll(current)
        }
    }

    fun toggleBookmark(key: String, segmentIndex: Int, snippet: String, page: Int): List<MomentBookmark> = synchronized(lock) {
        val current = loadAll().toMutableList()
        val idx = current.indexOfFirst { it.key == key }
        if (idx < 0) return emptyList()
        val item = current[idx]
        val existing = item.bookmarks.firstOrNull { it.segmentIndex == segmentIndex }
        val updated = if (existing != null) {
            item.bookmarks.filterNot { it.segmentIndex == segmentIndex }
        } else {
            item.bookmarks + MomentBookmark(
                id = "${segmentIndex}_${System.currentTimeMillis()}",
                segmentIndex = segmentIndex,
                snippet = snippet.take(180),
                page = page,
                createdAtMs = System.currentTimeMillis(),
            )
        }
        val sortedBookmarks = updated.sortedBy { it.segmentIndex }
        current[idx] = item.copy(bookmarks = sortedBookmarks)
        saveAll(current)
        sortedBookmarks
    }

    fun loadRewrittenScript(key: String, mode: RewriteMode, engineName: String): RewriteResult? {
        val file = scriptCacheFile(key, mode, engineName)
        if (!file.exists()) return null
        return runCatching {
            val obj = JSONObject(file.readText())
            val arr = obj.getJSONArray("segments")
            val segments = buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.getJSONObject(i)
                    add(
                        Segment(
                            index = s.getInt("i"),
                            text = s.getString("t"),
                            page = s.optInt("p", 0),
                            endsParagraph = s.optBoolean("e", true),
                        ),
                    )
                }
            }
            if (segments.isEmpty()) return null
            RewriteResult(
                segments = segments,
                engineLabel = obj.optString("engineLabel", engineName),
                usedLlm = obj.optBoolean("usedLlm", false),
            )
        }.getOrNull()
    }

    fun saveRewrittenScript(key: String, mode: RewriteMode, engineName: String, result: RewriteResult) {
        if (result.segments.isEmpty()) return
        runCatching {
            val arr = JSONArray()
            result.segments.forEach { seg ->
                arr.put(JSONObject().apply {
                    put("i", seg.index)
                    put("t", seg.text)
                    put("p", seg.page)
                    put("e", seg.endsParagraph)
                })
            }
            val obj = JSONObject().apply {
                put("engineLabel", result.engineLabel)
                put("usedLlm", result.usedLlm)
                put("segments", arr)
            }
            scriptCacheFile(key, mode, engineName).writeText(obj.toString())
        }
    }

    fun delete(key: String) {
        synchronized(lock) {
            saveAll(loadAll().filterNot { it.key == key })
        }
        cacheFile(key).delete()
        val prefix = "script_${key.hashCode().toUInt().toString(16)}_"
        dir.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    private fun scriptCacheFile(key: String, mode: RewriteMode, engineName: String): File {
        val safeDoc = key.hashCode().toUInt().toString(16)
        val safeEng = engineName.hashCode().toUInt().toString(16)
        return File(dir, "script_${safeDoc}_${mode.name}_$safeEng.json")
    }

    private fun saveCachedPages(key: String, pages: List<List<String>>) {
        runCatching {
            val root = JSONArray()
            pages.forEach { page ->
                val pageArr = JSONArray()
                page.forEach { pageArr.put(it) }
                root.put(pageArr)
            }
            cacheFile(key).writeText(root.toString())
        }
    }

    private fun cacheFile(key: String): File {
        val safe = key.hashCode().toUInt().toString(16)
        return File(dir, "doc_$safe.json")
    }

    private fun saveAll(items: List<LibraryItem>) {
        cachedItems = items
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        val tmp = File(dir, "index.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(indexFile)) tmp.delete()
    }

    private fun toJson(item: LibraryItem): JSONObject = JSONObject().apply {
        put("key", item.key)
        put("title", item.title)
        put("sourceType", item.sourceType.name)
        put("sourceLabel", item.sourceLabel)
        put("pageCount", item.pageCount)
        put("segmentCount", item.segmentCount)
        put("totalChars", item.totalChars)
        put("lastSegmentIndex", item.lastSegmentIndex)
        put("addedAtMs", item.addedAtMs)
        put("lastOpenedAtMs", item.lastOpenedAtMs)
        put("lastMode", item.lastMode.name)
        val bmArr = JSONArray()
        item.bookmarks.forEach { bm ->
            bmArr.put(JSONObject().apply {
                put("id", bm.id)
                put("segmentIndex", bm.segmentIndex)
                put("snippet", bm.snippet)
                put("page", bm.page)
                put("createdAtMs", bm.createdAtMs)
            })
        }
        put("bookmarks", bmArr)
    }

    private fun parseItem(obj: JSONObject): LibraryItem? = runCatching {
        val bmList = buildList {
            val arr = obj.optJSONArray("bookmarks") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val b = arr.getJSONObject(i)
                add(MomentBookmark(
                    id = b.getString("id"),
                    segmentIndex = b.getInt("segmentIndex"),
                    snippet = b.getString("snippet"),
                    page = b.optInt("page", 0),
                    createdAtMs = b.optLong("createdAtMs", 0L),
                ))
            }
        }
        LibraryItem(
            key = obj.getString("key"),
            title = obj.getString("title"),
            sourceType = SourceType.valueOf(obj.optString("sourceType", SourceType.PDF.name)),
            sourceLabel = obj.optString("sourceLabel", "Document"),
            pageCount = obj.optInt("pageCount", 1),
            segmentCount = obj.optInt("segmentCount", 0),
            totalChars = obj.optInt("totalChars", 0),
            lastSegmentIndex = obj.optInt("lastSegmentIndex", 0),
            addedAtMs = obj.optLong("addedAtMs", System.currentTimeMillis()),
            lastOpenedAtMs = obj.optLong("lastOpenedAtMs", System.currentTimeMillis()),
            lastMode = runCatching { RewriteMode.valueOf(obj.optString("lastMode")) }
                .getOrDefault(RewriteMode.FULL_READ),
            bookmarks = bmList,
        )
    }.getOrNull()
}
