// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/NeedForSpeed.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Need for Speed: Most Wanted. Its editions differ in where things are. */
internal class MostWantedReader(private val at: Places) : GameReader {
  /** Where one of the game's editions has what is read here. */
  class Places(
    /** How many displays there are, with the address of the first one behind it. */
    val displays: Int,
    /** Of the game's lists of cars: of the players', of those in a race with them and of the police. How many, and behind it the cars. */
    val players: Int, val rivals: Int, val police: Int,
    val profile: Int, val race: Int, val game: Int,
    /** The address and the number of the tracks' descriptions, and the one of now. */
    val track: Int,
    /** The record of the map's pieces. */
    val map: Int,
    /** For each kind of place the bit that it has in the map's filter. */
    val kinds: Int,
    /** The functions of the display's record, and those of each gauge. */
    val display: Int,
    val gauges: Map<Gauge, Int>,
    /** The number of a police car's part for its chase, which is the address of a function. */
    val pursuer: Int,
  )

  /** A part of the display: its place in the record of that, and the bits that it shows for, in either half of its 64. */
  enum class Gauge(val place: Int, val bits: Int, val high: Boolean = false) {
    Speed(0x2c0, 0x8000000), Revs(0x2c4, 2),

    /** The display of a drag has this dial in place of the usual one, a light for the moment to shift, and no map or table. */
    DragRevs(0x2c8, 2),
    Cost(0x2d0, 0x1000), Heat(0x2d8, 0x40004000), Turbo(0x2dc, 0x80020000.toInt()), Bottle(0x2e4, 0x80000800.toInt()),
    Slow(0x2e8, 0x40000), RaceData(0x2f8, 0x4000000), Table(0x2fc, 0x18), Chase(0x300, 0x100000), Milestones(0x304, 4, high = true),
    SmallMap(0x320, 0x40010000),
  }

  /** One of them, or 0 when it is not there. In a game that everything is won in, the milestones write over others. */
  private fun find(m: GuestMemory, display: Int, g: Gauge): Int {
    val gauge = m.pointer(display + g.place)
    if (gauge == 0 || at.gauges[g] != m.i32(gauge)) return 0
    val own = m.i32(gauge + if (g.high) 0x1c else 0x18)
    val other = m.i32(gauge + if (g.high) 0x18 else 0x1c)
    return if (own == g.bits && other == 0) gauge else 0
  }

  private fun isDrag(m: GuestMemory, display: Int) =
    m.pointer(display + Gauge.Revs.place) == 0 && m.pointer(display + Gauge.DragRevs.place) != 0

