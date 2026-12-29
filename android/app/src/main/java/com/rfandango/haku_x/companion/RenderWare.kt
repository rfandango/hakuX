package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A picture of a texture dictionary, as Android's colours (ARGB, one Int to a pixel). */
internal class RwImage(val name: String, val width: Int, val height: Int, val pixels: IntArray) {
  fun bitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}

/**
 * RenderWare's texture dictionaries (.txd) as the Xbox versions of the Grand Theft Auto games have them on the disc: DXT1, 3
 * and 5, and swizzled 8-bit pictures with a palette of 32 or 256 colours. Those in gta3.img are packed with LZO as well.
 * Sonic Heroes has the same dictionaries, with some 32-bit pictures.
 */
internal object RenderWare {
  private const val PACKED = 0x67a3a1ce
  private const val DICTIONARY = 0x16
  private const val TEXTURE = 0x15

  /** From a texture's data: its name, format, size, kind of compression, and where its pixels start. */
  private const val NAME = 8
  private const val FORMAT = 0x48
  private const val WIDTH = 0x50
  private const val DEPTH = 0x54
  private const val KIND = 0x57
  private const val PIXELS = 0x5c

  private const val MOST_BYTES = 8 shl 20

  /** The pictures in a dictionary whose names are [wanted]. Throws on data that isn't one. */
  fun pictures(data: ByteArray, wanted: (String) -> Boolean): List<RwImage> {
    val b = ByteBuffer.wrap(unpack(data)).order(ByteOrder.LITTLE_ENDIAN)
    require(b.getInt(0) == DICTIONARY) { "not a texture dictionary" }
    val found = ArrayList<RwImage>()
    // The dictionary's own header, then a structure with the count of pictures.
    var at = 12 + 12 + b.getInt(16)
    while (at + 24 + PIXELS <= b.capacity() && b.getInt(at) == TEXTURE) {
      val image = at + 24
      val name = StringBuilder().apply {
        for (i in 0 until 32) b.get(image + NAME + i).toInt().let { if (it == 0) return@apply else append(it.toChar()) }
      }.toString().lowercase(java.util.Locale.ROOT)
      if (wanted(name)) picture(b, image, name)?.let { found += it }
      at += 12 + b.getInt(at + 4)
    }
    return found
  }

