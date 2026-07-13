package com.blissless.animetoast

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * ContentProvider that exposes the AnimeToast scraper to the Tensei / AnimeClient app.
 *
 * Three query modes (Format 3 — Two-Mode Streaming):
 *
 * **Mode A — Episode list** (no `episode`/`lang`):
 *   content://com.blissless.animetoast.provider/scrape?anime=<name>&anilistId=<id>
 *   → {"episodes": [{"number":"1","langs":["sub","dub"]}, ...]}
 *
 * **Mode B — Single stream** (with `episode` + `lang`):
 *   content://com.blissless.animetoast.provider/scrape?anilistId=<id>&episode=1&lang=sub
 *   → {"url":"https://...m3u8","headers":{"Referer":"https://waaw.ac/","User-Agent":"..."}}
 *
 * **Mode C — Episode map** (with `mode=episode_map`):
 *   content://com.blissless.animetoast.provider/scrape?anime=<name>&mode=episode_map
 *   → {"1":{"sub":"https://...m3u8|Referer=..."},"2":{...}}
 */
class ScraperProvider : ContentProvider() {

    companion object {
        private const val TAG = "AnimeToast/Provider"
        const val AUTHORITY = "com.blissless.animetoast.provider"
        const val PATH_SCRAPE = "scrape"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_SCRAPE")
        private const val CODE_SCRAPES = 1
    }

    private val uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, PATH_SCRAPE, CODE_SCRAPES)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?
    ): Cursor? {
        if (uriMatcher.match(uri) != CODE_SCRAPES) return null

        val animeName = uri.getQueryParameter("anime")
        val animeRomaji = uri.getQueryParameter("animeRomaji")
        val anilistId = uri.getQueryParameter("anilistId")
        val episode = uri.getQueryParameter("episode")
        val lang = uri.getQueryParameter("lang")
        val mode = uri.getQueryParameter("mode")

        val cursor = MatrixCursor(arrayOf("data"))

        try {
            val result: Map<String, Any> = when {
                !episode.isNullOrBlank() && !lang.isNullOrBlank() -> {
                    Log.d(TAG, "mode=stream anilistId=$anilistId ep=$episode lang=$lang anime=$animeName romaji=$animeRomaji")
                    AnimeToastScraper.retrieveStream(animeName, animeRomaji, anilistId, episode, lang)
                }
                mode == "episode_map" -> {
                    Log.d(TAG, "mode=episode_map anime=$animeName romaji=$animeRomaji anilistId=$anilistId")
                    AnimeToastScraper.listAllStreams(animeName, animeRomaji, anilistId)
                }
                else -> {
                    Log.d(TAG, "mode=list anime=$animeName romaji=$animeRomaji anilistId=$anilistId")
                    AnimeToastScraper.listEpisodes(animeName, animeRomaji, anilistId)
                }
            }

            val json = serialiseResult(result)
            cursor.addRow(arrayOf(json))
        } catch (e: Exception) {
            Log.e(TAG, "scrape failed", e)
            cursor.addRow(arrayOf("{\"error\":\"Scraping failed: ${e.message}\"}"))
        }
        return cursor
    }

    @Suppress("UNCHECKED_CAST")
    private fun serialiseResult(result: Map<String, Any>): String {
        val obj = JSONObject()

        if (result.containsKey("error")) {
            obj.put("error", result["error"].toString())
            return obj.toString()
        }

        if (result.containsKey("url")) {
            obj.put("url", result["url"].toString())

            val headers = result["headers"] as? Map<String, String>
            if (headers != null) {
                val headersObj = JSONObject()
                for ((k, v) in headers) headersObj.put(k, v)
                obj.put("headers", headersObj)
            }

            result["url_with_headers"]?.let { obj.put("url_with_headers", it.toString()) }

            val subtitles = result["subtitles"] as? List<Map<String, Any>>
            if (subtitles != null) {
                val subsArr = JSONArray()
                for (sub in subtitles) {
                    val subObj = JSONObject()
                    subObj.put("label", sub["label"].toString())
                    subObj.put("language", sub["language"].toString())
                    subObj.put("url", sub["url"].toString())
                    subObj.put("default", sub["default"] as Boolean)
                    subsArr.put(subObj)
                }
                obj.put("subtitles", subsArr)
            }

            val streams = result["streams"] as? List<Map<String, Any>>
            if (streams != null) {
                val streamsArr = JSONArray()
                for (stream in streams) {
                    val streamObj = JSONObject()
                    streamObj.put("lang", stream["lang"].toString())
                    streamObj.put("default", stream["default"] as Boolean)
                    streamObj.put("url", stream["url"].toString())
                    val sh = stream["headers"] as? Map<String, String>
                    if (sh != null) {
                        val hObj = JSONObject()
                        for ((k, v) in sh) hObj.put(k, v)
                        streamObj.put("headers", hObj)
                    }
                    stream["url_with_headers"]?.let { streamObj.put("url_with_headers", it.toString()) }
                    streamsArr.put(streamObj)
                }
                obj.put("streams", streamsArr)
            }

            return obj.toString()
        }

        if (result.containsKey("episodes")) {
            val arr = JSONArray()
            val episodes = result["episodes"] as List<*>
            for (ep in episodes) {
                val epMap = ep as Map<*, *>
                val epObj = JSONObject()
                epObj.put("number", epMap["number"].toString())
                val langsArr = JSONArray()
                for (lang in epMap["langs"] as List<*>) langsArr.put(lang.toString())
                epObj.put("langs", langsArr)
                arr.put(epObj)
            }
            obj.put("episodes", arr)
            return obj.toString()
        }

        // Mode C: episode map
        val looksLikeEpisodeMap = result.keys.any { it.matches(Regex("\\d+")) }
        if (looksLikeEpisodeMap) {
            for ((epNum, langMap) in result) {
                val langObj = JSONObject()
                @Suppress("UNCHECKED_CAST")
                val urls = langMap as Map<String, String>
                for ((lang, url) in urls) langObj.put(lang, url)
                obj.put(epNum, langObj)
            }
            return obj.toString()
        }

        obj.put("error", "Unexpected result shape: ${result.keys}")
        return obj.toString()
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
