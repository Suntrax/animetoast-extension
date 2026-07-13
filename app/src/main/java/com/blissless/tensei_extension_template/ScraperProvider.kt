package com.blissless.oni_extension_template

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import kotlin.collections.iterator

/**
 * ContentProvider queried by the Oni main app.
 *
 * Two query paths:
 *
 * 1. List all chapters (metadata only, no images):
 *    content://com.blissless.oni_extension_template.provider/chapters
 *      ?manga=<title>&anilistId=<id>
 *    Returns:
 *      { "totalChapters": 353,
 *        "chapters": [
 *          {"number":"1","title":"Episode 1","id":"ch-123","index":0,"pageCount":42},
 *          {"number":"2","title":"Episode 2","id":"ch-124","index":1,"pageCount":40},
 *          ...
 *        ] }
 *    On error:
 *      { "error": "No manga found for '...'." }
 *
 * 2. Scrape a single chapter (chapter is REQUIRED):
 *    content://com.blissless.oni_extension_template.provider/scrape
 *      ?manga=<title>&anilistId=<id>&chapter=<number-or-title>
 *    Returns:
 *      { "totalChapters": 353,
 *        "chapter": {"number":"1","title":"...","group":"...","images":[...]} }
 *
 * Returns a single-row MatrixCursor whose "data" column holds the JSON string
 * produced by [serializeResult]. See [TemplateScraper] for the expected
 * return shapes.
 */
class ScraperProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.blissless.oni_extension_template.provider"
        const val PATH_SCRAPE = "scrape"
        const val PATH_CHAPTERS = "chapters"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_SCRAPE")
        private const val CODE_SCRAPES = 1
        private const val CODE_CHAPTERS = 2
    }

    private val uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, PATH_SCRAPE, CODE_SCRAPES)
        addURI(AUTHORITY, PATH_CHAPTERS, CODE_CHAPTERS)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<out String?>?, selection: String?,
        selectionArgs: Array<out String?>?, sortOrder: String?
    ): Cursor? {
        when (uriMatcher.match(uri)) {
            CODE_SCRAPES -> {
                val mangaName = uri.getQueryParameter("manga")
                val anilistId = uri.getQueryParameter("anilistId")
                val chapter   = uri.getQueryParameter("chapter")
                val cursor = MatrixCursor(arrayOf("data"))

                try {
                    val result = TemplateScraper.scrape(
                        context!!, mangaName, anilistId, chapter
                    )
                    val json = serializeResult(result)
                    cursor.addRow(arrayOf(json))
                } catch (e: Exception) {
                    cursor.addRow(arrayOf(
                        "{\"error\":\"Scraping failed: " +
                                "${e.message?.replace("\"", "\\\"")}\"}"
                    ))
                }
                return cursor
            }
            CODE_CHAPTERS -> {
                val mangaName = uri.getQueryParameter("manga")
                val anilistId = uri.getQueryParameter("anilistId")
                val cursor = MatrixCursor(arrayOf("data"))

                try {
                    val result = TemplateScraper.listChapters(
                        context!!, mangaName, anilistId
                    )
                    val json = serializeResult(result)
                    cursor.addRow(arrayOf(json))
                } catch (e: Exception) {
                    cursor.addRow(arrayOf(
                        "{\"error\":\"Listing chapters failed: " +
                                "${e.message?.replace("\"", "\\\"")}\"}"
                    ))
                }
                return cursor
            }
        }
        return null
    }

    /**
     * Serializes the scraper result to JSON. Supports:
     *   - Map<String, *>  -> {"key": value, ...}  (totalChapters/chapters/chapter/error/...)
     *   - List<*>         -> ["...", "..."]       (flat list — legacy)
     *
     * Nested values may be Map, List, JSONArray, JSONObject, null, or any
     * primitive (Int, Long, String, Boolean, etc.) accepted by
     * [JSONObject.put].
     */
    private fun serializeResult(result: Any): String {
        return when (result) {
            is Map<*, *> -> {
                val obj = JSONObject()
                for ((key, value) in result) {
                    when (value) {
                        is Map<*, *> -> obj.put(key.toString(), JSONObject(value as Map<*, *>))
                        is List<*> -> {
                            val arr = JSONArray()
                            for (item in value) arr.put(item)
                            obj.put(key.toString(), arr)
                        }
                        is JSONArray -> obj.put(key.toString(), value)
                        is JSONObject -> obj.put(key.toString(), value)
                        null -> obj.put(key.toString(), JSONObject.NULL)
                        else -> obj.put(key.toString(), value)
                    }
                }
                obj.toString()
            }
            is List<*> -> {
                val arr = JSONArray()
                for (item in result) arr.put(item)
                arr.toString()
            }
            else -> result.toString()
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String?>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String?>?): Int = 0
}
