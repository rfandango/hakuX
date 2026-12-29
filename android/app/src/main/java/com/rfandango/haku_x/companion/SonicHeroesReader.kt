// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/SonicHeroes.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of
// the Xbox disc.

package com.rfandango.haku_x.companion

import kotlin.math.min
import kotlin.math.roundToInt

/** Sonic Heroes: the score, the time and the rings, the gauge of the Team Blast, and the player's team. */
internal class SonicHeroesReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val team = m.pointer(TEAM)
    val emblems = m.pointer(EMBLEMS)
    val meter = m.pointer(METER)
    if (!hasDisplay(m) || team == 0 || emblems == 0 || meter == 0) return false
    val formation = m.i32(team + FORMATION)
    val number = m.i32(team + TEAM_NUMBER)
    if (m.i32(team) != TEAM_CLASS || formation !in 0..2 || number !in 0..3) return false
    fun set(at: Int, value: Int) { f.values[Field.Points.ordinal + at] = value }

    set(SonicHeroesGauges.TEAM, number)
    set(SonicHeroesGauges.SCORE, (0 until 3).sumOf { m.i32(SCORE + it * 4).toLong() }.coerceIn(0, 99999999).toInt())
    set(SonicHeroesGauges.RINGS, m.i32(RINGS).coerceIn(0, 999))
    // The game counts sixtieths and shows hundredths. At the end of its clock it shows 99.
    val minutes = m.u8(TIME)
    val fields = m.u8(TIME + 1)
    val seconds = m.u8(TIME + 2)
    val hundredths = if (minutes == 99 && seconds == 59 && fields == 59) 99 else min(fields, 59) * 5 / 3
    set(SonicHeroesGauges.TIME, (min(minutes, 99) * 60 + min(seconds, 59)) * 100 + hundredths)
    // 0 while it fills up, 1 when the blast is ready, then 2 and 3 while it goes on, and 4 at the end.
    val blast = m.i32(BLAST)
    set(
      SonicHeroesGauges.BLAST,
      when (blast) {
        1 -> SonicHeroesGauges.READY
        2, 3 -> SonicHeroesGauges.BURNING
        else -> SonicHeroesGauges.CHARGING
      },
    )
    set(
      SonicHeroesGauges.CHARGE,
      when (blast) {
        0 -> share(m.f32(CHARGE) / 100)
        3 -> share(m.f32(REMAINS))
        4 -> 0
        else -> 1000
      },
    )
    set(SonicHeroesGauges.LEADER, formation)
    for ((i, at) in LEVEL_OF.withIndex()) set(SonicHeroesGauges.LEVEL + i, min(m.u8(team + LEVELS + at), 3))
    set(SonicHeroesGauges.BLOCKED, m.i32(emblems + SIGNS) ushr 4 and 7)
    set(SonicHeroesGauges.FLIGHT, if (m.i32(meter + METER_SHOWN) != 0) 1000 - share(m.f32(meter + USED)) else -1)
    return true
  }

  private fun hasDisplay(m: GuestMemory): Boolean {
    val flags = m.pointer(FLAGS)
    val stage = m.pointer(STAGE)
    if (m.i32(MODE) != IN_PLAY || flags == 0 || stage == 0 || m.i32(flags + IN_SCENE) >= 0) return false
    // The bonus stages and those of the emeralds count time down and have a display of their own.
    val number = m.i32(stage + STAGE_NUMBER)
    if (number in 0x28..0x31 || number in 0x50..0x59) return false
    return HAS_DISPLAY.all { m.u8(flags + it) != 0 } && NO_DISPLAY.all { m.u8(flags + it) == 0 }
  }

  internal companion object {
    const val MODE = 0x3dd138
    const val IN_PLAY = 5
    const val STAGE = 0x3dd160 // of the pointer to the stage
    const val STAGE_NUMBER = 4

    /**
     * Of the pointer to the game's flags, a byte each. The display is drawn while none of the last is set, and all of it only
     * with both of the first. Two players share the screen with other places for everything.
     */
    const val FLAGS = 0x59a490
    val HAS_DISPLAY = intArrayOf(0x1a, 0x1b)
    private val NO_DISPLAY = intArrayOf(5, 6, 7, 8, 9, 10, 0x18, 0x1e, 0x22)
    const val IN_SCENE = 0x40 // the number of the scene that runs now, or -1

    const val SCORE = 0x5586b0 // in three parts
    const val TIME = 0x5586e8 // minutes, sixtieths and seconds
    const val RINGS = 0x558728
    const val BLAST = 0x558718
    const val CHARGE = 0x5586fc // up to 100
    const val REMAINS = 0x5586a0

    /** The player's team. Its levels are in the order speed, flight, power, and everything else is in the order speed, power, flight. */
    const val TEAM = 0x5e6108
    const val TEAM_CLASS = 0x3c6020
    const val TEAM_NUMBER = 0x34
    const val FORMATION = 0x148
    const val LEVELS = 0x208
    private val LEVEL_OF = intArrayOf(0, 2, 1)

    const val EMBLEMS = 0x55874c // of the pointer to them, with a bit for each hero that cannot take the lead now
    const val SIGNS = 0x74
    const val METER = 0x558760 // of the pointer to the ring around the flying hero
    const val METER_SHOWN = 0x3c
    const val USED = 0x34 // of the flight

    /** In thousandths. A value that is not a number is nothing. */
    private fun share(share: Float): Int = if (share > 0) (min(share, 1f) * 1000).roundToInt() else 0
  }
}
