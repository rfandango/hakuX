// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// The way of reading is ARMSX2's (pcsx2/GamePanels/SonsOfLiberty.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The structures are the
// same on the Xbox but for the radar's and those of the pictures; the addresses are Substance's (European disc).

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The states of alarm in Metal Gear Solid 2, by the game's numbers. */
internal enum class AlertPhase { None, Alert, Evasion, Caution, Jammed }

/**
 * Metal Gear Solid 2: Substance. What runs is in lists of tasks, by when in a frame it runs, and each has the name of its
 * source file. The radar decides in every frame what it shows, by the state of the game, the player's options and what he wears.
 */
internal class SonsOfLibertyReader : GameReader {
  private fun GuestMemory.text(at: Int, most: Int): String {
    val text = StringBuilder()
    for (i in 0 until most) {
      val c = u8(at + i)
      if (c == 0) break
      if (c < 0x20 || c > 0x7e) return ""
      text.append(c.toChar())
    }
    return text.toString()
  }

  private fun GuestMemory.isTask(task: Int, name: String) = task != 0 && pointer(task + 0x28).let { it != 0 && text(it, 32) == name }

  /** The task of this name among those that show something, or 0 without one. */
  private fun task(m: GuestMemory, name: String): Int {
    var task = m.pointer(TASKS + DISPLAY * 100)
    for (i in 0 until 256) {
      if (task == 0 || m.isTask(task, name)) return task
      task = m.pointer(task)
    }
    return 0
  }

  // ---- What he uses ----

  /** The game has another picture for a weapon with a suppressor, and for the edge of the blade that he uses. */
  private fun picture(weapon: Int, bits: Int) = when (weapon) {
    2 -> if (bits and 0x80 != 0) 24 else weapon // USP
    3 -> if (bits and 0x10 != 0) 22 else weapon // SOCOM
    13 -> if (bits and 8 != 0) 26 else 25 // HF.BLADE
    15 -> if (bits and 0x20 != 0) 23 else weapon // AKS-74U
    else -> weapon
  }

  private fun gear(m: GuestMemory, game: Int, f: GamePanelFrame, names: MutableList<String>): Boolean {
    val weapon = m.u16(game + WEAPON)
    val item = m.u16(game + ITEM)
    if (weapon >= WEAPON_COUNT || item >= ITEM_COUNT) return false
    // How many he has and can carry: of each weapon, then of each item.
    fun count(which: Int, number: Int) = m.pointer(COUNTS + which * 4).let { if (it != 0) m.u16(it + number * 2) else 0 }
    val bits = m.u16(game + STATE_BITS)
    f[Field.Held] = picture(weapon, bits)
    f[Field.Equipped] = if (item == UNIFORM && bits and 0x40 != 0) FIRST_ITEM + ITEM_COUNT else if (item != 0) FIRST_ITEM + item else 0
    val points = Field.Points.ordinal
    val weaponBits = m.i32(GEAR + WEAPON_BITS + weapon * 4)
    names += if (weapon != 0) m.text(m.pointer(GEAR + weapon * 4), NAME) else ""
    if (weapon != 0) f.values[points] = count(0, weapon) shl 16 or if (weaponBits and 0x8000 != 0) 0 else count(1, weapon)
    if (weaponBits and 8 != 0) {
      f[Field.Magazine] = m.i32(MAGAZINE).coerceIn(0, 999)
      f[Field.Clip] = m.i32(MAGAZINE + 4).coerceIn(0, f[Field.Magazine])
    }
    names += if (item != 0) m.text(m.pointer(GEAR + ITEM_NAMES + item * 4), NAME) else ""
    if (item != 0) {
      // The game writes the level of the card, and how many dog tags there are.
      val most = count(3, item)
      val counts = item != CARD && item != DOG_TAGS && most != 1 && m.i32(GEAR + ITEM_BITS + item * 4) and 8 == 0
      f.values[points + 1] = count(2, item) shl 16 or if (counts) most else 0
    }
    return true
  }

  // ---- The gauges ----

