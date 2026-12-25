package io.github.ppuetsch.restic

import tools.jackson.databind.JsonNode

/**
 * Result of [MaintenanceCommands.prune], also part of [ForgetResult] after a `forget` with prune.
 *
 * With restic 0.20 or later and without an [OutputLineListener], the figures are exact and [statistics] holds all of
 * them. Otherwise they are read from restic's text output: sizes come from figures such as `1.234 KiB` and are rounded
 * to the displayed precision, and whatever restic does not print is `null`.
 *
 * With [PruneOptions.Builder.dryRun] the figures say what a real run would do.
 *
 * @property outputLines The output as readable text, never raw JSON.
 * @property packsToKeep Packs that stay unchanged; from text output only with [ResticConfiguration.Builder.verbosity].
 * @property packsRepacked Packs whose used content was moved to new packs.
 * @property packsDeleted Packs that were deleted, including the old files of the repacked ones.
 * @property bytesFreed Freed space in bytes.
 * @property statistics All figures of restic's JSON summary; `null` if they had to be read from the text output.
 */
public data class PruneResult
    @JvmOverloads
    constructor(
        val outputLines: List<String>,
        val packsToKeep: Int? = null,
        val packsRepacked: Int? = null,
        val packsDeleted: Int? = null,
        val bytesFreed: Long? = null,
        val statistics: PruneStatistics? = null,
    )

/**
 * The JSON summary of `restic prune` (restic 0.20 and later).
 *
 * @property blobs Numbers of blobs.
 * @property bytes Sizes in bytes.
 * @property packs Numbers of pack files.
 */
public data class PruneStatistics(
    val blobs: PruneBlobCounts,
    val bytes: PruneByteCounts,
    val packs: PrunePackCounts,
)

/**
 * Numbers of blobs before, during and after a prune.
 *
 * @property used Blobs some snapshot refers to.
 * @property duplicate Additional copies of used blobs.
 * @property unused Blobs no snapshot refers to.
 * @property total All blobs before the prune.
 * @property repacked Blobs in the packs to repack.
 * @property removedByRepacking Blobs dropped while repacking.
 * @property removedWithPacks Blobs in packs that are deleted as a whole.
 * @property removedTotal All removed blobs.
 * @property remaining Blobs left after the prune.
 */
public data class PruneBlobCounts(
    val used: Long,
    val duplicate: Long,
    val unused: Long,
    val total: Long,
    val repacked: Long,
    val removedByRepacking: Long,
    val removedWithPacks: Long,
    val removedTotal: Long,
    val remaining: Long,
)

/**
 * Sizes in bytes before, during and after a prune.
 *
 * @property used Size of the blobs some snapshot refers to.
 * @property duplicate Size of additional copies of used blobs.
 * @property unused Size of the blobs no snapshot refers to.
 * @property unreferenced Size of the packs no index mentions.
 * @property uncompressed Size of the data that is not compressed yet.
 * @property total Size before the prune.
 * @property repacked Size of the blobs in the packs to repack.
 * @property removedByRepacking Size dropped while repacking.
 * @property removedWithPacks Size of the packs that are deleted as a whole.
 * @property removedTotal All freed space.
 * @property remaining Size after the prune.
 * @property remainingUnused Unused data that stays, see [PruneOptions.Builder.maxUnused].
 */
public data class PruneByteCounts(
    val used: Long,
    val duplicate: Long,
    val unused: Long,
    val unreferenced: Long,
    val uncompressed: Long,
    val total: Long,
    val repacked: Long,
    val removedByRepacking: Long,
    val removedWithPacks: Long,
    val removedTotal: Long,
    val remaining: Long,
    val remainingUnused: Long,
)

/**
 * Numbers of pack files before and during a prune.
 *
 * @property used Packs with used blobs only.
 * @property partlyUsed Packs with used and unused blobs.
 * @property unused Packs without any used blob.
 * @property unreferenced Packs no index mentions.
 * @property total All packs before the prune.
 * @property kept Packs that stay unchanged.
 * @property repacked Packs whose used content moves to new packs; their old files are deleted afterwards.
 * @property removed Packs deleted because nothing in them is used.
 * @property removedTotal [removed] and [unreferenced] packs, without the old files of the [repacked] ones.
 */
