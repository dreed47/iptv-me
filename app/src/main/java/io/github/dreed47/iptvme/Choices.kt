package io.github.dreed47.iptvme

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder

/**
 * Tells Button Guard which profiles there are, so that a button can open one of them. The names are the household's own, so
 * only an app that is signed with the same key as this one gets them.
 */
class Choices : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val context = requireNotNull(context)
        if (context.packageManager.checkSignatures(Binder.getCallingUid(), context.applicationInfo.uid) != PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("Only for Button Guard")
        }
        val saved = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("people", null)
        val rows = MatrixCursor(arrayOf("id", "label"))
        profileChoices(saved).forEach { (id, label) -> rows.addRow(arrayOf(id, label)) }
        return rows
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

/** The id and the label of each profile in [saved], the last answer from the settings server. */
fun profileChoices(saved: String?): List<Pair<String, String>> =
    saved?.let { runCatching { parsePeople(it) }.getOrNull() }?.all.orEmpty().map { it.id to "Open ${it.name}" }