  /** A gauge's value, as a part of what it shows when full, or -1 when it does not hold together. */
  private fun level(m: GuestMemory, numbers: Int): Int {
    val value = m.s16(numbers)
    val most = m.s16(numbers + 2)
    val least = m.s16(numbers + 4)
    return if (most <= least) -1 else ((value - least) * 1000 / (most - least)).coerceIn(0, 1000)
  }

  /**
   * The list of what the game has as bars at the upper left. The player's life comes first, with his breath below it while that
   * counts. The others are his grip, and the life of someone he fights or has to look after.
   */
  private fun gauges(m: GuestMemory, life: Int, f: GamePanelFrame, names: MutableList<String>) {
    val bits = m.u16(life + 0x26)
    f[Field.Weak] = bits shr 4 and 1
    if (bits and 0x20 != 0) {
      val breath = level(m, life + 0x28)
      if (breath >= 0) {
        f[Field.Breath] = breath
        f[Field.BreathCap] = 1000
      }
    }
    var gauge = m.pointer(GAUGES)
    for (i in 0 until 16) {
      if (gauge == 0 || f[Field.Others] == MOST_OTHERS) return
      val level = if (gauge == life || m.u16(gauge + 0x26) and 1 != 0) -1 else level(m, gauge + 0x18)
      if (level >= 0) {
        val at = Field.Points.ordinal + OTHERS_AT + f[Field.Others]++ * OTHER_SIZE
        names += m.text(gauge, NAME)
        f.values[at] = level
        // Red, green and blue are four bytes apart.
        for (end in 0..1) f.values[at + 1 + end] = m.u8(gauge + 0x49 + end) shl 16 or (m.u8(gauge + 0x4d + end) shl 8) or m.u8(gauge + 0x51 + end)
      }
      gauge = m.pointer(gauge + 0x3c)
    }
  }

  // ---- The radar: a rectangle of the world with the player in the middle ----

  private class View(val x: Float, val y: Float, val z: Float, val sine: Float, val cosine: Float) {
    /** Where a place is on the radar, from its middle to the right and down, in the world's unit. */
    fun across(toX: Float, toZ: Float) = (toX - x) * cosine + (toZ - z) * sine
    fun down(toX: Float, toZ: Float) = (toZ - z) * cosine - (toX - x) * sine
  }

  /** The marks are the game's own list, which it keeps whether the radar shows or not. */
  private fun marks(m: GuestMemory, radar: Int, view: View, mode: Int, f: GamePanelFrame) {
    val turned = m.s16(radar + TURNED)
    var mark = m.pointer(MARKS)
    for (i in 0 until 256) {
      if (mark == 0 || f[Field.Nearby] == MOST_BLIPS) return
      mark(m, mark, turned, view, mode, f)
      mark = m.pointer(mark)
    }
  }

  private fun mark(m: GuestMemory, mark: Int, turned: Int, view: View, mode: Int, f: GamePanelFrame) {
    val bits = m.u16(mark + 4)
    val kind = m.u16(mark + 10)
    val place = m.pointer(mark + 0x20)
    if (place == 0) return
    val x = view.across(m.f32(place), m.f32(place + 8))
    val z = view.down(m.f32(place), m.f32(place + 8))
    if (!(abs(x) < 1e6f && abs(z) < 1e6f)) return
    val at = Field.Points.ordinal + BLIPS_AT + f[Field.Nearby] * BLIP_SIZE
    if (abs(x) >= ACROSS || abs(z) >= ALONG) {
      // Where he has to go has an arrow at the radar's edge while it is further away.
      if (bits and 0x10 != 0 && mode and 0x10000 != 0) {
        // In the game's pixels, of which the radar's half has 60 by 52.
        val px = x / ACROSS * 60
        val pz = z / ALONG * 52
        val length = hypot(px, pz)
        f.values[at] = pack(px / length * ACROSS, pz / length * ALONG, AWAY)
        f[Field.Nearby]++
      }
      return
    }
    val sensed = bits and 0x100 != 0
    val always = bits and 0x200 != 0
    if (bits and 1 == 0 || kind > 3) return
    val shown = mode and (if (sensed) THINGS else PEOPLE) != 0
    if (kind != 0 && !shown && (sensed || !always)) return
    // How far above or below him it is, and how much of that makes its colours darker and its cone go away.
    val level = (m.f32(place + 4) - view.y) * m.f32(mark + 0x1c) + m.f32(mark + 0x18)
    val elsewhere = !(abs(level * m.f32(mark + 0x10)) < 1)
    val open = m.u16(mark + 8)
    val angle = if (open shr 8 == 0 && open shr 2 != 0) 1 else open shr 8
    val cone = bits and 2 != 0 && angle in 1..16 && abs(level) <= 1 && shown
    val length = if (bits and 8 != 0) m.f32(mark + 0x14) else 6000f
    f.values[at] = pack(
      x, z,
      kind or (if (sensed) FOUND else if (always) ALWAYS else 0) or (if (elsewhere) ELSEWHERE else 0) or
        (if (bits and 4 != 0) NOISE else 0) or if (cone) SEES else 0,
    )
    f.values[at + 1] = (m.u16(mark + 6) + turned and 0xfff) or (angle and 63 shl 12) or
      ((if (length > 0 && length < 50000) (length / STEP).toInt() else 0) shl 18)
    f[Field.Nearby]++
  }

