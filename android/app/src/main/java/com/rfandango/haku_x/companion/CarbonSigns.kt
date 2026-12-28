// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeedCarbon.cpp and NeedForSpeed.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's
// textures.

package com.rfandango.haku_x.companion

/** The signs and letters of Need for Speed: Carbon, out of its memory. */
internal object CarbonSigns {
  // In the order of the page's own lists.
  private val MAP = listOf(
    "MINIMAP_ICON_CAR", "MINIMAP_ICON_EVENT", "MINIMAP_ICON_EVENT_OWNED", "MINIMAP_ICON_EVENT_BOSSRACE", "MINIMAP_ICON_EVENT_BOSSRACE_OWNED",
    "MINIMAP_ICON_EVENT_RACEWAR", "MINIMAP_ICON_EVENT_RACEWAR_OWNED", "MINIMAP_ICON_CAR_LOT", "SAFEHOUSE_ICON", "MINIMAP_ICON_CHOP_SHOP",
    "MINIMAP_ICON_CHECKPOINT", "MINIMAP_ICON_FINISHLINE", "MINIMAP_ICON_ROADBLOCK", "MINIMAP_ICON_SPEEDTRAP", "MINIMAP_ICON_PURSUIT_BREAKER",
    "MINIMAP_ICON_HIDING_SPOT", "HEAT_ICON",
  )
  private val DISPLAY = listOf("NOS_ICON", "SPEEDBREAKER_ICON", "HUD_GEAR", "COPS_INVOLVED", "COPS_DESTROYED", "TIMER_ICON", "POINTS_ICON")

  // In the order of [Field.Wingman].
  private val CREW = listOf("WINGMAN_BLOCKER", "WINGMAN_PATHFINDER", "WINGMAN_DRAFTER")

  private val NUMBERS = MAP.withIndex().associate { (i, name) -> CarbonMap.numberOf(name) to i }
  private const val RACE = 1
  private const val RACE_WON = 2

  /**
   * The number of the sign with this name on the map, or -1. The small map has the same sign in another colour for a race that he has
   * won, and the map in the menu a tick.
   */
  fun numberOf(name: Int, colour: Int): Int {
    val sign = NUMBERS[name] ?: return -1
    return if (sign == RACE && colour == 0xf0e600) RACE_WON else sign
  }

  /** Copies all of them. Null while one isn't there. */
  fun read(m: GuestMemory): Map<String, GuestPicture>? {
    val textures = textures(m)
    fun sheet(names: List<String>, size: Int, larger: Int): Sheet? {
      val signs = names.map { name ->
        val at = textures[CarbonMap.numberOf(name)] ?: return null
        GuestTexture.read(m, at)?.takeIf { it.width == size && it.height == size } ?: return null
      }
      return Sheet(signs, size, larger)
    }
    return mapOf(
      "signs" to (sheet(MAP, 32, 3) ?: return null), "instruments" to (sheet(DISPLAY, 32, 3) ?: return null),
      "crew" to (sheet(CREW, 64, 2) ?: return null),
      "letters" to (font(m, TEXTS) ?: return null), "digits" to (font(m, TITLES) ?: return null),
    )
  }

  /** Goes round a ring of the game's records, from the one at an address on. */
  private inline fun ring(m: GuestMemory, first: Int, use: (Int) -> Unit) {
    var at = m.pointer(first)
    for (i in 0 until 200) {
      if (at == 0 || at == first) return
      use(at)
      at = m.pointer(at)
    }
  }

  /** What Direct3D has for each of the textures that are loaded, by the numbers of their names. */
  private fun textures(m: GuestMemory): Map<Int, Int> {
    val found = HashMap<Int, Int>()
    ring(m, PACKS) { pack ->
      val table = m.pointer(pack + 0x14)
      if (table == 0 || m.i32(table + 0x7c) != LIST) return@ring
      for (i in 0 until m.i32(pack + 0x18).coerceIn(0, 2000)) {
        val record = m.pointer(table + 0x84 + i * 8 + 4)
        if (record != 0) found[m.i32(table + 0x84 + i * 8)] = m.pointer(record) + DIRECT3D
      }
    }
    return found
  }

  private fun font(m: GuestMemory, font: GuestFont): GuestPicture? {
    val fonts = m.pointer(FONTS)
    if (fonts == 0) return null
    ring(m, fonts + 0x50) { at ->
      if (m.i32(at + 8) == CarbonMap.numberOf(font.name)) {
        val texture = m.pointer(at + 12)
        val table = m.pointer(at + 16)
        return if (texture == 0 || table == 0) null else font.read(m, table, m.pointer(texture) + DIRECT3D)
      }
    }
    return null
  }

  /** Signs beside each other, and after all of them their whole shapes, for something dark behind them. */
  private class Sheet(private val signs: List<GuestTexture>, private val size: Int, private val larger: Int) : GuestPicture {
    override fun image(name: String): RwImage {
      val cell = size * larger
      val across = COLUMNS * cell
      val down = (signs.size * 2 + COLUMNS - 1) / COLUMNS * cell
      val sheet = IntArray(across * down) { 0xffffff }
      fun draw(ink: FloatArray, place: Int) =
        GuestFont.enlarge(ink, 0, size, size, size, larger, 0, 0, sheet, place / COLUMNS * cell * across + place % COLUMNS * cell, across, cell, cell)
      signs.forEachIndexed { i, sign ->
        val pixels = sign.image(name).pixels
        val whole = FloatArray(pixels.size) { (pixels[it] ushr 24) / 255f }
        draw(FloatArray(pixels.size) { whole[it] * (pixels[it] shr 8 and 0xff) / 255f }, i)
        draw(whole, signs.size + i)
      }
      return RwImage(name, across, down, sheet)
    }
  }

  private const val COLUMNS = 8
  private const val PACKS = 0x45fe58
  private const val FONTS = 0x45d278
  private const val LIST = 0x33310002

  /** Behind the first pointer of a texture's record: where what Direct3D has of it begins. */
  private const val DIRECT3D = 0x14

  private val TEXTS = GuestFont("FONT_NFS_BODY", RoadLettering.CHARACTERS, 12, 20, 24, 0, 4)
  private val TITLES = GuestFont("FONT_NFS_TITLE", RoadLettering.CHARACTERS, 12, 30, 34, 4, 4)
}
