// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeed.h, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import kotlin.math.hypot

/** A place on a road, in metres. */
internal data class Spot(val east: Float, val north: Float) {
  fun distance(to: Spot) = hypot(to.east - east, to.north - north)

  companion object {
    /** The place next to one on the straight way between two others. */
    fun nearest(to: Spot, from: Spot, end: Spot): Spot {
      val x = end.east - from.east
      val y = end.north - from.north
      val length = x * x + y * y
      val at = if (length > 0) (((to.east - from.east) * x + (to.north - from.north) * y) / length).coerceIn(0f, 1f) else 0f
      return Spot(from.east + x * at, from.north + y * at)
    }
  }
}

/** The way that a game leads the player, along its roads. */
internal object RoadRoute {
  /** As many points as a frame has room for beside its marks. */
  private const val MOST = 60

  /** Puts what is still ahead of him into the frame. */
  fun show(way: List<Spot>, map: MapSquare, east: Float, north: Float, f: GamePanelFrame) {
    if (way.size < 2 || !way.all { Road.isPlace(it.east, it.north) }) return
    val here = Spot(east, north)
    val places = way.zipWithNext { from, end -> Spot.nearest(here, from, end) }
    val nearest = places.indices.minBy { places[it].distance(here) }
    val thin = thin(listOf(places[nearest]) + way.drop(nearest + 1), MOST)
    f[Field.Route] = thin.size
    for ((i, spot) in thin.withIndex()) f.values[Field.Points.ordinal + RoadSign.ROUTE_AT + i] = map.pack(spot.east, spot.north)
  }

  /** The same way with this many points at most, and as true to it as that allows. */
  fun thin(way: List<Spot>, most: Int): List<Spot> {
    var off = 2f
    while (true) {
      val thin = arrayListOf(way[0])
      var from = 0
      while (from + 1 < way.size) {
        // The furthest point with nothing between that is too far from the straight way to it.
        var to = from + 1
        while (to + 1 < way.size && (from + 1..to).all { way[it].distance(Spot.nearest(way[it], way[from], way[to + 1])) <= off }) to++
        thin += way[to]
        from = to
      }
      if (thin.size <= most) return thin
      off *= 1.5f
    }
  }
}
