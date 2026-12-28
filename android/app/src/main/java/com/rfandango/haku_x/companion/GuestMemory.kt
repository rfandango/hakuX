package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Copies the 4 KiB page of the title's memory at an address into the buffer; false where nothing is mapped. */
internal fun interface PageSource {
  fun read(page: Int, into: ByteArray): Boolean
}

/**
 * The running title's memory, by its own addresses. A reading takes each page once ([begin] forgets
 * them all), so what it looks at more than once is the same each time, and an address the title has
 * nothing at reads as 0 instead of faulting. One thread.
 */
internal class GuestMemory(private val source: PageSource) {
  private val pages = HashMap<Int, ByteBuffer?>()
  private val spare = ArrayList<ByteBuffer>()

  fun begin() {
    pages.values.forEach { if (it != null) spare += it }
    pages.clear()
  }

  private fun page(number: Int): ByteBuffer? = pages.getOrPut(number) {
    val buffer = spare.removeLastOrNull() ?: ByteBuffer.allocate(PAGE).order(ByteOrder.LITTLE_ENDIAN)
    if (source.read(number shl SHIFT, buffer.array())) buffer else null.also { spare += buffer }
  }

  fun u8(at: Int): Int = page(at ushr SHIFT)?.get(at and MASK)?.toInt()?.and(0xff) ?: 0

  fun s16(at: Int): Int =
    if (at and MASK <= PAGE - 2) page(at ushr SHIFT)?.getShort(at and MASK)?.toInt() ?: 0
    else (u8(at) or (u8(at + 1) shl 8)).toShort().toInt()

  fun u16(at: Int): Int = s16(at) and 0xffff

  fun i32(at: Int): Int =
    if (at and MASK <= PAGE - 4) page(at ushr SHIFT)?.getInt(at and MASK) ?: 0
    else u16(at) or (u16(at + 2) shl 16)

  fun f32(at: Int): Float = Float.fromBits(i32(at))

  /**
   * The pointer at an address, or 0 when it can't be one. The title's own memory is below the kernel's half of the addresses,
   * or in that half's window on the physical memory, where some titles put all they load.
   */
  fun pointer(at: Int): Int = i32(at).takeIf { (it >= 0x10000 || it in WINDOW) && it and 3 == 0 } ?: 0

  /** Whether there is this text at an address, and no more of it. */
  fun text(at: Int, text: String) = text.indices.all { u8(at + it) == text[it].code } && u8(at + text.length) == 0

  /** The text at an address, of at most this many characters, or none when something else than plain letters is there. */
  fun text(at: Int, most: Int): String = buildString {
    for (i in 0 until most) {
      val c = u8(at + i)
      if (c == 0) break
      if (c !in 0x20..0x7e) return ""
      append(c.toChar())
    }
  }

  private companion object {
    const val SHIFT = 12
    const val PAGE = 1 shl SHIFT
    const val MASK = PAGE - 1
    val WINDOW = (0x80010000).toInt()..(0x87ffffff).toInt()
  }
}
