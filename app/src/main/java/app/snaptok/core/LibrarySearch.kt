package app.snaptok.core

private val wordBreak = Regex("\\s+")

internal fun librarySearchWords(query: String) = if (query.isBlank()) emptyList() else query.trim().split(wordBreak)

fun matchesLibrarySearch(title: String, url: String, query: String): Boolean =
    matchesLibrarySearch(title, url, librarySearchWords(query))

internal fun matchesLibrarySearch(title: String, url: String, words: List<String>): Boolean {
    if (words.isEmpty()) return true
    val platform = videoPlatform(url)
    return words.all { word ->
        title.contains(word, true) || url.contains(word, true) || platform.contains(word, true)
    }
}
