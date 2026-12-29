// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/BeyondGoodAndEvil.cpp and ModelPicture.h, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A map that the game keeps as a model: seen from above, as a picture. */
internal object FloorMap {
  const val WIDTH = 768
  const val HEIGHT = 640
  private const val FINER = 2
  private const val EDGE = 6

  /** Something the game marks on its map. */
  class Mark(val x: Float, val y: Float, val kind: Int)

  /** The corners of triangles, three to each, with a colour (ARGB). The higher one covers the lower one. */
  class Corners {
    var size = 0
      private set
    var places = FloatArray(1536)
      private set
    var colors = IntArray(512)
      private set

    fun add(x: Float, y: Float, z: Float, color: Int) {
      if (size == colors.size) {
        places = places.copyOf(places.size * 2)
        colors = colors.copyOf(colors.size * 2)
      }
      places[size * 3] = x
      places[size * 3 + 1] = y
      places[size * 3 + 2] = z
      colors[size++] = color
    }
  }

  /** What of the map there is to draw. The [stamp] tells it from the same map with more of it uncovered. Never changed. */
  class Shape(val corners: Corners, val marks: List<Mark>, val stamp: Int)

  /** The picture, and where it lies: the map's place at its upper left corner, and how many pixels one of the map's units has. */
  class Drawn(val shape: Shape, val left: Float, val top: Float, val scale: Float, val pixels: IntArray)

  /** Takes a while, so not for the UI thread. Null when the shape has no extent. */
  fun draw(shape: Shape): Drawn? {
    val c = shape.corners
    var left = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var low = Float.MAX_VALUE
    var high = -Float.MAX_VALUE
    for (i in 0 until c.size) {
      left = min(left, c.places[i * 3])
      right = max(right, c.places[i * 3])
      low = min(low, c.places[i * 3 + 1])
      high = max(high, c.places[i * 3 + 1])
    }
    val wide = right - left
    val tall = high - low
    if (!(wide > 0 && tall > 0 && wide < 100000 && tall < 100000)) return null
    val scale = min((WIDTH - 2 * EDGE) / wide, (HEIGHT - 2 * EDGE) / tall)
    val x0 = (left + right - WIDTH / scale) / 2
    val y0 = (low + high + HEIGHT / scale) / 2

    val width = WIDTH * FINER
    val height = HEIGHT * FINER
    val depth = FloatArray(width * height) { NOTHING }
    val colors = IntArray(width * height)
    val x = FloatArray(3)
    val y = FloatArray(3)
    for (i in 0..c.size - 3 step 3) {
      for (n in 0..2) {
        x[n] = (c.places[(i + n) * 3] - x0) * scale * FINER
        y[n] = (y0 - c.places[(i + n) * 3 + 1]) * scale * FINER
      }
      fill(x, y, width, height) { at, a, b, d ->
        val z = c.places[i * 3 + 2] * a + c.places[i * 3 + 5] * b + c.places[i * 3 + 8] * d
        if (z >= depth[at]) {
          depth[at] = z
          colors[at] = mixed(c.colors[i], c.colors[i + 1], c.colors[i + 2], a, b, d)
        }
      }
    }
    return Drawn(shape, x0, y0, scale, smaller(depth, colors, width))
  }

  private fun mixed(one: Int, two: Int, three: Int, a: Float, b: Float, d: Float): Int {
    if (one == two && two == three) return one
    var mixed = 0
    for (k in 0..24 step 8) {
      mixed = mixed or (((one ushr k and 0xff) * a + (two ushr k and 0xff) * b + (three ushr k and 0xff) * d + .5f).toInt().coerceIn(0, 255) shl k)
    }
    return mixed
  }

  /** Calls [pixel] for each pixel of a triangle, with its place and the parts of the three corners. */
  private inline fun fill(x: FloatArray, y: FloatArray, width: Int, height: Int, pixel: (Int, Float, Float, Float) -> Unit) {
    val whole = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
    if (!(abs(whole) > 1e-6f)) return
    val left = floor(minOf(x[0], x[1], x[2])).toInt().coerceIn(0, width)
    val right = ceil(maxOf(x[0], x[1], x[2])).toInt().coerceIn(0, width)
    val top = floor(minOf(y[0], y[1], y[2])).toInt().coerceIn(0, height)
    val bottom = ceil(maxOf(y[0], y[1], y[2])).toInt().coerceIn(0, height)
    for (py in top until bottom) for (px in left until right) {
      val dx = px + .5f - x[0]
      val dy = py + .5f - y[0]
      val b = (dx * (y[2] - y[0]) - (x[2] - x[0]) * dy) / whole
      val c = ((x[1] - x[0]) * dy - dx * (y[1] - y[0])) / whole
      if (b >= 0 && c >= 0 && b + c <= 1) pixel(py * width + px, 1 - b - c, b, c)
    }
  }

  /** The picture with its edges smooth, clear where nothing was drawn. */
  private fun smaller(depth: FloatArray, colors: IntArray, width: Int) = IntArray(WIDTH * HEIGHT) {
    var solid = 0
    var red = 0
    var green = 0
    var blue = 0
    for (n in 0 until FINER * FINER) {
      val at = (it / WIDTH * FINER + n / FINER) * width + it % WIDTH * FINER + n % FINER
      if (depth[at] == NOTHING) continue
      val color = colors[at]
      val alpha = color ushr 24
      solid += alpha
      red += (color ushr 16 and 0xff) * alpha
      green += (color ushr 8 and 0xff) * alpha
      blue += (color and 0xff) * alpha
    }
    if (solid == 0) 0 else solid / (FINER * FINER) shl 24 or (red / solid shl 16) or (green / solid shl 8) or blue / solid
  }

  private const val NOTHING = -1e9f
}