  /** The parts that the area's map is made of. */
  private class Parts(val at: Int, val count: Int)

  private fun parts(m: GuestMemory): Parts {
    val map = m.pointer(MAPS)
    val header = if (map != 0) m.pointer(map) else 0
    val parts = if (header != 0) m.pointer(map + 4) else 0
    return if (parts != 0) Parts(parts, min(m.u16(header + 2), MOST_PARTS)) else Parts(0, 0)
  }

  /** The parts of the map that show from where the player is, with a bit for each, the first one lowest. */
  private fun shown(m: GuestMemory): Int {
    val inside = m.i32(MAPS + 4)
    var shown = 0
    for (i in 0 until MOST_PARTS) if (inside and (0x40000000 ushr i) != 0) shown = shown or inside or m.i32(MAPS + 0x10 + i * 4)
    var parts = 0
    for (i in 0 until MOST_PARTS) if (shown and (0x40000000 ushr i) != 0) parts = parts or (1 shl i)
    return parts
  }

  /** Doors and other walls that move or go away are not part of the map's own data. */
  private fun doors(m: GuestMemory, map: Parts, view: View, f: GamePanelFrame) {
    val first = Field.Points.ordinal + BLIPS_AT + f[Field.Nearby] * BLIP_SIZE
    val room = (f.values.size - first) / BLIP_SIZE
    for (part in 0 until map.count) {
      val list = if (f[Field.RoomsShown] ushr part and 1 != 0) m.pointer(map.at + part * PART_SIZE + 0x58) else 0
      var wall = if (list != 0 && m.i32(list + 12) != 0) m.pointer(list) else 0
      for (i in 0 until 512) {
        if (wall == 0 || f[Field.Doors] == room) break
        door(m, wall, view, f, first + f[Field.Doors] * BLIP_SIZE)
        wall = m.pointer(wall + 4)
      }
    }
  }

  private fun door(m: GuestMemory, wall: Int, view: View, f: GamePanelFrame, to: Int) {
    val bits = m.i32(wall)
    if (bits and 0x808 != 0) return
    val e = FloatArray(8) { m.i32(wall + 0x20 + it * 4).toFloat() }
    val line = clipped(view.across(e[0], e[2]), view.down(e[0], e[2]), view.across(e[4], e[6]), view.down(e[4], e[6]), ACROSS, ALONG) ?: return
    val elsewhere = otherFloor(e[1], e[1] + e[3], view.y) && otherFloor(e[5], e[5] + e[7], view.y)
    f.values[to] = pack(line[0], line[1], (if (bits and 0x2000000 != 0) LOCKED else 0) or if (elsewhere) DOOR_ELSEWHERE else 0)
    f.values[to + 1] = pack(line[2], line[3], 0)
    f[Field.Doors]++
  }

