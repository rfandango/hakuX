// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// The way of reading is ARMSX2's (pcsx2/GamePanels/GrandTheftAuto.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a).
// The addresses and the structures are the Xbox versions' own, found in their XBEs.

package com.rfandango.haku_x.companion

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Fills in a frame of zeros from the title's memory. False while there is nothing to show, or when values don't hold together. */
internal fun interface GameReader {
  fun read(m: GuestMemory, f: GamePanelFrame): Boolean

  /** The game's pictures that are out of its memory, by the names the page has for them, once all are there. The same object from then on. */
  val textures: Map<String, GuestTexture>? get() = null
}

/** One Grand Theft Auto's addresses. Offsets are from the player object except where noted. */
internal class City(
  val hour: Int, val minute: Int,
  /** The players: how far it is from one to the next, the number of the one in play, and the money, from a player's start. */
  val players: Int, val playerSize: Int, val inFocus: Int, val money: Int,
  val health: Int, val armour: Int,
  /** The wanted level: a pointer in the player object, how many more pointers there are on the way, and the level's place there. */
  val wantedHolder: Int, val wantedSteps: Int, val wanted: Int,
  val car: Int, val aboard: Int,
  /** From the vehicle object. */
  val driver: Int, val velocity: Int, val body: Int,
  /** An object's matrix: in it from here, or behind the pointer there ([matrixApart]). */
  val matrix: Int, val matrixApart: Boolean,
  val turn: (GuestMemory) -> Int,
  val radar: Radar,
  val weapons: Boolean = false,
)

/** A list of the game's objects: where the pointer to it is, and an object's size. */
internal class Pool(val pointer: Int, val size: Int)

/** The markers on a city's radar. The offsets are from an entry; San Andreas packs the small values into bits ([Radar.packed]). */
internal class Radar(
  val list: Int, val count: Int, val size: Int, val packed: Boolean,
  val bright: Int = 0, val used: Int = 0, val near: Int = 0, val extent: Int = 0, val display: Int = 0, val icon: Int = 0,
  /** The game has this many icons, counting the 0 that stands for none. */
  val icons: Int,
  val vehicles: Pool, val people: Pool, val objects: Pool, val pickups: Int = 0,
  /** Where among the script's variables the mission flag is, and where they start. */
  val mission: Int, val script: Int,
  /** The shape of a marker without an icon says whether it is above or below the player. */
  val heights: Boolean,
  /** The colours that have a number, bright and dim. */
  val colours: Array<IntArray>,
)

internal class CityReader(private val c: City) : GameReader {
  private val r = c.radar
  private val ranks = FloatArray(MARKERS)

  private class Place(var x: Float = 0f, var y: Float = 0f, var z: Float = 0f) {
    val sane get() = abs(x) < 50000 && abs(y) < 50000 && abs(z) < 50000
  }

  private fun GuestMemory.place(at: Int, p: Place) {
    p.x = f32(at)
    p.y = f32(at + 4)
    p.z = f32(at + 8)
  }

  /** The matrix of an object, or 0: in San Andreas one that stands upright can do without. */
  private fun matrixOf(m: GuestMemory, thing: Int): Int = if (c.matrixApart) m.pointer(thing + c.matrix) else thing + c.matrix

  private fun placeOf(m: GuestMemory, thing: Int, p: Place) {
    val matrix = matrixOf(m, thing)
    m.place(if (matrix != 0) matrix + 0x30 else thing + 4, p)
  }

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val player = c.players + (m.u8(c.inFocus).takeIf { it < 2 } ?: return false) * c.playerSize
    val p = m.pointer(player)
    if (p == 0) return false
    f[Field.Hour] = m.u8(c.hour)
    f[Field.Minute] = m.u8(c.minute)
    val health = m.f32(p + c.health)
    val armour = m.f32(p + c.armour)
    if (f[Field.Hour] > 23 || f[Field.Minute] > 59 || !(health >= 0 && health < 10000 && armour >= 0 && armour < 10000)) return false
    f[Field.Health] = health.toInt()
    f[Field.Armour] = armour.toInt()
    f[Field.Money] = m.i32(player + c.money)

