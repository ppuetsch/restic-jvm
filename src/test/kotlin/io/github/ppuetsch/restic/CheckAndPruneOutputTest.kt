package io.github.ppuetsch.restic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** restic shows sizes with three decimals, so a rounded figure is off by less than a thousandth. */
private const val DISPLAY_PRECISION: Double = 0.001

private val LISTENER_FAILURE_TIMEOUT: Duration = Duration.ofSeconds(90)

private class RecordingListener : OutputLineListener {
    val standardOutput = CopyOnWriteArrayList<String>()
    val standardError = CopyOnWriteArrayList<String>()

    override fun onLine(line: String) {
        standardOutput += line
    }

    override fun onErrorLine(line: String) {
        standardError += line
    }
}

/** The prune lines are unchanged output of restic 0.18.1. */
private val PRUNE_WITH_DELETION =
    arrayOf(
        "out loading indexes...",
        "out [0:00] 100.00%  2 / 2 packs processed",
        "out to repack:             0 blobs / 0 B",
        "out this removes:          0 blobs / 0 B",
        "out to delete:             2 blobs / 909 B",
        "out total prune:           2 blobs / 909 B",
        "out remaining:             7 blobs / 295.112 KiB",
        "out rebuilding index",
        "out removing 1 old packs",
        "out [0:00] 100.00%  1 / 1 files deleted",
        "out done",
    )

private val PRUNE_WITH_REPACK =
    arrayOf(
        "out to repack:             40 blobs / 1.5 MiB",
        "out total prune:           100 blobs / 2.5 MiB",
        "out repacking packs",
        "out [0:01] 50.00%  1 / 2 packs repacked",
        "out [0:02] 100.00%  2 / 2 packs repacked",
        "out removing 3 old packs",
        "out done",
    )

/** Format of restic 0.20.0 with `--json`; every figure occurs only once, so a mix-up of two fields fails the test. */
private const val PRUNE_JSON_SUMMARY: String =
    """{"message_type":"summary","blobs":{"used":101,"duplicate":102,"unused":103,"total":104,"repack":105,""" +
        """"repack_remove":106,"remove":107,"remove_total":108,"remaining":109},"bytes":{"used":201,"duplicate":202,""" +
        """"unused":203,"unreferenced":204,"uncompressed":205,"total":206,"repack":207,"repack_remove":208,"remove":209,""" +
        """"remove_total":210,"remaining":211,"remaining_unused":212},"packfiles":{"used":301,"unused":302,"partly_used":303,""" +
        """"unreferenced":304,"total":305,"keep":306,"repack":307,"remove":308,"remove_total":309}}"""

private val PRUNE_JSON_STATISTICS =
    PruneStatistics(
        PruneBlobCounts(
            used = 101,
            duplicate = 102,
            unused = 103,
            total = 104,
            repacked = 105,
            removedByRepacking = 106,
            removedWithPacks = 107,
            removedTotal = 108,
            remaining = 109,
        ),
        PruneByteCounts(
            used = 201,
            duplicate = 202,
            unused = 203,
            unreferenced = 204,
            uncompressed = 205,
            total = 206,
            repacked = 207,
            removedByRepacking = 208,
            removedWithPacks = 209,
            removedTotal = 210,
            remaining = 211,
            remainingUnused = 212,
        ),
        PrunePackCounts(
            used = 301,
            unused = 302,
            partlyUsed = 303,
            unreferenced = 304,
            total = 305,
            kept = 306,
            repacked = 307,
            removed = 308,
            removedTotal = 309,
        ),
    )

private const val PRUNE_JSON_AS_TEXT: String = "prune plan: free 210 bytes, delete 616 packs, repack 307 packs, keep 211 bytes"

class CheckAndPruneOutputTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    @Test
    fun `check streams both outputs while running and keeps the lines in the result`() {
        val fake =
            FakeRestic(
                temporaryDirectory,
                """out using temporary cache in /tmp/x""",
                """err hint: repository is slow""",
                """out {"message_type":"error","error":{"message":"pack abc damaged"}}""",
                """out {"message_type":"summary","num_errors":1,"broken_packs":["abc"],""" +
                    """"suggest_repair_index":true,"suggest_prune":false}""",
                "exit 1",
            )
        val listener = RecordingListener()

        val result = fake.restic().maintenance().check(CheckOptions.DEFAULT, listener)

        assertEquals(result.outputLines, listener.standardOutput)
        assertEquals("using temporary cache in /tmp/x", result.outputLines.first())
        assertEquals(
            listOf("using temporary cache in /tmp/x", "error: pack abc damaged", "check finished: 1 errors, 1 broken packs"),
            result.outputLines,
        )
        assertEquals(
            listOf(
                CheckMessage.Text("using temporary cache in /tmp/x"),
                CheckMessage.Error("pack abc damaged"),
                CheckMessage.Summary(1, listOf("abc"), suggestRepairIndex = true, suggestPrune = false),
            ),
            result.messages,
        )
        assertEquals(listOf("hint: repository is slow"), listener.standardError)
        assertEquals(listener.standardError, result.errorOutputLines)
        assertEquals(1, result.errorCount)
        assertEquals(listOf("abc"), result.brokenPacks)
        assertEquals(listOf("pack abc damaged"), result.errorMessages)
        assertTrue(result.suggestRepairIndex)
    }

    @Test
    fun `check without a listener still collects the lines`() {
        val fake =
            FakeRestic(
                temporaryDirectory,
                """out {"message_type":"summary","num_errors":0,"broken_packs":null,"suggest_repair_index":false,"suggest_prune":false}""",
            )

        val result = fake.restic().maintenance().check()

        assertTrue(result.isHealthy())
        assertEquals(1, result.outputLines.size)
    }

    @Test
    fun `check against a real repository reports lines and a healthy result`() {
        val repository = RepositoryFixture(temporaryDirectory)
        repository.backup()
        val listener = RecordingListener()

        val result = repository.restic.maintenance().check(CheckOptions.DEFAULT, listener)

        assertTrue(result.isHealthy())
        assertTrue(result.outputLines.any { it.startsWith("check finished") }, result.outputLines.toString())
        assertEquals(result.outputLines, listener.standardOutput)
    }

    @Test
    fun `prune reports packs and freed bytes from a deletion run`() {
        val listener = RecordingListener()

        val result = FakeRestic(temporaryDirectory, *PRUNE_WITH_DELETION).restic().maintenance().prune(PruneOptions.DEFAULT, listener)

        assertEquals(PRUNE_WITH_DELETION.size, result.outputLines.size)
        assertEquals(result.outputLines, listener.standardOutput)
        assertEquals(1, result.packsDeleted)
        assertEquals(0, result.packsRepacked)
        assertEquals(909L, result.bytesFreed)
        assertNull(result.packsToKeep)
    }

    @Test
    fun `prune takes the last repack progress and converts units`() {
        val result = FakeRestic(temporaryDirectory, *PRUNE_WITH_REPACK).restic().maintenance().prune()

        assertEquals(2, result.packsRepacked)
        assertEquals(3, result.packsDeleted)
        assertEquals((2.5 * 1024 * 1024).toLong(), result.bytesFreed)
    }

    @Test
    fun `prune reads verbose pack counts and counts the old files of repacked packs as deleted`() {
        val fake =
            FakeRestic(
                temporaryDirectory,
                "out total prune:           1 blobs / 1.000 KiB",
                "out to keep:      5 packs",
                "out to repack:    1 packs",
                "out to delete:    2 packs",
            )

        val result = fake.restic().maintenance().prune()

        assertEquals(Triple(5, 1, 3), Triple(result.packsToKeep, result.packsRepacked, result.packsDeleted))
        assertEquals(1024L, result.bytesFreed)
    }

    @Test
    fun `prune figures stay null when restic prints no summary`() {
        val result = FakeRestic(temporaryDirectory, "out something unexpected").restic().maintenance().prune()

        assertEquals(listOf("something unexpected"), result.outputLines)
        assertNull(result.bytesFreed)
        assertNull(result.packsDeleted)
        assertNull(result.packsRepacked)
    }

    @Test
    fun `json on standard error reaches the listener as readable text`() {
        val listener = RecordingListener()
        val fake =
            FakeRestic(
                temporaryDirectory,
                """err {"message_type":"error","error":{"message":"pack damaged"},"item":"pack/abc"}""",
                """out {"message_type":"summary","num_errors":1,"broken_packs":["abc"]}""",
            )

        val result = fake.restic().maintenance().check(CheckOptions.DEFAULT, listener)

        assertEquals(listOf("pack/abc: pack damaged"), listener.standardError)
        assertEquals(listener.standardError, result.errorOutputLines)
    }

    @Test
    fun `a failing error listener surfaces its exception instead of blocking restic`() {
        val failingListener =
            object : OutputLineListener {
                override fun onLine(line: String) = Unit

                override fun onErrorLine(line: String): Unit = error("listener broke")
            }
        val fake = FakeRestic(temporaryDirectory, "errflood 20000", "out total prune: 0 blobs / 0 B")

        val failure =
            assertTimeoutPreemptively<IllegalStateException>(LISTENER_FAILURE_TIMEOUT) {
                assertThrows<IllegalStateException> { fake.restic().maintenance().prune(PruneOptions.DEFAULT, failingListener) }
            }

        assertEquals("listener broke", failure.message)
    }

    @Test
    fun `prune forwards standard error lines to the listener`() {
        val listener = RecordingListener()

        FakeRestic(
            temporaryDirectory,
            "err warning: slow backend",
            "out total prune: 0 blobs / 0 B",
        ).restic().maintenance().prune(PruneOptions.DEFAULT, listener)

        assertEquals(listOf("warning: slow backend"), listener.standardError)
    }

    @Test
    fun `prune against a real repository reports freed bytes`() {
        val repository = RepositoryFixture(temporaryDirectory)
        repository.backup()
        repository.source
            .resolve("c.txt")
            .toFile()
            .writeText("neu")
        repository.backup()
        repository.restic.forget { keepLast(1) }

        val result = repository.restic.maintenance().prune()

        assertTrue(result.bytesFreed != null, result.outputLines.toString())
        assertTrue(result.packsDeleted != null && result.packsRepacked != null, result.outputLines.toString())
    }

    @Test
    fun `prune reads exact figures from the json summary`() {
        val result = FakeRestic(temporaryDirectory, "out $PRUNE_JSON_SUMMARY").restic().maintenance().prune()

        assertEquals(PRUNE_JSON_STATISTICS, result.statistics)
        assertEquals(Triple(306, 307, 616), Triple(result.packsToKeep, result.packsRepacked, result.packsDeleted))
        assertEquals(210L, result.bytesFreed)
        assertEquals(listOf(PRUNE_JSON_AS_TEXT), result.outputLines)
    }

    @Test
    fun `json that is no prune summary stays text`() {
        val result =
            FakeRestic(
                temporaryDirectory,
                """out {"message_type":"status","blobs":{},"bytes":{}}""",
            ).restic().maintenance().prune()

        assertNull(result.statistics)
        assertNull(result.bytesFreed)
    }

    @Test
    fun `forget returns the prune figures and never shows raw json`() {
        val listener = RecordingListener()
        val options =
            ForgetOptions
                .builder()
                .keepLast(1)
                .prune()
                .build()

        val result = FakeRestic(temporaryDirectory, "out []", "out $PRUNE_JSON_SUMMARY").restic().forget(options, listener)

        assertEquals(210L, result.prune?.bytesFreed)
        assertEquals(listOf(PRUNE_JSON_AS_TEXT), result.pruneOutputLines)
        assertEquals(result.pruneOutputLines, listener.standardOutput)
    }

    @Test
    fun `forget without prune output has no prune result`() {
        assertNull(FakeRestic(temporaryDirectory, "out []").restic().forget { keepLast(1) }.prune)
    }

    @Test
    fun `a dry run in text form does not claim that nothing would be deleted`() {
        val result =
            FakeRestic(
                temporaryDirectory,
                "out Would have made the following changes:",
                "out total prune:          21 blobs / 301.574 KiB",
            ).restic().maintenance().prune()

        assertNull(result.packsDeleted)
        assertNull(result.packsRepacked)
        assertEquals(308_812L, result.bytesFreed)
    }

    @Test
    fun `text and json agree on the same real repository`() {
        assumeResticAtLeast(0, 20)
        val repository = RepositoryFixture(temporaryDirectory)
        repository.backup()
        repository.source
            .resolve("a.txt")
            .toFile()
            .writeText("changed")
        repository.backup()
        repository.restic.forget { keepLast(1) }
        val copy = temporaryDirectory.resolve("copy")
        repository.repository.toFile().copyRecursively(copy.toFile())
        val everyUnusedByte = PruneOptions.builder().maxUnused("0").build()

        val exact = repository.restic.maintenance().prune(everyUnusedByte)
        val fromText = resticFor(copy).maintenance().prune(everyUnusedByte) { }

        assertEquals(exact.packsDeleted, fromText.packsDeleted, fromText.outputLines.toString())
        assertEquals(exact.packsRepacked, fromText.packsRepacked)
        assertEquals(exact.bytesFreed!!.toDouble(), fromText.bytesFreed!!.toDouble(), exact.bytesFreed * DISPLAY_PRECISION)
        val bytes = exact.statistics!!.bytes
        assertEquals(bytes.total, bytes.removedTotal + bytes.remaining)
        assertTrue(exact.packsDeleted!! > 0)
    }
}
