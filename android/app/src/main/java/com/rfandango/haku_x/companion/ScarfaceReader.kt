// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/Scarface.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and the places in
// the game's objects are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Scarface: The World Is Yours, by the executable of the disc for the USA and Europe. */
internal class ScarfaceReader : GameReader {
  /** The map of the last reading, which stays until the game has another one ready. */
  private var scene = 0

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val player = m.pointer(PLAYER)
    val values = Values(m)
    val display = Display(m)
    if (player == 0 || m.i32(player) != CHARACTER || !values.found || display.dialog == 0) return false
    // Something is loaded, or a message is in the way.
    if (display.shows(display.dialog) || display.shows(display.loading)) return false

    // The game has its own map on the whole screen when one of the two is not 0, or on its way there.
    val hasMap = display.shows(display.map)
    if (hasMap && (m.i32(display.map + LARGE_MAP) != 0 || m.i32(display.map + LARGE_MAP + 4) != 0)) return false
    f[Field.Raging] = values.whole(IN_RAGE, 1)
    // In a rage it takes its whole display away, but this is when he can see how long it lasts.
    f[Field.Shown] = display.shown() or if (f[Field.Raging] == 1) ScarfaceGauges.HEALTH or ScarfaceGauges.BALLS else 0
    // In films the game has none of these.
    if (f[Field.Shown] and (ScarfaceGauges.MAP or ScarfaceGauges.HEALTH or ScarfaceGauges.BALLS) == 0) return false

    // The frame around the map shows how much the police have seen of him, and once they come, how long they have been after
    // him. It has a track of its own for that, from 0 to 100 and on to 200.
    if (hasMap && display.shows(display.frame)) {
      val track = m.pointer(display.frame + TRACK)
      if (track != 0) {
        val seen = m.f32(track + TRACK_PLACE)
        if (m.i32(track) != TRACK_CLASS || !(seen in 0f..200f)) return false
        f[Field.Seen] = (seen * 10).roundToInt()
      }
    }

    f[Field.Health] = values.whole(HEALTH, MOST_HEALTH)
    f[Field.Capacity] = values.whole(HEALTH + 1, MOST_HEALTH)
    f[Field.Money] = values.whole(DIRTY_CASH, MOST_MONEY)
    f[Field.Bank] = values.whole(CLEAN_CASH, MOST_MONEY)
    f[Field.Drugs] = values.whole(PRODUCT, MOST_MONEY)
    f[Field.Balls] = values.part(BALLS)
    f[Field.CopHeat] = values.part(COP_HEAT)
    f[Field.GangHeat] = values.part(GANG_HEAT)
    if (NEEDED.any { f[it] < 0 } || f[Field.Capacity] < 1 || f[Field.Health] > f[Field.Capacity]) return false
    weapon(values, f)

