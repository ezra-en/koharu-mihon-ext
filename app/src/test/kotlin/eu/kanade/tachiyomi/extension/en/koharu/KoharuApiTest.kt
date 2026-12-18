package eu.kanade.tachiyomi.extension.en.koharu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONException
import java.net.URLDecoder

/**
 * Plain JVM tests for the bridge-contract logic (no Android framework, no device). The JSON
 * shapes below follow docs/mihon-extension-design.md and the bridge API contract.
 */
class KoharuApiTest {

    private val libraryJson = """
        {
          "series": [
            {
              "id": "Niwacchi にわっち(創作) (Pixiv)",
              "title": "Niwacchi Works",
              "artist": "Niwacchi",
              "description": "Short comics",
              "source": "https://www.pixiv.net/users/1",
              "cover": "/api/v1/covers/abc",
              "chapters": [
                { "id": "ch-10", "title": "10 Tenth", "number": 10, "pages": 20, "originalPages": 20, "translatedPages": 20, "hasOriginal": true, "hasTranslated": true, "updatedAt": 1765800100 },
                { "id": "ch-02", "title": "02 Second", "number": 2, "pages": 8, "originalPages": 8, "translatedPages": 0, "hasOriginal": true, "hasTranslated": false, "updatedAt": 1765800200 },
                { "id": "ch-x", "title": "Extra Special", "number": null, "pages": 4, "originalPages": 4, "translatedPages": 4, "hasOriginal": true, "hasTranslated": true }
              ]
            },
            {
              "id": "mono",
              "title": "MONO",
              "artist": null,
              "description": null,
              "cover": "/api/v1/covers/mono",
              "chapters": [
                { "id": "mono-01", "title": "01 Mono", "number": 1, "pages": 12, "originalPages": 12, "translatedPages": 12, "hasOriginal": true, "hasTranslated": true }
              ]
            }
          ]
        }
    """.trimIndent()

    // ---- library / pages JSON -----------------------------------------------------------------

    @Test
    fun parseLibraryReadsSeriesAndChapters() {
        val library = parseLibrary(libraryJson)
        assertEquals(2, library.size)

        val first = library[0]
        assertEquals("Niwacchi にわっち(創作) (Pixiv)", first.id)
        assertEquals("Niwacchi Works", first.title)
        assertEquals("Niwacchi", first.artist)
        assertNull(first.author)
        assertEquals("Short comics", first.description)
        assertEquals(3, first.chapters.size)

        val ch10 = first.chapters[0]
        assertEquals("ch-10", ch10.id)
        assertEquals(10f, ch10.number!!, 0f)
        assertEquals(20, ch10.originalPages)
        assertEquals(20, ch10.translatedPages)
        assertTrue(ch10.hasOriginal)
        assertTrue(ch10.hasTranslated)
        assertEquals(1765800100L, ch10.updatedAt)

        val ch02 = first.chapters[1]
        assertEquals(0, ch02.translatedPages)
        assertFalse(ch02.hasTranslated)
        assertNull(first.chapters[2].number)

        // Null artist / missing description / missing updatedAt must not break parsing.
        val mono = library[1]
        assertNull(mono.artist)
        assertNull(mono.description)
        assertNull(mono.chapters.single().updatedAt)
    }

    @Test
    fun parseLibraryAcceptsBareArrayAndDerivesMissingCounts() {
        // The design note sketched a bare array; some bridge versions may only send `pages` +
        // `has*`. Both must work.
        val json = """
            [
              {
                "id": 7,
                "title": "Numeric Id",
                "artist": "Someone",
                "chapters": [
                  { "id": 1, "title": "01 Only Original", "number": "1", "pages": 5, "hasOriginal": true, "hasTranslated": false },
                  { "id": 2, "title": "02 Only Translated", "number": 2.5, "pages": 6, "hasOriginal": false, "hasTranslated": true },
                  { "id": 3, "title": "03 Both", "number": 3, "pages": 9, "hasOriginal": true, "hasTranslated": true }
                ]
              }
            ]
        """.trimIndent()
        val series = parseLibrary(json).single()
        assertEquals("7", series.id)
        assertEquals(3, series.chapters.size)

        assertEquals(5, series.chapters[0].originalPages)
        assertEquals(0, series.chapters[0].translatedPages)
        assertEquals(0, series.chapters[1].originalPages)
        assertEquals(6, series.chapters[1].translatedPages)
        assertEquals(2.5f, series.chapters[1].number!!, 0f)
        assertEquals(9, series.chapters[2].originalPages)
        assertEquals(9, series.chapters[2].translatedPages)
        assertTrue(series.chapters[2].hasOriginal && series.chapters[2].hasTranslated)
    }

