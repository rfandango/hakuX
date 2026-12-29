// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeed.h and .cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's textures.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the readers of the Need for Speed games have in common. */
internal object Road {
  /** Of the game's clock in a millisecond. */
  const val TICKS = 4

  /** For metres in a second, as the games have them. */
  const val MILES = 2.237f
  const val KILOMETRES = 3.6f

  /** In [Field.Gear], where 0 is reverse. */
  const val NEUTRAL = -1

  /** For [RoadRacer.gap]. */
  const val NO_GAP = Int.MIN_VALUE
  const val BOARD_ROWS = 6

  fun isPlace(east: Float, north: Float) = abs(east) < 100000 && abs(north) < 100000

  /** Adds one to the table, whose name is at an address. */
  fun racer(m: GuestMemory, f: GamePanelFrame, name: Int, own: Int, gap: Int) {
    val at = Field.Points.ordinal + RoadRacer.AT + f[Field.Board]++ * RoadRacer.SIZE
    for (i in 0 until 16) {
      val letter = if (name == 0) 0 else m.u8(name + i)
      if (letter !in 0x20..0x7e) break
      f.values[at + i / 4] = f.values[at + i / 4] or (letter shl i % 4 * 8)
    }
    f.values[at + 4] = gap
    f.values[at + 5] = own
  }

  /** Adds a mark while there is room for it below [most]. What marks the player's goal goes on top. */
  fun mark(f: GamePanelFrame, most: Int, map: MapSquare, east: Float, north: Float, kind: RoadMark, colour: Int, flags: Int = 0): Boolean {
    if (f[Field.Nearby] >= most || !isPlace(east, north)) return false
    val first = Field.Points.ordinal
    val at = first + f[Field.Nearby]++ * 2
    f.values[at] = map.pack(east, north)
    f.values[at + 1] = colour and 0xffffff shl 8 or flags or kind.ordinal
    if (flags and GOAL != 0) for (i in 0..1) f.values[at + i] = f.values[first + i].also { f.values[first + i] = f.values[at + i] }
    return true
  }

  /** Of a mark: where the game leads the player to, and a race that he has won. */
  const val GOAL = 0x40
  const val DONE = 0x20
}

/** The square of the world that a map shows, in metres. */
internal class MapSquare(private val west: Float, private val north: Float, private val size: Float) {
  val sane get() = abs(west) < 100000 && abs(north) < 100000 && size > 100 && size < 100000

  fun has(east: Float, toNorth: Float) = east - west in 0f..size && north - toNorth in 0f..size

  /** Places beyond the map stay at its edge. */
  fun east(east: Float) = part((east - west) / size)
  fun north(toNorth: Float) = -part((north - toNorth) / size)
  fun pack(east: Float, toNorth: Float) = east(east) shl 16 or (north(toNorth) and 0xffff)

  private fun part(part: Float) = ((part.coerceIn(0f, 1f) - .5f) * RoadSign.MAP).roundToInt()
}

/**
 * Where the course of a race is on the map, for [RoadCourse]. The map of a race has it in white, and nothing else that is as bright.
 * As the numbers of a picture ([Pictures.numbers]): a row for the finish, which stands for a course that is whole, and one for a road,
 * here from one corner of the course to the other. Without a course there is no second row.
 */
internal class RoadCoursePicture(private val map: GuestPicture) : GuestPicture {
  override fun image(name: String): RwImage {
    val image = map.image(name)
    val white = image.pixels.indices.filter { i -> image.pixels[i].let { min(min(it and 255, it shr 8 and 255), it shr 16 and 255) } >= WHITE }
    fun part(pixel: Int) = (pixel.toFloat() / image.width - .5f) * RoadSign.MAP
    val across = white.map { it % image.width }
    val down = white.map { it / image.width }
    val finish = floatArrayOf(0f, 0f, 0f, 1f)
    val road = if (white.isEmpty()) floatArrayOf()
      else floatArrayOf(part(across.min()), -part(down.max() + 1), part(across.max() + 1), -part(down.min()))
    return RoadNumbers(finish + road).image(name)
  }

  private companion object {
    const val WHITE = 240
  }
}

/** A picture that stands for numbers ([Pictures.numbers]), with four of them in a row. */
internal class RoadNumbers(val numbers: FloatArray) : GuestPicture {
  override fun image(name: String) = RwImage(
    name, 8, numbers.size / 4,
    IntArray(numbers.size * 2) { i -> numbers[i / 2].toRawBits().let { (255 shl 24) or if (i % 2 == 0) it ushr 16 else it and 0xffff } },
  )
}

