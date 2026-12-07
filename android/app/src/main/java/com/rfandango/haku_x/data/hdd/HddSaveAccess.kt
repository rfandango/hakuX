package com.rfandango.haku_x.data.hdd

import android.content.Context
import android.os.Process
import java.io.File

/** Coordinates access to the live HDD save tree across the app's processes. */
object HddSaveAccess {
  private const val PID_FILE = "native/save-provider.pid"
  private const val NATIVE_PROCESS_SUFFIX = ":native"
  private var processName = { pid: Int ->
    val command = File("/proc/$pid/cmdline").readBytes()
    command.takeWhile { it != 0.toByte() }.toByteArray().decodeToString()
  }
  private var processExists = { pid: Int -> File("/proc/$pid").exists() }

  fun coreStarted(context: Context) {
    val file = File(context.filesDir, PID_FILE)
    file.parentFile?.mkdirs()
    runCatching {
      val parent = file.parentFile ?: return@runCatching
      val temporary = File(parent, "${file.name}.${Process.myPid()}.tmp")
      temporary.writeText(Process.myPid().toString())
      if (!temporary.renameTo(file)) {
        file.writeText(Process.myPid().toString())
      }
      temporary.delete()
    }
  }

  fun coreStopped(context: Context) {
    clear(context, Process.myPid())
  }

  fun isCoreRunning(context: Context): Boolean {
    val file = File(context.filesDir, PID_FILE)
    if (!file.exists()) return false
    val contents = runCatching { file.readText().trim() }.getOrNull()
      ?: return true
    val pid = contents.toIntOrNull() ?: return true
    if (!processExists(pid)) {
      clear(context, pid)
      return false
    }
    val name = runCatching { processName(pid) }.getOrNull()
    if (name == null) {
      // A process can disappear between the existence check and the read. A
      // PID that is still there but cannot be identified is kept locked rather
      // than allowing another app to modify a live save tree.
      return processExists(pid)
    }
    val nativeProcess = context.packageName + NATIVE_PROCESS_SUFFIX
    if (name != nativeProcess) {
      clear(context, pid)
      return false
    }
    return true
  }

  private fun clear(context: Context, pid: Int) {
    runCatching {
      val file = File(context.filesDir, PID_FILE)
      if (file.readText().trim().toIntOrNull() == pid) file.delete()
    }
  }

  internal fun overrideProcessChecks(
    exists: (Int) -> Boolean,
    name: (Int) -> String,
  ) {
    processExists = exists
    processName = name
  }

  internal fun resetProcessChecks() {
    processExists = { pid -> File("/proc/$pid").exists() }
    processName = { pid ->
      val command = File("/proc/$pid/cmdline").readBytes()
      command.takeWhile { it != 0.toByte() }.toByteArray().decodeToString()
    }
  }
}

/** Converts DocumentsProvider IDs into files below the Xbox E:\UDATA tree. */
object HddSaveTree {
  const val ROOT_ID = "udata"

  fun root(context: Context): File {
    val partition = XboxHdd.folder(HddStore(context).root, 1)
    val existing = partition.listFiles()?.firstOrNull {
      it.isDirectory && it.name.equals("UDATA", ignoreCase = true)
    }
    return existing ?: File(partition, "UDATA")
  }

  fun id(root: File, file: File): String {
    if (file.canonicalFile == root.canonicalFile) return ROOT_ID
    val relative = file.canonicalFile.relativeTo(root.canonicalFile).path.replace(File.separatorChar, '/')
    return "$ROOT_ID/$relative"
  }

  fun file(context: Context, documentId: String): File = file(root(context), documentId)

  fun file(root: File, documentId: String): File {
    require(documentId == ROOT_ID || documentId.startsWith("$ROOT_ID/")) {
      "unknown document: $documentId"
    }
    val relative = documentId.removePrefix(ROOT_ID).removePrefix("/")
    val file = if (relative.isEmpty()) root else File(root, relative.replace('/', File.separatorChar))
    val rootPath = root.canonicalFile
    val filePath = file.canonicalFile
    require(filePath == rootPath || filePath.toPath().startsWith(rootPath.toPath())) {
      "document is outside UDATA: $documentId"
    }
    return file
  }

  fun validChildName(name: String): Boolean =
    name.isNotEmpty() &&
      name != "." &&
      name != ".." &&
      '/' !in name &&
      '\\' !in name &&
      name.length <= 255 &&
      '\u0000' !in name

  fun validTitleId(name: String): Boolean = name.matches(Regex("[0-9A-Fa-f]{8}"))
}
