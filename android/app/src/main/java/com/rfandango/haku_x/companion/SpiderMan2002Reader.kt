// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/SpiderMan2002.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and what the
// objects look like are those of the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Spider-Man, the game of the film of 2002. Its display is made of parts, of which an object's class tells the kind: the
 * interface has those that every level has, and the level's script adds what its goals need.
 */
internal class SpiderMan2002Reader : GameReader {
  /** The pictures that the page needs now, by the place of the game's picture. */
  private val needed = LinkedHashMap<String, Int>()
  private var made = emptyMap<String, Int>()

  override var textures: Map<String, GuestPicture>? = null
    private set

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val game = m.pointer(GAME)
    val display = part(m, game, INTERFACE, INTERFACE_KIND)
    val script = part(m, game, SCRIPT, SCRIPT_KIND)
    if (display == 0 || script == 0 || m.u8(game + IS_ELSEWHERE) != 0 || !isShown(m, display)) return false
    val hero = part(m, display, HERO, HERO_KIND)
    val compass = part(m, display, COMPASS, COMPASS_KIND)
    val altimeter = part(m, display, ALTIMETER, ALTIMETER_KIND)
    val player = follow(m, m.pointer(CHARACTERS), PLAYER)
    val body = follow(m, player, BODY)
    val abilities = follow(m, player, ABILITIES)
    if (hero == 0 || compass == 0 || altimeter == 0 || body == 0 || abilities == 0 || follow(m, player, LIFE) == 0) return false