    @Test(expected = JSONException::class)
    fun parseLibraryRejectsSeriesWithoutId() {
        parseLibrary("""{ "series": [ { "title": "No id" } ] }""")
    }

    @Test
    fun parsePagesSortsByBridgeIndexAndSkipsBrokenEntries() {
        val json = """
            {
              "chapterId": "ch-10",
              "title": "10 Tenth",
              "variant": "translated",
              "pages": [
                { "i": 1, "url": "/api/v1/pages/ch-10/1.jpg?as=translated", "ext": "jpg", "width": 800, "height": 1200 },
                { "i": 0, "url": "/api/v1/pages/ch-10/0.jpg?as=translated", "ext": "jpg" },
                { "i": 2, "url": "" },
                { "i": 3, "url": "https://cdn.example/abs.png", "ext": "png" }
              ]
            }
        """.trimIndent()
        val pages = parsePages(json)
        assertEquals(listOf(0, 1, 3), pages.map { it.index })
        assertEquals("/api/v1/pages/ch-10/0.jpg?as=translated", pages[0].url)
        assertEquals("/api/v1/pages/ch-10/1.jpg?as=translated", pages[1].url)
        assertEquals("https://cdn.example/abs.png", pages[2].url)
    }

    @Test
    fun parsePagesReturnsEmptyForMissingPageArray() {
        assertTrue(parsePages("""{ "chapterId": "x", "pages": [] }""").isEmpty())
        assertTrue(parsePages("""{ "chapterId": "x" }""").isEmpty())
    }

    // ---- chapter selection --------------------------------------------------------------------

    @Test
    fun defaultSettingsListMainEntriesNewestFirst() {
        val chapters = parseLibrary(libraryJson)[0].chapters
        val entries = selectChapters(chapters, preferOriginal = false, listOtherVariant = false, showUntranslated = true)

        assertEquals(listOf("10 Tenth", "02 Second", "Extra Special"), entries.map { it.name })
        // Numbered chapters descend (newest first), unnumbered ones come last.
        assertEquals(listOf(10f, 2f, -1f), entries.map { it.number })
        // Main entries pin the variant they serve in both name and URL.
        assertEquals(listOf(VARIANT_TRANSLATED, VARIANT_ORIGINAL, VARIANT_TRANSLATED), entries.map { it.variant })
        entries.forEach { entry ->
            assertEquals(chapterVariantUrl(entry.chapterId, entry.variant), entry.url)
            assertTrue(entry.url.startsWith("/chapter/"))
            assertEquals(entry.variant, parseChapterUrl(entry.url).variant)
        }
        // "02 Second" has no translated pages, so its main entry falls back to 8 original pages.
        assertEquals(20, entries[0].pages)
        assertEquals(8, entries[1].pages)
        assertEquals(1765800200L, entries[1].updatedAt)
    }

    @Test
    fun naturalOrderPutsTenAfterTwo() {
        val chapters = listOf(
            KoharuChapter("b", "2 Second", 2f, 1, 1, 1, true, true, null),
            KoharuChapter("a", "10 Tenth", 10f, 1, 1, 1, true, true, null),
            KoharuChapter("c", "1 First", 1f, 1, 1, 1, true, true, null),
            KoharuChapter("d", "Side Story B", null, 1, 1, 1, true, true, null),
            KoharuChapter("e", "Side Story A", null, 1, 1, 1, true, true, null),
        )
        val entries = selectChapters(chapters, preferOriginal = false, listOtherVariant = false, showUntranslated = true)
        assertEquals(listOf("10 Tenth", "2 Second", "1 First", "Side Story B", "Side Story A"), entries.map { it.name })
    }

