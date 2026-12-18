package eu.kanade.tachiyomi.extension.en.koharu

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * "Koharu" source: reads the library exposed by the local Koharu bridge HTTP server
 * (`koharu-bridge.ts`), a small workspace of `.khr` chapters with original and translated pages.
 *
 * Built against tachiyomix 1.6 (Mihon 0.20+), i.e. the suspend Source API:
 * getPopularManga / getLatestUpdates / getSearchManga / getMangaUpdate / getPageList, plus the
 * classic HttpSource.imageRequest hook for reader pages and ConfigurableSource for settings.
 */
class Koharu : HttpSource(), ConfigurableSource {

    override val name: String = "Koharu"
    override val lang: String = "en"
    override val supportsLatest: Boolean = true
    override val versionId: Int = 1

    // Mihon keeps per-source settings in "source_<id>" (ConfigurableSource.getSourcePreferences)
    // and backs the settings screen with the same file, so the gear writes what we read here.
    private val preferences: SharedPreferences by lazy {
        Injekt.get<Application>().getSharedPreferences("source_$id", Context.MODE_PRIVATE)
    }

    private val settings: KoharuSettings
        get() = KoharuSettings.read(preferences)

    // Read on every access: the server URL can be changed in the settings at any time.
    override val baseUrl: String
        get() = settings.baseUrl

    // -----------------------------------------------------------------------------------------
    // Auth & HTTP client
    // -----------------------------------------------------------------------------------------

    /** Adds the bearer token and Cloudflare Access service-token headers when configured. */
    private fun Headers.Builder.applyBridgeAuth(): Headers.Builder {
        val s = settings
        // OkHttp's Headers.Builder.set replaces any existing value instead of appending.
        if (s.token.isNotEmpty()) set("Authorization", "Bearer ${s.token}")
        if (s.cfClientId.isNotEmpty()) set("CF-Access-Client-Id", s.cfClientId)
        if (s.cfClientSecret.isNotEmpty()) set("CF-Access-Client-Secret", s.cfClientSecret)
        return this
    }

    private fun bridgeHeaders(): Headers = Headers.Builder().applyBridgeAuth().build()

