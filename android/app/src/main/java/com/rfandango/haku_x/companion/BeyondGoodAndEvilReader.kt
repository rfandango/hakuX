// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// The way of reading is ARMSX2's (pcsx2/GamePanels/BeyondGoodAndEvil.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The scripts keep
// their variables at the same places on the Xbox; the lists' addresses and the models are its own (European disc).

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Beyond Good & Evil. The game is made of objects with scripts, and every object, text and sound has a number by which the game
 * finds it. Two of the scripts have what the panel needs: the one of the display, and one for the whole world with all that is
 * saved. The map of a place is a model for each floor, whose corners belong to pieces that are uncovered one after the other.
 */
internal class BeyondGoodAndEvilReader : GameReader {
  // ---- The game's things by their numbers ----

  private fun find(m: GuestMemory, number: Int): Int {
    val list = LISTS + (number + (number ushr 8) and 0xff) * 16
    val entries = m.pointer(list)
    if (entries == 0) return 0
    for (i in 0 until m.i32(list + 4).coerceIn(0, 1024)) if (m.i32(entries + i * 8) == number) return m.pointer(entries + i * 8 + 4)
    return 0
  }

  private fun variables(m: GuestMemory, script: Int) = if (script != 0) m.pointer(script + 0x44) else 0

  /** The variables of an object's script. */
  private fun variablesOf(m: GuestMemory, thing: Int): Int {
    val extended = if (thing != 0) m.pointer(thing + 0x18) else 0
    return if (extended != 0) variables(m, m.pointer(extended + 4)) else 0
  }

  private fun GuestMemory.flag(world: Int, flag: Int) = flag in 0 until 0x2000 && i32(world + FLAGS + flag / 32 * 4) ushr flag % 32 and 1 != 0

  // ---- The map ----

  private class Spot(val x: Float, val y: Float)

  private fun GuestMemory.spot(at: Int) = Spot(f32(at), f32(at + 4))

  /** What the script of the map knows about a floor. */
  private class Floor(
    /** The script's variables. */
    val map: Int,
    val number: Int, val count: Int,
    /** The model, or 0 when there is nothing on the map yet. */
    val model: Int,
    /** The first piece's: whether she has been there. */
    val flags: Int, val pieces: Int,
    /** The whole map is known, and where she has not been is darker. */
    val all: Boolean,
    /** It is not made of pieces, as the one of the land outside. */
    val whole: Boolean,
    /** The game shows the map turned by this. */
    val turnX: Float, val turnY: Float,
    /** How the model of this floor lies among the other parts of the map. */
    val right: Spot, val up: Spot, val middle: Spot,
  ) {
    fun seen(x: Float, y: Float) = Spot(x * turnX - y * turnY, x * turnY + y * turnX)
  }

  private fun knows(m: GuestMemory, world: Int, f: Floor, piece: Int) = f.all || m.flag(world, f.flags + piece)

  private fun floorOf(m: GuestMemory, world: Int, who: Int): Floor? {
    val map = variablesOf(m, m.pointer(world + MAP))
    if (map == 0) return null
    val number = m.i32(world + FLOORS + who * 4)
    val count = m.i32(map + 0x30)
    if (count !in 1..16 || number !in 0 until count) return null
    val turn = m.f32(map + 0x1cb4)
    val turns = abs(turn) < 7
    val flags = m.i32(map + 4)
    val all = m.i32(map + 0xc) == 1
    val pieces = m.i32(map + 0x270).coerceIn(0, PIECES)
    val whole = all && pieces == 0
    val known = whole || (0 until pieces).any { m.i32(map + 0x37c + it * 4) == number && (all || m.flag(world, flags + it)) }
    val model = if (known) m.pointer(map + 0x38 + number * 4) else 0
    val look = if (model != 0) m.pointer(model + 0x14) else 0
    val lies = if (look != 0) m.pointer(look + 8) else 0
    return Floor(
      map, number, count, model, flags, pieces, all, whole, if (turns) cos(turn) else 1f, if (turns) sin(turn) else 0f,
      if (lies != 0) m.spot(lies) else Spot(1f, 0f), if (lies != 0) m.spot(lies + 0x10) else Spot(0f, 1f),
      if (lies != 0) m.spot(lies + 0x30) else Spot(0f, 0f),
    )
  }

