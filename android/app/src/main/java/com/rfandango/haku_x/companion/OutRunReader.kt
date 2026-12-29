// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// The way of reading is ARMSX2's (pcsx2/GamePanels/OutRun2006.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are
// the Xbox version's own (European disc), found in its XBE; most structures are laid out as on the PlayStation 2.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** OutRun 2006: Coast 2 Coast. */
internal class OutRunReader : GameReader {
  /** The middle of a road, in points that are 8 metres apart. */
  private class Way(val number: Int, val points: Int, val count: Int) {
    fun x(m: GuestMemory, i: Int) = m.f32(points + i * 16)
    fun z(m: GuestMemory, i: Int) = m.f32(points + i * 16 + 8)
  }

  /** The road that the player is on: that of the stage, or behind its end the piece with both ways of the fork. */
  private class Road(val ways: List<Way>, val left: Float, val top: Float, val side: Float) {
    private fun part(x: Float) = (x.coerceIn(0f, 1f) * 65535).roundToInt()
    fun pack(x: Float, z: Float) = part((x - left) / side) shl 16 or part((z - top) / side)
  }

  private var road: Road? = null
  private var sign = 0
  private var line: FloatArray? = null

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val mode = m.i32(MODE)
    val car = m.pointer(CARS)
    if (m.i32(STATE) != PLAYS || mode !in KNOWN || car == 0 || m.u8(CAR_USED) and 3 != 2) return false
    val speed = m.f32(car + SPEED)
    val revs = m.i32(car + REVS)
    val gear = m.i32(car + GEAR)
    val left = m.i32(TIME_LEFT)
    if (!(speed >= 0 && speed < 1000) || revs !in 0..20000 || gear !in 0..7 || left !in 0..60000) return false
    f[Field.Event] = mode
    stages(m, car, f)
    road(m, car, f)
    f[Field.Miles] = if (m.i32(MILES) != 0) 1 else 0
    f[Field.Speed] = (if (f[Field.Miles] != 0) speed * .6215f else speed).toInt()
    val kind = m.pointer(car + KIND)
    f[Field.DialEnd] = if (kind != 0 && m.i32(kind + GEARS) == 5) 5 else 6
    f[Field.Gear] = gear.coerceIn(1, 6)
    f[Field.Revs] = min(revs, 10000)
    f[Field.Dial] = m.i32(DIALS + m.u8(car + DIAL) * 4) ushr 16
    f[Field.Turbo] = if (m.f32(car + IN_SLIPSTREAM) > .18f && abs(m.s16(car + SLIDES)) < SLIDES_MOST) 1 else 0
    f[Field.TimeLeft] = (left / PICTURES_PER_SECOND + .34f).toInt()
    f[Field.LapTime] = milliseconds(m.i32(TIME))
    f[Field.Rank] = m.u8(car + RANK) + 1
    results(m, mode, f)
    race(m, mode, car, f)
    return true
  }

  private fun milliseconds(pictures: Int) = (pictures.coerceIn(0, 1000000) / PICTURES_PER_SECOND * 1000).toInt()

  // ---- The course ----

  /** The stage that follows one on its left or right, or [NOTHING]. */
  private fun following(m: GuestMemory, list: Int, count: Int, number: Int, side: Int): Int {
    val stage = list + number * STAGE_SIZE
    val next = m.i32(stage + side)
    return if (next in 0 until count && m.i32(list + next * STAGE_SIZE + ROW) == m.i32(stage + ROW) + 1) next else NOTHING
  }

  private fun forks(m: GuestMemory, car: Int): Boolean {
    val list = m.pointer(STAGES)
    val count = m.i32(STAGE_COUNT)
    val now = m.i32(car + STAGE)
    return list != 0 && count in 1..OutRunGauges.STAGES && now in 0 until count &&
      following(m, list, count, now, LEFT) != NOTHING && following(m, list, count, now, RIGHT) != NOTHING
  }

  /** The stages of a course are in one list, each with the numbers of the two that follow, or -1. */
  private fun stages(m: GuestMemory, car: Int, f: GamePanelFrame) {
    val list = m.pointer(STAGES)
    val count = m.i32(STAGE_COUNT)
    val now = m.i32(car + STAGE)
    if (list == 0 || count !in 1..OutRunGauges.STAGES || now !in 0 until count) return
    var passed = 1 shl now
    for (i in 0 until count) {
      val stage = m.i32(VISITED + i * 4)
      if (stage !in 0 until count) break
      passed = passed or (1 shl stage)
    }
    for (i in 0 until count) {
      val stage = list + i * STAGE_SIZE
      val row = m.i32(stage + ROW)
      val column = m.i32(stage + COLUMN)
      val kind = m.i32(stage + STAGE_KIND)
      if (m.i32(stage + NUMBER) != i || row !in 0..14 || column !in 0..14 || kind !in 0..255) return
      val name = (m.i32(STAGE_NAMES + kind * 4) - FIRST_NAME).let { if (it in 0 until OutRunGauges.NAMES) it else OutRunGauges.NAMES }
      f.values[Field.Points.ordinal + i] = name or (row shl 5) or (column shl 9) or (following(m, list, count, i, LEFT) shl 13) or
        (following(m, list, count, i, RIGHT) shl 17) or ((passed shr i and 1) shl 21)
    }
    f[Field.Laps] = count
    f[Field.Room] = now
    f[Field.Lap] = m.i32(list + now * STAGE_SIZE + ROW) + 1
  }

  // ---- The road ----

  /** Four ways are in the piece after a stage. The last two of them belong to the other stage beside this one. */
  private fun ways(m: GuestMemory, car: Int): List<Way>? {
    val piece = m.i32(car + ROAD)
    val road = if (piece in 0..1) m.pointer(ROADS + piece * 4) else 0
    if (road == 0 || m.i32(road) != (if (piece != 0) 4 else 1)) return null
    val both = piece != 0 && forks(m, car)
    val ways = ArrayList<Way>(2)
    for (i in 0..piece) {
      val at = m.pointer(road + 4 + i * 4)
      val way = Way(m.i32(at), at + WAY_POINTS, m.i32(at + WAY_LENGTH))
      if (at == 0 || way.count !in 50..2000 || way.count - m.i32(at + WAY_LAST) !in 0..1) return null
      if (piece == 0 || both || way.number == m.i32(car + WAY)) ways += way
    }
    return ways.ifEmpty { null }
  }

  /** The same scale both ways, with the road in the middle. */
  private fun measure(m: GuestMemory, ways: List<Way>): Road? {
    var left = Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    for (w in ways) for (i in 0 until w.count) {
      val x = w.x(m, i)
      val z = w.z(m, i)
      if (!(abs(x) < 50000 && abs(z) < 50000)) return null
      left = min(left, x)
      right = max(right, x)
      top = min(top, z)
      bottom = max(bottom, z)
    }
    val side = max(right - left, bottom - top)
    return if (side < 100) null else Road(ways, (left + right - side) / 2, (top + bottom - side) / 2, side)
  }

  private fun lineOf(m: GuestMemory, road: Road): FloatArray {
    val line = FloatArray(road.ways.sumOf { it.count } * 2 + (road.ways.size - 1) * 2)
    var at = 0
    for ((n, w) in road.ways.withIndex()) {
      if (n > 0) {
        line[at++] = -1f
        line[at++] = -1f
      }
      for (i in 0 until w.count) {
        line[at++] = (w.x(m, i) - road.left) / road.side
        line[at++] = (w.z(m, i) - road.top) / road.side
      }
    }
    return line
  }

  /** The road the player is on, measured anew only when another one is there. */
  private fun find(m: GuestMemory, car: Int): Road? {
    val ways = ways(m, car) ?: return null
    var sum = 1
    for (w in ways) {
      sum = (sum * 31 + w.points) * 31 + w.count
      for (i in 0 until w.count step 16) sum = sum * 31 + m.i32(w.points + i * 16)
    }
    sum = sum and 0x7fffffff or 1
    if (sum != sign || road == null) {
      val found = measure(m, ways) ?: return null
      line = lineOf(m, found)
      road = found
      sign = sum
    }
    return road
  }

  /** Where he is on the road, and the others whom the game marks above their cars: those not far ahead or behind. */
  private fun road(m: GuestMemory, car: Int, f: GamePanelFrame) {
    val all = m.i32(CARS_IN_RACE).coerceIn(1, 16)
    f[Field.Cars] = all
    val cars = Field.Points.ordinal + OutRunGauges.STAGES
    f.values.fill(-1, cars, cars + OutRunGauges.CARS)
    f.road = null
    val road = find(m, car) ?: return
    f[Field.Scene] = sign
    f.road = line
    // Each road is described for itself, while the cars are somewhere in the world. So it is the point that a car has come to.
    fun way(its: Int) = road.ways.firstOrNull { it.number == m.i32(its + WAY) } ?: road.ways[0]
    fun place(its: Int): Int {
      val w = way(its)
      val i = min(m.u16(its + PART), w.count - 1)
      return road.pack(w.x(m, i), w.z(m, i))
    }
    val w = way(car)
    val now = min(m.u16(car + PART), w.count - 2)
    val degrees = atan2(w.x(m, now + 1) - w.x(m, now), w.z(m, now) - w.z(m, now + 1)) * (180 / PI)
    f[Field.Facing] = if (degrees.isNaN()) 0 else (degrees.roundToInt() + 360) % 360
    f.values[cars] = place(car)
    var shown = 1
    for (i in 1 until all) {
      if (shown == OutRunGauges.CARS) break
      val its = if (m.u8(CAR_USED + i) and 3 == 2) m.pointer(CARS + i * CAR_POINTERS) else 0
      if (its == 0 || m.i32(its + ROAD) != m.i32(car + ROAD)) continue
      if (m.s16(its + SECTION) - m.s16(car + SECTION) in -BEHIND..AHEAD) f.values[cars + shown++] = place(its)
    }
  }

  // ---- What the drive is about ----

  /** The rest of what the game knows of the one to beat, or 0. */
  private fun rival(m: GuestMemory): Int {
    val rivals = m.pointer(RIVALS)
    val rival = m.i32(RIVAL)
    return if (rivals != 0 && rival in 0..15) rivals + rival * RIVAL_SIZE else 0
  }

  private fun race(m: GuestMemory, mode: Int, car: Int, f: GamePanelFrame) {
    val race = if (mode == OutRunGauges.RACE) m.pointer(RACE) else 0
    val aim = if (race == 0) -1 else when (m.i32(race + RACE_KIND)) {
      0, 1 -> OutRunGauges.FOR_PLACE
      2, 3 -> OutRunGauges.FOR_POINTS
      6 -> OutRunGauges.FOR_HEARTS
      else -> 0
    }
    f[Field.Aim] = aim
    val rival = if (race != 0) rival(m) else 0
    val counts = aim == OutRunGauges.FOR_POINTS || aim == OutRunGauges.FOR_HEARTS
    // Six points are a heart.
    fun count(at: Int) = m.i32(at).coerceIn(0, MOST_POINTS).let { if (aim == OutRunGauges.FOR_HEARTS) (it + 5) / 6 else it }
    f[Field.Score] = if (mode == OutRunGauges.SCORE) shownScore(m) else if (counts) count(RACE_SCORE) else -1
    f[Field.AimCount] = if (rival != 0 && counts) count(rival + RIVAL_SCORE) else -1
    // How far he and the one to beat are on the whole way, which the game shows in a race.
    val all = m.i32(ALL_SECTIONS)
    val shows = aim >= 0 && all in 1 until 20000
    f[Field.Covered] = if (shows) (m.s16(car + SECTION) * 1000 / all).coerceIn(0, 1000) else -1
    f[Field.Foe] = if (shows && rival != 0) m.i32(rival + RIVAL_SECTION).coerceIn(0, all) * 1000 / all else -1
  }

  /** The hearts, all of them and those of each stage, or the times of the stages. */
  private fun results(m: GuestMemory, mode: Int, f: GamePanelFrame) {
    f[Field.Orbs] = -1
    f[Field.Pilot] = -1
    val won = Field.Points.ordinal + OutRunGauges.STAGES + OutRunGauges.CARS
    f.values.fill(OutRunGauges.UNKNOWN, won, won + OutRunGauges.WAY)
    val now = f[Field.Lap] - 1
    val stages = min(f[Field.Lap], OutRunGauges.WAY)
    when (mode) {
      OutRunGauges.TRIAL -> for (i in 0 until stages) {
        f.values[won + i] = max(if (i < now) m.i32(STAGE_TIMES + i * 4) else milliseconds(m.i32(STAGE_TIME)), 0)
      }
      OutRunGauges.HEARTS -> {
        f[Field.Orbs] = max(m.i32(HEARTS_WON) / 10000, 0)
        f[Field.Pilot] = 1
        for (i in 0 until stages) f.values[won + i] = m.i32(if (i < now) HEARTS_OF_STAGES + i * 4 else HEARTS_OF_THIS)
      }
      OutRunGauges.MISSION -> {
        f[Field.Orbs] = max(m.i32(MISSION_HEARTS), 0)
        f[Field.Pilot] = m.i32(PASSENGER).coerceIn(0, 2)
        for (i in 0..min(m.i32(LAST_PART), OutRunGauges.WAY - 1)) {
          val part = m.i32(PARTS + i * 4)
          if (part in 0 until 64) f.values[won + i] = m.i32(PART_RESULTS + part * PART_SIZE)
        }
      }
    }
  }

  /**
   * The score as the game shows it: without the bonuses that it still shows on their way there, and with a last digit that
   * counts on while he drives on the road.
   */
  private fun shownScore(m: GuestMemory): Int {
    val digits = m.f32(DRIVEN)
    var score = m.i32(SCORE).coerceIn(0, MOST_POINTS) + if (digits >= 0 && digits < 1000000) digits.toInt() % 10 else 0
    for (at in BONUSES until BONUSES + 10 * BONUS_SIZE step BONUS_SIZE) {
      if (m.i32(at + BONUS_TIME) > 0) score -= m.i32(at).coerceIn(0, MOST_POINTS)
      score = max(score, 0)
    }
    return score
  }

  internal companion object {
    const val MODE = 0x57d780
    const val STATE = 0x57d794
    const val PLAYS = 16 // from the countdown to the goal
    /** The others are races between consoles, and kinds that nobody has seen here. */
    private val KNOWN = setOf(OutRunGauges.SCORE, OutRunGauges.HEARTS, OutRunGauges.MISSION, OutRunGauges.RACE, OutRunGauges.TRIAL)

    // In pictures, and those of the stages behind him in milliseconds.
    const val TIME_LEFT = 0x5c000c
    const val TIME = 0x5c009c
    private const val STAGE_TIME = 0x5bfff0
    private const val STAGE_TIMES = 0x5c0014
    private const val PICTURES_PER_SECOND = 60.2f // by the game's own reckoning
    private const val MILES = 0x5d0ab4 // one of the player's options

    private const val SCORE = 0x63948c
    private const val DRIVEN = 0x639354
    private const val BONUSES = 0x639160
    private const val BONUS_SIZE = 0x24
    private const val BONUS_TIME = 4
    private const val MOST_POINTS = 99999999

    private const val HEARTS_WON = 0x5de068 // in ten thousandths
    private const val HEARTS_OF_STAGES = 0x5de834
    private const val HEARTS_OF_THIS = 0x5de84c

    // A mission: who sits beside him, the parts it has gone through so far, and the hearts, also those of each part.
    private const val PASSENGER = 0x5d671c
    private const val PARTS = 0x5d67a4
    private const val LAST_PART = 0x5d6810
    private const val PART_RESULTS = 0x5da0c4
    private const val PART_SIZE = 0x74
    private const val MISSION_HEARTS = 0x5dbea0

    private const val CARS_IN_RACE = 0x623c0c
    private const val ALL_SECTIONS = 0x6177f0
    private const val RIVALS = 0x623be0
    private const val RIVAL = 0x316b70 // the one to beat
    private const val RIVAL_SIZE = 0xa0
    private const val RIVAL_SECTION = 0x3c
    private const val RIVAL_SCORE = 0x98
    private const val RACE = 0x636c64
    private const val RACE_KIND = 0x20
    private const val RACE_SCORE = 0x636c70

    const val STAGES = 0x5bfa7c
    const val STAGE_COUNT = 0x5bfa84
    const val STAGE_SIZE = 0x78
    const val NUMBER = 4
    const val ROW = 8
    const val COLUMN = 0xc
    private const val STAGE_KIND = 0x1c
    const val LEFT = 0x24
    const val RIGHT = 0x28
    const val VISITED = 0x63943c
    private const val STAGE_NAMES = 0x3408d0 // the picture of the name for each kind of stage
    private const val FIRST_NAME = 0x2c004e
    private const val NOTHING = 15

    const val ROADS = 0x59e330 // that of the stage, and the piece after it
    const val WAY_LAST = 0xc
    const val WAY_LENGTH = 0x30
    const val WAY_POINTS = 0x34

    // The cars: a pointer to each, and what the game does with them.
    const val CARS = 0x597248
    private const val CAR_POINTERS = 0x3c
    const val CAR_USED = 0x59d048
    private const val DIALS = 0x29a900 // the group of pictures for each kind of dial
    private const val DIAL = 0x11
    private const val ROAD = 0x5c
    private const val WAY = 0x60
    const val PART = 0x64
    private const val STAGE = 0x68
    private const val SLIDES = 0x162
    private const val SLIDES_MOST = 1500 // how far the car may slide aside in a slipstream
    const val SPEED = 0x1f8
    const val GEAR = 0x208
    const val REVS = 0x20c
    private const val SECTION = 0x260
    private const val AHEAD = 62 // half a kilometre
    private const val BEHIND = 25 // 200 metres
    private const val KIND = 0x2b4
    private const val GEARS = 0x10a0
    private const val RANK = 0xc36
    private const val IN_SLIPSTREAM = 0xe68
  }
}
