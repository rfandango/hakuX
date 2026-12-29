// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/UltimateSpiderMan.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and when the
// game has its display are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Ultimate Spider-Man. */
internal class UltimateSpiderManReader : GameReader {
  /** Everybody with a gauge, by the picture in it. Their numbers go to the panel, where 0 is nobody. */
  private enum class Person {
    Nobody, Peter, SpiderMan, Venom, Beetle, Carnage, Wolverine, Rhino, Sable, Goblin, Shocker, ElectroWithoutSuit, Electro,
  }

  /** A gauge that is shown. The health is in thousandths. */
  private class Gauge(val who: Person, val health: Int, val weak: Boolean)

  private class Mark(val away: Float, val at: Int, val place: Int)

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = m.pointer(DISPLAY)
    val map = if (display == 0) 0 else m.pointer(display + MAP)
    val menus = m.pointer(MENUS)
    val world = m.pointer(WORLD)
    val game = m.pointer(GAME)
    if (map == 0 || m.i32(map) != MAP_KIND || menus == 0 || world == 0 || game == 0) return false
    // The game draws no gauges on its title, in a scene, while it loads, and in its menus.
    if (m.u8(game + IS_PLAYED) == 0 || m.u8(game + IS_PAUSED) != 0 || m.u8(game + IS_BARE) != 0) return false
    if (m.u8(world + IS_SCENE) != 0 || m.i32(menus + OPEN_MENU) >= 0) return false

    val hero = m.pointer(world + HERO)
    val body = if (hero == 0) 0 else m.pointer(hero + BODY)
    val own = gauge(m, display + OWN, HEROES)
    if (body == 0 || own == null) return false
    f[Field.Capacity] = 1000
    f[Field.Health] = own.health
    f[Field.Face] = own.who.ordinal
    f[Field.Weak] = if (own.weak) 1 else 0
    gauge(m, display + FOE, FOES)?.let {
      f[Field.Foe] = it.who.ordinal
      f[Field.FoeHealth] = it.health
      f[Field.FoeCapacity] = 1000
    }
    gauge(m, display + PARTNER, PARTNERS)?.let {
      f[Field.Partner] = it.who.ordinal
      f[Field.PartnerHealth] = it.health
      f[Field.PartnerCapacity] = 1000
    }

