// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// Which pictures there are is ARMSX2's (pcsx2/GamePanels/SonsOfLiberty.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer

/**
 * Metal Gear Solid 2's weapons and items, the noise of its radar and its lettering. The game has them in its memory all the time,
 * on three textures, and finds them by numbers made from their names.
 */
internal object SonsOfLibertyPictures {
  class Cell(val x: Int, val y: Int, val width: Int, val height: Int)

  /** A texture as the game has it, compressed, and where the pictures are on it. Never changed. */
  class Sheet(val width: Int, val height: Int, val data: ByteBuffer, val cells: Map<Int, Cell>) {
    fun image() = RwImage("", width, height, RenderWare.dxt(data, 0, width, height, 0xf))
  }

  class Sheets(val gear: Sheet, val radar: Sheet, val type: Sheet)

  /** The weapons, and from [SonsOfLibertyReader.FIRST_ITEM] on the items. 0 leaves a cell free. */
  private val GEAR = intArrayOf(
    0, 0x0d5c59, 0x045e2e, 0x015e24, 0xfb5e19, 0x765e20, 0xfd94fc, 0xc297a8, 0xcd8f9f, 0x665de4, 0x60c1dc,
    0x4297aa, 0x445de9, 0x565df8, 0x275de5, 0x075ddd, 0xbb5e0b, 0xd95df5, 0x3ece56, 0x469624, 0x445de9, 0x965e35,
    0x069765, 0xcd4756, 0xf5c5d6, 0x565df8, 0xa691ef, // SOCOM, AKS-74U and USP with a suppressor, and the blade's two edges
    0, 0x6ca7fe, 0xa0bf95, 0x1d946c, 0xc497aa, 0x1d946c, 0xe59194, 0xc15ddf, 0xc15e23, 0x585e0d, 0x258f25,
    0x268f25, 0x805e10, 0x805e28, 0xa0bf95, 0xa1a46e, 0x7bbf37, 0x00c495, 0xf85ddb, 0xaa5e24, 0x205dfa, 0xa1a46e,
    0x7cbf37, 0x7dbf37, 0x80bf37, 0xa75ddd, 0x7ebf37, 0x7fbf37, 0, 0xf35dc2, 0x83bdbe, 0xa1a46e, 0x585de1,
    0x7b5de9, 0x785e0d, 0x938dc3, 0x46997c, 0x45997c, 0x45997c, 0x45997c, 0x45997c,
    0xe69194, // the uniform with something in it
  )
  private val NOISE = intArrayOf(0xce0182, 0xce0183, 0xce0184)
  private const val TYPE = 0x689115
  private const val TYPE_WIDTH = 12
  private const val TYPE_HEIGHT = 16

  fun make(sheets: Sheets): Map<String, RwImage> = mapOf(
    "gear" to cells(sheets.gear, GEAR, SonsOfLibertyGauges.GEAR_COLUMNS, SonsOfLibertyGauges.GEAR_WIDTH, SonsOfLibertyGauges.GEAR_HEIGHT),
    "noise" to cells(sheets.radar, NOISE, SonsOfLibertyGauges.NOISES, SonsOfLibertyGauges.NOISE_WIDTH, SonsOfLibertyGauges.NOISE_HEIGHT),
    "letters" to letters(sheets.type),
  )

  /** Pictures side by side, each in the middle of its cell. */
  private fun cells(sheet: Sheet, pictures: IntArray, columns: Int, width: Int, height: Int): RwImage {
    val from = sheet.image()
    val wide = columns * width
    val rows = (pictures.size + columns - 1) / columns
    val all = IntArray(wide * rows * height)
    for ((i, number) in pictures.withIndex()) {
      val cell = sheet.cells[number] ?: continue
      if (cell.width > width || cell.height > height) continue
      val to = (i / columns * height + (height - cell.height) / 2) * wide + i % columns * width + (width - cell.width) / 2
      for (y in 0 until cell.height) {
        val at = (cell.y + y) * from.width + cell.x
        from.pixels.copyInto(all, to + y * wide, at, at + cell.width)
      }
    }
    return RwImage("", wide, rows * height, all)
  }

  /** The lettering is drawn many times as large as it is, so its shapes get edges of their own, each one by itself. */
  private fun letters(sheet: Sheet): RwImage {
    val font = SonsOfLibertyGauges.LETTERS
    val from = sheet.image()
    val place = sheet.cells[TYPE]
    val wide = font.columns * font.width
    val rows = (font.characters.length + font.columns - 1) / font.columns
    val all = IntArray(wide * rows * font.height)
    if (place == null || place.width < font.columns * TYPE_WIDTH || place.height < rows * TYPE_HEIGHT) return RwImage("", wide, rows * font.height, all)
    for (i in font.characters.indices) {
      val left = place.x + i % font.columns * TYPE_WIDTH
      val top = place.y + i / font.columns * TYPE_HEIGHT
      val letter = RwImage("", TYPE_WIDTH, TYPE_HEIGHT, IntArray(TYPE_WIDTH * TYPE_HEIGHT) {
        from.pixels[(top + it / TYPE_WIDTH) * from.width + left + it % TYPE_WIDTH] or 0xffffff
      })
      val large = Enlarge.by(SonsOfLibertyGauges.ENLARGED, letter)
      val to = i / font.columns * font.height * wide + i % font.columns * font.width
      for (y in 0 until large.height) large.pixels.copyInto(all, to + y * wide, y * large.width, (y + 1) * large.width)
    }
    return RwImage("", wide, rows * font.height, all)
  }
}
