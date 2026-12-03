package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import java.io.IOException
import java.nio.ByteBuffer

/** Expose a picked document tree as one read-only fd to the core, including its sector reads. */
internal object FolderDisc {
  fun isFolder(context: Context, uri: Uri) =
    DocumentsContract.isTreeUri(uri) && context.contentResolver.getType(uri) == Document.MIME_TYPE_DIR

  private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
    Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)

  private fun children(context: Context, tree: Uri, id: String): List<FolderImage.Node> {
    val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
    val rows = context.contentResolver.query(uri, columns, null, null, null)
      ?: throw IOException("Cannot list game folder $id")
    return rows.use {
      val nodes = mutableListOf<FolderImage.Node>()
      while (it.moveToNext()) {
        val dir = it.getString(2) == Document.MIME_TYPE_DIR
        nodes += FolderImage.Node(it.getString(1), it.getString(0),
          if (it.isNull(3)) -1L else it.getLong(3), dir)
      }
      nodes
    }
  }

  fun bootFile(context: Context, tree: Uri): Uri {
    val entry = children(context, tree, DocumentsContract.getDocumentId(tree))
      .firstOrNull { it.children == null && it.name.equals("default.xbe", true) }
      ?: throw IOException("No default.xbe in $tree")
    return DocumentsContract.buildDocumentUriUsingTree(tree, entry.id)
  }

  fun open(context: Context, tree: Uri): ParcelFileDescriptor {
    val resolver = context.contentResolver
    val seen = HashSet<String>()
    fun childUri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    fun load(dir: FolderImage.Node, depth: Int) {
      if (depth > 128 || !seen.add(dir.id)) throw IOException("Invalid directory tree at ${dir.name}")
      for (child in children(context, tree, dir.id)) {
        dir.children.add(child)
        if (child.children != null) load(child, depth + 1)
        else if (child.size < 0) {
          child.size = resolver.openFileDescriptor(childUri(child.id), "r")?.use { it.statSize } ?: -1L
        }
      }
    }
    val root = FolderImage.Node("", DocumentsContract.getDocumentId(tree), 0, true)
    load(root, 0)
    val image = FolderImage(root)
    val worker = HandlerThread("Xbox disc reads").apply { start() }
    val callback = object : ProxyFileDescriptorCallback() {
      // All callbacks run on worker. Keep a few frequently read SAF files open.
      private val streams = LinkedHashMap<String, ParcelFileDescriptor.AutoCloseInputStream>(8, 0.75f, true)

      override fun onGetSize() = image.size()

      override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
        image.read(offset, size, data) { id, pos, out, at, count ->
          val stream = streams[id] ?: run {
            if (streams.size >= 8) {
              val eldest = streams.entries.iterator().next()
              streams.remove(eldest.key)?.close()
            }
            val fd = resolver.openFileDescriptor(childUri(id), "r") ?: throw IOException("Cannot open $id")
            ParcelFileDescriptor.AutoCloseInputStream(fd).also { streams[id] = it }
          }
          val buf = ByteBuffer.wrap(out, at, count)
          var p = pos
          while (buf.hasRemaining()) {
            val n = stream.channel.read(buf, p)
            if (n <= 0) throw IOException("Short read in $id at $p")
            p += n
          }
        }
      } catch (e: Exception) {
        Log.e("hakuX-disc", "Folder read failed at $offset", e)
        throw ErrnoException("read", OsConstants.EIO)
      }

      override fun onRelease() {
        streams.values.forEach { runCatching { it.close() } }
        streams.clear()
        worker.quitSafely()
      }
    }
    return try {
      context.getSystemService(StorageManager::class.java)!!.openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(worker.looper))
    } catch (e: Exception) {
      worker.quitSafely()
      throw e
    }
  }
}
