package dev.remc.app.server

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import dev.remc.app.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes filesDir/remc (servers/<name>: worlds, plugins/mods, server.properties, logs; backups/ 의 zip) to the system file picker / Files app,
 * so users can browse, copy, edit and delete server files without root. Document ID: "root" for the server dir, "root/<relative path>" below it
 * (an EMPTY id is invalid: the Files app cannot build a document URI from it and shows "Can't load content").
 */
class ServerDocumentsProvider : DocumentsProvider() {
    // servers/<name>/… and backups/*.zip (see Instances); migrating the pre-multi-server layout happens on first access
    private val base: File by lazy { Instances.list(context!!); Instances.root(context!!).apply { mkdirs() }.canonicalFile }

    override fun onCreate() = true

    /** Runs [block]; any failure is appended to filesDir/provider-errors.txt (shown by the diagnostics screen), then rethrown. */
    private fun <T> logged(what: String, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        runCatching {
            File(context!!.filesDir, ERROR_LOG).appendText("${java.util.Date()} $what: $e\n")
        }
        android.util.Log.e("ReMC", "provider $what failed", e)
        throw e
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = logged("queryRoots") {
        val c = MatrixCursor(projection ?: ROOT_COLS)
        c.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC)
            add(Root.COLUMN_TITLE, "ReMC 서버 파일")
            add(Root.COLUMN_SUMMARY, "서버 폴더(월드·플러그인·모드), 백업")
            add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
            add(Root.COLUMN_ICON, R.drawable.ic_launcher)
            add(Root.COLUMN_MIME_TYPES, "*/*")
        }
        c
    }

    private fun resolve(id: String): File {
        if (id.isEmpty()) return base   // stale id cached by the Files app from an earlier build
        if (id != ROOT_DOC && !id.startsWith("$ROOT_DOC/")) throw FileNotFoundException("bad document id: '$id'")
        val f = File(base, id.removePrefix(ROOT_DOC).removePrefix("/")).canonicalFile
        if (f != base && !f.path.startsWith(base.path + File.separator)) throw SecurityException("outside server dir")
        return f
    }

    private fun idOf(f: File) = if (f == base) ROOT_DOC else "$ROOT_DOC/" + f.relativeTo(base).path

    private fun mimeOf(f: File): String {
        if (f.isDirectory) return Document.MIME_TYPE_DIR
        val ext = f.extension.lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun addRow(c: MatrixCursor, f: File) {
        var flags = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        flags = flags or if (f.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        c.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, idOf(f))
            add(Document.COLUMN_DISPLAY_NAME, if (f == base) "ReMC" else f.name)
            add(Document.COLUMN_SIZE, if (f.isFile) f.length() else null)
            add(Document.COLUMN_MIME_TYPE, mimeOf(f))
            add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            add(Document.COLUMN_FLAGS, if (f == base) Document.FLAG_DIR_SUPPORTS_CREATE else flags)
        }
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = logged("queryDocument('$documentId')") {
        val f = resolve(documentId)
        if (!f.exists()) throw FileNotFoundException(documentId)
        MatrixCursor(projection ?: DOC_COLS).also { addRow(it, f) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        logged("queryChildDocuments('$parentDocumentId')") {
            val c = MatrixCursor(projection ?: DOC_COLS)
            resolve(parentDocumentId).listFiles()?.sortedBy { it.name.lowercase() }?.forEach { addRow(c, it) }
            c
        }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        logged("openDocument('$documentId', $mode)") { ParcelFileDescriptor.open(resolve(documentId), ParcelFileDescriptor.parseMode(mode)) }

    private fun safeName(n: String) = n.replace('/', '_').let { if (it.isEmpty() || it == "." || it == "..") "_" else it }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = resolve(parentDocumentId)
        val wanted = File(parent, safeName(displayName))
        var f = wanted
        var n = 1
        while (f.exists()) f = File(parent, "${wanted.nameWithoutExtension} (${n++})${if (wanted.extension.isEmpty()) "" else "." + wanted.extension}")
        if (mimeType == Document.MIME_TYPE_DIR) f.mkdirs() else f.createNewFile()
        return idOf(f.canonicalFile)
    }

    override fun deleteDocument(documentId: String) {
        val f = resolve(documentId)
        if (f == base) throw SecurityException("cannot delete root")
        if (!f.deleteRecursively()) throw FileNotFoundException("delete failed")
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val f = resolve(documentId)
        if (f == base) throw SecurityException("cannot rename root")
        val dst = File(f.parentFile, safeName(displayName))
        if (dst == f) return idOf(f)
        if (dst.exists()) throw FileNotFoundException("'${dst.name}' already exists")   // renameTo would silently replace it
        if (!f.renameTo(dst)) throw FileNotFoundException("rename failed")
        return idOf(dst.canonicalFile)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        runCatching { val p = resolve(parentDocumentId); val c = resolve(documentId); c == p || c.path.startsWith(p.path + File.separator) }.getOrDefault(false)

    companion object {
        const val AUTHORITY = "dev.remc.app.documents"
        const val ROOT_ID = "server"
        private const val ROOT_DOC = "root"
        const val ERROR_LOG = "provider-errors.txt"
        private val ROOT_COLS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_MIME_TYPES)
        private val DOC_COLS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}
