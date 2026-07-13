package com.blissless.oni_extension_template

import android.content.Context

/**
 * Template scraper — implement your site's scraping logic here.
 *
 * Two entry points, both called by [ScraperProvider]:
 *
 *   1. [listChapters] — called when the user opens the chapter selection screen.
 *      Returns the full chapter list (metadata only, no image URLs). See the
 *      repo README for the expected response shape.
 *
 *   2. [scrape] — called when the user opens a specific chapter. Returns the
 *      image URLs for that chapter. The `chapter` parameter matches the
 *      `number` field you returned in [listChapters].
 *
 * Parameters received from the Oni main app:
 *   - `mangaName`  — English and/or Romaji title (from the `manga` URI param)
 *   - `anilistId`  — AniList ID (from the `anilistId` URI param; may be null)
 *   - `chapter`    — Chapter to fetch (scrape only). Accepts a plain number
 *                    (`"38"`), a decimal (`"1.5"`), a version suffix
 *                    (`"12v2"`), or a chapter title (`"Episode 38"`).
 *
 * Return a `Map<String, *>` (preferred) or a `List<*>` (legacy flat list).
 * [ScraperProvider.serializeResult] handles the JSON conversion either way.
 *
 * Reference implementation: https://github.com/Suntrax/atsumaru-extension
 */
object TemplateScraper {

    /**
     * List all chapters for a manga (metadata only — no image URLs).
     *
     * Called when the user opens the chapter selection screen. Your extension
     * should search its source site for the manga, fetch the chapter list, and
     * return it here. Images are fetched on-demand via [scrape] when the user
     * opens a chapter.
     *
     * Response shape (return as a `Map<String, *>`):
     * ```
     * mapOf(
     *     "totalChapters" to 353,
     *     "chapters" to listOf(
     *         mapOf(
     *             "number" to "1",
     *             "title" to "Episode 1",
     *             "id" to "chapter-internal-id-123",
     *             "index" to 0,
     *             "pageCount" to 42
     *         ),
     *         mapOf(
     *             "number" to "2",
     *             "title" to "Episode 2",
     *             "id" to "chapter-internal-id-124",
     *             "index" to 1,
     *             "pageCount" to 40
     *         )
     *         // ...
     *     )
     * )
     * ```
     *
     * On error:
     * ```
     * mapOf("error" to "No manga found for '$mangaName'.")
     * ```
     *
     * @param context    Application context (unused for HTTP; kept for parity).
     * @param mangaName  Manga title to search for.
     * @param anilistId  AniList ID (may be null).
     * @return A Map serializable to JSON.
     */
    fun listChapters(
        context: Context,
        mangaName: String?,
        anilistId: String?
    ): Any {
        // TODO: Implement your chapter-listing logic here.

        // Example:
        // return mapOf(
        //     "totalChapters" to 353,
        //     "chapters" to listOf(
        //         mapOf("number" to "1", "title" to "Episode 1",
        //               "id" to "ch-123", "index" to 0, "pageCount" to 42),
        //         mapOf("number" to "2", "title" to "Episode 2",
        //               "id" to "ch-124", "index" to 1, "pageCount" to 40)
        //     )
        // )

        return mapOf("error" to "TemplateScraper.listChapters() not implemented.")
    }

    /**
     * Fetch a single chapter's image URLs.
     *
     * Called when the user opens a specific chapter. The `chapter` parameter
     * matches the `number` field you returned in [listChapters].
     *
     * Response shape (return as a `Map<String, *>`):
     * ```
     * mapOf(
     *     "totalChapters" to 353,
     *     "chapter" to mapOf(
     *         "number" to chapter,
     *         "title"  to "Episode 1",
     *         "group"  to "Scanlation Group",
     *         "images" to listOf(
     *             "https://example.com/chapters/.../001.webp",
     *             "https://example.com/chapters/.../002.webp"
     *         )
     *     )
     * )
     * ```
     *
     * On error (include `totalChapters` when the error is "chapter not found"
     * so the UI can show the valid range):
     * ```
     * mapOf(
     *     "totalChapters" to 353,
     *     "error" to "Chapter '$chapter' not found. Available range: 1–353."
     * )
     * ```
     *
     * @param context    Application context (unused for HTTP; kept for parity).
     * @param mangaName  Manga title to search for.
     * @param anilistId  AniList ID (may be null).
     * @param chapter    Chapter identifier (number, decimal, or title).
     * @return A Map serializable to JSON.
     */
    fun scrape(
        context: Context,
        mangaName: String?,
        anilistId: String?,
        chapter: String?
    ): Any {
        // TODO: Implement your scraping logic here.

        return mapOf("error" to "TemplateScraper.scrape() not implemented.")
    }
}