    needed.clear()
    val out = Field.Points.ordinal
    var parts = 0
    need("frame", pictureOf(m, follow(m, hero, FRAME)))
    need("hero", pictureOf(m, follow(m, hero, FACE)))
    need("hero dark", pictureOf(m, follow(m, hero, DARK_FACE)))
    if (isShown(m, hero)) {
      parts = parts or SpiderMan2002Gauges.HAS_HERO
      if (isShown(m, m.pointer(hero + DARK_FACE))) parts = parts or SpiderMan2002Gauges.IS_DARK
      f.values[out + SpiderMan2002Gauges.HEALTH] = lifeOf(m, player)
      f.values[out + SpiderMan2002Gauges.FLASH] = share(m.f32(hero + FLASH), 1f)
      f.values[out + SpiderMan2002Gauges.WEB_LEFT] = webOf(m, abilities)
    }
    val position = body + POSITION
    val dials = follow(m, follow(m, follow(m, compass, SHELL), FORM), BITS)
    if (dials != 0) for ((i, name) in DIALS.withIndex()) need(name, dial(m, m.pointer(dials + i * 4), i == GLOW))
    if (isShown(m, compass)) {
      parts = parts or SpiderMan2002Gauges.HAS_COMPASS
      f.values[out + SpiderMan2002Gauges.ANGLE] = angleTo(m, compass + TARGET, position)
      // The dial that glows when he is there is one of the parts of its shell.
      val glow = if (dials == 0) 0 else m.pointer(dials + GLOW * 4)
      if (glow != 0 && m.i32(glow + IS_OFF) == 0) parts = parts or SpiderMan2002Gauges.IS_THERE
    }
    need("altimeter", pictureOf(m, m.pointer(altimeter + ALTIMETER_HIGH)))
    need("altimeter low", pictureOf(m, m.pointer(altimeter + ALTIMETER_LOW)))
    if (isShown(m, altimeter)) {
      val place = m.pointer(abilities + PLACE)
      val floor = if (place != 0) m.f32(place + FLOOR) else 0f
      val roof = if (place != 0) m.f32(place + ROOF) else 100f
      if (roof > floor) {
        parts = parts or SpiderMan2002Gauges.HAS_ALTIMETER
        f.values[out + SpiderMan2002Gauges.CELL] = cellOf(m.f32(position + 4), floor, roof)
        f.values[out + SpiderMan2002Gauges.GOAL_CELL] = cellOf(m.f32(altimeter + TARGET_HEIGHT), floor, roof)
      }
    }
    val clock = part(m, script, CLOCK, CLOCK_KIND)
    if (clock != 0) {
      for (i in 0..9) need("$i", pictureOf(m, m.pointer(clock + DIGITS + i * 4)))
      if (isShown(m, clock)) {
        parts = parts or SpiderMan2002Gauges.HAS_CLOCK
        fun digit(i: Int) = m.i32(clock + TIME + i * 4).coerceIn(0, 9)
        f.values[out + SpiderMan2002Gauges.TIME] = ((digit(0) * 6 + digit(1)) * 10 + digit(2)) * 10 + digit(3)
        val first = m.pointer(clock + DIGITS)
        if (first != 0) {
          var colour = 0
          for (i in 0..2) colour = colour shl 8 or share(m.f32(first + COLOUR + i * 4), 1f) * 255 / 1000
          f.values[out + SpiderMan2002Gauges.TIME_COLOUR] = colour
        }
      }
    }
    foes(m, display, f, out)
    parts = parts or goals(m, script, f, out)
    f.values[out + SpiderMan2002Gauges.PARTS] = parts
    if (needed != made) make(m)
    return true
  }

  /** The foes that have a bar now, and those he looks after. */
  private fun foes(m: GuestMemory, display: Int, f: GamePanelFrame, out: Int) {
    var count = 0
    eachPart(m, display) { part, kind ->
      if (kind !in FOE_KINDS || !isShown(m, part) || count >= SpiderMan2002Gauges.FOES) return@eachPart
      val shield = kind == SHIELD_KIND
      val at = out + SpiderMan2002Gauges.FOES_FIRST + count * SpiderMan2002Gauges.FOE_VALUES
      f.values[at] = 1 or (if (m.i32(part + SIDE) > 0) SpiderMan2002Gauges.FOE_LEFT else 0) or
        (if (shield) SpiderMan2002Gauges.FOE_SHIELD else 0)
      f.values[at + 1] = lifeOf(m, m.pointer(part + FOE_LIFE))
      if (shield) f.values[at + 2] = share(m.f32(part + SHIELD), m.f32(part + SHIELD_MOST))
      need("foe $count", pictureOf(m, m.pointer(part + FOE_FACE)))
      if (count == 0) need("foe frame", pictureOf(m, m.pointer(part + FOE_FRAME)))
      count++
    }
  }

  /** What the level is about. Returns the page's parts that it needs. */
  private fun goals(m: GuestMemory, script: Int, f: GamePanelFrame, out: Int): Int {
    var parts = 0
    f.values[out + SpiderMan2002Gauges.COUNT] = -1
    f.values[out + SpiderMan2002Gauges.CHASE] = -1
    eachPart(m, script) { part, kind ->
      if (!isShown(m, part)) return@eachPart
      if (kind == TEXTS_KIND) {
        val at = out + SpiderMan2002Gauges.COUNT
        f.values[at] = maxOf(f.values[at], numberIn(m, part))
        return@eachPart
      }
      if (kind != PICTURE_KIND) return@eachPart
      val picture = m.pointer(part + PICTURE)
      // The names of all that matter here begin with one of these.
      val start = if (picture == 0) 0 else m.i32(picture + NAME)
      if (start and 0xffffff != IB && start != E_CH && start !in KEYS) return@eachPart
      val name = m.text(picture + NAME, LONGEST)
      when {
        name == "ib_vulturechase" -> need("chased", picture)
        name == "e_chase_bar" -> need("chase", picture)
        name == "e_chase_bar_spider" -> {
          need("chaser", picture)
          f.values[out + SpiderMan2002Gauges.CHASE] = share(m.f32(part + ACROSS) - BAR_FROM, BAR_WIDE)
        }
        start in KEYS && (name.endsWith("_on") || name.endsWith("_off")) ->
          f.values[out + SpiderMan2002Gauges.KEYS] =
            f.values[out + SpiderMan2002Gauges.KEYS] or ((if (name.endsWith("_on")) 0x11 else 1) shl KEYS.indexOf(start))
        name.startsWith("ib_") -> {
          need("count", picture)
          parts = SpiderMan2002Gauges.HAS_COUNT
        }
      }
    }
    return parts
  }

  /** The number in the text beside the picture of what is counted, or -1. */
  private fun numberIn(m: GuestMemory, texts: Int): Int {
    if (m.f32(texts + ACROSS) !in .75f..<.9f || m.f32(texts + DOWN) !in .15f..<.3f) return -1
    val from = m.pointer(texts + PARTS)
    val text = if (from != 0 && m.pointer(texts + PARTS_END) == from + 4) m.pointer(from) else 0
    if (text == 0 || m.i32(text) != TEXT_KIND || !isShown(m, text)) return -1
    val string = m.pointer(text + STRING)
    val number = if (string == 0) "" else m.text(string, 5)
    return if (number.length in 1..4 && number.all { it in '0'..'9' }) number.toInt() else -1
  }

  private inline fun eachPart(m: GuestMemory, owner: Int, what: (part: Int, kind: Int) -> Unit) {
    val from = m.pointer(owner + PARTS)
    val to = m.pointer(owner + PARTS_END)
    if (from == 0 || to < from || to - from > MOST_PARTS * 4) return
    for (at in from until to step 4) {
      val part = m.pointer(at)
      if (part != 0) what(part, m.i32(part))
    }
  }

  private fun follow(m: GuestMemory, owner: Int, at: Int) = if (owner == 0) 0 else m.pointer(owner + at)

  /** The part of this kind that the owner has there, or 0. */
  private fun part(m: GuestMemory, owner: Int, at: Int, kind: Int) =
    follow(m, owner, at).let { if (it != 0 && m.i32(it) == kind) it else 0 }

  /** Whether the game has it on the screen. */
  private fun isShown(m: GuestMemory, part: Int) = part != 0 && m.i32(part + FLAGS) and SHOWN != 0

  private fun lifeOf(m: GuestMemory, character: Int): Int {
    val life = follow(m, character, LIFE)
    return if (life == 0) 0 else share(m.i32(life + LIFE_NOW).toFloat(), m.i32(life + LIFE_MOST).toFloat())
  }

  private fun webOf(m: GuestMemory, abilities: Int): Int {
    val from = m.pointer(abilities + ABILITY_LIST)
    val to = m.pointer(abilities + ABILITY_LIST + 4)
    if (from == 0 || to < from || to - from > MOST_ABILITIES * 4) return 0
    for (at in from until to step 4) {
      val web = m.pointer(at)
      if (web == 0 || m.i32(web + ID) != WEB_ID || m.i32(web + ID + 4) != WEB_ID_2) continue
      val least = m.f32(web + WEB_LEAST)
      return share(m.f32(web + WEB_NOW) - least, m.f32(web + WEB_MOST) - least)
    }
    return 0
  }

  /** Where the goal is from the way the camera looks, in tenths of a degree clockwise, or -1. */
  private fun angleTo(m: GuestMemory, target: Int, position: Int): Int {
    val lens = follow(m, m.pointer(CAMERAS), 0x18)
    val own = follow(m, lens, 0x38)
    val camera = if (own != 0) own else follow(m, follow(m, lens, 0x28), 0x144)
    val matrix = follow(m, camera, 0x60)
    if (matrix == 0) return -1
    val x = m.f32(target) - m.f32(position)
    val z = m.f32(target + 8) - m.f32(position + 8)
    val right = x * m.f32(matrix) + z * m.f32(matrix + 8)
    val ahead = x * m.f32(matrix + 0x20) + z * m.f32(matrix + 0x28)
    val angle = atan2(right, ahead) * 1800 / PI.toFloat()
    return if (angle.isFinite()) (angle.roundToInt() + 3600) % 3600 else -1
  }

  // ---- The game's pictures ----

  private fun need(name: String, picture: Int) {
    if (picture != 0) needed[name] = picture
  }

  private fun pictureOf(m: GuestMemory, part: Int) = follow(m, part, PICTURE)

  /** The picture of one of the compass's dials, which are models. The glow is the first of two that take turns. */
  private fun dial(m: GuestMemory, dial: Int, turns: Boolean): Int {
    val picture = follow(m, follow(m, follow(m, dial, MATERIAL), SURFACE), SURFACE_PICTURE)
    return if (turns) follow(m, follow(m, picture, TURNS), 0) else picture
  }

  private fun make(m: GuestMemory) {
    val found = HashMap<String, GuestPicture>()
    for ((name, picture) in needed) {
      val direct3d = m.pointer(picture + DIRECT3D)
      // While a level is loaded, some are not there yet: another try then.
      found[name] = (if (direct3d == 0) null else GuestTexture.read(m, direct3d)) ?: return
    }
    made = LinkedHashMap(needed)
    textures = found
  }

  internal companion object {
    const val GAME = 0x4bd354
    const val CAMERAS = 0x4bd370
    const val CHARACTERS = 0x4c13f8

    // Of the game: the interface, what the script of the level adds to it, and whether something else is on the screen.
    const val INTERFACE = 0x50
    const val SCRIPT = 0x54
    const val IS_ELSEWHERE = 0x17e

    // Of any part. The first word is its kind.
    const val FLAGS = 4
    const val SHOWN = 1
    const val PARTS = 0x1c
    const val PARTS_END = 0x20
    const val ACROSS = 0x3c
    const val DOWN = 0x40
    const val COLOUR = 0xb0
    const val STRING = 0x168
    const val PICTURE = 0x1c4
    private const val MOST_PARTS = 2048

    const val INTERFACE_KIND = 0x395b88
    const val SCRIPT_KIND = 0x399ff8
    const val HERO_KIND = 0x395990
    const val COMPASS_KIND = 0x395aa8
    const val ALTIMETER_KIND = 0x395558
    const val CLOCK_KIND = 0x399f40
    const val PICTURE_KIND = 0x384758
    const val TEXTS_KIND = 0x3848d8
    const val TEXT_KIND = 0x384820

    /** The bars of foes. The last one is of him who has a glider too: that goes first, and it is the farther half of his bar. */
    const val FOE_KIND = 0x395248
    const val SHIELD_KIND = 0x3957d0
    private val FOE_KINDS = setOf(FOE_KIND, 0x395620, 0x395718, SHIELD_KIND)

    // Of the interface, and of the level's script.
    const val HERO = 0x164
    const val COMPASS = 0x17c
    const val ALTIMETER = 0x180
    const val CLOCK = 0x160

    // Of the hero's bars.
    const val FRAME = 0x160
    const val FACE = 0x164
    const val DARK_FACE = 0x168
    const val FLASH = 0x178

    // Of a foe's bar.
    const val FOE_FACE = 0x1c0
    const val FOE_FRAME = 0x1c4
    const val SHIELD_MOST = 0x1c8
    const val SHIELD = 0x1cc
    const val FOE_LIFE = 0x1d0
    const val SIDE = 0x1d4

    // Of the compass, whose dials are the parts of a model.
    const val SHELL = 0x160
    const val TARGET = 0x164
    const val FORM = 0x160
    const val BITS = 0x100
    const val IS_OFF = 0x64
    const val MATERIAL = 0x8c
    const val SURFACE = 0x58
    const val SURFACE_PICTURE = 0x3c
    const val TURNS = 0x28
    private val DIALS = listOf("ring", "bubble", "arrow", "glow")
    private const val GLOW = 3

    // Of the altimeter and the clock.
    const val ALTIMETER_HIGH = 0x178
    const val ALTIMETER_LOW = 0x17c
    const val TARGET_HEIGHT = 0x184
    const val DIGITS = 0x160
    const val TIME = 0x198

    // Of a character: the body, what it can do, and its life.
    const val PLAYER = 0x134
    const val BODY = 0x60
    const val POSITION = 0x30
    const val ABILITIES = 0xc0
    const val LIFE = 0xc8
    const val LIFE_NOW = 8
    const val LIFE_MOST = 0x10

    // Of the abilities: a list, in which the web is known by its ID, and where he is.
    const val ABILITY_LIST = 0x90
    private const val MOST_ABILITIES = 32
    const val ID = 0x20
    const val WEB_ID = 0x1710767a
    const val WEB_ID_2 = 0x89f61352.toInt()
    const val WEB_NOW = 0x30c
    const val WEB_LEAST = 0x310
    const val WEB_MOST = 0x314
    const val PLACE = 0x48
    const val FLOOR = 0x7e8
    const val ROOF = 0x7ec

    /** Of a picture: its name, and the texture as Direct3D has it. */
    const val NAME = 0x30
    const val DIRECT3D = 0x1c
    private const val LONGEST = 32

    /** How the names of the pictures for a level's goals begin: "ib_", "e_ch", and "a_gr", "b_bl", "c_ye" and "d_re" of the keys. */
    private const val IB = 0x5f6269
    private const val E_CH = 0x68635f65
    private val KEYS = listOf(0x72675f61, 0x6c625f62, 0x65795f63, 0x65725f64)

    /** The ends of the bar of a chase on the screen. */
    private const val BAR_FROM = .434f
    private const val BAR_WIDE = .882f - BAR_FROM

    /** How much there is, in thousandths. */
    fun share(value: Float, most: Float): Int = if (most > 0 && value > 0) (minOf(value / most, 1f) * 1000).roundToInt() else 0

    /** Which of the altimeter's cells from its top is lit, as the game rounds it. */
    fun cellOf(height: Float, floor: Float, roof: Float): Int {
      val cell = (roof - height) / (roof - floor) * (128 + 32 - 14) / 6
      return if (cell >= 0) minOf(cell, 23f).toInt() else 0
    }
  }
}
