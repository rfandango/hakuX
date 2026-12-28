// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/Godfather.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), and where is the Xbox version's.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/** The Godfather, by the executable of the French disc. Its texts and all that has a name come from its own display. */
internal class GodfatherReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = m.pointer(DISPLAY)
    val player = player(m)
    if (display == 0 || player == 0) return false
    val root = m.pointer(display + ROOT)
    val gauges = m.pointer(display + GAUGES)
    val map = m.pointer(display + SMALL_MAP)
    val health = m.pointer(display + HEALTH_BAR)
    val healing = m.pointer(display + HEALING_BAR)
    val way = m.pointer(player + WAY)
    val wallet = m.pointer(WALLET)
    val families = m.pointer(FAMILIES)
    val hoods = m.pointer(NEIGHBORHOODS)
    if (listOf(root, gauges, map, health, healing, way, wallet, families, hoods).any { it == 0 }) return false
    // Nothing in films, in the game's menu, and while it loads.
    if (m.i32(display + HIDDEN) != 0 || m.i32(display + PAUSED) != 0 || !isThere(m, root)) return false
    val corner = part(m, gauges, "hudcontrol_minimap")
    if (corner == 0) return false

    // The script of a mission takes his gauges away.
    f[Field.Shown] = if (isThere(m, part(m, gauges, "hudcontrol_playerhealth"))) GodfatherGauges.GAUGES_SHOWN else 0
    val most = m.i32(health + BAR_FULL)
    val left = m.i32(health + BAR_VALUE)
    if (most !in 1..100000 || left !in 0..most) return false
    f[Field.Capacity] = most
    f[Field.Health] = left
    f[Field.Healing] = m.i32(healing + BAR_VALUE).coerceIn(left, most)
    f[Field.Money] = m.i32(wallet + MONEY)

    // The number of stripes on his shield. The highest rank has as many as the one before it.
    f[Field.Rank] = m.i32(player + STRIPES).coerceIn(0, 5) + if (statistic(m, WHOLE_CITY) > 0) 1 else 0
    val level = statistic(m, LEVEL)
    f[Field.Level] = if (level >= 0 && level < 1000) level.toInt() else 0
    val from = pointsFor(m, level - 1)
    val to = pointsFor(m, level)
    f[Field.Progress] = if (to > from) (((statistic(m, RESPECT) - from) / (to - from)).coerceIn(0f, 1f) * 1000).toInt() else 1000

    // His place on the map, in sixteenths of its pixels.
    val x = m.f32(map + HERE)
    val z = m.f32(map + HERE + 8)
    if (!(abs(x) < 10000 && abs(z) < 10000)) return false
    f[Field.East] = ((x * MAP_SCALE + MAP_X) * 16).toInt()
    f[Field.North] = ((z * MAP_SCALE + MAP_Y) * 16).toInt()
    val right = m.f32(way + 0x30)
    val down = m.f32(way + 0x38)
    f[Field.Facing] = if (right.isFinite() && down.isFinite()) (atan2(right, -down) * 180 / PI.toFloat()).roundToInt() else 0
    f[Field.Room] = m.i32(hoods + HOOD).takeIf { it in 0 until HOODS } ?: -1

    // What the police think of him has five signs beside the small map, and there is a bar while they are after him.
    f[Field.Heat] = (1..5).count { isThere(m, part(m, corner, "CrimewatchLevel$it")) }
    val chase = part(m, corner, "pursuit_meter")
    val full = if (isThere(m, chase)) m.i32(chase + BAR_FULL) else 0
    f[Field.Chase] = if (full > 0) (m.i32(chase + BAR_VALUE).coerceAtLeast(0) * 1000L / full).coerceAtMost(1000).toInt() else -1
    f[Field.Indoors] = if (isThere(m, part(m, corner, "Venue_Name"))) 1 else 0

    for (i in 0 until FAMILY_COUNT) {
      val family = families + FAMILY_FIRST + i * FAMILY_SIZE
      val hatred = m.f32(family)
      val stage = (0 until 4).takeWhile { hatred >= m.f32(families + FAMILY_LIMITS + it * 4) }.size
      f.values[Field.Points.ordinal + i] = stage or if (m.f32(family + AT_WAR) > 0) 1 shl 8 else 0
    }
    arms(m, f, display, player)

    var marks = 0
    val fixed = ArrayList<Int>()
    marks(m, map) { moving, place, cut, color ->
      if (!moving) {
        fixed += listOf(place, cut, color)
      } else if (marks < GodfatherGauges.MARKS) {
        val at = Field.Points.ordinal + GodfatherGauges.MARKS_AT + marks++ * 3
        f.values[at] = place
        f.values[at + 1] = cut
        f.values[at + 2] = color
      }
    }
    f[Field.Nearby] = marks
    f.places = fixed.toIntArray()
    f.lines = texts(m, display, player, corner)
    f[Field.Words] = (f.lines.hashCode() * 31 + fixed.hashCode()) or 1
    return true
  }

  /** What he carries: for each place its sign, how many there are, whether it is a gun, and that there is something. */
  private fun arms(m: GuestMemory, f: GamePanelFrame, display: Int, player: Int) {
    f[Field.Held] = m.u8(display + WEAPON)
    f[Field.Clip] = m.i32(display + ROUNDS).coerceIn(0, 99)
    f[Field.Reserve] = m.i32(display + SPARE).coerceIn(0, 999)
    f[Field.Selected] = -1
    for (place in 0 until GodfatherGauges.WEAPONS) {
      val weapon = weapon(m, player, place)
      if (weapon == 0) continue
      val number = m.u8(weapon + NUMBER)
      val store = m.pointer(weapon + STORE)
      val kind = m.i32(weapon + KIND)
      val gun = m.u8(weapon + IS_GUN) == 1
      val count = if (gun && store != 0 && kind in 0 until 8) m.i32(weapon + IN_CLIP) + m.i32(store + kind * 4)
      else m.i32(player + CARRIED + COUNT + place * CARRIED_SIZE)
      f.values[Field.Points.ordinal + GodfatherGauges.CARRIED_AT + place] =
        number or (count.coerceIn(0, 0xffff) shl 8) or (if (gun) 1 shl 24 else 0) or (1 shl 25)
      if (number != 0 && number == f[Field.Held]) f[Field.Selected] = place
    }
  }

  /** The marks of the small map: whether each is bound to somebody, its place in sixteenths of the map's pixels, its picture and its colour. */
  private inline fun marks(m: GuestMemory, map: Int, take: (moving: Boolean, place: Int, cut: Int, color: Int) -> Unit) {
    // The last one is the player.
    for (at in map + MARKS until map + MARKS + (MARK_COUNT - 1) * MARK_SIZE step MARK_SIZE) {
      val kind = if (m.u8(at + MARK_ON) and 1 != 0) m.pointer(at + MARK_KIND) else 0
      if (kind == 0) continue
      val x = m.f32(at + MARK_PLACE) * MAP_SCALE + MAP_X
      val y = m.f32(at + MARK_PLACE + 8) * MAP_SCALE + MAP_Y
      if (!(x >= 0 && x < GodfatherGauges.MAP_WIDTH && y >= 0 && y < GodfatherGauges.MAP_HEIGHT)) continue
      var cut = 0
      for (n in 0 until 4) {
        val part = m.f32(kind + KIND_CUT + n * 4) * 256
        cut = cut shl 8 or if (part >= 0 && part < 256) (part + .5f).toInt().coerceAtMost(255) else 0
      }
      val color = m.i32(kind + KIND_COLOR) // red is the lowest
      take(
        m.i32(kind + KIND_FLAGS) and BOUND != 0, (x * 16).toInt() shl 16 or (y * 16).toInt(), cut,
        color and 0xff00ff00.toInt() or (color and 0xff shl 16) or (color shr 16 and 0xff),
      )
    }
  }

  /** The place and the floor or the other street, the weapon in his hands, the time, a name for each weapon, and what there is to do. */
  private fun texts(m: GuestMemory, display: Int, player: Int, corner: Int): List<String> {
    // The texts of the small map stay in memory when they are no longer on the screen.
    fun shown(name: String, at: Int, other: String, atOther: Int) = when {
      isThere(m, part(m, corner, name)) -> words(m, display + at)
      isThere(m, part(m, corner, other)) -> words(m, display + atOther)
      else -> ""
    }
    val lines = arrayListOf(
      shown("Venue_Name", PLACE, "On_Street", STREET), shown("Current_Floor", FLOOR, "Cross_Street", CROSSING),
      words(m, display + WEAPON_NAME), words(m, display + TIME),
    )
    for (place in 0 until GodfatherGauges.WEAPONS) lines += weapon(m, player, place).let { if (it == 0) "" else words(m, it + NAME) }
    val missions = m.pointer(MISSIONS)
    if (missions == 0) return lines
    // A sign for whether it is done, and the text.
    val list = m.i32(missions + GOAL_LIST) and 1
    for (i in 0 until m.u16(missions + GOAL_COUNTS + list * 2).coerceAtMost(8)) {
      val goal = missions + GOALS[list] + i * GOAL_SIZE
      lines += (if (m.u16(goal + GOAL_FLAGS) and 8 != 0) "+" else "-") + words(m, goal)
    }
    return lines
  }

  /** A text of the game: where it is, and how long. Its colours and buttons are in it as words in brackets, which are left out. */
  private fun words(m: GuestMemory, at: Int): String {
    val from = m.i32(at)
    if (from == 0) return ""
    val text = StringBuilder()
    var coded = false
    for (i in 0 until m.u16(at + 4).coerceAtMost(255)) {
      val c = m.u8(from + i)
      if (c == 0) break
      if (coded || c == '['.code) coded = c != ']'.code
      // A space that no line ends at is a low line.
      else text.append(if (c < 0x20 || c == '_'.code || c == 0xa0) ' ' else c.toChar())
    }
    return text.trim().replace(SPACES, " ")
  }

  private fun player(m: GuestMemory): Int = whole(m, m.pointer(m.pointer(PLAYERS) + 4), PLAYER_INSIDE)

  private fun weapon(m: GuestMemory, player: Int, place: Int): Int = whole(m, player + CARRIED + place * CARRIED_SIZE, WEAPON_INSIDE)

  /** An object that is known by a place inside it, or 0. */
  private fun whole(m: GuestMemory, at: Int, inside: Int): Int = m.pointer(at).let { if (it == 0) 0 else it - inside }

  /** The part of the display with this name in another one, or 0. */
  private fun part(m: GuestMemory, whole: Int, name: String): Int {
    var part = m.pointer(whole + PART_FIRST)
    for (i in 0 until 64) {
      if (part == 0) break
      if (m.text(m.i32(part + PART_NAME), name)) return part
      part = m.pointer(part + PART_NEXT)
    }
    return 0
  }

  /** Each part is drawn with all that is in it when it has this flag. */
  private fun isThere(m: GuestMemory, part: Int) = part != 0 && m.i32(part + PART_FLAGS) and 1 != 0

  private fun table(m: GuestMemory) = m.pointer(m.pointer(STATISTICS) + 0x28)

  /** A number of the game's table of them, which is sorted by their keys. */
  private fun statistic(m: GuestMemory, key: Int): Float {
    val table = table(m)
    val rows = m.pointer(table + 0x20)
    var low = 0
    var high = if (rows == 0) 0 else m.i32(table + 8).coerceIn(0, 1000)
    while (low < high) {
      val middle = (low + high) / 2
      val found = m.i32(rows + middle * 0x14)
      if (found == key) return m.f32(rows + middle * 0x14 + 8)
      if (found.toUInt() < key.toUInt()) low = middle + 1 else high = middle
    }
    return 0f
  }

  /** How many points a level takes. The game has a line of steps for it. */
  private fun pointsFor(m: GuestMemory, level: Float): Float {
    val table = table(m)
    val rows = m.pointer(table + 0x1c)
    for (i in 0 until if (rows == 0) 0 else m.i32(table + 4).coerceIn(0, 200)) {
      if (m.i32(rows + i * 12) != LEVEL_LINE) continue
      val line = m.pointer(rows + i * 12 + 8)
      val step = (0 until m.i32(rows + i * 12 + 4).coerceIn(0, 200)).lastOrNull { m.f32(line + it * 8) <= level } ?: 0
      return m.f32(line + step * 8 + 4)
    }
    return 0f
  }

  companion object {
    // Pointers to what there is one of.
    const val DISPLAY = 0x5cba04
    const val PLAYERS = 0x5cbc7c
    const val WALLET = 0x5cbcd4
    const val STATISTICS = 0x5cbaf4
    const val FAMILIES = 0x5cbdb4
    const val NEIGHBORHOODS = 0x5cbcdc
    const val MISSIONS = 0x5cbcd8

    // The game's display: why it is away, its texts, and some of its parts.
    const val HIDDEN = 0x74
    const val PAUSED = 0x78
    const val WEAPON_NAME = 0x88
    const val WEAPON = 0x95
    const val ROUNDS = 0xa0
    const val SPARE = 0xa8
    const val TIME = 0x10c
    const val STREET = 0x1a4
    const val CROSSING = 0x1ac
    const val PLACE = 0x1b4
    const val FLOOR = 0x1bc
    const val ROOT = 0x3d8
    const val GAUGES = 0x3dc
    const val SMALL_MAP = 0x3e0
    const val HEALTH_BAR = 0x3e8
    const val HEALING_BAR = 0x3ec

    // It is a tree of parts with names.
    const val PART_NAME = 8
    const val PART_FIRST = 0x18
    const val PART_NEXT = 0x1c
    const val PART_FLAGS = 0x20
    const val BAR_FULL = 0x5c
    const val BAR_VALUE = 0x60

    // The small map: what it marks, and where it has him.
    const val MARKS = 0x2c
    const val MARK_COUNT = 128
    const val MARK_SIZE = 0x2c
    const val MARK_PLACE = 0x18
    const val MARK_KIND = 0x24
    const val MARK_ON = 0x28
    const val HERE = 0x16e4
    const val KIND_CUT = 0xc
    const val KIND_FLAGS = 0x28
    const val KIND_COLOR = 0x2c
    const val BOUND = 2
    const val MAP_SCALE = .3392f
    const val MAP_X = 1241.48096f
    const val MAP_Y = 995.125f

    // The player, who is known by a place inside.
    const val PLAYER_INSIDE = 0x13e0
    const val WAY = 0x64
    const val STRIPES = 0x1134
    const val CARRIED = 0x1604
    const val CARRIED_SIZE = 0x14
    const val COUNT = 8

    // A weapon, too.
    const val WEAPON_INSIDE = 0x38
    const val IS_GUN = 0xd0
    const val NUMBER = 0xd5
    const val NAME = 0xd8
    const val STORE = 0x1c0
    const val IN_CLIP = 0x1d8
    const val KIND = 0x1e4

    const val MONEY = 0x1c
    const val HOOD = 0x3d0
    private const val HOODS = 11
    const val FAMILY_COUNT = 5
    const val FAMILY_LIMITS = 0x10
    const val FAMILY_FIRST = 0x60
    const val FAMILY_SIZE = 0x18
    const val AT_WAR = 0xc

    val GOALS = intArrayOf(0x28, 0x668)
    const val GOAL_SIZE = 0x40
    const val GOAL_FLAGS = 0x14
    const val GOAL_COUNTS = 0xc90
    const val GOAL_LIST = 0xca0

    // The keys of the game's statistics.
    const val LEVEL = 0xc96ba6eb.toInt()
    const val RESPECT = 0x2ee9cb06
    const val LEVEL_LINE = 0x7394b51c
    const val WHOLE_CITY = 0x41b35eff

    private val SPACES = Regex(" {2,}")
  }
}
