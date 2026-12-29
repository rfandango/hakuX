// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// Which pictures there are is ARMSX2's (pcsx2/GamePanels/BeyondGoodAndEvil.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The archive
// is the Xbox version's.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Beyond Good & Evil's icons and its lettering, from the file of its archive (sally_clean.bf0 and the parts after it) that the
 * display's pictures are in. The file is packed in blocks, and all of them are in the first one.
 */
internal object BeyondGoodAndEvilPictures {
  /** A sheet as it is in the unpacked file: 16 grey tones or 256 colours, from the lowest row up. */
  private class Page(val width: Int, val height: Int, val pixels: Int, val palette: Int, val colors: Int)

  /** Where a character is on its sheet, in pixels. One with a width or a height below zero is drawn the other way round, as the 9 is a 6. */
  private class Cut(val x: Float, val y: Float, val w: Float, val h: Float)

  /** A font: each character gets a cell of its own, larger, white with smooth edges. */
  private class Font(val page: Page, val table: Int, val size: Int, val characters: String, val width: Int, val height: Int)

  private val LETTERS = Page(256, 128, 0x30139, 0x42bd, 16)
  private val HEADLINE = Page(256, 256, 0x34e19, 0x42f1, 16)
  private val THINGS = Page(256, 256, 0x42c35, 0x43d1, 256)
  private val FACES = Page(256, 256, 0x52fc9, 0x47d5, 256)
  private val SMALL = Font(LETTERS, 0x3413d, 3256, BeyondGoodAndEvilGauges.LETTERS.characters, 16, 24)
  private val LARGE = Font(HEADLINE, 0x3ce1d, 3156, BeyondGoodAndEvilGauges.HEADLINE.characters, 28, 36)

  private const val ARCHIVE = 0x474942 // "BIG"
  private const val FILE = 0xff807685.toInt()
  private const val CHARACTERS = 256
  private const val COLUMNS = 16
  private const val LARGER = 4

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val file = ByteBuffer.wrap(file(disc) ?: return emptyMap()).order(ByteOrder.LITTLE_ENDIAN)
    val cuts = (cuts(file, 0x52c39, 876, THINGS) + cuts(file, 0x62fcd, 616, FACES)).flatMap { c ->
      if (c == null) listOf(0f, 0f, 0f, 0f) else listOf(max(c.x, 0f), max(c.y, 0f), abs(c.w), abs(c.h))
    }
    return mapOf(
      "cuts" to numbers(cuts.toFloatArray()), "things" to sheet(file, THINGS).bitmap(), "faces" to sheet(file, FACES).bitmap(),
      "letters" to letters(file, SMALL).bitmap(), "headline" to letters(file, LARGE).bitmap(),
    )
  }

  /** The first block of the file, unpacked. The archive has a list of its files: where each is, and its number. */
  private fun file(disc: XboxDisc): ByteArray? {
    val archive = disc.file("sally_clean.bf0") ?: return null
    val head = ByteBuffer.wrap(disc.read(archive.start, 0x44) ?: return null).order(ByteOrder.LITTLE_ENDIAN)
    val count = head.getInt(8)
    if (head.getInt(0) != ARCHIVE || count !in 1..100000) return null
    val list = ByteBuffer.wrap(disc.read(archive.start + 0x44, count * 8) ?: return null).order(ByteOrder.LITTLE_ENDIAN)
    val at = (0 until count).firstOrNull { list.getInt(it * 8 + 4) == FILE }?.let { list.getInt(it * 8).toLong() and 0xffffffffL } ?: return null
    if (at + 12 > archive.size) return null
    val sizes = ByteBuffer.wrap(disc.read(archive.start + at + 4, 8) ?: return null).order(ByteOrder.LITTLE_ENDIAN)
    return RenderWare.block(disc.read(archive.start + at + 12, sizes.getInt(4)) ?: return null, sizes.getInt(0))
  }

  private fun sheet(file: ByteBuffer, p: Page) = RwImage("", p.width, p.height, IntArray(p.width * p.height) {
    val at = (p.height - 1 - it / p.width) * p.width + it % p.width
    if (p.colors == 256) file.getInt(p.palette + (file.get(p.pixels + at).toInt() and 0xff) * 4)
    else {
      val n = file.get(p.pixels + at / 2).toInt() shr (if (at % 2 != 0) 0 else 4) and 15
      (255 shl 24) or (file.get(p.palette + n * 3).toInt() and 0xff) * 0x10101
    }
  })

  /** The places of all characters of a sheet, by the font's own table. The game counts from the lower edge. */
  private fun cuts(file: ByteBuffer, table: Int, size: Int, page: Page): Array<Cut?> {
    val cuts = arrayOfNulls<Cut>(CHARACTERS)
    require("FONTDESC".indices.all { file.get(table + it).toInt() == "FONTDESC"[it].code }) { "no font there" }
    for (at in table + 12..table + size - 20 step 20) {
      val number = file.getInt(at)
      val (x0, y0, x1, y1) = List(4) { file.getFloat(at + 4 + it * 4) }
      if (number !in cuts.indices || listOf(x0, y0, x1, y1).any { !(it >= -.1f && it <= 1.1f) }) continue
      val w = (x1 - x0) * page.width
      val h = (y1 - y0) * page.height
      cuts[number] = Cut(min(x0, x1) * page.width, (1 - max(y0, y1)) * page.height, w, h)
    }
    return cuts
  }

  private fun letters(file: ByteBuffer, font: Font): RwImage {
    val from = sheet(file, font.page)
    val cuts = cuts(file, font.table, font.size, font.page)
    val width = COLUMNS * font.width * LARGER
    val rows = (font.characters.length + COLUMNS - 1) / COLUMNS
    val all = IntArray(width * rows * font.height * LARGER)
    for ((i, character) in font.characters.withIndex()) {
      val cut = cuts[character.code] ?: continue
      val left = cut.x.roundToInt()
      val top = cut.y.roundToInt()
      val w = abs(cut.w).roundToInt().coerceAtMost(font.width)
      val h = abs(cut.h).roundToInt().coerceAtMost(font.height)
      if (w < 1 || h < 1) continue
      val letter = RwImage("", w, h, IntArray(w * h) {
        val x = left + if (cut.w < 0) w - 1 - it % w else it % w
        val y = top + if (cut.h < 0) h - 1 - it / w else it / w
        if (x !in 0 until from.width || y !in 0 until from.height) 0 else from.pixels[y * from.width + x] shl 24 or 0xffffff
      })
      val large = Enlarge.by(LARGER, letter)
      val cell = i / COLUMNS * font.height * LARGER * width + i % COLUMNS * font.width * LARGER
      for (y in 0 until large.height) large.pixels.copyInto(all, cell + y * width, y * large.width, (y + 1) * large.width)
    }
    return RwImage("", width, rows * font.height * LARGER, all)
  }

  /** A picture that stands for numbers, as [Pictures.numbers] takes them. */
  private fun numbers(values: FloatArray): Bitmap {
    val pixels = IntArray(values.size * 2) {
      val bits = values[it / 2].toRawBits()
      (255 shl 24) or if (it % 2 == 0) bits ushr 16 else bits and 0xffff
    }
    return Bitmap.createBitmap(pixels, 8, pixels.size / 8, Bitmap.Config.ARGB_8888)
  }
}
