package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A picture that is made of what was copied out of the game's memory. */
internal fun interface GuestPicture {
  fun image(name: String): RwImage

  /** The same picture the other way up: some games keep theirs from the bottom row on. */
  fun flipped() = GuestPicture { name ->
    val image = image(name)
    val pixels = IntArray(image.pixels.size)
    for (y in 0 until image.height) image.pixels.copyInto(pixels, y * image.width, (image.height - 1 - y) * image.width, (image.height - y) * image.width)
    RwImage(name, image.width, image.height, pixels)
  }

  /** The same picture with nothing behind it shining through. */
  fun opaque() = GuestPicture { name ->
    val image = image(name)
    RwImage(name, image.width, image.height, IntArray(image.pixels.size) { image.pixels[it] or (255 shl 24) })
  }
}

/** One of the game's textures, copied out of its memory as the console's GPU has it. Never changed. */
internal class GuestTexture(val width: Int, val height: Int, private val kind: Int, private val data: ByteBuffer) : GuestPicture {
  override fun image(name: String): RwImage {
    if (kind in COMPRESSED) return RwImage(name, width, height, RenderWare.dxt(data, 0, width, height, kind))
    val pixels = IntArray(width * height)
    for (y in 0 until height) for (x in 0 until width) {
      val pixel = data.getInt(RenderWare.swizzled(x, y, width, height) * 4)
      pixels[y * width + x] = if (kind == OPAQUE) pixel or (255 shl 24) else pixel
    }
    return RwImage(name, width, height, pixels)
  }

  companion object {
    private const val COLOURS = 0x6
    private const val OPAQUE = 0x7
    private val COMPRESSED = setOf(0xc, 0xe, 0xf)

    /**
     * The texture that a structure of Direct3D describes: a word with its kind, its place in physical memory, one more word,
     * and its format with how many times two its sides are. Null for a format that no panel needs so far.
     */
    fun read(m: GuestMemory, at: Int): GuestTexture? {
      val format = m.i32(at + 12)
      val kind = format ushr 8 and 0xff
      val across = format ushr 20 and 15
      val down = format ushr 24 and 15
      if (kind != COLOURS && kind != OPAQUE && kind !in COMPRESSED || across !in 2..10 || down !in 2..10) return null
      val pixels = 1 shl across + down
      val from = m.i32(at + 4) or (1 shl 31)
      val data = ByteBuffer.allocate(if (kind == 0xc) pixels / 2 else if (kind in COMPRESSED) pixels else pixels * 4)
        .order(ByteOrder.LITTLE_ENDIAN)
      for (i in 0 until data.capacity() step 4) data.putInt(i, m.i32(from + i))
      return GuestTexture(1 shl across, 1 shl down, kind, data)
    }
  }
}
