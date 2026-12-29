package com.anibox.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroBackdropSelectionTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val tmdbClient = TmdbLogoClient(secret = "unit-test-secret")
    private val mediaRepo = FnMediaRepository(apiClient = FnApiClient())

    @Test
    fun tmdbBackdropPrefersTopLevelBackdropPath() {
        val detail = json.parseToJsonElement(
            """
            {
              "backdrop_path": "/official_16x9.jpg",
              "images": {
                "backdrops": [
                  { "file_path": "/other.jpg", "width": 1920, "height": 1080 }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        assertEquals("/official_16x9.jpg", tmdbClient.pickBestBackdropPath(detail))
    }

    @Test
    fun tmdbBackdropSkipsPortraitAndPicksLargestLandscapeFromImages() {
        val detail = json.parseToJsonElement(
            """
            {
              "backdrop_path": null,
              "images": {
                "backdrops": [
                  { "file_path": "/portrait_thumb.jpg", "width": 400, "height": 600 },
                  { "file_path": "/hd_landscape.jpg", "width": 1280, "height": 720 },
                  { "file_path": "/fhd_landscape.jpg", "width": 1920, "height": 1080 }
                ]
              }
            }
            """.trimIndent(),
        ).jsonObject

        assertEquals("/fhd_landscape.jpg", tmdbClient.pickBestBackdropPath(detail))
    }

    @Test
    fun tmdbBackdropReturnsNullWhenMissing() {
        val detail = json.parseToJsonElement("""{"poster_path": "/only_poster.jpg"}""").jsonObject
        assertNull(tmdbClient.pickBestBackdropPath(detail))
    }

    @Test
    fun fnBackdropsArraySkipsFirstPortraitThumbAndPicksLargestLandscape() {
        val arr = json.parseToJsonElement(
            """
            [
              { "path": "/fn/portrait_small.jpg", "width": 320, "height": 480 },
              { "url": "/fn/landscape_hd.jpg", "w": 1280, "h": 720 },
              { "file_path": "/fn/landscape_4k.jpg", "width": 3840, "height": 2160 }
            ]
            """.trimIndent(),
        ).jsonArray

        assertEquals(
            "/fn/landscape_4k.jpg",
            mediaRepo.pickImagePathFromElement(arr, preferLandscape = true),
        )
    }

    @Test
    fun fnBackdropsStringArrayFallsBackToFirstNonBlank() {
        val arr = json.parseToJsonElement("""["", "null", "/fn/bd1.jpg", "/fn/bd2.jpg"]""").jsonArray
        assertEquals(
            "/fn/bd1.jpg",
            mediaRepo.pickImagePathFromElement(arr, preferLandscape = true),
        )
    }
}