  /** Turns a direction of the world as the place's part of the map is turned. */
  private fun turned(x: Float, y: Float, turn: Int) = when (turn) {
    1 -> Spot(y, -x)
    2 -> Spot(-y, x)
    else -> Spot(x, y)
  }

  /** From a place in the world to one on the map, by the part of the map for this place. */
  private fun onMap(m: GuestMemory, f: Floor, part: Int, at: Spot): Spot {
    val middle = m.spot(f.map + 0x5cc + part * 12)
    return turned(at.x - middle.x, at.y - middle.y, m.i32(f.map + 0x690 + part * 4))
  }

  /** The machines that save the game, what there is to do now, and with the detector for them the pearls that are left. */
  private fun marks(m: GuestMemory, world: Int, f: Floor): List<FloorMap.Mark> {
    val marks = ArrayList<FloorMap.Mark>()
    fun add(at: Spot, kind: Int) {
      val seen = f.seen(at.x - f.middle.x, at.y - f.middle.y)
      // Where there are several pearls the game has a mark of its own.
      val same = if (kind == PEARL) marks.indexOfFirst { it.kind >= PEARL && it.x == seen.x && it.y == seen.y } else -1
      if (same >= 0) marks[same] = FloorMap.Mark(seen.x, seen.y, PEARLS) else marks += FloorMap.Mark(seen.x, seen.y, kind)
    }
    fun here(at: Int) = m.f32(at + 8) == f.number.toFloat()
    for (i in 0 until m.i32(f.map + 0x1bf4).coerceIn(0, 10)) {
      val at = f.map + 0x1bfc + i * 12
      if (here(at)) add(m.spot(at), MACHINE)
    }

    val notes = variablesOf(m, m.pointer(world + NOTES))
    val goals = if (notes != 0) List(m.i32(notes + 0x596c).coerceIn(0, GOALS)) { m.i32(notes + 0x5974 + it * 4) } else emptyList()
    if (goals.isNotEmpty()) for (i in 0 until m.i32(f.map + 0x78c).coerceIn(0, 32)) {
      val goal = m.i32(f.map + 0x794 + i * 4)
      val done = m.i32(f.map + 0x818 + i * 4)
      val at = f.map + 0x89c + i * 12
      if (goal in goals && here(at) && m.flag(world, goal + 0x6a4) && !m.flag(world, goal + 0x6d6) && !(done != 0 && m.flag(world, done))) {
        add(m.spot(at), GOAL)
      }
    }

    // A pearl's number has its price in the hundreds. Some are only there when a flag is set, or, with 10000 more, when it is not.
    fun allows(flag: Int) = flag == 0 || if (flag < 10000) m.flag(world, flag) else !m.flag(world, flag - 10000)
    if (m.i32(world + THINGS + (JADE * THING_COUNT + PEARL_DETECTOR) * 4) > 0) for (i in 0 until m.i32(f.map + 0x1648).coerceIn(0, 40)) {
      val word = f.map + i * 4
      val part = m.i32(word + 0x183c)
      if (m.i32(word + 0x18e0) == f.number && part in 0 until PARTS && !m.flag(world, m.i32(word + 0x1650) % 100 + 0xb54) &&
        allows(m.i32(word + 0x16f4)) && allows(m.i32(word + 0x1798))
      ) add(onMap(m, f, part, m.spot(f.map + 0x1984 + i * 12)), PEARL)
    }
    return marks
  }

  /** Stands for how the map looks now. */
  private fun stamp(m: GuestMemory, world: Int, f: Floor, marks: List<FloorMap.Mark>): Int {
    var sum = ((f.map * 31 + f.number) * 31 + f.model) * 2 + if (f.all) 1 else 0
    for (i in 0 until f.pieces) sum = sum * 3 + if (m.flag(world, f.flags + i)) 1 else 0
    for (mark in marks) sum = ((sum * 31 + mark.x.toRawBits()) * 31 + mark.y.toRawBits()) * 31 + mark.kind
    return sum ushr 1 or 1
  }

