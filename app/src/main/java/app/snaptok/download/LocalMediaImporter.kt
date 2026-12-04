package app.snaptok.download

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.snaptok.data.DownloadDao
import app.snaptok.data.DownloadJob
import app.snaptok.data.DownloadOptions
import app.snaptok.data.JobStatus
import app.snaptok.data.MediaOutput
import app.snaptok.data.encodeOutputs
import app.snaptok.data.outputs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

internal class LocalMediaImportException(message: String) : IOException(message)

internal class LocalMediaImporter(
    private val context: Context,
    private val dao: DownloadDao,
    private val publisher: VideoPublisher,
    private val publication: Mutex,
) {
    private val resolver get() = context.contentResolver

    /** Copies selected files into SnapTok's destination without retaining their source grants. */
    suspend fun importFiles(
        uris: List<Uri>,
        options: DownloadOptions,
        soundtrack: Uri? = null,
    ): Int = withContext(Dispatchers.IO) {
        require(uris.size in 1..50) { "Choose between 1 and 50 files." }
        require((uris + listOfNotNull(soundtrack)).all { uri ->
            val authority = uri.authority
            uri.scheme == "content" && !authority.isNullOrBlank() &&
                authority != context.packageName && !authority.startsWith("${context.packageName}.")
        }) {
            "Choose files using Android’s file picker or share them from an app."
        }
        require(options.maxSizeMb in 10..4096 && options.slideSeconds in 2..10) { "Choose valid import settings." }
        require(options.photoMode in listOf("images", "slideshow", "both")) { "Choose a valid photo option." }

        val directory = newSelectionDirectory()
        var saved = 0
        try {
            val budget = options.maxSizeMb * 1024L * 1024L
            var remaining = budget
            val sources = withTimeoutOrNull(IMPORT_COPY_TIMEOUT_MS) {
                uris.distinct().mapIndexed { index, uri ->
                    stage(uri, directory, index, remaining).also { remaining -= it.video.file.length() }
                }
            } ?: throw LocalMediaImportException("Copying the selection timed out. Choose the files again to retry.")
            val slideshow = options.photoMode != "images" && sources.all { it.video.photo }
            if (soundtrack != null && !slideshow) {
                throw LocalMediaImportException("Choose only photos to make a slideshow with a soundtrack.")
            }
            val plans = if (slideshow) {
                val track = soundtrack?.let {
                    withTimeoutOrNull(IMPORT_COPY_TIMEOUT_MS) { stage(it, directory, sources.size, remaining) }
                        ?: throw LocalMediaImportException("Copying the soundtrack timed out. Choose the file again to retry.")
                }
                if (track != null && !track.video.audioOnly) {
                    throw LocalMediaImportException("Choose a playable M4A file for the soundtrack.")
                }
                val title = if (sources.size == 1) "Photo slideshow" else "${sources.size} photos"
                val generated = File(directory, "photo-slideshow.mp4")
                PhotoSlideshow.render(context, sources.map { it.video.file }, track?.video?.file,
                    generated, options.slideSeconds, options.qualityHeight) {}
                val photos = if (options.photoMode == "both") sources.map(StagedMedia::video) else emptyList()
                if (photos.sumOf { it.file.length() } + generated.length() > budget) throw tooLarge()
                val video = DownloadedVideo(generated, "$title · Slideshow")
                listOf(ImportPlan(title, listOf(video) + photos,
                    buildList {
                        add(options.photoMode)
                        add(options.slideSeconds.toString())
                        add(options.qualityHeight.toString())
                        addAll(sources.map(StagedMedia::checksum))
                        add(track?.checksum.orEmpty())
                    }))
            } else {
                sources.map { source -> ImportPlan(source.video.title, listOf(source.video), listOf(source.checksum)) }
            }
            for (plan in plans) if (save(plan, options, soundtrack != null)) saved++
            saved
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val message = when (error) {
                is LocalMediaImportException -> error.message.orEmpty()
                is PhotoSoundtrackException -> "The selected soundtrack could not be used. Choose a playable M4A file."
                is DestinationUnavailableException -> "Could not write to the selected folder. Choose it again in Settings."
                is SecurityException -> "SnapTok could not read a selected file. Choose it again in Android’s file picker."
                else -> "Could not import the selection. Check the files, destination and available storage."
            }
            val suffix = if (saved == 0) "" else if (saved == 1) " One item was saved before the import stopped."
                else " $saved items were saved before the import stopped."
            throw LocalMediaImportException(message + suffix)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
        }
    }

    private fun newSelectionDirectory(): File {
        val parent = File(context.cacheDir, "local-imports")
        return synchronized(initialisedStagingParents) {
            check(parent.isDirectory || parent.mkdirs()) { "Could not create local staging." }
            // All import entry points share the app process. Only our previous process's cache
            // can be present on the first import, before creating any active selection here.
            if (initialisedStagingParents.add(parent.absolutePath)) {
                parent.listFiles()?.filter { it.name.startsWith("selection-") }?.forEach { it.deleteRecursively() }
            }
            Files.createTempDirectory(parent.toPath(), "selection-").toFile()
        }
    }

    private suspend fun stage(uri: Uri, directory: File, index: Int, remaining: Long): StagedMedia =
        runInterruptible(Dispatchers.IO) {
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')
                ?.filterNot(Char::isISOControl)?.trim()?.take(144).orEmpty()

            val staging = File(directory, "item-$index")
            val sha = MessageDigest.getInstance("SHA-256")
            val bytes = resolver.openInputStream(uri)?.use { input ->
                staging.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        total += count
                        if (total > remaining) throw tooLarge()
                        output.write(buffer, 0, count)
                        sha.update(buffer, 0, count)
                    }
                    total
                }
            } ?: throw LocalMediaImportException("Could not open a selected file.")
            if (bytes <= 0) throw LocalMediaImportException("A selected file is empty.")
            val format = mediaType(staging, index + 1)
            val typedFile = File(directory, "item-$index.${format.extension}")
            if (!staging.renameTo(typedFile)) throw IOException("Could not stage the selected media.")
            val title = name.ifBlank { "Imported ${format.label}" }
            StagedMedia(DownloadedVideo(typedFile, title, audioOnly = format == Format.AUDIO, photo = format.photo),
                sha.digest().hex())
        }

    private fun mediaType(file: File, number: Int): Format {
        val image = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, image)
        if (image.outMimeType?.startsWith("image/") == true) {
            val format = when (image.outMimeType) {
                "image/jpeg" -> Format.JPEG
                "image/png" -> Format.PNG
                "image/webp" -> Format.WEBP
                else -> throw unsupported(number)
            }
            if (image.outWidth <= 0 || image.outHeight <= 0 || image.outWidth.toLong() * image.outHeight > 80_000_000) {
                throw unsupported(number)
            }
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 512))
                }.recycle()
            } catch (_: ImageDecoder.DecodeException) { throw unsupported(number) }
            return format
        }
        if (file.length() < 1024) throw unsupported(number)
        try {
            MediaMetadataRetriever().use { media ->
                file.inputStream().use { media.setDataSource(it.fd) }
                val mime = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val hasVideo = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                val hasAudio = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                if (duration <= 0 || mime !in setOf("video/mp4", "audio/mp4", "application/mp4")) throw unsupported(number)
                if (hasVideo) {
                    val frame = media.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 128, 128)
                        ?: throw unsupported(number)
                    frame.recycle()
                    return Format.VIDEO
                }
                if (hasAudio && hasAudioSamples(file)) return Format.AUDIO
            }
        } catch (_: RuntimeException) { throw unsupported(number) }
        throw unsupported(number)
    }

    private fun hasAudioSamples(file: File): Boolean {
        val extractor = MediaExtractor()
        try {
            file.inputStream().use { extractor.setDataSource(it.fd) }
            for (index in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
                extractor.selectTrack(index)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                if (extractor.sampleSize > 0L) return true
                extractor.unselectTrack(index)
            }
            return false
        } finally { extractor.release() }
    }

    private suspend fun save(plan: ImportPlan, options: DownloadOptions, soundtrack: Boolean): Boolean = publication.withLock {
        currentCoroutineContext().ensureActive()
        // Complete the receipt or roll back the copies even if the caller leaves the screen.
        withContext(NonCancellable + Dispatchers.IO) {
            val keyData = (plan.inputs + options.destinationTreeUri.orEmpty()).joinToString("\n")
            val requestKey = "import:" + MessageDigest.getInstance("SHA-256").digest(keyData.toByteArray()).hex()
            val existing = dao.findRequest(requestKey)
            if (existing?.status == JobStatus.SAVED) {
                val available = existing.outputs().let { recorded -> recorded.isNotEmpty() && recorded.all { output ->
                    try { resolver.openFileDescriptor(output.uri.toUri(), "r")?.use { true } ?: false }
                    catch (_: Exception) { false }
                } }
                if (available) return@withContext false
                throw LocalMediaImportException("An earlier copy is unavailable. Remove its Library entry before importing it again.")
            }
            if (existing != null && existing.outputs().isNotEmpty()) {
                if (existing.status == JobStatus.SAVING) {
                    dao.failUnfinished(existing.id, "Import stopped. Delete the partial files in Library before retrying.")
                }
                throw LocalMediaImportException("Delete the partial files from the earlier import in Library, then choose the files again.")
            }
            val primary = plan.media.first()
            val job = existing ?: DownloadJob(
                UUID.randomUUID().toString(), SOURCE, title = plan.title, status = JobStatus.SAVING,
                destinationTreeUri = options.destinationTreeUri, destinationLabel = destination(plan, options), requestKey = requestKey,
                maxSizeMb = options.maxSizeMb, audioOnly = primary.audioOnly, photoMode = options.photoMode,
                slideSeconds = options.slideSeconds, slideMusic = soundtrack,
            )
            if (existing == null) {
                check(dao.insert(job) != -1L) { "Could not create an import receipt." }
            } else if (existing.status != JobStatus.SAVING) {
                check(dao.reset(job.id) == 1 && dao.start(job.id, 1) == 1 && dao.saving(job.id) == 1) {
                    "Could not reopen the import receipt."
                }
            }

            val outputs = mutableListOf<MediaOutput>()
            try {
                for ((index, media) in plan.media.withIndex()) {
                    val target = if (plan.media.size == 1) job else job.copy(id = "${job.id}-${(index + 1).toString().padStart(3, '0')}")
                    outputs += MediaOutput(publisher.publish(target, media), media.mimeType, media.title)
                    dao.outputs(job.id, encodeOutputs(outputs))
                }
                check(dao.savedOutputs(job.id, plan.title, outputs.first().uri, encodeOutputs(outputs), job.destinationLabel) == 1) {
                    "Could not save the import receipt."
                }
                true
            } catch (error: Exception) {
                for (output in outputs.toList().asReversed()) {
                    if (runCatching { publisher.remove(output.uri) }.isSuccess) outputs.remove(output)
                }
                dao.outputs(job.id, encodeOutputs(outputs))
                dao.failed(job.id, JobStatus.FAILED, "Import stopped. Select the files again to retry.")
                if (outputs.isNotEmpty()) {
                    throw LocalMediaImportException("Could not remove every incomplete copy. Delete the partial files in Library before retrying.")
                }
                throw error
            }
        }
    }

    private fun destination(plan: ImportPlan, options: DownloadOptions): String = when {
        options.destinationTreeUri != null -> options.destinationLabel
        plan.media.first().audioOnly -> "Music · Music/SnapTok"
        plan.media.all { it.photo } -> "Gallery · Pictures/SnapTok"
        plan.media.any { it.photo } -> "Gallery · Pictures/SnapTok and Movies/SnapTok"
        else -> options.destinationLabel
    }

    private enum class Format(val extension: String, val label: String, val photo: Boolean = false) {
        VIDEO("mp4", "video"), AUDIO("m4a", "audio"),
        JPEG("jpg", "photo", true), PNG("png", "photo", true), WEBP("webp", "photo", true)
    }

    private data class StagedMedia(val video: DownloadedVideo, val checksum: String)
    private data class ImportPlan(val title: String, val media: List<DownloadedVideo>, val inputs: List<String>)

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val SOURCE = "snaptok:import"
        const val IMPORT_COPY_TIMEOUT_MS = 15 * 60_000L
        val initialisedStagingParents = mutableSetOf<String>()
        fun unsupported(number: Int) = LocalMediaImportException("File $number could not be read as MP4, M4A, JPG, PNG or WebP.")
        fun tooLarge() = LocalMediaImportException("The selection is too large. Choose fewer files or increase the file size limit.")
    }
}
