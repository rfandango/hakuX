// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read and how to draw it is ARMSX2's (pcsx2/GamePanels/UltimateAlliance.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The
// addresses are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The map of a level in Marvel: Ultimate Alliance, as far as it is explored. It is a surface of triangles over the ground that can be
 * walked on. Each point has its place and how bright it is, which makes the lines along the walls. A grid of squares, each four of
 * the explored part's, has a strip of triangles for each. The explored part is a grid with a bit for each that is not explored yet.
 */
internal class AllianceMap private constructor(
  private val west: Int, private val south: Int, private val fog: IntArray,
  /** Of each point how far east and north it is, and its light. */
  private val points: IntArray,
  /** By the number of a square, the points of its strip. */
  private val strips: Map<Int, IntArray>,
) {
  /** With north up. */
  val picture = GuestPicture { name -> draw(name) }

  /** Where the upper left corner of the picture is, in the game's unit, how much of it is one pixel, and its size. */
  val place: GuestPicture

  /** The corners of the triangles that something explored is on: east, north, light, and 1 at the edge of what is explored or 0. */
  private val triangles: FloatArray
  private val left: Float
  private val top: Float
  private val step: Float
  private val width: Int
  private val height: Int

  init {
    val corners = ArrayList<FloatArray>()
    for ((square, strip) in strips) {
      val column = square / GRID
      val row = square % GRID
      val seen = Array(3) { x -> IntArray(3) { y -> seen(column * 2 + x, row * 2 + y) } }
      val all = strip.map { index ->
        val east = points[index * 3]
        val north = points[index * 3 + 1]
        val here = seen[third(east, (column + west) * SQUARE)][third(north, (row + south) * SQUARE)]
        floatArrayOf(east.toFloat(), north.toFloat(), if (here == HIDDEN) 0f else points[index * 3 + 2].toFloat(), if (here == INSIDE) 0f else 1f)
      }
      for (i in 2 until all.size) if ((i - 2..i).any { all[it][2] > 0 }) for (k in i - 2..i) corners += all[k]
    }
    triangles = FloatArray(corners.size * 4) { corners[it / 4][it % 4] }
    val margin = 60
    val easts = corners.map { it[0] }
    val norths = corners.map { it[1] }
    left = (easts.minOrNull() ?: 0f) - margin
    top = (norths.maxOrNull() ?: 0f) + margin
    val wide = (easts.maxOrNull() ?: 0f) + margin - left
    val high = top - (norths.minOrNull() ?: 0f) + margin
    step = max(4f, max(wide, high) / 1000)
    width = (wide / step).toInt() + 1
    height = (high / step).toInt() + 1
    place = RoadNumbers(floatArrayOf(left, top, step, width.toFloat(), height.toFloat(), 0f, 0f, 0f))
  }

  private fun third(place: Int, first: Int) = if (place > first + 180) 2 else if (place > first + 60) 1 else 0

  private fun hidden(x: Int, y: Int): Boolean {
    if (x !in 0 until FOG_SIDE || y !in 0 until FOG_SIDE) return false
    val bit = y * FOG_SIDE + x
    return fog[bit / 32] ushr bit % 32 and 1 != 0
  }

  /** How much of the ground around a place the player has seen, as the game draws it. */
  private fun seen(x: Int, y: Int) = when {
    hidden(x, y) -> HIDDEN
    NEAR_BY.any { (east, north) -> hidden(x + east, y + north) } -> EDGE
    else -> INSIDE
  }

  private fun draw(name: String): RwImage {
    val pixels = IntArray(width * height)
    for (at in triangles.indices step 12) fill(pixels, at)
    return RwImage(name, width, height, pixels)
  }

  /** Fills a triangle, with everything in between its corners blended. */
  private fun fill(pixels: IntArray, at: Int) {
    val t = triangles
    val ax = (t[at] - left) / step
    val ay = (top - t[at + 1]) / step
    val bx = (t[at + 4] - left) / step
    val by = (top - t[at + 5]) / step
    val cx = (t[at + 8] - left) / step
    val cy = (top - t[at + 9]) / step
    val area = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)
    if (abs(area) < .01f) return
    for (y in max(0, floor(min(ay, min(by, cy))).toInt())..min(height - 1, ceil(max(ay, max(by, cy))).toInt())) {
      for (x in max(0, floor(min(ax, min(bx, cx))).toInt())..min(width - 1, ceil(max(ax, max(bx, cx))).toInt())) {
        val u = ((bx - x) * (cy - y) - (cx - x) * (by - y)) / area
        val v = ((cx - x) * (ay - y) - (ax - x) * (cy - y)) / area
        val w = 1 - u - v
        // Two triangles share a side, and no pixel on it is left out.
        if (u < -.001f || v < -.001f || w < -.001f) continue
        val alpha = (u * t[at + 2] + v * t[at + 6] + w * t[at + 10]).coerceIn(0f, 255f).toInt()
        val pixel = y * width + x
        if (alpha < pixels[pixel] ushr 24) continue // where one floor is above another the brighter line counts
        // The game has white inside and a dark red at the edge.
        val edge = (u * t[at + 3] + v * t[at + 7] + w * t[at + 11]).coerceIn(0f, 1f)
        val red = (255 - edge * (255 - 0xd0)).toInt()
        val other = (255 - edge * (255 - 0x28)).toInt()
        pixels[pixel] = alpha shl 24 or (red shl 16) or (other shl 8) or other
      }
    }
  }

  companion object {
    const val LEVEL_PATH = 0x6300cc
    const val FOG = 0x7241c0
    const val SURFACE = 0x72b400

    /** What a square without a strip has in the grid. */
    const val NO_STRIP = -1

    private const val FOG_SIDE = 82
    private const val FOG_SQUARE = 120
    private const val FOG_WORDS = (FOG_SIDE * FOG_SIDE + 31) / 32
    const val GRID = 41
    private const val SQUARE = 240

    private const val HIDDEN = 0
    private const val EDGE = 1 // something near is not explored yet
    private const val INSIDE = 2
    private val NEAR_BY = listOf(
      -1 to 0, 0 to -1, 1 to 0, 0 to 1, -2 to 0, 0 to -2, 2 to 0, 0 to 2, 1 to 1, -1 to 1, 1 to -1, -1 to -1,
    )

    fun unexplored(m: GuestMemory, east: Float, north: Float): Boolean {
      val x = (east / FOG_SQUARE - m.s16(FOG + 0x350) + .5f).toInt()
      val y = (north / FOG_SQUARE - m.s16(FOG + 0x352) + .5f).toInt()
      if (x !in 0 until FOG_SIDE || y !in 0 until FOG_SIDE) return false
      val bit = y * FOG_SIDE + x
      return m.i32(FOG + 4 + bit / 32 * 4) ushr bit % 32 and 1 != 0
    }

    /** Tells the map from another one, and from itself with another part explored. Null without one. */
    fun level(m: GuestMemory): Any? {
      val grid = m.pointer(SURFACE + 0x14)
      if (m.u8(LEVEL_PATH) == 0 || grid == 0) return null
      return listOf(m.text(LEVEL_PATH, 64), grid) + List(FOG_WORDS) { m.i32(FOG + 4 + it * 4) }
    }

    /** Copies the strips that have triangles, and their points. */
    fun copy(m: GuestMemory): AllianceMap? {
      val grid = m.pointer(SURFACE + 0x14)
      val points = m.pointer(SURFACE + 0x10)
      if (grid == 0 || points == 0) return null
      val strips = HashMap<Int, IntArray>()
      for (square in 0 until GRID * GRID) {
        val strip = m.i32(grid + square * 4)
        val count = if (strip == NO_STRIP || strip in 0 until 0x10000) 0 else m.u16(strip)
        if (count in 3..0x1000) strips[square] = IntArray(count) { m.u16(strip + 2 + it * 2) }
      }
      val most = strips.values.maxOfOrNull { it.max() } ?: return null
      if (most >= 0x4000) return null
      // Six bytes each, of which the last says nothing.
      val places = IntArray((most + 1) * 3) {
        val at = points + it / 3 * 6
        if (it % 3 == 2) m.u8(at + 4) else m.s16(at + it % 3 * 2)
      }
      val map = AllianceMap(m.s16(m.i32(SURFACE + 8)), m.s16(m.i32(SURFACE + 12)), IntArray(FOG_WORDS) { m.i32(FOG + 4 + it * 4) }, places, strips)
      return map.takeIf { it.triangles.isNotEmpty() }
    }
  }
}