  /**
   * The colour of a corner as the game shows it, with how solid it is: a fifth brighter, and where she has not been less by the
   * same for all. The second material's texture is black: it is the edge of the rooms.
   */
  private fun shown(color: Int, edge: Boolean, dark: Boolean): Int {
    var shown = color and (255 shl 24)
    val less = if (dark) 0x74 else 0
    if (!edge) for (k in 0..16 step 8) shown = shown or (((maxOf(color ushr k and 0xff, less) - less) * 6 / 5).coerceAtMost(255) shl k)
    return shown
  }

  /** The uncovered pieces of the floor. */
  private fun shape(m: GuestMemory, world: Int, f: Floor, marks: List<FloorMap.Mark>, stamp: Int): FloorMap.Shape? {
    val look = m.pointer(f.model + 0x14)
    val visual = if (look != 0) m.pointer(look) else 0
    val model = if (visual != 0) m.pointer(visual) else 0
    val colors = if (visual != 0) m.pointer(visual + 0xc) else 0
    if (model == 0 || colors == 0) return null
    val extended = m.pointer(f.model + 0x18)
    val changes = if (extended != 0) m.pointer(extended + 0x1c) else 0
    val pieces = if (changes != 0) m.pointer(changes + 8) else 0
    val count = m.i32(model + 8)
    val points = m.pointer(model + 0xc)
    val parts = m.i32(model + 0x20)
    val part = m.pointer(model + 0x24)
    if (count !in 3..MOST || m.i32(colors) < count || parts !in 1..64 || points == 0 || part == 0) return null
    if (!f.whole && (pieces == 0 || m.i32(pieces + 0x204) != count)) return null
    val numbers = if (f.whole) 0 else m.i32(pieces + 0x208)
    val corners = FloorMap.Corners()
    for (p in 0 until parts) {
      val edge = m.i32(part + p * 32 + 4) == 2
      val triangles = m.pointer(part + p * 32 + 8)
      if (triangles == 0) continue
      for (i in 0 until m.i32(part + p * 32).coerceIn(0, MOST)) {
        val at = triangles + i * 20
        val first = m.u16(at)
        if (first >= count || m.u16(at + 2) >= count || m.u16(at + 4) >= count) continue
        val piece = if (f.whole) 0 else m.u8(numbers + first)
        if (!f.whole && (piece == 0 || !knows(m, world, f, piece - 1))) continue
        val dark = !f.whole && !m.flag(world, f.flags + piece - 1)
        for (k in 0..2) {
          val n = m.u16(at + k * 2)
          val x = m.f32(points + n * 12)
          val y = m.f32(points + n * 12 + 4)
          val seen = f.seen(x * f.right.x + y * f.up.x, x * f.right.y + y * f.up.y)
          corners.add(seen.x, seen.y, m.f32(points + n * 12 + 8), shown(m.i32(colors + 4 + n * 4), edge, dark))
        }
      }
    }
    return if (corners.size == 0) null else FloorMap.Shape(corners, marks, stamp)
  }

  // ---- The texts ----

  /** One of a group of texts, in one line. What stands between two backslashes is a colour or a font. */
  private fun text(m: GuestMemory, group: Int, number: Int): String {
    val texts = find(m, group)
    val places = if (texts != 0) m.pointer(texts + 8) else 0
    val from = if (texts != 0) m.i32(texts + 12) else 0
    if (places == 0 || from == 0 || number !in 0 until min(m.i32(texts + 4), 1000)) return ""
    val at = from + m.i32(places + number * 4).coerceIn(0, 0x100000)
    val line = StringBuilder()
    var coded = false
    for (i in 0 until 400) {
      val c = m.u8(at + i)
      if (c == 0) break
      if (c == '\\'.code) coded = !coded
      else if (!coded && (c > 0x20 || (line.isNotEmpty() && line.last() != ' '))) line.append(if (c <= 0x20) ' ' else c.toChar())
    }
    return line.toString().trim()
  }

  private var textsOf = emptyList<Int>()
  private var names = emptyMap<Int, String>()
  private var lines = emptyList<String>()

  /** The names of all things, by their numbers. */
  private fun names(m: GuestMemory): Map<Int, String> {
    if (names.isEmpty()) names = (0 until THING_COUNT).associateWith { text(m, THING_NAMES, it) }.filterValues { it.isNotEmpty() }
    return names
  }