    var holder = m.pointer(p + c.wantedHolder)
    repeat(c.wantedSteps) { if (holder != 0) holder = m.pointer(holder) }
    if (holder == 0) return false
    f[Field.Wanted] = m.i32(holder + c.wanted)
    if (f[Field.Wanted] !in 0..6) return false

    f[Field.Clip] = -1
    if (c.weapons) readWeapon(m, p, f)

    // The pointer to the last vehicle can outlive leaving it, so the vehicle's driver is checked too.
    val car = m.pointer(p + c.car)
    val aboard = m.u8(p + c.aboard) and 1 != 0 && car != 0
    val driving = aboard && m.pointer(car + c.driver) == p
    val matrix = matrixOf(m, if (aboard) car else p)
    if (matrix == 0) return false
    val at = Place().also { m.place(matrix + 0x30, it) }
    if (!at.sane) return false
    f[Field.East] = (at.x * 10).roundToInt()
    f[Field.North] = (at.y * 10).roundToInt()
    // The second row of the matrix points forwards.
    val aheadX = m.f32(matrix + 0x10)
    val aheadY = m.f32(matrix + 0x14)
    // Between two scenes the object is there without a direction.
    if (!(abs(aheadX) < 2 && abs(aheadY) < 2) || (aheadX == 0f && aheadY == 0f)) return false
    f[Field.Facing] = (atan2(aheadX, aheadY) * DEGREES).roundToInt()
    f[Field.Turned] = c.turn(m)
    readMarkers(m, p, at, f)