    /**
     * Every request made through this source passes through this interceptor: API calls, reader
     * pages, downloads AND covers. Covers matter here: Mihon's MangaCoverFetcher fetches
     * `SManga.thumbnail_url` with `source.client` + `source.headers`, not with imageRequest, so
     * injecting the headers per request in the client is what keeps covers authenticated even
     * after the token or headers change (no `?token=` query fallback is needed).
     * Credentials are only attached to requests aimed at the configured bridge host/port.
     */
    override val client: OkHttpClient by lazy {
        network.client.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                val bridge = baseUrl.toHttpUrlOrNull()
                if (bridge != null && request.url.host == bridge.host && request.url.port == bridge.port) {
                    val headers = request.headers.newBuilder().applyBridgeAuth().build()
                    chain.proceed(request.newBuilder().headers(headers).build())
                } else {
                    chain.proceed(request)
                }
            }
            .build()
    }

    // `HttpSource.headers` is a lazy val, so this only seeds its first value; the client
    // interceptor above keeps every later request current even after settings change.
    override fun headersBuilder(): Headers.Builder = super.headersBuilder().applyBridgeAuth()

    // -----------------------------------------------------------------------------------------
    // Browse: popular / latest / search
    // -----------------------------------------------------------------------------------------

    override suspend fun getPopularManga(page: Int): MangasPage = libraryPage(page) { it }

    override suspend fun getLatestUpdates(page: Int): MangasPage = libraryPage(page) { series ->
        // Most recently updated workspace first; series without timestamps keep bridge order.
        series.sortedByDescending { s ->
            s.chapters.maxOfOrNull { it.updatedAt ?: Long.MIN_VALUE } ?: Long.MIN_VALUE
        }
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        libraryPage(page) { series -> filterSeries(series, query) }

    /**
     * The bridge library is one small list, so page 1 returns every match and no page has a
     * successor (`hasNextPage = false`); later pages are empty without contacting the bridge.
     */
    private suspend fun libraryPage(
        page: Int,
        transform: (List<KoharuSeries>) -> List<KoharuSeries>,
    ): MangasPage = withContext(Dispatchers.IO) {
        if (page > 1) return@withContext MangasPage(emptyList(), false)
        val mangas = transform(fetchLibrary()).map { it.toSManga() }
        MangasPage(mangas, false)
    }

    private fun KoharuSeries.toSManga(): SManga = SManga.create().apply {
        url = mangaUrl(this@toSManga.id)
        applySeries(this@toSManga, initialized = false)
    }

    /** Fills the bridge-provided series metadata. The cover URL is built from the current base URL. */
    private fun SManga.applySeries(series: KoharuSeries, initialized: Boolean) {
        title = series.title
        artist = series.artist
        // The bridge contract only guarantees `artist`; use it as author too when no author is given.
        author = series.author ?: series.artist
        description = series.description
        genre = null
        thumbnail_url = "$baseUrl/api/v1/covers/${encodePathSegment(series.id)}"
        status = SManga.ONGOING
        this.initialized = initialized
    }

    // -----------------------------------------------------------------------------------------
    // Details & chapters (tachiyomix 1.6 combines fetchMangaDetails + fetchChapterList here)
    // -----------------------------------------------------------------------------------------

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        if (!fetchDetails && !fetchChapters) return@withContext SMangaUpdate(manga, chapters)
        val seriesId = parseSeriesUrl(manga.url)
        val series = fetchLibrary().firstOrNull { it.id == seriesId }
            ?: throw Exception("Koharu: \"$seriesId\" is no longer in the bridge library")

        // Only touch the manga when details were requested; Mihon applies every returned field.
        if (fetchDetails) {
            manga.applySeries(series, initialized = true)
        }

        val updatedChapters = if (fetchChapters) {
            val s = settings
            selectChapters(
                chapters = series.chapters,
                preferOriginal = s.preferOriginal,
                listOtherVariant = s.listOtherVariant,
                showUntranslated = s.showUntranslated,
            ).map { it.toSChapter() }
        } else {
            chapters
        }
        SMangaUpdate(manga, updatedChapters)
    }

    private fun ChapterEntry.toSChapter(): SChapter = SChapter.create().apply {
        url = this@toSChapter.url
        name = this@toSChapter.name
        chapter_number = this@toSChapter.number
        scanlator = this@toSChapter.scanlator
        date_upload = toEpochMillis(this@toSChapter.updatedAt)
    }

    // -----------------------------------------------------------------------------------------
    // Pages & images
    // -----------------------------------------------------------------------------------------

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        val ref = parseChapterUrl(chapter.url)
        val s = settings
        val preferred = ref.variant ?: if (s.preferOriginal) VARIANT_ORIGINAL else VARIANT_TRANSLATED
        val other = if (preferred == VARIANT_ORIGINAL) VARIANT_TRANSLATED else VARIANT_ORIGINAL

        fun toPages(pages: List<KoharuPageInfo>): List<Page> {
            val base = baseUrl
            return pages.mapIndexed { position, page ->
                val url = absoluteUrl(base, page.url)
                Page(position, url = url, imageUrl = url)
            }
        }

        val pages = fetchPages(ref.chapterId, preferred)
        if (pages.isNotEmpty()) return@withContext toPages(pages)

        if (ref.variant != null) {
            // Extra entry ([JP] / [TL]): pinned to one variant, never falls back.
            throw Exception("Koharu: this chapter has no $preferred pages on the bridge")
        }

        // Main entries follow the "Pages" preference, but fall back to the other variant when the
        // preferred one has no pages (e.g. an untranslated chapter while Pages = Translated). The
        // bridge reports a zero-page variant as HTTP 404 "no such pages".
        val fallbackPages = fetchPages(ref.chapterId, other)
        if (fallbackPages.isEmpty()) {
            throw Exception("Koharu: this chapter has no pages on the bridge (neither $preferred nor $other)")
        }
        toPages(fallbackPages)
    }

    /** Returns an empty list when the bridge has no pages for that chapter/variant (HTTP 404). */
    private suspend fun fetchPages(chapterId: String, variant: String): List<KoharuPageInfo> {
        val url = "$baseUrl/api/v1/chapters/${encodePathSegment(chapterId)}/pages?as=$variant"
        val body = fetchText(url, notFoundIsNull = true) ?: return emptyList()
        return try {
            parsePages(body)
        } catch (e: JSONException) {
            throw Exception("Koharu bridge sent an unexpected page list for chapter \"$chapterId\": ${e.message}", e)
        }
    }

    // Page.imageUrl is already absolute, so Mihon normally never calls this; kept as a safety net.
    override suspend fun getImageUrl(page: Page): String =
        page.imageUrl ?: absoluteUrl(baseUrl, page.url)

    /**
     * Reader and download image request: attaches the bearer token + Cloudflare Access headers
     * explicitly (the client interceptor does the same, so page images stay authenticated even if
     * a caller swaps in its own HTTP client).
     */
    override fun imageRequest(page: Page): Request {
        val url = page.imageUrl ?: absoluteUrl(baseUrl, page.url)
        return GET(url, bridgeHeaders())
    }

    // The bridge serves only JSON and images, so "Open in WebView" lands on a bare response.
    override fun getMangaUrl(manga: SManga): String = "$baseUrl${manga.url}"
    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl${chapter.url}"

    // -----------------------------------------------------------------------------------------
    // Settings
    // -----------------------------------------------------------------------------------------

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        screen.addKoharuPreferences(preferences)
    }

    // -----------------------------------------------------------------------------------------
    // Bridge HTTP helpers
    // -----------------------------------------------------------------------------------------

    private suspend fun fetchLibrary(): List<KoharuSeries> {
        val body = fetchText("$baseUrl/api/v1/library") ?: throw Exception("Koharu bridge: library not found")
        return try {
            parseLibrary(body)
        } catch (e: JSONException) {
            throw Exception("Koharu bridge sent an unexpected /api/v1/library response: ${e.message}", e)
        }
    }

    /** GETs [url] with the bridge auth headers; returns null on 404 when [notFoundIsNull] is set. */
    private suspend fun fetchText(url: String, notFoundIsNull: Boolean = false): String? {
        val response = client.newCall(GET(url, bridgeHeaders())).await()
        response.use { res ->
            if (res.code == 404 && notFoundIsNull) return null
            if (!res.isSuccessful) {
                val hint = when (res.code) {
                    401, 403 -> " - check the bearer token and Cloudflare Access headers in the Koharu source settings"
                    404 -> " - not found on the Koharu bridge"
                    else -> ""
                }
                throw Exception("Koharu bridge returned HTTP ${res.code} for $url$hint")
            }
            return res.body.string()
        }
    }
}