  /** The place, a short and a long text for each thing to do, and then the names of what she has. Read when one of them changes. */
  private fun texts(m: GuestMemory, world: Int, things: List<Int>): List<String> {
    val place = m.i32(world + PLACE)
    val notes = variablesOf(m, m.pointer(world + NOTES))
    val goals = List(GOALS) { if (notes != 0 && it < m.i32(notes + 0x596c)) m.i32(notes + 0x5974 + it * 4) else -1 }
    // Another language has its texts at another place.
    val source = listOf(find(m, PLACE_NAMES), find(m, THING_NAMES).let { if (it != 0) m.i32(it + 12) else 0 }, place) + goals + things
    if (source == textsOf) return lines
    if (textsOf.isEmpty() || source[1] != textsOf[1]) names = emptyMap()
    val number = (0 until PLACES_COUNT).firstOrNull { m.i32(world + PLACES + it * 4) == place }
    val read = ArrayList<String>()
    read += if (number != null) text(m, PLACE_NAMES, number) else ""
    for (goal in goals) {
      val there = goal in 0 until GOAL_TEXTS
      read += if (there) text(m, GOAL_LINES, goal) else ""
      read += if (there) text(m, GOAL_LINES, goal + GOAL_TEXTS) else ""
    }
    things.mapTo(read) { names(m)[it] ?: "" }
    textsOf = source
    lines = read
    return read
  }

  // ---- The frame ----

  private var floor: FloorMap.Shape? = null

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    f.lines = emptyList()
    f.floor = null
    // The script of the display is only there in play, and shows nothing in films. It is in mode 1, in mode 2 while she looks
    // through her camera, and in mode 4 in the game's menus.
    val world = variables(m, m.pointer(WORLD_SCRIPT))
    val display = variables(m, find(m, DISPLAY_SCRIPT))
    if (world == 0 || display == 0 || m.i32(display + MODE) == 4 || m.i32(display + SHOWS) == 0) return false
    val played = m.i32(display + PLAYED)
    if (played !in 0 until CHARACTERS_COUNT) return false
    // Life counts in forties to a heart.
    fun halves(list: Int, who: Int) = m.f32(world + list + who * 4).let { if (it > 0 && it < 100000) ceil(it / 20).toInt() else 0 }
    f[Field.Capacity] = halves(MOST_LIFE, played)
    if (f[Field.Capacity] !in 1..100) return false
    f[Field.Health] = min(halves(LIFE, played), f[Field.Capacity])
    val points = Field.Points.ordinal
    f.values[points + BeyondGoodAndEvilGauges.PLAYED] = played
    val friend = m.i32(display + FRIEND)
    f.values[points + BeyondGoodAndEvilGauges.FRIEND] = -1
    if (friend in 0 until CHARACTERS_COUNT) {
      val most = min(halves(MOST_LIFE, friend), 100)
      f.values[points + BeyondGoodAndEvilGauges.FRIEND] = friend
      f.values[points + BeyondGoodAndEvilGauges.FRIEND_CAPACITY] = most
      f.values[points + BeyondGoodAndEvilGauges.FRIEND_HEALTH] = min(halves(LIFE, friend), most)
    }
    f[Field.Money] = m.i32(world + MONEY)
    f.values[points + BeyondGoodAndEvilGauges.PEARLS] = m.i32(world + PEARL_COUNT)
    // Each photograph has the number of its animal, and after these come others.
    f.values[points + BeyondGoodAndEvilGauges.ANIMALS] = (0 until ANIMAL_COUNT).count { m.i32(world + PHOTOGRAPHS + it * 4) != 0 }