    if (driving) {
      val vx = m.f32(car + c.velocity)
      val vy = m.f32(car + c.velocity + 4)
      val body = m.f32(car + c.body)
      if (abs(vx) < 10 && abs(vy) < 10 && body >= -10000 && body <= 100000) {
        f[Field.Vehicle] = 1
        // Metres per 20 ms physics step, to km/h.
        f[Field.Speed] = (sqrt(vx * vx + vy * vy) * 180).roundToInt()
        f[Field.Condition] = body.roundToInt()
      }
    }
    return true
  }

  /** San Andreas: slots 2 to 9 hold everything the game counts rounds for. */
  private fun readWeapon(m: GuestMemory, p: Int, f: GamePanelFrame) {
    val slot = m.u8(p + 0x718)
    if (slot !in 2..9) return
    val weapon = p + 0x5a0 + 28 * slot
    val type = m.i32(weapon)
    val clip = m.i32(weapon + 8)
    val total = m.i32(weapon + 12)
    if (clip !in 0..total || total >= 100000) return
    // The flamethrower's fuel is shown in tenths.
    val unit = if (type == 37) 10 else 1
    // A weapon whose magazine holds one round shows only the total.
    val single = type in ONE_ROUND
    f[Field.Clip] = if (single) total else clip / unit
    f[Field.Reserve] = if (single) -1 else (total - clip) / unit
  }

  /** The object a handle stands for, or 0: an index, and a number that changes when its place is used again. */
  private fun find(m: GuestMemory, pool: Pool, handle: Int): Int {
    val list = m.pointer(pool.pointer)
    val things = if (list != 0) m.pointer(list) else 0
    val numbers = if (list != 0) m.pointer(list + 4) else 0
    val index = handle ushr 8
    if (things == 0 || numbers == 0 || index >= m.i32(list + 8).coerceIn(0, 0x1000) || m.u8(numbers + index) != handle and 0xff) return 0
    return things + index * pool.size
  }

  /** Moves a place inside a building in San Andreas to the building's door, as the game does: the interiors are elsewhere in the world. */
  private fun moveOutside(m: GuestMemory, door: Int, p: Place) {
    val inside = m.pointer(door + 0x38).takeIf { it != 0 } ?: door
    if (m.u8(inside + 0x32) == 0) return
    p.x += (m.f32(door + 8) + m.f32(door + 0x10)) / 2 - m.f32(inside + 0x20)
    p.y += (m.f32(door + 0xc) + m.f32(door + 0x14)) / 2 - m.f32(inside + 0x24)
    p.z += m.f32(door + 0x18) - m.f32(inside + 0x28)
  }

  /** Where a marker is now. False when what it was on is gone. */
  private fun locate(m: GuestMemory, kind: Int, handle: Int, at: Int, door: Int, p: Place): Boolean {
    when (kind) {
      VEHICLE, PERSON, OBJECT -> {
        val pool = if (kind == VEHICLE) r.vehicles else if (kind == PERSON) r.people else r.objects
        var thing = find(m, pool, handle)
        if (thing == 0) return false
        if (kind == PERSON && m.u8(thing + c.aboard) and 1 != 0) m.pointer(thing + c.car).let { if (it != 0) thing = it }
        placeOf(m, thing, p)
      }
      PLACE, CONTACT -> m.place(at, p)
      PICKUP -> {
        val pickup = r.pickups + (handle and 0xffff) * 32
        if (r.pickups == 0 || handle and 0xffff >= 620 || m.u16(pickup + 0x1a) != handle ushr 16) return false
        p.x = m.s16(pickup + 0x10) / 8f
        p.y = m.s16(pickup + 0x12) / 8f
        p.z = m.s16(pickup + 0x14) / 8f
        return true
      }
      else -> return false
    }
    if (door != 0) moveOutside(m, door, p)
    return true
  }

  /**
   * What the game would draw on its radar now. [MARKERS] fit: those that always show go first, then those that only show when
   * near, each from the nearest on.
   */
  private fun readMarkers(m: GuestMemory, player: Int, from: Place, f: GamePanelFrame) {
    val flag = m.i32(r.mission)
    val onMission = flag in 1 until 0x100000 && m.i32(r.script + flag) == 1
    val indoors = c.matrixApart && m.u8(player + 0x2f) != 0
    val points = Field.Points.ordinal
    var used = 0
    val p = Place()
    for (i in 0 until r.count) {
      val at = r.list + i * r.size
      var colour = m.i32(at)
      val kind: Int
      val handle: Int
      val icon: Int
      var bright: Boolean
      val near: Boolean
      val shown: Boolean
      val extent: Int
      var door = 0
      if (r.packed) {
        val flags = m.u8(at + 0x25)
        val more = m.u8(at + 0x26)
        kind = more shr 2 and 15
        handle = m.i32(at + 4)
        door = m.pointer(at + 0x20)
        icon = m.u8(at + 0x24)
        bright = flags and 1 != 0
        near = flags and 4 != 0
        shown = flags and 2 != 0 && more and 2 != 0
        extent = m.s16(at + 0x1c)
        // A place can be marked as a friend's or a foe's, whatever its colour. On anything else a bit tells the two apart.
        val place = kind == PLACE || kind == CONTACT
        if (place && flags shr 6 != 0) {
          colour = 7
          bright = flags shr 6 == 1
        } else if (colour == 7) {
          bright = !place && flags and 8 != 0
        }
      } else {
        val display = m.u16(at + r.display)
        kind = m.i32(at + 4)
        handle = m.i32(at + 8)
        icon = m.u16(at + r.icon)
        bright = m.u8(at + r.bright) != 0
        near = r.near != 0 && m.u8(at + r.near) != 0
        // 1 is an arrow in the world only, 2 a place on the radar only, 3 both.
        shown = m.u8(at + r.used) != 0 && (display == 2 || display == 3)
        extent = m.s16(at + r.extent)
      }
      if (!shown || icon >= r.icons || (kind == CONTACT && onMission) || (indoors && icon !in INDOORS) ||
        !locate(m, kind, handle, at + if (r.packed) 8 else 0xc, door, p) || !p.sane
      ) continue
      val distance = hypot(p.x - from.x, p.y - from.y)
      if (near && distance > WIDEST) continue

      val rank = if (near) distance + 1e6f else distance
      var to = min(used, MARKERS)
      while (to > 0 && ranks[to - 1] > rank) to--
      if (to == MARKERS) continue
      used = min(used + 1, MARKERS)
      ranks.copyInto(ranks, to + 1, to, used - 1)
      f.values.copyInto(f.values, points + (to + 1) * Marker.SIZE, points + to * Marker.SIZE, points + (used - 1) * Marker.SIZE)

      // A colour without a number is the colour itself, with its alpha last.
      val rgb = r.colours.getOrNull(colour)?.get(if (bright) 0 else 1) ?: (colour ushr 8)
      val look = if (icon != 0) icon else {
        val form = when {
          r.heights && from.z < p.z - 2 -> MarkerForm.Above
          r.heights && from.z > p.z + 4 -> MarkerForm.Below
          else -> MarkerForm.Square
        }
        Marker.PLAIN or (extent.coerceIn(0, 15) shl 2) or form.ordinal
      }
      ranks[to] = rank
      f.values[points + to * Marker.SIZE] = point(p.x * 10, p.y * 10)
      f.values[points + to * Marker.SIZE + 1] = (rgb shl 8) or (if (near) Marker.NEAR else 0) or look
    }
    f[Field.Nearby] = used
  }

  companion object {
    private const val VEHICLE = 1
    private const val PERSON = 2
    private const val OBJECT = 3
    private const val PLACE = 4
    private const val CONTACT = 5 // a place that is off the radar during a mission
    private const val PICKUP = 7

    private const val DEGREES = 57.29578f

    /** The panel's map ends this many metres from the player at its widest. */
    private const val WIDEST = 660

    const val MARKERS = 32

    /** Grenade, tear gas, molotov, shotgun, both rifles, both launchers, satchel charge. */
    private val ONE_ROUND = setOf(16, 17, 18, 25, 33, 34, 35, 36, 39)

    /** What San Andreas keeps on the radar while the player is in a building: no icon, the player, north, casinos, schools, his waypoint, money. */
    private val INDOORS = setOf(0, 1, 2, 3, 4, 25, 44, 36, 41, 52)

    /** Two signed offsets, east high and north low. */
    fun point(x: Float, y: Float): Int =
      (x.coerceIn(-32768f, 32767f).roundToInt() shl 16) or (y.coerceIn(-32768f, 32767f).roundToInt() and 0xffff)

    /** Tenths of a degree the map is turned clockwise, from its sine and cosine. */
    fun turned(sine: Float, cosine: Float): Int =
      if (abs(sine) <= 1.01f && abs(cosine) <= 1.01f && (sine != 0f || cosine != 0f)) (atan2(sine, cosine) * 10 * DEGREES).roundToInt()
      else CityGauges.KEEPS_TURN

    /** Vice City and San Andreas keep the sine and cosine they last drew their radar with. */
    private fun kept(sine: Int, cosine: Int) = { m: GuestMemory -> turned(m.f32(sine), m.f32(cosine)) }

    /** Grand Theft Auto III works it out from its camera each time: what it looks at is at the top, north when seen from above. */
    private fun libertyTurn(m: GuestMemory): Int {
      val camera = 0x408ad0
      val view = camera + m.u8(camera + 0x75).coerceAtMost(2) * 0x1a4
      val mode = m.s16(view + 0x194)
      if (mode == 1 || mode == 0x25) return 0
      // While the player holds a button to look to a side or back, the map stays as it was.
      if (mode in intArrayOf(4, 0x10, 0x12, 0x16) && m.i32(view + 0x1b0) != 3) return CityGauges.KEEPS_TURN
      return turned(-m.f32(camera + 0x14), m.f32(camera + 0x18))
    }

    private fun colours(vararg pairs: Int) = Array(pairs.size / 2) { intArrayOf(pairs[2 * it], pairs[2 * it + 1]) }

    private val EARLY_COLOURS = colours(
      0x712b49, 0x7f0000, 0x5fa06a, 0x007f00, 0x80a7f3, 0x00007f, 0xe1e1e1, 0x7f7f7f, 0xffff00, 0x7f7f00, 0xff00ff, 0x7f007f,
      0x00ffff, 0x007f7f,
    )

    /** The European release: default.xbe of 2 December 2003. */
    val LIBERTY_CITY = City(
      hour = 0x31ea73, minute = 0x31ea72, players = 0x419678, playerSize = 0x13c, inFocus = 0x333393, money = 0xb0,
      health = 0x2c4, armour = 0x2c8, wantedHolder = 0x540, wantedSteps = 0, wanted = 0x18, car = 0x314, aboard = 0x318,
      driver = 0x1a4, velocity = 0x78, body = 0x200, matrix = 4, matrixApart = false, turn = ::libertyTurn,
      radar = Radar(
        list = 0x418ea8, count = 32, size = 0x30, packed = false,
        bright = 0x22, used = 0x23, extent = 0x28, display = 0x2a, icon = 0x2c, icons = 21,
        vehicles = Pool(0x3ad38c, 0x5a8), people = Pool(0x3ad388, 0x5f4), objects = Pool(0x3ad398, 0x1b0),
        mission = 0x2df200, script = 0x2e3648, heights = false, colours = EARLY_COLOURS,
      ),
    )

    /** The European release: default.xbe of 2 December 2003. */
    val VICE_CITY = City(
      hour = 0x36061f, minute = 0x36061e, players = 0x2ca4a0, playerSize = 0x170, inFocus = 0x373cd4, money = 0xa4,
      health = 0x354, armour = 0x358, wantedHolder = 0x5f4, wantedSteps = 0, wanted = 0x20, car = 0x3a8, aboard = 0x3ac,
      driver = 0x1a8, velocity = 0x70, body = 0x204, matrix = 4, matrixApart = false, turn = kept(0x36ed80, 0x36ed7c),
      radar = Radar(
        list = 0x441648, count = 75, size = 0x38, packed = false,
        bright = 0x26, used = 0x27, near = 0x28, extent = 0x30, display = 0x32, icon = 0x34, icons = 40,
        vehicles = Pool(0x3cfe68, 0x5dc), people = Pool(0x3cfe64, 0x6d8), objects = Pool(0x3cfe74, 0x1a0),
        mission = 0x31c818, script = 0x320c58, heights = true, colours = EARLY_COLOURS,
      ),
    )

    /** The European release: default.xbe of 4 August 2005. */
    val SAN_ANDREAS = City(
      hour = 0x55f43f, minute = 0x55f43e, players = 0x6c8f78, playerSize = 0x190, inFocus = 0x56bcb4, money = 0xbc,
      health = 0x540, armour = 0x548, wantedHolder = 0x480, wantedSteps = 1, wanted = 0x2c, car = 0x58c, aboard = 0x46d,
      driver = 0x460, velocity = 0x44, body = 0x4c0, matrix = 0x14, matrixApart = true, turn = kept(0x5719f4, 0x5719f0),
      weapons = true,
      radar = Radar(
        list = 0x6e9598, count = 175, size = 0x28, packed = true, icons = 64,
        vehicles = Pool(0x5f27fc, 0xa18), people = Pool(0x5f27f8, 0x7c4), objects = Pool(0x5f2804, 0x19c), pickups = 0x459a08,
        mission = 0x4de82c, script = 0x4e0ae0, heights = true,
        colours = colours(
          0xb4191d, 0x680f11, 0x36682c, 0x26471f, 0xaccbf1, 0x1419c8, 0xe1e1e1, 0x969696, 0xe2c063, 0x906210, 0xb4191d, 0x680f11,
          0xaccbf1, 0x1419c8, 0x1419c8, 0xb4191d, 0xe2c063, 0xe2c063,
        ),
      ),
    )
  }
}
