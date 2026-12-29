// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/ShaolinMonks.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and the form
// of the pictures are those of the disc for the Xbox.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Mortal Kombat: Shaolin Monks: the players' gauges, their moves, the secrets, and the map of the room. */
internal class ShaolinMonksReader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set
  private var known: List<Int>? = null
  private var room = 0 to 0
  private var movesOf: List<Int>? = null
  private var moves = emptyList<String>()
  private var secrets: List<IntArray>? = null

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    if (m.u8(SHOWN) != 1 || m.u8(PLAYED) != 1) return false
    val progress = m.pointer(PROGRESS)
    if (progress == 0) return false
    val mode = m.i32(progress + MODE)
    if (mode != STORY && mode != KO_OP) return false
    val parts = m.i32(progress + HEALTH_PARTS)
    val part = m.i32(progress + HEALTH_PART)
    if (parts !in 1..10 || part !in 1..2000) return false
    val players = if (mode == KO_OP) 2 else 1
    var health = 0
    val fighters = IntArray(players) { m.pointer(FIGHTERS + it * FIGHTERS_STEP) }
    for ((i, fighter) in fighters.withIndex()) {
      if (fighter == 0 || !fighter(m, f, progress, i, fighter)) return false
      val body = m.pointer(fighter + BODY)
      val left = m.i32(body - BODY_IN + HEALTH)
      if (body == 0 || left < -parts * part) return false
      health += left.coerceAtLeast(0) // Two players share one bar.
    }
    if (health > parts * part) return false
    f[Field.Members] = players
    f[Field.Health] = health
    f[Field.Capacity] = parts * part
    secrets(m, f)
    pictures(m)
    map(m, f, fighters)
    moves(m)
    f.lines = moves
    f[Field.Words] = if (moves.isEmpty()) 0 else moves.hashCode() or 1
    return true
  }

  private fun fighter(m: GuestMemory, f: GamePanelFrame, progress: Int, player: Int, fighter: Int): Boolean {
    fun put(at: Int, value: Int) { f.values[Field.Points.ordinal + player * MonksFighter.SIZE + at] = value }
    val who = CHARACTERS.indexOf(m.s16(fighter + CHARACTER))
    if (who < 0 || m.i32(fighter + NUMBER) != player + 1) return false
    val results = progress + RESULTS + player * RESULTS_STEP
    val energy = m.f32(ENERGY + player * ENERGY_STEP)
    val rage = m.f32(results + RAGE)
    val rageParts = m.i32(results + RAGE_PARTS)
    val experience = m.i32(results + EXPERIENCE)
    if (!(energy >= 0 && energy <= 100) || rageParts !in 0..MOST_RAGE_PARTS) return false
    if (!(rage >= 0 && rage <= MOST_RAGE_PARTS * MonksFighter.FULL_PART) || experience !in 0..9_999_999) return false
    var has = 0
    val own = progress + MOVES + player * MOVES_STEP
    for (i in 0 until SPECIALS) {
      val level = m.u8(own + i)
      if (level > MOST_LEVELS) return false
      has = has or (level shl i * 4)
    }
    for (i in 0 until MOST_LEVELS) if (m.u8(own + FIRST_COMBO + i) != 0) has = has or (1 shl 16 + i)
    var found = 0
    val count = m.i32(FOUND + FOUND_COUNT)
    if (count in 1..MOST_FOUND) for (i in 0 until count) {
      val number = m.i32(FOUND + i * 4) - FIRST_FATALITY[who]
      if (number in 0 until MOST_FATALITIES) found = found or (1 shl number)
    }
    put(0, who)
    put(1, has)
    put(2, found)
    put(3, energy.roundToInt())
    put(4, rage.roundToInt())
    put(5, rageParts)
    put(6, experience)
    put(7, m.i32(results + BEST_COMBO).coerceIn(0, 9999))
    return true
  }

  /** The game counts a room when all of its secrets are found. What can be found or opened has a bit each. */
  private fun secrets(m: GuestMemory, f: GamePanelFrame) {
    val rooms = secrets ?: List(ROOM_COUNT) { room ->
      FIRST_BITS.indices.map { it to m.u8(ROOMS + room * ROOM_SIZE + 2 + it) }.filter { it.second != NO_SECRET }
        .map { (i, number) -> FIRST_BITS[i] + number }.toIntArray()
    }.filter { it.isNotEmpty() }.also { secrets = it }
    f[Field.SecretsCap] = rooms.size
    f[Field.Secrets] = rooms.count { bits -> bits.all { m.i32(TAKEN + it / 32 * 4) ushr it % 32 and 1 != 0 } }
  }

  // ---- The map ----

  private fun map(m: GuestMemory, f: GamePanelFrame, fighters: IntArray) {
    val scale = m.pointer(MAP + MAP_SCALE)
    if (room.first == 0 || scale == 0) return
    val across = m.f32(scale)
    val down = m.f32(scale + 4)
    val turn = m.f32(scale + 8)
    val left = m.i32(scale + 12) - ROOM_HALF
    val top = m.i32(scale + 16) - ROOM_HALF
    val x = m.f32(MAP + MAP_X)
    val z = m.f32(MAP + MAP_Z)
    val good = across > 0 && down > 0 && abs(turn) <= 360 && abs(left) <= ROOM_HALF && abs(top) <= ROOM_HALF &&
      abs(x) < 1e6f && abs(z) < 1e6f
    if (!good) return
    val s = sin(Math.toRadians(turn.toDouble())).toFloat()
    val c = cos(Math.toRadians(turn.toDouble())).toFloat()

    /** In hundredths of the map's pixels from its centre, to the east and to the north. Null outside of it. */
    fun place(atX: Float, atZ: Float): Pair<Int, Int>? {
      val east = left + ((atX - x) * c - (atZ - z) * s) / across
      val north = -top + ((atZ - z) * c + (atX - x) * s) / down
      if (!(abs(east) <= ROOM_HALF && abs(north) <= ROOM_HALF)) return null
      return (east * 100).roundToInt() to (north * 100).roundToInt()
    }

    f[Field.Room] = room.first
    for ((i, fighter) in fighters.withIndex()) {
      val (east, north) = place(m.f32(fighter + X), m.f32(fighter + Z)) ?: continue
      val at = Field.Points.ordinal + i * MonksFighter.SIZE
      f.values[at + 8] = 1
      f.values[at + 9] = east
      f.values[at + 10] = north
      val facing = m.f32(fighter + TURN) * 360 / 4096 + 180 - turn
      if (abs(facing) < 1e6f) f.values[at + 11] = facing.roundToInt().mod(360)
    }
    for (i in 0 until ICON_COUNT) {
      val icon = MAP + ICONS + i * ICON
      val thing = m.pointer(icon)
      val kind = m.i32(icon + 12)
      if (thing == 0 || m.u8(icon + 4) == 0 || kind !in 0 until MARK_KINDS) continue
      val (east, north) = place(m.f32(thing + 4), m.f32(thing + 12)) ?: continue
      f.values[Field.Points.ordinal + 2 * MonksFighter.SIZE + f[Field.Nearby]++] =
        kind shl 28 or (east and 0x3fff shl 14) or (north and 0x3fff)
    }
  }

  // ---- The pictures ----

  /** The game keeps a list of what it has loaded. Its display stays there, and the picture of the map goes with the room. */
  private fun pictures(m: GuestMemory) {
    val all = m.pointer(TEXTURES)
    val first = m.pointer(all + FIRST_TEXTURE)
    val count = (m.pointer(all + LAST_TEXTURE) - first) / TEXTURE
    if (all == 0 || first == 0 || count !in 1..MOST_TEXTURES) return
    fun number(i: Int) = m.i32(first + i * TEXTURE + 8)
    fun texture(i: Int) = m.pointer(first + i * TEXTURE + 16)
    val places = DISPLAY.map { (_, wanted) -> (0 until count).firstOrNull { number(it) == wanted && texture(it) != 0 } ?: return }
    val here = places.map(::texture)

    val loaded = m.i32(ROOM_PICTURE + 8) ushr 16
    val wanted = m.i32(ROOM_PICTURE)
    val there = m.u8(MAP + MAP_SHOWN) == 1 && wanted > 0 && loaded < count && number(loaded) == wanted
    val now = if (there) wanted to texture(loaded) else 0 to 0
    if (here == known && now == room) return

    val found = HashMap<String, GuestPicture>()
    for ((i, name) in DISPLAY.keys.withIndex()) {
      found[name] = textures?.get(name).takeIf { here == known } ?: GuestTexture.read(m, here[i]) ?: return
    }
    if (now.second != 0) {
      found[ShaolinMonksGauges.ROOM + now.first] = GuestTexture.read(m, now.second)?.takeIf { it.width == 2 * ROOM_HALF } ?: return
    }
    textures = found
    known = here
    room = now
  }

  // ---- The moves ----

  /**
   * They are a tree of the game's menu: a branch for each character, and in it one for each kind of move, whose name says
   * which. The game reads it with its first level and then keeps it.
   */
  private fun moves(m: GuestMemory) {
    val tree = m.pointer(TREE)
    val texts = m.pointer(TEXTS)
    if (tree == 0 || texts == 0 || m.u8(TREE + 8) != 1) return
    // The texts are others in another language.
    val now = listOf(tree, texts, m.i32(m.pointer(texts + COMBOS * 4)), m.i32(m.pointer(texts + FATALITIES * 4)))
    if (now == movesOf) return
    fun text(number: Int): String {
      val at = if (number in 0 until TEXT_COUNT) m.pointer(texts + number * 4) else 0
      if (at == 0) return ""
      return buildString {
        for (i in 0 until LONGEST) append((m.u8(at + i).takeIf { it != 0 } ?: break).toChar())
      }
    }
    fun name(node: Int) = m.i32(node + NODE_NAME)
    fun description(node: Int) = text(m.i32(node + NODE_TEXT))
    fun children(node: Int) = m.pointer(node + NODE_CHILDREN).let { list ->
      if (list == 0) emptyList() else List(m.i32(node + NODE_COUNT).coerceIn(0, MOST_BRANCHES)) { m.pointer(list + it * 4) }.filter { it != 0 }
    }

    val found = ArrayList<MonksMove>()
    fun add(who: Int, kind: Int, button: Int, number: Int, node: Int, name: String) {
      fun short(text: String) = text.trim(' ', '.', '\t')
      val cost = m.i32(node + NODE_COST).coerceIn(0, 0xffff)
      found += MonksMove(who, kind, button, number, cost, short(name), short(description(node).substringAfterLast('\n')))
    }
    val branches = m.pointer(tree + TREE_BRANCHES)
    if (branches == 0) return
    for (i in 0 until m.i32(tree + NODE_COUNT).coerceIn(0, MOST_BRANCHES)) {
      val character = m.pointer(branches + i * 4)
      val who = CHARACTERS.indexOf(name(character))
      if (who < 0) return
      for (kind in children(character)) when (name(kind)) {
        SPECIAL_MOVES -> for ((button, group) in children(kind).withIndex()) for ((level, move) in children(group).withIndex()) {
          add(who, MonksMove.SPECIAL, button, level, move, description(move).substringBefore('\n'))
        }
        // "Combo: " comes before the name.
        COMBOS -> for ((number, move) in children(kind).withIndex()) {
          add(who, MonksMove.COMBO, 0, number, move, description(move).substringBefore('\n').substringAfter(':'))
        }
        FATALITIES -> for (move in children(kind)) {
          add(who, MonksMove.FATALITY, 0, name(move) - FIRST_FATALITY[who], move, text(name(move)))
        }
      }
    }
    // None of the game's own is without one of the two.
    if (found.isEmpty() || found.any { it.name.isEmpty() || it.buttons.isEmpty() }) return
    moves = found.map(MonksMove::line)
    movesOf = now
  }

  internal companion object {
    /** Whether the game has its gauges up. Not in its menu, in films and while it loads, but still in its pause. */
    const val SHOWN = 0x59e3b1

    /** Not set in the scenes that the game plays itself. */
    const val PLAYED = 0x5acee7

    const val PROGRESS = 0x5acebc
    const val MODE = 0x88
    const val HEALTH_PARTS = 0x90
    const val HEALTH_PART = 0x94
    const val STORY = 0
    const val KO_OP = 1

    /** A byte each: the levels of the special moves, and whether he has a combo. */
    const val MOVES = 0x1c4
    const val MOVES_STEP = 0x1c
    const val FIRST_COMBO = 13
    private const val SPECIALS = 4
    private const val MOST_LEVELS = 5

    const val RESULTS = 0x493c
    const val RESULTS_STEP = 0x50
    const val EXPERIENCE = 4
    const val BEST_COMBO = 8
    const val RAGE = 0x18
    const val RAGE_PARTS = 0x3c
    private const val MOST_RAGE_PARTS = 3

    // A table with the players and their opponents.
    const val FIGHTERS = 0x58944c
    const val FIGHTERS_STEP = 12
    const val NUMBER = 0x68
    const val X = 0x80
    const val Z = 0x88
    const val TURN = 0x94
    const val CHARACTER = 0x1dfe

    /** It points into what has his health, a little after its beginning. */
    const val BODY = 0x200
    const val BODY_IN = 4
    const val HEALTH = 0x36c

    const val ENERGY = 0x4e65a8
    const val ENERGY_STEP = 0x24

    /** The game's numbers for the characters that the story has, in the order of [MonksFighter]. */
    private val CHARACTERS = listOf(0, 1, 0x58, 0x52)

    /**
     * The numbers of the texts with the names of all the fatalities that the players have found. Each character's names follow
     * each other from the first one on.
     */
    const val FOUND = 0x4df5dc
    const val FOUND_COUNT = 0x640
    private const val MOST_FOUND = 64
    private val FIRST_FATALITY = intArrayOf(0x426, 0x432, 0x43e, 0x456)
    private const val MOST_FATALITIES = 12

    /** A list for each room of the numbers of its secrets, in groups that each have their own first bit. */
    const val TAKEN = 0x5a375c
    const val ROOMS = 0x4a09a8
    const val ROOM_COUNT = 130
    const val ROOM_SIZE = 30
    const val NO_SECRET = 0xff
    private val FIRST_BITS = IntArray(28) {
      when {
        it < 9 -> 0x65
        it < 17 -> 0xa6
        it == 17 -> 0
        it == 18 -> 0x168
        it == 19 -> 0x5c
        else -> 0x157
      }
    }

    const val MAP = 0x4e7c5c
    const val MAP_SHOWN = 8
    const val MAP_SCALE = 0xc
    const val MAP_X = 0x50
    const val MAP_Z = 0x58
    const val ICONS = 0xbc
    const val ICON = 16
    private const val ICON_COUNT = 32
    private const val MARK_KINDS = 4
    private const val ROOM_HALF = 64

    /** The number of the map's picture, and two words later its place in the list, in the upper half. */
    const val ROOM_PICTURE = 0x503594

    const val TEXTURES = 0x637ae8
    const val FIRST_TEXTURE = 0x30
    const val LAST_TEXTURE = 0x34
    const val TEXTURE = 28
    private const val MOST_TEXTURES = 400
    val DISPLAY = mapOf("letters" to 0xa4, "small" to 0xa6, "gauges" to 0xfe, "frames" to 0xfd)

    const val TREE = 0x4efa88
    const val TREE_BRANCHES = 0x10
    const val NODE_COUNT = 0xc
    const val NODE_CHILDREN = 0x14
    const val NODE_NAME = 0x18
    const val NODE_TEXT = 0x1c
    const val NODE_COST = 0x28
    private const val MOST_BRANCHES = 16
    const val TEXTS = 0x5b04a4
    private const val TEXT_COUNT = 1751
    private const val LONGEST = 400
    const val SPECIAL_MOVES = 0x1cd
    const val COMBOS = 0x1cf
    const val FATALITIES = 0x190
  }
}
