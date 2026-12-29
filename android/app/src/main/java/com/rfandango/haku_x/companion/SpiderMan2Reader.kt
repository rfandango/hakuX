// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/SpiderMan2.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses, what the objects
// look like and when the game has its map are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Spider-Man 2. */
internal class SpiderMan2Reader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set

  private class Mark(val away: Float, val place: Int, val look: Int)

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = m.pointer(DISPLAY)
    val gauges = part(m, display, GAUGES, GAUGES_KIND)
    val map = part(m, display, MAP, MAP_KIND)
    val banner = if (display == 0) 0 else m.pointer(display + BANNER)
    val menus = m.pointer(MENUS)
    val world = m.pointer(WORLD)
    val game = m.pointer(GAME)
    if (gauges == 0 || map == 0 || banner == 0 || menus == 0 || world == 0 || game == 0) return false
    // The game draws no gauges in a scene, while the title of a chapter is up, and in its menus.
    if (m.u8(game + IS_SCENE) != 0 || m.u8(banner + IS_TITLE) != 0 || m.i32(menus + OPEN_MENU) >= 0) return false

    val hero = m.pointer(world + HERO)
    val body = if (hero == 0) 0 else m.pointer(hero + BODY)
    val life = if (hero == 0) 0 else m.pointer(hero + LIFE)
    val actor = if (hero == 0) 0 else m.pointer(hero + ACTOR)
    val legs = if (actor == 0) 0 else m.pointer(actor + LEGS)
    if (body == 0 || life == 0 || legs == 0) return false
    val health = m.i32(life + HEALTH)
    val least = m.i32(life + HEALTH + 4)
    val most = m.i32(life + HEALTH + 8)
    if (least < 0 || most <= least || most > 100000 || health > most) return false
    f[Field.Capacity] = 1000
    f[Field.Health] = (maxOf(health - least, 0) * 1000L / (most - least)).toInt()

    // How far he is into winding up for a jump, between the least and the most that count.
    val low = m.f32(legs + JUMP_LEAST)
    val high = m.f32(legs + JUMP_LEAST + 4)
    val held = if (m.u8(legs + JUMP_FLAGS) and 0x10 != 0) 0f else m.f32(legs + JUMP_HELD)
    val wound = if (high > low) (held - low) / (high - low) else 0f
    f[Field.Charging] = if (wound in 0f..1000f) (minOf(wound, 1f) * 1000).roundToInt() else 0
    f[Field.SlowMotion] = reflexes(m, m.pointer(actor + THINGS))

    val x = m.f32(body + PLACE)
    val z = m.f32(body + PLACE + 8)
    if (x !in -30000f..30000f || z !in -30000f..30000f) return false
    val facing = atan2(m.f32(body + AHEAD + 8), -m.f32(body + AHEAD)) * 180 / PI.toFloat()
    if (facing.isNaN()) return false
    f[Field.East] = eastOf(z).roundToInt()
    f[Field.North] = northOf(x).roundToInt()
    f[Field.Facing] = facing.roundToInt()
    f[Field.Indoors] = if (hasMap(m, map, game, world, body + PLACE)) 0 else 1
    if (f[Field.Indoors] == 0) marks(m, map, x, z, f)
    if (textures == null) sheet(m, gauges)?.let { textures = mapOf("gauge" to it) }
    return true
  }

  /** A part of the display with this class, or 0. */
  private fun part(m: GuestMemory, display: Int, which: Int, kind: Int): Int {
    val part = if (display == 0) 0 else m.pointer(display + which)
    return if (part != 0 && m.i32(part) == kind) part else 0
  }

  /** Whether the game has its small map here: the story has got that far, and this is not the inside of a building. */
  private fun hasMap(m: GuestMemory, map: Int, game: Int, world: Int, at: Int): Boolean {
    if (m.u8(map + IS_ON) == 0) return false
    val story = m.pointer(game + STORY)
    val cheats = m.pointer(CHEATS)
    if ((story == 0 || m.u8(story + HAS_MAP) == 0) && (cheats == 0 || m.u8(cheats + MAP_CHEAT) == 0)) return false
    // The city's regions and the insides are boxes, with their middle and half of their size. An inside can lie within one of the
    // city's, and there the game still has its map.
    val regions = m.pointer(world + REGIONS)
    val list = if (regions == 0) 0 else m.pointer(regions)
    val count = if (list == 0) 0 else m.i32(regions + REGION_COUNT).coerceIn(0, 1024)
    var isInside = false
    for (i in 0 until count) {
      val region = m.pointer(list + i * 4)
      val box = if (region == 0) 0 else m.pointer(region + BOX)
      if (box == 0 || (0..8 step 4).any { abs(m.f32(at + it) - m.f32(box + MIDDLE + it)) > m.f32(box + HALF + it) }) continue
      if (m.u8(region + REGION_FLAGS) and IS_INSIDE == 0) return true
      isInside = true
    }
    return !isInside
  }

  /** The marks on the game's small map, the nearest first. */
  private fun marks(m: GuestMemory, map: Int, x: Float, z: Float, f: GamePanelFrame) {
    // How many metres it reaches: from high above the ground more than from the street, and in a fight less.
    val reach = 1 / m.f32(map + SCALE)
    val highest = m.f32(map + HIGHEST)
    val marks = ArrayList<Mark>()
    val first = m.pointer(map + MARKS)
    val last = m.pointer(map + MARKS + 4)
    for (at in (if (first == 0) last else first) until minOf(last, first + 256 * 4) step 4) {
      val mark = m.pointer(at)
      if (mark == 0 || m.u8(mark + MARK_FLAGS) == 0 || m.u8(mark + MARK_FLAGS + 3) != 0 || m.f32(mark + PLACE_OF_MARK + 4) > highest) continue
      val color = when (m.i32(mark + MARK_KIND)) {
        0 -> 0x3cb43c // somebody who needs him
        2 -> 0xd23b3b // an enemy
        3 -> 0xe6d040
        10 -> continue // the player himself
        else -> 0xbebebe
      }
      val toX = m.f32(mark + PLACE_OF_MARK)
      val toZ = m.f32(mark + PLACE_OF_MARK + 8)
      if (eastOf(toZ) !in -32767f..32767f || northOf(toX) !in -32767f..32767f) continue
      val away = hypot(toX - x, toZ - z)
      // Most wait on the rim while they are farther away.
      val waits = m.u8(mark + MARK_FLAGS + 2) != 0
      if (!waits && away >= reach) continue
      val place = eastOf(toZ).roundToInt() shl 16 or (northOf(toX).roundToInt() and 0xffff)
      marks += Mark(away, place, color shl 8 or Marker.PLAIN or if (waits) 0 else Marker.NEAR)
    }
    marks.sortBy { it.away }
    f[Field.Nearby] = minOf(marks.size, SpiderMan2Gauges.MARKERS)
    for (i in 0 until f[Field.Nearby]) {
      f.values[Field.Points.ordinal + i * Marker.SIZE] = marks[i].place
      f.values[Field.Points.ordinal + i * Marker.SIZE + 1] = marks[i].look
    }
  }

  /** The gauge of the slow motion, which is one of the things that the hero has with him. In thousandths. */
  private fun reflexes(m: GuestMemory, things: Int): Int {
    val first = if (things == 0) 0 else m.pointer(things + 4)
    val last = if (things == 0) 0 else m.pointer(things + 8)
    if (first == 0) return 0
    for (at in first until minOf(last, first + 64 * 4) step 4) {
      val thing = m.pointer(at)
      if (thing == 0 || !m.text(thing + THING_NAME, "SPIDERMANX")) continue
      val gauge = thing + REFLEXES
      val level = m.i32(gauge + LEVEL)
      val part = if (level in 0..2) m.f32(gauge + NOW) / m.f32(gauge + MOST + 4 * level) else 0f
      return if (part in 0f..1.01f) (part * 1000).roundToInt() else 0
    }
    return 0
  }

  /** The picture that the parts of the gauge are cut out of. */
  private fun sheet(m: GuestMemory, gauges: Int): GuestPicture? {
    val element = m.pointer(gauges + 8)
    val picture = if (element == 0) 0 else m.pointer(element + PICTURE)
    val direct3d = if (picture == 0 || !m.text(picture + PICTURE_NAME, "i_igo_gauge")) 0 else m.pointer(picture + DIRECT3D)
    return if (direct3d == 0) null else GuestTexture.read(m, direct3d)
  }

  internal companion object {
    const val DISPLAY = 0x4f682c
    const val MENUS = 0x4f6830
    const val WORLD = 0x4f6bf8
    const val GAME = 0x500be0
    const val CHEATS = 0x5011a0

    // Of the display its parts, and of a part whether it is on.
    const val GAUGES = 4
    const val MAP = 0x10
    const val BANNER = 0x34
    const val GAUGES_KIND = 0x46e410
    const val MAP_KIND = 0x46f088
    const val IS_ON = 4
    const val IS_TITLE = 0x2c
    const val OPEN_MENU = 0x18

    // Of the game.
    const val IS_SCENE = 0x1e6
    const val STORY = 0x120
    const val HAS_MAP = 0x3af
    const val MAP_CHEAT = 4 + 0x83

    // Of the world: its regions, and the hero.
    const val REGIONS = 0x1a8
    const val REGION_COUNT = 0xc
    const val REGION_FLAGS = 0x60
    const val IS_INSIDE = 0x80
    const val BOX = 0x70
    const val MIDDLE = 4
    const val HALF = 0x18
    const val HERO = 0x1ac

    // Of the hero.
    const val BODY = 0x30
    const val AHEAD = 0x20
    const val PLACE = 0x30
    const val ACTOR = 0x90
    const val LIFE = 0x94
    const val HEALTH = 0x178 // and the least and the most
    const val LEGS = 0x44
    const val JUMP_LEAST = 0x754
    const val JUMP_HELD = 0x15b8
    const val JUMP_FLAGS = 0x15c6
    const val THINGS = 0x48
    const val THING_NAME = 0x20
    const val REFLEXES = 0x528
    const val MOST = 0x1c
    const val LEVEL = 0x28
    const val NOW = 0x34

    // Of the map, and of a mark on it: whether it is there, whether it waits on the rim, and whether it is hidden are bytes.
    const val MARKS = 0xc
    const val SCALE = 0xbc
    const val HIGHEST = 0xc0
    const val PLACE_OF_MARK = 0x10
    const val MARK_KIND = 0x1c
    const val MARK_FLAGS = 0x20

    // Of what draws a part of the gauge.
    const val PICTURE = 0x130
    const val DIRECT3D = 0x24
    const val PICTURE_NAME = 0x50

    /** Metres to decimetres on the map. North is -x and east is +z in the game. */
    fun eastOf(z: Float) = (z - SpiderMan2Map.MIDDLE_Z) * 10
    fun northOf(x: Float) = (SpiderMan2Map.MIDDLE_X - x) * 10
  }
}
