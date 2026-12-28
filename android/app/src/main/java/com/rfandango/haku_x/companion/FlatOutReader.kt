// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/FlatOut2.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// Xbox disc.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt

/** FlatOut 2: a race or a derby with its drivers and their places on the map, or a stunt with its rounds, and the dial. */
internal class FlatOutReader : GameReader {
  /** The drivers of a race are in one list, and how they do in another one, with the first of them in front. */
  private class Race(val kind: Int, val game: Int, val race: Int, val player: Int, val display: Int, val drivers: List<Int>, val entries: List<Int>)

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val r = race(m) ?: return false
    if (!dial(m, r, f)) return false
    f[Field.Event] = r.kind
    f[Field.LapTime] = m.i32(r.race + TIME).coerceIn(0, 36000000)
    if (r.kind == STUNT) {
      if (!stunt(m, r, f)) return false
      pictures(m, 0)
      return true
    }
    if (!drivers(m, r, f)) return false
    f[Field.Laps] = if (r.kind == RACE) m.i32(r.race + LAPS).coerceIn(1, 99) else 0
    f[Field.Lap] = min(f[Field.Lap], f[Field.Laps])
    if (r.kind == DERBY) {
      // Whoever hits nobody for this long is out of the derby.
      val since = m.i32(r.race + TIME).toLong() - m.i32(r.entries[f[Field.Rank] - 1] + LAST_HIT)
      f[Field.TimeLeft] = (m.i32(SECONDS) * 1000L - since).coerceIn(0, 99900).toInt()
    }
    val picture = map(m, r, f)
    pictures(m, picture)
    return true
  }

  private fun list(m: GuestMemory, first: Int, end: Int): List<Int> =
    if (first == 0) emptyList() else (0 until ((end - first) / 4).coerceIn(0, FlatOutGauges.DRIVERS)).map { m.pointer(first + it * 4) }

  /** The conditions under which the game draws its display, for one player who has all of the screen. */
  private fun race(m: GuestMemory): Race? {
    val game = m.pointer(GAME)
    val race = m.pointer(RACES)
    val kind = m.i32(game + KIND)
    if (game == 0 || race == 0 || kind != RACE && kind != STUNT && kind != DERBY || m.i32(race + OVER) != 0) return null
    val drivers = list(m, m.pointer(game + DRIVERS), m.i32(game + DRIVERS + 4))
    val entries = list(m, m.pointer(race + ENTRIES), m.i32(race + ENTRIES + 4))
    if (drivers.any { it == 0 || m.pointer(it + CAR) == 0 }) return null
    val player = drivers.filter { m.i32(it + DRIVEN_BY) == PLAYER }.singleOrNull() ?: return null
    val display = m.pointer(player + DISPLAY)
    if (display == 0 || m.i32(player + SHOWS_DISPLAY) == 0 || m.i32(player + CLOCK) == LOADING) return null
    // In a stunt the player is alone on the course, but there is a list of what all of them have reached.
    if (kind != STUNT && entries.size != drivers.size) return null
    return Race(kind, game, race, player, display, drivers, entries)
  }

  /** The dial, as the display has it: it stands still from the moment the driver flies out of his car. */
  private fun dial(m: GuestMemory, r: Race, f: GamePanelFrame): Boolean {
    val car = m.pointer(r.player + CAR)
    val speed = m.i32(r.display + SPEED)
    val gear = m.i32(r.display + GEAR) - 1
    val revs = m.f32(r.display + REVS)
    val nitro = m.f32(car + NITRO)
    val all = m.f32(car + ALL_NITRO)
    if (speed !in 0..999 || gear !in -1..8 || !(revs >= 0 && revs <= 1) || !(nitro >= 0 && all > 0)) return false
    f[Field.Miles] = if (m.i32(MILES) == 1) 1 else 0
    f[Field.Speed] = speed
    f[Field.Gear] = if (gear == 0) Road.NEUTRAL else gear.coerceAtLeast(0)
    f[Field.Revs] = (revs * 10000).roundToInt()
    f[Field.Nitrous] = (min(nitro / all, 1f) * 1000).roundToInt()
    return true
  }

  /** Where everybody is on the game's map, which it draws of a square of the world. Returns its picture, or 0 without one. */
  private fun map(m: GuestMemory, r: Race, f: GamePanelFrame): Int {
    val track = m.pointer(TRACK)
    val map = if (track == 0) 0 else m.pointer(track + MAP)
    val picture = if (map == 0 || m.i32(map) != 1) 0 else m.pointer(map + MAP_PICTURE)
    if (picture == 0) return 0
    val west = m.f32(map + WEST)
    val top = m.f32(map + TOP)
    val wide = m.f32(map + EAST) - west
    val high = m.f32(map + BOTTOM) - top
    fun sane(from: Float, size: Float) = abs(from) < 100000 && abs(size) > 10 && abs(size) < 100000
    if (!sane(west, wide) || !sane(top, high)) return 0
    // The name of the picture's file stands for the course.
    f[Field.Scene] = m.text(m.i32(picture + FILE_NAME), 80).hashCode() and 0x7fffffff or 1
    val car = m.pointer(r.player + CAR)
    val degrees = atan2(m.f32(car + AHEAD) / wide, -m.f32(car + AHEAD + 8) / high) * 57.29578f
    if (degrees.isFinite()) f[Field.Facing] = (degrees.roundToInt() + 360) % 360
    fun part(at: Float) = if (at > 0) (min(at, 1f) * 65535).roundToInt() else 0
    for ((i, entry) in r.entries.withIndex()) {
      val its = m.pointer(r.drivers[m.i32(entry + WHO)] + CAR)
      f.values[Field.Points.ordinal + i * FlatOutDriver.SIZE + 4] =
        part((m.f32(its + STANDS) - west) / wide) shl 16 or part((m.f32(its + STANDS + 8) - top) / high)
    }
    return picture
  }

  /** The game has two bytes for each letter. */
  private fun name(m: GuestMemory, at: Int, f: GamePanelFrame, row: Int) {
    for (i in 0 until 16) {
      val letter = m.u16(at + i * 2)
      if (letter !in 0x20..0x7e) break
      f.values[row + i / 4] = f.values[row + i / 4] or (letter shl i % 4 * 8)
    }
  }

  private fun drivers(m: GuestMemory, r: Race, f: GamePanelFrame): Boolean {
    f[Field.Cars] = r.entries.size
    val aimedAt = m.pointer(r.display + AIMED_AT)
    for ((i, entry) in r.entries.withIndex()) {
      val who = if (entry == 0) -1 else m.i32(entry + WHO)
      val damage = m.f32(entry + DAMAGE) // a wreck has 1 or more
      if (who !in r.drivers.indices || !(damage >= 0 && damage < 100)) return false
      val driver = r.drivers[who]
      val own = driver == r.player
      val row = Field.Points.ordinal + i * FlatOutDriver.SIZE
      // A short name is in the driver itself, and a longer one elsewhere.
      name(m, if (m.i32(driver + NAME_ROOM) > 7) m.pointer(driver + NAME) else driver + NAME, f, row)
      f.values[row + 5] = (m.i32(driver + COLOUR) shl 8) or (100 - (min(damage, 1f) * 100).toInt())
      val face = if (own) 0 else m.i32(driver + FACE)
      f.values[row + 6] = (if (own) 1 else 0) or (if (m.u8(entry + OUT) != 0) 2 else 0) or (if (m.u8(entry + FINISHED) != 0) 4 else 0) or
        (if (driver == aimedAt || own && r.kind == DERBY) 8 else 0) or (who shl 8) or ((FACES.getOrNull(face) ?: 0) shl 12)
      if (own) {
        f[Field.Rank] = i + 1
        f[Field.Lap] = m.i32(entry + LAP).coerceIn(0, 98) + 1
      }
    }
    return f[Field.Rank] != 0
  }

  private fun stunt(m: GuestMemory, r: Race, f: GamePanelFrame): Boolean {
    val stunt = m.i32(r.game + STUNT_NUMBER)
    val round = m.i32(r.race + ROUND)
    val rounds = m.i32(r.race + ROUNDS)
    val angle = m.f32(r.player + ANGLE)
    if (stunt !in 1..14 || round < 1 || rounds !in round..10 || !(angle >= 0 && angle <= 1.01f)) return false
    // What one of them has reached in a round, or -1 for a round that is not there.
    fun reached(entry: Int, number: Int): Int {
      if (number < 1) return -1
      val attempt = entry + ATTEMPTS + (number - 1) * ATTEMPT_SIZE
      if (stunt == HIGH_JUMP || stunt == FAR_JUMP) {
        val howFar = m.f32(attempt)
        // The game cuts off what it writes during the round, and rounds in its list.
        return if (howFar > 0 && howFar < 100000) (howFar * 100 + if (number < round) .5f else 0f).toInt() else 0
      }
      val points = m.i32(attempt + 4)
      return (if (stunt == TIMED) points / 10 else points).coerceIn(0, 9999999)
    }
    f[Field.Aim] = stunt
    f[Field.Lap] = round
    f[Field.Laps] = rounds
    f[Field.Dial] = (angle * 1.4f * 57.29578f).toInt()
    f[Field.Cars] = r.entries.size
    var found = false
    for ((i, entry) in r.entries.withIndex()) {
      val who = if (entry == 0) -1 else m.i32(entry + WHO)
      if (who !in 0 until FlatOutGauges.DRIVERS) return false
      val row = Field.Points.ordinal + i * FlatOutDriver.SIZE
      name(m, r.game + NAMES + who * NAMES_SIZE, f, row)
      // The game shows them after each round.
      f.values[row + 4] = reached(entry, round - 2)
      f.values[row + 5] = reached(entry, round - 1)
      val own = who + 1 == m.i32(r.player + NUMBER)
      f.values[row + 6] = (if (own) 1 else 0) or (who shl 8)
      if (own) {
        found = true
        f[Field.Score] = reached(entry, round)
      }
    }
    return found
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  private var fixed: Map<String, GuestPicture>? = null
  private var course = 0
  private var courseName = ""
  private var wait = 0

  /** Sees to it that [textures] has the letters and faces, which stay, and the map with this picture of the game, or none. */
  private fun pictures(m: GuestMemory, picture: Int) {
    if (fixed == null) {
      if (wait-- > 0) return
      wait = PAUSE
      fixed = FlatOutPictures.read(m) ?: return
    }
    val name = if (picture == 0) "" else m.text(m.i32(picture + FILE_NAME), 80)
    if (textures != null && picture == course && name == courseName) return
    val map = if (picture == 0) null else GuestTexture.read(m, m.pointer(picture + FlatOutPictures.DIRECT3D))
    textures = fixed.orEmpty() + if (map == null) emptyMap() else FlatOutPictures.course(map)
    course = picture
    courseName = name
  }

  internal companion object {
    const val GAME = 0x336598 // of the pointers to these
    const val RACES = 0x35cae4
    const val TRACK = 0x41ee9c
    const val MILES = 0x35b2b8 // one of the player's options
    const val SECONDS = 0x35cb04 // that a derby leaves everybody for the next hit

    // In the game. The names have room for 34 letters each.
    const val KIND = 0x4ac
    const val STUNT_NUMBER = 0x4b0
    const val NAMES = 0x5f4
    const val NAMES_SIZE = 0x44
    const val DRIVERS = 0x9bc

    // In the race.
    const val LAPS = 4
    const val ENTRIES = 8
    const val OVER = 0x1c
    const val TIME = 0x24
    const val ROUND = 0x28
    const val ROUNDS = 0x30

    // In one of its entries: a place in the list of the drivers, how they do, and of a stunt what was reached in each round and the points.
    const val WHO = 4
    const val DAMAGE = 0x30
    const val FINISHED = 0x38
    const val OUT = 0x39
    const val LAST_HIT = 0x40
    const val LAP = 0x44
    const val ATTEMPTS = 0x38
    const val ATTEMPT_SIZE = 0x114

    // In a driver.
    const val COLOUR = 0x2d0
    const val DISPLAY = 0x2d8
    const val SHOWS_DISPLAY = 0x2dc
    const val CAR = 0x3e0
    const val NUMBER = 0x40c
    const val DRIVEN_BY = 0x410
    const val CLOCK = 0x454
    const val NAME = 0x46c
    const val NAME_ROOM = 0x480
    const val ANGLE = 0x5b4
    const val FACE = 0xa18
    private const val PLAYER = 1
    private const val LOADING = -999999 // on his clock, until the display is drawn for the first time

    // In a car. The nitro is in seconds.
    const val AHEAD = 0x1d0
    const val STANDS = 0x1e0
    const val NITRO = 0x5cc
    const val ALL_NITRO = 0x5d0

    // In the display.
    const val AIMED_AT = 0x178
    const val SPEED = 0x744
    const val REVS = 0x748
    const val GEAR = 0x74c

    // The map, in the track. It is not there in some of the arenas.
    const val MAP = 0x4e08
    const val MAP_PICTURE = 0x10
    const val WEST = 0x1f0
    const val TOP = 0x1f8
    const val EAST = 0x1fc
    const val BOTTOM = 0x204
    const val FILE_NAME = 0x20 // of a picture

    const val RACE = 0
    const val STUNT = 2
    const val DERBY = 3
    private const val HIGH_JUMP = 3
    private const val FAR_JUMP = 9
    private const val TIMED = 10

    /** Which of the faces in the game's picture each driver has, counted from 1. */
    private val FACES = intArrayOf(0, 1, 4, 3, 2, 5, 6, 7)
    private const val PAUSE = 30
  }
}
