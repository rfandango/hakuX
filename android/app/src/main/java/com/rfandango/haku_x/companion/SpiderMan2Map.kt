// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/SpiderMan2.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the shapes that the Xbox version has.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The city of Spider-Man 2 from above. The game has a flat shape for each block of its small map, on the disc in the block's
 * pack, and all of them together are the city.
 */
internal object SpiderMan2Map {
  /** The middle of the city and of its picture, in metres. */
  const val MIDDLE_X = 1050f
  const val MIDDLE_Z = 150f

  /** The picture's size, and the metres to one of its pixels. */
  const val WIDTH = 1328
  const val HEIGHT = 3072
  private const val PIXEL = 2.25f

  private const val PACK = 0x13000000
  private const val SHAPE = 0x11000000
  private const val NAME = 28

  /** A triangle, in the picture's pixels. */
  class Face(val height: Float, val x: FloatArray, val y: FloatArray, val color: Int)

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val file = disc.file("data/packs/amalga_xb.pak") ?: return emptyMap()
    val faces = shapes { at, size -> if (at + size <= file.size) disc.read(file.start + at, size) else null } ?: return emptyMap()
    return mapOf("map" to draw(faces).bitmap())
  }

  /** The triangles of all blocks, out of the file with all packs. */
  fun shapes(read: (at: Long, size: Int) -> ByteArray?): List<Face>? {
    val head = words(read(0, 0x8800) ?: return null)
    val start = head.getInt(16)
    val found = HashSet<String>()
    val faces = ArrayList<Face>()
    for (entry in 0x30..min(start, head.capacity()) - 0x38 step 0x38) {
      if (head.getInt(entry + NAME) != PACK) break
      // The city's blocks have a letter and a number for a name.
      if (text(head, entry).length > 4) continue
      val pack = start + head.getInt(entry + 32).toLong()
      val size = words(read(pack, 32) ?: return null).getInt(24)
      if (size !in 0x30..0x40000) continue
      val list = words(read(pack, size) ?: return null)
      for (at in 0..size - 40 step 8) {
        if (list.getLong(at) != MINIMAP || list.getInt(at + NAME) != SHAPE || !found.add(text(list, at))) continue
        val shape = read(pack + size + list.getInt(at + 32), list.getInt(at + 36)) ?: return null
        add(words(shape), faces)
      }
    }
    return faces.ifEmpty { null }
  }

  private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  private fun text(b: ByteBuffer, at: Int) = buildString {
    for (i in 0 until NAME) b.get(at + i).toInt().let { if (it == 0) return@buildString else append(it.toChar()) }
  }

  /** "MINIMAP_" */
  private const val MINIMAP = 0x5f50414d494e494dL

  // Of a file with shapes: its list of what is in it, and of one of them its parts.
  private const val IS_SHAPE = 2
  private const val ITEM = 12
  private const val PARTS = 8

  // Of a part: the corners in lists of four, or in a strip or by three in an order that is given.
  private const val FORM = 0x28
  private const val ORDER = 0x2c
  private const val CORNERS = 0x40
  private const val STRIDE = 0x50
  private const val TRIANGLES = 5
  private const val STRIP = 6
  private const val SQUARES = 8

  /** Of a corner: its place, two numbers that nothing here needs, and its colour. The other kind is a tint of the whole map. */
  private const val CORNER = 24
  private const val COLOUR = 20

  /** Adds the triangles of a block's shape. */
  private fun add(b: ByteBuffer, faces: MutableList<Face>) {
    for (i in 0 until b.getInt(8)) {
      val item = b.getInt(12) + i * ITEM
      if (b.get(item + 3).toInt() != IS_SHAPE) continue
      val shape = b.getInt(item + 4)
      for (k in 0 until b.getInt(shape + PARTS)) {
        val part = b.getInt(b.getInt(shape + PARTS + 4) + k * 8 + 4)
        if (b.getInt(part + STRIDE) != CORNER) continue
        val ordered = b.getInt(part + ORDER)
        val order = b.getInt(part + ORDER + 4)
        val corners = b.getInt(part + CORNERS + 4)
        fun face(first: Int, second: Int, third: Int) {
          val at = intArrayOf(first, second, third)
          for (c in at.indices) at[c] = corners + CORNER * if (ordered > 0) b.getShort(order + at[c] * 2).toInt() and 0xffff else at[c]
          if (at[0] == at[1] || at[1] == at[2] || at[0] == at[2]) return
          faces += Face(
            at.sumOf { b.getFloat(it + 4).toDouble() }.toFloat() / 3,
            FloatArray(3) { (b.getFloat(at[it] + 8) - MIDDLE_Z) / PIXEL + WIDTH / 2 },
            FloatArray(3) { (b.getFloat(at[it]) - MIDDLE_X) / PIXEL + HEIGHT / 2 },
            b.getInt(at[2] + COLOUR) or (255 shl 24),
          )
        }
        val count = if (ordered > 0) ordered else b.getInt(part + CORNERS)
        when (b.getInt(part + FORM)) {
          TRIANGLES -> for (c in 0..count - 3 step 3) face(c, c + 1, c + 2)
          STRIP -> for (c in 0..count - 3) face(c, c + 1, c + 2)
          SQUARES -> for (c in 0..count - 4 step 4) {
            face(c, c + 1, c + 2)
            face(c, c + 2, c + 3)
          }
        }
      }
    }
  }

  /** The rows of the picture that are drawn at a time, twice as large first, so that the edges come out smooth. */
  private const val BAND = 128

  fun draw(faces: List<Face>): RwImage {
    val sorted = faces.sortedBy { it.height }
    val pixels = IntArray(WIDTH * HEIGHT)
    val wide = WIDTH * 2
    val large = IntArray(wide * BAND * 2)
    for (top in 0 until HEIGHT step BAND) {
      large.fill(255 shl 24)
      for (face in sorted) if (face.y.max() > top && face.y.min() < top + BAND) fill(large, wide, BAND * 2, face, top)
      for (y in 0 until BAND) for (x in 0 until WIDTH) {
        val from = y * 2 * wide + x * 2
        var pixel = 255
        for (shift in 16 downTo 0 step 8) {
          fun part(at: Int) = large[at] ushr shift and 255
          pixel = pixel shl 8 or (part(from) + part(from + 1) + part(from + wide) + part(from + wide + 1)) / 4
        }
        pixels[(top + y) * WIDTH + x] = pixel
      }
    }
    return RwImage("map", WIDTH, HEIGHT, pixels)
  }

  /** Fills the pixels whose middles are inside a triangle. */
  private fun fill(to: IntArray, wide: Int, high: Int, face: Face, above: Int) {
    val x = FloatArray(3) { face.x[it] * 2 }
    val y = FloatArray(3) { (face.y[it] - above) * 2 }
    for (row in max(0, ceil(y.min() - .5f).toInt())..min(high - 1, floor(y.max() - .5f).toInt())) {
      var left = Float.MAX_VALUE
      var right = -Float.MAX_VALUE
      for (i in 0..2) {
        val j = (i + 1) % 3
        val from = y[i] - (row + .5f)
        val until = y[j] - (row + .5f)
        if ((from < 0) == (until < 0)) continue
        val across = x[i] + (x[j] - x[i]) * from / (from - until)
        left = min(left, across)
        right = max(right, across)
      }
      val start = max(0, ceil(left - .5f).toInt())
      val end = min(wide - 1, floor(right - .5f).toInt())
      if (start <= end) to.fill(face.color, row * wide + start, row * wide + end + 1)
    }
  }
}
