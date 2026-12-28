package app.snaptok.data

private val itemLabel = Regex("^([0-9]{1,3})/([0-9]{1,3}) · ")
private val firstItemLabel = Regex("^([0-9]{1,3}) (?:photos|items) · (Slideshow · )?")
/**
 * Posts that nobody can add items to, remove items from or reorder once they are posted. An edited X post gets a new id.
 * Every other source may put another item in the same place, even without changing the number of items.
 */
private val fixedPosts = listOf("TikTok:", "X:")
private const val SHORTCODE_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/**
 * True only when this file clearly holds the same item, of the same kind, as [earlier]. Any doubt means false, because
 * the earlier file is then kept. The source may no longer have its item.
 */
internal fun MediaOutput.replaces(earlier: MediaOutput): Boolean {
    val new = place ?: return false
    val old = earlier.place ?: return false
    if (mimeType.substringBefore('/') != earlier.mimeType.substringBefore('/')) return false
    if (new.id.isNotEmpty() && old.id.isNotEmpty()) return new.id == old.id
    // Without both ids only the position is left, and it names the same item only in a post that cannot change.
    // A shorter answer from the source is incomplete, and a kept file has already outlived a change.
    return !earlier.kept && new.post == old.post && fixedPosts.any { new.post.startsWith(it) } &&
        new.position == old.position && new.of >= old.of
}

/** Files recorded before places were get one from the label they were saved with, where it is clear. */
internal fun DownloadJob.outputsWithPlaces(): List<MediaOutput> {
    val outputs = outputs()
    return outputs.map { output ->
        if (output.place != null || output.kept || output.isSubtitle) return@map output
        val item = itemLabel.find(output.label)?.destructured
        val first = firstItemLabel.find(output.label)?.destructured
        val place = when {
            item != null -> ItemPlace(sourceId, "", item.component1().toInt(), item.component2().toInt())
            first != null -> {
                val slideshow = first.component2().isNotEmpty() && output.mimeType.startsWith("video/")
                ItemPlace(sourceId, "", if (slideshow) 0 else 1, first.component1().toInt())
            }
            // The only file of its save is the item that the source id names.
            outputs.count { !it.kept && !it.isSubtitle && it.unfinished == output.unfinished } == 1 -> ItemPlace(sourceId, sourceId, 1, 1)
            else -> null
        }
        output.copy(place = place)
    }
}

private val MediaOutput.isSubtitle get() = mimeType.startsWith("text/") || mimeType == "application/x-subrip"

/** Instagram names a post or an item by a number or by the same number as a shortcode, depending on the route. */
internal fun instagramShortcode(number: String): String {
    var rest = number.toBigInteger()
    val base = SHORTCODE_CHARACTERS.length.toBigInteger()
    val code = StringBuilder()
    do {
        val (quotient, digit) = rest.divideAndRemainder(base)
        code.append(SHORTCODE_CHARACTERS[digit.toInt()])
        rest = quotient
    } while (rest.signum() > 0)
    return code.reverse().toString()
}
