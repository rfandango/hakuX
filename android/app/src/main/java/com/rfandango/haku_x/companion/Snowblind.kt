// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/Snowblind.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for how the engine keeps its things on the Xbox.

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What both parts of Baldur's Gate: Dark Alliance share: the engine loads files with many small ones in them, and looks up its pictures and
 * texts by name. The files are in a list at [files] with [fileSize] bytes for each, and at [texts] is a pointer for each text, at a place
 * that is made of its name.
 */
internal class Snowblind(private val files: Int, private val fileSize: Int, private val texts: Int) {
  /** The address of a part of a loaded file, or 0. */
  fun find(m: GuestMemory, file: String, part: String): Int {
    val entry = (0 until FILES).map { files + it * fileSize }.firstOrNull { m.text(it, file) } ?: return 0
    val start = m.pointer(entry + FILE_START)
    if (start == 0) return 0
    // The parts are in the order of their names.
    var first = 0
    var end = m.u16(start)
    while (first < end) {
      val middle = (first + end) / 2
      val at = start + 4 + middle * PART_SIZE
      val order = part.compareTo(m.text(at, PART_NAME))
      if (order == 0) return m.pointer(at + PART_ADDRESS)
      if (order < 0) end = middle else first = middle + 1
    }
    return 0
  }

  /** A text of the game by its name, in the player's language. Empty when there is none. */
  fun text(m: GuestMemory, name: String): String {
    if (name.isEmpty()) return ""
    var sum = 0
    for (letter in name) {
      sum += letter.code
      sum += sum shl 10
      sum = sum xor (sum shr 6)
    }
    sum += sum shl 3
    sum = sum xor (sum shr 11)
    for (i in 0 until TEXTS) {
      val at = m.i32(texts + ((sum + i) and (TEXTS - 1)) * 4)
      if (at < 0x10000) return ""
      if (m.text(at, name)) return letters(m, at + name.length + 2 and 1.inv())
    }
    return ""
  }

  /** The letters from an address on, which have two bytes each. */
  private fun letters(m: GuestMemory, from: Int): String = buildString {
    for (i in 0 until TEXT_MOST) {
      val letter = m.u16(from + i * 2)
      if (letter == 0) break
      // Some texts have their letters counted from the space on, from one of two numbers.
      val space = SPACES.firstOrNull { letter - it in 0 until 0x60 }
      when {
        space != null -> append((letter - space + 0x20).toChar())
        letter < 0x100 -> append(letter.toChar())
        letter == 0x2019 -> append('\'')
        letter == 0x201c || letter == 0x201d -> append('"')
        letter == 0x2026 -> append("...")
        letter == 0x153 -> append("oe")
        else -> append(' ')
      }
    }
  }

  /** The text for an area by its short name. Some have it under a shorter one, such as "cellar" for "cellar1". */
  fun area(m: GuestMemory, name: String): String =
    (name.length downTo 2).firstNotNullOfOrNull { text(m, name.take(it)).takeIf(String::isNotEmpty) } ?: ""

  private companion object {
    const val FILES = 64
    const val FILE_START = 0x30
    const val PART_SIZE = 0x40
    const val PART_NAME = 0x38
    const val PART_ADDRESS = 0x38
    const val TEXTS = 0x1000
    const val TEXT_MOST = 1000
    val SPACES = intArrayOf(0xc000, 0xf800)
  }
}

/**
 * One of the engine's pictures, copied out of the memory: a number for each pixel, and the colours that these stand for. Its texture has sides
 * that are powers of two, of which the picture is the upper left corner. Never changed.
 */
internal class SnowblindPicture(
  val width: Int, val height: Int, private val across: Int, private val down: Int, private val numbers: ByteBuffer, private val colours: IntArray,
) : GuestPicture {
  /** The colour of each pixel, row by row. */
  val pixels: IntArray by lazy {
    IntArray(width * height) { colours[numbers.get(RenderWare.swizzled(it % width, it / width, across, down)).toInt() and 0xff] }
  }

  override fun image(name: String) = RwImage(name, width, height, pixels)

  companion object {
    const val TEXTURE = 8 // two numbers for its size, and these pointers to structures of Direct3D
    const val COLOURS = 0x10
    private const val NUMBERS = 0xb // the texture's format

    /** The picture at an address, or null when there is none. */
    fun read(m: GuestMemory, at: Int): SnowblindPicture? {
      val texture = if (at == 0) 0 else m.pointer(at + TEXTURE)
      val palette = if (at == 0) 0 else m.pointer(at + COLOURS)
      if (texture == 0 || palette == 0) return null
      val format = m.i32(texture + 12)
      val across = 1 shl (format ushr 20 and 15)
      val down = 1 shl (format ushr 24 and 15)
      val width = m.u16(at)
      val height = m.u16(at + 2)
      if (format ushr 8 and 0xff != NUMBERS || width !in 1..across || height !in 1..down || across > 2048 || down > 2048) return null
      fun copy(resource: Int, size: Int): ByteBuffer {
        val from = m.i32(resource + 4) or (1 shl 31) // in physical memory
        val data = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until size / 4) data.putInt(i * 4, m.i32(from + i * 4))
        return data
      }
      val colours = copy(palette, 256 * 4)
      return SnowblindPicture(width, height, across, down, copy(texture, across * down), IntArray(256) { colours.getInt(it * 4) })
    }
  }
}

