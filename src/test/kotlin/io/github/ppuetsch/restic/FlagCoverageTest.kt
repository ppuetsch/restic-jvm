package io.github.ppuetsch.restic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.io.path.readText

private val SOURCE_DIRECTORY: Path = Path.of("src/main/kotlin/io/github/ppuetsch/restic")
private val HELP_FLAG_LINE = Regex("""^\s+(?:-\w, )?(--[a-z0-9-]+)\b.*$""")
private val SOURCE_FLAG = Regex(""""(--[a-z0-9-]+)"""")
private const val GLOBAL_FLAGS_HEADING: String = "Global Flags:"

/** `--ncdu` prints a format for another program, which a typed API has no use for. */
private val DELIBERATELY_LEFT_OUT: Set<String> = setOf("--help", "--ncdu")

private val SNAPSHOT_SELECTION: Set<String> = setOf("SnapshotFilter")

/** The classes that build the arguments of each command. */
private val CLASSES_BY_COMMAND: Map<String, Set<String>> =
    mapOf(
        "backup" to setOf("BackupOptions", "BackupCommand"),
        "cache" to setOf("CacheOptions"),
        "check" to setOf("CheckOptions") + SNAPSHOT_SELECTION,
        "copy" to setOf("CopyOptions") + SNAPSHOT_SELECTION,
        "diff" to setOf("DiffOptions"),
        "dump" to setOf("DumpOptions", "DumpAndCatCommand") + SNAPSHOT_SELECTION,
        "find" to setOf("FindOptions") + SNAPSHOT_SELECTION,
        "forget" to setOf("ForgetOptions", "PruneTuning") + SNAPSHOT_SELECTION,
        "generate" to setOf("GenerateOptions"),
        "init" to setOf("InitOptions"),
        "key add" to setOf("NewKeyOptions"),
        "key passwd" to setOf("NewKeyOptions"),
        "list" to setOf("ListObjectType"),
        "ls" to setOf("LsOptions") + SNAPSHOT_SELECTION,
        "migrate" to setOf("AdminCommands"),
        "prune" to setOf("PruneOptions", "PruneTuning"),
        "recover" to setOf("AdminCommands"),
        "repair index" to setOf("AdminCommands"),
        "repair packs" to setOf("AdminCommands"),
        "repair snapshots" to setOf("RepairSnapshotsOptions") + SNAPSHOT_SELECTION,
        "restore" to setOf("RestoreOptions", "RestoreCommand") + SNAPSHOT_SELECTION,
        "rewrite" to setOf("RewriteOptions") + SNAPSHOT_SELECTION,
        "self-update" to setOf("ToolCommand"),
        "snapshots" to setOf("SnapshotsOptions") + SNAPSHOT_SELECTION,
        "stats" to setOf("StatsOptions") + SNAPSHOT_SELECTION,
        "tag" to setOf("TagOptions") + SNAPSHOT_SELECTION,
        "unlock" to setOf("AdminCommands"),
    )

/** Fails as soon as a new restic version brings a flag the library does not offer yet. */
class FlagCoverageTest {
    @ParameterizedTest
    @MethodSource("commands")
    fun `every flag of the installed restic has a counterpart`(command: String) {
        val offered = CLASSES_BY_COMMAND.getValue(command).flatMap(::flagsInSource).toSet()

        assertEquals(emptySet<String>(), flagsInHelp(command) - offered - DELIBERATELY_LEFT_OUT)
    }

    private fun flagsInSource(className: String): List<String> =
        SOURCE_FLAG.findAll(SOURCE_DIRECTORY.resolve("$className.kt").readText()).map { it.groupValues[1] }.toList()

    private fun flagsInHelp(command: String): Set<String> =
        Restic(ResticConfiguration.builder().binary(resticBinaryForTests).build())
            .tools()
            .help(*command.split(' ').toTypedArray())
            .lineSequence()
            .takeWhile { it != GLOBAL_FLAGS_HEADING }
            .mapNotNull { HELP_FLAG_LINE.matchEntire(it)?.groupValues?.get(1) }
            .toSet()

    companion object {
        @JvmStatic
        fun commands(): Set<String> = CLASSES_BY_COMMAND.keys
    }
}
