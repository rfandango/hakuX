// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/BatmanBegins.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of
// the European disc for the Xbox.

package com.rfandango.haku_x.companion

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Batman Begins. The game's own display is one object with a part for each gauge, which are laid out as on the PlayStation 2.
 * It goes on when the game leaves a gauge out, so the panel has them all the time.
 */
internal class BatmanBeginsReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val screen = m.pointer(SCREEN)
    if (screen == 0 || PARTS.any { (part, type) -> m.i32(screen + part) != type } ||
      m.i32(screen + CORNER + FLAGS) and NO_PLAY != 0 || m.i32(screen + FLAGS) and PAUSED != 0
    ) return false
    val player = m.pointer(PLAYER).let { if (it == 0) 0 else m.pointer(it + ACTOR) }
    if (player == 0) return false
    val out = Field.Points.ordinal
    fun set(at: Int, value: Int) { f.values[out + at] = value }
    fun shown(part: Int) = m.i32(screen + part + FLAGS) and GONE == 0

    // His health is seven segments, of which the last one lit has a colour.
    val lit = m.f32(screen + HEALTH).let { if (it > 0) min(it, 1f) * SEGMENTS else 0f }
    val rest = lit - lit.toInt()
    set(BatmanBeginsGauges.HEALTH, lit.toInt())
    set(BatmanBeginsGauges.PART, if (rest <= ROUNDING) 0 else if (rest < RED) 1 else if (rest <= ORANGE) 2 else 3)
    set(BatmanBeginsGauges.HURT, if (shown(GLOW)) share(m.f32(screen + HURT)) else 0)

    foe(m, screen, ::shown, ::set)
    set(BatmanBeginsGauges.REPUTATION, share(m.f32(player + POINTS) / 100))
    set(BatmanBeginsGauges.FEAR, if (shown(FEAR)) share(m.f32(screen + FEAR + SHARE)) else -1)
    // Three strips lie below each other in the picture: red, orange and yellow.
    val strip = m.f32(screen + FEAR_COLOUR)
    set(BatmanBeginsGauges.FEAR_COLOUR, if (strip < .45f) 0 else if (strip < .7f) 1 else 2)
    set(BatmanBeginsGauges.WEAKNESS, if (shown(WEAKNESS)) share(m.f32(screen + WEAKNESS + SHARE)) else -1)
    if (textures == null) textures = pictures(m)
    return true
  }

  private fun foe(m: GuestMemory, screen: Int, shown: (Int) -> Boolean, set: (Int, Int) -> Unit) {
    val name = m.pointer(screen + NAME_TEXT + LETTERS)
    val heart = m.pointer(screen + HEART_TEXT + LETTERS)
    if (!shown(FOE) || name == 0 || heart == 0) return
    // A door or a box has the same card with nothing but its name. The rest is still that of the last enemy then.
    set(BatmanBeginsGauges.FOE, 1)
    if (shown(WEAPON_PIECE)) set(BatmanBeginsGauges.WEAPON, WEAPONS.indexOf(m.i32(screen + WEAPON_PIECE + PICTURE)) + 1)
    var beats = if (shown(HEART_TEXT)) 0 else -1
    for (i in 0 until 3) {
      val digit = m.u16(heart + i * 2) - '0'.code
      if (beats < 0 || digit !in 0..9) break
      beats = beats * 10 + digit
    }
    set(BatmanBeginsGauges.HEART, beats)
    // Red is the lowest byte here.
    val colour = m.i32(screen + HEART_COLOUR)
    set(BatmanBeginsGauges.HEART_COLOUR, 255 shl 24 or (colour and 0xff shl 16) or (colour and 0xff00) or (colour ushr 16 and 0xff))
    set(BatmanBeginsGauges.FOE_HEALTH, if (!shown(HEALTH_BAR)) -1 else share(m.f32(screen + FOE_HEALTH)))
    val letters = IntArray(BatmanBeginsGauges.NAME_SIZE)
    for (i in 0 until letters.size * 4 - 1) {
      val letter = m.u16(name + i * 2)
      if (letter !in 1..0xff) break
      letters[i / 4] = letters[i / 4] or (letter shl i % 4 * 8)
    }
    for ((i, four) in letters.withIndex()) set(BatmanBeginsGauges.NAME + i, four)
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The display's own two packs, which stay in memory. Null until both are there. */
  private fun pictures(m: GuestMemory): Map<String, GuestTexture>? {
    val found = HashMap<String, GuestTexture>()
    for ((name, place) in PICTURES) {
      val list = pack(m, place.first)
      val texture = if (list == 0) 0 else find(m, list, place.second)
      found[name] = (if (texture == 0) null else GuestTexture.read(m, texture + DIRECT3D)) ?: return null
    }
    return found
  }

  /** The loaded packs are a table with the number of each and a pointer to it. */
  private fun pack(m: GuestMemory, number: Int): Int {
    val table = m.pointer(PACKS)
    if (table == 0) return 0
    val at = (0 until m.i32(PACK_COUNT).coerceIn(0, 256)).firstOrNull { m.i32(table + it * 8) == number } ?: return 0
    return m.pointer(table + at * 8 + 4).let { if (it == 0) 0 else m.pointer(it + PACK) }
  }

  /** A pack's list of numbers is before its records. The textures themselves are in blocks of 64. */
  private fun find(m: GuestMemory, pack: Int, number: Int): Int {
    val count = -m.s16(pack + NUMBERS + 2)
    val list = pack + NUMBERS + 4 + m.i32(pack + NUMBERS + 4) - count * 4
    val at = (0 until count.coerceAtMost(1024)).firstOrNull { m.i32(list + it * 4) == number } ?: return 0
    val blocks = m.pointer(pack + TEXTURES).let { if (it == 0) 0 else m.pointer(it + 8) }
    val block = if (blocks == 0) 0 else m.pointer(blocks + at / 64 * 4)
    return if (block == 0) 0 else block + at % 64 * TEXTURE_SIZE
  }

  internal companion object {
    const val SCREEN = 0x3ef700 // of the pointer to the whole display
    const val PLAYER = 0x3f4f60
    const val ACTOR = 0x144
    const val POINTS = 0x4b0

    // The parts of the display, from its start.
    const val EMBLEM = 0x5a8
    const val GLOW = EMBLEM + 0x80
    const val REPUTATION = 0x2530
    const val FEAR = 0x290c
    const val WEAKNESS = 0x2d8c
    const val FOE = 0x3668
    const val CORNER = 0x4050
    const val NAME_TEXT = FOE + 0xec
    const val WEAPON_PIECE = FOE + 0x438
    const val HEART_TEXT = FOE + 0x578
    const val HEALTH_BAR = FOE + 0x95c // which the game hides together with the heart

    /** Each is told by its class. */
    val PARTS = mapOf(
      0 to 0x2e944c, EMBLEM to 0x2e90d8, REPUTATION to 0x2e8ee8, FEAR to 0x2e9120, WEAKNESS to 0x2e9168, FOE to 0x2e91ec,
      CORNER to 0x2ea29c, NAME_TEXT to 0x2e9a44, HEART_TEXT to 0x2e9a44,
    )

    // Of a part: why it is not drawn now, the letters of a text and the number of a picture.
    const val FLAGS = 8
    const val LETTERS = 0x70
    const val PICTURE = 0x6c
    private const val GONE = 0x1f

    /** Of the corner in menus, films and the scenes that the game plays itself, and of the whole display in the pause menu. */
    const val NO_PLAY = 0xa
    const val PAUSED = 0x20

    const val HEALTH = EMBLEM + 0x620
    const val HURT = EMBLEM + 0x630
    const val SHARE = 0x300 // of the bars
    const val FEAR_COLOUR = FEAR + 0x1a4
    const val HEART_COLOUR = HEART_TEXT + 0x8c
    const val FOE_HEALTH = FOE + 0x948

    /** Up to these shares of a segment it is red, and up to the other orange. */
    private const val SEGMENTS = 7
    private const val RED = .334f
    private const val ORANGE = .667f
    private const val ROUNDING = .0001f

    private val WEAPONS = intArrayOf(0x6000176, 0x6000177, 0x6000273, 0x6000274, 0x6000342, 0x600036a)

    // The packs of pictures.
    const val PACK_COUNT = 0x3101fc
    const val PACKS = 0x310200
    const val PACK = 0x20
    const val NUMBERS = 0xb8
    const val TEXTURES = 0x34
    const val TEXTURE_SIZE = 0x58
    const val DIRECT3D = 0x38
    const val GAUGES = 0x1090009
    const val WEAPON_PACK = 0x1090008
    val PICTURES = mapOf(
      "emblem" to (GAUGES to 0x6000265), "glow" to (GAUGES to 0x6000328), "segments" to (GAUGES to 0x600027e),
      "card" to (GAUGES to 0x600028a), "bars" to (GAUGES to 0x600032f),
    ) + WEAPONS.withIndex().associate { (i, number) -> "weapon${i + 1}" to (WEAPON_PACK to number) }

    /** In thousandths. A value that is not a number is nothing. */
    fun share(share: Float): Int = if (share > 0) (min(share, 1f) * 1000).roundToInt() else 0
  }
}
