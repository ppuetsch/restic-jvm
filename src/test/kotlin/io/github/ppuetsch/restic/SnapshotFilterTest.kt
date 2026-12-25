package io.github.ppuetsch.restic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

private const val OTHER_HOST: String = "other-host"
private const val SNAPSHOT_ID: String = "0a1b2c3d"

/** restic 0.20.0 fails if a filter, even one from `RESTIC_HOST`, meets an explicit snapshot ID; no call may run into that. */
class SnapshotFilterTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    private val filter = SnapshotFilter.builder().host(OTHER_HOST).build()

    @Test
    fun `filter applies without snapshots and to latest`() {
        val filterArguments = listOf("--host", OTHER_HOST)

        assertEquals(filterArguments, filter.argumentsFor(emptyList()))
        assertEquals(filterArguments, filter.argumentsFor(listOf(Restic.LATEST)))
        assertEquals(filterArguments, filter.argumentsFor(listOf(SNAPSHOT_ID, Restic.LATEST)))
    }

    @Test
    fun `filter is left out for explicit snapshots`() {
        assertEquals(listOf("--host="), filter.argumentsFor(listOf(SNAPSHOT_ID)))
        assertEquals(listOf("--host="), SnapshotFilter.NONE.argumentsFor(listOf(SNAPSHOT_ID)))
    }

    @Test
    fun `explicit snapshots are found although RESTIC_HOST names another host`() {
        val fixture = RepositoryFixture(temporaryDirectory)
        val id = fixture.backup().snapshotId!!
        val restic = resticFor(fixture.repository) { environment("RESTIC_HOST", OTHER_HOST) }

        assertEquals(listOf(id), restic.snapshots { snapshotId(id) }.map { it.id })
        assertEquals(1, restic.find(listOf("a.txt")) { snapshotId(id) }.size)
        assertEquals(1, restic.maintenance().stats { snapshotId(id) }.snapshotsCount)
        restic.modify().rewrite {
            snapshotId(id)
            exclude("*.log")
            dryRun()
        }
        restic.repair().snapshots { snapshotId(id) }
        restic.modify().tag {
            snapshotId(id)
            add("found")
        }
        val tagged = fixture.restic.snapshots { tag("found") }
        restic.forget { snapshotId(tagged.single().id) }
        assertTrue(fixture.restic.snapshots().isEmpty())
    }

    @Test
    fun `an explicit snapshot is copied although RESTIC_HOST names another host`() {
        val fixture = RepositoryFixture(temporaryDirectory)
        val id = fixture.backup().snapshotId!!
        val target = resticFor(temporaryDirectory.resolve("target")) { environment("RESTIC_HOST", OTHER_HOST) }
        target.init()

        target.modify().copy {
            fromRepository(fixture.repository.toString())
            fromPassword(TEST_PASSWORD)
            snapshotId(id)
        }

        assertEquals(1, resticFor(temporaryDirectory.resolve("target")).snapshots().size)
    }
}
