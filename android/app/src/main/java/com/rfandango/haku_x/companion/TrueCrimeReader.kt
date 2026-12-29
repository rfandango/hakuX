// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/TrueCrime.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and what the objects
// look like are those of the Xbox version, which has the places that stay in its memory.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/** True Crime: New York City. */
internal class TrueCrimeReader : GameReader {
  /** The marks that stay, two numbers for each: where it is on the map, and its icon. */
  private var places: IntArray? = null

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val player = m.pointer(PLAYER)
    val game = m.pointer(GAME)
    // The game has an object for its display only while it shows one: not in films, while it loads and in its menus.
    if (player == 0 || game == 0 || m.pointer(DISPLAY + IS_SHOWN) == 0) return false
    val health = m.pointer(player + HEALTH)
    val arms = m.pointer(player + ARMS)
    val body = m.pointer(player + BODY)
    if (health == 0) return false
    val most = m.f32(health + 8)
    val now = m.f32(health + 0x10)
    if (most !in 1f..100000f || now !in -100000f..100000f) return false

    f[Field.Capacity] = 1000
    f[Field.Health] = thousandths(now / most)
    f[Field.Stamina] = if (body == 0) 0 else thousandths(m.f32(body + STAMINA) / 100)
    career(m, game + CAREER, f)

    // The crime in each precinct, for which the map in the pause menu has four colours.
    for (i in 0 until PRECINCTS) {
      val crime = m.f32(CRIME + i * CRIME_SIZE)
      var color = 0
      while (color < 3 && !(crime <= m.f32(LIMITS + color * 4))) color++
      val half = if (i < 10) Field.TrueCrimeSouth else Field.TrueCrimeNorth
      f[half] = f[half] or (color shl i % 10 * 2)
    }

    // The game shows the car in place of him while he is in one. Each of its four sides can take a quarter.
    val vehicle = m.pointer(player + CARRIER)
    if (vehicle != 0 && m.u8(vehicle + KIND) == IS_VEHICLE) {
      val whole = m.f32(vehicle + WHOLE) / 4
      if (whole in .001f..100000f) {
        f[Field.Vehicle] = if (m.i32(vehicle + IS_BIKE) != 0) 2 else 1
        for ((i, side) in SIDES.withIndex()) {
          f[Field.TrueCrimeSides] = f[Field.TrueCrimeSides] or (thousandths(1 - m.f32(vehicle + side) / whole) / 4 shl i * 8)
        }
      }
    }

    // With nothing drawn the game shows the way he fights.
    var state = if (arms == 0) 0 else m.i32(arms + STATE)
    if (state == BETWEEN) state = m.i32(arms + STATE - 4)
    if (state == DRAWN) {
      val weapon = m.pointer(arms + HANDS)
      val right = Hand(m, weapon)
      val left = Hand(m, m.pointer(arms + HANDS + 4))
      f[Field.Held] = right.held
      f[Field.Clip] = right.rounds
      f[Field.Magazine] = right.room
      if (right.held > 0) text(m, weapon + NAME, f, TrueCrimeGauges.WEAPON, TrueCrimeGauges.WEAPON_SIZE)
      f[Field.TrueCrimeLeft] = left.held
      f[Field.TrueCrimeLeftClip] = left.rounds
      f[Field.TrueCrimeLeftRoom] = left.room
    }
    if (body != 0 && f[Field.Held] == 0 && f[Field.TrueCrimeLeft] == 0) {
      val kind = m.i32(body + STYLE)
      val way = if (kind < 6) kind else m.i32(body + OWN_STYLE)
      f[Field.TrueCrimeStance] = if (way in 0 until TrueCrimeGauges.WAYS) way + 1 else 0
    }

