// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A map out of triangles of one colour each. Later ones cover the earlier ones, and [ground] is where there are none. */
internal class FlatMap(private val ground: Int) {
  /** In metres from the middle of the picture, to the right and down, six numbers for each triangle. */
  private val places = ArrayList<FloatArray>()
  private val colours = ArrayList<Int>()

  val isEmpty get() = places.isEmpty()

  fun add(corners: FloatArray, colour: Int) {
    places += corners
    colours += colour
  }

  /** The picture around the middle, of [squares] by [squares] squares with this size in pixels, which have these [metres] each. */
  fun picture(name: String, width: Int, height: Int, metres: Float, squares: Int = 1): RwImage {
    val across = width * squares
    val pixels = IntArray(across * height * squares)
    for (square in 0 until squares * squares) {
      val x = square % squares
      val y = square / squares
      draw((x - squares / 2f) * width * metres, (y - squares / 2f) * height * metres, width, height, metres, pixels, y * height * across + x * width, across)
    }
    return RwImage(name, across, height * squares, pixels)
  }

  /** Draws a part of the map from its upper left corner on. It is drawn twice as large first, so that edges come out smooth. */
  private fun draw(left: Float, top: Float, width: Int, height: Int, metres: Float, into: IntArray, start: Int, across: Int) {
    val wide = 2 * width
    val high = 2 * height
    val large = IntArray(wide * high) { ground }
    val x = FloatArray(3)
    val y = FloatArray(3)
    for ((i, flat) in places.withIndex()) {
      for (c in 0..2) {
        x[c] = (flat[c * 2] - left) * 2 / metres
        y[c] = (flat[c * 2 + 1] - top) * 2 / metres
      }
      if (x.max() > 0 && x.min() < wide && y.max() > 0 && y.min() < high) fill(large, wide, high, x, y, colours[i])
    }
    for (row in 0 until height) for (column in 0 until width) {
      // The mean of four, two channels at a time.
      val from = row * 2 * wide + column * 2
      var even = 0
      var odd = 0
      for (at in intArrayOf(from, from + 1, from + wide, from + wide + 1)) {
        even += large[at] and 0xff00ff
        odd += large[at] shr 8 and 0xff
      }
      into[start + row * across + column] = 255 shl 24 or (even shr 2 and 0xff00ff) or (odd shr 2 shl 8)
    }
  }

  /** Fills the pixels of a wide by high picture whose middles are inside a triangle. */
  private fun fill(to: IntArray, wide: Int, high: Int, x: FloatArray, y: FloatArray, colour: Int) {
    val first = ceil((y.min() - .5f).coerceIn(0f, high.toFloat())).toInt()
    val last = floor((y.max() - .5f).coerceIn(-1f, high - 1f)).toInt()
    for (row in first..last) {
      var left = wide.toFloat()
      var right = -1f
      for (i in 0..2) {
        val j = (i + 1) % 3
        val from = y[i] - (row + .5f)
        val until = y[j] - (row + .5f)
        if (from < 0 == until < 0) continue
        val at = x[i] + (x[j] - x[i]) * from / (from - until)
        left = min(left, at)
        right = max(right, at)
      }
      val start = ceil((left - .5f).coerceIn(0f, wide.toFloat())).toInt()
      val end = floor((right - .5f).coerceIn(-1f, wide - 1f)).toInt()
      if (start <= end) to.fill(colour, row * wide + start, row * wide + end + 1)
    }
  }
}
