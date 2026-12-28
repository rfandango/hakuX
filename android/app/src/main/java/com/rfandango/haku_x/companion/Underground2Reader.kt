// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/NeedForSpeed.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Need for Speed: Underground 2. */
internal class Underground2Reader : GameReader {
  private class Records(val player: Int, val car: Int, val display: Int, val result: Int)

  /** Null unless there is one player who drives. Two of them would have half a screen each. */
  private fun find(m: GuestMemory): Records? {
    if (m.i32(STATE) != IN_THE_CITY || m.i32(PLAYERS) != 1) return null
    val player = m.pointer(PLAYER)
    val car = if (player == 0) 0 else m.pointer(player + 4)
    val display = if (player == 0) 0 else m.pointer(player + DISPLAY)
    if (car == 0 || display == 0 || m.i32(car + 0x18) != player || m.i32(display) != DISPLAY_KIND) return null
    val result = m.pointer(car + 0x1c)
    if (result == 0 || m.i32(result) != car) return null
    // The game works out what it displays from its state, for each frame. This is set whenever he drives, also with every gauge
    // turned off in the options, and not in films, menus and messages.
    val manager = m.pointer(MANAGER)
    if (m.i32(player + WANTED) and DRIVES == 0 || manager == 0 || m.i32(manager) != 4) return null
    return Records(player, car, display, result)
  }

