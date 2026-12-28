// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// Where the pictures are is ARMSX2's (pcsx2/GamePanels/UltimateAlliance.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and
// what a picture is kept in are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.roundToInt

/** The pictures of Marvel: Ultimate Alliance's display, out of its memory. The game stores all with the lowest row first. */
internal object AlliancePictures {
  /** One of the game's fonts, and the cells of the panel's picture of it in the font's pixels: [above] of each is over the line. */
  class Font(val name: String, val at: Int, val characters: String, val width: Int, val height: Int, val above: Int)

  // The larger letters are only capitals.
  val FONTS = listOf(
    Font("letters", 0x724554, String(CharArray(95) { ' ' + it }), 20, 20, 14),
    Font("capitals", 0x72616c, "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789,-./:", 32, 48, 38),
  )

  /** How many times as large as in the game the letters are, and how many are in a row. */
  const val LARGER = 3
  const val COLUMNS = 16

  /** The picture of the game's that is at an address. */
  fun picture(m: GuestMemory, at: Int): GuestPicture? {
    if (at == 0 || m.i32(at) != PICTURE) return null
    // It is in a list that the drawing keeps, by the number that it got there.
    val textures = m.pointer(m.pointer(at + 0xc) + 0x330)
    val list = if (textures == 0) 0 else m.pointer(textures + 0x10)
    val texture = if (list == 0) 0 else m.pointer(list + m.u16(at + 0x24) * 0x6c + 0x40)
    return if (texture == 0) null else GuestTexture.read(m, texture)?.flipped()
  }

  fun sheet(m: GuestMemory, pointer: Int): GuestPicture? {
    val sheet = m.pointer(pointer)
    return if (sheet == 0 || m.i32(sheet) != SHEET) null else picture(m, m.pointer(sheet + 4))
  }

  /** The picture of a hero's face in the game's display, or 0: it is on one of the parts that its model there is made of. */
  fun face(m: GuestMemory, place: Int): Int {
    val face = m.pointer(DISPLAY + FACES + place * FACE_SIZE)
    if (face == 0 || m.i32(face) != MODEL) return 0
    val parts = m.pointer(m.pointer(m.pointer(face + 0x10) + 4) + 0x20)
    val list = if (parts == 0) 0 else m.pointer(parts + 0x10)
    for (i in 0 until if (list == 0) 0 else m.i32(parts + 8).coerceIn(0, 16)) {
      val part = m.pointer(list + i * 4)
      if (part != 0 && m.i32(part) == SURFACE) return m.pointer(part + 0xc)
    }
    return 0
  }

  /** A hero's own set of icons, which is one of the pictures of its own fight style, or 0. */
  fun icons(m: GuestMemory, actor: Int): Int {
    val styles = m.pointer(actor + 0x354)
    val own = if (styles == 0) 0 else m.pointer(styles + 0x10)
    val sheet = if (own == 0 || m.i32(own) != STYLE) 0 else m.pointer(own + 0x60)
    return if (sheet == 0 || m.i32(sheet) != SHEET) 0 else m.pointer(sheet + 4)
  }

  /** The banner below a hero's icons. */
  fun banner(m: GuestMemory, icons: Int) = picture(m, icons)?.let { sheet ->
    GuestPicture { name -> sheet.image(name).let { part(name, it, 0, ICON_ROWS * ICON, it.width, ICON) } }
  }

  /** One of the icons, twice as large. */
  fun icon(m: GuestMemory, icons: Int, number: Int): GuestPicture? {
    val sheet = if (number in 0 until ICON_ROWS * ICONS_IN_ROW) picture(m, icons) else null
    return if (sheet == null) null else GuestPicture { name ->
      Smooth.larger(name, part(name, sheet.image(name), number % ICONS_IN_ROW * ICON, number / ICONS_IN_ROW * ICON, ICON, ICON), 2)
    }
  }

  /** A part of a picture. What is outside stays clear. */
  private fun part(name: String, from: RwImage, left: Int, top: Int, width: Int, height: Int) =
    RwImage(name, width, height, IntArray(width * height) {
      val x = left + it % width
      val y = top + it / width
      if (x in 0 until from.width && y in 0 until from.height) from.pixels[y * from.width + x] else 0
    })

  /** Where a letter is on the font's picture, and how far its top is above the line that the letters stand on. */
  private class Letter(val width: Int, val height: Int, val rise: Int, val left: Float, val top: Float)

  /** A font's letters side by side, each in a cell of the same size. */
  fun letters(m: GuestMemory, font: Font): GuestPicture? {
    val picture = sheet(m, font.at + 0x1c14) ?: return null
    val letters = font.characters.map {
      val at = font.at + 0x14 + it.code * 0x1c
      Letter(m.s16(at), m.s16(at + 2), m.i32(at + 8), m.f32(at + 0xc), m.f32(at + 0x10))
    }
    return GuestPicture { name ->
      val from = picture.image(name)
      val wide = font.width * LARGER
      val high = font.height * LARGER
      val across = COLUMNS * wide
      val sheet = IntArray(across * ((letters.size + COLUMNS - 1) / COLUMNS * high))
      for ((i, letter) in letters.withIndex()) {
        if (letter.width !in 1..font.width || letter.height !in 1..font.height || !(letter.left in 0f..1f && letter.top in 0f..1f)) continue
        val left = (letter.left * from.width).roundToInt()
        val top = (letter.top * from.height).roundToInt()
        val lower = (font.above - letter.rise).coerceIn(0, font.height - letter.height)
        val shape = Smooth.larger(name, part(name, from, left, top, letter.width, letter.height), LARGER)
        for (at in shape.pixels.indices) {
          // Whatever is there counts for the letter's width, so nothing of the smooth edge is left that cannot be seen.
          if (shape.pixels[at] ushr 24 < 8) continue
          val x = i % COLUMNS * wide + at % shape.width
          val y = i / COLUMNS * high + lower * LARGER + at / shape.width
          sheet[y * across + x] = shape.pixels[at]
        }
      }
      RwImage(name, across, sheet.size / across, sheet)
    }
  }

  const val DISPLAY = 0x728240
  private const val FACES = 0x1a70
  private const val FACE_SIZE = 0x44c

  // The functions of what the game keeps its pictures in.
  const val PICTURE = 0x541070
  const val SHEET = 0x519d8c
  const val MODEL = 0x519534
  const val SURFACE = 0x541188 // what puts a picture on a model
  const val STYLE = 0x50e13c

  private const val ICON = 32
  private const val ICONS_IN_ROW = 4
  private const val ICON_ROWS = 3
}
