// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/NeedForSpeedCarbon.cpp and NeedForSpeedLater.h, github.com/ARMSX2/ARMSX2, 2b4df4a).
// The addresses are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Need for Speed: Carbon, the French disc. */
internal class CarbonReader : GameReader {
  private class Drive(val player: Int, val car: Int, val display: Int)

  /** The records of the one player, while there is a display for him. Two of them would have half a screen each. */
  private fun drive(m: GuestMemory): Drive? {
    val list = if (m.i32(PLAYERS + 8) == 1) m.pointer(PLAYERS) else 0
    val player = if (list == 0) 0 else m.pointer(list)
    if (player == 0 || m.i32(player + 4) != PLAYER_KIND) return null
    val car = m.pointer(player + 0x3c)
    val display = m.pointer(player + 0x6c)
    if (car == 0 || display == 0 || m.i32(display) != DISPLAY_KIND || m.i32(display + 4) != display + 0x10) return null
    return Drive(player, car, display)
  }

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    // It has some gauges in every case while he drives, and none in the menus, films and messages.
    val d = drive(m)?.takeIf { m.i32(it.display + SHOWN) and ALWAYS != 0 } ?: return false
    if (!car(m, d, f)) return false
    val race = findRace(m, d)
    race(m, race, f)
    if (m.i32(d.display + SHOWN) and SHOWS_CHASE != 0) chase(m, d, if (race.kind == PURSUIT_TAG) 3f else 5f, f)
    crew(m, d, f)
    map(m, d, race, f)
    f[Field.Money] = money(m, race, f)
    pictures(m, race, f[Field.Scene])
    return true
  }

  // ---- The car ----

  /** The part of a car that is for one of its uses, by the number of that. 0 when it has none. */
  private fun part(m: GuestMemory, car: Int, number: Int): Int {
    val list = if (car == 0) 0 else m.pointer(car + 4)
    val begin = if (list == 0) 0 else m.pointer(list)
    val end = if (list == 0) 0 else m.pointer(list + 4)
    if (begin == 0 || end - begin !in 0..100 * 8) return 0
    return (begin until end step 8).firstOrNull { m.i32(it) == number }?.let { m.pointer(it + 4) } ?: 0
  }

  /** What the game keeps for the player's profile. */
  private fun profile(m: GuestMemory): Int {
    val options = m.pointer(OPTIONS)
    val profiles = if (options == 0) 0 else m.pointer(options + 0xd4)
    return if (profiles == 0) 0 else m.pointer(profiles)
  }

  /** A bar that is full at 1, or -1 when there is nothing to show. */
  private fun full(full: Float) = if (full >= 0) (min(full, 1f) * 1000).toInt() else -1

  private fun car(m: GuestMemory, d: Drive, f: GamePanelFrame): Boolean {
    val body = part(m, d.car, BODY)
    val engine = part(m, d.car, ENGINE)
    val gears = part(m, d.car, GEARS)
    val limits = if (engine == 0) 0 else m.pointer(engine + 0xec)
    if (body == 0 || limits == 0 || gears == 0) return false
    val speed = abs(m.f32(body + 0x68))
    val revs = m.f32(engine + 0x118)
    val most = m.f32(limits + 0x54)
    val red = m.f32(limits + 0x58)
    val gear = m.i32(gears + 0x38)
    if (!(speed < 300) || !(revs >= 0 && revs < 20000) || !(red > 0 && red <= most) || !(most < 20000) || gear !in 0..9) return false
    val profile = profile(m)
    f[Field.Miles] = if (profile == 0 || m.u8(profile + UNITS) != 1) 1 else 0
    f[Field.Speed] = (speed * if (f[Field.Miles] != 0) Road.MILES else Road.KILOMETRES).toInt()
    f[Field.Gear] = if (gear == 0) 0 else if (gear == 1) Road.NEUTRAL else gear - 1
    f[Field.Revs] = revs.toInt()
    f[Field.DialEnd] = if (most <= 8000) 8000 else 10000 // the game has a picture for each
    f[Field.RedLine] = min(red.toInt(), f[Field.DialEnd])

    val bottle = m.pointer(engine + 0xcc)
    f[Field.Nitrous] = if (bottle != 0 && m.f32(bottle + 0x10) > 0) full(m.f32(engine + 0xa4)) else -1
    f[Field.SlowMotion] = full(m.f32(d.player + 0x7c))
    // Its full steps are written beside the gauge, which shows how much of the next one there is. In a race it is dark.
    val fame = part(m, d.car, FAME)
    val gauge = m.pointer(HEAT)
    val lit = gauge != 0 && m.i32(gauge) == HEAT_KIND && m.u8(gauge + 0x28) != 0
    val heat = if (fame != 0 && lit) m.f32(fame + 0x1c) else 0f
    f[Field.Heat] = if (heat > 0 && heat < 20) (heat * 1000).toInt() else 0
    return true
  }

  /** The one of his crew who drives with him, or 0. */
  private fun wingman(m: GuestMemory, d: Drive): Int = part(m, d.car, DRIVER).let { if (it == 0) 0 else m.pointer(it + 0x28c) }

  private fun crew(m: GuestMemory, d: Drive, f: GamePanelFrame) {
    f[Field.Crew] = -1
    val mind = part(m, wingman(m, d), MIND)
    if (mind == 0) return
    val ready = m.f32(mind + 0x64)
    val kind = m.i32(mind + 0x70)
    if (!(ready >= 0 && ready <= 1) || kind !in 2..4) return // the game has a sign for these
    f[Field.Crew] = (ready * 1000).toInt()
    f[Field.Wingman] = kind - 1
  }

  /** What he owns is in the menu only. Without a race he is in his career. */
  private fun money(m: GuestMemory, race: Race, f: GamePanelFrame): Int {
    val profile = profile(m)
    val money = if (profile == 0) -1 else m.i32(profile + MONEY)
    return if (race.kind == NO_RACE && f[Field.Chase] == 0 && money >= 0) money else -1
  }

  // ---- The race ----

  /** [own] is what the game keeps for the player in it, as for each of its drivers. */
  private class Race(val status: Int, val race: Int, val own: Int, val kind: Int, val laps: Int, val cars: Int)

  private fun driver(status: Int, index: Int) = status + DRIVERS + index * DRIVER_SIZE

  private fun findRace(m: GuestMemory, d: Drive): Race {
    fun none(kind: Int) = Race(0, 0, 0, kind, 0, 0)
    val status = m.pointer(STATUS)
    if (status == 0 || m.i32(status + 0xe7c) != 1) return none(NO_RACE)
    val race = m.pointer(status + 0xe84)
    val own = if (race == 0) 0 else m.pointer(race + 4)
    val cars = m.i32(status + 0xe70)
    val kind = if (own == 0) -1 else m.u8(own + 0x2b).toByte().toInt()
    if (cars !in 1..MOST_DRIVERS || kind !in 0..LAST_KIND) return none(UNKNOWN_RACE)
    val laps = if (kind == PURSUIT_KNOCKOUT) cars + 1 else m.u8(own + 0x28)
    // The game knows its cars by numbers.
    val all = m.pointer(CARS)
    val number = if (all == 0) 0 else (0 until m.i32(CARS + 8).coerceIn(0, 40)).firstOrNull { m.i32(all + it * 8 + 4) == d.car }?.let { m.i32(all + it * 8) } ?: 0
    val place = (0 until cars).firstOrNull { number != 0 && m.i32(driver(status, it)) == number } ?: return none(UNKNOWN_RACE)
    return Race(status, race, driver(status, place), kind, laps, cars)
  }

  private fun race(m: GuestMemory, race: Race, f: GamePanelFrame) {
    f[Field.Covered] = -1
    if (race.kind < 0 || race.kind == CHALLENGE) return
    // In some of them the game takes away what else he could use, and has its bars dark.
    if (race.kind in DRIFT..CANYON) f[Field.SlowMotion] = -1
    if (race.kind in CANYON..PURSUIT_KNOCKOUT || m.u8(race.race + 0x1f) == 0) f[Field.Nitrous] = -1
    if (race.kind == DRIFT || race.kind == CANYON_DRIFT) points(m, f)
    val sum = m.f32(race.own + SUM)
    if (race.kind == CANYON && sum >= 0 && sum < 1e8f) {
      f[Field.Shown] = f[Field.Shown] or RaceText.POINTS
      f[Field.Score] = sum.roundToInt()
    }
    val hasPoints = f[Field.Shown] and RaceText.POINTS != 0
    val hasTable = race.cars > 1 && !hasPoints
    val rank = m.i32(race.own + 0x34)
    if (hasTable && rank in 1..race.cars) {
      f[Field.Shown] = f[Field.Shown] or RaceText.RANK
      f[Field.Rank] = rank
      f[Field.Cars] = race.cars
    }
    way(m, race, f)
    if (race.kind == SPEED_TRAPS) f[Field.Shown] = f[Field.Shown] or RaceText.SPEEDS
    if (!hasPoints) time(m, race, f)
    if (hasTable) table(m, race, f)
  }

  /** In a drift he is alone on the road. The game has a tree of the drivers with their points, by their numbers, of which his is 0. */
  private fun points(m: GuestMemory, f: GamePanelFrame) {
    class Entry(val number: Int, val at: Int, val points: Int)
    val entries = ArrayList<Entry>()
    val board = m.pointer(DRIFT_BOARD)
    val next = ArrayDeque(listOf(if (board == 0) 0 else m.pointer(board + 0xfc)))
    while (next.isNotEmpty() && entries.size < 16) {
      val at = next.removeLast()
      if (at == 0) continue
      entries += Entry(m.i32(at + 0x10), at, m.i32(at + 0x20))
      next += m.pointer(at)
      next += m.pointer(at + 4)
    }
    entries.sortWith(compareByDescending<Entry> { it.points }.thenBy { it.number })
    for ((i, e) in entries.take(Road.BOARD_ROWS).withIndex()) {
      val points = e.points.coerceIn(0, 99999999)
      Road.racer(m, f, e.at + 0x4c, if (e.number == 0) 1 else 0, points)
      if (e.number != 0) continue
      f[Field.Shown] = f[Field.Shown] or RaceText.POINTS or RaceText.RANK
      f[Field.Score] = points
      f[Field.Rank] = i + 1
      f[Field.Cars] = entries.size
    }
  }

  /** A clock of the game, which can stand still. */
  private fun seconds(m: GuestMemory, clock: Int): Float {
    val past = m.f32(clock + 4)
    return if (m.u8(clock + 8) != 0) past + m.f32(CLOCK) - m.f32(clock) else past
  }

  /**
   * How much of the way there is behind him, in per cent. The game marks the end of his race at the finish, but also when he has lost
   * it on the way, and then says 100 for both. What there is of his lap stays as it was at that moment.
   */
  private fun covered(m: GuestMemory, driver: Int) = m.f32(driver + if (m.u8(driver + FINISHED) != 0) 0x48 else 0x3c).coerceIn(0f, 100f)

  /** The gates of some races, the laps, or how much of the way there is behind him. */
  private fun way(m: GuestMemory, race: Race, f: GamePanelFrame) {
    val traps = race.kind == SPEED_TRAPS
    if (traps || race.kind == TOLLBOOTH) {
      val all = if (traps) m.i32(race.status + 0x1ba8) else m.i32(race.status + 0xebc) + 1
      val arrived = m.u8(race.own + FINISHED) != 0 && covered(m, race.own) > 98
      val passed = m.i32(race.own + if (traps) 0x98 else 0x54) + if (!traps && arrived) 1 else 0
      if (all !in 1..99 || passed < 0) return
      f[Field.Gate] = min(passed, all)
      f[Field.Gates] = all
      return
    }
    val lap = m.i32(race.own + 0x4c) + 1
    if (race.laps > 1 && lap >= 1) {
      f[Field.Shown] = f[Field.Shown] or RaceText.LAP
      f[Field.Lap] = min(lap, race.laps)
      f[Field.Laps] = race.laps
    } else {
      f[Field.Covered] = covered(m, race.own).roundToInt()
    }
  }

  /** The description of a race in the game's database. */
  private fun event(m: GuestMemory, race: Race): Int {
    val description = if (race.race == 0) 0 else m.pointer(race.race + 8)
    return if (description == 0) 0 else m.pointer(description)
  }

  /** The value that a description has under a key, or else the one it is derived from. */
  private fun word(m: GuestMemory, from: Int, key: Int): Int? {
    var description = from
    for (i in 0 until 10) {
      if (description == 0) return null
      val entries = m.pointer(description)
      val size = if (entries == 0) 0 else min(m.u16(description + 4), 512)
      for (entry in entries until entries + size * 12 step 12) {
        if (m.i32(entry) == key && m.u8(entry + 11) and 0x40 != 0) return m.i32(entry + 4)
      }
      description = m.pointer(description + 12)
    }
    return null
  }

  /** In a race against the clock it is what is left, with the seconds that he got at the gates. */
  private fun time(m: GuestMemory, race: Race, f: GamePanelFrame) {
    val limit = if (race.kind == TOLLBOOTH) Float.fromBits(word(m, event(m, race), TIME_LIMIT) ?: 0) else 0f
    val time = if (limit > 0) limit + m.f32(race.status + 0xe9c) - seconds(m, race.status + 0xe8c) else seconds(m, race.own + 0x180)
    if (!(time < 36000)) return
    f[Field.Shown] = f[Field.Shown] or RaceText.CLOCK
    f[Field.LapTime] = (max(time, 0f) * 1000).roundToInt()
  }

  /** The drivers by their places. What is beside a name is the time to him, or in a race of the speed traps the sum of his speeds. */
  private fun table(m: GuestMemory, race: Race, f: GamePanelFrame) {
    val drivers = (0 until race.cars).map { driver(race.status, it) }
    for (place in 1..race.cars) {
      if (f[Field.Board] == Road.BOARD_ROWS) break
      val driver = drivers.firstOrNull { m.i32(it + 0x34) == place } ?: continue
      val own = if (driver == race.own) 1 else if (m.i32(driver + 0x2c) == m.i32(race.own + 0x2c)) 2 else 0
      Road.racer(m, f, driver + 8, own, beside(m, race, driver, f[Field.Miles] != 0))
    }
  }

  private fun beside(m: GuestMemory, race: Race, driver: Int, miles: Boolean): Int {
    if (m.u8(driver + 0x41) != 0) return Road.NO_GAP
    val speeds = m.f32(driver + SUM) // in kilometres an hour
    if (race.kind == SPEED_TRAPS && speeds >= 0 && speeds < 99999) return (speeds * if (miles) Road.MILES / Road.KILOMETRES else 1f).roundToInt()
    // The times at each hundredth of the way, as far as both have come.
    val part = min(m.f32(driver + 0x3c), m.f32(race.own + 0x3c))
    val hundredth = if (part >= 0 && part <= 100) part.toInt() else 0
    if (hundredth == 0) return 0
    val gap = m.f32(driver + TIMES + hundredth * 4) - m.f32(race.own + TIMES + hundredth * 4)
    return if (abs(gap) < 3600) (gap * 1000).roundToInt() else Road.NO_GAP
  }

  // ---- The police ----

  /** [hold] is how long they need beside him before they have him, in seconds. */
  private fun chase(m: GuestMemory, d: Drive, hold: Float, f: GamePanelFrame) {
    val driver = part(m, d.car, DRIVER)
    val chase = if (driver == 0) 0 else m.pointer(driver + 0xbc)
    if (chase == 0) return
    val time = m.f32(chase + 0xc0)
    val held = m.f32(chase + 0xe8)
    val lost = m.f32(chase + 0x108)
    val left = m.f32(chase + 0x10c)
    val whole = m.f32(chase + 0x110) - 7 // the last seconds are not on the gauge
    val near = m.f32(chase + 0x11c)
    val all = m.i32(chase + 0x150)
    val wrecked = m.i32(chase + 0x154)
    val backup = if (m.i32(chase + 0x1f8) != 0) m.f32(chase + 0x1f4) else 0f
    if (!(time >= 0 && time < 360000) || !(abs(near) <= 1.01f) || !(held >= 0) || all !in 0..999 || wrecked !in 0..9999) return
    val cooldown = !(held > .03f) && (lost >= .05f || near <= -1)
    val caught = if (held > .03f) near + (1 - near) * min(held / hold, 1f) else near
    f[Field.Chase] = (if (cooldown) RoadChase.Cooldown else RoadChase.On).ordinal
    f[Field.ChaseTime] = (time * 1000).roundToInt()
    f[Field.Police] = all
    f[Field.Wrecked] = wrecked
    if (backup > 0 && backup < 3600) f[Field.Backup] = (backup * 1000).toInt()
    f[Field.Caught] = if (cooldown) -1000 else (caught * 1000).toInt().coerceIn(-1000, 1000)
    if (cooldown && whole > 0 && left >= 0) f[Field.Hidden] = ((1 - left / whole).coerceIn(0f, 1f) * 1000).toInt()
  }

  // ---- The map ----

  /** Where something is, and which way it heads. */
  private class Place(val east: Float, val north: Float, private val eastAhead: Float, private val northAhead: Float) {
    val facing get() = (Math.toDegrees(atan2(eastAhead, northAhead).toDouble()).roundToInt() + 360) % 360
  }

  private fun place(m: GuestMemory, car: Int): Place? {
    // The world's first axis goes to the south, its third one to the east.
    val body = m.pointer(car + 0x58)
    val move = if (body == 0) 0 else m.pointer(body + 0x30)
    val state = if (move == 0) 0 else m.pointer(move)
    if (state == 0) return null
    val eastAhead = m.f32(state + 0xa8)
    val northAhead = -m.f32(state + 0xa0)
    return if (abs(eastAhead) < 2 && abs(northAhead) < 2) Place(m.f32(state + 0x18), -m.f32(state + 0x10), eastAhead, northAhead) else null
  }

  private fun map(m: GuestMemory, d: Drive, race: Race, f: GamePanelFrame) {
    val car = place(m, d.car) ?: return
    val region = CarbonMap.regionOf(car.east, car.north)
    if (region == 0) return
    val square = CarbonMap.REGIONS[region - 1].square
    f[Field.Scene] = region
    f[Field.East] = square.east(car.east)
    f[Field.North] = square.north(car.north)
    f[Field.Facing] = car.facing

    fun mark(east: Float, north: Float, kind: RoadMark, colour: Int, heading: Int) {
      if (!square.has(east, north)) return
      val at = f[Field.Nearby]
      if (Road.mark(f, MOST_MARKS, square, east, north, kind, colour)) f.values[Field.Points.ordinal + RoadSign.HEADING_AT + at] = heading
    }
    val wingman = wingman(m, d)
    // The game has a list of cars for each thing that they are.
    fun cars(number: Int, kind: RoadMark, colour: Int) {
      val list = LISTS + number * LIST_SIZE
      val first = m.pointer(list)
      if (first == 0) return
      for (i in 0 until m.i32(list + 8).coerceIn(0, 40)) {
        val other = m.pointer(first + i * 4)
        val place = (if (other == 0) null else place(m, other - BODY_IN_CAR)) ?: continue
        mark(place.east, place.north, kind, if (other == wingman) 0x9bff41 else colour, place.facing)
      }
    }
    // The police comes first, for they are the ones to look out for.
    if (f[Field.Chase] != 0) cars(POLICE, RoadMark.Police, 0x4f7dff)
    cars(ROADBLOCKS, RoadMark.Roadblock, 0xffffff)
    if (race.kind < 0) return
    marks(m) { at -> if (m.u8(at) == CHECKPOINT) mark(m.f32(at + 0x10), m.f32(at + 0x14), RoadMark.Checkpoint, m.i32(at + 0x20) and 0xffffff, -1) }
    cars(RIVALS, RoadMark.Rival, 0xf29000)
  }

  /** Goes over what the game marks on its maps, of which each has a kind, flags, a place and a colour. */
  private inline fun marks(m: GuestMemory, use: (Int) -> Unit) {
    val marks = m.pointer(MARKS)
    val list = if (marks == 0) 0 else m.pointer(marks + 0x300)
    if (list == 0) return
    for (i in 0 until m.i32(marks + 0x2f8).coerceIn(0, 280)) {
      val at = m.pointer(list + i * 4)
      if (at != 0 && m.u8(at + 1) and 3 == 3 && Road.isPlace(m.f32(at + 0x10), m.f32(at + 0x14))) use(at)
    }
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  private var fixed: Map<String, GuestPicture>? = null
  private var wait = 0

  /** What the course that [textures] has was read for. */
  private var shown = 0L

  /** Sees to it that [textures] has the signs and letters, which stay, and as numbers the places on the map and the course of the race. */
  private fun pictures(m: GuestMemory, race: Race, region: Int) {
    val now = event(m, race).toLong() shl 32 or (region * 100L + race.kind + 2)
    if (now != shown) wait = 0
    val soon = wait-- <= 0
    if (soon) wait = PAUSE
    if (fixed == null && soon) fixed = CarbonSigns.read(m)
    val fixed = fixed ?: return
    if (region == 0) return
    val square = CarbonMap.REGIONS[region - 1].square
    var found = textures ?: fixed
    fun put(name: String, numbers: FloatArray) {
      if (!numbers.contentEquals((found[name] as RoadNumbers?)?.numbers)) found = found + (name to RoadNumbers(numbers))
    }
    put("places", places(m, square))
    // The game marks the course on its roads, of which there are thousands.
    if (soon) put("course", course(m, race, square))
    shown = now
    textures = found
  }

  /** What the game marks on this part of the world: a place, the number of its sign, and its colour. */
  private fun places(m: GuestMemory, square: MapSquare): FloatArray {
    val rows = arrayListOf(0f, 0f, -1f, 0f) // so that there is a picture also without any of them
    marks(m) { at ->
      val east = m.f32(at + 0x10)
      val north = m.f32(at + 0x14)
      if (m.u8(at) != CHECKPOINT && square.has(east, north)) {
        val colour = m.i32(at + 0x20) and 0xffffff
        val number = CarbonSigns.numberOf(m.i32(at + 0x24), colour)
        if (number >= 0) rows += listOf(square.east(east).toFloat(), square.north(north).toFloat(), number.toFloat(), colour.toFloat())
      }
    }
    return rows.toFloatArray()
  }

  /** Where the finish of a race is, which is one of the places in its world that the game waits for him at. */
  private fun finish(m: GuestMemory, race: Race): Place? {
    val number = if (race.kind < 0) null else word(m, event(m, race), FINISH)
    val first = if (number == null) 0 else m.pointer(WAITING)
    var at = first
    for (i in 0 until 1000) {
      if (at == 0) return null
      val named = m.pointer(at + 4)
      if (named != 0 && m.i32(named + 0x10) == number) return Place(m.f32(at + 0x5c), -m.f32(at + 0x54), m.f32(at + 0x4c), -m.f32(at + 0x44))
      at = m.pointer(at + 0x20)
      if (at == first) return null
    }
    return null
  }

  /**
   * The course of a race is a mark on parts of the game's network of roads, each of which goes from one of its points to another. The
   * first row is for the finish, with its direction in place of the sign.
   */
  private fun course(m: GuestMemory, race: Race, square: MapSquare): FloatArray {
    val finish = finish(m, race)?.takeIf { square.has(it.east, it.north) }
    val rows = ArrayList<Float>()
    rows += if (finish == null) listOf(0f, 0f, -1f, 0f)
      else listOf(square.east(finish.east).toFloat(), square.north(finish.north).toFloat(), finish.facing.toFloat(), 1f)
    val first = m.pointer(ROADS)
    val points = m.pointer(ROAD_POINTS)
    if (race.kind < 0 || first == 0 || points == 0) return rows.toFloatArray()
    val roads = (0 until m.i32(ROAD_COUNT).coerceIn(0, 20000)).map { first + it * ROAD_SIZE }
      .filter { m.u16(it + 10) and (IN_COURSE or LEFT_OUT) == IN_COURSE }.map { m.u16(it) to m.u16(it + 2) }
    val meet = HashMap<Int, Int>() // how many of them meet at each point
    for ((from, to) in roads) for (end in listOf(from, to)) meet.merge(end, 1, Int::plus)
    val goOn = HashMap<Int, Int>() // how many of those have another one at their other end
    for ((from, to) in roads) {
      if (meet.getValue(to) > 1) goOn.merge(from, 1, Int::plus)
      if (meet.getValue(from) > 1) goOn.merge(to, 1, Int::plus)
    }
    for ((from, to) in roads) {
      // Where the course turns off, the road straight on has the mark as well, up to its next point. That is no way to go. The first
      // and the last road have nothing beyond them either, but only one other to go on with.
      if (meet[from] == 1 && (goOn[to] ?: 0) > 1 || meet[to] == 1 && (goOn[from] ?: 0) > 1) continue
      for (end in listOf(from, to)) {
        val point = points + end * POINT_SIZE
        rows += square.east(m.f32(point + 8)).toFloat()
        rows += square.north(-m.f32(point)).toFloat()
      }
    }
    return rows.toFloatArray()
  }

  internal companion object {
    const val PLAYERS = 0x49817c
    const val PLAYER_KIND = 0x3c57f0
    const val DISPLAY_KIND = 0x3b4fb0
    const val HEAT = 0x46aaf8
    const val HEAT_KIND = 0x3b47b4
    const val OPTIONS = 0x46a7ec
    const val CLOCK = 0x4974e8
    const val STATUS = 0x46ae7c
    const val CARS = 0x46f4dc
    const val LISTS = 0x46e244
    const val MARKS = 0x46ae8c
    const val DRIFT_BOARD = 0x46ae9c
    private const val WAITING = 0x46ae70

    // Of the display: the bits that it goes by.
    const val SHOWN = 0x20
    const val ALWAYS = 0x10000000
    const val SHOWS_CHASE = 0x20000000

    // Of the profile.
    const val UNITS = 0x2420c
    const val MONEY = 0x24310

    // The parts of a car, whose numbers are the addresses of functions.
    const val BODY = 0x11c90
    const val ENGINE = 0x11c30
    const val GEARS = 0x11c10
    const val DRIVER = 0x11980
    const val MIND = 0x12b40
    const val FAME = 0x12b30
    const val BODY_IN_CAR = 0xac

    // The lists of cars.
    const val LIST_SIZE = 0x38
    const val RIVALS = 3
    const val POLICE = 4
    const val ROADBLOCKS = 11

    /** So many marks have room before their headings. */
    private const val MOST_MARKS = RoadSign.HEADING_AT / 2

    /** Of a mark for a gate that he has to go through. */
    private const val CHECKPOINT = 19

    // Of the race.
    const val DRIVERS = 0x20
    const val DRIVER_SIZE = 0x390
    private const val MOST_DRIVERS = 8
    const val FINISHED = 0x46
    const val SUM = 0x144 // of a driver's speeds or points
    const val TIMES = 0x1dc
    private const val TIME_LIMIT = 0x7585f041
    private const val FINISH = 0xb0a24adc.toInt()

    // Which kind of race it is.
    private const val UNKNOWN_RACE = -2 // there is one, but not as it is known here
    private const val NO_RACE = -1
    const val TOLLBOOTH = 4
    const val SPEED_TRAPS = 5
    const val CHALLENGE = 8 // to get away from the police, for one
    const val DRIFT = 11
    private const val CANYON_DRIFT = 12
    private const val CANYON = 13
    private const val PURSUIT_TAG = 14
    private const val PURSUIT_KNOCKOUT = 15
    private const val LAST_KIND = 16

    // The roads.
    const val ROADS = 0x4b6194
    const val ROAD_POINTS = 0x4b6190
    const val ROAD_COUNT = 0x4b614c
    private const val ROAD_SIZE = 22
    private const val POINT_SIZE = 32
    private const val IN_COURSE = 0x8000
    private const val LEFT_OUT = 0x800

    /** About a second, in readings. */
    private const val PAUSE = 30
  }
}
