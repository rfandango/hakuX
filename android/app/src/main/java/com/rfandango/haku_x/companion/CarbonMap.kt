// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeedCarbon.cpp and NeedForSpeedLater.h, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's
// disc and textures.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** The map of Need for Speed: Carbon: one large picture of all roads, with the city, and each canyon in an empty part of it. */
internal object CarbonMap {
  private const val WHOLE = 4096

  // In metres.
  private const val WORLD = 16000f
  private const val WEST = -7300f
  private const val NORTH = 14000f

  /** A square of that picture, in its pixels. */
  class Region(val left: Int, val top: Int, val size: Int) {
    val square = MapSquare(left * WORLD / WHOLE + WEST, NORTH - top * WORLD / WHOLE, size * WORLD / WHOLE)
  }

  val REGIONS = listOf(
    Region(1896, 2520, 1614), Region(1548, 132, 728), Region(3426, 204, 600), Region(92, 220, 392), Region(772, 156, 544),
    Region(2496, 304, 600), Region(760, 972, 544), Region(3360, 1020, 728), Region(2700, 1100, 608), Region(1404, 1432, 308),
    Region(-20, 1832, 460), Region(864, 1832, 460), Region(1124, 2888, 388),
  )

  /** The number of the region that a place is in, from 1, or 0. */
  fun regionOf(east: Float, north: Float) = REGIONS.indexOfFirst { it.square.has(east, north) } + 1

  private const val ROADS = "TRACKS\\L5RA\\MINI_MAP_CASINOTOWN_LOCKED.BIN"
  private const val DISTRICTS = "TRACKS\\L5RA\\TRACKMAPS.BIN"

  fun load(disc: XboxDisc, region: Int): Map<String, Bitmap> {
    val roads = file(disc, ROADS) ?: return emptyMap()
    val districts = if (region == 1) file(disc, DISTRICTS) else null
    return draw(region, roads, districts)?.let { mapOf("city" to it.bitmap()) }.orEmpty()
  }

  /** One of the files that the game has together in a few large ones, by its name. */
  private fun file(disc: XboxDisc, name: String): ByteArray? {
    val list = disc.file("NFS/ZDIR.BIN") ?: return null
    val entries = disc.read(list.start, list.size.toInt()) ?: return null
    val number = numberOf(name)
    val at = (0..entries.size - 24 step 24).firstOrNull { RoadPacking.word(entries, it) == number } ?: return null
    val volume = disc.file("NFS/ZZDATA${RoadPacking.word(entries, at + 4)}.BIN") ?: return null
    return disc.read(volume.start + RoadPacking.word(entries, at + 8) * 2048L, RoadPacking.word(entries, at + 16))
  }

  /** The number that the game makes of a name. */
  fun numberOf(name: String, before: Int = -1) = name.fold(before) { number, letter -> number * 33 + letter.code }

  /** The roads of a region, and in the city its districts behind them. */
  internal fun draw(region: Int, roads: ByteArray, districts: ByteArray?): RwImage? {
    val r = REGIONS.getOrNull(region - 1) ?: return null
    val covered = Shape(r.size)
    val pack = TexturePack(roads)
    for (i in 0 until ACROSS * ACROSS) {
      val x = i % ACROSS * PIECE - r.left
      val y = i / ACROSS * PIECE - r.top
      if (x >= r.size || y >= r.size || x + PIECE <= 0 || y + PIECE <= 0) continue
      val piece = pack.texture(numberOf("$i", numberOf("MINI_MAP_CASINOTOWN_LOCKED_CHOP")), PIECE) ?: return null
      for (down in max(0, -y) until min(PIECE, r.size - y)) for (right in max(0, -x) until min(PIECE, r.size - x)) {
        covered.at[(y + down) * r.size + x + right] = (piece[down * PIECE + right] shr 8 and 0xff) / 255f
      }
    }
    // The districts' borders lie in a smaller picture, at this place in the large one.
    val border = districts?.let { TexturePack(it).texture(numberOf("TRACK_MAP_UNLOCK_1_REGIONS"), BORDERS) }
      ?.let { pixels -> Shape(BORDERS, FloatArray(pixels.size) { (pixels[it] ushr 24) / 255f }) }
    val inside = border?.let(::inside)

    val scale = r.size.toFloat() / WIDTH
    val city = IntArray(WIDTH * WIDTH)
    val colour = FloatArray(3)
    fun mix(with: IntArray, part: Float) {
      for (c in 0..2) colour[c] += (with[c] - colour[c]) * part.coerceIn(0f, 1f)
    }
    for (y in 0 until WIDTH) for (x in 0 until WIDTH) {
      val fromX = (x + .5f) * scale - .5f
      val fromY = (y + .5f) * scale - .5f
      for (c in 0..2) colour[c] = GROUND[c].toFloat()
      if (border != null && inside != null) {
        val atX = (r.left + fromX + .5f - BORDERS_LEFT) / BORDERS_SCALE - .5f
        val atY = (r.top + fromY + .5f - BORDERS_TOP) / BORDERS_SCALE - .5f
        mix(DISTRICT, inside.between(atX, atY))
        mix(BORDER, border.between(atX, atY))
      }
      mix(ROAD, covered.between(fromX, fromY))
      city[y * WIDTH + x] = (255 shl 24) or (colour[0].toInt() shl 16) or (colour[1].toInt() shl 8) or colour[2].toInt()
    }
    return RwImage("city", WIDTH, WIDTH, city)
  }

