package io.github.ppuetsch.restic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class ForgetPruneCheckStatsTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    private lateinit var fixture: RepositoryFixture

    private val restic: Restic get() = fixture.restic

    @BeforeEach
    fun createFixtureWithThreeSnapshots() {
        fixture = RepositoryFixture(temporaryDirectory)
        fixture.backup { tag("old") }
        fixture.source.resolve("a.txt").writeText("changed once")
        fixture.backup { tag("middle") }
        fixture.source.resolve("a.txt").writeText("changed twice")
        fixture.backup { tag("new") }
    }

    @Test
    fun `forget dry run reports but does not remove`() {
        val result =
            restic.forget {
                keepLast(1)
                dryRun()
            }
        assertEquals(2, result.removedSnapshots().size)
        assertEquals(
            1,
            result.groups
                .single()
                .keep.size,
        )
        assertTrue(
            result.groups
                .single()
                .reasons
                .isNotEmpty(),
        )
        assertEquals(3, restic.snapshots().size)
    }

    @Test
    fun `forget keep last removes older snapshots`() {
        val result = restic.forget { keepLast(1) }
        assertEquals(2, result.removedSnapshots().size)
        assertEquals(listOf("new"), restic.snapshots().single().tags)
    }

    @Test
    fun `forget by snapshot id`() {
        val oldest = restic.snapshots().first { it.tags == listOf("old") }
        restic.forget { snapshotId(oldest.id) }
        assertEquals(2, restic.snapshots().size)
        assertFalse(restic.snapshots().any { it.id == oldest.id })
    }

    @Test
    fun `forget keep tag filters and grouping`() {
        restic.forget {
            keepTag("old")
            keepTag("new")
            groupBy("host")
            compact()
        }
        assertEquals(setOf("old", "new"), restic.snapshots().flatMap { it.tags }.toSet())
    }

    @Test
    fun `forget with host path and tag filters only considers matching snapshots`() {
        val result =
            restic.forget {
                host("nobody")
                keepLast(1)
                dryRun()
            }
        assertEquals(0, result.removedSnapshots().size)
        val matching =
            restic.forget {
                tag("old")
                path(fixture.source.toString())
                keepLast(1)
                unsafeAllowRemoveAll()
                dryRun()
            }
        assertEquals(0, matching.removedSnapshots().size)
    }

    @Test
    fun `forget refuses to remove the last snapshot of a group without the unsafe flag`() {
        assertThrows<ResticFailedException> {
            restic.forget {
                keepLast(0)
                host(restic.snapshots().first().hostname)
            }
        }
        assertEquals(3, restic.snapshots().size)
        restic.forget {
            keepLast(0)
            host(restic.snapshots().first().hostname)
            unsafeAllowRemoveAll()
        }
        assertEquals(0, restic.snapshots().size)
    }

    @Test
    fun `forget accepts all calendar based keep rules`() {
        val result =
            restic.forget {
                keepHourly(1)
                keepDaily(1)
                keepWeekly(1)
                keepMonthly(1)
                keepYearly(1)
                keepWithin("1d")
                keepWithinHourly("1d")
                keepWithinDaily("1d")
                keepWithinWeekly("1d")
                keepWithinMonthly("1d")
                keepWithinYearly("1d")
                dryRun()
            }
        assertEquals(0, result.removedSnapshots().size)
    }

    @Test
    fun `forget accepts unlimited keep counts`() {
        val result =
            restic.forget {
                keepLastUnlimited()
                keepHourlyUnlimited()
                keepDailyUnlimited()
                keepWeeklyUnlimited()
                keepMonthlyUnlimited()
                keepYearlyUnlimited()
                dryRun()
            }
        assertEquals(0, result.removedSnapshots().size)
    }

    @Test
    fun `forget with prune removes data and forwards whatever prune prints`() {
        val packsBefore = restic.list(ListObjectType.PACKS).size
        val lines = mutableListOf<String>()
        val result =
            restic.forget(
                ForgetOptions
                    .builder()
                    .keepLast(1)
                    .prune()
                    .maxUnused("0")
                    .build(),
                lines::add,
            )

        assertEquals(2, result.removedSnapshots().size)
        assertTrue(restic.list(ListObjectType.PACKS).size < packsBefore)
        assertEquals(result.pruneOutputLines, lines)
    }

    @Test
    fun `forget output that is not json is never parsed as the group document`() {
        val fake =
            FakeRestic(
                temporaryDirectory.resolve("fake").also(Files::createDirectories),
                "out []",
                "out [0:00] 100.00%  3 / 3 snapshots",
            )

        val result =
            fake.restic().forget(
                ForgetOptions
                    .builder()
                    .keepLast(1)
                    .prune()
                    .build(),
            )

        assertEquals(listOf("[0:00] 100.00%  3 / 3 snapshots"), result.pruneOutputLines)
    }

    @Test
    fun `forget accepts all prune tuning flags`() {
        restic.forget {
            keepLast(2)
            prune()
            maxRepackSize("1M")
            repackCacheableOnly()
            repackSmallerThan("1M")
            repackUncompressed()
        }
        assertEquals(2, restic.snapshots().size)
    }

    @Test
    fun `prune frees space after forget`() {
        restic.forget { keepLast(1) }
        val result = restic.maintenance().prune()
        assertTrue(result.bytesFreed!! > 0, result.outputLines.toString())
        assertTrue(restic.maintenance().check().isHealthy())
    }

    @Test
    fun `prune dry run and tuning flags`() {
        restic.forget { keepLast(1) }
        val lines = mutableListOf<String>()
        restic.maintenance().prune(
            PruneOptions
                .builder()
                .dryRun()
                .maxUnused("5%")
                .maxRepackSize("10M")
                .repackSmall()
                .build(),
            lines::add,
        )
        assertTrue(lines.isNotEmpty())
        restic.maintenance().prune {
            repackCacheableOnly()
            repackSmallerThan("1M")
            repackUncompressed()
        }
    }

    @Test
    fun `check of a healthy repository`() {
        val result = restic.maintenance().check()
        assertTrue(result.isHealthy())
        assertEquals(0, result.errorCount)
        assertEquals(emptyList<String>(), result.brokenPacks)
        assertFalse(result.suggestRepairIndex)
    }

    @Test
    fun `check with read data variants`() {
        assertTrue(restic.maintenance().check { readData() }.isHealthy())
        assertTrue(restic.maintenance().check { readDataSubset("1/2") }.isHealthy())
        assertTrue(restic.maintenance().check { withCache() }.isHealthy())
    }

    @Test
    fun `check detects a missing pack`() {
        val dataDirectory = fixture.repository.resolve("data")
        val pack = Files.walk(dataDirectory).use { stream -> stream.filter { Files.isRegularFile(it) }.findFirst().orElseThrow() }
        Files.delete(pack)
        val result = restic.maintenance().check { readData() }
        assertFalse(result.isHealthy())
        assertTrue(result.errorCount > 0 || result.errorMessages.isNotEmpty())
    }

    @Test
    fun `stats in the default mode`() {
        val stats = restic.maintenance().stats()
        assertEquals(3, stats.snapshotsCount)
        assertTrue(stats.totalSize > 0)
        assertTrue(stats.totalFileCount!! > 0)
    }

    @Test
    fun `stats modes`() {
        val raw = restic.maintenance().stats { mode(StatsMode.RAW_DATA) }
        assertNotNull(raw.totalBlobCount)
        assertNotNull(raw.totalUncompressedSize)
        assertNotNull(raw.compressionRatio)
        assertNotNull(raw.compressionProgress)
        assertNotNull(raw.compressionSpaceSaving)
        assertNull(raw.totalFileCount)

        assertNotNull(restic.maintenance().stats { mode(StatsMode.BLOBS_PER_FILE) }.totalBlobCount)
        assertTrue(restic.maintenance().stats { mode(StatsMode.FILES_BY_CONTENTS) }.totalSize > 0)
        assertTrue(restic.maintenance().stats { mode(StatsMode.RESTORE_SIZE) }.totalSize > 0)
    }

    @Test
    fun `stats can be restricted to snapshots`() {
        val first = restic.snapshots().first { it.tags == listOf("old") }
        assertEquals(1, restic.maintenance().stats { snapshotId(first.id) }.snapshotsCount)
        assertEquals(1, restic.maintenance().stats { tag("new") }.snapshotsCount)
        assertEquals(
            3,
            restic
                .maintenance()
                .stats {
                    host(first.hostname)
                    path(fixture.source.toString())
                }.snapshotsCount,
        )
    }

    @Test
    fun `forget with prune reports the figures of the prune run`() {
        assumeResticAtLeast(0, 20)
        val packsBefore = restic.list(ListObjectType.PACKS).size

        val prune =
            restic
                .forget {
                    keepLast(1)
                    prune()
                    maxUnused("0")
                }.prune

        assertEquals(packsBefore.toLong(), prune?.statistics?.packs?.total)
        assertTrue(prune?.bytesFreed!! > 0)
        assertFalse(prune.outputLines.any { it.contains('{') }, prune.outputLines.toString())
    }

    @Test
    fun `check can be limited to some snapshots`() {
        assumeResticAtLeast(0, 19)
        val result =
            restic.maintenance().check {
                host(restic.snapshots().first().hostname)
                path(fixture.source.toString())
                tag("new")
                readData()
            }
        assertTrue(result.isHealthy())
    }
}