    @Test
    fun untranslatedChaptersAreHiddenWhenDisabled() {
        val chapters = parseLibrary(libraryJson)[0].chapters
        val entries = selectChapters(chapters, preferOriginal = false, listOtherVariant = true, showUntranslated = false)

        // "02 Second" has translatedPages == 0: hidden with its chapter.
        assertEquals(listOf("10 Tenth", "10 Tenth [JP]", "Extra Special", "Extra Special [JP]"), entries.map { it.name })
        assertTrue(entries.none { it.chapterId == "ch-02" })
    }

    @Test
    fun originalVariantIsListedAsJpEntryWhenEnabled() {
        val chapters = parseLibrary(libraryJson)[0].chapters
        val entries = selectChapters(chapters, preferOriginal = false, listOtherVariant = true, showUntranslated = true)

        assertEquals(
            listOf(
                "10 Tenth", "10 Tenth [JP]",
                "02 Second",
                "Extra Special", "Extra Special [JP]",
            ),
            entries.map { it.name },
        )

        // The untranslated chapter has only one entry (its main entry is already original).
        val second = entries[2]
        assertEquals(VARIANT_ORIGINAL, second.variant)
        assertEquals(chapterVariantUrl(second.chapterId, VARIANT_ORIGINAL), second.url)

        // Main and extra entries pin their own variants.
        val main = entries[0]
        val extra = entries[1]
        assertEquals(VARIANT_TRANSLATED, main.variant)
        assertEquals(chapterVariantUrl("ch-10", VARIANT_TRANSLATED), main.url)
        assertEquals(VARIANT_ORIGINAL, extra.variant)
        assertEquals("/chapter/${encodeId("ch-10")}/original", extra.url)
        assertEquals(20, extra.pages)
        assertEquals(10f, extra.number, 0f)

        // Same chapter number for both variants, identical timestamps.
        assertEquals(main.updatedAt, extra.updatedAt)
    }

    @Test
    fun translatedVariantIsListedAsTlEntryWhenOriginalIsPreferred() {
        val chapters = parseLibrary(libraryJson)[0].chapters
        val entries = selectChapters(chapters, preferOriginal = true, listOtherVariant = true, showUntranslated = true)

        assertEquals(
            listOf(
                "10 Tenth", "10 Tenth [TL]",
                "02 Second", // no translated pages -> only the main (original) entry
                "Extra Special", "Extra Special [TL]",
            ),
            entries.map { it.name },
        )
        assertEquals(VARIANT_ORIGINAL, entries[0].variant)
        assertEquals(chapterVariantUrl("ch-10", VARIANT_ORIGINAL), entries[0].url)
        val tl = entries[1]
        assertEquals(VARIANT_TRANSLATED, tl.variant)
        assertEquals("/chapter/${encodeId("ch-10")}/translated", tl.url)
        assertEquals(20, tl.pages)
    }

