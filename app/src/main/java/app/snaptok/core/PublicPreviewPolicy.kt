package app.snaptok.core

import app.snaptok.BuildConfig

internal object PublicPreviewPolicy {
    const val IMPORT_FROM_SOURCE = "Use the platform’s download or export tools, then import the file into SnapTok."
    const val IMPORT_INTERRUPTED = "The import was interrupted. Choose the original file again to retry."

    fun requireDirectLinksEnabled(publicPreview: Boolean = BuildConfig.PUBLIC_PREVIEW) {
        require(!publicPreview) { IMPORT_FROM_SOURCE }
    }

    fun originalPost(value: String): String? = runCatching { VideoLink.parse(value).url }.getOrNull()
}