    val held = m.i32(display + HELD)
    val things = ArrayList<Int>()
    for (i in 0 until THING_COUNT) {
      // Those of a vehicle are its parts and its boosts.
      val count = m.i32(world + THINGS + (played * THING_COUNT + i) * 4)
      if (count <= 0 || i == PEARL_THING || i !in names(m)) continue
      // The game writes a thing's icon as a character of one of its two sheets.
      val icon = m.i32(display + ICONS + i * 4)
      f.values[points + BeyondGoodAndEvilGauges.THINGS + things.size] =
        icon and 0xff or (if (icon ushr 8 == 0xe0) 0x100 else 0) or (if (i == held) 0x200 else 0) or (min(count, 9999) shl 16)
      things += i
      if (things.size == BeyondGoodAndEvilGauges.MOST_THINGS) break
    }
    f[Field.BagRows] = things.size
    f.lines = texts(m, world, things)
    f[Field.Words] = f.lines.hashCode() or 1
    map(m, world, played, f)
    return true
  }

  private fun map(m: GuestMemory, world: Int, played: Int, f: GamePanelFrame) {
    val floor = floorOf(m, world, played) ?: return
    f[Field.Storey] = floor.number
    f.values[Field.Points.ordinal + BeyondGoodAndEvilGauges.FLOORS] = floor.count
    val body = m.pointer(world + CHARACTERS + played * 4)
    val where = if (body != 0) m.pointer(body + 0xc) else 0
    if (floor.model == 0 || where == 0) return
    // Each place that the map covers has its own middle on it, some are turned, and in some she is always at one spot.
    val place = m.i32(world + PLACE)
    var at = m.spot(where + 0x30)
    var turn = 0
    val part = (0 until m.i32(floor.map + 0x580).coerceIn(0, PARTS)).firstOrNull { m.i32(floor.map + 0x588 + it * 4) == place }
    if (part != null) {
      if (m.i32(floor.map + 0x6d4 + part * 4) != 0) at = m.spot(floor.map + 0x5cc + part * 12)
      else {
        at = onMap(m, floor, part, at)
        turn = m.i32(floor.map + 0x690 + part * 4)
      }
    }
    val spot = floor.seen(at.x - floor.middle.x, at.y - floor.middle.y)
    val ahead = turned(-m.f32(where + 0x10), -m.f32(where + 0x14), turn).let { floor.seen(it.x, it.y) }
    if (!(abs(spot.x) < 100000 && abs(spot.y) < 100000 && ahead.x.isFinite() && ahead.y.isFinite())) return
    val marks = marks(m, world, floor)
    val stamp = stamp(m, world, floor, marks)
    if (this.floor?.stamp != stamp) this.floor = shape(m, world, floor, marks, stamp)
    f.floor = this.floor ?: return
    f[Field.East] = (spot.x * 16).toInt()
    f[Field.North] = (spot.y * 16).toInt()
    f[Field.Facing] = (atan2(ahead.x, ahead.y) * 57.29578f).roundToInt()
    f[Field.Mapped] = stamp
  }

  internal companion object {
    const val LISTS = 0x7c8880 // 256 of them, each with its place and how many entries it has: a number and an address
    const val WORLD_SCRIPT = 0x789a80
    const val DISPLAY_SCRIPT = 0x6c00ad99

    // Of the script for the whole world. A list has how many entries it has before it.
    const val PLACE = 4
    private const val CHARACTERS = 0x3e0
    private const val FLOORS = 0x418
    const val MOST_LIFE = 0x44c
    const val LIFE = 0x480
    const val MONEY = 0x4b0
    const val THINGS = 0x5d0
    private const val MAP = 0x117c
    private const val FLAGS = 0x118c
    private const val PHOTOGRAPHS = 0x17f4
    private const val NOTES = 0x3f14
    const val PLACES = 0x3f20
    private const val PEARL_COUNT = 0x472c

    private const val PLACES_COUNT = 110
    private const val CHARACTERS_COUNT = 12
    const val THING_COUNT = 50
    private const val ANIMAL_COUNT = 56
    const val JADE = 8
    private const val PEARL_THING = 45
    private const val PEARL_DETECTOR = 19

    // Of the display's script.
    const val HELD = 0x1c0
    const val MODE = 0x204
    const val ICONS = 0x6ec
    const val PLAYED = 0x864
    const val FRIEND = 0x86c
    const val SHOWS = 0x8d4

    // The game's texts: the names of the places and of the things, and what there is to do. The long text for that is 50 after
    // the short one.
    const val PLACE_NAMES = 0x2600063e
    const val THING_NAMES = 0x49018776
    private const val GOAL_LINES = 0x49018e23
    private const val GOAL_TEXTS = 50
    private const val GOALS = BeyondGoodAndEvilGauges.GOALS

    private const val PIECES = 64
    private const val PARTS = 16
    private const val MOST = 8192

    // The kinds of marks, as the page knows them.
    const val MACHINE = 0
    const val GOAL = 1
    const val PEARL = 2
    const val PEARLS = 3
  }
}
