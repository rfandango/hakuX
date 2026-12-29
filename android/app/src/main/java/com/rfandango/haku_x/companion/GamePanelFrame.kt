// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (platforms/android/.../gamepanel, github.com/ARMSX2/ARMSX2, 2b4df4a), with only the values the Xbox games use.

package com.rfandango.haku_x.companion

import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** What a reading holds: single values, then a list in [Points], such as the markers of a radar. */
internal enum class Field {
    Hour, Minute, Health, Armour, Money, Wanted, Clip, Reserve, East, North, Facing, Turned, Vehicle, Speed, Condition, Nearby,

    // OutRun 2006
    Event, Laps, Room, Lap, Scene, TimeLeft, LapTime, Score, Orbs, Pilot, Rank, Cars, Aim, AimCount, Covered, Foe, Revs, DialEnd,
    Dial, Gear, Turbo, Miles,

    // Beyond Good & Evil
    Capacity, BagRows, Storey, Mapped, Words,

    // Metal Gear Solid 2
    Weak, Breath, BreathCap, Others, Held, Equipped, Magazine, Radar, Height, RoomsShown, Doors, Phase, Alarm,

    // Need for Speed. Shown has the bits of [RaceText], and Board is how many are in its table.
    Shown, Board, BestLap, RedLine, Nitrous, Boost, SlowMotion, Route, Gate, Gates, Heat,
    Chase, ChaseTime, Caught, Hidden, Backup, Police, Wrecked, Damaged, Cost, Bounty, Milestones, Crew, Wingman,

    // Spider-Man 2
    Indoors, Charging,

    // Ultimate Spider-Man
    Face, FoeHealth, FoeCapacity, Partner, PartnerHealth, PartnerCapacity,

    // True Crime: New York City. The crime has two bits for each precinct, and the sides a byte for each.
    Stamina, Progress, TrueCrimeGood, TrueCrimeBad, TrueCrimeSouth, TrueCrimeNorth, TrueCrimeSides, TrueCrimeStance,
    TrueCrimeLeft, TrueCrimeLeftClip, TrueCrimeLeftRoom,

    // Baldur's Gate: Dark Alliance
    Magic, MagicCap, Burden, BurdenCap, Level, Learning, Experience, ExperienceCap, ManaPotions, HealthPotions, Selected, Area, Quests,
    View, Uncovered,

    // The Godfather
    Healing,

    // Driv3r. The gauges of a mission are first and second.
    DriverMeters, DriverFirst, DriverSecond,

    // Midnight Club 3. Of the special move he keeps some, and has a part of the next. The checkpoints passed have a bit each.
    MidnightClubSpecial, MidnightClubKept, MidnightClubNext, MidnightClubUsed, MidnightClubPassed, MidnightClubPassedLater,
    MidnightClubTarget, LastLap,

    // Marvel: Ultimate Alliance
    Goals,

    // Mortal Kombat: Shaolin Monks
    Members, Secrets, SecretsCap,

    // Black
    Weapons, FirstAid, Grenades, PrimaryDone, SecondaryDone, SecondaryAll, SecondaryWanted,

    // Call of Duty 3. The goals have two bits each in PrimaryDone, Radar is 2 with a map in place of the compass, and Pose is 0 on a seat.
    Special, Kit, Pose,

    // Battlefield 2: Modern Combat
    Played, Factor, Effort, Seats,

    // Scarface: The World Is Yours
    Bank, Drugs, Balls, CopHeat, GangHeat, Raging, Seen, Circles,

    Points,
}

/** One reading of the running game. */
internal class GamePanelFrame {
    val values = IntArray(Field.Points.ordinal + POINT_COUNT)

    operator fun get(field: Field): Int = values[field.ordinal]
    operator fun set(field: Field, value: Int) {
        values[field.ordinal] = value
    }

    /** The line of the road that [Field.Scene] is the sign of, across and down in parts of its map: -1 is between two ways. Never changed. */
    var road: FloatArray? = null

