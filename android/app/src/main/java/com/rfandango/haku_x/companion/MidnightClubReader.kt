// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/MidnightClub3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Midnight Club 3, the DUB Edition and its Remix. */
internal class MidnightClubReader(private val at: Addresses) : GameReader {
  /** Both games have the same data in the same order. */
  class Addresses(
    val flow: Int, val clock: Int, val players: Int, val race: Int, val racers: Int, val career: Int, val mode: Int, val cities: Int,
    /** The number of the race that the game's arrow leads to, or -1. */
    val target: Int,
    val borders: Int, val pictures: Int, val classes: Int,
    /** How many policemen there are, and the first of the pointers to them. */
    val police: Int, val policeCars: Int,
    /** The functions of a player's record in a race. */
    val playerEntry: Int,
    val cityCount: Int,
    // Of the record of the career: his money, his races, and the name of the place that he has chosen on the map.
    val money: Int, val careerRaces: Int, val chosen: Int,
  )

  private class Records(val player: Int, val vehicle: Int, val display: Int, val race: Int)

  /** The one player who is driving, by the game's own conditions for drawing its display, or null. */
  private fun find(m: GuestMemory): Records? {
    val players = m.pointer(at.players)
    val player = if (players != 0 && m.i32(players + 0x28) == 1) m.pointer(players + 8) else 0
    val vehicle = if (player == 0) 0 else m.pointer(player + 0x14)
    val display = if (player == 0) 0 else m.pointer(player + 0x58)
    val races = m.pointer(at.race)
    val race = if (races == 0) 0 else m.pointer(races + 4)
    val flow = m.pointer(at.flow)
    val clock = m.pointer(at.clock)
    if (vehicle == 0 || display == 0 || race == 0 || flow == 0 || clock == 0) return null
    // It draws nothing or only messages while a menu is up, before a race and after its end.
    val phase = m.i32(clock + 4)
    if (m.i32(flow + 4) != DRIVING || m.u8(flow + 9) != 0 || phase !in 0..31 || NOTHING_DRAWN ushr phase and 1 != 0) return null
    return Records(player, vehicle, display, race)
  }

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val r = find(m) ?: return false
    if (!car(m, r, f) || !race(m, r, f)) return false
    map(m, r, f)
    // The map in the menu of the career says how much he has.
    val record = career(m)
    f[Field.Money] = if (record == 0) -1 else max(m.i32(record + at.money), 0)
    pictures(m, r, f)
    return true
  }

  private fun career(m: GuestMemory): Int {
    val career = if (m.i32(at.mode) == CAREER) m.pointer(at.career) else 0
    return if (career == 0) 0 else m.pointer(career + 0xc)
  }

  private fun thousandths(part: Float) = (part.coerceIn(0f, 1f) * 1000).roundToInt()

  // ---- The car ----

  private fun car(m: GuestMemory, r: Records, f: GamePanelFrame): Boolean {
    val car = m.pointer(r.vehicle + 8)
    val engine = if (car == 0) 0 else m.pointer(car + 0x10)
    val gears = if (car == 0) 0 else m.pointer(car + 0x14)
    val body = m.pointer(r.vehicle + 0x14)
    val kind = if (body == 0) 0 else m.pointer(body + 0xc)
    val needle = m.pointer(r.display + SPEEDOMETER)
    if (engine == 0 || gears == 0 || kind == 0 || needle == 0) return false
    val speed = abs(m.f32(car + 0xb0))
    val revs = m.f32(engine + 8) * TURNS
    val most = m.f32(engine + 0x40) * TURNS
    val red = m.f32(engine + 0x44) * TURNS
    val scale = m.f32(needle + 0x3c) // of the dial: its end is at 1
    val damage = m.f32(body + 0x24)
    val withstands = m.f32(kind + 0xc)
    val gear = m.i32(gears + 0x14)
    if (speed !in 0f..300f || revs !in -100f..30000f || most !in 1000f..30000f || red !in 500f..30000f || scale !in .001f.. .02f ||
      !(damage >= 0) || !(withstands > 0) || gear !in 0..8) return false
    f[Field.Miles] = 1
    f[Field.Speed] = (speed * Road.MILES).toInt()
    f[Field.Dial] = (1 / scale).roundToInt()
    f[Field.Gear] = if (gear == 0) 0 else if (gear == 1) Road.NEUTRAL else gear - 1
    f[Field.Revs] = max(0, revs.toInt())
    f[Field.RedLine] = red.roundToInt()
    f[Field.DialEnd] = most.roundToInt()
    f[Field.Condition] = 100 - (min(damage / withstands, 1f) * 100).toInt()

    // The bottles of nitrous, of which the display shows five at the most and in some races none.
    val bottles = m.pointer(car + 0x180)
    val all = if (bottles == 0) 0 else min(m.s16(bottles + 0xe), 5)
    if (all > 0 && m.u8(car + 0x14c) and 8 == 0) {
      f[Field.Magazine] = all
      f[Field.Clip] = m.s16(bottles + 0x12).coerceIn(0, all)
      val rest = m.f32(bottles + 0x1c) // of the one that he is using
      if (m.u8(bottles + 0x20) != 0 && rest in 0f..1f) f[Field.Nitrous] = thousandths(rest)
    }

    // What drives him forward for a moment: the slipstream of another car, or the wheels that he lets spin before he starts.
    val slipstream = m.pointer(car + 0x184)
    val spin = m.f32(car + 0x150)
    val behind = if (slipstream == 0) 0f else m.f32(slipstream + 0x24)
    if (slipstream != 0 && spin == 0f && behind in 0f..100f) {
      f[Field.Boost] = thousandths(behind)
    } else if (m.u8(car + 0x14e).toByte() > 0 && spin in 0f..100f) {
      f[Field.Turbo] = 1
      f[Field.Boost] = thousandths(spin)
    }

    // He earns the special move bit by bit and keeps up to five of them.
    val special = m.i32(r.player + 0xf8)
    val kept = m.i32(r.player + 0xd0)
    val next = m.f32(r.player + 0xd4)
    val rest = m.f32(r.player + 0xd8)
    if (special in 0..2 && kept >= 0 && next in 0f..100f) {
      f[Field.MidnightClubSpecial] = special + 1
      f[Field.MidnightClubKept] = min(kept, 5)
      f[Field.MidnightClubNext] = thousandths(next)
      if (m.i32(r.player + 0xf4) == IN_USE) f[Field.MidnightClubUsed] = 1 + if (rest in 0f..1f) thousandths(rest) else 0
    }
    return true
  }

  // ---- The race ----

  private fun isAnyOrder(kind: Int) = kind in UNORDERED until ORDERED
  private fun isInOrder(kind: Int) = kind in ORDERED until CAPTURE_THE_FLAG || kind == FRENZY || kind == AUTOCROSS || kind == TRACK
  private fun hasCheckpoints(kind: Int) = isAnyOrder(kind) || isInOrder(kind)

  /** What the race has of one of the cars in it, by its number. The player is the first. */
  private fun entry(m: GuestMemory, race: Int, number: Int): Int {
    val list = m.pointer(race + 0x65c)
    return if (list == 0) 0 else m.pointer(list + number * 4)
  }

  private fun racerCount(m: GuestMemory): Int {
    val racers = m.pointer(at.racers)
    return if (racers == 0) 0 else m.i32(racers + 0x28).coerceIn(0, MOST_RACERS)
  }

  /** The number that the career has for one of the others, or -1. */
  private fun hookman(m: GuestMemory, racer: Int): Int {
    val person = m.pointer(racer + 0x4c)
    return if (person == 0) -1 else m.i32(person + 0x88)
  }

  private fun race(m: GuestMemory, r: Records, f: GamePanelFrame): Boolean {
    val kind = m.i32(r.race + 0x10)
    if (kind !in 0..TRACK) return false
    f[Field.Event] = kind
    for (field in listOf(Field.LapTime, Field.LastLap, Field.BestLap, Field.TimeLeft)) f[field] = RaceText.NO_TIME
    if (!hasCheckpoints(kind)) return true
    val own = r.race + OWN
    val gates = m.i32(r.race + GATES)
    val laps = if (kind == FRENZY) 0 else m.i32(r.race + LAPS)
    val rank = m.i32(own + 0x14)
    val left = m.i32(own + 0x18)
    val cars = racerCount(m)
    if (gates !in 0..MOST_GATES || laps !in 0..99) return true
    fun time(seconds: Float) = if (seconds in 0f..36000f) (seconds * 1000).toInt() else RaceText.NO_TIME
    val now = if (m.u8(own + 4) != 0) m.f32(own + 0x10) else m.f32(m.pointer(at.clock) + 0xc)
    f[Field.LapTime] = time(now)
    if (m.u8(r.race + 0x6f4) != 0) f[Field.TimeLeft] = time(m.f32(own + 0xc))
    f[Field.Shown] = RaceText.CLOCK
    if (kind != AUTOCROSS && cars > 1 && rank in 1..cars) {
      f[Field.Shown] = f[Field.Shown] or RaceText.RANK
      f[Field.Rank] = rank
      f[Field.Cars] = cars
    }
    if (laps > 1) {
      f[Field.Shown] = f[Field.Shown] or RaceText.LAP
      f[Field.Laps] = laps
      f[Field.Lap] = (laps - max(left - 1, 0)).coerceIn(1, laps)
      f[Field.LastLap] = time(now - m.f32(own + 0x1c))
    }
    // Alone on a closed course he has a time to beat, and each lap's is on the display.
    val times = if (kind == AUTOCROSS) m.pointer(r.display + LAP_TIMES) else 0
    if (times != 0) {
      f[Field.MidnightClubTarget] = max(time(m.f32(r.race + 0x1268)), 0)
      for (i in 0 until min(laps, 5)) {
        f.values[Field.Points.ordinal + RoadRacer.AT + i] = if (i == f[Field.Lap] - 1) f[Field.LastLap] else max(time(m.f32(times + 0xb4 + i * 4)), 0)
      }
    }
    f[Field.Gates] = gates
    if (isInOrder(kind)) {
      f[Field.Gate] = m.s16(own + 0x34).coerceIn(0, gates)
    } else {
      for (i in 0 until min(gates, 64)) if (m.i32(own + 0x4c + i / 32 * 4) ushr i % 32 and 1 != 0) {
        val passed = if (i < 32) Field.MidnightClubPassed else Field.MidnightClubPassedLater
        f[passed] = f[passed] or (1 shl i % 32)
        f[Field.Gate]++
      }
    }
    return true
  }

  // ---- The map ----

  private fun borders(m: GuestMemory, city: Int): MidnightClubBorders? {
    val from = at.borders + city * 0x20
    if (city !in 0 until at.cityCount) return null
    return MidnightClubBorders(m.f32(from), m.f32(from + 4), m.f32(from + 0x10), m.f32(from + 0x14)).takeIf { it.sane }
  }

  /** A car's place, and where it heads in degrees clockwise from the north. */
  private class Spot(val east: Float, val north: Float, val facing: Int)

  private fun spot(m: GuestMemory, vehicle: Int): Spot? {
    val body = if (vehicle == 0) 0 else m.pointer(vehicle + 0x1c)
    if (body == 0) return null
    // Rows of three: to the right, up, back, and the place.
    val backX = m.f32(body + 0x28)
    val backZ = m.f32(body + 0x30)
    val x = m.f32(body + 0x34)
    val z = m.f32(body + 0x3c)
    if (!(abs(backX) <= 2 && abs(backZ) <= 2) || !Road.isPlace(x, z)) return null
    return Spot(x, -z, (atan2(-backX, backZ) * 180 / PI.toFloat()).roundToInt().mod(360))
  }

  /** Adds a car to the marks. Where it heads is in a list of its own. */
  private fun mark(f: GamePanelFrame, map: MapSquare, spot: Spot, kind: RoadMark, colour: Int) {
    val before = f[Field.Nearby]
    if (Road.mark(f, MOST_MARKS, map, spot.east, spot.north, kind, colour)) f.values[Field.Points.ordinal + RoadSign.HEADING_AT + before] = spot.facing
  }

  private fun map(m: GuestMemory, r: Records, f: GamePanelFrame) {
    val small = m.pointer(r.display + SMALL_MAP)
    val city = if (small == 0) -1 else m.i32(small + CITY)
    val map = borders(m, city)?.square ?: return
    val spot = spot(m, r.vehicle) ?: return
    f[Field.Scene] = city + 1
    f[Field.East] = map.east(spot.east)
    f[Field.North] = map.north(spot.north)
    f[Field.Facing] = spot.facing
    if (!hasCheckpoints(f[Field.Event])) target(m, r, city, map, f)
    police(m, r, map, f)
    racers(m, r, map, f)
  }

  /** The policemen who are after him, and where all are that the map shows. */
  private fun police(m: GuestMemory, r: Records, map: MapSquare, f: GamePanelFrame) {
    for (i in 0 until m.i32(at.police).coerceIn(0, 16)) {
      val one = m.pointer(at.policeCars + i * 4)
      if (one == 0 || m.i32(one + 0x1b4) !in 6..7 || m.i32(one + 0x20c) != r.player) continue
      f[Field.Police]++
      f[Field.Chase] = RoadChase.On.ordinal
      spot(m, m.pointer(m.pointer(one + 0xc) + 0x20))?.let { mark(f, map, it, RoadMark.Police, 0xd4251e) }
    }
  }

  /** The table of a race, and the others on the map. */
  private fun racers(m: GuestMemory, r: Records, map: MapSquare, f: GamePanelFrame) {
    val racers = m.pointer(at.racers)
    val count = racerCount(m)
    // Around the city of the career the game's map has only the ones who want to race him.
    val waiting = if (career(m) == 0 || hasCheckpoints(f[Field.Event])) null else buildSet<Int> {
      races(m, f[Field.Scene] - 1) { race, _ -> m.u8(race + 9).let { if (it < 0x80) add(it) } }
    }
    val byRank = IntArray(MOST_RACERS + 1)
    for (i in 0 until count) {
      val other = if (i == 0) 0 else m.pointer(racers + i * 4)
      if (other != 0 && (waiting == null || hookman(m, other) in waiting)) {
        spot(m, m.pointer(other + 0x14))?.let { mark(f, map, it, RoadMark.Rival, 0x66b6d5) }
      }
      val entry = if (RaceText.shows(f, RaceText.RANK)) entry(m, r.race, i) else 0
      val rank = if (entry == 0) 0 else m.i32(entry + 0x14)
      if (rank in 1..MOST_RACERS) byRank[rank] = i + 1
    }
    for (rank in 1..count) {
      val entry = if (byRank[rank] == 0) 0 else entry(m, r.race, byRank[rank] - 1)
      if (entry == 0 || f[Field.Board] >= Road.BOARD_ROWS) continue
      val row = Field.Points.ordinal + RoadRacer.AT + f[Field.Board]++ * RoadRacer.SIZE
      // The players' records have their names in them, and those of the others lead to them.
      val name = if (m.i32(entry) == at.playerEntry) entry + 0x64 else m.pointer(entry + 0x5c)
      for (c in 0 until 16) {
        val letter = if (name == 0) 0 else m.u16(name + c * 2)
        if (letter !in 0x20..0x7e) break
        f.values[row + c / 4] = f.values[row + c / 4] or (letter shl c % 4 * 8)
      }
      f.values[row + 4] = Road.NO_GAP // the game says nowhere how far they are from each other
      f.values[row + 5] = if (byRank[rank] == 1) 1 else 0
    }
  }

  // ---- What waits for him in the city ----

  /** Gives each race that the career has for him now, with where it begins. */
  private inline fun races(m: GuestMemory, city: Int, use: (race: Int, place: Int) -> Unit) {
    val record = career(m)
    val begin = if (record == 0) 0 else m.pointer(record + at.careerRaces)
    val end = if (record == 0) 0 else m.pointer(record + at.careerRaces + 4)
    val cities = m.pointer(at.cities)
    if (begin == 0 || cities == 0 || end - begin !in 0..256 * RACE_SIZE) return
    val starts = m.pointer(cities + city * 0x50 + 0x20)
    if (starts == 0) return
    for (race in begin..end - RACE_SIZE step RACE_SIZE) {
      val start = m.s16(race + 6)
      if (m.u8(race + 8) == city && start in 0 until 1024) use(race, starts + start * 0x30 + 0x14)
    }
  }

  /**
   * Gives the garages, the ways to the other cities and the tournaments, each kind of which is in a list of pointers that the
   * display keeps. It empties and fills them anew in every frame, so they are read as far as they have room and not up to their
   * end: what was there is still there, and the rest has no pointers.
   */
  private inline fun places(m: GuestMemory, r: Records, city: Int, use: (place: Int, kind: Int) -> Unit) {
    val lists = m.pointer(r.display + 0x14)
    for (i in 0 until if (lists == 0) 0 else 3) {
      val begin = m.pointer(lists + i * 16 + 4)
      val room = m.i32(lists + i * 16 + 12) - begin
      if (begin == 0 || room !in 0..32 * 4) continue
      val seen = HashSet<Int>()
      for (at in begin until begin + room step 4) {
        val place = m.pointer(at)
        // When there is one less, the last one is there twice.
        if (place != 0 && seen.add(place) && m.u8(place + 0xe) == city) use(place, m.u8(place + 0xd))
      }
    }
  }

  /** Marks the place that he has chosen in the menu's map, to which the game's arrow leads. */
  private fun target(m: GuestMemory, r: Records, city: Int, map: MapSquare, f: GamePanelFrame) {
    fun mark(place: Int) =
      Road.mark(f, MOST_MARKS, map, m.f32(place), -m.f32(place + 8), RoadMark.Checkpoint, 0xff8a25, Road.GOAL)
    val number = m.i32(at.target)
    val record = career(m)
    if (record == 0) return
    if (number >= 0) {
      val chosen = m.pointer(record + at.careerRaces) + number * RACE_SIZE
      races(m, city) { race, place -> if (race == chosen) mark(place) }
    } else {
      val name = m.text(record + at.chosen, 12)
      if (name.isNotEmpty()) places(m, r, city) { place, _ -> if (m.text(place, 12) == name) mark(place + 0x34) }
    }
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** What each of the pictures was made of. */
  private val made = HashMap<String, Any>()

  /** Whatever is to be another one is made anew: the city, the dials with the car, and as numbers the places on the map and the course. */
  private fun pictures(m: GuestMemory, r: Records, f: GamePanelFrame) {
    val found = HashMap(textures.orEmpty())
    fun make(name: String, of: Any, picture: () -> GuestPicture?) {
      if (made[name] == of) return
      found[name] = picture() ?: return
      made[name] = of
    }
    fun numbers(name: String, rows: List<Float>) {
      if (rows.isNotEmpty()) make(name, rows) { RoadNumbers(rows.toFloatArray()) } else if (made.remove(name) != null) found.remove(name)
    }
    val small = m.pointer(r.display + SMALL_MAP)
    val standings = m.pointer(r.display + STANDINGS)
    val city = f[Field.Scene] - 1
    val borders = borders(m, city)
    if (small != 0 && borders != null) {
      // That of the city, or on a closed course one with only that on it.
      val course = m.i32(small + COURSE)
      val number = if (course in 0 until 64) course else city
      val pictures = m.pointer(at.pictures)
      val list = if (pictures == 0) 0 else m.pointer(pictures + 0xc)
      val picture = if (list == 0 || number >= m.i32(pictures + 8)) 0 else m.pointer(list + number * 4)
      make("city", listOf(number, picture)) { MidnightClubPictures.city(m, picture, borders) }
      make("signs", small) { MidnightClubPictures.signs(m, small) }
      val rows = course(m, r, borders.square)
      numbers("course", rows)
      val places = if (hasCheckpoints(f[Field.Event])) emptyList() else waiting(m, r, city, borders.square)
      numbers("places", places)
    }
    for ((name, part) in DIALS) {
      val dial = m.pointer(r.display + part)
      val picture = if (dial == 0) 0 else m.pointer(dial + 0x38)
      // The game paints the dial in the colour of the display only once it is there.
      make(name, listOf(picture, MidnightClubPictures.paint(m, picture))) { MidnightClubPictures.dial(m, picture) }
    }
    if (standings != 0) for (font in MidnightClubPictures.FONTS) make(font.name, font.name) { MidnightClubPictures.letters(m, standings, font) }
    if (found != textures.orEmpty()) textures = found
  }

  /** Four numbers for each of the checkpoints: its place, and whether it is the finish. */
  private fun course(m: GuestMemory, r: Records, map: MapSquare): List<Float> {
    val list = m.pointer(r.race + GATE_LIST)
    val count = m.i32(r.race + GATES)
    if (!hasCheckpoints(m.i32(r.race + 0x10)) || list == 0 || count !in 1..MOST_GATES) return emptyList()
    return (0 until count).flatMap { i ->
      val gate = list + i * GATE_SIZE + GATE_PLACE
      val x = m.f32(gate)
      val z = m.f32(gate + 8)
      if (!Road.isPlace(x, z)) return@flatMap emptyList()
      listOf(map.east(x).toFloat(), map.north(-z).toFloat(), if (i + 1 == count && m.i32(r.race + LAPS) <= 1) 1f else 0f, 0f)
    }
  }

  /** Four numbers for each of the places: where it is, its kind as the page has them, and whether it is for the class of his car. */
  private fun waiting(m: GuestMemory, r: Records, city: Int, map: MapSquare): List<Float> {
    val rows = ArrayList<Float>()
    fun add(place: Int, kind: Int, own: Boolean) {
      val x = m.f32(place)
      val z = m.f32(place + 8)
      if (Road.isPlace(x, z)) rows += listOf(map.east(x).toFloat(), map.north(-z).toFloat(), kind.toFloat(), if (own) 1f else 0f)
    }
    places(m, r, city) { place, kind ->
      when (kind) {
        6 -> add(place + 0x34, MidnightClubGauges.GARAGE, false)
        5 -> add(place + 0x34, MidnightClubGauges.TRANSPORT, false)
        4 -> add(place + 0x34, MidnightClubGauges.TOURNAMENT, false)
      }
    }
    // Each club has its races for one class of cars.
    val model = m.pointer(r.player + 0x10)
    val classes = m.pointer(at.classes)
    val number = if (model == 0) -1 else m.i32(model + 4)
    val ownClass = if (classes != 0 && number in 0 until 1024) m.i32(classes + number * 0x18 + 8) else -1
    races(m, city) { race, place ->
      val club = m.u8(race + 10).toByte().toInt()
      val hookman = m.u8(race + 9).toByte()
      val kind = when {
        club >= 0 -> MidnightClubGauges.CLUB_RACE
        hookman >= 0 -> MidnightClubGauges.HOOKMAN
        city == TOKYO -> MidnightClubGauges.TOKYO_RACE
        else -> MidnightClubGauges.CITY_RACE
      }
      add(place, kind, club == ownClass)
    }
    return rows
  }

  internal companion object {
    val DUB_EDITION = Addresses(
      flow = 0x51886c, clock = 0x51890c, players = 0x5192d8, race = 0x4fc534, racers = 0x5192fc, career = 0x51893c, mode = 0x507b14,
      cities = 0x518904, target = 0x477cf4, borders = 0x4d0498, pictures = 0x4d0484, classes = 0x51885c, police = 0x4fc870, policeCars = 0x4fc7e8,
      playerEntry = 0x433590, cityCount = 3, money = 0x838, careerRaces = 0x7e4, chosen = 0x3c,
    )
    val REMIX = Addresses(
      flow = 0x557ed0, clock = 0x557eec, players = 0x558814, race = 0x533e24, racers = 0x558838, career = 0x557f0c, mode = 0x53f2d4,
      cities = 0x557ee4, target = 0x4b057c, borders = 0x507380, pictures = 0x50736c, classes = 0x557eb0, police = 0x534110, policeCars = 0x534088,
      playerEntry = 0x469d14, cityCount = 4, money = 0xacc, careerRaces = 0xa5c, chosen = 0x40,
    )

    private const val CAREER = 2
    private const val DRIVING = 2
    private const val NOTHING_DRAWN = (1 shl 1) or (1 shl 2) or (1 shl 7) or (1 shl 8) or (1 shl 9) or (1 shl 10) or (1 shl 11)

    /** In a minute, for a radian in a second. */
    private const val TURNS = 9.5493f

    /** What he does with the special move. */
    private const val IN_USE = 3

    // The parts of the display, by their place in its record.
    private const val SMALL_MAP = 0x18
    private const val SPEEDOMETER = 0x28
    private const val STANDINGS = 0x54
    private const val LAP_TIMES = 0x58
    private val DIALS = listOf("speedometer" to SPEEDOMETER, "tachometer" to 0x2c)

    // Of the small map.
    private const val CITY = 0x90
    private const val COURSE = 0x94

    // The game's numbers for what is going on. The ones below UNORDERED are for driving around.
    private const val UNORDERED = 4 // with the checkpoints in any order, like the next two, which are against the clock
    private const val ORDERED = 7 // the same three in their order
    private const val CAPTURE_THE_FLAG = 10
    private const val FRENZY = 18 // from one checkpoint to the next for as long as the time lasts
    private const val AUTOCROSS = 21 // alone on a closed course
    private const val TRACK = 22 // a closed course with others

    // Of a race.
    const val OWN = 0x98
    const val GATES = 0x24
    const val GATE_LIST = 0x28
    const val GATE_SIZE = 0x120
    const val GATE_PLACE = 0x28
    const val LAPS = 0x6c8
    private const val MOST_GATES = 128
    private const val MOST_RACERS = 8

    // Of the career.
    private const val TOKYO = 3
    const val RACE_SIZE = 0x4c

    /** So many marks have room before their headings. */
    private const val MOST_MARKS = RoadSign.HEADING_AT / 2
  }
}
