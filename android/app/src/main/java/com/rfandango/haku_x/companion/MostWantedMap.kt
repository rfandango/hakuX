// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeed.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's textures.

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** The map of Need for Speed: Most Wanted, out of the pieces that the game keeps packed until it needs them. */
internal class MostWantedMap(private val pieces: List<ByteArray>) : GuestPicture {
  override fun image(name: String): RwImage {
    val city = IntArray(WIDTH * WIDTH)
    pieces.forEachIndexed { i, packed ->
      val piece = RoadPacking.unpack(packed) ?: return@forEachIndexed
      val pixels = RenderWare.dxt(ByteBuffer.wrap(piece).order(ByteOrder.LITTLE_ENDIAN), PIXELS, SIZE, SIZE, DXT3)
      for (y in 0 until SIZE) for (x in 0 until SIZE) {
        city[(i / ACROSS * SIZE + y) * WIDTH + i % ACROSS * SIZE + x] = pixels[y * SIZE + x] or (255 shl 24)
      }
    }
    fillAround(city, WIDTH)
    return RwImage(name, WIDTH, WIDTH, city)
  }

  companion object {
    private const val ACROSS = 8
    const val COUNT = ACROSS * ACROSS
    private const val SIZE = 128
    private const val WIDTH = ACROSS * SIZE

    /** Where the pixels are in an unpacked piece, and how large that is. */
    private const val PIXELS = 0x300
    const val BYTES = PIXELS + SIZE * SIZE
    private const val DXT3 = 0xe

    /** What is packed of the map whose record is at an address. Null while the game does not have all of it. */
    fun read(m: GuestMemory, record: Int): MostWantedMap? {
      val pieces = List(COUNT) { i ->
        val piece = m.pointer(record + 0x48 + i * 4)
        val size = if (piece == 0) 0 else m.i32(piece + 12)
        if (size !in 1..BYTES * 2 || m.i32(piece + 8) != BYTES) return null
        ByteArray(RoadPacking.HEAD + size) { m.u8(piece + it).toByte() }
      }
      return MostWantedMap(pieces)
    }

    /**
     * The map of a race is a part cut out of the city's, with steps in its rim and nothing around it. That gets the colour that is
     * most common along the cut, and the last stretch before it runs into that.
     */
    internal fun fillAround(city: IntArray, width: Int) {
      // The dark rims of the roads are nothing as well, but they are narrow.
      val narrow = 32
      val stretch = 24
      val inside = IntArray(city.size) // how far it is to the part around, up to the stretch and one more
      for (across in listOf(true, false)) {
        val step = if (across) 1 else width
        val line = if (across) width else 1
        for (i in 0 until width) {
          var at = 0
          while (at < width) {
            var end = at
            while (end < width && city[i * line + end * step] and 0xf8f8f8 == 0) end++
            if (end - at < narrow) for (n in at until end) inside[i * line + n * step] = stretch + 1
            if (end < width) inside[i * line + end * step] = stretch + 1
            at = end + 1
          }
        }
      }
      // Down the map and up again, each pixel from the three before it. No cut is so short that one would need those beside it.
      for (way in intArrayOf(1, -1)) for (row in 1 until width) {
        val y = if (way > 0) row else width - 1 - row
        for (x in 0 until width) {
          var own = inside[y * width + x]
          for (from in max(x - 1, 0)..min(x + 1, width - 1)) own = min(own, inside[(y - way) * width + from] + 1)
          inside[y * width + x] = own
        }
      }
      val colours = HashMap<Int, Int>()
      for (i in city.indices) if (inside[i] == 1) colours.merge(city[i], 1, Int::plus)
      val ground = colours.maxByOrNull { it.value }?.key ?: return
      for (i in city.indices) {
        val part = max(inside[i] - 1, 0)
        if (part == stretch) continue
        var mixed = 255 shl 24
        for (c in 0 until 24 step 8) {
          mixed = mixed or (((city[i] shr c and 255) * part + (ground shr c and 255) * (stretch - part)) / stretch shl c)
        }
        city[i] = mixed
      }
    }
  }
}
