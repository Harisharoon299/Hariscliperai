package com.haris.clipai.data

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.UUID

object VideoImporter {

    class ImportException(message: String) : Exception(message)

    /**
     * Reads a user-picked video, validates it and builds a project.
     * Blocking: call from a background dispatcher.
     * If the source cannot give a persistable permission (e.g. a share intent),
     * the file is copied into app storage so it stays readable later.
     */
    fun importVideo(context: Context, uri: Uri, onStage: (String) -> Unit): VideoProject {
        val resolver = context.contentResolver
        var name = "video"
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }

        val id = UUID.randomUUID().toString()
        var finalUri = uri
        var ownsCopy = false
        var persisted = uri.scheme != "content"

        if (!persisted) {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                persisted = true
            } catch (e: SecurityException) {
                // provider offers only a temporary grant
            } catch (e: IllegalArgumentException) {
            }
        }

        var copy: File? = null
        if (!persisted) {
            onStage("Copying video into app storage…")
            val dir = File(context.filesDir, "imports").apply { mkdirs() }
            if (size > 0 && dir.usableSpace < size + 50L * 1024 * 1024) {
                throw ImportException("Not enough free storage to import \"$name\"")
            }
            val ext = name.substringAfterLast('.', "mp4").take(5)
            val dest = File(dir, "$id.$ext")
            try {
                val input = resolver.openInputStream(uri)
                    ?: throw ImportException("Cannot open \"$name\"")
                input.use { i -> dest.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
            } catch (e: IOException) {
                dest.delete()
                throw ImportException("Could not copy \"$name\" (storage full or file unreadable)")
            }
            copy = dest
            finalUri = Uri.fromFile(dest)
            ownsCopy = true
            if (size <= 0) size = dest.length()
        }

        onStage("Reading video details…")
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, finalUri)
            if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") {
                throw ImportException("\"$name\" has no video track")
            }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            var w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            var h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
            if (rotation == 90 || rotation == 270) {
                val t = w; w = h; h = t
            }
            if (duration <= 0 || w <= 0 || h <= 0) {
                throw ImportException("\"$name\" is corrupt or in an unsupported format")
            }
            return VideoProject(
                id = id,
                uri = finalUri.toString(),
                name = name,
                durationMs = duration,
                width = w,
                height = h,
                sizeBytes = size,
                importedAt = System.currentTimeMillis(),
                ownsCopy = ownsCopy
            )
        } catch (e: ImportException) {
            copy?.delete()
            if (persisted && uri.scheme == "content") releasePermission(context, uri)
            throw e
        } catch (e: RuntimeException) {
            copy?.delete()
            if (persisted && uri.scheme == "content") releasePermission(context, uri)
            throw ImportException("Cannot read \"$name\" — unsupported format")
        } finally {
            retriever.release()
        }
    }

    /** Frees what the app holds for a removed project. Never deletes the user's original file. */
    fun release(context: Context, project: VideoProject) {
        val uri = Uri.parse(project.uri)
        if (project.ownsCopy) {
            uri.path?.let { File(it).delete() }
        } else if (uri.scheme == "content") {
            releasePermission(context, uri)
        }
    }

    private fun releasePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
        }
    }
}
