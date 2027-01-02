package com.illusion.app.data.local.entity

import com.illusion.app.domain.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseSortTest {
    @Test
    fun sameYearIsOrderedByFullDate() {
        val sorted = listOf(
            film("b", 2003, "2003-11-05"),
            film("a", 2003, "2003-05-15"),
            film("c", 1999, "1999-03-31"),
        ).sortedWith(byReleaseDate)
        assertEquals(listOf("c", "a", "b"), sorted.map { it.stableId })
    }

    @Test
    fun missingDateGoesToEndOfItsYearAndNoYearToTheVeryEnd() {
        val sorted = listOf(
            film("noYear", null, null),
            film("yearOnly", 2003, null),
            film("garbage", 2003, "скоро"),
            film("dated", 2003, "2003-12-30"),
            film("next", 2004, "2004-01-01"),
        ).sortedWith(byReleaseDate)
        assertEquals(listOf("dated", "garbage", "yearOnly", "next", "noYear"), sorted.map { it.stableId })
    }

    private fun film(id: String, year: Int?, premiered: String?) = MediaItemEntity(
        stableId = id,
        sourceId = 1L,
        filePath = "films/$id.mkv",
        category = Category.entries.first(),
        title = id,
        originalTitle = null,
        year = year,
        genres = emptyList(),
        rating = null,
        country = null,
        runtimeMinutes = null,
        plot = null,
        director = emptyList(),
        actors = emptyList(),
        collectionName = null,
        posterPath = null,
        fanartPath = null,
        seasonNumber = null,
        episodeNumber = null,
        seriesStableId = null,
        dateAdded = 0L,
        sizeBytes = 1L,
        subtitlePaths = emptyList(),
        premiered = premiered,
    )
}
