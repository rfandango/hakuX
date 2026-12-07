package com.rfandango.haku_x.data.hdd

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.rfandango.haku_x.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Save-only SAF root for external Android clients.
 *
 * The native core owns files/native/hdd, so a normal client must not modify
 * this tree while the core process is running. The provider exposes only the
 * Xbox E:\UDATA tree; console files, TDATA, caches and the rest of the HDD stay
 * private.
 */
class HddSaveDocumentsProvider : DocumentsProvider() {
  override fun onCreate(): Boolean = true

  override fun queryRoots(projection: Array<out String>?): Cursor {
    val columns = projection ?: ROOT_PROJECTION
    val values = mapOf(
      DocumentsContract.Root.COLUMN_ROOT_ID to HddSaveTree.ROOT_ID,
      DocumentsContract.Root.COLUMN_MIME_TYPES to "*/*",
      DocumentsContract.Root.COLUMN_FLAGS to (
        DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
          DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
        ),
      DocumentsContract.Root.COLUMN_ICON to R.mipmap.ic_launcher,
      DocumentsContract.Root.COLUMN_TITLE to context!!.getString(R.string.save_provider_root),
      DocumentsContract.Root.COLUMN_SUMMARY to context!!.getString(R.string.save_provider_summary),
      DocumentsContract.Root.COLUMN_DOCUMENT_ID to HddSaveTree.ROOT_ID,
      DocumentsContract.Root.COLUMN_AVAILABLE_BYTES to availableBytes(),
    )
    return MatrixCursor(columns).also { cursor ->
      val row = cursor.newRow()
      for (column in columns) row.add(values[column])
    }
  }

