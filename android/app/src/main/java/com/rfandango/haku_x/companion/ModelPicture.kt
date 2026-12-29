// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/ModelPicture.h, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/** Draws a model of a game's into a picture, for the games that have models where a panel needs pictures. */
internal object ModelPicture {
  /**
   * Corners with [SIZE] numbers each: across and up, in any unit, how close, the place in the texture from 0 to 1, and
   * the light. Every three of [order] are a triangle.
   */
  class Model(val corners: FloatArray, val order: IntArray)

  const val SIZE = 6

  /** The [model] as large as fits into this size, clear around it. Null when there is nothing of it. */
  fun draw(name: String, model: Model, texture: RwImage, width: Int, height: Int, exposure: Float): RwImage? {
    val c = model.corners
    if (model.order.isEmpty()) return null
    val used = model.order.map { it * SIZE }
    val left = used.minOf { c[it] }
    val right = used.maxOf { c[it] }
    val bottom = used.minOf { c[it + 1] }
    val top = used.maxOf { c[it + 1] }
    val scale = min(width / (right - left).coerceAtLeast(.0001f), height / (top - bottom).coerceAtLeast(.0001f))
    val columns = ceil((right - left) * scale).toInt()
    val rows = ceil((top - bottom) * scale).toInt()
    if (columns !in 1..width || rows !in 1..height) return null
    val fine = Fine(columns * FINER, rows * FINER, texture, exposure)
    val x = FloatArray(3)
    val y = FloatArray(3)
    val at = IntArray(3)
    for (i in model.order.indices step 3) {
      for (k in 0 until 3) {
        at[k] = model.order[i + k] * SIZE
        x[k] = (c[at[k]] - left) * scale * FINER
        y[k] = (top - c[at[k] + 1]) * scale * FINER
      }
      fine.triangle(x, y, c, at)
    }
    return RwImage(name, columns, rows, fine.pixels())
  }

  /** So many fine pixels to a pixel, each way. */
  private const val FINER = 2

  private class Fine(val width: Int, val height: Int, val texture: RwImage, val exposure: Float) {
    private val depth = FloatArray(width * height) { Float.NEGATIVE_INFINITY }
    private val colors = IntArray(width * height)

    /** Draws a triangle over what is farther away. */
    fun triangle(x: FloatArray, y: FloatArray, c: FloatArray, at: IntArray) {
      val whole = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
      if (!(abs(whole) > 1e-6f)) return
      for (py in floor(y.min()).toInt().coerceAtLeast(0) until ceil(y.max()).toInt().coerceAtMost(height)) {
        for (px in floor(x.min()).toInt().coerceAtLeast(0) until ceil(x.max()).toInt().coerceAtMost(width)) {
          val dx = px + .5f - x[0]
          val dy = py + .5f - y[0]
          val second = (dx * (y[2] - y[0]) - (x[2] - x[0]) * dy) / whole
          val third = ((x[1] - x[0]) * dy - dx * (y[1] - y[0])) / whole
          if (second < 0 || third < 0 || second + third > 1) continue
          val first = 1 - second - third
          fun mix(value: Int) = c[at[0] + value] * first + c[at[1] + value] * second + c[at[2] + value] * third
          val z = mix(2)
          val pixel = py * width + px
          if (z <= depth[pixel]) continue
          depth[pixel] = z
          colors[pixel] = color(mix(3), mix(4), min(.55f + .6f * mix(5), 1.15f) * exposure)
        }
      }
    }

    /** The texture's colour at a place, over which it repeats, mixed from the four around it. */
    private fun color(u: Float, v: Float, light: Float): Int {
      val x = (u - floor(u)) * texture.width - .5f
      val y = (v - floor(v)) * texture.height - .5f
      val left = floor(x).toInt()
      val top = floor(y).toInt()
      var red = 0f
      var green = 0f
      var blue = 0f
      for (i in 0 until 4) {
        val from = texture.pixels[(top + i / 2).mod(texture.height) * texture.width + (left + i % 2).mod(texture.width)]
        val part = (if (i % 2 == 1) x - left else 1 - x + left) * (if (i / 2 == 1) y - top else 1 - y + top) * light
        red += (from ushr 16 and 255) * part
        green += (from ushr 8 and 255) * part
        blue += (from and 255) * part
      }
      fun whole(value: Float) = value.toInt().coerceIn(0, 255)
      return whole(red) shl 16 or (whole(green) shl 8) or whole(blue)
    }

    /** The picture's pixels, clear where nothing was drawn. */
    fun pixels(): IntArray {
      val across = width / FINER
      return IntArray(across * (height / FINER)) { i ->
        var there = 0
        var red = 0
        var green = 0
        var blue = 0
        for (k in 0 until FINER * FINER) {
          val from = (i / across * FINER + k / FINER) * width + i % across * FINER + k % FINER
          if (depth[from] == Float.NEGATIVE_INFINITY) continue
          there++
          red += colors[from] ushr 16
          green += colors[from] ushr 8 and 255
          blue += colors[from] and 255
        }
        if (there == 0) 0
        else 255 * there / (FINER * FINER) shl 24 or (red / there shl 16) or (green / there shl 8) or (blue / there)
      }
    }
  }
}