  /** The game takes some kinds of races from either of two places. */
  private fun isDrift(m: GuestMemory) = m.u8(DRIFT) != 0 || m.i32(DRIFT_TOO) != 0
  private fun isShortTrack(m: GuestMemory) = m.u8(SHORT_TRACK) != 0 || m.i32(SHORT_TRACK_TOO) != 0
  private fun isPointsRace(m: GuestMemory) = m.i32(RACE_KIND) == 7

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val r = find(m) ?: return false
    if (!car(m, r.car, f)) return false
    f[Field.Money] = if (m.i32(MODE) == CAREER) m.i32(MONEY) else -1
    if (f[Field.Money] !in -1..99_999_999) return false
    race(m, r, f)
    map(m, r.car, f)
    pictures(m)
    return true
  }

  private fun car(m: GuestMemory, car: Int, f: GamePanelFrame): Boolean {
    val model = m.pointer(car + 0x20)
    if (model == 0) return false
    val speed = abs(m.f32(car + SPEED))
    val revs = m.f32(car + REVS)
    val red = m.f32(model + 0x1f4)
    val most = m.f32(model + 0x1f8)
    val gear = m.i32(car + GEAR)
    if (!(speed < 200) || !(revs >= 0 && revs < 20000) || !(red > 0 && red < 20000) || !(most > 0 && most < 20000) || gear !in 0..8) return false
    f[Field.Miles] = if (m.u8(UNITS) != 1) 1 else 0
    f[Field.Speed] = (speed * if (f[Field.Miles] != 0) Road.MILES else Road.KILOMETRES).toInt()
    f[Field.Gear] = if (gear == 0) 0 else if (gear == 1) Road.NEUTRAL else gear - 1
    f[Field.Revs] = revs.toInt()
    f[Field.RedLine] = red.toInt()
    // The game has four dials.
    f[Field.DialEnd] = if (most >= 9000 && red >= 8500) 10000 else if (most >= 8000 && red >= 7500) 9000 else if (most >= 7000 && red >= 6500) 8000 else 7000
    if (red > f[Field.DialEnd]) return false

    // Both in the clock's ticks. While he uses it, only the start of that is kept.
    val bottle = m.i32(car + BOTTLE)
    val since = m.i32(car + BOTTLE + 0xc)
    val left = m.i32(car + BOTTLE + 8).toLong() - if (since != 0 && since != NEVER) m.i32(CLOCK).toLong() - since else 0L
    f[Field.Nitrous] = if (bottle > 0 && bottle != NEVER && !isDrift(m) && !isShortTrack(m)) (left * 1000 / bottle).coerceIn(0, 2000).toInt() else -1

    // The simulation, in its full form. Other cars have a simpler one.
    val body = if (m.i32(car + 0x28) == 1) m.pointer(car + 0x34) else 0
    val engine = if (body == 0) 0 else m.pointer(body + 0x48)
    val pressure = if (engine == 0) 0f else m.f32(engine + 0x9c)
    if (engine != 0 && m.f32(engine + 0x98) > 0 && abs(pressure) <= 1.5f) {
      f[Field.Turbo] = 1
      f[Field.Boost] = (pressure * 1000).roundToInt()
    }
    return true
  }

  private fun milliseconds(ticks: Int) = if (ticks > 0 && ticks != NEVER) ticks / Road.TICKS else RaceText.NO_TIME

  /** Points count in a drift, not who is in front. The game has a list of all drivers there with the best one first. */
  private fun rankInADrift(m: GuestMemory, car: Int): Int {
    var entry = m.pointer(DRIFTERS)
    for (rank in 1..8) {
      if (entry == 0 || entry == DRIFTERS) return 0
      if (m.i32(entry + 8) == m.u16(car + 10)) return rank
      entry = m.pointer(entry)
    }
    return 0
  }

  /** The rank, laps and times of a race, and the table of its cars. */
  private fun race(m: GuestMemory, r: Records, f: GamePanelFrame) {
    f[Field.Covered] = -1
    val race = m.pointer(RACE)
    if (race == 0 || m.i32(RACE_KIND) == 0) return
    val cars = m.i32(race + 0x24)
    val rank = if (isDrift(m)) rankInADrift(m, r.car) else m.u8(r.result + 10)
    if (cars in 2..8 && rank in 1..cars) {
      f[Field.Shown] = f[Field.Shown] or RaceText.RANK
      f[Field.Rank] = rank
      f[Field.Cars] = cars
    }
    val laps = m.i32(race + LAPS)
    val lap = m.u8(r.result + 9).toByte().toInt()
    val covered = m.f32(r.result + 0x14)
    if (m.i32(ONE_WAY) != 0) {
      if (covered < 10) f[Field.Covered] = (covered.coerceIn(0f, 1f) * 100).toInt()
    } else if (laps in 1..99 && lap in 0..99 && !isPointsRace(m)) {
      f[Field.Shown] = f[Field.Shown] or RaceText.LAP
      f[Field.Lap] = min(lap + 1, laps)
      f[Field.Laps] = laps
    }
    // Which of each driver's records count depends on the race.
    val first = m.u8(race + FIRST_RECORD)
    val last = m.u8(race + FIRST_RECORD + 1)
    if (first > 4 || last > 4) return
    f[Field.Shown] = f[Field.Shown] or RaceText.CLOCK
    val start = m.i32(r.result + 0x30 + first * 4)
    f[Field.LapTime] = if (start != 0 && start != NEVER) max(milliseconds(m.i32(CLOCK) - start), 0) else 0
    if (f[Field.Laps] > 1) {
      f[Field.Shown] = f[Field.Shown] or RaceText.BEST
      f[Field.BestLap] = milliseconds(m.i32(r.result + 0x6c + last * 4))
    }

    // The game's own table, which it keeps up only while it shows it. In a drift it has points instead of times.
    val board = m.pointer(r.display + BOARD)
    if (board == 0 || m.i32(board + 0x18) and TABLE == 0 || isDrift(m)) return
    for (i in 0 until min(min(m.i32(board + 0x170), f[Field.Cars]), Road.BOARD_ROWS)) {
      val index = m.i32(board + 0x158 + i * 4)
      val row = board + 0x20 + index * 0x34
      if (index !in 0..5 || m.i32(row) != i + 1) break
      // It has no time for one who is out, nor in the races that are about something else.
      val racer = m.pointer(race + RACERS + i * 4)
      val gap = if (isPointsRace(m) || racer == 0 || m.u16(racer + 0x10) != 0) Road.NO_GAP else m.i32(row + 8) / Road.TICKS
      Road.racer(m, f, row + 12, if (i + 1 == f[Field.Rank]) 1 else 0, gap)
    }
  }

  // ---- The map ----

  /** A car in the race or in the city that the game's map shows, or 0. */
  private fun rival(m: GuestMemory, id: Int): Int {
    val cars = m.pointer(CARS)
    if (cars == 0) return 0
    for (i in 0 until m.i32(cars + 0x18).coerceIn(0, 24)) {
      val car = m.pointer(cars + 0x1c + i * 4)
      if (car != 0 && m.u16(car + 10) == id) return if (m.u8(car + ACTIVE) != 0) car else 0
    }
    return 0
  }

  /** Where he is on the map, and what the game marks on its own. */
  private fun map(m: GuestMemory, car: Int, f: GamePanelFrame) {
    val minimap = m.pointer(MINIMAP)
    val track = if (minimap == 0) 0 else m.pointer(minimap + 0x14)
    val number = m.i32(TRACK)
    // The number is that of the map that the game has loaded. Its races show their course in it.
    if (track == 0 || number !in 1000..9999 || m.u16(track + 0x8a) != number) return
    val square = MapSquare(m.f32(track + 0xac), m.f32(track + 0xb0), m.f32(track + 0xb4))
    val east = m.f32(car + 0x50)
    val north = m.f32(car + 0x54)
    if (!square.sane || !Road.isPlace(east, north)) return
    f[Field.Scene] = number
    f[Field.East] = square.east(east)
    f[Field.North] = square.north(north)
    // It counts from the east, against the clock.
    f[Field.Facing] = (450 - m.u16(car + FACING) * 360 / 65536) % 360

    val guided = m.u8(GOAL + 9) != 0
    if (guided && f[Field.Board] == 0) RoadRoute.show(way(m), square, east, north, f)
    val most = (if (f[Field.Board] != 0) RoadRacer.AT else if (f[Field.Route] != 0) RoadSign.ROUTE_AT else 64) / 2
    val goalEast = m.f32(GOAL)
    val goalNorth = m.f32(GOAL + 4)

    var item = m.pointer(minimap)
    for (i in 0 until 110) {
      if (item == 0 || item == minimap) break
      val look = m.pointer(item + 0x1c)
      val kind = KINDS[if (look == 0) 0 else m.i32(look + 4)]
      val image = if (look == 0) 0 else m.pointer(look)
      val drawn = if (image == 0) 0 else m.pointer(image + 0x2c)
      val at = item
      item = m.pointer(item)
      // The game puts away here what it does not show now.
      if (kind == null || drawn == 0 || m.f32(drawn + 0x20) == AWAY) continue
      val colour = (0..2).fold(0) { all, c -> all shl 8 or m.i32(drawn + (2 - c) * 4).coerceIn(0, 255) } // blue comes first
      if (kind == RoadMark.Rival) {
        val rival = rival(m, m.i32(at + 8))
        if (rival != 0) Road.mark(f, most, square, m.f32(rival + 0x50), m.f32(rival + 0x54), kind, colour)
        continue
      }
      val toEast = m.f32(at + 12)
      val toNorth = m.f32(at + 16)
      val done = if (kind.event && m.i32(image + 0x24) == CROSS) Road.DONE else 0
      val goal = if (guided && abs(toEast - goalEast) < 2 && abs(toNorth - goalNorth) < 2) Road.GOAL else 0
      Road.mark(f, most, square, toEast, toNorth, kind, colour, done or goal)
    }
  }

  private data class Point(val road: Int, val index: Int)

  /** At a point of a road, one that leads to a point of another one. */
  private class Turning(val from: Point, val to: Point, private val kind: Int) {
    /** Whether the way goes on against the order of the points, or with it again. */
    val turns get() = kind ushr 23 and 1 != 0

    /** Whether it is where a road that he follows in this direction ends in the next. */
    fun joins(with: Boolean) = kind and 15 == 2 && with != (kind ushr 18 and 1 != 0)
  }

  /** What [way] last went by, and what it found. */
  private var asked: List<Int>? = null
  private var found: List<Spot> = emptyList()

  /**
   * The way over the game's network of roads to the goal that the player has chosen. A road is a row of points, and at some of
   * them a turning leads to a point of another road, each for one direction. The game keeps the first and the last point, and of
   * what is between them only the turnings it comes by, with a bit on those to take. Empty when the points do not lead there.
   */
  private fun way(m: GuestMemory): List<Spot> {
    val passed = m.u8(ROUTE + 0xb9)
    if (m.i32(ROUTE_STATE) != 2 || passed > 64) return emptyList()
    val question = List(2 + (passed + 1) / 2) { m.i32(if (it < 2) ROUTE + it * 4 else ROUTE + ENTRIES + (it - 2) * 4) } + passed
    if (question != asked) {
      asked = question
      found = follow(m, passed)
    }
    return found
  }

  private fun follow(m: GuestMemory, passed: Int): List<Spot> {
    val turnings = m.pointer(TURNINGS)
    val turningCount = m.i32(TURNINGS + 4)
    if (turnings == 0 || turningCount !in 0..0x2000) return emptyList()
    fun road(number: Int) = if (number in 0 until 0x800) m.pointer(ROADS + number * 4) else 0
    fun address(p: Point) = road(p.road) + 0x8c + p.index * POINT_SIZE
    fun exists(p: Point) = road(p.road) != 0 && p.index >= 0 && p.index < m.s16(road(p.road) + 0x34)
    fun point(pointer: Int): Point {
      val number = if (pointer == 0) -1 else m.i32(pointer + 0xc) and 0x7ff
      return Point(number, (pointer - road(number) - 0x8c) / POINT_SIZE)
    }
    fun turning(number: Int): Turning {
      val at = turnings + number * 0x20
      return Turning(Point(m.s16(at + 10), m.s16(at + 6)), Point(m.s16(at + 8), m.s16(at + 4)), m.i32(at + 12))
    }
    val start = point(m.pointer(ROUTE))
    val goal = point(m.pointer(ROUTE + 4))
    if (!exists(start) || !exists(goal)) return emptyList()

    // The direction it starts in is not kept.
    for (forward in listOf(false, true)) {
      val way = ArrayList<Spot>()
      var at = start
      var with = forward
      var next = 0
      for (step in 0 until 1000) {
        if (!exists(at)) break
        way += Spot(m.f32(address(at)), m.f32(address(at) + 4))
        var taken: Turning? = null
        while (next < passed && taken == null) {
          val entry = m.u16(ROUTE + ENTRIES + next * 2)
          val turning = turning(entry and 0x1fff)
          if (entry and 0x1fff >= turningCount || turning.from != at) break
          if (entry and 0x2000 != 0) taken = turning
          next++
        }
        if (taken == null && next == passed && at == goal) return way
        // Where a road ends in another one, the game does not count it as a turning.
        for (i in 0..1) if (taken == null) {
          val number = m.u16(address(at) + 0x1c + i * 2)
          if (number < turningCount) taken = turning(number).takeIf { it.joins(with) }
        }
        if (taken != null) {
          with = with xor taken.turns
          at = taken.to
        } else {
          at = Point(at.road, at.index + if (with) 1 else -1)
        }
      }
    }
    return emptyList()
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The texture that [textures] has, or 0. */
  private var mapped = 0

  /** The city with its roads. The game keeps it in memory while it shows its small map. */
  private fun pictures(m: GuestMemory) {
    val texture = texture(m, "TRACKMAP" + m.i32(TRACK))
    if (texture == 0 || texture == mapped) return
    // The game draws it without its alpha.
    val city = GuestTexture.read(m, texture + DIRECT3D)?.opaque() ?: return
    textures = mapOf("city" to city, "course" to RoadCoursePicture(city))
    mapped = texture
  }

  /** The game's record of a texture that came alone in a pack of the same name, or 0. */
  private fun texture(m: GuestMemory, name: String): Int {
    var pack = m.pointer(PACKS)
    for (i in 0 until 100) {
      if (pack == 0 || pack == PACKS) return 0
      if (m.text(pack + 8, name)) {
        val header = m.pointer(pack + 0x70)
        val table = if (header == 0) 0 else m.pointer(header + 0x74)
        val entry = if (table == 0) 0 else m.pointer(table + 4)
        return if (entry != 0 && m.text(entry + 0xc, name)) m.pointer(entry) else 0
      }
      pack = m.pointer(pack)
    }
    return 0
  }

  internal companion object {
    const val STATE = 0x429574
    const val IN_THE_CITY = 6
    const val MODE = 0x41ca78
    const val CAREER = 1
    const val PLAYER = 0x449b4c // of the pointer to the first one
    const val PLAYERS = 0x449b5c
    const val MANAGER = 0x449b78
    const val RACE = 0x449bb8
    const val CARS = 0x449b20
    const val CLOCK = 0x42913c
    const val DRIFTERS = 0x428588
    const val MINIMAP = 0x3fa47c
    const val PACKS = 0x3f6ba0
    const val MONEY = 0x405aa4
    const val UNITS = 0x40741a

    // What was chosen for the race.
    const val TRACK = 0x3ccba0
    const val RACE_KIND = TRACK + 0x10
    const val ONE_WAY = TRACK + 0x14
    private const val DRIFT = TRACK + 0x39
    private const val SHORT_TRACK = TRACK + 0x43
    private const val DRIFT_TOO = 0x449ba4
    private const val SHORT_TRACK_TOO = 0x449bac

    // The way to the goal: where that is, the way itself, and what it goes over.
    const val GOAL = 0x3fc510
    const val ROUTE = 0x3da9a0
    const val ROUTE_STATE = 0x3d92c4
    const val ENTRIES = 0x38
    const val ROADS = 0x43da1c
    const val TURNINGS = 0x43d860
    const val POINT_SIZE = 0x38

    // Of a player.
    const val DISPLAY = 0x9a4
    const val WANTED = 0x258
    const val DRIVES = 0x40000

    // Of a car.
    const val FACING = 0x40c
    const val SPEED = 0x430
    const val GEAR = 0x434
    const val REVS = 0x440
    const val BOTTLE = 0x454
    const val ACTIVE = 0x550

    // Of a race.
    const val RACERS = 0xbd0
    const val LAPS = 0xbe8
    private const val FIRST_RECORD = 0xbf6

    /** The functions of the display's record. */
    const val DISPLAY_KIND = 0x353504

    /** The table of the race in that record, and what it shows for. */
    const val BOARD = 0x40
    const val TABLE = 0x800000

    /** A time that is not set. */
    const val NEVER = Int.MAX_VALUE
    const val AWAY = 512f

    /** The name of the picture on a race that he has won. */
    private const val CROSS = 0xb90f50bb.toInt()

    /** Where the texture for Direct3D is in the game's record of it. */
    const val DIRECT3D = 0x10

    /** In the game's numbers. 4 is the player, and 19 the line where a race starts, which the map's picture has. */
    val KINDS = mapOf(
      3 to RoadMark.Rival, 5 to RoadMark.Showcase, 6 to RoadMark.SafeHouse, 7 to RoadMark.Paint, 8 to RoadMark.Body,
      9 to RoadMark.Audio, 10 to RoadMark.Performance, 11 to RoadMark.CarLot, 12 to RoadMark.Circuit, 13 to RoadMark.Drag,
      14 to RoadMark.StreetX, 15 to RoadMark.Drift, 16 to RoadMark.Sprint, 17 to RoadMark.League, 18 to RoadMark.OffRoad,
    )
  }
}