  /** The record of the display while there is one player and he drives. */
  private fun display(m: GuestMemory): Int {
    val display = m.pointer(at.displays + 4)
    if (m.i32(at.displays) != 1 || m.i32(at.players) != 1 || display == 0) return 0
    if (m.i32(display) != at.display || m.i32(display + 4) != display + 8) return 0
    // It has some gauges in every case while there is a display, and none in the menus, films and messages.
    return if (m.i32(display + SHOWN) and ALWAYS != 0) display else 0
  }

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = display(m)
    if (display == 0 || !car(m, display, f)) return false
    f[Field.Money] = -1
    race(m, display, f)
    chase(m, display, f)
    map(m, display, f)
    return true
  }

  // ---- The car ----

  private fun options(m: GuestMemory): Int {
    val profile = m.pointer(at.profile)
    return if (profile == 0) 0 else m.pointer(profile + 0x10)
  }

  private fun car(m: GuestMemory, display: Int, f: GamePanelFrame): Boolean {
    val speedometer = find(m, display, Gauge.Speed)
    val dial = find(m, display, if (isDrag(m, display)) Gauge.DragRevs else Gauge.Revs)
    val options = options(m)
    if (speedometer == 0 || dial == 0 || options == 0) return false
    val speed = abs(m.f32(speedometer + 0x48))
    val revs = m.f32(dial + 0x54)
    val red = m.f32(dial + 0x58)
    val most = m.f32(dial + 0x5c)
    val gear = m.i32(dial + 0x60)
    if (!(speed < 200) || !(revs >= 0 && revs < 20000) || !(red > 0 && red < 20000) || !(most > 0 && most < 20000) || gear !in 0..9) return false
    f[Field.Miles] = if (m.u8(options + UNITS) != 1) 1 else 0
    f[Field.Speed] = (speed * if (f[Field.Miles] != 0) Road.MILES else Road.KILOMETRES).toInt()
    f[Field.Gear] = if (gear == 0) 0 else if (gear == 1) Road.NEUTRAL else gear - 1
    f[Field.Revs] = revs.toInt()
    f[Field.RedLine] = red.toInt()
    f[Field.DialEnd] = if (most < 7000) 7000 else if (most < 8000) 8000 else if (most < 9000) 9000 else 10000
    if (red > f[Field.DialEnd]) return false

    fun part(g: Gauge): Int {
      val gauge = find(m, display, g)
      val full = if (gauge == 0) -1f else m.f32(gauge + 0x38)
      return if (full >= 0) (min(full, 1f) * 1000).toInt() else -1
    }
    f[Field.Nitrous] = part(Gauge.Bottle)
    f[Field.SlowMotion] = part(Gauge.Slow)
    // In pounds per square inch, up to 20 of them.
    val turbo = if (m.u8(display + HAS_TURBO) != 0) find(m, display, Gauge.Turbo) else 0
    val pressure = if (turbo == 0) 0f else m.f32(turbo + 0x3c) / 20
    if (turbo != 0 && abs(pressure) <= 1.5f) {
      f[Field.Turbo] = 1
      f[Field.Boost] = (pressure * 1000).roundToInt()
    }
    return true
  }

  // ---- The race ----

  /** Whether an address has one of the names of [KINDS], as its number. */
  private fun kind(m: GuestMemory, text: Int) = if (text == 0) NO_RACE else KINDS.indexOfFirst { m.text(text, it) }

  /** The text that a description in the game's database has under a key, or else the one it is derived from. 0 when none has it. */
  private fun text(m: GuestMemory, from: Int, key: Int): Int {
    var description = from
    for (i in 0 until 10) {
      if (description == 0) return 0
      val entries = m.pointer(description)
      val size = if (entries == 0 || m.i32(description + 8) == 0) 0 else m.i32(description + 4).coerceIn(0, 512)
      for (entry in entries until entries + size * 12 step 12) {
        val form = m.u8(entry + 11)
        if (m.i32(entry) != key || form and LIST != 0) continue
        val value = m.i32(entry + 4)
        // It can begin at any address.
        return if (form and HERE != 0) value else m.i32(value + if (form and RELATIVE != 0) m.i32(description + 0x18) else 0)
      }
      description = m.pointer(description + 0x10)
    }
    return 0
  }

  /** Which of [KINDS] of a race it is, or [NO_RACE]. */
  private fun raceKind(m: GuestMemory): Int {
    val status = m.pointer(at.race)
    val race = if (status == 0 || m.i32(status + 0x1a28) != 1) 0 else m.pointer(status + 0x1a30)
    if (race == 0) return NO_RACE
    val own = m.pointer(race + 4)
    if (own != 0) return m.u8(own + 0x2b).toByte().toInt()
    val event = m.pointer(race + 8)
    return if (event == 0) NO_RACE else kind(m, text(m, m.pointer(event + 4), RACE_KIND))
  }

  private fun race(m: GuestMemory, display: Int, f: GamePanelFrame) {
    f[Field.Covered] = -1
    val kind = raceKind(m)
    val data = if (kind >= 0) find(m, display, Gauge.RaceData) else 0
    if (data == 0) return
    val drag = isDrag(m, display)
    val cars = m.i32(data + 0x38)
    val laps = m.i32(data + 0x3c)
    val rank = m.i32(data + 0x40)
    val lap = m.i32(data + 0x44)
    val time = m.f32(data + 0x48)
    if (kind == TOLLBOOTH) {
      val passed = m.i32(data + 0x54)
      val all = m.i32(data + 0x58)
      if (all in 1..99 && passed in 0..all) {
        f[Field.Gate] = passed
        f[Field.Gates] = all
      }
    } else if (cars <= 8 && rank in 1..cars) {
      f[Field.Shown] = f[Field.Shown] or RaceText.RANK
      f[Field.Rank] = rank
      f[Field.Cars] = cars
    }
    if (kind == SPRINT || kind == TOLLBOOTH || kind == SPEED_TRAPS || drag) {
      f[Field.Covered] = m.f32(data + 0x50).coerceIn(0f, 100f).toInt()
    } else if (laps < 100 && lap in 1..laps) {
      f[Field.Shown] = f[Field.Shown] or RaceText.LAP
      f[Field.Lap] = lap
      f[Field.Laps] = laps
    }
    // In a race to the tollbooths it is what is left.
    if (time >= 0 && time < 36000) {
      f[Field.Shown] = f[Field.Shown] or RaceText.CLOCK
      f[Field.LapTime] = (time * 1000).roundToInt()
    }

    val table = if (kind == TOLLBOOTH || drag) 0 else find(m, display, Gauge.Table)
    if (table == 0) return
    val rows = min(m.i32(table + 0x38), 4)
    val own = m.i32(table + 0x40)
    val length = m.f32(m.pointer(at.race) + LENGTH) * if (f[Field.Miles] != 0) 3.2808f else 1f
    if (rows < 2 || own !in 0 until rows || !(length >= 0 && length < 1000000)) return
    fun row(i: Int) = table + 0x48 + i * 0x78
    for (i in 0 until rows) {
      // The game has other words for one who is out, and speeds in the race of the speed traps.
      val gap = (m.f32(row(own) + 0x10) - m.f32(row(i) + 0x10)) * length / 100
      val out = m.u8(row(i) + 0x75) != 0 || m.u8(row(i) + 0x76) != 0
      Road.racer(m, f, row(i), if (i == own) 1 else 0, if (kind == SPEED_TRAPS || out || !(abs(gap) < 1000000)) Road.NO_GAP else gap.roundToInt())
    }
  }

  // ---- The police ----

  private fun chase(m: GuestMemory, display: Int, f: GamePanelFrame) {
    val heat = find(m, display, Gauge.Heat)
    // The first is what it was before he changed cars, or 0.
    val level = if (heat == 0) 0f else m.f32(heat + 0x3c).takeIf { it > 0 } ?: m.f32(heat + 0x40)
    f[Field.Heat] = if (level > 0 && level < 20) (level * 1000).toInt() else 0

    val chase = find(m, display, Gauge.Chase)
    if (chase == 0 || m.u8(chase + 0x38) == 0) return
    val caught = m.f32(chase + 0x40)
    val backup = m.f32(chase + 0x44)
    val time = m.f32(chase + 0x4c)
    val left = m.f32(chase + 0x50)
    val whole = m.f32(chase + 0x54)
    val all = m.i32(chase + 0x58) - if (m.u8(chase + 0x68) != 0) 1 else 0
    val wrecked = m.i32(chase + 0x5c)
    val damaged = m.i32(chase + 0x60)
    if (!(abs(caught) <= 1.01f) || !(time >= 0 && time < 360000) || all !in 0..999 || wrecked !in 0..9999 || damaged !in 0..9999) return
    val cooldown = caught <= -1
    f[Field.Chase] = (if (cooldown) RoadChase.Cooldown else RoadChase.On).ordinal
    f[Field.ChaseTime] = (time * 1000).roundToInt()
    f[Field.Police] = all
    f[Field.Wrecked] = wrecked
    f[Field.Damaged] = damaged
    if (backup > 0 && backup < 3600) f[Field.Backup] = (backup * 1000).toInt()
    f[Field.Caught] = (caught * 1000).toInt().coerceIn(-1000, 1000)
    if (cooldown && whole > 0 && left >= 0) f[Field.Hidden] = ((1 - left / whole).coerceIn(0f, 1f) * 1000).toInt()
    f[Field.Bounty] = max(m.i32(chase + 0x6c), 0)
    // The game works the cost out from its counts and shows it for a while when it has grown.
    val cost = find(m, display, Gauge.Cost)
    f[Field.Cost] = if (cost == 0) 0 else max(m.i32(cost + 0x3c), 0)
    goals(m, display, time, f)
  }

  /** What he can reach in a chase. */
  private fun goals(m: GuestMemory, display: Int, time: Float, f: GamePanelFrame) {
    val board = find(m, display, Gauge.Milestones)
    val rows = if (board == 0 || m.u8(board + 0x38) == 0) 0 else m.i32(board + 0x40)
    if (rows !in 0..MILESTONE_ROWS) return
    for (row in board + 0x4c until board + 0x4c + rows * 0x18 step 0x18) {
      val number = m.i32(row + 16)
      val goal = m.f32(row + 8)
      val done = m.f32(row + 12)
      if (number !in MILESTONES.indices || m.i32(row + 4) != MILESTONES[number]) continue
      if (!(goal > 0 && goal < 100000000) || !(abs(done) < 100000000)) continue
      val kind = RoadMilestone.entries[number]
      val soFar = if (kind == RoadMilestone.Evasion && done == 0f) max(goal - time, 0f) else done.coerceIn(0f, goal)
      val unit = if (kind.time) 1000 else 1
      val to = Field.Points.ordinal + RoadGoal.AT + f[Field.Milestones]++ * RoadGoal.SIZE
      f.values[to] = number or if (m.u8(row + 20) != 0) 0x20 else 0
      f.values[to + 1] = (soFar * unit).roundToInt()
      f.values[to + 2] = (goal * unit).roundToInt()
    }
  }

  // ---- The map ----

  /** Where one of the cars is, and which way it heads. All have a list of their own by what they are. */
  private class Car(val east: Float, val north: Float, val height: Float, val eastAhead: Float, val northAhead: Float)

  private fun place(m: GuestMemory, car: Int): Car? {
    // The world's first axis goes to the south, its third one to the east.
    val body = if (car == 0) 0 else m.pointer(car + 0x40)
    val move = if (body == 0) 0 else m.pointer(body + 0x28)
    val state = if (move == 0) 0 else m.pointer(move)
    if (state == 0) return null
    val place = Car(m.f32(state + 0x18), -m.f32(state + 0x10), m.f32(state + 0x14), m.f32(state + 0xa8), -m.f32(state + 0xa0))
    return place.takeIf { Road.isPlace(it.east, it.north) }
  }

  /** The part of a car that is for one of its uses, by the number of that. 0 when it has none. */
  private fun part(m: GuestMemory, car: Int, number: Int): Int {
    val list = m.pointer(car + 4)
    val begin = if (list == 0) 0 else m.pointer(list + 4)
    val end = if (list == 0) 0 else m.pointer(list + 8)
    if (begin == 0 || end - begin !in 0..100 * 8) return 0
    return (begin until end step 8).firstOrNull { m.i32(it) == number }?.let { m.pointer(it + 4) } ?: 0
  }

  private fun map(m: GuestMemory, display: Int, f: GamePanelFrame) {
    val drawn = find(m, display, Gauge.SmallMap)
    val track = m.pointer(at.track)
    val car = place(m, m.pointer(at.players + 4))
    val pieces = m.pointer(at.map)
    if (drawn == 0 || track == 0 || car == null || pieces == 0 || m.i32(pieces) != MostWantedMap.COUNT) return
    // The game counts from the map's lower edge here.
    val size = m.f32(track + 0xb4)
    val square = MapSquare(m.f32(track + 0xac), m.f32(track + 0xb0) + size, size)
    if (!square.sane || !picture(m, pieces)) return
    f[Field.Scene] = mapped
    f[Field.East] = square.east(car.east)
    f[Field.North] = square.north(car.north)
    if (car.eastAhead != 0f || car.northAhead != 0f) {
      f[Field.Facing] = (Math.toDegrees(atan2(car.eastAhead, car.northAhead).toDouble()).roundToInt() + 360) % 360
    }

    // What is far away fades on the game's own map, until there is nothing left at this part of its width.
    fun isNear(east: Float, north: Float) = hypot(east - car.east, north - car.north) < size * .23f
    val most = (if (f[Field.Board] != 0) RoadRacer.AT else if (f[Field.Milestones] != 0) RoadGoal.AT else 64) / 2

    // The colours are those of the pictures on the game's map.
    fun colour(place: Int): Int {
      val image = m.pointer(drawn + place)
      val look = if (image == 0) 0 else m.pointer(image + 0x2c)
      if (look == 0) return 0xffffff
      return (0..2).fold(0) { all, c -> all shl 8 or m.i32(look + (2 - c) * 4).coerceIn(0, 255) } // blue comes first
    }

    // The cars, in two lists: those of the race and those of the police, which the game shows in a chase only.
    fun cars(list: Int): List<Int> = List(m.i32(list).coerceIn(0, 10)) { m.pointer(list + 4 + it * 4) }.filter { it != 0 && m.i32(it + ACTIVE) != 0 }
    fun mark(other: Int, kind: RoadMark, colour: Int) {
      val place = place(m, other) ?: return
      if (isNear(place.east, place.north)) Road.mark(f, most, square, place.east, place.north, kind, colour)
    }
    if (f[Field.Chase] != 0) for (other in cars(at.police)) {
      val mind = part(m, other, at.pursuer)
      if (mind == 0 || m.u8(mind + 0x22) == 0) continue
      mark(other, if (m.i32(other + CLASS) == CHOPPER) RoadMark.Helicopter else RoadMark.Police, POLICE) // the game goes from blue to red and back
    }
    if (raceKind(m) >= 0) for (other in cars(at.rivals)) mark(other, RoadMark.Rival, colour(0xf0))
    places(m, car, f, ::isNear) { place, goal ->
      val colour = colour(0x118 + place.kind * 0x20)
      Road.mark(f, most, square, place.east, place.north, PLACES[place.kind - 1], colour, if (goal) Road.GOAL else 0)
    }
  }

  private class Place(val kind: Int, val east: Float, val north: Float, val off: Float, val goal: Boolean)

  /** The places that the game's map shows. Its filter goes by their kinds' own bits. */
  private fun places(m: GuestMemory, car: Car, f: GamePanelFrame, isNear: (Float, Float) -> Boolean, mark: (Place, Boolean) -> Unit) {
    val game = m.pointer(at.game)
    val icons = if (game == 0) 0 else m.pointer(game + ICONS)
    if (icons == 0) return
    val filter = m.i32(options(m) + FILTER)
    val shown = ArrayList<Place>()
    for (i in 0 until m.i32(game + ICON_COUNT).coerceIn(0, 200)) {
      val icon = m.pointer(icons + i * 4)
      if (icon == 0) continue
      val kind = m.u16(icon)
      val flags = m.u16(icon + 2)
      if (kind !in 1..PLACES.size || flags and THERE != THERE || filter and m.i32(at.kinds + kind * 20) == 0) continue
      val east = m.f32(icon + 0x10)
      val off = hypot(east - car.east, m.f32(icon + 0x18) - car.height)
      if (off < 100000) shown += Place(kind, east, m.f32(icon + 0x14), off, flags and IS_GOAL != 0)
    }
    // The game's map has room for eight of each kind and takes the nearest ones, but measures that to the east and in height only.
    val taken = IntArray(PLACES.size + 1)
    for (place in shown.sortedBy { it.off }) {
      if (taken[place.kind]++ < 8 && (place.goal || isNear(place.east, place.north))) mark(place, place.goal)
    }
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The number of the map that [textures] has. */
  private var mapped = 0

  /** Sees to it that [textures] has the map. Each race has its own. */
  private fun picture(m: GuestMemory, pieces: Int): Boolean {
    var number = 2166136261.toInt()
    for (i in 0 until 64) {
      val letter = m.u8(pieces + 8 + i)
      if (letter == 0) break
      number = (number xor letter) * 16777619
    }
    number = number ushr 1 or 1
    if (number != mapped) {
      val city = MostWantedMap.read(m, pieces) ?: return false
      textures = mapOf("city" to city, "course" to RoadCoursePicture(city))
      mapped = number
    }
    return true
  }

  internal companion object {
    /** The French disc. */
    val EUROPE = Places(
      displays = 0x4967f4, players = 0x495694, rivals = 0x495704, police = 0x49573c, profile = 0x48ef54, race = 0x48fdd0, game = 0x48fddc,
      track = 0x4c8930, map = 0x48eec4, kinds = 0x430914, display = 0x3dac08,
      gauges = mapOf(
        Gauge.Speed to 0x3da8a0, Gauge.Revs to 0x3da92c, Gauge.DragRevs to 0x3dad04, Gauge.Cost to 0x3da630, Gauge.Heat to 0x3da61c,
        Gauge.Turbo to 0x3dab98, Gauge.Bottle to 0x3da790, Gauge.Slow to 0x3da7e0, Gauge.RaceData to 0x3da9c0, Gauge.Table to 0x3daa48,
        Gauge.Chase to 0x3dab38, Gauge.Milestones to 0x3daaec, Gauge.SmallMap to 0x3da70c,
      ),
      pursuer = 0x11c50,
    )

    /** The American disc of the Black Edition. */
    val BLACK_EDITION = Places(
      displays = 0x496674, players = 0x495514, rivals = 0x495584, police = 0x4955bc, profile = 0x48edd4, race = 0x48fc50, game = 0x48fc5c,
      track = 0x4c87b0, map = 0x48ed44, kinds = 0x430774, display = 0x3daa38,
      gauges = mapOf(
        Gauge.Speed to 0x3da6d0, Gauge.Revs to 0x3da75c, Gauge.DragRevs to 0x3dab34, Gauge.Cost to 0x3da460, Gauge.Heat to 0x3da44c,
        Gauge.Turbo to 0x3da9c8, Gauge.Bottle to 0x3da5c0, Gauge.Slow to 0x3da610, Gauge.RaceData to 0x3da7f0, Gauge.Table to 0x3da878,
        Gauge.Chase to 0x3da968, Gauge.Milestones to 0x3da91c, Gauge.SmallMap to 0x3da53c,
      ),
      pursuer = 0x11c60,
    )

    // Of a display.
    const val SHOWN = 0x18
    const val ALWAYS = 0x10000000
    const val HAS_TURBO = 0x2bd

    // Of the options.
    const val UNITS = 0x3c
    const val FILTER = 0x40

    // Of a car. Its kind is a number that the game makes from a text.
    const val ACTIVE = 0xb4
    const val CLASS = 0x6c
    private const val CHOPPER = 0xb80933aa.toInt()
    private const val POLICE = 0x4f7dff

    // Of the places on the map.
    const val ICON_COUNT = 0x2bc
    const val ICONS = 0x2c4
    private const val THERE = 3
    private const val IS_GOAL = 0x80
    private val PLACES = listOf(
      RoadMark.Sprint, RoadMark.Circuit, RoadMark.Drag, RoadMark.Knockout, RoadMark.Tollbooth, RoadMark.SpeedTrap, RoadMark.Blacklist,
      RoadMark.SafeHouse, RoadMark.CarLot, RoadMark.Shop, RoadMark.HidingPlace, RoadMark.PursuitBreaker, RoadMark.Camera, RoadMark.Camera,
      RoadMark.Checkpoint,
    )

    // Of a race.
    const val LENGTH = 0x454c
    const val RACE_KIND = 0x0f6bcde1
    private const val NO_RACE = -1
    private const val SPRINT = 0
    private const val TOLLBOOTH = 4
    private const val SPEED_TRAPS = 5
    private val KINDS = listOf(
      "p2p", "circuit", "drag", "knockout", "tollbooth", "speedtrap", "checkpointrace", "cashgrab", "challenge", "speedtrapjump", "milestonejump",
    )

    // How a description has a value.
    private const val LIST = 0x02
    private const val RELATIVE = 0x10
    private const val HERE = 0x20

    private const val MILESTONE_ROWS = 4

    /** The names are numbers that the game makes from texts, in the order of the kinds. */
    val MILESTONES = intArrayOf(
      0xcdf36fc2.toInt(), 0x33fa23a, 0x5392e4fd, 0x2377e50d, 0x4fc942ca, 0xfd989a3a.toInt(), 0xeb45f99d.toInt(), 0x850a64bc.toInt(),
      0xa61cac24.toInt(),
    )
  }
}
