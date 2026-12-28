// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/MidnightClub3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). Where it is and what it looks
// like is of the Xbox version.

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The part of the world on the picture of a city, by the game's own numbers for it. It counts to the south. */
internal data class MidnightClubBorders(val west: Float, val east: Float, val north: Float, val south: Float) {
  val sane get() = east - west in 100f..100000f && south - north in 100f..100000f

  // The panel's map is a square with that in its middle.
  val size = max(east - west, south - north)
  val left = (west + east - size) / 2
  val top = (north + south - size) / 2
  val square = MapSquare(left, -top, size)
}

/** The pictures of Midnight Club 3's display, out of the game's memory. All but the letters are stored from the lowest row to the highest. */
internal object MidnightClubPictures {
  /** One of the display's fonts. Its letters are on up to four pictures, and each picture begins with a letter in its corner. */
  class Font(
    val name: String,
    /** Where the record of the standings has it. */
    val at: Int, val characters: String,
    /** The cells of the panel's picture, in the font's pixels, and how much of them is above the line. */
    val columns: Int, val width: Int, val height: Int, val above: Int,
  )

  val FONTS = listOf(Font("letters", 0x84, RoadLettering.CHARACTERS, 12, 46, 34, 23), Font("digits", 0x88, "0123456789", 5, 56, 30, 29))

  /** A picture of the map, which comes from the disc while the game runs. */
  fun streamed(m: GuestMemory, picture: Int): GuestPicture? {
    val block = if (picture == 0) 0 else m.pointer(picture + 0xc)
    // The block names the place that leads to it, which it does not while it is still being read.
    if (block == 0 || m.i32(block + 8) != picture + 0xc) return null
    return GuestTexture.read(m, block + 0x20)
  }

  /** One of the other pictures: a byte for each pixel, and a palette. */
  fun painted(m: GuestMemory, picture: Int): GuestPicture? {
    val colours = if (picture == 0) 0 else m.pointer(picture + 0x10)
    val sizes = if (picture == 0) 0 else m.pointer(picture + 0x14)
    val texture = if (sizes == 0) 0 else m.pointer(sizes + 8)
    if (colours == 0 || texture == 0) return null
    val format = m.i32(texture + 12)
    val across = format ushr 20 and 15
    val down = format ushr 24 and 15
    if (format ushr 8 and 0xff != INDEXED || across !in 2..9 || down !in 2..9) return null
    val width = 1 shl across
    val height = 1 shl down
    val pixels = copy(m, m.i32(texture + 4), width * height)
    val palette = copy(m, m.i32(colours + 8), 256 * 4)
    return GuestPicture { name ->
      RwImage(name, width, height, IntArray(width * height) {
        palette.getInt((pixels.get(RenderWare.swizzled(it % width, it / width, width, height)).toInt() and 0xff) * 4)
      })
    }
  }

  /** Tells the palette of a picture from another one it had, by some of its colours. */
  fun paint(m: GuestMemory, picture: Int): Int {
    val colours = if (picture == 0) 0 else m.pointer(picture + 0x10)
    if (colours == 0) return 0
    val palette = m.i32(colours + 8) or (1 shl 31)
    return (0 until 256 step 5).fold(0) { sum, i -> sum * 31 + m.i32(palette + i * 4) }
  }

