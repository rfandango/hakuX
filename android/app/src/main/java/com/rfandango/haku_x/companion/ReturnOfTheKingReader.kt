// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/ReturnOfTheKing.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and the form
// of the pictures are those of the American disc for the Xbox.

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** The Return of the King: what the parts of the game's own display show, and their pictures. */
internal class ReturnOfTheKingReader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set
  private var made: List<Int>? = null

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val all = m.pointer(DISPLAY)
    // The page is for one player, and in films and menus the game does not draw its display.
    if (all == 0 || m.i32(DRAWN) != 1 || !shown(m, all) || m.i32(all) != m.i32(PAGE) || m.i32(SECOND_DISPLAY) != 0) return false
    val health = m.pointer(DISPLAY + HEALTH)
    val experience = m.pointer(DISPLAY + EXPERIENCE)
    val momentum = m.pointer(DISPLAY + MOMENTUM)
    val arrows = m.pointer(DISPLAY + ARROWS)
    val points = m.pointer(DISPLAY + POINTS)
    if (health == 0 || experience == 0 || momentum == 0 || arrows == 0 || points == 0) return false
    fun put(at: Int, value: Int) { f.values[Field.Points.ordinal + at] = value }
    val hero = which(m, HEADS)
    put(ReturnOfTheKingGauges.HERO, hero)
    put(ReturnOfTheKingGauges.WEAPON, which(m, WEAPONS))
    put(ReturnOfTheKingGauges.HEALTH, thousandths(m, health))
    put(ReturnOfTheKingGauges.MOMENTUM, thousandths(m, momentum))
    put(ReturnOfTheKingGauges.EXPERIENCE, thousandths(m, experience))
    val left = m.f32(arrows + VALUE)
    put(ReturnOfTheKingGauges.ARROWS, if (shown(m, arrows) && left >= 0 && left < 1000) left.toInt() else -1)
    // A text like "@360/1000".
    val text = if (shown(m, points)) m.pointer(points + LETTERS) else 0
    val numbers = if (text != 0) POINTS_TEXT.matchEntire(m.text(text, 20)) else null
    put(ReturnOfTheKingGauges.POINTS, numbers?.groupValues?.get(1)?.toInt() ?: -1)
    put(ReturnOfTheKingGauges.NEEDED_POINTS, numbers?.groupValues?.get(2)?.toInt() ?: -1)
    pictures(m)
    return hero >= 0
  }

  private fun shown(m: GuestMemory, part: Int) = part != 0 && m.u16(part + STATE) == 1

  /** Which of these parts shows, or -1. */
  private fun which(m: GuestMemory, parts: IntArray) = parts.indexOfFirst { shown(m, m.pointer(DISPLAY + it)) }

  /** A part's value, which goes up to 1. */
  private fun thousandths(m: GuestMemory, part: Int): Int {
    val value = m.f32(part + VALUE)
    return if (value.isFinite()) (value.coerceIn(0f, 1f) * 1000).roundToInt() else 0
  }

  // ---- The pictures ----

  /** All pictures of the display are in one list, with a name and the number of its texture for each. */
  private fun pictures(m: GuestMemory) {
    val entry = m.pointer(m.pointer(DISPLAY + HEAD_RING).takeIf { it != 0 }?.plus(PICTURE) ?: return)
    val font = m.pointer(FONT)
    if (entry == 0 || font == 0) return
    val first = entry - m.i32(entry + NUMBER) * ENTRY
    val textures3d = m.pointer(first - ENTRIES + TEXTURES)
    if (made == listOf(first, textures3d, font)) return
    val count = (textures3d - first) / ENTRY
    if (m.i32(first + NUMBER) != 0 || count !in 1..200) return
    val places = (0 until count).associateBy { m.text(first + it * ENTRY, NAME) }
    val found = HashMap<String, GuestPicture>()
    for (name in ReturnOfTheKingGauges.PICTURES) {
      val texture = GuestTexture.read(m, textures3d + (places[name] ?: return) * TEXTURE) ?: return
      found[name] = GuestPicture { Smooth.larger(it, texture.image(it), 3) }
    }
    found["digits"] = digits(m, font + FONT_TEXTURE) ?: return
    textures = found
    made = listOf(first, textures3d, font)
  }

  /** The game's lettering has each character in a place of its own. Those of the numbers get cells of one size. */
  private fun digits(m: GuestMemory, texture: Int): GuestPicture? {
    // 16 shades of white, a byte for each pixel.
    if (m.i32(texture + 12) and 0x0ff0ff00 != 0x09900b00) return null
    val pixels = m.i32(texture + 4) or (1 shl 31)
    val copy = ByteBuffer.allocate(LETTERS_SIZE * LETTERS_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until copy.capacity() step 4) copy.putInt(i, m.i32(pixels + i))
    return GuestPicture { name ->
      val ink = FloatArray(LETTERS_SIZE * LETTERS_SIZE) {
        copy.get(RenderWare.swizzled(it % LETTERS_SIZE, it / LETTERS_SIZE, LETTERS_SIZE, LETTERS_SIZE)).coerceIn(0, 15) / 15f
      }
      val wide = ReturnOfTheKingGauges.DIGITS.width
      val high = ReturnOfTheKingGauges.DIGITS.height
      val across = PLACES.size * wide
      val sheet = IntArray(across * high) { 0xffffff }
      for ((i, place) in PLACES.withIndex()) {
        val (x, y, w, h, down) = place
        GuestFont.enlarge(
          ink, y * LETTERS_SIZE + x, LETTERS_SIZE, w, h, LARGER, (wide / LARGER - w) / 2, down, sheet, i * wide, across, wide, high,
        )
      }
      RwImage(name, across, high, sheet)
    }
  }

  internal companion object {
    /** The parts of the first player's display, one pointer each, and those of the second player's, which are 0 without one. */
    const val DISPLAY = 0x1dacc4
    const val SECOND_DISPLAY = 0x1dad54
    const val HEAD_RING = 4
    const val EXPERIENCE = 8
    const val HEALTH = 0xc
    const val MOMENTUM = 0x18
    const val ARROWS = 0x30
    const val POINTS = 0x8c
    val HEADS = intArrayOf(0x48, 0x4c, 0x58, 0x6c, 0x70, 0x78, 0x80, 0x7c, 0x84)
    val WEAPONS = intArrayOf(0x44, 0x50, 0x54, 0x74, 0x88, 0x5c, 0x60, 0x64, 0x68)

    /** Whether the game draws its display, which it does not in films, and the page that it draws. The menus are other pages. */
    const val DRAWN = 0x1db2f8
    const val PAGE = 0x1db2d8

    // Of a part, whose page comes first.
    const val STATE = 0x74
    const val VALUE = 0x88
    const val LETTERS = 0x8c
    const val PICTURE = 0x90
    private val POINTS_TEXT = Regex("@(\\d{1,7})/(\\d{1,7})")

    // Of the list of pictures, and of one of them.
    const val ENTRIES = 0x40
    const val TEXTURES = 0x20
    const val ENTRY = 0x50
    const val NAME = 16
    const val NUMBER = 0x48
    const val TEXTURE = 20

    const val FONT = 0x1d90a4
    const val FONT_TEXTURE = 0x438
    private const val LETTERS_SIZE = 512
    private const val LARGER = 4

    /** Where the characters of "0123456789/" are in the lettering, their size, and how far below the top of the line they start. */
    private val PLACES = listOf(
      intArrayOf(430, 1, 21, 19, 7), intArrayOf(452, 1, 14, 19, 7), intArrayOf(172, 1, 17, 19, 7), intArrayOf(332, 21, 16, 21, 7),
      intArrayOf(178, 44, 19, 24, 7), intArrayOf(294, 21, 18, 21, 7), intArrayOf(158, 44, 18, 24, 2), intArrayOf(364, 1, 16, 19, 7),
      intArrayOf(26, 44, 16, 22, 4), intArrayOf(394, 44, 18, 26, 6), intArrayOf(138, 158, 16, 34, 0),
    )
  }
}