public data class PrunePackCounts(
    val used: Long,
    val partlyUsed: Long,
    val unused: Long,
    val unreferenced: Long,
    val total: Long,
    val kept: Long,
    val repacked: Long,
    val removed: Long,
    val removedTotal: Long,
)

/**
 * Collects the output of a prune run line by line: the JSON summary of restic 0.20 and later or the text output, which
 * older versions also print with `--json`.
 */
internal class PruneOutputCollector {
    private val readableLines = mutableListOf<String>()
    private var statistics: PruneStatistics? = null

    /** Returns the line in readable form so listeners never see raw JSON. */
    fun accept(line: String): String {
        val lineStatistics = Json.parseOrNull(line)?.let(::pruneStatisticsFrom)
        if (lineStatistics != null) statistics = lineStatistics
        val readableLine = lineStatistics?.readableLine() ?: line
        readableLines += readableLine
        return readableLine
    }

    fun result(): PruneResult = statistics?.let { exactResult(it) } ?: PruneSummaryParser.parse(readableLines)

    private fun exactResult(statistics: PruneStatistics) =
        PruneResult(
            outputLines = readableLines,
            packsToKeep = statistics.packs.kept.toInt(),
            packsRepacked = statistics.packs.repacked.toInt(),
            packsDeleted = statistics.packs.deletedFiles().toInt(),
            bytesFreed = statistics.bytes.removedTotal,
            statistics = statistics,
        )
}

/** restic's summary counts repacked packs separately, although their old files are deleted as well. */
private fun PrunePackCounts.deletedFiles(): Long = removedTotal + repacked

/** restic prints the summary before it starts to work, hence the wording as a plan. */
private fun PruneStatistics.readableLine(): String =
    "prune plan: free ${bytes.removedTotal} bytes, delete ${packs.deletedFiles()} packs, " +
        "repack ${packs.repacked} packs, keep ${bytes.remaining} bytes"

private fun pruneStatisticsFrom(node: JsonNode): PruneStatistics? {
    val blobs = node.get("blobs")
    val bytes = node.get("bytes")
    val packs = node.get("packfiles")
    if (blobs == null || bytes == null || packs == null) return null
    return PruneStatistics(blobCountsFrom(blobs), byteCountsFrom(bytes), packCountsFrom(packs))
}

private fun blobCountsFrom(node: JsonNode) =
    PruneBlobCounts(
        used = node.long("used"),
        duplicate = node.long("duplicate"),
        unused = node.long("unused"),
        total = node.long("total"),
        repacked = node.long("repack"),
        removedByRepacking = node.long("repack_remove"),
        removedWithPacks = node.long("remove"),
        removedTotal = node.long("remove_total"),
        remaining = node.long("remaining"),
    )

private fun byteCountsFrom(node: JsonNode) =
    PruneByteCounts(
        used = node.long("used"),
        duplicate = node.long("duplicate"),
        unused = node.long("unused"),
        unreferenced = node.long("unreferenced"),
        uncompressed = node.long("uncompressed"),
        total = node.long("total"),
        repacked = node.long("repack"),
        removedByRepacking = node.long("repack_remove"),
        removedWithPacks = node.long("remove"),
        removedTotal = node.long("remove_total"),
        remaining = node.long("remaining"),
        remainingUnused = node.long("remaining_unused"),
    )

private fun packCountsFrom(node: JsonNode) =
    PrunePackCounts(
        used = node.long("used"),
        partlyUsed = node.long("partly_used"),
        unused = node.long("unused"),
        unreferenced = node.long("unreferenced"),
        total = node.long("total"),
        kept = node.long("keep"),
        repacked = node.long("repack"),
        removed = node.long("remove"),
        removedTotal = node.long("remove_total"),
    )