  override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
    ensureAvailable()
    return documentCursor(projection).also { addDocument(it, file(documentId)) }
  }

  override fun queryChildDocuments(
    parentDocumentId: String,
    projection: Array<out String>?,
    sortOrder: String?,
  ): Cursor {
    ensureAvailable()
    val parent = file(parentDocumentId)
    if (parentDocumentId == HddSaveTree.ROOT_ID && !parent.exists()) {
      return documentCursor(projection)
    }
    if (!parent.isDirectory) throw FileNotFoundException("$parent is not a directory")
    val cursor = documentCursor(projection)
    parent.listFiles()
      .orEmpty()
      .filter { !it.name.startsWith('.') }
      .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
      .forEach { addDocument(cursor, it) }
    return cursor
  }

  override fun queryRecentDocuments(
    rootId: String,
    projection: Array<out String>?,
  ): Cursor = documentCursor(projection)

  override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
    ensureAvailable()
    val parent = file(parentDocumentId)
    if (!HddSaveTree.validChildName(displayName)) throw IllegalArgumentException("invalid file name")
    val isTitle = parentDocumentId == HddSaveTree.ROOT_ID
    if (isTitle &&
      (mimeType != DocumentsContract.Document.MIME_TYPE_DIR || !HddSaveTree.validTitleId(displayName))) {
      throw IllegalArgumentException("the UDATA root accepts only Xbox title directories")
    }
    if (!parent.isDirectory && !parent.mkdirs()) {
      throw FileNotFoundException("$parent is not a directory")
    }
    val childName = if (isTitle) displayName.lowercase() else displayName
    val duplicate = parent.listFiles()?.firstOrNull {
      it.name.equals(childName, ignoreCase = true)
    }
    if (duplicate != null) throw FileNotFoundException("$childName already exists")
    val child = File(parent, childName)
    val created = if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
      child.mkdir()
    } else {
      child.createNewFile()
    }
    if (!created) throw FileNotFoundException("could not create $displayName")
    notifyChanged(parentDocumentId)
    return HddSaveTree.id(root(), child)
  }

  override fun renameDocument(documentId: String, displayName: String): String? {
    ensureAvailable()
    if (documentId == HddSaveTree.ROOT_ID) throw UnsupportedOperationException("the save root cannot be renamed")
    if (!HddSaveTree.validChildName(displayName)) throw IllegalArgumentException("invalid file name")
    val source = file(documentId)
    val parent = source.parentFile
      ?: throw FileNotFoundException("could not find the parent of ${source.name}")
    val isTitle = parent.canonicalFile == root().canonicalFile
    if (isTitle &&
      (!source.isDirectory || !HddSaveTree.validTitleId(displayName))) {
      throw IllegalArgumentException("Xbox title directories need an eight-digit title ID")
    }
    val targetName = if (isTitle) displayName.lowercase() else displayName
    val duplicate = parent.listFiles()?.firstOrNull {
      it != source && it.name.equals(targetName, ignoreCase = true)
    }
    if (duplicate != null) throw FileNotFoundException("$targetName already exists")
    val target = File(parent, targetName)
    if (!source.renameTo(target)) throw FileNotFoundException("could not rename ${source.name}")
    notifyChanged(HddSaveTree.id(root(), parent))
    return HddSaveTree.id(root(), target)
  }

  override fun deleteDocument(documentId: String) {
    ensureAvailable()
    if (documentId == HddSaveTree.ROOT_ID) throw UnsupportedOperationException("the save root cannot be deleted")
    val target = file(documentId)
    val parent = target.parentFile
      ?: throw FileNotFoundException("could not find the parent of ${target.name}")
    val parentId = HddSaveTree.id(root(), parent)
    if (!target.deleteRecursively()) throw FileNotFoundException("could not delete ${target.name}")
    notifyChanged(parentId)
  }

  override fun openDocument(
    documentId: String,
    mode: String,
    signal: CancellationSignal?,
  ): ParcelFileDescriptor {
    ensureAvailable()
    val target = file(documentId)
    if (!target.isFile) throw FileNotFoundException("$documentId is not a file")
    val writable = mode.contains('w') || mode.contains('a') || mode.contains('t')
    if (writable) target.parentFile?.mkdirs()
    return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
  }

  override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
    val parent = runCatching { file(parentDocumentId).canonicalFile }.getOrNull() ?: return false
    val child = runCatching { file(documentId).canonicalFile }.getOrNull() ?: return false
    return child != parent && child.toPath().startsWith(parent.toPath())
  }

  private fun ensureAvailable() {
    if (HddSaveAccess.isCoreRunning(context!!)) {
      throw FileNotFoundException(context!!.getString(R.string.save_provider_in_use))
    }
  }

  private fun root() = HddSaveTree.root(context!!)

  private fun file(documentId: String): File = HddSaveTree.file(root(), documentId)

  private fun documentCursor(projection: Array<out String>? = null): MatrixCursor =
    MatrixCursor(projection ?: DOCUMENT_PROJECTION)

  private fun addDocument(cursor: MatrixCursor, file: File) {
    val flags = if (file.isDirectory) {
      DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
    } else {
      DocumentsContract.Document.FLAG_SUPPORTS_WRITE
    }
    val renameFlag = if (file.canonicalFile == root().canonicalFile) {
      0
    } else {
      DocumentsContract.Document.FLAG_SUPPORTS_RENAME
    }
    val isRoot = file.canonicalFile == root().canonicalFile
    val mutableFlags = flags or renameFlag or
      if (isRoot) 0 else DocumentsContract.Document.FLAG_SUPPORTS_DELETE
    val values = mapOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID to HddSaveTree.id(root(), file),
      DocumentsContract.Document.COLUMN_DISPLAY_NAME to
        file.name.ifEmpty { context!!.getString(R.string.save_provider_root) },
      DocumentsContract.Document.COLUMN_MIME_TYPE to mimeType(file),
      DocumentsContract.Document.COLUMN_SIZE to if (file.isFile) file.length() else 0L,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED to if (file.exists()) file.lastModified() else 0L,
      DocumentsContract.Document.COLUMN_FLAGS to mutableFlags,
    )
    val row = cursor.newRow()
    for (column in cursor.columnNames) {
      row.add(values[column])
    }
  }

  private fun mimeType(file: File): String {
    if (!file.exists() || file.isDirectory) return DocumentsContract.Document.MIME_TYPE_DIR
    val extension = file.extension.ifEmpty { return "application/octet-stream" }
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase())
      ?: "application/octet-stream"
  }

  private fun availableBytes(): Long = runCatching { root().usableSpace }.getOrDefault(0L)

  private fun notifyChanged(parentDocumentId: String) {
    context?.contentResolver?.notifyChange(
      DocumentsContract.buildChildDocumentsUri("${context!!.packageName}.saves", parentDocumentId),
      null,
    )
  }

  private companion object {
    val ROOT_PROJECTION = arrayOf(
      DocumentsContract.Root.COLUMN_ROOT_ID,
      DocumentsContract.Root.COLUMN_MIME_TYPES,
      DocumentsContract.Root.COLUMN_FLAGS,
      DocumentsContract.Root.COLUMN_ICON,
      DocumentsContract.Root.COLUMN_TITLE,
      DocumentsContract.Root.COLUMN_SUMMARY,
      DocumentsContract.Root.COLUMN_DOCUMENT_ID,
      DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
    )
    val DOCUMENT_PROJECTION = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
      DocumentsContract.Document.COLUMN_FLAGS,
    )
  }
}