/**
 * One of a game's own fonts, for a picture of cells with one of the [characters] in each. A cell is [width] by [height] pixels of the
 * font, from its line [top] on, and the picture is [larger] times as large, for the font is too small for a whole screen.
 */
internal class GuestFont(
  val name: String, private val characters: String, private val columns: Int, private val width: Int, private val height: Int,
  private val top: Int, private val larger: Int,
) {
  /** Of each letter its size, its place in the font's texture, and how far it is from the cell's corner. */
  private class Letter(val width: Int, val height: Int, val left: Int, val top: Int, val move: Int, val lower: Int)

  /** Copies a font out of the memory: its table and its texture as Direct3D has it. Null while either isn't there. */
  fun read(m: GuestMemory, table: Int, direct3d: Int): GuestPicture? {
    if (m.i32(table) != TABLE && m.i32(table) != LATE_TABLE) return null
    val texture = GuestTexture.read(m, direct3d) ?: return null
    val places = HashMap<Int, Int>()
    for (i in 0 until m.u16(table + 10).coerceAtMost(500)) places.getOrPut(m.u16(table + LETTERS + i * 16)) { table + LETTERS + i * 16 }
    val letters = characters.map { character ->
      places[character.code]?.let {
        Letter(m.u8(it + 2), m.u8(it + 3), m.u16(it + 4), m.u16(it + 6), max(m.u8(it + 9).toByte().toInt(), 0), m.u8(it + 10).toByte() - top)
      }
    }
    return GuestPicture { name -> draw(name, texture.image(name), letters) }
  }

  private fun draw(name: String, texture: RwImage, letters: List<Letter?>): RwImage {
    // How much of each pixel is letter. An outline is black.
    val ink = FloatArray(texture.pixels.size) { i -> (texture.pixels[i] ushr 24) * (texture.pixels[i] shr 8 and 0xff) / (255f * 255f) }
    val across = columns * width * larger
    val down = (characters.length + columns - 1) / columns * height * larger
    val sheet = IntArray(across * down) { 0xffffff }
    for ((i, letter) in letters.withIndex()) {
      if (letter == null || letter.left + letter.width > texture.width || letter.top + letter.height > texture.height) continue
      enlarge(
        ink, letter.top * texture.width + letter.left, texture.width, letter.width, letter.height, larger, letter.move, letter.lower,
        sheet, i / columns * height * larger * across + i % columns * width * larger, across, width * larger, height * larger,
      )
    }
    return RwImage(name, across, down, sheet)
  }

  companion object {
    private const val TABLE = 0x58544e46
    private const val LATE_TABLE = 0x46746e46
    private const val LETTERS = 0x80

    /** How much the four pixels around a place count at this part of the way from the second to the third: a smooth curve. */
    private fun weights(t: Float, into: FloatArray) {
      into[0] = (1 - t) * (1 - t) * (1 - t) / 6
      into[1] = (3 * t * t * t - 6 * t * t + 4) / 6
      into[2] = (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6
      into[3] = t * t * t / 6
    }

    /**
     * Adds a shape to one that is [k] times as large, which begins this far to the left of it and above it, in pixels of the
     * smaller one. The shape's edge is where the curves between the pixels are half covered, which keeps it sharp in the larger size.
     */
    fun enlarge(
      ink: FloatArray, from: Int, stride: Int, w: Int, h: Int, k: Int, move: Int, lower: Int,
      to: IntArray, at: Int, across: Int, wide: Int, high: Int,
    ) {
      val byX = FloatArray(4)
      val byY = FloatArray(4)
      for (y in 0 until high) {
        val downAt = (y + .5f) / k - .5f - lower
        val y0 = floor(downAt).toInt()
        if (y0 < -2 || y0 > h) continue
        weights(downAt - y0, byY)
        for (x in 0 until wide) {
          val acrossAt = (x + .5f) / k - .5f - move
          val x0 = floor(acrossAt).toInt()
          if (x0 < -2 || x0 > w) continue
          weights(acrossAt - x0, byX)
          var covered = 0f
          for (j in 0..3) {
            val row = y0 - 1 + j
            if (row !in 0 until h) continue
            for (l in 0..3) {
              val column = x0 - 1 + l
              if (column in 0 until w) covered += byY[j] * byX[l] * ink[from + row * stride + column]
            }
          }
          val edge = if (k == 1) covered else ((covered - .42f) * k * 1.4f + .5f).coerceIn(0f, 1f)
          to[at + y * across + x] = to[at + y * across + x] or ((edge * 255).roundToInt() shl 24)
        }
      }
    }
  }
}
