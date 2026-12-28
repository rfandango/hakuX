// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/NeedForSpeedUnderground.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are
// those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Need for Speed: Underground. Its records are those of the PlayStation 2, but for a few that are a little shorter. */
internal class UndergroundReader : GameReader {
  /** The one player, the car and the race. */
  private class Records(val player: Int, val car: Int, val race: Int)

  /** Null unless there is one player who drives. Two of them would have half a screen each. */
  private fun find(m: GuestMemory): Records? {
    val player = if (m.i32(PLAYERS) == 1) m.pointer(PLAYER) else 0
    val car = if (player == 0) 0 else m.pointer(player + 4)
    val race = m.pointer(RACE)
    val mode = m.pointer(MODE)
    if (car == 0 || race == 0 || mode == 0 || m.i32(car + 0x18) != player) return null
    // By what the game itself goes when it works out for each frame which gauges are wanted. Before these two states are the films.
    val drives = m.i32(mode) == DRIVING && m.i32(race).let { it == COUNT_DOWN || it == ON } &&
      m.i32(player + VIEW).let { it == 0 || it == 6 || it == 7 } && m.i32(player + OVER) == 0
    return if (drives) Records(player, car, race) else null
  }

  /** The game takes some kinds of races from either of two places. */
  private fun isDrag(m: GuestMemory) = m.u8(DRAG) != 0 || m.i32(DRAG_TOO) != 0
  private fun isDrift(m: GuestMemory) = m.u8(DRIFT) != 0 || m.i32(DRIFT_TOO) != 0

