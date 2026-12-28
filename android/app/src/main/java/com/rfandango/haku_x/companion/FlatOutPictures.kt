// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/FlatOut2.cpp and Enlarge.h, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's textures.

package com.rfandango.haku_x.companion

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The pictures of FlatOut 2, which the game loads by the names of their files and keeps a list of. */
internal object FlatOutPictures {
  const val LIST = 0x329a94 // of the pointer to a ring: before and after each of its members, and the picture
  const val DIRECT3D = 0x50
  const val FONTS = 0x35b0f4 // of the pointer to the fonts: their names, and them
  private const val FACES = "overlay/ai_damage_meter.tga"
  private const val NUMBERS = "HUDNumbers"

  // In a font.
  private const val LETTERS = 8
  private const val COUNT = 0x38
  private const val TABLE = 0x40
  private const val LETTER_SIZE = 24

  private const val CAPITALS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ:/!-+'?\u00b0"
  private const val COLUMNS = 11
  private const val WIDTH = 40
  private const val HEIGHT = 51

  /** Where a letter is in the font's picture, in parts of it. */
  private class Letter(val left: Float, val top: Float, val right: Float, val bottom: Float)

  /** The letters in the game's colours, the same in white without their dark edge, and the faces. Null while the game has not loaded them. */
  fun read(m: GuestMemory): Map<String, GuestPicture>? {
    val font = font(m)
    val picture = if (font == 0) 0 else m.pointer(m.pointer(font))
    val faces = picture(m, FACES)
    val letters = if (font == 0) 0 else m.pointer(font + LETTERS)
    val table = if (font == 0) 0 else m.pointer(font + TABLE)
    if (picture == 0 || faces == 0 || letters == 0 || table == 0) return null
    val texture = GuestTexture.read(m, m.pointer(picture + DIRECT3D)) ?: return null
    val places = CAPITALS.map { character ->
      val index = m.u16(table + character.code * 2)
      if (index >= m.i32(font + COUNT)) null
      else (letters + index * LETTER_SIZE).let { Letter(m.f32(it), m.f32(it + 4), m.f32(it + 8), m.f32(it + 12)) }
    }
    return mapOf(
      "gold" to GuestPicture { name -> sheet(name, texture.image(name), places, 3, coloured = true) },
      "capitals" to GuestPicture { name -> sheet(name, texture.image(name), places, 2, coloured = false) },
      "faces" to (GuestTexture.read(m, m.pointer(faces + DIRECT3D)) ?: return null),
    )
  }

  /** The font of the display's numbers, which has the captions too. */
  private fun font(m: GuestMemory): Int {
    val list = m.pointer(FONTS)
    if (list == 0) return 0
    for (i in 0 until 20) if (m.text(m.pointer(list + i * 16), NUMBERS)) return m.pointer(list + i * 16 + 8)
    return 0
  }

  /** The game's description of a picture, by the end of its file's name, or 0. */
  private fun picture(m: GuestMemory, name: String): Int {
    val ring = m.pointer(LIST)
    var at = if (ring == 0) 0 else m.pointer(ring + 4)
    for (i in 0 until 2000) {
      if (at == 0 || at == ring) break
      val picture = m.pointer(at + 8)
      if (picture != 0 && m.text(m.i32(picture + FlatOutReader.FILE_NAME), 100).endsWith(name)) return picture
      at = m.pointer(at + 4)
    }
    return 0
  }

  private fun sheet(name: String, from: RwImage, letters: List<Letter?>, larger: Int, coloured: Boolean): RwImage {
    val image = SmoothImage(from)
    val across = COLUMNS * WIDTH * larger
    val sheet = IntArray(across * ((letters.size + COLUMNS - 1) / COLUMNS * HEIGHT * larger)) { 0xffffff }
    val at = FloatArray(4)
    for ((i, letter) in letters.withIndex()) {
      if (letter == null) continue
      fun pixel(part: Float, size: Int) = if (part >= 0 && part <= 1) (part * size).roundToInt() else 0
      val left = pixel(letter.left, from.width)
      val top = pixel(letter.top, from.height)
      val right = pixel(letter.right, from.width)
      val bottom = pixel(letter.bottom, from.height)
      for (y in 0 until HEIGHT * larger) for (x in 0 until WIDTH * larger) {
        image.at((x + .5f) / larger - 1.5f + left, (y + .5f) / larger - .5f + top, left, top, right, bottom, at)
        val to = (i / COLUMNS * HEIGHT * larger + y) * across + i % COLUMNS * WIDTH * larger + x
        if (!coloured) sheet[to] = pixel(1f, 1f, 1f, edge(at[1], larger))
        else if (at[3] > .01f) sheet[to] = pixel(at[0] / at[3], at[1] / at[3], at[2] / at[3], edge(at[3], larger))
      }
    }
    return RwImage(name, across, sheet.size / across, sheet)
  }

