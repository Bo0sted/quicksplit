package com.quicksplit.editor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns

object Gallery {
    private val EMBEDDED_MEDIA_URI = Regex("content://media/[^/]+/(video|file)/media/\\d+")

    /** Creates a hidden gallery entry to write into; [publish] makes it visible. */
    fun newVideo(context: Context, name: String): Uri = context.contentResolver.insert(
        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
        ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Quicksplit")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        },
    ) ?: error("Couldn't create the output file")

    fun publish(context: Context, uri: Uri) {
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    }

    fun discard(context: Context, uri: Uri) {
        context.contentResolver.delete(uri, null, null)
    }

    /**
     * Finds the media library entry behind the uri another app handed over, so it can be trashed.
     * Falls back to matching name and size, which needs read access to videos.
     */
    fun mediaStoreUri(context: Context, uri: Uri): Uri? {
        if (uri.authority == MediaStore.AUTHORITY && uri.pathSegments.firstOrNull()?.startsWith("picker") == false) return uri
        if (DocumentsContract.isDocumentUri(context, uri)) runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let { return it }
        // Gallery apps such as Google Photos wrap the media library uri inside their own
        EMBEDDED_MEDIA_URI.find(Uri.decode(uri.toString()))?.let { return Uri.parse(it.value) }

        return runCatching {
            val (name, size) = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null } ?: return null
            val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            context.contentResolver.query(
                videos,
                arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ? AND ${MediaStore.Video.Media.SIZE} = ?",
                arrayOf(name, size.toString()),
                null,
            )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(videos, it.getLong(0)) else null }
        }.getOrNull()
    }
}
