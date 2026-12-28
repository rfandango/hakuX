// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (platforms/android/.../gamepanel, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

import java.util.Locale

/** The numbers of a race as the panel writes them, apart from Android so that they can be tested. */
internal object RaceText {
    const val RANK = 1
    const val LAP = 2
    const val CLOCK = 4
    const val LAST = 8
    const val BEST = 16
    const val POINTS = 32
    const val SPEEDS = 64
    const val NO_TIME = -1

    /** Whether this event has [what] on the game's own display. */
    fun shows(v: GamePanelFrame, what: Int): Boolean = v[Field.Shown] and what != 0

    /** A time in milliseconds, written as the game does. */
    fun time(ms: Int): String =
        if (ms < 0) "-'--.---" else String.format(Locale.ROOT, "%d'%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000)

    fun gear(gear: Int): String = if (gear == 0) "R" else gear.toString()
}