  private fun picture(b: ByteBuffer, at: Int, name: String): RwImage? {
    val w = b.getShort(at + WIDTH).toInt() and 0xffff
    val h = b.getShort(at + WIDTH + 2).toInt() and 0xffff
    if (w !in 1..1024 || h !in 1..1024 || w and (w - 1) != 0 || h and (h - 1) != 0) return null
    val kind = b.get(at + KIND).toInt()
    if (kind != 0) {
      if (kind != 0xc && kind != 0xe && kind != 0xf || w < 4 || h < 4) return null
      return RwImage(name, w, h, dxt(b, at + PIXELS, w, h, kind))
    }
    if (b.get(at + DEPTH).toInt() == 32) {
      return RwImage(name, w, h, IntArray(w * h) { b.getInt(at + PIXELS + 4 * swizzled(it % w, it / w, w, h)) })
    }
    val colours = when (b.getInt(at + FORMAT) and 0x6000) {
      0x4000 -> 32
      0x2000 -> 256
      else -> return null
    }
    val palette = IntArray(256) { if (it < colours) b.getInt(at + PIXELS + 4 * it) else 0 }
    val start = at + PIXELS + 4 * colours
    val pixels = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) pixels[y * w + x] = palette[b.get(start + swizzled(x, y, w, h)).toInt() and 0xff]
    return RwImage(name, w, h, pixels)
  }

  /** Where the console's GPU keeps a pixel: the bits of both places take turns, while each has any. */
  fun swizzled(x: Int, y: Int, w: Int, h: Int): Int {
    var out = 0
    var bit = 0
    var side = 1
    while (side < w || side < h) {
      if (side < w) out = out or ((if (x and side != 0) 1 else 0) shl bit++)
      if (side < h) out = out or ((if (y and side != 0) 1 else 0) shl bit++)
      side = side shl 1
    }
    return out
  }

  /** The pixels of a compressed texture: DXT1 (0xc), 3 (0xe) or 5 (0xf). */
  fun dxt(b: ByteBuffer, start: Int, w: Int, h: Int, kind: Int): IntArray {
    val out = IntArray(w * h)
    val colours = IntArray(4)
    val alphas = IntArray(8)
    var at = start
    for (y in 0 until h step 4) for (x in 0 until w step 4) {
      var alphaBits = 0L
      if (kind != 0xc) {
        alphaBits = b.getLong(at)
        if (kind == 0xf) {
          val a0 = (alphaBits and 0xff).toInt()
          val a1 = (alphaBits shr 8 and 0xff).toInt()
          alphas[0] = a0
          alphas[1] = a1
          if (a0 > a1) for (j in 1..6) alphas[j + 1] = ((7 - j) * a0 + j * a1) / 7
          else {
            for (j in 1..4) alphas[j + 1] = ((5 - j) * a0 + j * a1) / 5
            alphas[6] = 0
            alphas[7] = 255
          }
          alphaBits = alphaBits ushr 16
        }
        at += 8
      }
      val c0 = b.getShort(at).toInt() and 0xffff
      val c1 = b.getShort(at + 2).toInt() and 0xffff
      val bits = b.getInt(at + 4)
      at += 8
      colours[0] = rgb565(c0)
      colours[1] = rgb565(c1)
      if (kind != 0xc || c0 > c1) {
        colours[2] = blend(colours[0], colours[1], 2, 1)
        colours[3] = blend(colours[0], colours[1], 1, 2)
      } else {
        colours[2] = blend(colours[0], colours[1], 1, 1)
        colours[3] = 0
      }
      for (j in 0 until 16) {
        var colour = colours[bits ushr (2 * j) and 3]
        if (kind == 0xe) colour = (colour and 0xffffff) or (((alphaBits ushr (4 * j) and 15).toInt() * 17) shl 24)
        if (kind == 0xf) colour = (colour and 0xffffff) or (alphas[(alphaBits ushr (3 * j) and 7).toInt()] shl 24)
        out[(y + j / 4) * w + x + j % 4] = colour
      }
    }
    return out
  }

  private fun rgb565(c: Int): Int =
    (255 shl 24) or ((c shr 11) * 255 / 31 shl 16) or ((c shr 5 and 63) * 255 / 63 shl 8) or ((c and 31) * 255 / 31)

  private fun blend(a: Int, b: Int, ofA: Int, ofB: Int): Int {
    fun part(shift: Int) = ((a shr shift and 255) * ofA + (b shr shift and 255) * ofB) / (ofA + ofB) shl shift
    return (255 shl 24) or part(16) or part(8) or part(0)
  }

  /** The data as it is, or out of its packed blocks: each has a flag, its size and its packed size before it. */
  fun unpack(data: ByteArray): ByteArray {
    val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    if (data.size < 24 || b.getInt(0) != PACKED) return data
    val out = Unpacked()
    val end = minOf(12L + b.getInt(8), data.size.toLong()).toInt()
    var at = 12
    while (at + 12 <= end) {
      val size = b.getInt(at + 8)
      at += 12
      require(size in 1..end - at) { "a packed block is cut short" }
      lzo(data, at, out)
      at += size
    }
    return out.toByteArray()
  }

  /** One packed block on its own, of which [size] bytes come. Or the block itself, when it isn't packed. */
  fun block(data: ByteArray, size: Int): ByteArray {
    if (size == data.size) return data
    val out = Unpacked()
    lzo(data, 0, out)
    require(out.size() == size) { "${out.size()} bytes and not $size in a packed block" }
    return out.toByteArray()
  }

  private class Unpacked : ByteArrayOutputStream(16384) {
    /** Repeats [length] bytes from [distance] back. */
    fun again(distance: Int, length: Int) {
      require(distance in 1..count && count + length <= MOST_BYTES) { "packed data out of range" }
      repeat(length) { write(buf[count - distance].toInt()) }
    }
  }

  /** One LZO1X block, from [start] to its end mark. */
  private fun lzo(s: ByteArray, start: Int, out: Unpacked) {
    var i = start
    fun next() = s[i++].toInt() and 0xff
    fun long(base: Int): Int {
      var n = base
      while (s[i].toInt() == 0) {
        n += 255
        i++
      }
      return n + next()
    }
    fun plain(n: Int) {
      out.write(s, i, n)
      i += n
    }
    // How many plain bytes came just before: 1 to 3, or 4 for more. It changes what a small code means.
    var state = 0
    if (s[i].toInt() and 0xff > 17) {
      val n = next() - 17
      plain(n)
      state = minOf(n, 4)
    }
    while (true) {
      val t = next()
      val length: Int
      val distance: Int
      val after: Int
      if (t < 16) {
        if (state == 0) {
          plain((if (t == 0) long(15) else t) + 3)
          state = 4
          continue
        }
        distance = (t shr 2) + (next() shl 2) + if (state == 4) 2049 else 1
        length = if (state == 4) 3 else 2
        after = t and 3
      } else if (t >= 64) {
        distance = (t shr 2 and 7) + (next() shl 3) + 1
        length = (t shr 5) + 1
        after = t and 3
      } else {
        val mask = if (t >= 32) 31 else 7
        length = (if (t and mask == 0) long(mask) else t and mask) + 2
        val word = next() or (next() shl 8)
        after = word and 3
        if (t >= 32) distance = (word shr 2) + 1
        else {
          val far = (t and 8 shl 11) + (word shr 2)
          if (far == 0) return
          distance = far + 16384
        }
      }
      out.again(distance, length)
      state = after
      if (after != 0) plain(after)
    }
  }
}