    @Test
    fun translatedTitleNamesOnlyTranslatedEntries() {
        val chapter = KoharuChapter(
            id = "ch-01",
            title = "01 灰原哀の手当て",
            number = 1f,
            pages = 2,
            originalPages = 2,
            translatedPages = 2,
            hasOriginal = true,
            hasTranslated = true,
            updatedAt = null,
            translatedTitle = "01 Ai Haibara's First Aid",
        )
        // Pages=Translated: main shows the English translated title; the listed original keeps Japanese.
        val translatedMain = selectChapters(
            listOf(chapter), preferOriginal = false, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(
            listOf("01 Ai Haibara's First Aid", "01 灰原哀の手当て [JP]"),
            translatedMain.map { it.name },
        )
        // Pages=Original: main stays Japanese; the listed translation gets the English title.
        val originalMain = selectChapters(
            listOf(chapter), preferOriginal = true, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(
            listOf("01 灰原哀の手当て", "01 Ai Haibara's First Aid [TL]"),
            originalMain.map { it.name },
        )
        // An untranslated chapter's main entry falls back to original pages and keeps the
        // Japanese title, with no duplicate [JP] entry.
        val raw = chapter.copy(translatedPages = 0, hasTranslated = false)
        val rawEntries = selectChapters(
            listOf(raw), preferOriginal = false, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(
            listOf("01 灰原哀の手当て"),
            rawEntries.map { it.name },
        )
        assertEquals(VARIANT_ORIGINAL, rawEntries.single().variant)
    }

    @Test
    fun parseChapterReadsTranslatedTitle() {
        val chapter = parseChapter(
            org.json.JSONObject(
                """{"id": "ch-01", "title": "01 灰原哀の手当て", "number": 1, "pages": 2, "originalPages": 2, "translatedPages": 2, "hasOriginal": true, "hasTranslated": true, "translatedTitle": "01 Ai Haibara's First Aid"}""",
            ),
        )
        assertEquals("01 灰原哀の手当て", chapter.title)
        assertEquals("01 Ai Haibara's First Aid", chapter.translatedTitle)
        assertEquals(null, parseChapter(org.json.JSONObject("""{"id": "ch-02", "title": "02 Only"}""")).translatedTitle)
    }

    @Test
    fun labelMarksOnlyTranslatedEntriesAsScanlator() {
        val chapter = KoharuChapter(
            id = "ch-15",
            title = "15 ドア前の灰原哀ちゃんのコ哀マンガ",
            number = 15f,
            pages = 1,
            originalPages = 1,
            translatedPages = 1,
            hasOriginal = true,
            hasTranslated = true,
            updatedAt = null,
            translatedTitle = "15 Ai Haibara at the Door",
            label = "Machine-translated",
        )
        val translatedMain = selectChapters(
            listOf(chapter), preferOriginal = false, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(listOf("Machine-translated", "Koharu"), translatedMain.map { it.scanlator })
        val originalMain = selectChapters(
            listOf(chapter), preferOriginal = true, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(listOf("Koharu", "Machine-translated"), originalMain.map { it.scanlator })
        val raw = chapter.copy(translatedPages = 0, hasTranslated = false)
        val rawEntries = selectChapters(
            listOf(raw), preferOriginal = false, listOtherVariant = true, showUntranslated = true,
        )
        assertEquals(listOf("Koharu"), rawEntries.map { it.scanlator })
    }

    @Test
    fun parseChapterReadsLabel() {
        val chapter = parseChapter(
            org.json.JSONObject(
                """{"id": "ch-15", "title": "15 Door", "translatedTitle": "15 Ai Haibara at the Door", "label": "Machine-translated"}""",
            ),
        )
        assertEquals("Machine-translated", chapter.label)
        assertEquals(null, parseChapter(org.json.JSONObject("""{"id": "ch-16", "title": "16"}""")).label)
    }

    @Test
    fun mainEntryUrlsFollowThePagesPreference() {
        val chapters = parseLibrary(libraryJson)[0].chapters
        val translated = selectChapters(chapters, preferOriginal = false, listOtherVariant = false, showUntranslated = true)
        val original = selectChapters(chapters, preferOriginal = true, listOtherVariant = false, showUntranslated = true)
        // Every main entry pins the variant it serves; flipping Pages changes the URL with the title.
        assertEquals(listOf(VARIANT_TRANSLATED, VARIANT_ORIGINAL, VARIANT_TRANSLATED), translated.map { it.variant })
        assertEquals(listOf(VARIANT_ORIGINAL, VARIANT_ORIGINAL, VARIANT_ORIGINAL), original.map { it.variant })
        assertEquals(chapterVariantUrl("ch-10", VARIANT_TRANSLATED), translated[0].url)
        assertEquals(chapterVariantUrl("ch-10", VARIANT_ORIGINAL), original[0].url)
    }

    // ---- links & encoding ---------------------------------------------------------------------

    @Test
    fun chapterLinksRoundTripUnicodeAndSpecialCharacters() {
        val ids = listOf(
            "ch-10",
            "01 灰原哀の手当て",
            "folder/sub dir/chapter 1+2 (final) #3?x=1&y=2%20",
            "0b6f7c2e-1a2b-4c3d-8e9f-0123456789ab",
        )
        for (id in ids) {
            assertEquals(id, decodeId(encodeId(id)))

            // Legacy variant-less links (cached before 1.6.3) still parse.
            val legacy = parseChapterUrl("/chapter/${encodeId(id)}")
            assertEquals(id, legacy.chapterId)
            assertNull(legacy.variant)

            val jp = parseChapterUrl(chapterVariantUrl(id, VARIANT_ORIGINAL))
            assertEquals(id, jp.chapterId)
            assertEquals(VARIANT_ORIGINAL, jp.variant)

            val tl = parseChapterUrl(chapterVariantUrl(id, VARIANT_TRANSLATED))
            assertEquals(id, tl.chapterId)
            assertEquals(VARIANT_TRANSLATED, tl.variant)

            // Encoded links are pure URL-safe hex inside the path.
            for (url in listOf(chapterVariantUrl(id, VARIANT_ORIGINAL), chapterVariantUrl(id, VARIANT_TRANSLATED))) {
                val encoded = url.split('/')[2]
                assertTrue(encoded.all { it in "0123456789abcdef" })
            }

            assertEquals(id, parseSeriesUrl(mangaUrl(id)))
        }
    }

    @Test
    fun malformedLinksAreRejected() {
        for (bad in listOf("/chapter/zz", "/chapter/abc", "/chapter/61/original/x", "/chapter/6162/unknown", "/series/611", "/other/6162", "/chapter/")) {
            var threw = false
            try {
                if (bad.startsWith("/series") || bad.startsWith("/other")) parseSeriesUrl(bad) else parseChapterUrl(bad)
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("expected rejection of $bad", threw)
        }
    }

    @Test
    fun pathSegmentsArePercentEncodedForUrls() {
        val id = "Niwacchi にわっち(創作) (Pixiv)"
        val encoded = encodePathSegment(id)
        assertFalse(encoded.contains("+"))
        assertFalse(encoded.contains(" "))
        assertEquals(id, URLDecoder.decode(encoded, "UTF-8"))
    }

    @Test
    fun baseUrlNormalisationAndAbsolutePageUrls() {
        assertEquals("http://192.168.1.10:8787", normalizeBaseUrl("  http://192.168.1.10:8787/  "))
        assertEquals("https://koharu.example.com", normalizeBaseUrl("https://koharu.example.com///"))

        val base = "https://koharu.example.com"
        assertEquals("$base/api/v1/pages/c/0.jpg?as=translated", absoluteUrl(base, "/api/v1/pages/c/0.jpg?as=translated"))
        assertEquals("$base/api/v1/pages/c/0.jpg", absoluteUrl(base, "api/v1/pages/c/0.jpg"))
        assertEquals("https://cdn.example/0.jpg", absoluteUrl(base, "https://cdn.example/0.jpg"))
        assertEquals("http://other/0.jpg", absoluteUrl(base, "http://other/0.jpg"))
    }

    // ---- search / library helpers -------------------------------------------------------------

    @Test
    fun filterSeriesMatchesTitleArtistAndAuthorCaseInsensitively() {
        val library = parseLibrary(libraryJson)
        assertEquals(2, filterSeries(library, "").size)
        assertEquals(2, filterSeries(library, "   ").size)
        assertEquals(listOf("Niwacchi Works"), filterSeries(library, "niwacchi").map { it.title })
        assertEquals(listOf("Niwacchi Works"), filterSeries(library, "WORKS").map { it.title })
        assertEquals(listOf("MONO"), filterSeries(library, "mono").map { it.title })
        assertTrue(filterSeries(library, "no such series").isEmpty())

        val withAuthor = library + KoharuSeries("s", "Title", null, "Author Name", null, null, emptyList())
        assertEquals(listOf("s"), filterSeries(withAuthor, "author").map { it.id })
    }

    @Test
    fun compareNaturalHandlesNumbersAndCase() {
        assertTrue(compareNatural("2 Second", "10 Tenth") < 0)
        assertTrue(compareNatural("10 Tenth", "2 Second") > 0)
        assertEquals(0, compareNatural("01 Title", "1 Title"))
        assertEquals(0, compareNatural("abc", "ABC"))
        assertTrue(compareNatural("chapter 1", "chapter 1.5") < 0)
        assertTrue(compareNatural("a", "a1") < 0)
    }

    @Test
    fun updatedAtAcceptsBridgeMillisecondsAndLegacySeconds() {
        // koharu-bridge.ts sends unix milliseconds (page mtime) ...
        assertEquals(1797301070695L, toEpochMillis(1797301070695L))
        // ... while the original API sketch implied epoch seconds.
        assertEquals(1797301070000L, toEpochMillis(1797301070L))
        assertEquals(0L, toEpochMillis(null))
        assertEquals(0L, toEpochMillis(0L))
        assertEquals(0L, toEpochMillis(-5L))
    }

    @Test
    fun parsesRealBridgeShapeWithCompositeChapterIds() {
        // Captured from koharu-bridge.ts: sha1 series id, "<seriesId>:<base64url>" chapter ids,
        // titles with a leading number, millisecond timestamps, auto variant URLs.
        val json = """
            {
              "series": [
                {
                  "id": "a12fce243a20e5f952eaff40a1a02c5b14a648ac",
                  "title": "〇〇な灰原哀ちゃんのコ哀マンガ",
                  "artist": "にわっち(創作)",
                  "description": null,
                  "source": "https://www.pixiv.net/user/107886089/series/247042",
                  "cover": "/api/v1/covers/a12fce243a20e5f952eaff40a1a02c5b14a648ac",
                  "chapters": [
                    {
                      "id": "a12fce243a20e5f952eaff40a1a02c5b14a648ac:MDEg54Gw5Y6f5ZOA44Gu5omL5b2T44Gm",
                      "title": "01 灰原哀の手当て",
                      "number": 1,
                      "pages": 2,
                      "originalPages": 2,
                      "translatedPages": 2,
                      "hasOriginal": true,
                      "hasTranslated": true,
                      "updatedAt": 1797301070695
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val series = parseLibrary(json).single()
        val chapter = series.chapters.single()
        val entries = selectChapters(series.chapters, preferOriginal = false, listOtherVariant = true, showUntranslated = true)
        assertEquals(2, entries.size)
        assertEquals(chapter.id, parseChapterUrl(entries[0].url).chapterId)
        assertEquals(VARIANT_TRANSLATED, parseChapterUrl(entries[0].url).variant)
        assertEquals(VARIANT_ORIGINAL, parseChapterUrl(entries[1].url).variant)
        assertEquals(1797301070695L, toEpochMillis(entries[0].updatedAt))
        // The chapter id must survive percent-encoding as a single path segment.
        val segment = encodePathSegment(chapter.id)
        assertTrue(segment.startsWith("a12fce243a20e5f952eaff40a1a02c5b14a648ac%3A"))
        assertEquals(chapter.id, URLDecoder.decode(segment, "UTF-8"))

        val pages = parsePages(
            """
            {"chapterId":"${chapter.id}","title":"01 灰原哀の手当て","variant":"translated","pages":[
              {"i":0,"url":"/api/v1/pages/${chapter.id}/0?as=translated","ext":"png","width":null,"height":null},
              {"i":1,"url":"/api/v1/pages/${chapter.id}/1?as=translated","ext":"png","width":null,"height":null}
            ]}
            """.trimIndent(),
        )
        assertEquals(2, pages.size)
        assertEquals(
            "http://192.168.1.10:8787/api/v1/pages/${chapter.id}/0?as=translated",
            absoluteUrl("http://192.168.1.10:8787", pages[0].url),
        )
    }

    @Test
    fun chapterCountFallsBackToOtherVariantOnlyInMainEntry() {
        val ch = KoharuChapter("only-original", "01 Raw", 1f, 5, 5, 0, true, false, null)
        val entries = selectChapters(listOf(ch), preferOriginal = false, listOtherVariant = true, showUntranslated = true)
        assertEquals(listOf("01 Raw"), entries.map { it.name })
        assertEquals(VARIANT_ORIGINAL, entries[0].variant)
        assertEquals(5, entries[0].pages)
    }
}
