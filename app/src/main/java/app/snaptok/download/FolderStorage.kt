package app.snaptok.download

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.core.content.edit
import app.snaptok.data.DownloadJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

open class DestinationUnavailableException(message: String) : IOException(message)

/** The destination already holds a different file under the name this download would use. */
class DestinationConflictException(message: String) : DestinationUnavailableException(message)

/** SAF access is confined to the folder the user explicitly selected. */
class FolderStorage(
    private val context: Context,
    private val rename: (ContentResolver, Uri, String) -> Uri? = DocumentsContract::renameDocument,
    private val delete: (ContentResolver, Uri) -> Boolean = DocumentsContract::deleteDocument,
) {
    private val resolver get() = context.contentResolver
    /** The partial documents this app created and has not finished or removed. A name or matching content cannot prove that. */
    private val partials get() = context.getSharedPreferences("folder-partials", Context.MODE_PRIVATE)
    private data class Child(val uri: Uri, val docId: String, val name: String, val mimeType: String, val flags: Int)

    suspend fun labelAndValidate(tree: Uri): String = withContext(Dispatchers.IO) {
        try {
            if (!DocumentsContract.isTreeUri(tree)) unavailable()
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use {
                if (!it.moveToFirst() || it.getInt(1) and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0) unavailable()
                if (tree.authority == "com.android.externalstorage.documents") {
                    "Folder · " + DocumentsContract.getTreeDocumentId(tree).substringAfter(':')
                } else {
                    "Folder · " + (it.getString(0)?.takeIf(String::isNotBlank) ?: "Selected folder")
                }
            } ?: unavailable()
        } catch (_: SecurityException) {
            throw DestinationUnavailableException("Folder access was revoked. Choose the folder again in Settings, then retry.")
        } catch (_: IllegalArgumentException) {
            unavailable()
        }
    }

    suspend fun publish(job: DownloadJob, video: DownloadedVideo): PublishedFile = withContext(Dispatchers.IO) {
        val tree = requireNotNull(job.destinationTreeUri).toUri()
        try {
            labelAndValidate(tree)
            val rootDocId = DocumentsContract.getTreeDocumentId(tree)
            val rootParent = DocumentsContract.buildDocumentUriUsingTree(tree, rootDocId)
            val subfolderName = MediaNaming.subfolder(job, video)
            val (parentDocId, parentUri) = if (subfolderName.isNullOrBlank()) {
                rootDocId to rootParent
            } else {
                resolveOrCreateSubfolder(tree, rootDocId, rootParent, subfolderName)
            }

            val partialStem = ".SnapTok-${job.id}.partial"
            val partialKey = "${job.id}|$tree"
            val earlierPartialRemoved = removeEarlierPartial(tree, partialKey, partialStem)
            val finalName = MediaNaming.fileName(job, video)
            val existing = children(tree, parentDocId)
            val collision = existing.firstOrNull { it.name == finalName }
                ?: existing.firstOrNull { it.name.equals(finalName, ignoreCase = true) }
            collision?.let {
                if (it.mimeType != DocumentsContract.Document.MIME_TYPE_DIR) {
                    val actual = resolver.openInputStream(it.uri)?.use(::hash) ?: unavailable()
                    if (actual.contentEquals(video.file.inputStream().use(::hash))) {
                        return@withContext PublishedFile(it.uri.toString(), created = false)
                    }
                }
                throw DestinationConflictException("A conflicting file already exists in the selected folder. Choose another folder and download again.")
            }
            // Copying again beside a partial file that cannot be removed would fill the folder with them.
            if (!earlierPartialRemoved) throw DestinationUnavailableException(PARTIAL_NOT_REMOVED)
            // Local folders use the path as the address, so a name is never reused: a stale record must not match another file.
            val partialName = "$partialStem-${UUID.randomUUID()}.${video.extension}"
            val partial = DocumentsContract.createDocument(resolver, parentUri, video.mimeType, partialName) ?: unavailable()
            try {
                // KTX edit does not return the commit result. A failed receipt must stop publication.
                @Suppress("UseKtx")
                val recorded = partials.edit().putString(partialKey, partial.toString()).commit()
                if (!recorded) throw IOException("Could not record the temporary file")
                val flags = resolver.query(partial, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                } ?: 0
                if (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME == 0) {
                    throw DestinationUnavailableException("This folder provider cannot finish files safely. Choose a local folder in Movies or Downloads.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                resolver.openOutputStream(partial, "w")?.use { output ->
                    java.security.DigestInputStream(video.file.inputStream(), digest).use { it.copyTo(output, 64 * 1024) }
                } ?: unavailable()
                val expectedHash = digest.digest()
                val writtenHash = resolver.openInputStream(partial)?.use(::hash)
                if (writtenHash == null || !writtenHash.contentEquals(expectedHash)) {
                    throw IOException("Saved file did not pass verification")
                }
                val complete = rename(resolver, partial, finalName) ?: unavailable()
                partials.edit { remove(partialKey) }
                PublishedFile(complete.toString(), created = true)
            } catch (error: Exception) {
                if (!removePartial(tree, partial)) throw DestinationUnavailableException(PARTIAL_NOT_REMOVED).apply { initCause(error) }
                partials.edit { remove(partialKey) }
                throw error
            }
        } catch (_: SecurityException) {
            throw DestinationUnavailableException("Folder access was revoked. Choose the folder again in Settings, then retry.")
        } catch (_: IllegalArgumentException) {
            throw DestinationUnavailableException("The selected folder is unavailable. Choose it again in Settings.")
        }
    }

    /** Removes the partial document an earlier attempt left for this output. Returns false if it is still there. */
    private fun removeEarlierPartial(tree: Uri, key: String, stem: String): Boolean {
        val partial = partials.getString(key, null)?.toUri() ?: return true
        val name = displayName(partial)
        // Some providers keep a document's address when it is renamed, so by now this may be the finished file.
        val finished = name != null && !name.startsWith(stem)
        return (finished || removePartial(tree, partial)).also { if (it) partials.edit { remove(key) } }
    }

    private fun removePartial(tree: Uri, partial: Uri): Boolean {
        if (runCatching { delete(resolver, partial) }.getOrDefault(false)) return true
        // Already gone, as long as the folder itself still answers.
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return displayName(partial) == null && displayName(root) != null
    }

    /** Null when the document does not exist. */
    private fun displayName(document: Uri): String? = try {
        resolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0).orEmpty() else null
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun resolveOrCreateSubfolder(tree: Uri, rootDocId: String, rootParent: Uri, name: String): Pair<String, Uri> {
        val existingDir = children(tree, rootDocId).firstOrNull {
            it.mimeType == DocumentsContract.Document.MIME_TYPE_DIR && it.name.equals(name, ignoreCase = true)
        }
        if (existingDir != null) return existingDir.docId to existingDir.uri
        val created = DocumentsContract.createDocument(
            resolver,
            rootParent,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name,
        ) ?: return rootDocId to rootParent
        val createdId = DocumentsContract.getDocumentId(created)
        return createdId to created
    }

    private fun children(tree: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val rows = mutableListOf<Child>()
        resolver.query(
            uri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS,
            ),
            null,
            null,
            null,
        )?.use { cursor: Cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2).orEmpty()
                rows.add(Child(DocumentsContract.buildDocumentUriUsingTree(tree, docId), docId, name, mime, cursor.getInt(3)))
            }
        } ?: unavailable()
        return rows
    }

    private fun hash(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
        return digest.digest()
    }

    /**
     * Resolves the displayed destination label for a SAF folder, appending [subfolder] at most once so
     * repeat repairs never duplicate the subfolder segment.
     */
    suspend fun displayDestinationLabel(
        treeUri: String,
        storedLabel: String,
        subfolder: String?,
        previousSubfolder: String? = null,
    ): String {
        val tree = treeUri.toUri()
        val base = runCatching { labelAndValidate(tree) }.getOrNull()
            ?: externalStorageLabel(tree)
            ?: stripAppendedSubfolder(storedLabel, subfolder, previousSubfolder)
        return if (subfolder.isNullOrBlank()) base else "$base/$subfolder"
    }

    private fun unavailable(): Nothing = throw DestinationUnavailableException("Cannot write to the selected folder. Choose it again in Settings.")

    internal companion object {
        private const val PARTIAL_NOT_REMOVED = "Cannot write to the selected folder. A temporary file from this download could not be removed. " +
            "Restore folder access or choose another folder, then retry."

        internal fun externalStorageLabel(tree: Uri): String? {
            if (tree.authority != "com.android.externalstorage.documents") return null
            if (!DocumentsContract.isTreeUri(tree)) return null
            val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
            val relative = docId.substringAfter(':', "").trimEnd('/')
            return if (relative.isNotEmpty()) "Folder · $relative" else null
        }

        internal fun stripAppendedSubfolder(
            storedLabel: String,
            subfolder: String?,
            previousSubfolder: String? = null,
        ): String {
            var base = storedLabel.trimEnd('/')
            val candidates = listOfNotNull(
                subfolder?.takeIf(String::isNotBlank),
                previousSubfolder?.takeIf(String::isNotBlank),
            ).distinct()
            if (candidates.isEmpty()) return base
            var changed: Boolean
            do {
                changed = false
                for (segment in candidates) {
                    val suffix = "/$segment"
                    if (base.endsWith(suffix) && base.length > suffix.length) {
                        base = base.removeSuffix(suffix)
                        changed = true
                    }
                }
            } while (changed)
            return base
        }
    }
}
