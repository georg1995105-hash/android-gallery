package io.personal.gallery.core.search

/** Local virtual albums. No paths or original bytes are written by this policy. */
enum class ContentAlbum(val title: String, internal val labels: Set<String>) {
    DOCUMENTS("Документы", setOf("document", "passport", "id card", "receipt", "invoice", "contract")),
    PEOPLE("Фото с людьми", setOf("person", "selfie", "portrait", "group of people", "man", "woman", "child")),
    SCREENSHOTS("Снимки экрана", setOf("screenshot")),
}

object ContentAlbums {
    fun matches(album: ContentAlbum, relativePath: String?, entry: SearchEntry?, labels: List<String>,
                topK: Int, minProbability: Float): Boolean {
        if (album == ContentAlbum.SCREENSHOTS && relativePath.orEmpty().split('/').any {
                it.equals("Screenshots", true) || it.equals("Снимки экрана", true)
            }) return true
        if (entry == null) return false
        // Search results can match OCR anywhere, even a caption. For an album use visual
        // classes only, with the strict model threshold; ordinary text is not a document.
        val n = minOf(topK, entry.concepts.size, entry.probs.size)
        return (0 until n).any { i ->
            entry.probs[i] >= minProbability && labels.getOrNull(entry.concepts[i])?.let(album.labels::contains) == true
        }
    }
}
