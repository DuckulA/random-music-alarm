package com.forum.randomalarm

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Random

/**
 * Lists audio files under a SAF tree URI and picks one at random per alarm,
 * without repeats until the whole folder has been played once (then reshuffle).
 */
object MusicPicker {
    private val AUDIO_EXT = setOf(
        "mp3", "flac", "ogg", "wav", "m4a", "aac", "opus", "mid", "wma"
    )
    private val random = Random()

    fun listAudioFiles(context: Context, treeUri: Uri): List<Uri> {
        val out = ArrayList<Uri>()
        // Stack of document IDs (not URIs): children of a directory are listed
        // with buildChildDocumentsUriUsingTree(treeUri, parentDocumentId).
        val stack = ArrayDeque<String>()
        stack.add(DocumentsContract.getTreeDocumentId(treeUri))
        var guard = 0
        while (stack.isNotEmpty() && guard < 5000) {
            guard++
            val parentId = stack.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, parentId
            )
            var cursor: android.database.Cursor? = null
            try {
                cursor = context.contentResolver.query(
                    childrenUri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ),
                    null, null, null
                )
                while (cursor != null && cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val mime = cursor.getString(1) ?: ""
                    val name = cursor.getString(2) ?: ""
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        stack.add(docId)
                    } else if (mime.startsWith("audio/") ||
                        AUDIO_EXT.contains(name.substringAfterLast('.', "").lowercase())
                    ) {
                        out.add(docUri)
                    }
                }
            } catch (e: Exception) {
                // unreadable directory: skip it
            } finally {
                cursor?.close()
            }
        }
        return out
    }

    /**
     * True when the app still holds a persisted read grant for this SAF
     * tree URI. The grant can vanish while the folder string stored in
     * the alarm stays put — e.g. an app clone (same package, another
     * user space) that also held a grant for the same folder is deleted
     * and the system drops the shared grant. A lost grant makes
     * listAudioFiles() throw SecurityException (caught -> empty list),
     * so the ring silently falls back to the system sound while the
     * settings still show the folder. The matching rule itself lives in
     * FolderPermission.isUriAuthorized (pure Kotlin, JVM-tested).
     */
    fun hasFolderPermission(context: Context, treeUri: Uri): Boolean {
        if (treeUri.toString().isEmpty()) return false
        return try {
            val persisted = context.contentResolver.persistedUriPermissions.map {
                it.uri.toString() to it.isReadPermission
            }
            FolderPermission.isUriAuthorized(persisted, treeUri.toString())
        } catch (e: Exception) {
            false
        }
    }

    /** Returns the picked track URI, or null when the folder has no playable files. */
    fun pickNext(context: Context, alarm: Alarm): Uri? {
        if (alarm.folderUri.isEmpty()) return null
        val tree = Uri.parse(alarm.folderUri)
        val files = listAudioFiles(context, tree)
        if (files.isEmpty()) return null
        val played = alarm.playedUris.toMutableSet()
        var remaining = files.filter { !played.contains(it.toString()) }
        if (remaining.isEmpty()) {
            played.clear()
            remaining = files
        }
        val pick = remaining[random.nextInt(remaining.size)]
        played.add(pick.toString())
        alarm.playedUris.clear()
        alarm.playedUris.addAll(played)
        return pick
    }

    fun displayName(context: Context, uri: Uri): String {
        var cursor: android.database.Cursor? = null
        try {
            cursor = context.contentResolver.query(
                uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0) ?: uri.lastPathSegment ?: ""
            }
        } catch (e: Exception) {
            // fall through
        } finally {
            cursor?.close()
        }
        return uri.lastPathSegment ?: ""
    }
}