    /** The texts that [Field.Words] is the sign of. */
    var lines: List<String> = emptyList()

    /** The map that [Field.Mapped] is the sign of. */
    var floor: FloorMap.Shape? = null

    /** The marks on the map that are always there, with as many numbers for each as the game's page takes: its place and what it looks like. Never changed. */
    var places: IntArray? = null

    /** The walls of the area that [Field.Scene] is the sign of, and the game's pictures once it has them. Neither is ever changed. */
    var walls: FloatArray? = null
    var sheets: SonsOfLibertyPictures.Sheets? = null

    /** The offset of one of the positions. */
    fun pointX(index: Int): Int = values[Field.Points.ordinal + index] shr 16
    fun pointY(index: Int): Int = values[Field.Points.ordinal + index].toShort().toInt()

    /** A text among the values: four letters in each, the first in the lowest byte. */
    fun text(at: Int, size: Int): String = buildString {
        for (i in 0 until size * 4) {
            val letter = values[Field.Points.ordinal + at + i / 4] ushr i % 4 * 8 and 0xff
            if (letter == 0) break
            append(letter.toChar())
        }
    }

    companion object {
        const val POINT_COUNT = 128

        /** Two numbers in one of the list, as far as they fit. */
        fun point(x: Float, y: Float): Int {
            fun part(n: Float) = n.roundToInt().coerceIn(-32768, 32767)
            return part(x) shl 16 or (part(y) and 0xffff)
        }
    }
}

/** What a marker without an icon looks like: in the order [Marker] has them. */
internal enum class MarkerForm { Square, Above, Below }

/** One of the [Field.Nearby] markers of a city's radar, which its reader keeps in place of the positions. */
internal class Marker(v: GamePanelFrame, index: Int) {
    private val look = v.values[Field.Points.ordinal + index * SIZE + 1]

    /** Its place on the map, in decimetres. */
    val east = v.pointX(index * SIZE)
    val north = v.pointY(index * SIZE)
    val color = look ushr 8 or (255 shl 24)

    /** Whether it shows only while it is on the map. The others wait on the rim, in their direction. */
    val near = look and NEAR != 0

    val hasIcon = look and PLAIN == 0

    /** The number of the game's icon. */
    val icon get() = look and 0x3f

    /** The size, in the game's own unit, and the form of a marker without an icon. */
    val size get() = look shr 2 and 15
    val form get() = MarkerForm.entries[look and 3]

    companion object {
        const val SIZE = 2
        const val NEAR = 0x80
        const val PLAIN = 0x40
    }
}

/** A finger that went down at a place in a view. It is a tap or a hold until it moves more than the [slop]. */
internal class Touch(private val downX: Float, private val downY: Float, private val slop: Int) {
    private var still = true

    /** Takes note of where the finger is now. Returns whether it has stayed in place so far. */
    fun at(x: Float, y: Float): Boolean {
        if (hypot(x - downX, y - downY) > slop) still = false
        return still
    }
}

/**
 * Fits the drawing, laid out for [WIDTH] by [HEIGHT], into a view: one scale for both directions, centred. The rest of
 * the view belongs to the background, so the visible area is given in the drawing's own units too.
 */
internal class GamePanelFit(viewWidth: Int, viewHeight: Int) {
    val scale: Float = min(viewWidth / WIDTH, viewHeight / HEIGHT)
    val offsetX: Float = (viewWidth - WIDTH * scale) / 2
    val offsetY: Float = (viewHeight - HEIGHT * scale) / 2

    val left: Float get() = x(0f)
    val top: Float get() = y(0f)
    val right: Float get() = WIDTH - left
    val bottom: Float get() = HEIGHT - top

    /** A position in the view, in the drawing's units. */
    fun x(viewX: Float): Float = if (scale > 0) (viewX - offsetX) / scale else 0f
    fun y(viewY: Float): Float = if (scale > 0) (viewY - offsetY) / scale else 0f

    companion object {
        const val WIDTH = 1280f
        const val HEIGHT = 800f
    }
}
