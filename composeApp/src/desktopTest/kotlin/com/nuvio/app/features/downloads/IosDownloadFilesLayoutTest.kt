package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosDownloadFilesLayoutTest {
    private fun sampleItem(
        title: String = "From",
        seasonNumber: Int? = 1,
        episodeNumber: Int? = 3,
        episodeTitle: String? = "Der Tag der Wahl",
        partLabel: String? = null,
        releaseInfo: String? = null,
        fileName: String = "From S01E03 Der Tag der Wahl_abc_1.mp4",
    ): DownloadItem = DownloadItem(
        id = "abc_1",
        contentType = if (seasonNumber != null) "series" else "movie",
        parentMetaId = "tmdb:124364",
        parentMetaType = if (seasonNumber != null) "series" else "movie",
        videoId = "tmdb:124364:1:3",
        title = title,
        seasonNumber = seasonNumber,
        episodeNumber = episodeNumber,
        episodeTitle = episodeTitle,
        partLabel = partLabel,
        releaseInfo = releaseInfo,
        streamTitle = title,
        providerName = "Huhu",
        sourceUrl = "https://example.invalid/video.mp4",
        fileName = fileName,
        status = DownloadStatus.Completed,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
    )

    @Test
    fun buildsSortedSeriesPathWithSeasonEpisodeAndGermanEpisodeTitle() {
        val item = sampleItem(
            title = "From",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Der Tag der Wahl",
        )
        assertEquals(
            "Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(item),
        )
    }

    @Test
    fun buildsSplitEpisodePathWithoutSlashesAndSupportsFourDigitEpisodes() {
        val part1 = sampleItem(
            title = "Detektiv Conan",
            seasonNumber = 1,
            episodeNumber = 5,
            episodeTitle = "Die Bombe im Super-Express",
            partLabel = "Teil 1/2",
            fileName = "Detektiv Conan S01E05_abc_1.ts",
        )
        val part2 = part1.copy(partLabel = "Teil 2/2")
        val ep1050 = sampleItem(
            title = "Detektiv Conan",
            seasonNumber = 1,
            episodeNumber = 1050,
            episodeTitle = "Ein schrecklicher Plan",
        )

        assertEquals(
            "Serien/Detektiv Conan/Staffel 01/Detektiv Conan - S01E05 - Die Bombe im Super-Express (Teil 1 von 2).mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(part1, extensionOverride = "mp4"),
        )
        assertEquals(
            "Serien/Detektiv Conan/Staffel 01/Detektiv Conan - S01E05 - Die Bombe im Super-Express (Teil 2 von 2).mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(part2, extensionOverride = "mp4"),
        )
        assertEquals(
            "Serien/Detektiv Conan/Staffel 01/Detektiv Conan - S01E1050 - Ein schrecklicher Plan.mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(ep1050),
        )
    }

    @Test
    fun buildsSeriesPathCleanlyWhenEpisodeTitleIsMissing() {
        val item = sampleItem(
            title = "From",
            seasonNumber = 2,
            episodeNumber = 1,
            episodeTitle = "   ",
        )
        assertEquals(
            "Serien/From/Staffel 02/From - S02E01.mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(item),
        )
    }

    @Test
    fun buildsMoviesFolderWithUmlautsColonReplacementAndReleaseYear() {
        val lotr = sampleItem(
            title = "Der Herr der Ringe: Die Gefährten",
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            releaseInfo = "2001-12-19",
            fileName = "lotr_1.mp4",
        )
        val noYear = sampleItem(
            title = "Inception",
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            releaseInfo = null,
            fileName = "inception_1.mp4",
        )
        val yearAlreadyInTitle = sampleItem(
            title = "Inception (2010)",
            seasonNumber = null,
            episodeNumber = null,
            episodeTitle = null,
            releaseInfo = "2010",
            fileName = "inception_2.mp4",
        )

        assertEquals(
            "Filme/Der Herr der Ringe - Die Gefährten (2001).mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(lotr),
        )
        assertEquals(
            "Filme/Inception.mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(noYear),
        )
        assertEquals(
            "Filme/Inception (2010).mp4",
            IosDownloadFilesLayout.buildFilesAppRelativePath(yearAlreadyInTitle),
        )
    }

    @Test
    fun sanitizesDangerousFileCharactersAndKeepsUtf8LengthsSafe() {
        val weird = sampleItem(
            title = ".../../../Rückkehr: Teil 1? *\"<>|",
            seasonNumber = 10,
            episodeNumber = 2,
            episodeTitle = "Ü".repeat(120),
            partLabel = "Teil 1/2",
        )
        val relPath = IosDownloadFilesLayout.buildFilesAppRelativePath(weird)
        assertTrue(relPath.startsWith("Serien/"))
        val segments = relPath.split('/')
        assertEquals(4, segments.size)
        assertFalse(segments.any { it.startsWith('.') || it == ".." })
        val fileName = segments.last()
        assertTrue(fileName.contains("S10E02"))
        assertTrue(fileName.contains("(Teil 1 von 2).mp4"))
        assertTrue(fileName.encodeToByteArray().size <= 200)
    }

    @Test
    fun detectsFmp4FromLeadingBytesSoHlsVoeBecomesMp4() {
        val fmp4Header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), '5'.code.toByte(),
        )
        assertEquals("mp4", IosDownloadFilesLayout.detectVideoContainerExtension(fmp4Header, "ts"))
        assertEquals("mov", IosDownloadFilesLayout.detectVideoContainerExtension(fmp4Header, "mov"))

        val tsHeader = ByteArray(192)
        tsHeader[0] = 0x47
        tsHeader[188] = 0x47
        assertEquals("ts", IosDownloadFilesLayout.detectVideoContainerExtension(tsHeader, "ts"))

        val mkvHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x00, 0x00, 0x00, 0x00)
        assertEquals("mkv", IosDownloadFilesLayout.detectVideoContainerExtension(mkvHeader, "mp4"))
        assertEquals("webm", IosDownloadFilesLayout.detectVideoContainerExtension(mkvHeader, "webm"))

        assertEquals("mp4", IosDownloadFilesLayout.detectVideoContainerExtension(ByteArray(0), "mp4"))
    }

    @Test
    fun distinguishesArtworkFromVideoFiles() {
        assertTrue(IosDownloadFilesLayout.isArtworkDownloadFile("m9abc_1-poster.jpg"))
        assertTrue(IosDownloadFilesLayout.isArtworkDownloadFile("m9abc_1-logo.PNG"))
        assertTrue(IosDownloadFilesLayout.isArtworkDownloadFile("m9abc_1-backdrop.webp"))
        assertFalse(IosDownloadFilesLayout.isArtworkDownloadFile("From S01E03.mp4"))
        assertFalse(IosDownloadFilesLayout.isArtworkDownloadFile("From S01E03.ts"))
        assertFalse(IosDownloadFilesLayout.isArtworkDownloadFile("From S01E03.mkv"))
    }

    @Test
    fun extractsContainerIndependentPathsAndKeepsSubtitleKeyStableAcrossResignAndExtensionChange() {
        val oldContainerTs = "/var/mobile/Containers/Data/Application/UUID-OLD/Documents/Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.ts"
        val newContainerMp4 = "/var/mobile/Containers/Data/Application/UUID-NEW/Documents/Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.mp4"

        assertEquals(
            "Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.mp4",
            IosDownloadFilesLayout.extractDocumentsRelativePath(newContainerMp4),
        )
        assertNull(
            IosDownloadFilesLayout.extractDocumentsRelativePath("/var/mobile/Documents/../etc/passwd"),
        )
        assertEquals(
            "artwork/abc_1-poster.jpg",
            IosDownloadFilesLayout.extractAppSupportRelativePath(
                "/var/mobile/Containers/Data/Application/UUID-OLD/Library/Application Support/WatchPartyDownloads/artwork/abc_1-poster.jpg",
            ),
        )
        assertEquals(
            IosDownloadFilesLayout.subtitleStorageKeyForVideoPath(oldContainerTs),
            IosDownloadFilesLayout.subtitleStorageKeyForVideoPath(newContainerMp4),
        )
    }

    @Test
    fun stagingKeyIsDeterministicFlatAndUnique() {
        val key1 = IosDownloadFilesLayout.stagingKeyFor("From S01E03 Der Tag der Wahl_abc_1.mp4")
        val key2 = IosDownloadFilesLayout.stagingKeyFor("From S01E03 Der Tag der Wahl_abc_1.mp4")
        val key3 = IosDownloadFilesLayout.stagingKeyFor("From S01E04 Ein Fels und ein weiter Ort_abc_2.mp4")

        assertEquals(key1, key2)
        assertNotEquals(key1, key3)
        assertFalse('/' in key1)
        assertFalse(".." in key1)
        assertTrue(key1.isNotBlank())
    }

    @Test
    fun detectsLegacyDownloadsThatNeedMigrationAndSkipsAlreadyMigratedFiles() {
        val target = "Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.mp4"
        val legacyPath = "/var/mobile/Containers/Data/Application/UUID-1/Documents/nuvio_downloads/From S01E03_abc_1.ts"
        val migratedOldUuid = "/var/mobile/Containers/Data/Application/UUID-1/Documents/$target"
        val migratedNewUuid = "/var/mobile/Containers/Data/Application/UUID-2/Documents/$target"
        val caseOnlyDifference = "/var/mobile/Containers/Data/Application/UUID-2/Documents/${target.lowercase()}"
        val wrongExtension = "/var/mobile/Containers/Data/Application/UUID-2/Documents/Serien/From/Staffel 01/From - S01E03 - Der Tag der Wahl.ts"

        assertTrue(IosDownloadFilesLayout.isLegacyNuvioDownloadsPath(legacyPath))
        assertTrue(IosDownloadFilesLayout.shouldMigrateCompletedDownload(legacyPath, target))
        assertTrue(IosDownloadFilesLayout.shouldMigrateCompletedDownload(wrongExtension, target))
        assertFalse(IosDownloadFilesLayout.isLegacyNuvioDownloadsPath(migratedNewUuid))
        assertFalse(IosDownloadFilesLayout.shouldMigrateCompletedDownload(migratedOldUuid, target))
        assertFalse(IosDownloadFilesLayout.shouldMigrateCompletedDownload(migratedNewUuid, target))
        assertFalse(IosDownloadFilesLayout.shouldMigrateCompletedDownload(caseOnlyDifference, target))
    }
}
