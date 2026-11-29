package com.msharwaan.exoplayer.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.msharwaan.exoplayer.data.MediaFile
import java.io.File

/** Where subtitles the app gets (downloaded, D37, or made from the sound, D58) are kept. */
object SubtitleSaving {
    /** Saves [name] in the video's own folder, through the folder access you gave; null if it can't. */
    fun nextToVideo(context: Context, f: MediaFile, name: String, bytes: ByteArray): Uri? = runCatching {
        // The video's own address carries the folder access it was found through (any library, D52).
        val video = Uri.parse(f.uri)
        val tree = DocumentsContract.buildTreeDocumentUri(video.authority, DocumentsContract.getTreeDocumentId(video))
        val docId = DocumentsContract.getDocumentId(video)
        val parentId = docId.substringBeforeLast('/', "").ifEmpty { DocumentsContract.getTreeDocumentId(tree) }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val doc = DocumentsContract.createDocument(context.contentResolver, parent, "application/x-subrip", name) ?: return null
        context.contentResolver.openOutputStream(doc)?.use { it.write(bytes) } ?: return null
        doc
    }.getOrNull()

    /** Kept in the app when the folder can't be written to; removed with the video (D54). */
    fun inApp(context: Context, f: MediaFile, name: String, bytes: ByteArray): Uri {
        val file = File(File(context.filesDir, "subtitles").apply { mkdirs() }, "${f.id}.$name")
        file.writeBytes(bytes)
        return Uri.fromFile(file)
    }
}
