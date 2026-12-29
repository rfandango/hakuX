// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/Driver3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), and where is the Xbox version's.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Driv3r. All but the city is out of the game's own display, a list of pictures and texts with a number for what each is. */
internal class DriverReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = m.pointer(DISPLAY)
    if (display == 0 || m.i32(display) != DISPLAY_KIND || m.i32(display + 4) != 1) return false
    val values = m.pointer(display + VALUES)
    val map = m.pointer(display + MAP)
    val mission = m.pointer(MISSION)
    if (values == 0 || map == 0 || m.i32(map) != MAP_KIND || m.i32(values + 4) != display + LIST) return false
    if (mission == 0 || m.i32(mission) != MISSION_KIND) return false
    // It draws none of it in films, in its pause menu and while something is loaded.
    if (m.u8(display + DRAWN) != 1 || m.u16(display + MENU) != 0) return false

    f[Field.Capacity] = 1000
    f[Field.Health] = thousandths(m.f32(values + 0x10))
    f[Field.Heat] = thousandths(m.f32(values + 0x14))
    val damage = thousandths(m.f32(values + 0x18))
    if (f[Field.Health] < 0 || f[Field.Heat] < 0 || damage < 0) return false
    f[Field.Condition] = 1000 - damage

    val widgets = widgets(m, display)
    fun shows(number: Int) = widgets[number]?.let { shows(m, display, it) } == true
    f[Field.Shown] = (if (shows(HEALTH)) DriverGauges.HEALTH else 0) or (if (shows(FELONY)) DriverGauges.FELONY else 0) or
      (if (shows(DAMAGE)) DriverGauges.DAMAGE else 0) or (if (shows(CLOCK)) DriverGauges.CLOCK else 0)

    f[Field.Miles] = if (shows(MILES)) 1 else 0
    if (f[Field.Miles] != 0 || shows(KILOMETRES)) {
      f[Field.Vehicle] = 1
      f[Field.Speed] = m.i32(values + 0x34).coerceIn(0, 999)
    }

    // The kind is -1 with nothing in his hands, and then the rounds are those of the last one.
    val weapon = m.i32(values + 0x38)
    if (weapon in 0 until WEAPONS && group(m, display, WEAPON_GROUP)) {
      f[Field.Held] = weapon + 1
      f[Field.Clip] = m.i32(values + 0x3c).coerceIn(0, 999)
      f[Field.Reserve] = if (m.u8(values + 0x48) == 1) -1 else m.i32(values + 0x40).coerceIn(0, 9999)
    }

    if (f[Field.Shown] and DriverGauges.CLOCK != 0) {
      val minutes = m.i32(values + 0x54)
      val seconds = m.i32(values + 0x58)
      val rest = m.i32(values + 0x5c)
      if (minutes !in 0..99 || seconds !in 0..59 || rest !in 0..99) return false
      f[Field.TimeLeft] = ((minutes * 60 + seconds) * 100 + rest) * if (m.u8(values + 0x50) != 0) -1 else 1
    }

    // What a mission adds: how somebody else is, or how far away. The game shows one or two of them.
    for (meter in METERS) {
      val level = if (shows(meter.widget)) thousandths(m.f32(values + meter.value)) else -1
      val i = f[Field.DriverMeters]
      if (level < 0 || i == DriverGauges.METERS) continue
      f.values[Field.DriverFirst.ordinal + i] = meter.kind shl 16 or level
      if (shows(meter.name)) name(m, m.i32(widgets.getValue(meter.name) + TEXT), f, DriverGauges.NAMES_AT + i * DriverGauges.NAME_SIZE)
      f[Field.DriverMeters]++
    }

    // Around the map a light goes back and forth between red and blue while the police are after him.
    f[Field.Chase] = if (m.u8(map + SIREN) != 0) 1 else 0

    // The number stands for the city by day and by night.
    val scene = (m.i32(mission + CITY) + 1) / 2
    val city = DriverMap.CITIES.getOrNull(scene - 1) ?: return true
    val own = map + OWN
    val x = m.f32(own + 4)
    val z = m.f32(own + 12)
    val turned = m.f32(own + TURNED)
    if (m.i32(own) == 0 || !(abs(x) <= FARTHEST && abs(z) <= FARTHEST && abs(turned) <= 100)) return true
    f[Field.Scene] = scene
    f[Field.East] = ((x - city.x) * 10).roundToInt()
    f[Field.North] = ((city.z - z) * 10).roundToInt()
    f[Field.Facing] = degrees(turned)
    f[Field.Shown] = f[Field.Shown] or DriverGauges.MAP
    marks(m, map, city, f)
    return true
  }

  /** The marks that the game has on its small map now. */
  private fun marks(m: GuestMemory, map: Int, city: DriverMap.City, f: GamePanelFrame) {
    for (i in 0 until m.i32(map + MARK_COUNT).coerceIn(0, DriverGauges.MARKS)) {
      val mark = map + MARKS + i * MARK_SIZE
      val kind = m.i32(mark)
      val x = m.f32(mark + 4)
      val z = m.f32(mark + 12)
      val turned = m.f32(mark + TURNED)
      if (kind !in POLICE..GOAL || !(abs(x) <= FARTHEST && abs(z) <= FARTHEST && abs(turned) <= 100)) continue
      val east = (x - city.x) * 10
      val north = (city.z - z) * 10
      if (max(abs(east), abs(north)) > 32000) continue
      // The police have the way they look with them, and another picture while they are after him.
      val look = if (kind == GOAL) DriverGauges.GOAL else if (kind == WANTED || m.i32(mark + LOOK) and 1 != 0) DriverGauges.CHASING else 1
      val at = Field.Points.ordinal + f[Field.Nearby]++ * 2
      f.values[at] = GamePanelFrame.point(east, north)
      f.values[at + 1] = look shl 16 or degrees(turned)
    }
  }

  /** Where each picture and text that has a number is. */
  private fun widgets(m: GuestMemory, display: Int): Map<Int, Int> {
    val found = HashMap<Int, Int>()
    for (i in 0 until m.i32(display + LIST + COUNT).coerceIn(0, 64)) {
      val widget = display + LIST + FIRST + i * SIZE
      found.putIfAbsent(m.s16(widget + NUMBER), widget)
    }
    return found
  }

  /** Whether one is on the screen now. They come in groups that the game can take away, and each has a sign of its own. */
  private fun shows(m: GuestMemory, display: Int, widget: Int) = m.u8(widget + IS_SHOWN) == 1 && group(m, display, m.u8(widget + GROUP))

  private fun group(m: GuestMemory, display: Int, number: Int) = m.u8(display + LIST + GROUPS + number) != 0

  /** The name below a gauge, with two bytes to a letter, as far as it has plain ones. */
  private fun name(m: GuestMemory, text: Int, f: GamePanelFrame, to: Int) {
    for (i in 0 until if (text == 0) 0 else DriverGauges.NAME_SIZE * 4) {
      val letter = m.u16(text + i * 2)
      if (letter == 0 || letter > 126) break
      val at = Field.Points.ordinal + to + i / 4
      f.values[at] = f.values[at] or (letter shl i % 4 * 8)
    }
  }

  private fun thousandths(part: Float) = if (part >= 0 && part <= 1.001f) (part * 1000).roundToInt().coerceAtMost(1000) else -1

  /** From the north as on a clock. The game counts from the south, and the other way round. */
  private fun degrees(turned: Float) = (180 - turned * 180 / PI.toFloat()).roundToInt().mod(360)

  /** A gauge of a mission: its number, where its value is, which way it is bad, and the number of its name. */
  private class Meter(val widget: Int, val value: Int, val kind: Int, val name: Int)

  companion object {
    const val DISPLAY = 0x2dd1ec
    const val DISPLAY_KIND = 0x275280
    const val MISSION = 0x2dd0c4
    const val MISSION_KIND = 0x26d0c0
    const val CITY = 0x14

    // The display.
    const val VALUES = 0xc
    const val MAP = 0x10
    const val LIST = 0x1d0
    const val DRAWN = 0x1a24
    const val MENU = 0x1a58 // two signs: the pause menu is there, and comes or goes

    // Its list of pictures and texts.
    const val FIRST = 0x20
    const val SIZE = 0x60
    const val TEXT = 0x3c
    const val IS_SHOWN = 0x4c
    const val GROUP = 0x4e
    const val NUMBER = 0x50
    const val COUNT = 0x1824
    const val GROUPS = 0x1828

    // The small map, and a mark of it: what it is, its place, and two more.
    const val MAP_KIND = 0x275314
    const val SIREN = 0x2c0
    const val MARK_COUNT = 0x2d4
    const val MARKS = 0x2d8
    const val OWN = 0x498
    const val MARK_SIZE = 0x1c
    const val TURNED = 0x14
    const val LOOK = 0x18
    const val POLICE = 3
    const val WANTED = 4
    const val GOAL = 5

    // What a picture or a text is by its number.
    const val DAMAGE = 0
    const val HEALTH = 1
    const val FELONY = 2
    const val CLOCK = 12
    const val MILES = 13
    const val KILOMETRES = 24
    private const val NAME = 19

    private val METERS = listOf(
      Meter(18, 0x1c, 1, NAME), Meter(27, 0x20, 1, 29), Meter(30, 0x24, 1, 32), Meter(20, 0x28, 2, NAME), Meter(21, 0x2c, 3, NAME),
      Meter(22, 0x30, 4, NAME),
    )

    private const val WEAPONS = 9
    private const val WEAPON_GROUP = 4
    private const val FARTHEST = 5000f
  }
}
