package com.f300.aiptt

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Read-only, non-exported content URI used to hand a verified update APK to PackageInstaller. */
class UpdateFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = APK_MIME

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Update cache is read-only")
        val file = resolve(uri)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val file = resolve(uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        val cursor = MatrixCursor(columns)
        val row = Array<Any?>(columns.size) { index ->
            when (columns[index]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only provider")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read-only provider")

    private fun resolve(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException("Provider is not attached")
        if (uri.authority != "${ctx.packageName}.updates" || uri.path != "/$APK_NAME") {
            throw FileNotFoundException("Unknown update file")
        }
        val directory = File(ctx.getExternalFilesDir(null), "updates")
        val file = File(directory, APK_NAME)
        if (!file.isFile) throw FileNotFoundException("Update APK is not downloaded")
        return file
    }

    companion object {
        const val APK_NAME = "update.apk"
        const val APK_MIME = "application/vnd.android.package-archive"
        fun uri(packageName: String): Uri = Uri.Builder().scheme("content")
            .authority("$packageName.updates").appendPath(APK_NAME).build()
    }
}
