package app.snaptok.download

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import app.snaptok.data.DownloadJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

open class DestinationUnavailableException(message: String) : IOException(message)

/** The destination already holds a different file under the name this download would use. */
class DestinationConflictException(message: String) : DestinationUnavailableException(message)

/** True when [input] holds nothing beyond the start of [file], as an interrupted copy of it would. */
internal fun isInterruptedCopy(input: InputStream, file: File): Boolean =
    DataInputStream(file.inputStream().buffered()).use { source ->
        val copied = ByteArray(64 * 1024)
        val original = ByteArray(copied.size)
        var count = input.read(copied)
        while (count >= 0) {
            try { source.readFully(original, 0, count) } catch (_: EOFException) { return false }
            for (index in 0 until count) if (copied[index] != original[index]) return false
            count = input.read(copied)
        }
        true
    }

/** SAF access is confined to the folder the user explicitly selected. */
class FolderStorage(private val context: Context) {
    private val resolver get() = context.contentResolver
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

            val finalName = MediaNaming.fileName(job, video)
            val expectedHash = video.file.inputStream().use(::hash)
            val existing = children(tree, parentDocId)
            existing.firstOrNull { it.name == finalName }?.let {
                val actual = resolver.openInputStream(it.uri)?.use(::hash)
                if (actual != null && actual.contentEquals(expectedHash)) return@withContext PublishedFile(it.uri.toString(), created = false)
                throw DestinationConflictException("A conflicting file already exists in the selected folder. Choose another folder and download again.")
            }
            // The name alone does not prove a partial file is ours. Remove it only if the new file contains all of it.
            val partialStem = ".SnapTok-${job.id}.partial"
            val interrupted = existing.filter { child ->
                child.name.startsWith(partialStem) && child.mimeType != DocumentsContract.Document.MIME_TYPE_DIR &&
                    runCatching { resolver.openInputStream(child.uri)?.use { isInterruptedCopy(it, video.file) } }.getOrNull() == true
            }
            interrupted.forEach { DocumentsContract.deleteDocument(resolver, it.uri) }
            val taken = (existing - interrupted.toSet()).map { it.name }.toSet()
            val partialName = generateSequence(0) { it + 1 }
                .map { if (it == 0) "$partialStem.${video.extension}" else "$partialStem-$it.${video.extension}" }
                .first { it !in taken }
            val partial = DocumentsContract.createDocument(resolver, parentUri, video.mimeType, partialName) ?: unavailable()
            try {
                val flags = resolver.query(partial, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                } ?: 0
                if (flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME == 0) {
                    throw DestinationUnavailableException("This folder provider cannot finish files safely. Choose a local folder in Movies or Downloads.")
                }
                resolver.openOutputStream(partial, "w")?.use { output -> video.file.inputStream().use { it.copyTo(output) } } ?: unavailable()
                val writtenHash = resolver.openInputStream(partial)?.use(::hash)
                if (writtenHash == null || !writtenHash.contentEquals(expectedHash)) {
                    throw IOException("Saved file did not pass verification")
                }
                val complete = DocumentsContract.renameDocument(resolver, partial, finalName) ?: unavailable()
                PublishedFile(complete.toString(), created = true)
            } catch (error: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, partial) }
                throw error
            }
        } catch (_: SecurityException) {
            throw DestinationUnavailableException("Folder access was revoked. Choose the folder again in Settings, then retry.")
        } catch (_: IllegalArgumentException) {
            throw DestinationUnavailableException("The selected folder is unavailable. Choose it again in Settings.")
        }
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

    private fun unavailable(): Nothing = throw DestinationUnavailableException("Cannot write to the selected folder. Choose it again in Settings.")
}
