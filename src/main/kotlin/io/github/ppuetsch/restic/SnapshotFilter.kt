package io.github.ppuetsch.restic

/** Also keeps restic from taking the host filter from the environment variable `RESTIC_HOST`. */
private const val NO_HOST_FILTER: String = "--host="

/**
 * Snapshot selection shared by many commands (`--host`, `--path`, `--tag`).
 * Several hosts form an OR selection, several paths must all be among the paths of the snapshot; within one tag group all
 * tags must match, several tag groups are combined with OR.
 *
 * Has no effect on snapshots selected by their ID, only on `latest` and on calls without a snapshot.
 *
 * @property hosts Allowed hosts.
 * @property paths Paths the snapshot must have backed up, all of them.
 * @property tagGroups Tag groups, one of which must match completely.
 */
public class SnapshotFilter private constructor(
    builder: Builder,
) {
    public val hosts: List<String> = builder.hosts.toList()
    public val paths: List<String> = builder.paths.toList()
    public val tagGroups: List<List<String>> = builder.tagGroups.map { it.toList() }

    internal fun arguments(): List<String> =
        buildList {
            hosts.forEach { optionalValue("--host", it) }
            paths.forEach { optionalValue("--path", it) }
            tagGroups.forEach { optionalValue("--tag", it.joinToString(",")) }
        }

    /**
     * restic never applied the filter to explicit IDs, but 0.20.0 fails if both are given, even if the filter only comes
     * from `RESTIC_HOST` ([restic issue 22284](https://github.com/restic/restic/issues/22284)).
     */
    internal fun argumentsFor(snapshotIds: List<String>): List<String> {
        val selectsByIdOnly = snapshotIds.isNotEmpty() && Restic.LATEST !in snapshotIds
        return if (selectsByIdOnly) listOf(NO_HOST_FILTER) else arguments()
    }

    /** Builds a [SnapshotFilter]; every method adds a condition and returns the builder. */
    public class Builder internal constructor() {
        internal val hosts: MutableList<String> = mutableListOf()
        internal val paths: MutableList<String> = mutableListOf()
        internal val tagGroups: MutableList<List<String>> = mutableListOf()

        /** Allows snapshots of this host; may be repeated. */
        public fun host(hostname: String): Builder = apply { hosts.add(hostname) }

        /** Allows snapshots that backed up this absolute path; if repeated, all paths must match. */
        public fun path(absolutePath: String): Builder = apply { paths.add(absolutePath) }

        /** All given tags must apply to the snapshot. */
        public fun tag(vararg tags: String): Builder = apply { tagGroups.add(tags.toList()) }

        /** Creates the immutable filter. */
        public fun build(): SnapshotFilter = SnapshotFilter(this)
    }

    /** The empty filter and entry point to the [Builder]. */
    public companion object {
        /** Selects all snapshots. */
        @JvmField
        public val NONE: SnapshotFilter = Builder().build()

        /** A new [Builder] without restrictions. */
        @JvmStatic
        public fun builder(): Builder = Builder()
    }
}
