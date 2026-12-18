package eu.kanade.tachiyomi.extension.en.koharu

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder

/**
 * Pure (Android-free) logic for the Koharu bridge contract: JSON mapping, URL-safe chapter and
 * series links, chapter selection and natural ordering. Kept free of Mihon/OkHttp types so the
 * JVM unit tests in src/test can exercise it directly.
 */

/** `?as=` values understood by the bridge. */
internal const val VARIANT_TRANSLATED = "translated"
internal const val VARIANT_ORIGINAL = "original"
internal const val DEFAULT_SCANLATOR = "Koharu"

/** Pre-filled server URL shown in settings; the user replaces it with their PC's address. */
internal const val DEFAULT_BASE_URL = "http://192.168.1.10:8787"

// ---------------------------------------------------------------------------------------------
// Models (shape of the bridge JSON)
// ---------------------------------------------------------------------------------------------

internal data class KoharuSeries(
    val id: String,
    val title: String,
    val artist: String?,
    val author: String?,
    val description: String?,
    val source: String?,
    val chapters: List<KoharuChapter>,
)

internal data class KoharuChapter(
    val id: String,
    val title: String,
    val number: Float?,
    /** `pages` as reported by the bridge (either variant, or the total, depending on bridge version). */
    val pages: Int,
    val originalPages: Int,
    val translatedPages: Int,
    val hasOriginal: Boolean,
    val hasTranslated: Boolean,
    /**
     * Newest page mtime, or null when the bridge does not report one. koharu-bridge.ts sends
     * unix milliseconds; epoch seconds (the original API sketch) are tolerated too, see
     * [toEpochMillis].
     */
    val updatedAt: Long?,
    /**
     * English display title for this chapter's translated variant, from the series'
     * `chapter-titles.json`; null keeps [title]. Original entries always use [title].
     */
    val translatedTitle: String? = null,
    /** Optional custom label from the bridge (`scanlator`), e.g. "Machine-translated". */
    val label: String? = null,
) {
    fun pageCount(variant: String): Int = if (variant == VARIANT_ORIGINAL) originalPages else translatedPages
}

internal data class KoharuPageInfo(
    /** Bridge page number `i` (0-based). */
    val index: Int,
    /** Image path as returned by the bridge, normally `/api/v1/pages/...`. */
    val url: String,
    val ext: String?,
)

/** A chapter row Mihon can store, produced by [selectChapters]. */
internal data class ChapterEntry(
    val url: String,
    val chapterId: String,
    /** Page variant this entry always serves; encoded in [url] too. */
    val variant: String,
    val name: String,
    /** Scanlator label Mihon shows under the chapter title. */
    val scanlator: String,
    /** Chapter number for Mihon, or -1f when the bridge has none. */
    val number: Float,
    val updatedAt: Long?,
    val pages: Int,
)

// ---------------------------------------------------------------------------------------------
// Base URL, id encoding and links
// ---------------------------------------------------------------------------------------------

/** Trims whitespace and trailing slashes: `http://pc:8787/` -> `http://pc:8787`. */
internal fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')

private const val HEX = "0123456789abcdef"

/** Hex-encodes a bridge id (UTF-8) so it is safe inside a path segment, whatever it contains. */
internal fun encodeId(id: String): String = buildString(id.length * 2) {
    for (byte in id.toByteArray(Charsets.UTF_8)) {
        val value = byte.toInt() and 0xff
        append(HEX[value shr 4])
        append(HEX[value and 0x0f])
    }
}