  private fun copy(m: GuestMemory, physical: Int, bytes: Int): ByteBuffer {
    val data = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until bytes step 4) data.putInt(i, m.i32((physical or (1 shl 31)) + i))
    return data
  }

  /** The city, in the middle of a square. */
  fun city(m: GuestMemory, picture: Int, borders: MidnightClubBorders): GuestPicture? {
    val city = streamed(m, picture)?.flipped() ?: return null
    return GuestPicture { name ->
      val from = city.image(name)
      smooth(name, from, CITY, CITY) { x, y, at ->
        val east = borders.left + (x + .5f) / CITY * borders.size
        val south = borders.top + (y + .5f) / CITY * borders.size
        at[0] = (east - borders.west) / (borders.east - borders.west) * from.width - .5f
        at[1] = (south - borders.north) / (borders.south - borders.north) * from.height - .5f
      }
    }
  }

  /** A dial with its needles, four times as large. */
  fun dial(m: GuestMemory, picture: Int): GuestPicture? {
    val dial = painted(m, picture)?.flipped() ?: return null
    return GuestPicture { name -> dial.image(name).let { larger(name, it, 4) } }
  }

  /** The signs of the small map for places, in a row of cells. The star is there twice: for the player's own club and for the others. */
  fun signs(m: GuestMemory, map: Int): GuestPicture? {
    val signs = SIGNS.map { (at, colour) -> (streamed(m, m.pointer(map + at))?.flipped() ?: return null) to colour }
    return GuestPicture { name ->
      val row = IntArray(SIGN * SIGN * signs.size)
      for ((i, sign) in signs.withIndex()) {
        val image = sign.first.image(name)
        val cell = larger(name, image, SIGN / image.width)
        for (p in 0 until SIGN * SIGN) {
          var pixel = cell.pixels[p] and (255 shl 24)
          for (c in 0 until 24 step 8) pixel = pixel or ((cell.pixels[p] shr c and 0xff) * (sign.second shr c and 0xff) / 255 shl c)
          row[p / SIGN * SIGN * signs.size + i * SIGN + p % SIGN] = pixel
        }
      }
      RwImage(name, SIGN * signs.size, SIGN, row)
    }
  }

  private class Letter(val picture: Int, val left: Int, val top: Int, val width: Int, val height: Int, val up: Int)

  fun letters(m: GuestMemory, standings: Int, font: Font): GuestPicture? {
    val record = m.pointer(standings + font.at)
    val list = if (record == 0) 0 else m.pointer(record)
    val glyphs = if (record == 0) 0 else m.pointer(record + 0x64)
    val count = if (record == 0) 0 else m.u16(record + 4)
    val glyphCount = if (record == 0) 0 else m.i32(record + 0x68)
    if (list == 0 || glyphs == 0 || count !in 1..4 || glyphCount !in 1..255) return null
    val pictures = List(count) { painted(m, m.pointer(list + it * 4)) ?: return null }
    val letters = HashMap<Int, Letter>()
    var picture = 0
    for (i in 0 until glyphCount) {
      val glyph = glyphs + i * 12
      if (i > 0 && m.u16(glyph + 4) == 0) picture++
      letters[m.i32(glyph)] = Letter(picture, m.u8(glyph + 4), m.u8(glyph + 5), min(m.u8(glyph + 6), font.width), m.u8(glyph + 7), m.u8(glyph + 8).toByte().toInt())
    }
    return GuestPicture { name -> draw(name, font, pictures.map { it.image(name) }, letters) }
  }

  private fun draw(name: String, font: Font, pictures: List<RwImage>, letters: Map<Int, Letter>): RwImage {
    val ink = pictures.map { image -> FloatArray(image.pixels.size) { (image.pixels[it] ushr 24) / 255f } }
    val wide = font.width * LARGER
    val high = font.height * LARGER
    val across = font.columns * wide
    val down = (font.characters.length + font.columns - 1) / font.columns * high
    val sheet = IntArray(across * down) { 0xffffff }
    for ((i, character) in font.characters.withIndex()) {
      val letter = letters[character.code]?.takeIf { it.width > 0 && it.picture < pictures.size } ?: continue
      val from = pictures[letter.picture]
      if (letter.left + letter.width > from.width || letter.top + letter.height > from.height) continue
      GuestFont.enlarge(
        ink[letter.picture], letter.top * from.width + letter.left, from.width, letter.width, letter.height, LARGER, 0, font.above + letter.up,
        sheet, i / font.columns * high * across + i % font.columns * wide, across, wide, high,
      )
    }
    return RwImage(name, across, down, sheet)
  }

  private fun larger(name: String, image: RwImage, k: Int) = smooth(name, image, image.width * k, image.height * k) { x, y, at ->
    at[0] = (x + .5f) / k - .5f
    at[1] = (y + .5f) / k - .5f
  }

  /** A picture out of another one: [place] says where in that each of its pixels is. */
  private fun smooth(name: String, from: RwImage, width: Int, height: Int, place: (Int, Int, FloatArray) -> Unit): RwImage {
    val pixels = IntArray(width * height)
    val at = FloatArray(2)
    for (y in 0 until height) for (x in 0 until width) {
      place(x, y, at)
      pixels[y * width + x] = between(from, at[0], at[1])
    }
    return RwImage(name, width, height, pixels)
  }

  private val byX = ThreadLocal.withInitial { FloatArray(4) }
  private val byY = ThreadLocal.withInitial { FloatArray(4) }

  private fun weights(t: Float, into: FloatArray) {
    into[0] = ((2 - t) * t - 1) * t / 2
    into[1] = ((3 * t - 5) * t * t + 2) / 2
    into[2] = ((4 - 3 * t) * t + 1) * t / 2
    into[3] = (t - 1) * t * t / 2
  }

  /** A place in a picture between its pixels, along smooth curves through them. Beyond its edges there is nothing. */
  private fun between(from: RwImage, x: Float, y: Float): Int {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    if (x0 < -2 || y0 < -2 || x0 > from.width || y0 > from.height) return 0
    val acrossBy = byX.get()!!
    val downBy = byY.get()!!
    weights(x - x0, acrossBy)
    weights(y - y0, downBy)
    var alpha = 0f
    var red = 0f
    var green = 0f
    var blue = 0f
    for (j in 0..3) for (i in 0..3) {
      val column = x0 - 1 + i
      val row = y0 - 1 + j
      if (column !in 0 until from.width || row !in 0 until from.height) continue
      val pixel = from.pixels[row * from.width + column]
      val part = acrossBy[i] * downBy[j] * (pixel ushr 24)
      alpha += part
      red += part * (pixel shr 16 and 0xff)
      green += part * (pixel shr 8 and 0xff)
      blue += part * (pixel and 0xff)
    }
    if (alpha < 1) return 0
    fun colour(sum: Float) = (sum / alpha).roundToInt().coerceIn(0, 255)
    return min(alpha.roundToInt(), 255) shl 24 or (colour(red) shl 16) or (colour(green) shl 8) or colour(blue)
  }

  private const val INDEXED = 0xb
  private const val CITY = 1024
  private const val LARGER = 3
  private const val SIGN = 96

  /** Where the small map's record has each, and the colour that the game gives it: garage, tournament, mover, and a club's race. */
  private val SIGNS = listOf(0x98 to 0xffffff, 0x9c to 0xffff54, 0xa0 to 0xffffff, 0xa4 to 0xffff4d, 0xa4 to 0x808080)
}