/** The letters of one of the engine's fonts, larger than the game needs them. */
internal class SnowblindLetters private constructor(private val picture: SnowblindPicture, private val glyphs: List<Glyph>) {
  /** Where a character is in the picture, and how far below the line's top it starts. */
  private class Glyph(val code: Int, val left: Int, val right: Int, val top: Int, val bottom: Int, val down: Int) {
    val fits get() = right - left in 1..64 && bottom - top in 1..64 && down >= 0
  }

  /** The characters from the blank on as white shapes in rows of 16, and the buttons that the font has among them, under the names of ARMSX2's. */
  fun pictures(): Map<String, GuestPicture> = mapOf<String, GuestPicture>("letters" to GuestPicture(::sheet)) +
    glyphs.filter { it.fits && it.code - FIRST_BUTTON in BUTTONS.indices }.associate { BUTTONS[it.code - FIRST_BUTTON] to button(it) }

  private fun button(glyph: Glyph) = GuestPicture { name ->
    val width = glyph.right - glyph.left
    RwImage(
      name, width, glyph.bottom - glyph.top,
      IntArray(width * (glyph.bottom - glyph.top)) { picture.pixels[(glyph.top + it / width) * picture.width + glyph.left + it % width] },
    )
  }

  private fun sheet(name: String): RwImage {
    val image = SmoothImage(picture.image(name))
    val width = WIDTH * LARGER
    val height = HEIGHT * LARGER
    val across = COLUMNS * width
    val sheet = IntArray(across * height * (LETTERS / COLUMNS)) { 0xffffff }
    val at = FloatArray(4)
    for (glyph in glyphs) {
      val cell = glyph.code - ' '.code
      if (cell !in 0 until LETTERS || glyph.code - FIRST_BUTTON in BUTTONS.indices || !glyph.fits) continue
      for (y in 0 until height) for (x in 0 until width) {
        image.at(
          (x + .5f) / LARGER - 1.5f + glyph.left, (y + .5f) / LARGER - .5f - glyph.down + glyph.top,
          glyph.left, glyph.top, glyph.right, glyph.bottom, at,
        )
        // They have a black rim, which would take their colour on the page.
        sheet[(cell / COLUMNS * height + y) * across + cell % COLUMNS * width + x] = FlatOutPictures.pixel(1f, 1f, 1f, FlatOutPictures.edge(at[1], LARGER))
      }
    }
    return RwImage(name, across, sheet.size / across, sheet)
  }

  companion object {
    const val LARGER = 2
    private const val WIDTH = 32
    private const val HEIGHT = 36
    private const val COLUMNS = 16
    private const val LETTERS = 224
    private const val FIRST_BUTTON = '{'.code
    private val BUTTONS = listOf("circle", "triangle", "square", "cross", "left", "right", "up", "down", "L1", "white", "R1", "black")

    // In a font. A character has eight numbers: its code, its left and right side, its top and bottom, how far down it starts, and how far it
    // is to the next one, and to which of them that is not so.
    const val GLYPHS = 8
    const val PICTURE = 0x10
    const val GLYPH_SIZE = 16

    fun read(m: GuestMemory, font: Int): SnowblindLetters? {
      val glyphs = if (font == 0) 0 else m.pointer(font + GLYPHS)
      val count = if (font == 0) 0 else m.u16(font)
      if (glyphs == 0 || count !in 1..512) return null
      val picture = SnowblindPicture.read(m, m.pointer(font + PICTURE)) ?: return null
      return SnowblindLetters(
        picture,
        List(count) { i ->
          val at = glyphs + i * GLYPH_SIZE
          Glyph(m.u16(at), m.s16(at + 2), m.s16(at + 4), m.s16(at + 6), m.s16(at + 8), m.s16(at + 10))
        }.filter { it.left >= 0 && it.top >= 0 && it.right <= picture.width && it.bottom <= picture.height },
      )
    }
  }
}
