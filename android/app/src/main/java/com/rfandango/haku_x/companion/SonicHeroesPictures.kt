package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.rfandango.haku_x.data.XboxDisc
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sonic Heroes' pictures. Its display has an archive for each team, with a texture dictionary in it, and the digits of its score
 * are two pictures of the same size: the second is how opaque the first is.
 */
internal object SonicHeroesPictures {
  /** By the number of the team: Sonic, Dark, Rose and Chaotix. */
  private val TEAMS = listOf("", "D", "R", "C")

  /** An archive: 256 names of 64 bytes, then the files, with the number of the name and the packed size before each. */
  private const val NAMES = 0x18
  private const val NAME_SIZE = 64
  private const val COUNT = 256
  private const val MOST_BYTES = 4 shl 20

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    fun file(name: String) = disc.file(name)?.takeIf { it.size in 1..MOST_BYTES }?.let { disc.read(it.start, it.size.toInt()) }
    val found = HashMap<String, Bitmap>()
    for ((team, letter) in TEAMS.withIndex()) {
      val archive = file("DVD/game_disp$letter.one") ?: continue
      for (image in pictures(archive, team)) found[image.name] = image.bitmap()
    }
    val digits = file("DVD/font/a_num_sa.png")
    val opaque = file("DVD/font/a_num_sb.png")
    if (digits != null && opaque != null) {
      val shape = BitmapFactory.decodeByteArray(digits, 0, digits.size)
      val mask = BitmapFactory.decodeByteArray(opaque, 0, opaque.size)
      if (shape != null && mask != null && shape.width == mask.width && shape.height == mask.height) {
        val size = shape.width * shape.height
        val pixels = IntArray(size)
        val alpha = IntArray(size)
        shape.getPixels(pixels, 0, shape.width, 0, 0, shape.width, shape.height)
        mask.getPixels(alpha, 0, shape.width, 0, 0, shape.width, shape.height)
        for (i in pixels.indices) pixels[i] = pixels[i] and 0xffffff or (alpha[i] and 0xff shl 24)
        found["a"] = Bitmap.createBitmap(pixels, shape.width, shape.height, Bitmap.Config.ARGB_8888)
      }
    }
    return found
  }

  /** The heads of a team, by names with its number. The first has all the other pictures too. */
  fun pictures(archive: ByteArray, team: Int): List<RwImage> {
    val wanted = SonicHeroesGauges.HEADS + if (team == 0) SonicHeroesGauges.NEEDED else emptyList()
    return RenderWare.pictures(unpack(archive, ".txd") ?: return emptyList()) { it in wanted }
      .map { if (it.name in SonicHeroesGauges.HEADS) RwImage("${it.name}_$team", it.width, it.height, it.pixels) else it }
  }

  /** The first file of an archive whose name ends like this. */
  private fun unpack(archive: ByteArray, end: String): ByteArray? {
    val b = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
    var at = NAMES + COUNT * NAME_SIZE
    while (at + 12 <= archive.size) {
      val number = b.getInt(at)
      val size = b.getInt(at + 4)
      at += 12
      if (number !in 0 until COUNT || size !in 1..archive.size - at) return null
      val name = String(archive, NAMES + number * NAME_SIZE, NAME_SIZE, Charsets.ISO_8859_1).substringBefore('\u0000')
      if (name.endsWith(end, ignoreCase = true)) return unpack(archive.copyOfRange(at, at + size))
      at += size
    }
    return null
  }

  private class Unpacked : ByteArrayOutputStream(1 shl 19) {
    fun again(distance: Int, length: Int) {
      require(distance in 1..count && count + length <= MOST_BYTES) { "packed data out of range" }
      repeat(length) { write(buf[count - distance].toInt()) }
    }
  }

  /** Sega's PRS: bits, eight to a byte and the lowest first, say whether a byte or a copy of earlier ones follows. */
  fun unpack(data: ByteArray): ByteArray {
    val out = Unpacked()
    var at = 0
    var bits = 0
    var left = 0
    fun next() = data[at++].toInt() and 0xff
    fun bit(): Int {
      if (left == 0) {
        bits = next()
        left = 8
      }
      return (bits and 1).also {
        bits = bits shr 1
        left--
      }
    }
    while (true) {
      if (bit() == 1) {
        out.write(next())
      } else if (bit() == 1) {
        val word = next() or (next() shl 8)
        if (word == 0) return out.toByteArray()
        val length = if (word and 7 == 0) next() + 1 else (word and 7) + 2
        out.again(0x2000 - (word shr 3), length)
      } else {
        val length = bit() * 2 + bit() + 2
        out.again(256 - next(), length)
      }
    }
  }
}