  private fun radar(m: GuestMemory, game: Int, map: Parts, f: GamePanelFrame) {
    f[Field.Phase] = m.u16(game + PHASE).takeIf { it in AlertPhase.entries.indices } ?: 0
    val radar = task(m, "radar.c")
    if (radar == 0) return
    val mode = m.i32(radar + MODE)
    val phase = m.i32(radar + RADAR_PHASE)
    if (phase !in AlertPhase.entries.indices || (if (phase != 0) mode == 0 else mode and (WALLS or SOME_MARKS) == 0)) return
    f[Field.Phase] = phase
    // The bar below the word for the phase.
    val bar = m.pointer(radar + BAR)
    val width = if (bar != 0) m.f32(bar + 0x84) / 120 else 0f
    if (width in 0f..1f) f[Field.Alarm] = (width * 1000).roundToInt()
    val x = m.f32(CENTRE)
    val y = m.f32(CENTRE + 4)
    val z = m.f32(CENTRE + 8)
    if (!(abs(x) < 1e6f && abs(y) < 1e6f && abs(z) < 1e6f)) return
    val turned = m.s16(radar + TURNED) and 0xfff
    val angle = (turned * PI / 2048).toFloat()
    f[Field.Radar] = RADAR_ON or (if (mode and WALLS != 0) RADAR_WALLS else 0) or if (mode and SOME_MARKS != 0) RADAR_MARKS else 0
    f[Field.East] = x.roundToInt()
    f[Field.North] = -z.roundToInt()
    f[Field.Height] = y.roundToInt()
    f[Field.Facing] = turned
    val view = View(x, y, z, sin(angle), cos(angle))
    if (mode and SOME_MARKS != 0) marks(m, radar, view, mode, f)
    if (mode and WALLS != 0) {
      f[Field.RoomsShown] = shown(m)
      doors(m, map, view, f)
    }
  }

  // ---- The walls ----

  /**
   * All walls of the map, [WALL_NUMBERS] numbers each: x, z and the height of the lower and the upper edge at one end, the same at
   * the other, and the part of the map it belongs to. A part is made of cubes, a cube of chains of up to a dozen points.
   */
  private fun walls(m: GuestMemory, map: Parts): FloatArray {
    var walls = FloatArray(WALL_NUMBERS * 256)
    var size = 0
    for (part in 0 until map.count) {
      val at = map.at + part * PART_SIZE
      val cubes = m.pointer(at + 0x54)
      if (cubes == 0) continue
      for (cube in cubes until cubes + m.u16(at + 0x50) * 0x34 step 0x34) {
        val x = m.i32(cube)
        val z = m.i32(cube + 4)
        val y = m.i32(cube + 8)
        val chains = m.pointer(cube + 0x20)
        if (chains == 0) continue
        for (chain in chains until chains + m.u16(cube + 0x14) * 0x20 step 0x20) {
          val points = m.pointer(chain + 0x10)
          val header = m.pointer(chain + 0x1c)
          val room = m.i32(chain + 0x18) * 2
          val count = if (header != 0) m.i32(header) else 0
          if (m.i32(chain + 0x14) and 0x800 != 0 || points == 0 || room !in 0..256 || count > room) continue
          for (i in 1 until count) {
            if (size == WALL_NUMBERS * MOST_WALLS) return walls
            if (size == walls.size) walls = walls.copyOf(size * 2)
            for (end in 0..1) {
              val from = points + (i - 1 + end) * 8
              val low = m.s16(from + 2) + y
              walls[size + end * 4] = (m.s16(from) + x).toFloat()
              walls[size + end * 4 + 1] = (m.s16(from + 4) + z).toFloat()
              walls[size + end * 4 + 2] = low.toFloat()
              walls[size + end * 4 + 3] = (low + m.s16(from + 6)).toFloat()
            }
            walls[size + 8] = part.toFloat()
            size += WALL_NUMBERS
          }
        }
      }
    }
    return walls.copyOf(size)
  }

  // ---- The game's pictures ----

