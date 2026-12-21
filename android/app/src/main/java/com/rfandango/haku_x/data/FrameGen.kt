package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile

/**
 * Frame generation's Lossless.dll: the user's own copy of Lossless Scaling's (a paid app; nothing
 * of it ships with hakuX), picked once and copied into the app's storage, where the core reads the
 * interpolation shaders out of it (hw/xbox/hle/vk/framegen.h). The settings choose how many frames
 * are shown per game frame (AppPrefs.frameGen, a game's override GameSetting.FRAME_GEN).
 */
object FrameGen {
  /** Frame generation off, or the frames shown per game frame. */
  const val OFF = "off"
  val MULTIPLIERS = listOf(OFF, "2", "3", "4")

  /** LSFG 3.1, or LSFG 4 (Lossless Scaling 3.3 and later). */
  const val MODEL_3 = "3"
  const val MODEL_4 = "4"
  val MODELS = listOf(MODEL_3, MODEL_4)

  /** The motion detail: automatic (at most 432 lines), or a share of the picture's size. */
  const val DETAIL_AUTO = "auto"
  val DETAILS = listOf(DETAIL_AUTO, "50", "75", "100")

  fun dllFile(context: Context) = File(context.filesDir, "lsfg/Lossless.dll")

  fun imported(context: Context) = dllFile(context).isFile

  /** Why an import failed. */
  enum class ImportError { UNREADABLE, NOT_A_DLL, NO_SPACE }

  /**
   * The file at [uri] copied in place of any earlier one, if it is a Windows DLL (a PE image with
   * resources: the shaders are among them; the core checks the rest at the game's start). Null when
   * it was imported. Not on the main thread.
   */
  fun import(context: Context, uri: Uri): ImportError? {
    val dest = dllFile(context)
    val tmp = File(dest.parentFile, "Lossless.dll.tmp")
    dest.parentFile?.mkdirs()
    try {
      val input = context.contentResolver.openInputStream(uri) ?: return ImportError.UNREADABLE
      input.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
    } catch (e: java.io.IOException) {
      tmp.delete()
      return if (e.message?.contains("ENOSPC") == true) ImportError.NO_SPACE else ImportError.UNREADABLE
    } catch (e: SecurityException) {
      tmp.delete()
      return ImportError.UNREADABLE
    }
    if (!looksLikeDll(tmp)) {
      tmp.delete()
      return ImportError.NOT_A_DLL
    }
    if (!tmp.renameTo(dest)) {
      tmp.delete()
      return ImportError.UNREADABLE
    }
    return null
  }

  fun remove(context: Context) {
    dllFile(context).delete()
  }

  /** "MZ", then "PE\0\0" where the DOS header points, then a resource directory in its optional header. */
  private fun looksLikeDll(file: File): Boolean {
    return runCatching { peWithResources(file) }.getOrDefault(false)
  }

  private fun peWithResources(file: File): Boolean {
    RandomAccessFile(file, "r").use { f ->
      if (f.length() < 1024) return false
      if (f.readUnsignedByte() != 'M'.code || f.readUnsignedByte() != 'Z'.code) return false
      f.seek(0x3C)
      val pe = Integer.reverseBytes(f.readInt()).toLong()
      if (pe < 0 || pe + 24 + 2 > f.length()) return false
      f.seek(pe)
      if (f.readInt() != 0x50450000) return false               /* "PE\0\0" */
      f.seek(pe + 24)
      val magic = java.lang.Short.reverseBytes(f.readShort()).toInt() and 0xFFFF
      /* the data directories: 96 bytes into a PE32 optional header, 112 into a PE32+ one; the
       * resource table is the third */
      val dirs = when (magic) {
        0x10B -> 96
        0x20B -> 112
        else -> return false
      }
      val resource = pe + 24 + dirs + 2 * 8
      if (resource + 8 > f.length()) return false
      f.seek(resource)
      return Integer.reverseBytes(f.readInt()) != 0
    }
  }
}