    // In something that drives, floats or flies he faces the way it does.
    val vehicle = numbered(m, m.i32(player + HIS_VEHICLE))
    val kind = values.whole(VEHICLE_KIND, 5)
    if (vehicle != 0 && values.whole(IN_VEHICLE, 1) == 1 && kind > 0) {
      val condition = values.part(VEHICLE_HEALTH)
      val speed = speed(m, vehicle)
      if (condition < 0 || !(speed in 0f..2000f)) return false
      f[Field.Vehicle] = kind
      f[Field.Condition] = condition
      f[Field.Speed] = speed.roundToInt()
    }
    val turned = if (vehicle != 0) vehicle else player
    val x = m.f32(player + PLACE)
    val y = m.f32(player + PLACE + 4)
    val z = m.f32(player + PLACE + 8)
    val facing = atan2(m.f32(turned + FORWARD), m.f32(turned + FORWARD + 8)) * 180 / PI.toFloat()
    if (!(abs(x) <= WORLD && abs(z) <= WORLD && abs(facing) <= 180)) return false
    scene = scene(m, x, z)
    f[Field.Scene] = scene
    f[Field.Facing] = facing.roundToInt()
    // Without a map the places are counted from somewhere near.
    val view = ScarfaceMap.view(scene)
    val middleX = view?.x ?: ((x / 1000).roundToInt() * 1000f)
    val middleZ = view?.z ?: ((z / 1000).roundToInt() * 1000f)
    f[Field.East] = ((x - middleX) * 10).roundToInt()
    f[Field.North] = ((z - middleZ) * 10).roundToInt()
    if (hasMap) {
      if (!circles(m, display, middleX, middleZ, f)) return false
      marks(m, middleX, middleZ, x, y, z, f)
    }
    return true
  }

  /** What the player has in his hand, as the game shows it. */
  private fun weapon(values: Values, f: GamePanelFrame) {
    val held = max(values.whole(WEAPON, LAST_WEAPON), 0)
    val rounds = values.whole(ROUNDS, NO_COUNT - 1)
    val spare = values.whole(SPARE_ROUNDS, 99999)
    val counts = held > LAST_BLADE && rounds >= 0 && spare >= 0 && spare != NO_COUNT
    f[Field.Held] = held
    f[Field.Clip] = if (counts) rounds else -1
    f[Field.Reserve] = if (counts) min(spare, NO_COUNT) else -1
    f[Field.Magazine] = if (held in WITH_GRENADES) max(values.whole(GRENADES, 99), 0) else 0
  }

  /** How fast something drives, in kilometres an hour, or 0 while the game does not move it. */
  private fun speed(m: GuestMemory, vehicle: Int): Float {
    val body = m.pointer(vehicle + BODY)
    val motion = if (body != 0 && m.u8(body + BODY_MOVES) != 0) m.pointer(body + BODY_MOTION) else 0
    if (motion == 0) return 0f
    val (x, y, z) = List(3) { m.f32(motion + VELOCITY + it * 4) }
    return sqrt(x * x + y * y + z * z) * 3.6f
  }

  // ---- The numbers of the game's display ----

  /** What the display shows is in a table, where each number has a place that the game's scripts call by its name. */
  private class Values(private val m: GuestMemory) {
    private val table = m.pointer(VALUES).let { if (it == 0) 0 else m.pointer(it + 0x14) }
    val found get() = table != 0

    /** A number with a fraction, or NaN when it is not one. */
    private fun fraction(value: Int): Float {
      val entry = table + 4 + value * 8
      val at = m.pointer(entry)
      return if (at != 0 && m.u8(entry + 4) == 1) m.f32(at) else Float.NaN
    }

    /** A whole number from 0 to [most], or -1 when it is not one. */
    fun whole(value: Int, most: Int): Int {
      val entry = table + 4 + value * 8
      val at = m.pointer(entry)
      return if (at != 0 && m.u8(entry + 4) == 0) m.i32(at).takeIf { it in 0..most } ?: -1 else -1
    }

    /** A value as thousandths of the one after it, which is the most it can be, or -1 when they do not go together. */
    fun part(value: Int): Int {
      val most = fraction(value + 1)
      val part = fraction(value) / most
      return if (most > 0 && part in 0f..1.001f) (part * 1000).roundToInt().coerceAtMost(1000) else -1
    }
  }

  // ---- The parts of the game's display ----

  /**
   * Finds the parts of the display. Each has a class and a number that stands for its name. There are none of them in the pause
   * menu, in the front end and while something is loaded.
   */
  private class Display(private val m: GuestMemory) {
    private var health = 0
    private var balls = 0
    private var cops = 0
    private var gangs = 0
    private var weapon = 0
    private var dirty = 0
    private var clean = 0
    private var product = 0
    var map = 0
    var frame = 0
    var dialog = 0
    var loading = 0
    val circles = ArrayList<Int>()

    init {
      val display = m.pointer(DISPLAY)
      // The ones of the running game, and the ones that are always there.
      if (display != 0) for (list in intArrayOf(display + 8, display + 0x18)) {
        val first = m.pointer(list)
        val end = m.i32(list + 4)
        if (first != 0 && end - first in 0..MOST_PARTS * 4) for (at in first until end step 4) m.pointer(at).let { if (it != 0) note(it) }
      }
    }

    private fun note(part: Int) {
      val name = m.i32(part + 0xc)
      when (m.i32(part)) {
        HEALTH_PART -> health = part
        BALLS_PART -> balls = part
        HEAT_PART -> if (name == COPS_NAME) cops = part else gangs = part
        WEAPON_PART -> weapon = part
        MONEY_PART -> if (name == DIRTY_CASH_NAME) dirty = part else clean = part
        PRODUCT_PART -> product = part
        MAP_PART -> map = part
        CIRCLE_PART -> circles += part
        FRAME_PART -> frame = part
        DIALOG_PART -> dialog = part
        LOADING_PART -> loading = part
      }
    }

    /**
     * Whether the game has a part on its screen, or would have it there as soon as its number changes. Its health, for instance, is
     * faded out while it is full.
     */
    fun shows(part: Int): Boolean = part != 0 && m.u8(part + PART_FLAGS) and SHOWN == SHOWN

    /** The bits of [Field.Shown]. */
    fun shown(): Int {
      fun bit(part: Int, bit: Int) = if (shows(part)) bit else 0
      return bit(map, ScarfaceGauges.MAP) or bit(health, ScarfaceGauges.HEALTH) or bit(balls, ScarfaceGauges.BALLS) or
        bit(weapon, ScarfaceGauges.WEAPON) or bit(dirty, ScarfaceGauges.CASH) or bit(clean, ScarfaceGauges.BANK) or
        bit(product, ScarfaceGauges.DRUGS) or bit(cops, ScarfaceGauges.COPS) or bit(gangs, ScarfaceGauges.GANGS)
    }
  }

  // ---- The map ----

  /**
   * The map for a place in the world. The last one stays in the middle of the sea, and until the game has its own map of a building
   * ready.
   */
  private fun scene(m: GuestMemory, x: Float, z: Float): Int {
    val building = m.i32(REGION)
    if (building in 0 until TUTORIAL_REGION && ScarfaceMap.view(building * ScarfaceGauges.FLOORS) != null) {
      return floor(m, building).takeIf { it != 0 } ?: scene
    }
    if (x < CORNER) {
      // The first mission is in a corner of the world of its own.
      val there = building == TUTORIAL_REGION || m.i32(LOADED_REGIONS) == TUTORIAL_REGION || m.i32(LOADED_REGIONS + 4) == TUTORIAL_REGION
      return if (there) ScarfaceMap.TUTORIAL else 0
    }
    return if (z < if (scene == ScarfaceMap.ISLANDS) -3800 else -4600) ScarfaceMap.ISLANDS else ScarfaceMap.MIAMI
  }

  /** The floor of a building that the player is on, as the scene of its map, or 0 while the game has no map of it. */
  private fun floor(m: GuestMemory, region: Int): Int {
    if (m.i32(REGION_STATE) != READY) return 0
    // The game's list of its maps: the number of the region, a name, and for a region its maps, while they are in memory.
    val row = (0 until MAP_COUNT).map { MAPS + it * MAP_SIZE }.firstOrNull { m.i32(it) == region && m.i32(it + 8) == IS_REGION } ?: return 0
    val maps = m.pointer(row + 0x14)
    if (maps == 0 || m.u8(maps + 0x10) == 0) return 0
    val first = m.pointer(maps)
    val floors = (m.i32(maps + 4) - first) / FLOOR_SIZE
    if (first == 0 || floors !in 1..ScarfaceGauges.FLOORS) return 0
    for (floor in 0 until floors) {
      // The other floors are half transparent.
      val drawn = m.pointer(first + floor * FLOOR_SIZE)
      if (drawn != 0 && m.i32(drawn) == DRAWN && m.f32(drawn + FAINTNESS) == 0f) return region * ScarfaceGauges.FLOORS + floor
    }
    return 0
  }

  // ---- The marks on the map ----

  /**
   * The circles that the game draws red on its map: up to four areas that the police look for him in, which he has to get out of, and
   * up to eight around policemen outside of these. False when one of them cannot be right.
   */
  private fun circles(m: GuestMemory, display: Display, middleX: Float, middleZ: Float, f: GamePanelFrame): Boolean {
    for (circle in display.circles) {
      if (!display.shows(circle)) continue
      val x = m.f32(circle + CIRCLE)
      val z = m.f32(circle + CIRCLE + 8)
      val radius = m.f32(circle + CIRCLE + 12)
      if (!(abs(x) <= WORLD && abs(z) <= WORLD && radius in 0f..3000f)) return false
      val east = (x - middleX) * 10
      val north = (z - middleZ) * 10
      if (max(abs(east), abs(north)) > FARTHEST || f[Field.Circles] == MOST_CIRCLES) continue
      f[Field.Circles]++
      val at = Field.Points.ordinal + GamePanelFrame.POINT_COUNT - f[Field.Circles] * 2
      f.values[at] = GamePanelFrame.point(east, north)
      f.values[at + 1] = (radius * 10).roundToInt()
    }
    return true
  }

  private class Mark(val order: Float, val place: Int, val look: Int)

  /** Takes what the game has on its map, the marks that wait on its rim first and then the nearest first. */
  private fun marks(m: GuestMemory, middleX: Float, middleZ: Float, x: Float, y: Float, z: Float, f: GamePanelFrame) {
    val first = m.pointer(ICONS)
    val end = m.i32(ICONS + 4)
    if (m.pointer(ICONS_READY - 4) == 0 || m.u8(ICONS_READY) == 0 || first == 0 || end - first !in 0..MOST_ICONS * 4) return
    val marks = ArrayList<Mark>()
    for (at in first until end step 4) {
      val shown = m.pointer(at)
      val icon = if (shown != 0) m.pointer(shown) else 0
      if (icon == 0 || m.i32(icon) != ICON || m.pointer(shown + 4) == 0) continue
      val number = m.i32(icon + ICON_NUMBER)
      val of = numbered(m, m.i32(icon + ICON_OF))
      if (of == 0 || number !in FIRST_ICON..LAST_ICON) continue
      val flags = m.u8(icon + ICON_FLAGS)
      val waits = flags and WAITS_ON_RIM != 0
      val position = of + if (flags and IS_A_PLACE != 0) PLACE_OF_PLACE else PLACE
      val toX = m.f32(position)
      val toZ = m.f32(position + 8)
      if (!(abs(toX) <= WORLD && abs(toZ) <= WORLD)) continue

      // In decimetres from the middle. What lies beyond the numbers of a frame is brought in along the way to it.
      var east = (toX - middleX) * 10
      var north = (toZ - middleZ) * 10
      if (max(abs(east), abs(north)) > FARTHEST) {
        val fromEast = (x - middleX) * 10
        val fromNorth = (z - middleZ) * 10
        val room = FARTHEST - max(abs(fromEast), abs(fromNorth))
        if (!waits || !(room > 0)) continue
        val way = max(abs(east - fromEast), abs(north - fromNorth))
        east = fromEast + (east - fromEast) * room / way
        north = fromNorth + (north - fromNorth) * room / way
      }
      // The game has a sign for that only at some.
      val up = if (m.u8(shown + ICON_LEVEL) != 0) m.f32(position + 4) - y else 0f
      val level = if (up > LEVEL) ScarfaceGauges.ABOVE else if (up < -LEVEL) ScarfaceGauges.BELOW else 0
      marks += Mark(
        hypot(toX - x, toZ - z) + if (waits) 0f else 100000f, GamePanelFrame.point(east, north),
        level or (if (waits) 0 else Marker.NEAR) or number,
      )
    }
    marks.sortBy { it.order }
    f[Field.Nearby] = min(marks.size, ScarfaceGauges.MARKS)
    for (i in 0 until f[Field.Nearby]) {
      f.values[Field.Points.ordinal + i * Marker.SIZE] = marks[i].place
      f.values[Field.Points.ordinal + i * Marker.SIZE + 1] = marks[i].look
    }
  }

  /**
   * The game gives its objects a number each, which it keeps in place of a pointer because the object can go away. The number is
   * taken again only with other upper bits. 0 when the object is gone.
   */
  private fun numbered(m: GuestMemory, number: Int): Int {
    val place = number and 0x3fff
    val table = m.pointer(OBJECTS)
    if (number <= 0 || number > m.i32(OBJECTS + 8) || place >= MOST_OBJECTS || table == 0) return 0
    return if (m.i32(table + place * 8 + 4) == number) m.pointer(table + place * 8) else 0
  }

  internal companion object {
    // The game's classes, by the address of their tables of functions, which is the first word of every object.
    const val CHARACTER = 0x3b3fbc
    const val HEALTH_PART = 0x3bc124
    const val BALLS_PART = 0x3bbe9c
    const val HEAT_PART = 0x3bbfa4
    const val WEAPON_PART = 0x3c2dec
    const val MONEY_PART = 0x3bd7c4
    const val PRODUCT_PART = 0x3bd8c4
    const val MAP_PART = 0x3be6cc
    const val CIRCLE_PART = 0x3c2cec
    const val FRAME_PART = 0x3c2bc4
    const val DIALOG_PART = 0x3c307c
    const val LOADING_PART = 0x3bcde4
    const val TRACK_CLASS = 0x3da1bc
    const val ICON = 0x3bee24
    const val DRAWN = 0x39e7dc

    const val PLAYER = 0x48a9d8
    const val VALUES = 0x488758
    const val DISPLAY = 0x488818

    /** The table of the numbered objects, and 8 bytes on the last number. */
    const val OBJECTS = 0x4740dc
    const val MOST_OBJECTS = 6000

    // The numbers of the display. The most that a number can be is the one after it.
    const val CLEAN_CASH = 13
    const val DIRTY_CASH = 14
    const val PRODUCT = 18
    const val COP_HEAT = 32
    const val GANG_HEAT = 34
    const val HEALTH = 37
    const val VEHICLE_HEALTH = 39
    const val BALLS = 73
    const val IN_VEHICLE = 119
    const val VEHICLE_KIND = 120
    const val IN_RAGE = 121
    const val WEAPON = 124
    const val ROUNDS = 125
    const val SPARE_ROUNDS = 126
    const val GRENADES = 127
    const val MOST_MONEY = 999999999
    const val MOST_HEALTH = 100000

    /** None of these is there when it is below 0. */
    private val NEEDED = listOf(
      Field.Health, Field.Money, Field.Bank, Field.Drugs, Field.Balls, Field.CopHeat, Field.GangHeat, Field.Raging,
    )

    // Up to the last blade they need no rounds. Two of the rifles have a second barrel for grenades.
    const val LAST_BLADE = 5
    const val LAST_WEAPON = 26
    const val NO_COUNT = 999
    private val WITH_GRENADES = setOf(12, 14)

    // A part of the display.
    const val PART_FLAGS = 0x60
    const val SHOWN = 4 or 8 or 16 // loaded, running and visible
    const val MOST_PARTS = 128
    const val COPS_NAME = 0xae97cee8.toInt()
    const val DIRTY_CASH_NAME = 0xaccbfd21.toInt()
    const val LARGE_MAP = 0x98
    const val TRACK = 0x6c
    const val TRACK_PLACE = 0x28
    const val CIRCLE = 0x6c
    const val MOST_CIRCLES = 12

    // Something in the world. Where it is comes after the way it faces.
    const val FORWARD = 0x54
    const val PLACE = 0x64
    const val PLACE_OF_PLACE = 0x20
    const val HIS_VEHICLE = 0x378
    const val BODY = 0xc4
    const val BODY_MOVES = 0x44
    const val BODY_MOTION = 0x70
    const val VELOCITY = 0x4c

    /** In metres: nothing is farther from the middle of the world, and the first mission is in the west of this. */
    const val WORLD = 20000f
    const val CORNER = -7000f

    /** The region that the game has its map of, how far it is with that, and the regions in memory. */
    const val REGION = 0x4356e8
    const val REGION_STATE = 0x4356ec
    const val READY = 1
    const val LOADED_REGIONS = 0x48c8c0
    const val TUTORIAL_REGION = 23

    const val MAPS = 0x48c8e0
    const val MAP_COUNT = 57
    const val MAP_SIZE = 24
    const val IS_REGION = 25
    const val FLOOR_SIZE = 12
    const val FAINTNESS = 0x28

    // The marks on the map.
    const val ICONS = 0x48cf28
    const val ICONS_READY = 0x48cf1c
    const val MOST_ICONS = 256
    const val ICON_OF = 0x30
    const val ICON_NUMBER = 0x3c
    const val ICON_FLAGS = 0x45
    const val WAITS_ON_RIM = 1
    const val IS_A_PLACE = 8
    const val ICON_LEVEL = 0x1c
    const val FIRST_ICON = 2 // 1 is the N of the small map
    const val LAST_ICON = 28
    const val LEVEL = 3f

    /** In decimetres from the middle of a map: about the most that a frame has room for. */
    const val FARTHEST = 32000f
  }
}