  /** One of the game's packs of pictures, which are on one texture, copied out of its memory. */
  private fun sheet(m: GuestMemory, number: Int): SonsOfLibertyPictures.Sheet? {
    for (i in 0 until m.i32(PACK_COUNT).coerceIn(0, 128)) {
      val pack = m.pointer(PACKS + i * 4)
      if (pack == 0 || m.i32(pack + 0x328) and 0xffffff != number) continue
      val header = m.pointer(pack + 0x334)
      val records = m.pointer(pack + 0x338)
      val texture = if (records != 0) m.pointer(records + 0x80) else 0
      if (header == 0 || texture == 0) return null
      // A texture of Direct3D: its place in physical memory, and its format with how many times two its sides are.
      val format = m.i32(texture + 12)
      val across = format ushr 20 and 15
      val down = format ushr 24 and 15
      if (format ushr 8 and 0xff != DXT5 || across !in 6..10 || down !in 6..10) return null
      val from = m.i32(texture + 4) or (1 shl 31)
      val data = ByteBuffer.allocate(1 shl across + down).order(ByteOrder.LITTLE_ENDIAN)
      for (at in 0 until data.capacity() step 4) data.putInt(at, m.i32(from + at))
      val cells = HashMap<Int, SonsOfLibertyPictures.Cell>()
      for (r in 0 until m.i32(header + 16).coerceIn(0, 256)) {
        val record = records + r * 0x90
        // The game's corners are in the middle of a pixel.
        val left = (m.f32(record) * (1 shl across) - .5f).roundToInt()
        val top = (m.f32(record + 4) * (1 shl down) - .5f).roundToInt()
        val width = (m.f32(record + 8) * (1 shl across) + 1).roundToInt()
        val height = (m.f32(record + 12) * (1 shl down) + 1).roundToInt()
        if (left >= 0 && top >= 0 && width > 0 && height > 0 && left + width <= 1 shl across && top + height <= 1 shl down) {
          cells[m.i32(record + 16)] = SonsOfLibertyPictures.Cell(left, top, width, height)
        }
      }
      return SonsOfLibertyPictures.Sheet(1 shl across, 1 shl down, data, cells)
    }
    return null
  }

  // ---- The frame ----