  /** What cannot be reached from the corner without a way over the borders. */
  private fun inside(border: Shape): Shape {
    val size = border.size
    val inside = Shape(size, FloatArray(size * size) { 1f })
    val next = ArrayDeque(listOf(0))
    inside.at[0] = 0f
    while (next.isNotEmpty()) {
      val at = next.removeLast()
      fun go(to: Int, there: Boolean) {
        if (!there || inside.at[to] == 0f || border.at[to] >= .55f) return
        inside.at[to] = 0f
        next += to
      }
      go(at - 1, at % size > 0)
      go(at + 1, at % size < size - 1)
      go(at - size, at >= size)
      go(at + size, at < size * (size - 1))
    }
    return inside
  }

  /** How much of each pixel of a square picture something covers. */
  private class Shape(val size: Int, val at: FloatArray = FloatArray(size * size)) {
    private fun pixel(x: Int, y: Int) = if (x in 0 until size && y in 0 until size) at[y * size + x] else 0f

    /** The same between the pixels, with nothing around the picture. */
    fun between(x: Float, y: Float): Float {
      val x0 = floor(x).toInt()
      val y0 = floor(y).toInt()
      val right = x - x0
      val down = y - y0
      return (pixel(x0, y0) * (1 - right) + pixel(x0 + 1, y0) * right) * (1 - down) +
        (pixel(x0, y0 + 1) * (1 - right) + pixel(x0 + 1, y0 + 1) * right) * down
    }
  }

  /** A file with packed textures, by the numbers of their names. */
  private class TexturePack(private val file: ByteArray) {
    private fun word(at: Int) = RoadPacking.word(file, at)

    /** From the list of them: where one is and how much of the file it has, and then its size. */
    private val entries: Map<Int, Int> = run {
      val list = (0..file.size - 8 step 4).firstOrNull { word(it) == LIST } ?: return@run emptyMap()
      val end = list + 8 + word(list + 4)
      if (end !in list..file.size) emptyMap() else (list + 8..end - 24 step 24).associateBy { word(it) }
    }

    /** The pixels of a square one, or null. */
    fun texture(name: Int, size: Int): IntArray? {
      val entry = entries[name] ?: return null
      val bytes = ByteArray(word(entry + 12).coerceIn(0, 4 shl 20))
      var at = word(entry + 4)
      val end = at + word(entry + 8)
      if (at < 0 || end > file.size || bytes.size < size * size) return null
      while (at + BLOCK_HEAD < end) {
        val packed = word(at + 8)
        val to = word(at + 12)
        if (word(at) != BLOCK || packed <= BLOCK_HEAD || at + packed > file.size) return null
        val block = RoadPacking.unpack(file.copyOfRange(at + BLOCK_HEAD, at + packed)) ?: return null
        if (to < 0 || to + block.size > bytes.size) return null
        block.copyInto(bytes, to)
        at += packed
      }
      return RenderWare.dxt(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), 0, size, size, DXT3)
    }
  }

  private const val LIST = 0x33310003
  private const val BLOCK = 0x55441122
  private const val BLOCK_HEAD = 24
  private const val DXT3 = 0xe

  private const val PIECE = 256
  private const val ACROSS = WHOLE / PIECE
  private const val BORDERS = 1024
  private const val BORDERS_LEFT = 1895.6f
  private const val BORDERS_TOP = 2521.5f
  private const val BORDERS_SCALE = 1.575f

  private const val WIDTH = 1280
  private val GROUND = intArrayOf(6, 20, 24)
  private val DISTRICT = intArrayOf(24, 78, 76)
  private val BORDER = intArrayOf(3, 12, 14)
  private val ROAD = intArrayOf(178, 214, 208)
}
