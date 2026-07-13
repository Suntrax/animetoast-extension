package com.blissless.animetoast

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * animetoast.cc scraper for the Tensei / AnimeClient app.
 *
 * AnimeToast is a WordPress site with the standard WP REST API. All content
 * is German (Ger Sub / Ger Dub). The stream host is Voe (waaw.ac), which
 * serves HLS m3u8 streams.
 *
 * Two-mode contract (Format 3):
 *
 *   1. listEpisodes(animeName, anilistId)
 *      Searches WP for "<name> Ger Sub" and "<name> Ger Dub" posts, then
 *      parses the episode list from each post's `?link=0` page.
 *
 *   2. retrieveStream(animeName, anilistId, episode, lang)
 *      Fetches the waaw.ac iframe URL for the requested episode, then
 *      extracts the m3u8 URL from the waaw.ac embed page.
 *
 * Pipeline:
 *   Search  → GET /wp-json/wp/v2/posts?search=<name>+Ger+Sub
 *   Episodes → GET /<slug>/?link=0  (parse episode buttons)
 *   Stream  → GET /<slug>/?link=<N>  (extract iframe URL)
 *   M3u8    → GET https://waaw.ac/e/<id>  (extract m3u8 from HTML)
 *
 * The m3u8 URL is IP-locked (signed token contains the client's IP). This
 * is fine for a Tensei extension because the extension runs on the same
 * device that plays the video — the token matches the device's IP.
 *
 * The m3u8 requires `Referer: https://waaw.ac/` on every request (master
 * playlist, sub-playlists, and segments).
 */
object AnimeToastScraper {

    private const val TAG = "AnimeToast/Scraper"
    private const val BASE = "https://www.animetoast.cc"
    private const val WP_API = "$BASE/wp-json/wp/v2"

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    /** Referer required by the waaw.ac stream CDN. */
    private const val STREAM_REFERER = "https://waaw.ac/"

    // =========================================================================
    // Public function 1 — listEpisodes
    // =========================================================================

    /**
     * Return the available episodes for the show, with per-episode langs.
     *
     * Searches WP for both "<name> Ger Sub" and "<name> Ger Dub" posts and
     * merges their episode lists. If only one exists, returns just that lang.
     *
     * @return {"episodes": [{"number":"1","langs":["sub","dub"]}, ...]}
     *         or {"error": "..."}
     */
    fun listEpisodes(animeName: String?, anilistId: String?): Map<String, Any> {
        Log.d(TAG, "listEpisodes: animeName=$animeName anilistId=$anilistId")

        if (animeName.isNullOrBlank()) {
            return mapOf("error" to "No anime name provided.")
        }

        // Search for both Ger Sub and Ger Dub posts
        val subSlug = searchPost(animeName, "Ger Sub")
        val dubSlug = searchPost(animeName, "Ger Dub")

        Log.d(TAG, "slugs: sub=$subSlug, dub=$dubSlug")

        if (subSlug == null && dubSlug == null) {
            return mapOf("error" to "No anime found for '$animeName' (tried Ger Sub and Ger Dub).")
        }

        // Fetch episode lists for both
        val subEpisodes = if (subSlug != null) parseEpisodeList(subSlug) else emptySet()
        val dubEpisodes = if (dubSlug != null) parseEpisodeList(dubSlug) else emptySet()

        if (subEpisodes.isEmpty() && dubEpisodes.isEmpty()) {
            return mapOf("error" to "No episodes found for '$animeName'.")
        }

        // Merge: for each episode number, list which langs have it
        val allEpisodes = (subEpisodes + dubEpisodes).sortedWith(compareBy(
            { it.toIntOrNull() != null },
            { it.toIntOrNull() ?: 0 }
        ))

        val episodesList = allEpisodes.map { epNum ->
            val langs = mutableListOf<String>()
            if (epNum in subEpisodes) langs.add("sub")
            if (epNum in dubEpisodes) langs.add("dub")
            mapOf("number" to epNum, "langs" to langs)
        }

        return mapOf("episodes" to episodesList)
    }

    // =========================================================================
    // Public function 2 — retrieveStream
    // =========================================================================

    /**
     * Return the m3u8 URL for a single episode × lang via waaw.ac.
     *
     * @return {"url":"...","headers":{"Referer":"https://waaw.ac/","User-Agent":"..."},
     *          "url_with_headers":"...","streams":[...]}
     *         or {"error": "..."}
     */
    fun retrieveStream(
        animeName: String?,
        anilistId: String?,
        episode: String,
        lang: String,
    ): Map<String, Any> {
        Log.d(TAG, "retrieveStream: animeName=$animeName ep=$episode lang=$lang")

        // If animeName is missing, look it up from AniList using the anilistId.
        // The Tensei main app calls retrieveStream with only anilistId + episode
        // + lang (no anime name), so we need this fallback.
        val resolvedName = if (animeName.isNullOrBlank()) {
            if (anilistId.isNullOrBlank()) {
                return mapOf("error" to "Anime name or AniList ID is required for stream retrieval.")
            }
            val lookedUp = try {
                lookupAniListTitle(anilistId)
            } catch (e: Exception) {
                Log.w(TAG, "AniList title lookup failed: ${e.message}")
                null
            }
            if (lookedUp.isNullOrBlank()) {
                return mapOf("error" to "Could not resolve anime name from AniList ID $anilistId.")
            }
            Log.d(TAG, "resolved anime name from AniList: $lookedUp")
            lookedUp
        } else {
            animeName
        }

        val requestedLang = if (lang == "dub") "Ger Dub" else "Ger Sub"
        val otherLang = if (lang == "dub") "Ger Sub" else "Ger Dub"
        val otherLangCode = if (lang == "dub") "sub" else "dub"

        // Step 1: get the slug for the requested lang
        val requestedSlug = searchPost(resolvedName, requestedLang)
            ?: return mapOf("error" to "No '$requestedLang' post found for '$resolvedName'.")

        // Step 2: get the link number for this episode
        val linkNumber = findLinkNumber(requestedSlug, episode)
            ?: return mapOf("error" to "Episode $episode ($lang) not found for '$resolvedName'.")

        // Step 3: fetch the stream embed URL
        val embedUrl = fetchStreamEmbedUrl(requestedSlug, linkNumber)
            ?: return mapOf("error" to "No stream embed found for episode $episode ($lang).")

        // Step 4: extract the m3u8 URL from the embed page
        val m3u8Url = extractM3u8(embedUrl)
            ?: return mapOf("error" to "Could not extract m3u8 from $embedUrl.")

        Log.d(TAG, "m3u8 = $m3u8Url")

        val headers = mapOf(
            "Referer" to STREAM_REFERER,
            "User-Agent" to UA,
        )
        val urlWithHeaders = buildPipeUrl(m3u8Url, headers)

        // Step 5: best-effort fetch the other lang
        val otherStream = try {
            val otherSlug = searchPost(resolvedName, otherLang)
            if (otherSlug != null) {
                val otherLink = findLinkNumber(otherSlug, episode)
                if (otherLink != null) {
                    val otherEmbed = fetchStreamEmbedUrl(otherSlug, otherLink)
                    if (otherEmbed != null) {
                        val otherM3u8 = extractM3u8(otherEmbed)
                        if (otherM3u8 != null) {
                            mapOf(
                                "lang" to otherLangCode,
                                "default" to false,
                                "url" to otherM3u8,
                                "headers" to headers,
                                "url_with_headers" to buildPipeUrl(otherM3u8, headers),
                            )
                        } else null
                    } else null
                } else null
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "other lang ($otherLangCode) failed (non-fatal): ${e.message}")
            null
        }

        val streams = mutableListOf<Map<String, Any>>(
            mapOf(
                "lang" to lang,
                "default" to true,
                "url" to m3u8Url,
                "headers" to headers,
                "url_with_headers" to urlWithHeaders,
            )
        )
        if (otherStream != null) streams.add(otherStream)

        return mapOf(
            "url" to m3u8Url,
            "headers" to headers,
            "url_with_headers" to urlWithHeaders,
            "streams" to streams,
        )
    }

    // =========================================================================
    // Public function 3 — listAllStreams (Mode C: episode map)
    // =========================================================================

    /**
     * Return ALL episodes with their m3u8 URLs in the old Format 1 shape.
     *
     * Each value is a pipe-encoded URL (m3u8 + headers) for VLC/mpv/Kodi.
     */
    fun listAllStreams(animeName: String?, anilistId: String?): Map<String, Any> {
        Log.d(TAG, "listAllStreams: animeName=$animeName anilistId=$anilistId")

        val episodesResult = listEpisodes(animeName, anilistId)
        if (episodesResult.containsKey("error")) return episodesResult

        @Suppress("UNCHECKED_CAST")
        val episodes = episodesResult["episodes"] as List<Map<String, Any>>
        if (episodes.isEmpty()) return mapOf("error" to "No episodes found.")

        val episodeMap = sortedMapOf<Int, MutableMap<String, String>>(compareBy { it })

        for (ep in episodes) {
            val epNumStr = ep["number"].toString()
            val epNum = epNumStr.toIntOrNull() ?: continue
            @Suppress("UNCHECKED_CAST")
            val langs = ep["langs"] as List<String>

            for (lang in langs) {
                try {
                    val streamResult = retrieveStream(animeName, anilistId, epNumStr, lang)
                    val url = streamResult["url"] as? String
                    if (url != null) {
                        val headers = mapOf(
                            "Referer" to STREAM_REFERER,
                            "User-Agent" to UA,
                        )
                        val pipeUrl = buildPipeUrl(url, headers)
                        episodeMap.getOrPut(epNum) { mutableMapOf() }[lang] = pipeUrl
                        Log.d(TAG, "  ep $epNum ($lang): ok")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "  ep $epNum ($lang) failed: ${e.message}")
                }
            }
        }

        if (episodeMap.isEmpty()) return mapOf("error" to "No stream URLs resolved.")

        return episodeMap.mapKeys { it.key.toString() }
    }

    // =========================================================================
    // WP search + episode parsing
    // =========================================================================

    /**
     * Search WP for a post matching "<name> <suffix>" (e.g. "Blue Lock Ger Sub").
     * Returns the post slug, or null if no match.
     *
     * Uses EXACT title matching after normalization to avoid picking up
     * sequels, movies, or spin-offs. For example, searching "Blue Lock Ger Sub"
     * must return the Season 1 post, NOT "Blue Lock: Episode Nagi Ger Sub"
     * (movie) or "Blue Lock vs. U-20 Japan Ger Sub" (Season 2).
     */
    private fun searchPost(name: String, suffix: String): String? {
        val query = "$name $suffix"
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        // Request 20 results — WP search ranks by relevance, but newer/more
        // popular posts (Season 2, movies) often appear before Season 1.
        val url = "$WP_API/posts?search=$encodedQuery&per_page=20"

        val body = try {
            httpGetJson(url)
        } catch (e: Exception) {
            Log.w(TAG, "WP search failed for '$query': ${e.message}")
            return null
        }

        // WP REST API returns a bare JSON array, not an object
        val postsArr = try {
            org.json.JSONArray(body)
        } catch (e: Exception) {
            Log.w(TAG, "WP search returned non-array: ${body.take(100)}")
            return null
        }

        if (postsArr.length() == 0) return null

        // Normalize: lowercase, strip HTML tags, strip all non-alphanumeric
        // chars (except spaces), collapse whitespace, trim.
        // "Blue Lock: Episode Nagi Ger Sub" -> "blue lock episode nagi ger sub"
        // "Blue Lock Ger Sub"               -> "blue lock ger sub"
        // "Blue Lock vs. U-20 Japan Ger Sub" -> "blue lock vs u 20 japan ger sub"
        fun normalize(s: String): String {
            return s.lowercase()
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        val nameNorm = normalize(name)           // "blue lock"
        val suffixNorm = normalize(suffix)        // "ger sub"
        val expectedTitle = "$nameNorm $suffixNorm"  // "blue lock ger sub"

        // Pass 1: exact match — title must be exactly "<name> <suffix>"
        for (i in 0 until postsArr.length()) {
            val post = postsArr.optJSONObject(i) ?: continue
            val title = post.optJSONObject("title")?.optString("rendered", "") ?: ""
            val titleNorm = normalize(title)
            if (titleNorm == expectedTitle) {
                val slug = post.optString("slug", "")
                Log.d(TAG, "searchPost('$query') -> exact match slug='$slug' title='$titleNorm'")
                return slug.takeIf { it.isNotBlank() }
            }
        }

        // Pass 2: title ends with "<suffix>" and the part before suffix
        // equals "<name>". This catches slight variations like extra spaces
        // or different punctuation that survived normalization.
        for (i in 0 until postsArr.length()) {
            val post = postsArr.optJSONObject(i) ?: continue
            val title = post.optJSONObject("title")?.optString("rendered", "") ?: ""
            val titleNorm = normalize(title)
            if (titleNorm.endsWith(suffixNorm)) {
                val beforeSuffix = titleNorm.dropLast(suffixNorm.length).trim()
                if (beforeSuffix == nameNorm) {
                    val slug = post.optString("slug", "")
                    Log.d(TAG, "searchPost('$query') -> suffix match slug='$slug' title='$titleNorm'")
                    return slug.takeIf { it.isNotBlank() }
                }
            }
        }

        // No exact match — do NOT fall back to the first result.
        // Returning Season 2 / the movie is worse than returning nothing.
        Log.w(TAG, "searchPost('$query') -> no exact match in ${postsArr.length()} results " +
                "(expected '$expectedTitle'); titles: " +
                (0 until postsArr.length()).mapNotNull {
                    postsArr.optJSONObject(it)?.optJSONObject("title")?.optString("rendered", "")
                }.joinToString(", "))
        return null
    }

    /**
     * Parse the episode list from /<slug>/?link=0.
     * Returns a set of episode number strings (e.g. {"1", "2", "3", ...}).
     */
    private fun parseEpisodeList(slug: String): Set<String> {
        val html = try {
            httpGetHtml("$BASE/$slug/?link=0")
        } catch (e: Exception) {
            Log.w(TAG, "episode list fetch failed for '$slug': ${e.message}")
            return emptySet()
        }

        // Pattern: <a class="multilink-btn..." href="...?link=N">...<i...></i> Ep. N </a>
        val pattern = Regex(
            """<a[^>]*href="[^"]+\?link=\d+"[^>]*>[^<]*<i[^>]*></i>\s*([^<]+)"""
        )
        val episodes = mutableSetOf<String>()
        for (match in pattern.findAll(html)) {
            val text = match.groupValues[1].trim()
            // Extract episode number from "Ep. 1" or "Ep.1-24" (batch — skip)
            if (text.contains("-")) continue  // skip batch links
            val epNumMatch = Regex("""Ep\.?\s*(\d+)""", RegexOption.IGNORE_CASE).find(text)
            if (epNumMatch != null) {
                episodes.add(epNumMatch.groupValues[1])
            }
        }
        Log.d(TAG, "parseEpisodeList('$slug') -> ${episodes.size} episodes")
        return episodes
    }

    /**
     * Find the ?link=N number for a specific episode on a post.
     * Returns the link number, or null if not found.
     */
    private fun findLinkNumber(slug: String, episode: String): String? {
        val html = try {
            httpGetHtml("$BASE/$slug/?link=0")
        } catch (e: Exception) {
            return null
        }

        // Pattern: href="...?link=N"...>...<i...></i> Ep. N </a>
        val pattern = Regex(
            """href="[^"]+\?link=(\d+)"[^>]*>[^<]*<i[^>]*></i>\s*Ep\.?\s*${Regex.escape(episode)}\s*(?:<|$|\s)""",
            RegexOption.IGNORE_CASE
        )
        val match = pattern.find(html)
        if (match != null) {
            Log.d(TAG, "findLinkNumber('$slug', '$episode') -> ${match.groupValues[1]}")
            return match.groupValues[1]
        }

        // Fallback: try numeric match
        val epNum = episode.toIntOrNull() ?: return null
        val fallbackPattern = Regex(
            """href="[^"]+\?link=(\d+)"[^>]*>[^<]*<i[^>]*></i>\s*Ep\.?\s*(\d+)""",
            RegexOption.IGNORE_CASE
        )
        for (m in fallbackPattern.findAll(html)) {
            val linkNum = m.groupValues[1]
            val epNumInLink = m.groupValues[2].toIntOrNull()
            if (epNumInLink == epNum && linkNum != "0") {
                // Skip batch links (link=0) — we want individual episodes
                Log.d(TAG, "findLinkNumber('$slug', '$episode') -> $linkNum (fallback)")
                return linkNum
            }
        }

        return null
    }

    // =========================================================================
    // Stream URL extraction
    // =========================================================================

    /**
     * Fetch /<slug>/?link=N and extract the iframe URL from player-embed.
     * Returns the iframe src (e.g. "https://waaw.ac/e/abc123"), or null.
     */
    private fun fetchStreamEmbedUrl(slug: String, linkNumber: String): String? {
        val html = try {
            httpGetHtml("$BASE/$slug/?link=$linkNumber")
        } catch (e: Exception) {
            return null
        }

        // Look for iframe in player-embed div
        val iframePattern = Regex(
            """<div id="player-embed"[^>]*>\s*<iframe[^>]+src="([^"]+)""""
        )
        val iframeMatch = iframePattern.find(html)
        if (iframeMatch != null) {
            val url = iframeMatch.groupValues[1]
            Log.d(TAG, "embed URL: $url")
            return url
        }

        // Some links redirect to another post — follow the redirect
        val redirectPattern = Regex(
            """<div id="player-embed"[^>]*>\s*<a href="([^"]+)""""
        )
        val redirectMatch = redirectPattern.find(html)
        if (redirectMatch != null) {
            val redirectUrl = redirectMatch.groupValues[1]
            Log.d(TAG, "following redirect: $redirectUrl")
            // Fetch the redirect page and look for iframe there
            return try {
                val redirectHtml = httpGetHtml(redirectUrl)
                val iframeMatch2 = iframePattern.find(redirectHtml)
                iframeMatch2?.groupValues?.get(1)
            } catch (e: Exception) {
                null
            }
        }

        return null
    }

    /**
     * Fetch the waaw.ac embed page and extract the m3u8 URL.
     * Returns the m3u8 URL, or null if not found.
     */
    private fun extractM3u8(embedUrl: String): String? {
        val html = try {
            httpGetHtml(embedUrl, STREAM_REFERER)
        } catch (e: Exception) {
            Log.w(TAG, "waaw.ac fetch failed: ${e.message}")
            return null
        }

        // The m3u8 URL is directly embedded in the HTML (no packed JS)
        val m3u8Pattern = Regex(
            """https?://[^"'<\s]+\.m3u8[^"'<\s]*""",
            RegexOption.IGNORE_CASE
        )
        val match = m3u8Pattern.find(html)
        if (match != null) {
            Log.d(TAG, "m3u8 extracted: ${match.value.take(80)}...")
            return match.value
        }

        return null
    }

    // =========================================================================
    // AniList title lookup
    // =========================================================================

    /**
     * Look up the English (or romaji) title for an AniList anime ID.
     *
     * The Tensei main app calls Mode B (retrieveStream) with only
     * `anilistId` + `episode` + `lang` — no anime name. We use this
     * fallback to resolve the title so we can search animetoast.cc.
     */
    private fun lookupAniListTitle(anilistId: String): String? {
        val query = """
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                title { english romaji }
              }
            }
        """.trimIndent()
        val payload = JSONObject().apply {
            put("query", query)
            put("variables", JSONObject().apply { put("id", anilistId.toIntOrNull() ?: return null) })
        }.toString()

        val body = httpPostJson("https://graphql.anilist.co", payload)
        val data = JSONObject(body)
        val title = data.getJSONObject("data").getJSONObject("Media").getJSONObject("title")
        return title.optString("english", "").ifBlank {
            title.optString("romaji", "").ifBlank { null }
        }
    }

    // =========================================================================
    // HTTP helpers
    // =========================================================================

    private fun httpGetJson(urlStr: String): String {
        return httpGet(urlStr, null, "application/json, */*;q=0.8")
    }

    private fun httpGetHtml(urlStr: String, referer: String? = null): String {
        return httpGet(urlStr, referer, "text/html,application/xhtml+xml,*/*;q=0.8")
    }

    private fun httpGet(
        urlStr: String,
        referer: String? = null,
        accept: String = "*/*;q=0.8",
    ): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", accept)
            setRequestProperty("Referer", referer ?: "$BASE/")
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                return conn.inputStream.bufferedReader().use { it.readText() }
            }
            val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw IOException("HTTP $code for $urlStr${if (err.isNotBlank()) ": ${err.take(200)}" else ""}")
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(urlStr: String, jsonBody: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json, */*;q=0.8")
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
        }
        try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                return conn.inputStream.bufferedReader().use { it.readText() }
            }
            val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw IOException("HTTP $code for $urlStr${if (err.isNotBlank()) ": ${err.take(200)}" else ""}")
        } finally {
            conn.disconnect()
        }
    }

    private fun buildPipeUrl(url: String, headers: Map<String, String>): String {
        if (headers.isEmpty()) return url
        val encoded = headers.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$url|$encoded"
    }
}