  private var lines = emptyList<String>()
  private var scene = 0
  private var walls: FloatArray? = null
  private var sheets: SonsOfLibertyPictures.Sheets? = null
  private val found = HashMap<Int, SonsOfLibertyPictures.Sheet>()

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val saved = m.pointer(GAME)
    val player = m.pointer(PLAYER)
    // The windows for weapons and items stop the game as well, but his gauges stay.
    if (saved == 0 || !m.isTask(player, "raiden.c") || m.i32(PAUSED) and WINDOW.inv() != 0 || m.i32(LOADING) != 0 ||
      m.i32(ENDING) != 0 || m.i32(ENDING + 4) != 0 || (m.i32(STATUS + 8) or m.i32(STATUS + 12)) and NO_GAUGES != 0 ||
      (m.i32(STATUS) or m.i32(STATUS + 4)) and FILM != 0
    ) return false
    f[Field.Health] = m.s16(saved + HEALTH)
    f[Field.Capacity] = m.s16(saved + HEALTH + 2)
    val names = ArrayList<String>()
    if (f[Field.Capacity] !in 1..9999 || f[Field.Health] !in 0..f[Field.Capacity] || !gear(m, saved, f, names)) return false
    gauges(m, player + LIFE, f, names)
    if (names != lines) lines = names
    f.lines = lines
    f[Field.Words] = lines.hashCode()
    val map = parts(m)
    // A number made from the name of the area, and where its map is and how large: missions can share an area.
    f[Field.Scene] = (m.i32(saved + AREA) xor (map.at ushr 2) xor (m.u16(map.at + 0x50) shl 16)) or 1
    if (scene != f[Field.Scene] || walls == null) {
      scene = f[Field.Scene]
      walls = walls(m, map)
    }
    f.walls = walls
    radar(m, saved, map, f)
    if (sheets == null) {
      // They are there as long as the game is played, and always the same.
      for (pack in intArrayOf(GEAR_PACK, RADAR_PACK, TYPE_PACK)) if (pack !in found) sheet(m, pack)?.let { found[pack] = it }
      if (found.size == 3) {
        sheets = SonsOfLibertyPictures.Sheets(found.getValue(GEAR_PACK), found.getValue(RADAR_PACK), found.getValue(TYPE_PACK))
        found.clear()
      }
    }
    f.sheets = sheets
    return true
  }

  internal companion object {
    const val TASKS = 0x6aabf8
    private const val DISPLAY = 10
    const val GAME = 0x64aab4 // of the pointer to what a saved game keeps
    const val PLAYER = 0x7178ec // of the pointer to the player's task
    const val STATUS = 0x691f94 // four words with bits for what goes on
    const val PAUSED = 0x73d034 // what the game waits for, with a bit for each
    const val LOADING = 0x691fec
    const val ENDING = 0x691ff4 // two words that count while the player dies
    const val GAUGES = 0x657308 // of the pointer to the first gauge
    const val MAGAZINE = 0x657218 // how many rounds it holds, and how many are in it
    const val GEAR = 0x645788 // the weapons' names and bits, and the items'
    const val COUNTS = 0x692388
    const val MARKS = 0x6a3430 // of the pointer to the first mark for the radar
    const val CENTRE = 0x6a3420 // of the radar in the world
    const val MAPS = 0x6aed68 // of the pointer to the map, the parts of it the player is in, and which others show from there
    const val PACK_COUNT = 0x6a79f0
    const val PACKS = 0x72c840

    const val WINDOW = 4
    private const val NO_GAUGES = 8
    private const val FILM = 0x40000000

    // Of what a saved game keeps.
    const val AREA = 0xbc
    const val HEALTH = 0xfa
    const val WEAPON = 0x104
    const val ITEM = 0x106
    const val STATE_BITS = 0x114
    const val PHASE = 0x11a

    // Of the names of weapons and items.
    const val WEAPON_COUNT = 22
    const val ITEM_COUNT = 41
    const val FIRST_ITEM = 27 // among the pictures: those of the weapons are first, and some have more than one
    private const val UNIFORM = 6
    private const val CARD = 18
    private const val DOG_TAGS = 33
    const val WEAPON_BITS = 0x58
    const val ITEM_NAMES = 0xb0
    const val ITEM_BITS = 0x158
    private const val NAME = 12

    const val LIFE = 0x2ac // his gauge in his task

    // Of the radar's task.
    const val BAR = 0x718
    const val MODE = 0x730
    const val RADAR_PHASE = 0x74c
    const val TURNED = 0x752

    private const val WALLS = 2
    private const val SOME_MARKS = 0x1c
    private const val PEOPLE = 8
    private const val THINGS = 0x10

    /** Half of what the radar shows, in the world's unit. */
    const val ACROSS = 10000f
    const val ALONG = 52 / 0.0058852504f

    private const val PART_SIZE = 0x5c
    private const val MOST_PARTS = 31
    private const val MOST_WALLS = 16384

    const val GEAR_PACK = 0x899c71
    const val RADAR_PACK = 0x715d80
    const val TYPE_PACK = 0x382235
    private const val DXT5 = 0xf

    // ---- What Points has: how many he has (upper half) and can carry of the weapon and of the item in use, other gauges with
    // their level and two colours, marks on the radar, and doors ----

    const val OTHERS_AT = 2
    const val OTHER_SIZE = 3
    const val MOST_OTHERS = 3
    const val BLIPS_AT = OTHERS_AT + MOST_OTHERS * OTHER_SIZE
    const val BLIP_SIZE = 2
    const val MOST_BLIPS = 14
    const val WALL_NUMBERS = 9
    const val STEP = 10f

    // Beside the place of a mark, whose kind is in the lowest two bits, and beside that of a door.
    const val FOUND = 4
    const val ALWAYS = 8
    const val ELSEWHERE = 16
    const val NOISE = 32
    const val SEES = 64
    const val AWAY = 128
    const val LOCKED = 1
    const val DOOR_ELSEWHERE = 2

    // Of Field.Radar.
    const val RADAR_ON = 1
    const val RADAR_WALLS = 2
    const val RADAR_MARKS = 4

    /** A place on the radar and ten bits of something else. */
    fun pack(x: Float, z: Float, bits: Int): Int {
      fun part(v: Float) = (v / STEP).roundToInt() and 0x7ff
      return part(x) shl 21 or (part(z) shl 10) or bits
    }

    /** A wall belongs to another floor when it ends well below him or begins well above him. */
    fun otherFloor(below: Float, above: Float, y: Float) = above < y - 1250 || below > y + 500

    /** The part of a line that is within a rectangle around 0, or null when none of it is. */
    fun clipped(x: Float, z: Float, x2: Float, z2: Float, halfWide: Float, halfHigh: Float): FloatArray? {
      val dx = x2 - x
      val dz = z2 - z
      var from = 0f
      var until = 1f
      for (axis in 0..1) for (side in intArrayOf(-1, 1)) {
        // How far the start is beyond this side, and how much farther the end is.
        val beyond = side * (if (axis == 0) x else z) - if (axis == 0) halfWide else halfHigh
        val more = side * if (axis == 0) dx else dz
        if (more == 0f && beyond > 0) return null
        if (more > 0) until = min(until, -beyond / more) else if (more < 0) from = max(from, -beyond / more)
      }
      return if (from <= until) floatArrayOf(x + dx * from, z + dz * from, x + dx * until, z + dz * until) else null
    }
  }
}