    // In a building he is where the building is.
    f[Field.Indoors] = if (m.u8(game + IS_INSIDE) != 0) 1 else 0
    val spot = Spot(m, player)
    val at = when {
      !spot.valid -> -1
      f[Field.Indoors] != 0 -> onMap(m.f32(game + BUILDING), m.f32(game + BUILDING + 8))
      else -> onMap(spot.x, spot.z)
    }
    f[Field.East] = if (at < 0) -1 else at shr 16
    f[Field.North] = if (at < 0) -1 else at and 0xffff
    f[Field.Facing] = if (f[Field.Indoors] != 0 || !spot.valid) 0 else spot.turned.roundToInt().mod(360)
    marks(m, game, f)
    if (places == null) places = places(m)
    f.places = places
    text(m, DISPLAY + TASK, f, TrueCrimeGauges.TASK, TrueCrimeGauges.TASK_SIZE)
    return true
  }

  /** He goes up a rank with points, and each has a number of them of its own. */
  private fun career(m: GuestMemory, career: Int, f: GamePanelFrame) {
    f[Field.Money] = m.i32(career + MONEY).coerceIn(-99999999, 99999999)
    f[Field.TrueCrimeGood] = m.i32(career + POINTS + 4).coerceIn(0, 999999)
    f[Field.TrueCrimeBad] = m.i32(career + POINTS + 8).coerceIn(0, 999999)
    f[Field.Rank] = m.i32(career + RANK).coerceIn(0, RANKS)
    if (f[Field.Rank] > 1) {
      val before = (f[Field.Rank] until RANKS).sumOf { m.f32(STEPS + it * 4).toDouble() }.toFloat()
      f[Field.Progress] = thousandths((m.i32(career + POINTS) - before) / m.f32(STEPS + (f[Field.Rank] - 1) * 4))
    }
    f[Field.Wanted] = thousandths(m.f32(career + COMPLAINTS) / 60) // those about him
  }

  /** What he holds in one hand: the number of its picture and 1, or 0, and how many rounds are in how much room. */
  private class Hand(m: GuestMemory, weapon: Int) {
    var held = 0
    var rounds = 0
    var room = 0

    init {
      val kind = if (weapon == 0) 0 else m.i32(weapon + WEAPON_KIND)
      val picture = if (weapon == 0) -1 else m.i32(weapon + PICTURE)
      if ((kind == GUN || kind == OTHER) && picture in 0 until PICTURES) {
        held = picture + 1
        room = (if (kind == GUN) m.i32(weapon + ROOM) else WEAR).coerceIn(0, 999)
        rounds = m.i32(weapon + if (kind == GUN) ROUNDS else ROUNDS - 4).coerceIn(0, room)
      }
    }
  }

  /** Where somebody or something is, and where it looks in degrees clockwise from north. Its place can be one in something else, such as a car. */
  private class Spot(m: GuestMemory, thing: Int) {
    val x: Float
    val z: Float
    val turned: Float
    val valid: Boolean

    init {
      fun three(at: Int) = FloatArray(3) { m.f32(at + it * 4) }
      var place = three(thing + PLACE)
      var ahead = three(thing + AXES + 0x20)
      var inside = m.pointer(thing + CARRIER)
      for (i in 0 until 4) {
        if (inside == 0) break
        val axes = List(3) { three(inside + AXES + it * 0x10) }
        val origin = three(inside + PLACE)
        val from = place
        val way = ahead
        place = FloatArray(3) { k -> origin[k] + (0..2).sumOf { (axes[it][k] * from[it]).toDouble() }.toFloat() }
        ahead = FloatArray(3) { k -> (0..2).sumOf { (axes[it][k] * way[it]).toDouble() }.toFloat() }
        inside = m.pointer(inside + CARRIER)
      }
      x = place[0]
      z = place[2]
      valid = x in -20000f..20000f && z in -20000f..20000f && ahead[0] in -2f..2f && ahead[2] in -2f..2f
      turned = if (valid) atan2(ahead[0], ahead[2]) * 180 / PI.toFloat() else 0f
    }
  }

  /** The marks that come and go, as in the pause menu. */
  private fun marks(m: GuestMemory, game: Int, f: GamePanelFrame) {
    fun add(icon: Int, x: Float, z: Float) {
      val at = onMap(x, z)
      if (at < 0 || f[Field.Nearby] == TrueCrimeGauges.MARKS) return
      f.values[Field.Points.ordinal + f[Field.Nearby] * 2] = at
      f.values[Field.Points.ordinal + f[Field.Nearby] * 2 + 1] = icon
      f[Field.Nearby]++
    }
    // The place that he has marked in the pause menu himself.
    if (m.u8(HAS_OWN) != 0) add(TrueCrimeGauges.OWN, m.f32(OWN), m.f32(OWN + 8))

    // A list with a last entry that has no next one and stands for nothing.
    val withoutCars = m.u8(game + WITHOUT_CARS) != 0 || m.u8(WITHOUT_CARS_NOW) != 0
    var node = m.pointer(DISPLAY + MARKS)
    for (i in 0 until 64) {
      val next = if (node == 0) 0 else m.pointer(node)
      if (next == 0) break
      val mark = m.pointer(node + 8)
      node = next
      val icon = if (mark == 0) -1 else ICONS.getOrElse(m.i32(mark + MARK_KIND) - 1) { -1 }
      if (icon < 0 || icon == CARS && withoutCars) continue
      // It goes with a person or a car, whose count of uses turns negative when there is none any more.
      val whose = m.pointer(mark)
      if (whose == 0) add(icon, m.f32(mark + MARK_PLACE), m.f32(mark + MARK_PLACE + 8))
      else if (m.i32(whose + USES) >= 0) Spot(m, whose).let { if (it.valid) add(icon, it.x, it.z) }
    }
    GOALS.getOrNull(m.i32(DISPLAY + GOAL))?.let { add(it, m.f32(DISPLAY + GOAL - 0x10), m.f32(DISPLAY + GOAL - 8)) }
  }

  /** The places that are always there, or null while the game has not loaded the stations of the subway. */
  private fun places(m: GuestMemory): IntArray? {
    val stations = m.i32(STATION_COUNT)
    if (stations !in 1..200) return null
    val all = ArrayList<Int>()
    for (i in 0 until stations) {
      val at = STATIONS + i * 0x30
      all += listOf(onMap(m.f32(at), m.f32(at + 8)), STATION)
    }
    for ((list, end, icon) in LISTS) {
      // How many there are comes after them.
      for (i in 0 until m.i32(end).coerceIn(0, (end - list) / 4)) all += listOf(onMap(m.s16(list + i * 4).toFloat(), m.s16(list + i * 4 + 2).toFloat()), icon)
    }
    return all.toIntArray()
  }

  /** Text of the game, four characters to a value, up to the last whole word that fits. */
  private fun text(m: GuestMemory, at: Int, f: GamePanelFrame, to: Int, values: Int) {
    var text = buildString {
      for (i in 0..values * 4) m.u8(at + i).let { if (it == 0) return@buildString else append(if (it < 0x20) ' ' else it.toChar()) }
    }
    if (text.length > values * 4) text = text.take(text.lastIndexOf(' ').takeIf { it in 1..values * 4 } ?: (values * 4))
    for ((i, c) in text.withIndex()) {
      val value = Field.Points.ordinal + to + i / 4
      f.values[value] = f.values[value] or (c.code shl i % 4 * 8)
    }
  }

  internal companion object {
    const val PLAYER = 0x37db54
    const val GAME = 0x3616bc

    /** What the game's display goes by: the marks, the task, and where the next goal is. */
    const val DISPLAY = 0x373070
    const val MARKS = 0x3c
    const val TASK = 0x4c
    const val IS_SHOWN = 0xc0c
    const val GOAL = 0xc30

    // Of the game.
    const val BUILDING = 0xd0
    const val CAREER = 0x1d0
    const val WITHOUT_CARS = 0xf75
    const val IS_INSIDE = 0x2a54
    const val WITHOUT_CARS_NOW = 0x2e7380

    // Of the career.
    const val COMPLAINTS = 8
    const val MONEY = 0x10
    const val POINTS = 0x24 // and those of a good cop and of a bad one
    const val RANK = 0x30
    const val RANKS = 7
    const val STEPS = 0x37ca90

    const val CRIME = 0x2e54fc
    const val CRIME_SIZE = 16
    const val LIMITS = 0x37caf4
    const val PRECINCTS = 20

    // Of anything in the city.
    const val USES = 0x14
    const val KIND = 0x18
    const val CARRIER = 0x28
    const val AXES = 0x40
    const val PLACE = 0x70

    // Of a car.
    const val IS_VEHICLE = 2
    const val WHOLE = 0x330
    const val IS_BIKE = 0x350
    private val SIDES = intArrayOf(0x334, 0x340, 0x33c, 0x338) // in front, behind, left and right

    // Of the player.
    const val BODY = 0xa8
    const val ARMS = 0xb4
    const val HEALTH = 0xbc
    const val STYLE = 0x10
    const val OWN_STYLE = 0x94
    const val STAMINA = 0xac
    const val HANDS = 0x38
    const val STATE = 0x7c
    const val DRAWN = 2
    const val BETWEEN = 3

    // Of a weapon.
    const val NAME = 0x320
    const val WEAPON_KIND = 0x334
    const val PICTURE = 0x350
    const val PICTURES = 63
    const val ROOM = 0x374
    const val ROUNDS = 0x3b0
    const val GUN = 2
    const val OTHER = 3
    const val WEAR = 12

    // Of a mark.
    const val MARK_PLACE = 0x10
    const val MARK_KIND = 0x20
    const val OWN = 0x2e7350
    const val HAS_OWN = 0x2e7360
    private const val CARS = 12

    /** The number of the pause map's icon for each kind of mark, from 1, or -1 for one that it has none for. */
    private val ICONS = intArrayOf(2, 3, 6, 7, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, 12, 18, 19, 20, 21, 22, -1, -1, -1, -1, 26, 27)
    private val GOALS = listOf(3, 2, 19)

    const val STATIONS = 0x2e5fe0
    const val STATION_COUNT = 0x2e7290
    private const val STATION = 10

    /** Where the places of one kind are and where their number is, and their icon. */
    private val LISTS = listOf(
      Triple(0x2eb4e8, 0x2eb504, 11), Triple(0x2eb534, 0x2eb54c, 13), Triple(0x2eb4b4, 0x2eb4e4, 14), Triple(0x2eb508, 0x2eb530, 16),
      Triple(0x2eb458, 0x2eb4a8, 8), Triple(0x2eb4ac, 0x2eb4b0, 1),
    )

    /** A part of a whole, in thousandths. */
    private fun thousandths(part: Float) = if (part in -1000f..1000f) (part.coerceIn(0f, 1f) * 1000).roundToInt() else 0

    /**
     * A place on the map of the pause menu in sixteenths of a pixel, with the way to the right in the upper half, or -1 outside. In
     * the game x goes east and z north, both in metres.
     */
    fun onMap(x: Float, z: Float): Int {
      val right = (195 + x * .218109f) * 16
      val down = (825 - z * .218109f) * 16
      if (right !in 0f..TrueCrimeGauges.CITY_WIDTH * 16f || down !in 0f..TrueCrimeGauges.CITY_HEIGHT * 16f) return -1
      return right.toInt() shl 16 or down.toInt()
    }
  }
}