    val east = eastOf(m.f32(body + PLACE))
    val north = northOf(m.f32(body + PLACE + 8))
    val facing = atan2(-m.f32(body + AHEAD), -m.f32(body + AHEAD + 8)) * 180 / PI.toFloat()
    if (east !in ON_MAP || north !in ON_MAP || facing.isNaN()) return false
    f[Field.East] = east.roundToInt()
    f[Field.North] = north.roundToInt()
    f[Field.Facing] = facing.roundToInt()
    // The game takes its map away in some missions, and in the regions inside of buildings.
    val region = m.pointer(hero + REGION)
    val hasMap = m.u8(map + IS_MAP_SHOWN) != 0 && (region == 0 || m.i32(region + REGION_FLAGS) and WITHOUT_MAP == 0)
    f[Field.Indoors] = if (hasMap) 0 else 1
    if (hasMap) marks(m, map, body + PLACE, f)
    return true
  }

  /** The gauge at [part] of the display, or null while it is not shown. Each kind of gauge has a list of [looks]. */
  private fun gauge(m: GuestMemory, part: Int, looks: Array<Person>): Gauge? {
    val gauge = m.pointer(part)
    if (gauge == 0 || m.u8(gauge + IS_SHOWN) == 0) return null
    val who = looks.getOrNull(m.i32(gauge + LOOK)) ?: return null
    // It knows its owner by a number, of which the lowest bits are the place in a list.
    val number = m.i32(gauge + OWNER)
    val list = m.pointer(ACTORS)
    val row = list + (number and 0x3fff) * 8
    if (number == 0 || list == 0 || m.i32(row + 4) != number) return null
    val owner = m.pointer(row)
    val life = if (owner == 0) 0 else m.pointer(owner + LIFE)
    if (life == 0) return null
    val least = m.f32(life + HEALTH + 4)
    val most = m.f32(life + HEALTH + 8)
    val part = (m.f32(life + HEALTH) - least) / (most - least)
    if (!(most > least) || part !in -1000f..1.01f) return null
    // The yellow level takes the green one's place while he loses health by himself.
    val yellow = m.pointer(gauge + YELLOW)
    return Gauge(who, (part.coerceIn(0f, 1f) * 1000).roundToInt(), yellow != 0 && m.u8(yellow + LEVEL_FLAGS) and 4 != 0)
  }

  /** The marks on the game's small map, the nearest first. */
  private fun marks(m: GuestMemory, map: Int, from: Int, f: GamePanelFrame) {
    val marks = ArrayList<Mark>()
    val first = m.pointer(map + MARKS)
    val last = m.pointer(map + MARKS + 4)
    for (at in (if (first == 0) last else first) until minOf(last, first + 256 * 4) step 4) {
      val mark = m.pointer(at)
      if (mark == 0 || m.u8(mark + MARK_FLAGS) == 0) continue
      val east = eastOf(m.f32(mark + MARK_PLACE))
      val north = northOf(m.f32(mark + MARK_PLACE + 8))
      val away = sqrt((0..8 step 4).map { m.f32(mark + MARK_PLACE + it) - m.f32(from + it) }.sumOf { (it * it).toDouble() }).toFloat()
      if (east in ON_MAP && north in ON_MAP && !away.isNaN()) marks += Mark(away, mark, GamePanelFrame.point(east, north))
    }
    marks.sortBy { it.away }
    // The game takes this many with the player's own, and more only when they are near. The far ones wait on the map's edge.
    val highest = m.f32(map + HIGHEST)
    var used = 0
    for ((i, mark) in marks.withIndex()) {
      if (used == UltimateSpiderManGauges.MARKERS || i >= MOST_MARKS && mark.away > CLOSE) break
      val kind = m.i32(mark.at + MARK_KIND)
      if (kind !in 1 until COLORS.size || m.u8(mark.at + MARK_FLAGS + 2) != 0 || m.f32(mark.at + MARK_PLACE + 4) > highest) continue
      f.values[Field.Points.ordinal + used * Marker.SIZE] = mark.place
      f.values[Field.Points.ordinal + used * Marker.SIZE + 1] = COLORS[kind] shl 8 or Marker.PLAIN
      used++
    }
    f[Field.Nearby] = used
  }

  internal companion object {
    const val DISPLAY = 0x4e1ff8
    const val MENUS = 0x4e1ffc
    const val ACTORS = 0x5073fc
    const val WORLD = 0x507490
    const val GAME = 0x507844

    // Of the display its parts, and of the menus the number of the open one.
    const val MAP = 4
    const val FOE = 8
    const val OWN = 0xc
    const val PARTNER = 0x10
    const val MAP_KIND = 0x4784e4
    const val OPEN_MENU = 0xc

    // Of the game: it is past its title, and it draws nothing over its picture for now.
    const val IS_BARE = 0x15e
    const val IS_PLAYED = 0x168
    const val IS_PAUSED = 0x16c

    // Of the world.
    const val HERO = 0x230
    const val IS_SCENE = 0x3a8

    // Of somebody.
    const val BODY = 0x14
    const val AHEAD = 0x20
    const val PLACE = 0x30
    const val REGION = 0x48
    const val REGION_FLAGS = 0x50
    const val WITHOUT_MAP = 0x40100
    const val LIFE = 0x68
    const val HEALTH = 0x200 // and the least and the most

    // Of a gauge.
    const val OWNER = 0x30
    const val LOOK = 0x38
    const val YELLOW = 0x44
    const val LEVEL_FLAGS = 0x10
    const val IS_SHOWN = 0x54

    // Of the map, and of a mark on it: whether it is there, whether the map drew it, and whether it is hidden are bytes.
    const val MARKS = 0x368
    const val IS_MAP_SHOWN = 0x3a8
    const val HIGHEST = 0x3ac
    const val MARK_PLACE = 0x14
    const val MARK_KIND = 0x20
    const val MARK_FLAGS = 0x24
    const val MOST_MARKS = 11
    const val CLOSE = 200f

    private val HEROES =
      arrayOf(Person.SpiderMan, Person.SpiderMan, Person.SpiderMan, Person.SpiderMan, Person.Venom, Person.Peter)
    private val FOES = arrayOf(
      Person.SpiderMan, Person.Venom, Person.Beetle, Person.Carnage, Person.Wolverine, Person.Rhino, Person.Sable, Person.Goblin,
      Person.Shocker, Person.ElectroWithoutSuit, Person.Electro, Person.Nobody, // the last one was not finished
    )
    private val PARTNERS = arrayOf(Person.Sable, Person.SpiderMan, Person.Wolverine)

    /** The colours of the marks on the game's small map by their kind. The first is the player's own. */
    private val COLORS = intArrayOf(
      0x527ab7, 0xe6d03f, 0x962826, 0x6d31c7, 0x6d31c7, 0xe589eb, 0xc936a8, 0xd9ed6c, 0xefd841, 0x60571a,
      0x74c5c4, 0xe57918, 0xe57918, 0x24dd26, 0x24dd26, 0xd53b3b, 0xd53b3b, 0x20d2ce, 0x20d2ce, 0xd1baba,
    )

    private val ON_MAP = -32767f..32767f

    /** Metres to decimetres on the map. North is -z and east is -x in the game. */
    fun eastOf(x: Float) = (UltimateSpiderManCity.MIDDLE_X - x) * 10
    fun northOf(z: Float) = (UltimateSpiderManCity.MIDDLE_Z - z) * 10
  }
}
