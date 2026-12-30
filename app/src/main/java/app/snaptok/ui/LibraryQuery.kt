package app.snaptok.ui

import app.snaptok.core.librarySearchWords
import app.snaptok.core.matchesLibrarySearch
import app.snaptok.core.videoPlatform
import app.snaptok.data.DownloadJob
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaStats

internal data class LibraryQuery(
    val collection: String = "",
    val search: String = "",
    val filter: String = "All",
    val media: String = "All",
    val platform: String = "All",
    val sort: String = "Newest",
) {
    val needsFiles get() = sort == "Longest" || sort == "Largest file"
    val filters get() = listOfNotNull(collection.takeIf(String::isNotBlank)) + listOf(filter, media, platform).filter { it != "All" }
    val isDefault get() = search.isBlank() && filters.isEmpty() && sort == "Newest"

    fun apply(jobs: List<DownloadJob>, stats: Map<String, MediaStats> = emptyMap()): List<DownloadJob> {
        val words = librarySearchWords(search)
        val rows = jobs.filter { job ->
            (collection.isEmpty() || job.collection == collection) &&
                (filter != "Saved" || job.status == JobStatus.SAVED) &&
                (filter != "Favourites" || job.favourite) &&
                (media == "All" || jobMediaType(job) == media) &&
                (platform == "All" || platformDisplayName(videoPlatform(job.url)) == platform) &&
                (words.isEmpty() || matchesLibrarySearch("${job.title} ${job.creator} ${job.caption} ${job.collection}", job.url, words))
        }
        return when (sort) {
            "Oldest" -> rows.sortedBy { it.createdAt }
            "Title" -> rows.sortedBy { it.title.lowercase() }
            "Creator" -> rows.sortedWith(compareBy<DownloadJob> { it.creator.isBlank() }
                .thenBy { it.creator.lowercase() }.thenByDescending { it.createdAt })
            "Largest file" -> rows.sortedByDescending { stats[it.mediaUri]?.sizeBytes ?: -1L }
            "Longest" -> rows.sortedByDescending { stats[it.mediaUri]?.durationMs ?: -1L }
            else -> rows
        }
    }
}
