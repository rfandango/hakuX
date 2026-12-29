// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/TrueCrime.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the files of the Xbox version.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The pictures of True Crime: New York City: those of its display, the marks and the map of its pause menu, and the weapons. */
internal object TrueCrimePictures {
  // Where the pictures are in their files.
  private val DISPLAY = mapOf(
    "person" to 0x3ca40, "health" to 0x40c60, "arc" to 0x46560, "stamina" to 0x47fe0, "badge" to 0x4a720, "progress" to 0x4c8c0,
    "rank1" to 0x4db20, "rank2" to 0x4eb80, "rank3" to 0x4fc00, "rank4" to 0x50c80, "rank5" to 0x51d00, "ring" to 0x53020,
    "complaint" to 0x57a60, "car" to 0x2e540, "bike" to 0x32580, "cardamage" to 0x36880, "bikedamage" to 0x398e0,
    "magazine" to 0x122a0, "rounds" to 0x14440,
  )

  /** The marks have the numbers that the game gives them. */
  private val MARKS = mapOf(
    0 to 0xd20, 1 to 0x1580, 2 to 0x1e00, 3 to 0x2e80, 6 to 0x5800, 7 to 0x6080, 8 to 0x6900, 10 to 0x8a00, 11 to 0x9280, 12 to 0xa300,
    13 to 0xb380, 14 to 0xc400, 16 to 0xe500, 17 to 0xf580, 18 to 0xfe00, 19 to 0x10e80, 20 to 0x11f00, 21 to 0x12f80, 22 to 0x432c0,
    26 to 0x15900, 27 to 0x16980,
  )

  /** From the south to the north. */
  private val PRECINCTS = listOf(
    0x27720, 0x28860, 0x291e0, 0x29b60, 0x2a4e0, 0x2b660, 0x2c7e0, 0x2d160, 0x2e2e0, 0x2f460, 0x30de0, 0x31760, 0x328e0, 0x33a60, 0x34be0,
    0x35560, 0x35ee0, 0x37060, 0x379e0, 0x38b60,
  )

  /** The map is in three parts, the first one in the north. */
  private val CITY = listOf(0x80, 0x20100, 0x40180)

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    fun file(name: String) = disc.file("data/Shell/$name.tag")?.let { disc.read(it.start, it.size.toInt()) }?.let(::words)
    val all = ArrayList<RwImage>()
    file("menuscript")?.let { file -> DISPLAY.mapNotNullTo(all) { (name, at) -> picture(file, at, name) } }
    file("CompStatMenu")?.let { file ->
      MARKS.mapNotNullTo(all) { (number, at) -> picture(file, at, "mark$number") }
      PRECINCTS.withIndex().mapNotNullTo(all) { (i, at) -> picture(file, at, "precinct$i") }
    }
    file("CompressedIcons")?.let { arms(it)?.let(all::add) }
    file("CompStatMap")?.let { city(it)?.let(all::add) }
    return all.associate { it.name to it.bitmap() }
  }

  fun words(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  // The game's own form of a picture: its format, its size, how far after that the pixels are, and how many bytes they take.
  private const val PLAIN = 0x12
  private const val HEAD = 0x1c

  /** One picture, or null when there is none at this place. */
  fun picture(file: ByteBuffer, at: Int, name: String): RwImage? {
    if (at !in 0..file.capacity() - HEAD) return null
    val kind = file.getInt(at)
    val width = file.getShort(at + 4).toInt()
    val height = file.getShort(at + 6).toInt()
    val pixels = at + file.getInt(at + 12)
    val size = file.getInt(at + 24)
    if (width !in 1..512 || height !in 1..512 || size <= 0 || pixels < at || pixels > file.capacity() - size) return null
    if (kind != PLAIN) {
      if (kind != 0xc && kind != 0xf || width % 4 != 0 || height % 4 != 0 || size < width * height / if (kind == 0xc) 2 else 1) return null
      return RwImage(name, width, height, RenderWare.dxt(file, pixels, width, height, kind))
    }
    // Each row can have more than what is in the picture.
    val row = size / height
    if (row < width * 4) return null
    return RwImage(name, width, height, IntArray(width * height) { file.getInt(pixels + it / width * row + it % width * 4) })
  }

  private fun city(file: ByteBuffer): RwImage? {
    val wide = TrueCrimeGauges.CITY_WIDTH
    val city = IntArray(wide * TrueCrimeGauges.CITY_HEIGHT)
    for ((i, at) in CITY.withIndex()) {
      val part = picture(file, at, "") ?: return null
      for (y in 0 until minOf(part.height, TrueCrimeGauges.CITY_HEIGHT - i * part.height)) {
        part.pixels.copyInto(city, (i * part.height + y) * wide, y * part.width, y * part.width + wide)
      }
    }
    return RwImage("city", wide, TrueCrimeGauges.CITY_HEIGHT, city)
  }

  // The lists of the ways to fight and of the weapons: each entry's place from the start of its list, first the pictures and then
  // which of them each number has.
  private class Arms(val pictures: Int, val numbers: Int, val count: Int, val first: Int)

  private val ARMS = listOf(Arms(0x2b00, 0x2bc8, TrueCrimeGauges.WAYS, 0), Arms(0x33b80, 0x34558, TrueCrimeReader.PICTURES, TrueCrimeGauges.WAYS))

  // Of an entry in the first list what is its picture, and from there how far that is. Of one in the second the number and the picture's.
  private const val PICTURE = 0x24
  private const val PLACE = 0x30
  private const val NUMBER = 0x10
  private const val WHICH = 0x20

  /** All of them as cells of one size, in the order of the numbers that the game has for them. */
  fun arms(file: ByteBuffer): RwImage? {
    val wide = TrueCrimeGauges.ARM_WIDTH
    val high = TrueCrimeGauges.ARM_HEIGHT
    val columns = TrueCrimeGauges.ARM_COLUMNS
    val rows = (TrueCrimeGauges.WAYS + TrueCrimeReader.PICTURES + columns - 1) / columns
    val cells = IntArray(wide * columns * high * rows)
    for (list in ARMS) for (i in 0 until list.count) {
      val entry = list.numbers + file.getInt(list.numbers + i * 4)
      val number = file.getInt(entry + NUMBER)
      val which = file.getInt(entry + WHICH)
      if (number !in 0 until list.count || which !in 0 until list.count) return null
      val from = list.pictures + file.getInt(list.pictures + which * 4)
      val picture = picture(file, from + PICTURE + file.getInt(from + PLACE), "") ?: return null
      if (picture.width > wide || picture.height > high) return null
      val cell = list.first + number
      val left = cell % columns * wide + (wide - picture.width) / 2
      for (y in 0 until picture.height) {
        val to = (cell / columns * high + y) * wide * columns + left
        picture.pixels.copyInto(cells, to, y * picture.width, (y + 1) * picture.width)
      }
    }
    return RwImage("arms", wide * columns, high * rows, cells)
  }
}
