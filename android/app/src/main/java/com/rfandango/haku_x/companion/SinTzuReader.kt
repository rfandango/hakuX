// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/SinTzu.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and the places of
// the letters are those of the Xbox version.

package com.rfandango.haku_x.companion

/**
 * Batman: Rise of Sin Tzu. The game keeps the pieces of all its displays and menus in a search tree, by a number that each piece
 * has. The numbers are the same as on the PlayStation 2.
 */
internal class SinTzuReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val out = Field.Points.ordinal
    var players = 0
    for ((i, player) in PLAYERS.withIndex()) {
      if (!shows(m, find(m, player.frame))) continue
      if (!player(m, i, player, f, out + SinTzuGauges.PLAYERS + i * SinTzuGauges.PLAYER_VALUES)) return false
      players++
    }
    if (players == 0) return false
    for ((i, goal) in GOALS.withIndex()) {
      val icon = find(m, goal.icon)
      val done = find(m, goal.done)
      val needed = find(m, goal.needed)
      val there = shows(m, find(m, goal.all))
      val counts = there && shows(m, done) && shows(m, needed)
      val at = out + i * SinTzuGauges.GOAL_VALUES
      f.values[at + SinTzuGauges.GOAL_ICON] = if (there && shows(m, icon)) pictureOf(m, icon, GOAL_ICONS) else -1
      f.values[at + SinTzuGauges.GOAL_DONE] = if (counts) m.i32(done + VALUE).coerceIn(0, 999) else -1
      f.values[at + SinTzuGauges.GOAL_ALL] = if (counts) m.i32(needed + VALUE).coerceIn(0, 999) else -1
    }
    val clock = find(m, CLOCK)
    f.values[out + SinTzuGauges.SECONDS] =
      if (shows(m, find(m, GOALS[0].all)) && shows(m, clock)) (m.i32(clock + VALUE) / 1000).coerceIn(0, 5999) else -1
    if (textures == null) textures = pictures(m)
    return true
  }

  private fun player(m: GuestMemory, number: Int, player: Player, f: GamePanelFrame, at: Int): Boolean {
    val level = m.pointer(LEVEL)
    val display = if (level == 0) 0 else m.pointer(level + DISPLAYS[number])
    val status = if (display == 0) 0 else m.pointer(display + STATUS)
    if (status == 0 || m.i32(status) != STATUS_KIND) return false
    val health = m.pointer(status + HEALTH_BAR)
    val power = m.pointer(status + POWER_BAR)
    if (health == 0 || power == 0) return false
    f.values[at + SinTzuGauges.THERE] = 1
    f.values[at + SinTzuGauges.SIGN] = pictureOf(m, find(m, player.sign), SIGNS)
    f.values[at + SinTzuGauges.HEALTH] = m.i32(health + DRAWN_HEALTH).coerceIn(0, 1000)
    f.values[at + SinTzuGauges.POWER] = m.i32(power + POWER).coerceIn(0, 100)
    f.values[at + SinTzuGauges.NUMBER] = m.i32(status + NUMBER_SHOWN).coerceIn(0, 99)
    f.values[at + SinTzuGauges.GADGET] = pictureOf(m, find(m, player.gadget), GADGETS)
    return true
  }

  /** The piece with this number, or 0. */
  private fun find(m: GuestMemory, number: Int): Int {
    val tree = m.pointer(TREE)
    val head = if (tree == 0) 0 else m.pointer(tree + HEAD)
    var node = if (head == 0) 0 else m.pointer(head + ROOT)
    repeat(DEEPEST) {
      if (node == 0 || node == head) return 0
      val here = m.i32(node + KEY)
      if (here == number) return m.pointer(node + PIECE).let { if (it != 0 && m.i32(it + OWN_NUMBER) == number) it else 0 }
      node = m.pointer(node + if (number < here) LESS else MORE)
    }
    return 0
  }

  private fun shows(m: GuestMemory, piece: Int) = piece != 0 && m.u8(piece + VISIBLE) != 0 && m.f32(piece + LEFT) < ASIDE

  /** Which of the pictures in these places of the table a piece has, or -1. */
  private fun pictureOf(m: GuestMemory, piece: Int, places: IntRange): Int {
    val skin = if (piece == 0) 0 else m.pointer(piece + SKIN)
    val layers = if (skin == 0) 0 else m.pointer(skin + LAYERS)
    val head = if (layers == 0) 0 else m.pointer(layers + 0xc)
    val node = if (head == 0) 0 else m.pointer(head)
    val layer = if (node == 0) 0 else m.pointer(node + 8)
    val at = if (layer == 0) 0 else m.i32(layer + PLACE) - TABLE
    return if (at and 3 == 0 && at / 4 in places) at / 4 - places.first else -1
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The game loads them all when it starts, upside down. Null until they are there. */
  private fun pictures(m: GuestMemory): Map<String, GuestPicture>? {
    val found = HashMap<String, GuestPicture>()
    for ((name, place) in PICTURES) found[name] = texture(m, place) ?: return null
    val letters = LETTERS.map { texture(m, it) ?: return null }
    found["digits"] = GuestPicture { name -> digits(name, letters.map { it.image(name) }) }
    return found
  }

  private fun texture(m: GuestMemory, place: Int): GuestPicture? {
    val material = m.pointer(TABLE + place * 4)
    val layer = if (material == 0) 0 else m.pointer(material + 0x5c)
    val texture = if (layer == 0) 0 else m.pointer(layer)
    val at = if (texture == 0) 0 else m.pointer(texture)
    val direct3d = if (at == 0) 0 else m.pointer(at + DIRECT3D)
    return if (direct3d == 0) null else GuestTexture.read(m, direct3d)?.flipped()
  }

  internal companion object {
    const val TREE = 0x3b908c // of the pointer to it
    const val HEAD = 0x10
    const val ROOT = 4

    // Of a node of the tree, and of the piece it leads to.
    const val LESS = 0
    const val MORE = 8
    const val KEY = 0xc
    const val PIECE = 0x10
    private const val DEEPEST = 40
    const val OWN_NUMBER = 4
    const val VISIBLE = 0xd
    const val LEFT = 0x14
    const val SKIN = 0x30
    const val VALUE = 0xb0

    /** While something else is on the screen, such as the pause menu, the game has its display this far to the side. */
    const val ASIDE = 900f

    /** Of a skin the list of its layers, and of a layer the place in the table where its picture is. */
    const val LAYERS = 0x1c
    const val PLACE = 0x20

    /** The usual goal in the middle of the top, and one that some places have below: each as a whole and its parts. */
    class Goal(val all: Int, val icon: Int, val done: Int, val needed: Int)

    val GOALS = listOf(
      Goal(0x4b0001a6, 0x4b00018c, 0x4b00018d, 0x4b00018e), Goal(0x36b0067b, 0x4b000e69, 0x36b0067c, 0x36b0067d),
    )
    const val CLOCK = 0x4b00018b

    /** The frame of a player's gauges, the sign in it, and the picture of the gadget. */
    class Player(val frame: Int, val sign: Int, val gadget: Int)

    val PLAYERS = listOf(Player(0x4b000002, 0x4b000031, 0x4b000059), Player(0x4b00001d, 0x4b000033, 0x4b00006b))

    /** What runs the level has the display of each player. */
    const val LEVEL = 0x3b9308
    val DISPLAYS = listOf(0x18, 0x2c)
    const val STATUS = 4
    const val STATUS_KIND = 0x33a5c8

    // Of the status: the bars, and the number at the end of the upper one. Health goes up to 1000, and power is in percent.
    const val HEALTH_BAR = 4
    const val DRAWN_HEALTH = 0x38
    const val POWER_BAR = 0xc
    const val POWER = 0x60
    const val NUMBER_SHOWN = 0x4d4

    /** Each picture has its place in a table of descriptions, always the same one. */
    const val TABLE = 0x3ae34c
    private val GADGETS = 25..31
    private val SIGNS = 40..43
    private val GOAL_ICONS = 92..94

    val PICTURES = (0..4).associate { "frame$it" to it } + mapOf("health" to 5, "power" to 8, "glow" to 9) +
      (0..3).associate { "wing$it" to 21 + it } + (0..6).associate { "gadget$it" to GADGETS.first + it } +
      (0..3).associate { "sign$it" to SIGNS.first + it } + (0..2).associate { "goal$it" to GOAL_ICONS.first + it }

    /** The game's letters, on two sheets. */
    val LETTERS = listOf(104, 105)

    /** Of a picture's description: the texture as Direct3D has it. */
    const val DIRECT3D = 0x34

    /** Where the digits, the colon and the slash are: the sheet, the left and upper edge, and the size. */
    private val CHARACTERS = listOf(
      intArrayOf(0, 89, 132, 35, 34), intArrayOf(0, 222, 132, 19, 34), intArrayOf(0, 175, 27, 33, 34), intArrayOf(0, 32, 132, 32, 34),
      intArrayOf(0, 210, 221, 37, 34), intArrayOf(0, 211, 27, 33, 34), intArrayOf(0, 168, 221, 34, 34), intArrayOf(0, 126, 221, 32, 34),
      intArrayOf(0, 210, 62, 34, 34), intArrayOf(0, 217, 97, 33, 34), intArrayOf(0, 64, 230, 14, 25), intArrayOf(1, 108, 48, 19, 34),
    )
    private const val CELL = 38
    private const val HEIGHT = 34

    /** The characters side by side, as the page has them. */
    fun digits(name: String, sheets: List<RwImage>): RwImage {
      val across = CHARACTERS.size * CELL
      val pixels = IntArray(across * HEIGHT)
      for ((i, c) in CHARACTERS.withIndex()) {
        val (sheet, left, top, width, height) = c
        for (y in 0 until height) {
          val from = (top + y) * sheets[sheet].width + left
          sheets[sheet].pixels.copyInto(pixels, (y + (HEIGHT - height) / 2) * across + i * CELL, from, from + width)
        }
      }
      return RwImage(name, across, HEIGHT, pixels)
    }
  }
}