/** What the radar of Metal Gear Solid 2 has on it. Places are in the game's unit, to the right of the player and down. */
internal class SolitonReading(private val v: GamePanelFrame) {
  /** One of the [Field.Nearby] marks. */
  inner class Blip(index: Int) {
    private val place = v.values[AT + index * SonsOfLibertyReader.BLIP_SIZE]
    private val view = v.values[AT + index * SonsOfLibertyReader.BLIP_SIZE + 1]
    val x = across(place)
    val y = down(place)

    /** 0 for the player, 1 for one who has noticed nothing, 2 for one who fights, 3 for one who looks for him. */
    val kind = place and 3

    /** By a sensor. */
    val found = place and SonsOfLibertyReader.FOUND != 0

    /** It is on the radar whatever the state. */
    val always = place and SonsOfLibertyReader.ALWAYS != 0
    val elsewhere = place and SonsOfLibertyReader.ELSEWHERE != 0
    val heard = place and SonsOfLibertyReader.NOISE != 0
    val sees = place and SonsOfLibertyReader.SEES != 0

    /** It is further away, in the direction of its place, which is on the ellipse that just fits into the radar. */
    val away = place and SonsOfLibertyReader.AWAY != 0

    /** Where he looks, 4096 for a full turn. 0 is down, and a quarter is to the right. */
    val direction = view and 0xfff

    /** The angle of his field of view, 16 for a full turn, and how far it goes. */
    val angle = view ushr 12 and 63
    val reach = (view ushr 18) * SonsOfLibertyReader.STEP
  }

  /** One of the [Field.Doors], from one end to the other. */
  inner class Door(index: Int) {
    private val at = AT + (v[Field.Nearby] + index) * SonsOfLibertyReader.BLIP_SIZE
    val x = across(v.values[at])
    val y = down(v.values[at])
    val x2 = across(v.values[at + 1])
    val y2 = down(v.values[at + 1])
    val locked = v.values[at] and SonsOfLibertyReader.LOCKED != 0
    val elsewhere = v.values[at] and SonsOfLibertyReader.DOOR_ELSEWHERE != 0
  }

  val blips = List(v[Field.Nearby]) { Blip(it) }
  val doors = List(v[Field.Doors]) { Door(it) }

  private fun across(bits: Int) = (bits shr 21) * SonsOfLibertyReader.STEP
  private fun down(bits: Int) = (bits shl 11 shr 21) * SonsOfLibertyReader.STEP

  private companion object {
    val AT = Field.Points.ordinal + SonsOfLibertyReader.BLIPS_AT
  }
}