  /** The map as large as a screen needs it, without the empty rest of its picture, and as "frame" which part that is, in parts of the whole. */
  fun course(map: GuestPicture): Map<String, GuestPicture> = mapOf(
    "course" to GuestPicture { name -> map.image(name).let { enlarged(it, it.road()) } },
    "frame" to GuestPicture { name ->
      map.image(name).let { image ->
        val road = image.road()
        val parts = floatArrayOf(
          road[0].toFloat() / image.width, road[1].toFloat() / image.height, road[2].toFloat() / image.width, road[3].toFloat() / image.height,
        )
        RoadNumbers(parts).image(name)
      }
    },
  )

  /** Where a map has its road: from the left, the top, to the right and the bottom. The shadow around it is less solid. */
  fun RwImage.road(): IntArray {
    val solid = pixels.indices.filter { pixels[it] ushr 24 >= ROAD }
    if (solid.isEmpty()) return intArrayOf(0, 0, width, height)
    return intArrayOf(
      max(solid.minOf { it % width } - MARGIN, 0), max(solid.first() / width - MARGIN, 0),
      min(solid.maxOf { it % width } + 1 + MARGIN, width), min(solid.last() / width + 1 + MARGIN, height),
    )
  }

  private fun enlarged(from: RwImage, part: IntArray): RwImage {
    val image = SmoothImage(from)
    val wide = part[2] - part[0]
    val high = part[3] - part[1]
    val larger = (LONGEST / max(wide, high)).coerceIn(1, 10)
    val at = FloatArray(4)
    val across = wide * larger
    val pixels = IntArray(across * high * larger) { i ->
      image.at((i % across + .5f) / larger - .5f + part[0], (i / across + .5f) / larger - .5f + part[1], 0, 0, from.width, from.height, at)
      // All of it lets the screen shine through, as much as the road does.
      val light = edge(at[1] / SOLID, larger)
      pixel(light, light, light, edge(at[3] / SOLID, larger))
    }
    return RwImage(from.name, across, high * larger, pixels)
  }

  /** The edge of something that is enlarged so many times, sharp again. */
  private fun edge(covers: Float, larger: Int) = ((covers - .42f) * larger * 1.4f + .5f).coerceIn(0f, 1f)

  private fun pixel(red: Float, green: Float, blue: Float, covers: Float): Int {
    fun part(value: Float) = (value.coerceIn(0f, 1f) * 255).roundToInt()
    return part(covers) shl 24 or (part(red) shl 16) or (part(green) shl 8) or part(blue)
  }

  private const val ROAD = 77
  private const val SOLID = .4f
  private const val MARGIN = 2
  private const val LONGEST = 1100
}

/** A picture as four numbers from 0 to 1 for each pixel: red, green and blue as far as they cover, and how much that is. */
internal class SmoothImage(image: RwImage) {
  private val width = image.width
  private val parts = FloatArray(image.pixels.size * 4).also { parts ->
    for ((i, pixel) in image.pixels.withIndex()) {
      val covers = (pixel ushr 24) / 255f
      for (c in 0..2) parts[i * 4 + c] = (pixel shr (16 - 8 * c) and 0xff) / 255f * covers
      parts[i * 4 + 3] = covers
    }
  }
  private val byX = FloatArray(4)
  private val byY = FloatArray(4)

  private fun weights(t: Float, into: FloatArray) {
    into[0] = (1 - t) * (1 - t) * (1 - t) / 6
    into[1] = (3 * t * t * t - 6 * t * t + 4) / 6
    into[2] = (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6
    into[3] = t * t * t / 6
  }

  /** Between the pixels it goes along smooth curves. Beyond the part from [left], [top] to [right], [bottom] is nothing. */
  fun at(x: Float, y: Float, left: Int, top: Int, right: Int, bottom: Int, sum: FloatArray) {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    weights(x - x0, byX)
    weights(y - y0, byY)
    sum.fill(0f)
    for (j in 0..3) {
      val row = y0 - 1 + j
      if (row !in top until bottom) continue
      for (i in 0..3) {
        val column = x0 - 1 + i
        if (column !in left until right) continue
        val from = (row * width + column) * 4
        for (c in 0..3) sum[c] += byX[i] * byY[j] * parts[from + c]
      }
    }
  }
}
