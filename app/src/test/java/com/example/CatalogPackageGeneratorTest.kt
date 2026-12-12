package com.example

import com.example.data.catalog.AnimeInsertRecord
import com.example.data.catalog.CatalogDeltaStreamParser
import com.example.data.catalog.FieldPatch
import com.example.data.catalog.publisher.CatalogGenerationInput
import com.example.data.catalog.publisher.CatalogPackageGenerator
import com.example.data.catalog.publisher.CatalogSnapshot
import com.example.data.catalog.remote.ManifestParseResult
import com.example.data.catalog.remote.RemoteCatalogManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.security.MessageDigest
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CatalogPackageGeneratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleInsert(
        animeId: Int,
        title: String,
        type: String = "TV",
        score: Double? = 8.5,
        episodes: Int? = 12,
        status: String? = "Finished Airing",
        isActive: Boolean = true
    ): AnimeInsertRecord = AnimeInsertRecord(
        animeId = animeId,
        title = title,
        englishTitle = title,
        synopsis = "Synopsis for $title",
        type = type,
        source = "Original",
        episodes = episodes,
        status = status,
        duration = "24 min",
        rating = "PG-13",
        year = 2026,
        season = "Summer",
        score = score,
        scoredBy = 10_000,
        members = 30_000,
        favorites = 500,
        rank = 150,
        popularity = 200,
        genres = listOf("Action", "Sci-Fi"),
        studios = listOf("Sunrise"),
        coverUrl = null,
        franchiseId = null,
        installmentOrder = null,
        isActive = isActive,
        supersededByAnimeId = null,
        metadataSource = "test-source",
        metadataUpdatedAt = 1_790_000_000_000L
    )

    @Test
    fun generator_producesValidDeltaAndManifest_acceptedByAndroidParser() {
        val outputDir = tempFolder.newFolder("generated_catalog")
        val insertRecord = sampleInsert(animeId = 999_001, title = "Generated Delta Feature")

        val input = CatalogGenerationInput(
            packageId = "test_delta_1_2",
            packageVersion = 1,
            requiredBaseCatalogVersion = 1,
            targetCatalogVersion = 2,
            minCompatibleAppVersionCode = 3,
            inserts = listOf(insertRecord),
            releaseNotes = "Test incremental update package"
        )

        val result = CatalogPackageGenerator.generateDeltaAndManifest(
            input = input,
            outputDir = outputDir,
            downloadBaseUrl = "https://github.com/Realhalimhote/Animend-2.0/releases/download/catalog-seq-2"
        )

        assertTrue(result.deltaFile.exists())
        assertTrue(result.manifestFile.exists())
        assertEquals(result.deltaFile.length(), result.sizeBytes)
        assertNotNull(result.fileSha256)
        assertEquals(64, result.fileSha256.length)
        assertEquals(64, result.payloadSha256.length)

        val parseResult = RemoteCatalogManifestParser.parse(result.manifestBytes.inputStream())
        assertTrue("Manifest must parse successfully", parseResult is ManifestParseResult.Valid)
        val parsedManifest = (parseResult as ManifestParseResult.Valid).manifest
        assertEquals(2, parsedManifest.latestCatalogSequence)
        assertEquals(1, parsedManifest.packages.size)

        val pkg = parsedManifest.packages.single()
        assertEquals("test_delta_1_2", pkg.packageId)
        assertEquals(1, pkg.packageVersion)
        assertEquals(1, pkg.requiredBaseSequence)
        assertEquals(2, pkg.targetSequence)
        assertEquals(3, pkg.minAppVersionCode)
        assertEquals(result.sizeBytes, pkg.sizeBytes)
        assertEquals(result.fileSha256, pkg.sha256)

        val deltaManifest = result.deltaFile.inputStream().use { inputStrm ->
            CatalogDeltaStreamParser.validateStream(inputStrm)
        }
        assertEquals("test_delta_1_2", deltaManifest.packageId)
        assertEquals(1, deltaManifest.packageVersion)
        assertEquals(1, deltaManifest.requiredBaseCatalogVersion)
        assertEquals(2, deltaManifest.targetCatalogVersion)
        assertEquals(result.payloadSha256, deltaManifest.payloadSha256)
        assertEquals(1, deltaManifest.counts.inserts)
        assertEquals(0, deltaManifest.counts.patches)
        assertEquals(0, deltaManifest.counts.deactivations)
        val actualDeltaFileSha = MessageDigest.getInstance("SHA-256")
            .digest(result.deltaFile.readBytes())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        assertEquals(actualDeltaFileSha, result.fileSha256)
        assertEquals(actualDeltaFileSha, pkg.sha256)
        assertNotEquals(
            "Descriptor file sha256 and canonical payloadSha256 must remain distinct",
            pkg.sha256,
            deltaManifest.payloadSha256
        )
    }

    @Test
    fun diffSnapshots_emitsMinimalPatchesInsertsDeactivations_andExcludesNonAnimeTypes() {
        val prev = CatalogSnapshot(
            catalogSequence = 1,
            entries = listOf(
                sampleInsert(animeId = 10, title = "Unchanged Series"),
                sampleInsert(animeId = 20, title = "Patched Series", episodes = 12, status = "Currently Airing", score = 7.9),
                sampleInsert(animeId = 30, title = "Removed Promo", isActive = true)
            )
        )
        val curr = CatalogSnapshot(
            catalogSequence = 2,
            entries = listOf(
                sampleInsert(animeId = 10, title = "Unchanged Series"),
                sampleInsert(animeId = 20, title = "Patched Series", episodes = 24, status = "Finished Airing", score = 8.4),
                sampleInsert(animeId = 30, title = "Removed Promo", type = "PV", isActive = false),
                sampleInsert(animeId = 40, title = "New Movie Release", type = "Movie"),
                sampleInsert(animeId = 50, title = "Excluded Music Video", type = "Music")
            )
        )

        val ops = CatalogPackageGenerator.diffSnapshots(prev, curr)
        assertEquals(listOf(40), ops.inserts.map { it.animeId })
        assertEquals(listOf(30), ops.deactivations.map { it.animeId })
        assertEquals(1, ops.patches.size)
        val patch = ops.patches.single()
        assertEquals(20, patch.animeId)
        assertEquals(FieldPatch.Unchanged, patch.title)
        assertEquals(FieldPatch.Set(24), patch.episodes)
        assertEquals(FieldPatch.Set("Finished Airing"), patch.status)
        assertEquals(FieldPatch.Set(8.4), patch.score)
    }

    @Test
    fun generator_rejectsInvalidVersionOrdering() {
        val outputDir = tempFolder.newFolder("invalid_catalog")
        val input = CatalogGenerationInput(
            packageId = "invalid_delta",
            packageVersion = 1,
            requiredBaseCatalogVersion = 2,
            targetCatalogVersion = 1,
            minCompatibleAppVersionCode = 3
        )

        var thrown = false
        try {
            CatalogPackageGenerator.generateDeltaAndManifest(
                input = input,
                outputDir = outputDir,
                downloadBaseUrl = "https://example.com"
            )
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue("Generator must reject target version <= required base version", thrown)
    }
}
