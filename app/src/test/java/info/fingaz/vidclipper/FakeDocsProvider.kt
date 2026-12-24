package info.fingaz.vidclipper

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File

/** Minimal in-memory DocumentsProvider for the content:// save paths. */
class FakeDocsProvider(private val dir: File, private val treeUri: Uri) : ContentProvider() {
    val children = mutableListOf<String>()
    val created = mutableMapOf<String, File>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val cols = projection?.toList() ?: listOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = MatrixCursor(cols.toTypedArray())
        if (uri.pathSegments.contains("children")) {
            for (name in children) {
                val row = cursor.newRow()
                for (c in cols) row.add(if (c == DocumentsContract.Document.COLUMN_DISPLAY_NAME) name else null)
            }
        } else {
            val name = DocumentsContract.getDocumentId(uri).substringAfterLast('/')
            val row = cursor.newRow()
            for (c in cols) row.add(if (c == OpenableColumns.DISPLAY_NAME) name else null)
        }
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return when (method) {
            METHOD_CREATE_DOCUMENT -> {
                val name = extras!!.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)!!
                val f = File(dir, name)
                f.writeBytes(ByteArray(0))
                val id = "primary:Movies/$name"
                created[id] = f
                Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(treeUri, id)) }
            }
            METHOD_RENAME_DOCUMENT -> {
                val srcUri: Uri = extras!!.getParcelable("uri") ?: return null
                val newName = extras.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME)!!
                val oldId = DocumentsContract.getDocumentId(srcUri)
                val oldF = created.remove(oldId) ?: File(dir, oldId.substringAfterLast('/'))
                val newId = "primary:Movies/$newName"
                val dst = File(dir, newName)
                if (dst.exists() && dst != oldF) return null
                if (oldF.exists()) oldF.renameTo(dst)
                created[newId] = dst
                Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(treeUri, newId)) }
            }
            METHOD_DELETE_DOCUMENT -> {
                val srcUri: Uri = extras?.getParcelable("uri") ?: arg?.let { Uri.parse(it) } ?: return null
                val id = DocumentsContract.getDocumentId(srcUri)
                (created.remove(id) ?: File(dir, id.substringAfterLast('/'))).delete()
                Bundle()
            }
            else -> super.call(method, arg, extras)
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val id = DocumentsContract.getDocumentId(uri)
        val f = created[id] ?: File(dir, id.substringAfterLast('/')).also {
            if (!it.exists()) it.writeBytes(ByteArray(0))
            created[id] = it
        }
        var flags = ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
        if (mode.contains("t")) flags = flags or ParcelFileDescriptor.MODE_TRUNCATE
        return ParcelFileDescriptor.open(f, flags)
    }

    override fun getType(uri: Uri): String = "video/mp4"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val METHOD_CREATE_DOCUMENT = "android:createDocument"
        const val METHOD_RENAME_DOCUMENT = "android:renameDocument"
        const val METHOD_DELETE_DOCUMENT = "android:deleteDocument"
    }
}