  /** A run without an end, for which the game counts the laps only. */
  private fun isFreeRun(m: GuestMemory) = m.i32(KIND) == 1 && m.i32(LAPS_CHOSEN) == 0 && m.i32(ONLINE) == 0

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val r = find(m) ?: return false
    if (!car(m, r.car, f)) return false
    if (m.i32(r.race) == ON) race(m, r, f)
    map(m, r, f)
    pictures(m, r)
    return true
  }

  private fun car(m: GuestMemory, car: Int, f: GamePanelFrame): Boolean {
    val model = m.pointer(car + 0x20)
    if (model == 0) return false
    val speed = abs(m.f32(car + 0x3d4))
    val revs = m.f32(car + 0x3e0)
    val red = m.f32(model + 0x1f4)
    val most = m.f32(model + 0x1f8)
    val gear = m.i32(car + 0x3d8)
    if (!(speed < 200) || !(revs >= 0 && revs < 20000) || !(red > 0 && red <= most) || !(most <= 12000) || gear !in 0..8) return false
    f[Field.Miles] = if (m.u8(UNITS) != 1) 1 else 0
    f[Field.Speed] = (speed * if (f[Field.Miles] != 0) Road.MILES else Road.KILOMETRES).toInt()
    f[Field.Gear] = if (gear == 0) 0 else if (gear == 1) Road.NEUTRAL else gear - 1
    f[Field.Revs] = revs.toInt()
    f[Field.RedLine] = red.toInt()
    f[Field.DialEnd] = ceil(most / 1000).toInt() * 1000

    // Both in the clock's ticks. While he uses it, only the start of that is kept.
    val bottle = m.i32(car + 0x3f0)
    val since = m.i32(car + 0x3fc)
    val left = m.i32(car + 0x3f8).toLong() - if (since != 0 && since != NEVER) m.i32(CLOCK).toLong() - since else 0L
    f[Field.Nitrous] = if (bottle > 0 && bottle != NEVER && !isDrift(m)) (left * 1000 / bottle).coerceIn(0, 1000).toInt() else -1

    // The simulation, in its full form. Other cars have a simpler one.
    val body = if (m.i32(car + 0x28) == 1) m.pointer(car + 0x34) else 0
    val engine = if (body == 0) 0 else m.pointer(body + 0x48)
    val pressure = if (engine == 0) 0f else m.f32(engine + 0xa4)
    if (engine != 0 && m.f32(engine + 0xa8) > 0 && abs(pressure) <= 1.5f) {
      f[Field.Turbo] = 1
      f[Field.Boost] = (pressure * 1000).roundToInt()
    }
    return true
  }

  /** In how many seconds a car usually covers this many laps. The game has the time of a whole one and of each 256th. */
  private fun usualTime(m: GuestMemory, course: Int, laps: Float): Float {
    if (!(laps >= 0 && laps < 1000)) return 0f
    val whole = floor(laps)
    val rest = laps - whole
    val part = (rest * 256).toInt()
    val at = course + 4 + part * 8
    val speed = m.f32(at)
    return whole * m.f32(course) + m.f32(at + 4) + if (speed > 0) (rest - part / 256f) / speed else 0f
  }

  /** How far a car has come, in seconds as they are usual on this course. One that has finished goes on with the clock. */
  private fun progress(m: GuestMemory, race: Int, racer: Int): Float {
    val course = m.pointer(race + COURSE)
    if (m.s16(racer + OUTCOME) != FINISHED) return usualTime(m, course, m.f32(racer + 0x20))
    val since = m.i32(CLOCK) - m.i32(race + 0x10) - m.i32(racer + 0x110)
    return usualTime(m, course, m.u8(racer + 9).toFloat()) + since / (Road.TICKS * 1000f)
  }

  /** How far apart two cars are, in milliseconds. */
  private fun gap(m: GuestMemory, race: Int, racer: Int, own: Int): Int {
    if (m.pointer(race + COURSE) == 0 || m.s16(racer + OUTCOME) == OUT) return Road.NO_GAP
    val gap = progress(m, race, own) - progress(m, race, racer)
    return if (abs(gap) < 3600) (gap * 1000).roundToInt() else Road.NO_GAP
  }

  private fun race(m: GuestMemory, r: Records, f: GamePanelFrame) {
    val own = m.pointer(r.car + 0x1c)
    val entered = m.i32(r.race + 0x24)
    if (own == 0 || m.i32(own) != r.car || entered !in 1..Road.BOARD_ROWS) return
    val racers = List(entered) { m.pointer(r.race + RACERS + it * 4) }
    f[Field.Cars] = racers.count { it == 0 || m.s16(it + OUTCOME) != OUT }
    val laps = m.i32(r.race + LAPS)
    val lap = m.u8(own + 9).toByte().toInt()
    val free = isFreeRun(m)
    if (lap >= 0 && (free || laps in 1..99)) {
      f[Field.Shown] = f[Field.Shown] or RaceText.LAP
      f[Field.Lap] = min(lap + 1, if (free) 99 else laps)
      f[Field.Laps] = if (free) 0 else laps
    }

    // In a drift the points of the best lap stand where the times are in a race.
    if (isDrift(m)) {
      f[Field.Shown] = f[Field.Shown] or RaceText.POINTS
      val points = m.pointer(r.player + DRIFT_POINTS)
      val best = if (points == 0) 0f else m.f32(points + 0x34)
      f[Field.Score] = if (abs(best) < 100000000) best.toInt() else 0
      return drifters(m, r.car, f)
    }

    // The times of the laps, in the clock's ticks. Which of each player's records count depends on the race.
    val first = m.u8(r.race + FIRST_RECORD)
    val last = m.u8(r.race + FIRST_RECORD + 1)
    if (first <= 4 && last <= 4) {
      val start = m.i32(own + 0x24 + first * 4)
      val best = m.i32(own + 0x60 + last * 4)
      val limit = m.i32(TIME_LIMIT)
      val since = if (start != 0 && start != NEVER) max(m.i32(CLOCK) - start, 0) else 0
      val countsDown = m.i32(KIND) == 2 && limit > 0 && limit != NEVER && m.i32(ONLINE) == 0
      f[Field.Shown] = f[Field.Shown] or RaceText.CLOCK
      f[Field.LapTime] = (if (countsDown) max(limit - since, 0) else since) / Road.TICKS
      if (!isDrag(m)) {
        f[Field.Shown] = f[Field.Shown] or RaceText.BEST
        f[Field.BestLap] = if (best > 0 && best != NEVER) best / Road.TICKS else RaceText.NO_TIME
      }
    }

    val rank = m.u8(own + 10)
    if (entered < 2 || rank !in 1..entered) return
    f[Field.Shown] = f[Field.Shown] or RaceText.RANK
    f[Field.Rank] = rank
    if (isDrag(m)) return
    for (racer in racers) {
      val car = if (racer == 0) 0 else m.pointer(racer)
      if (car == 0) return
      val driver = m.pointer(car + 0x14)
      Road.racer(m, f, if (driver == 0) 0 else driver + NAME, if (racer == own) 1 else 0, gap(m, r.race, racer, own))
    }
  }

  /** In a drift the player is alone on the road, and the game has the points of all in a ring with the best one first. */
  private fun drifters(m: GuestMemory, own: Int, f: GamePanelFrame) {
    f[Field.Cars] = 0
    var entry = m.pointer(DRIFTERS)
    while (f[Field.Board] < Road.BOARD_ROWS && entry != 0 && entry != DRIFTERS) {
      val points = m.f32(entry + 0x10)
      if (!(abs(points) < 100000000)) return
      val isOwn = m.i32(entry + 8) == m.u16(own + 10)
      Road.racer(m, f, m.pointer(entry + 0x18), if (isOwn) 1 else 0, points.toInt())
      f[Field.Cars]++
      if (isOwn) {
        f[Field.Rank] = f[Field.Cars]
        f[Field.Shown] = f[Field.Shown] or RaceText.RANK
      }
      entry = m.pointer(entry)
    }
  }

  /** Which way a car heads, in degrees from the north. The game counts from the east, against the clock. */
  private fun heading(m: GuestMemory, car: Int) = (450 - m.u16(car + 0x3b4) * 360 / 65536) % 360

  private fun map(m: GuestMemory, r: Records, f: GamePanelFrame) {
    // All tracks have a map with the north on top. The game shows none in a drag.
    val track = m.pointer(TRACK)
    if (track == 0 || isDrag(m) || m.u16(track + TRACK_NUMBER) != m.i32(SETTINGS) || m.u16(track + 0x98) != 0) return
    val square = MapSquare(m.f32(track + 0x8c), m.f32(track + 0x90), m.f32(track + 0x94))
    val east = m.f32(r.car + 0x60)
    val north = m.f32(r.car + 0x64)
    if (!square.sane || !Road.isPlace(east, north)) return
    f[Field.Scene] = m.u16(track + TRACK_NUMBER)
    f[Field.East] = square.east(east)
    f[Field.North] = square.north(north)
    f[Field.Facing] = heading(m, r.car)

    // The course's name, behind the short one that the makers gave it.
    val out = Field.Points.ordinal
    val from = (0 until 24).lastOrNull { m.u8(track + it) == '-'.code && m.u8(track + it + 1) == ' '.code }?.let { it + 2 } ?: 0
    for (i in 0 until RoadSign.COURSE_SIZE * 4) {
      val letter = m.u8(track + from + i)
      if (letter !in 0x20..0x7e) break
      f.values[out + RoadSign.COURSE_AT + i / 4] = f.values[out + RoadSign.COURSE_AT + i / 4] or (letter shl i % 4 * 8)
    }

    // What the game marks on its own map, which is there as soon as the race is on.
    if (m.i32(r.race) != ON) return
    fun mark(toEast: Float, toNorth: Float, kind: RoadMark, colour: Int, heading: Int) {
      val index = f[Field.Nearby]
      if (Road.mark(f, RoadSign.COURSE_AT - RoadSign.HEADING_AT, square, toEast, toNorth, kind, colour)) f.values[out + RoadSign.HEADING_AT + index] = heading
    }
    val cars = m.pointer(CARS) // the player's comes first
    if (cars != 0) for (i in m.i32(cars + 0x1c).coerceIn(0, 16) until m.i32(cars + 0x24).coerceIn(0, 16)) {
      val car = m.pointer(cars + 0x28 + i * 4)
      if (car != 0 && car != r.car) mark(m.f32(car + 0x60), m.f32(car + 0x64), RoadMark.Rival, 0x0042ff, heading(m, car))
    }
    mark(m.f32(r.race + START), m.f32(r.race + START + 4), RoadMark.Start, 0xffffff, -1)
    if (m.i32(ONE_WAY) != 0) mark(m.f32(r.race + START + 8), m.f32(r.race + START + 12), RoadMark.Finish, 0xffffff, -1)
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The texture that the map in [textures] is of, or 0. */
  private var mapped = 0
  private var letters: Map<String, GuestPicture>? = null

  /** The letters stay the same, and each track has its map. */
  private fun pictures(m: GuestMemory, r: Records) {
    val letters = letters ?: letters(m)?.also { letters = it } ?: return
    val map = if (isDrag(m)) 0 else m.pointer(r.player + MAP)
    val picture = if (map == 0) 0 else m.pointer(map + 0x78)
    val texture = if (picture == 0) 0 else m.pointer(picture)
    if (textures != null && texture == mapped) return
    // The game lets its screen shine through. Here is nothing behind it.
    val city = if (texture == 0) null else GuestTexture.read(m, texture + DIRECT3D)?.opaque() ?: return
    textures = if (city == null) letters else letters + ("city" to city)
    mapped = texture
  }

  private fun letters(m: GuestMemory): Map<String, GuestPicture>? {
    val found = HashMap<String, GuestPicture>()
    var font = m.pointer(FONTS)
    for (i in 0 until 20) {
      if (font == 0 || font == FONTS) break
      val name = m.pointer(font + 0x1c)
      val picture = FONT_PICTURES.entries.firstOrNull { name != 0 && text(m, name, it.value.name) }
      if (picture != null) {
        val texture = m.pointer(font + 8).let { if (it == 0) 0 else m.pointer(it) }
        val table = m.pointer(font + 0xc)
        if (texture != 0 && table != 0) picture.value.read(m, table, texture + DIRECT3D)?.let { found[picture.key] = it }
      }
      font = m.pointer(font)
    }
    return found.takeIf { it.size == FONT_PICTURES.size }
  }

  private fun text(m: GuestMemory, at: Int, text: String) = text.indices.all { m.u8(at + it) == text[it].code } && m.u8(at + text.length) == 0

  internal companion object {
    const val PLAYER = 0x265b84 // of the pointer to the first one
    const val PLAYERS = 0x265b94
    const val MODE = 0x265b18
    const val RACE = 0x273868
    const val CARS = 0x265af4
    const val DRIFTERS = 0x273898
    const val TRACK = 0x2739f4
    const val CLOCK = 0x2ca444
    const val FONTS = 0x2bcbac

    // What was chosen for the race: the number of the track first.
    const val SETTINGS = 0x273730
    const val KIND = SETTINGS + 0x1c
    const val TIME_LIMIT = SETTINGS + 0x20
    const val ONE_WAY = SETTINGS + 0x28
    const val LAPS_CHOSEN = SETTINGS + 0x2c
    const val DRAG = SETTINGS + 0x54
    const val DRIFT = SETTINGS + 0x55
    const val ONLINE = SETTINGS + 0x78
    const val UNITS = SETTINGS + 0x105
    private const val DRAG_TOO = 0x265bc8
    private const val DRIFT_TOO = 0x265bc4

    // Of a player.
    const val VIEW = 0x60
    const val OVER = 0x58
    const val MAP = 0x53c
    const val DRIFT_POINTS = 0x998

    const val DRIVING = 4
    const val COUNT_DOWN = 3
    const val ON = 4

    /** A time that is not set. */
    const val NEVER = Int.MAX_VALUE

    // Of a race.
    const val RACERS = 0x520
    const val LAPS = 0x530
    private const val FIRST_RECORD = 0x53e
    const val START = 0x554
    const val COURSE = 0x564

    /** What has become of a car. While it is in the race this is 0. */
    private const val OUTCOME = 0x10
    private const val FINISHED = 1
    private const val OUT = 3

    /** Of a driver. */
    const val NAME = 0x73c
    const val TRACK_NUMBER = 0x6c

    /** Where the texture for Direct3D is in the game's record of it. */
    const val DIRECT3D = 0x10

    val FONT_PICTURES = mapOf(
      "letters" to GuestFont("conduitmditc_tt21i", RoadLettering.CHARACTERS, 12, 20, 28, 3, 4),
      "bold" to GuestFont("font_conduitmditctt38bi", RoadLettering.CHARACTERS, 12, 44, 50, 10, 2),
      "digits" to GuestFont("lcd_let48", RoadLettering.DIGITS, 6, 28, 38, 7, 4),
    )
  }
}
