// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/CrashTwinsanity.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of
// the European disc for the Xbox.

package com.rfandango.haku_x.companion

/** Crash Twinsanity. How far the player is, which the game packs into a few words. */
internal class CrashTwinsanityReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val root = m.pointer(ROOT)
    val progress = if (root != 0) m.pointer(root + PROGRESS) else 0
    if (progress == 0 || m.i32(root + STATE) shr STATE_BIT and 0x3f != PLAYING) return false
    val counts = m.i32(progress)
    val story = m.i32(progress + 4)
    val stage = story shr 16 and 0x1f
    val step = story shr 21 and 0x1f
    if (stage >= STAGES || step >= STEPS) return false
    val title = title(m, stage)
    if (title < 0) return false
    fun put(at: Int, value: Int) { f.values[Field.Points.ordinal + at] = value }
    // Only the usual one of the game's displays has these two counters.
    val usual = story and 0xf == 0
    put(CrashTwinsanityGauges.WUMPA, if (usual) counts and 0x7f else -1)
    put(CrashTwinsanityGauges.LIVES, if (usual) ((counts shr 7 and 0x7f) - 1).coerceAtLeast(0) else -1)
    put(CrashTwinsanityGauges.HEAD, (story shr 8 and 0xf).coerceAtMost(CrashTwinsanityGauges.HEADS))
    put(CrashTwinsanityGauges.TITLE, title)
    val here = m.i32(STAGE_PLACES + stage * 4)
    var gems = 0
    var crystals = 0
    for (place in 0 until PLACE_COUNT) {
      val has = m.i32(progress + PLACES + place * 4)
      gems += Integer.bitCount(has and ALL_GEMS)
      crystals += has shr 8 and 1
      if (place == here) put(CrashTwinsanityGauges.GEMS, has and ALL_GEMS)
    }
    put(CrashTwinsanityGauges.CRYSTALS, crystals)
    // Every third gem is one percent more.
    put(CrashTwinsanityGauges.PERCENT, gems / 3 + m.u8(STORY + step))
    // The titles are pictures with words, in the language the game is in.
    f[Field.Scene] = (m.i32(LANGUAGE).takeIf { it in CrashTwinsanityPictures.LANGUAGES.indices } ?: 0) + 1
    return true
  }

  /** The number of a stage's title, from its name: "Hub" or "Level", and then its number in two digits, from 01 on. */
  private fun title(m: GuestMemory, stage: Int): Int {
    val name = m.text(m.pointer(STAGE_TITLES + stage * 4), 12)
    return CrashTwinsanityPictures.TITLES.indexOf(name)
  }

  internal companion object {
    const val ROOT = 0x3cfe54 // the object that runs the game
    const val STATE = 0xc
    const val STATE_BIT = 12
    const val PLAYING = 11
    const val PROGRESS = 0x9a0

    // Of the progress: four bytes for each place, with a bit for each gem in the first and one for the crystal in the second.
    const val PLACES = 0x34
    const val PLACE_COUNT = 16
    const val ALL_GEMS = 0x3f

    // The game's own tables: the place whose gems a stage has, what each step of the story adds to the percentage, and the names.
    const val STAGE_PLACES = 0x39e020
    const val STORY = 0x39e084
    const val STAGE_TITLES = 0x39e0a8
    const val STAGES = 21
    const val STEPS = 25
    const val LANGUAGE = 0x3e6c08
  }
}