/** Reverses [encodeId]; throws [IllegalArgumentException] on malformed input. */
internal fun decodeId(hex: String): String {
    require(hex.length % 2 == 0) { "odd hex length" }
    val bytes = ByteArray(hex.length / 2)
    for (i in bytes.indices) {
        val hi = Character.digit(hex[i * 2], 16)
        val lo = Character.digit(hex[i * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "not hex" }
        bytes[i] = ((hi shl 4) or lo).toByte()
    }
    return String(bytes, Charsets.UTF_8)
}

/** Percent-encodes a single URL path segment (`+` is not a space in paths). */
internal fun encodePathSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun mangaUrl(seriesId: String): String = "/series/${encodeId(seriesId)}"

/**
 * Link of a chapter entry pinned to the page variant it serves. The variant lives in the URL so
 * the title shown in Mihon and the pages requested can never disagree when the "Pages"
 * preference changes while a cached chapter list (e.g. the source catalogue) is still around.
 */
internal fun chapterVariantUrl(chapterId: String, variant: String): String =
    "/chapter/${encodeId(chapterId)}/$variant"

internal fun parseSeriesUrl(url: String): String {
    val path = url.trim().trimEnd('/')
    val prefix = "/series/"
    if (!path.startsWith(prefix)) throw IllegalArgumentException("Unrecognised Koharu series link: $url")
    val encoded = path.removePrefix(prefix)
    if (encoded.isEmpty() || '/' in encoded) throw IllegalArgumentException("Unrecognised Koharu series link: $url")
    return try {
        decodeId(encoded)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("Unrecognised Koharu series link: $url", e)
    }
}

internal data class ChapterRef(val chapterId: String, val variant: String?)

internal fun parseChapterUrl(url: String): ChapterRef {
    val parts = url.trim().trimEnd('/').trimStart('/').split('/')
    if (parts.size !in 2..3 || parts[0] != "chapter") {
        throw IllegalArgumentException("Unrecognised Koharu chapter link: $url")
    }
    val chapterId = try {
        decodeId(parts[1])
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("Unrecognised Koharu chapter link: $url", e)
    }
    val variant = parts.getOrNull(2)?.takeIf { it.isNotEmpty() }?.also {
        if (it != VARIANT_TRANSLATED && it != VARIANT_ORIGINAL) {
            throw IllegalArgumentException("Unknown Koharu page variant \"$it\" in $url")
        }
    }
    return ChapterRef(chapterId, variant)
}

/**
 * Converts a bridge `updatedAt` to epoch milliseconds for Mihon's `date_upload` (0 = unknown).
 * koharu-bridge.ts returns the newest page file's mtime in unix milliseconds; values small
 * enough to be epoch seconds (anything before year 5138 in seconds, i.e. < 1e11) are scaled up
 * so the original `updatedAt * 1000` contract keeps working too.
 */
internal fun toEpochMillis(updatedAt: Long?): Long {
    val t = updatedAt ?: return 0L
    if (t <= 0L) return 0L
    return if (t < 100_000_000_000L) t * 1000L else t
}

/** Resolves a bridge-supplied path (`/api/v1/pages/...`) against the configured base URL. */
internal fun absoluteUrl(baseUrl: String, url: String): String = when {
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> url
    url.startsWith("/") -> baseUrl + url
    else -> "$baseUrl/$url"
}

// ---------------------------------------------------------------------------------------------
// JSON parsing (org.json, available in Android and in the JVM tests)
// ---------------------------------------------------------------------------------------------

private val LEADING_NUMBER = Regex("""^-?\d+(?:\.\d+)?""")

/** Raw JSON value, or null when the key is absent or JSON `null`. */
private fun JSONObject.valueOrNull(key: String): Any? = opt(key)?.takeUnless { it === JSONObject.NULL }

private fun JSONObject.stringOrNull(key: String): String? =
    valueOrNull(key)?.toString()?.takeIf { it.isNotEmpty() }

private fun JSONObject.intOrNull(key: String): Int? = when (val value = valueOrNull(key)) {
    null -> null
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull() ?: value.trim().toDoubleOrNull()?.toInt()
    else -> null
}

private fun JSONObject.longOrNull(key: String): Long? = when (val value = valueOrNull(key)) {
    null -> null
    is Number -> value.toLong()
    is String -> value.trim().toLongOrNull() ?: value.trim().toDoubleOrNull()?.toLong()
    else -> null
}

private fun JSONObject.boolOrNull(key: String): Boolean? = when (val value = valueOrNull(key)) {
    null -> null
    is Boolean -> value
    is String -> when (value.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }
    is Number -> value.toInt() != 0
    else -> null
}

private fun JSONObject.floatOrNull(key: String): Float? = when (val value = valueOrNull(key)) {
    null -> null
    is Number -> value.toFloat()
    is String -> value.trim().toFloatOrNull() ?: LEADING_NUMBER.find(value.trim())?.value?.toFloatOrNull()
    else -> null
}

private fun JSONArray.jsonObjects(): List<JSONObject> =
    (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * Parses `GET /api/v1/library`. Accepts the contract shape `{ "series": [...] }` as well as a
 * bare array of series (the shape sketched in the design note).
 */
internal fun parseLibrary(json: String): List<KoharuSeries> {
    val root = JSONTokener(json).nextValue()
    val array = when (root) {
        is JSONObject -> root.optJSONArray("series") ?: JSONArray()
        is JSONArray -> root
        else -> throw JSONException("Unexpected /api/v1/library response")
    }
    return array.jsonObjects().map { parseSeries(it) }
}

internal fun parseSeries(json: JSONObject): KoharuSeries {
    val id = json.stringOrNull("id") ?: throw JSONException("Series without an id")
    return KoharuSeries(
        id = id,
        title = json.stringOrNull("title")?.trim()?.ifEmpty { null } ?: id,
        artist = json.stringOrNull("artist")?.trim()?.ifEmpty { null },
        author = json.stringOrNull("author")?.trim()?.ifEmpty { null },
        description = json.stringOrNull("description"),
        source = json.stringOrNull("source"),
        chapters = json.optJSONArray("chapters")?.jsonObjects().orEmpty().map { parseChapter(it) },
    )
}

internal fun parseChapter(json: JSONObject): KoharuChapter {
    val id = json.stringOrNull("id") ?: throw JSONException("Chapter without an id")
    val pages = json.intOrNull("pages") ?: 0
    val hasOriginal = json.boolOrNull("hasOriginal")
    val hasTranslated = json.boolOrNull("hasTranslated")
    // Older/newer bridges may omit one of the per-variant counters; fall back to `has*` + `pages`.
    val originalPages = json.intOrNull("originalPages") ?: if (hasOriginal == true) pages else 0
    val translatedPages = json.intOrNull("translatedPages") ?: if (hasTranslated == true) pages else 0
    return KoharuChapter(
        id = id,
        title = json.stringOrNull("title")?.trim()?.ifEmpty { null } ?: id,
        number = json.floatOrNull("number"),
        pages = pages,
        originalPages = originalPages,
        translatedPages = translatedPages,
        hasOriginal = hasOriginal ?: (originalPages > 0),
        hasTranslated = hasTranslated ?: (translatedPages > 0),
        updatedAt = json.longOrNull("updatedAt"),
        translatedTitle = json.stringOrNull("translatedTitle")?.trim()?.ifEmpty { null },
        label = json.stringOrNull("label")?.trim()?.ifEmpty { null },
    )
}

/**
 * Parses `GET /api/v1/chapters/{id}/pages`. Pages come back sorted by their bridge index `i`
 * (the list position is what Mihon uses; [KoharuPageInfo.index] is kept for diagnostics).
 */
internal fun parsePages(json: String): List<KoharuPageInfo> {
    val root = JSONTokener(json).nextValue()
    val array = when (root) {
        is JSONObject -> root.optJSONArray("pages") ?: return emptyList()
        is JSONArray -> root
        else -> throw JSONException("Unexpected /pages response")
    }
    val pages = ArrayList<KoharuPageInfo>(array.length())
    for (position in 0 until array.length()) {
        val page = array.optJSONObject(position) ?: continue
        val url = page.stringOrNull("url")?.takeIf { it.isNotBlank() } ?: continue
        pages += KoharuPageInfo(
            index = page.intOrNull("i") ?: position,
            url = url,
            ext = page.stringOrNull("ext"),
        )
    }
    return pages.sortedBy { it.index }
}

// ---------------------------------------------------------------------------------------------
// Library search and chapter selection
// ---------------------------------------------------------------------------------------------

/** Case-insensitive substring match on title, artist and author; a blank query matches all. */
internal fun filterSeries(series: List<KoharuSeries>, query: String): List<KoharuSeries> {
    val needle = query.trim()
    if (needle.isEmpty()) return series
    return series.filter { s ->
        s.title.contains(needle, ignoreCase = true) ||
            s.artist?.contains(needle, ignoreCase = true) == true ||
            s.author?.contains(needle, ignoreCase = true) == true
    }
}

/**
 * Natural comparison: digit runs compare numerically, text compares case-insensitively.
 * "Chapter 2" < "Chapter 10", "01 Title" == "1 Title".
 */
internal fun compareNatural(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var endA = i
            while (endA < a.length && a[endA].isDigit()) endA++
            var endB = j
            while (endB < b.length && b[endB].isDigit()) endB++
            val numA = a.substring(i, endA).trimStart('0')
            val numB = b.substring(j, endB).trimStart('0')
            if (numA.length != numB.length) return numA.length.compareTo(numB.length)
            val cmp = numA.compareTo(numB)
            if (cmp != 0) return cmp
            i = endA
            j = endB
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

/**
 * Mihon expects a source's chapter list from most to least recent: the first chapter returned
 * gets `sourceOrder = 0`, which the default "source order, descending" list shows first, and
 * the reader walks `sourceOrder` in reverse so "next chapter" moves 01 -> 02 -> 03.
 * Numbered chapters come first (highest number first); unnumbered chapters follow, in reverse
 * natural title order.
 */
internal val NEWEST_FIRST: Comparator<KoharuChapter> =
    compareBy<KoharuChapter> { it.number == null }
        .thenByDescending { it.number ?: 0f }
        .thenComparator { a, b -> compareNatural(b.title, a.title) }
        .thenBy { it.id }

/**
 * Turns the bridge's chapters into Mihon chapter entries according to the source settings.
 *
 * - Every entry is pinned to the variant its URL names. The main entry follows the "Pages"
 *   preference, falling back to the other variant when the preferred one has no pages; it is
 *   named after the variant it actually serves (translated entries use `translatedTitle` when
 *   the bridge sends one, originals keep `title`).
 * - Translated entries use the chapter's bridge `label` as their scanlator label when set
 *   (e.g. "Machine-translated"); originals and unlabelled chapters use "Koharu".
 * - `showUntranslated == false` hides chapters with no translated pages (main entries).
 * - `listOtherVariant == true` appends one extra entry per chapter when the other variant has
 *   pages and differs from the main entry, named `<base> [JP]` (originals) or `<base> [TL]`
 *   (translations), with the same translated-title rule for `<base>`. An untranslated chapter
 *   whose main entry already falls back to original pages does not get a duplicate `[JP]` entry.
 */
internal fun selectChapters(
    chapters: List<KoharuChapter>,
    preferOriginal: Boolean,
    listOtherVariant: Boolean,
    showUntranslated: Boolean,
): List<ChapterEntry> {
    val primary = if (preferOriginal) VARIANT_ORIGINAL else VARIANT_TRANSLATED
    val other = if (preferOriginal) VARIANT_TRANSLATED else VARIANT_ORIGINAL
    val otherSuffix = if (other == VARIANT_ORIGINAL) " [JP]" else " [TL]"

    val entries = ArrayList<ChapterEntry>(chapters.size * 2)
    for (chapter in chapters.sortedWith(NEWEST_FIRST)) {
        if (!showUntranslated && chapter.translatedPages == 0) continue

        val primaryPages = chapter.pageCount(primary)
        val otherPages = chapter.pageCount(other)
        val mainVariant = if (primaryPages > 0) primary else other
        val mainTranslated = mainVariant == VARIANT_TRANSLATED && chapter.translatedPages > 0
        val mainBase =
            if (mainTranslated) {
                chapter.translatedTitle ?: chapter.title
            } else {
                chapter.title
            }

        entries += ChapterEntry(
            url = chapterVariantUrl(chapter.id, mainVariant),
            chapterId = chapter.id,
            variant = mainVariant,
            name = mainBase,
            scanlator = if (mainTranslated) chapter.label ?: DEFAULT_SCANLATOR else DEFAULT_SCANLATOR,
            number = chapter.number ?: -1f,
            updatedAt = chapter.updatedAt,
            pages = if (primaryPages > 0) primaryPages else otherPages,
        )

        if (listOtherVariant && otherPages > 0 && other != mainVariant) {
            val otherTranslated = other == VARIANT_TRANSLATED && chapter.translatedPages > 0
            val otherBase =
                if (otherTranslated) {
                    chapter.translatedTitle ?: chapter.title
                } else {
                    chapter.title
                }
            entries += ChapterEntry(
                url = chapterVariantUrl(chapter.id, other),
                chapterId = chapter.id,
                variant = other,
                name = otherBase + otherSuffix,
                scanlator = if (otherTranslated) chapter.label ?: DEFAULT_SCANLATOR else DEFAULT_SCANLATOR,
                number = chapter.number ?: -1f,
                updatedAt = chapter.updatedAt,
                pages = otherPages,
            )
        }
    }
    return entries
}
