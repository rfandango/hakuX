// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/ModernCombat.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses, the form of the
// pictures and how to find them are those of the disc for the Xbox.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Battlefield 2: Modern Combat, the campaign. The program has pointers to what its display shows, to the soldier who is played, and
 * to the lists of all soldiers and vehicles. A soldier or a vehicle has a bit that says whether the game's radar shows it now, and
 * only those get into a frame.
 */
internal class ModernCombatReader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set

  /** Which map and which areas [textures] has. */
  private var mapped = 0
  private var outlined = 0

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val display = m.pointer(DISPLAY)
    val player = m.pointer(PLAYER)
    val world = m.pointer(WORLD)
    if (display == 0 || player == 0 || world == 0) return false
    // The menu of the pause has no gauges, but the mission goes on after it.
    val paused = m.u8(display + DISPLAY_MENU) == 1 && m.u8(display + DISPLAY_PAUSED) == 1
    if (m.u8(display + DISPLAY_ON) != 1 && !paused) return false
    val gauges = m.pointer(display + DISPLAY_GAUGES)
    val radar = m.pointer(gauges + RADAR)
    val soldier = m.pointer(player + SOLDIER)
    val reward = m.pointer(player + REWARD)
    if (gauges == 0 || radar == 0 || m.i32(radar) != RADAR_CLASS || soldier == 0 || reward == 0) return false

    val health = m.f32(soldier + SOLDIER_HEALTH)
    val capacity = m.f32(soldier + SOLDIER_CAPACITY)
    if (!(capacity >= 1 && capacity <= 1000) || !(health > 0 && health <= capacity * 1.01f)) return false
    f[Field.Capacity] = 1000
    f[Field.Health] = (health / capacity * 1000).roundToInt().coerceIn(1, 1000)
    val kind = kind(m, m.pointer(soldier + SOLDIER_KIND), SOLDIER_KINDS)
    f[Field.Kit] = if (kind == 0) return false else m.i32(kind + KIND_KIT)
    if (f[Field.Kit] !in 0..KITS) return false
    val pose = m.i32(m.pointer(m.pointer(soldier + SOLDIER_POSE) + 0x1c) + 0x20)
    f[Field.Pose] = if (pose == 3) 2 else if (pose in 0..2) pose else 0
    f[Field.Held] = -1
    f[Field.Selected] = -1

    // While he uses a vehicle or a fixed gun, the game shows that one's weapon and none of his own.
    val ride = m.pointer(player + RIDES)
    val rides = ride != 0 && m.u8(ride + VEHICLE_FLAGS) and VEHICLE_LISTED != 0
    // The display looks up in every frame what he is in, and says "none" until it has found it. When he changes his seat he is in
    // none for a moment, and the display does not know it yet. In both cases the next reading is soon enough.
    if (rides != (m.i32(display + CAR) >= 0)) return false
    if (!(if (rides) ride(m, f, ride, display) else weapons(m, f, soldier))) return false

    // The mission is there before the page with its orders goes, but its time does not run.
    val played = m.f32(player + PLAYED)
    if (!(played > 0 && played < 36000)) return false
    f[Field.Played] = played.toInt()
    f[Field.Score] = m.i32(reward + 0xc)
    if (f[Field.Score] !in 0..99999999) return false
    val factor = m.i32(reward + 0x14)
    if (m.f32(reward) > 0 && factor in 1..9) f[Field.Factor] = factor
    val points = m.f32(m.pointer(BOOST))
    f[Field.Boost] = if (points >= 0) (min(points, 125f) * 40).toInt() else 0

    effort(m, f, m.pointer(gauges + EFFORT))
    val texts = m.pointer(gauges + NAMES)
    val goals = m.pointer(GOALS)
    val count = if (goals == 0) 0 else m.i32(goals).coerceIn(0, MOST_GOALS)
    for (i in 0 until count) if (m.u8(goals + 4 + i * 12 + 8) != 0) f[Field.PrimaryDone] = f[Field.PrimaryDone] or (1 shl i)
    f.lines = listOf(letters(m, m.i32(texts + 0x68)), letters(m, m.i32(texts + 0x6c))) + List(count) { letters(m, m.i32(goals + 4 + it * 12)) }
    f[Field.Words] = f.lines.hashCode() or 1

    pictures(m, gauges, radar)
    areas(m, radar)
    radar(m, f, radar, player, display, m.pointer(world + 0x30), m.pointer(world + 0x20))
    return true
  }

  /** What the disc says about a kind of soldier or vehicle. Each has its number in a list. */
  private fun kind(m: GuestMemory, what: Int, lists: Int): Int {
    val list = m.pointer(lists)
    val first = m.pointer(list + 0x34)
    val number = m.u16(what + 4)
    if (what == 0 || list == 0 || first == 0 || number >= (m.pointer(list + 0x38) - first) / 4) return 0
    return m.pointer(m.pointer(first + number * 4))
  }

  // ---- The radar ----

  private class Radar(private val f: GamePanelFrame, private val x: Float, private val y: Float, private val reach: Float) {
    /** Puts one mark into the frame, on the circle's edge if it is farther away: the game does not tell more either. */
    fun put(atX: Float, atY: Float, look: Int, onlyInside: Boolean = false) {
      var dx = atX / MAP_PIXEL - x
      var dy = atY / MAP_PIXEL - y
      if (!dx.isFinite() || !dy.isFinite() || f[Field.Nearby] >= CombatGauges.MARKS) return
      var beyond = 0
      val away = hypot(dx, dy)
      if (away > reach) {
        if (onlyInside) return
        dx *= reach / away
        dy *= reach / away
        beyond = CombatGauges.BEYOND
      }
      fun place(n: Float) = (n * 16).roundToInt().coerceIn(0, MAP_END)
      val at = Field.Points.ordinal + CombatGauges.MARKS_AT + f[Field.Nearby]++ * 2
      f.values[at] = place(x + dx) shl 16 or place(y + dy)
      f.values[at + 1] = look or beyond
    }
  }

  private fun faded(howMuch: Float) = (if (howMuch >= 0) (min(howMuch, 1f) * 15).toInt() else 0) shl 8

  private fun radar(m: GuestMemory, f: GamePanelFrame, radar: Int, player: Int, display: Int, vehicles: Int, players: Int) {
    val x = m.f32(radar + RADAR_MIDDLE) / MAP_PIXEL
    val y = m.f32(radar + RADAR_MIDDLE + 8) / MAP_PIXEL
    val turned = m.f32(radar + RADAR_TURNED) * -180 / PI.toFloat()
    val reach = m.f32(radar + RADAR_REACH) / MAP_PIXEL
    if (m.i32(display + DISPLAY_OPEN) and OPEN_MAP == 0 || !(x >= 0 && x <= 256) || !(y >= 0 && y <= 256)) return
    if (!(abs(turned) < 100000) || !(reach >= 1 && reach <= 128)) return
    f[Field.East] = (x * 16).roundToInt()
    f[Field.North] = (y * 16).roundToInt()
    f[Field.Facing] = turned.roundToInt().mod(360)
    f[Field.Radar] = (reach * 16).roundToInt()
    val circle = Radar(f, x, y, reach)
    val side = m.u8(player + SIDE)
    ownMarks(m, radar, circle)
    vehicles(m, m.pointer(vehicles + 0x48), side, circle)
    soldiers(m, m.pointer(players + 0xc), player, side, circle)
  }

  /** The marks of goals and the like, which the game puts on its radar itself. */
  private fun ownMarks(m: GuestMemory, radar: Int, circle: Radar) {
    val used = m.i32(radar + RADAR_MARKS_USED)
    for (i in 0 until RADAR_MARK_COUNT) {
      val mark = radar + RADAR_MARKS + i * RADAR_MARK_SIZE
      // It grows with the number in its first half, so that a new one is not there yet.
      if (used ushr i and 1 == 0 || m.u16(mark) == 0) continue
      var place = mark + 0xc
      if (m.u8(mark + 4) and 1 != 0) {
        // It goes with an object.
        val still = m.pointer(mark + 0x18)
        val thing = m.pointer(mark + 0x1c)
        val frame = if (still == 0 || m.u8(still + 2) == 0 || thing == 0) 0 else m.pointer(thing + FRAME)
        if (frame == 0) continue
        place = frame + 0x30
      }
      val gate = m.u8(mark + 2)
      val look = when (m.u8(mark + 3) and 7) {
        0, 5 -> CombatGauges.ARROW or (0x0f0 shl 16)
        3 -> CombatGauges.ARROW or ((m.u8(mark + 8) shr 4 shl 8 or (m.u8(mark + 9) shr 4 shl 4) or (m.u8(mark + 10) shr 4)) shl 16)
        1 -> CombatGauges.BLIP
        4 -> if (gate in 1..4) CombatGauges.GATE or (gate shl 3) else continue
        else -> continue
      }
      circle.put(m.f32(place), m.f32(place + 8), look or faded(1f))
    }
  }

  private inline fun each(m: GuestMemory, list: Int, use: (Int) -> Unit) {
    var node = m.pointer(list)
    var n = 0
    while (node != 0 && node != list && n++ < MOST_LISTED) {
      val one = m.pointer(node + 8)
      if (one != 0) use(one)
      node = m.pointer(node)
    }
  }

  private fun vehicles(m: GuestMemory, list: Int, side: Int, circle: Radar) = each(m, list) { vehicle ->
    val shown = m.u8(vehicle + VEHICLE_SHOWN)
    val frame = m.pointer(vehicle + FRAME)
    if (shown and 8 == 0 || frame == 0) return@each
    val kind = kind(m, m.pointer(vehicle + VEHICLE_KIND), VEHICLE_KINDS)
    val type = if (kind == 0) 0 else m.i32(kind + KIND_TYPE)
    if (type !in 1..MOST_TYPES) return@each
    // It is on the side of the first one alive in it.
    var whose = NOBODYS
    val seats = m.pointer(vehicle + VEHICLE_SEATS)
    for (i in 0 until seats(m, vehicle)) {
      val seat = m.pointer(seats + i * 4)
      val soldier = m.pointer(seat + SEAT_SOLDIER)
      val player = m.pointer(seat + SEAT_PLAYER)
      if (seat == 0 || soldier == 0 || player == 0 || dead(m, soldier) || !alive(m, player)) continue
      whose = if (m.u8(player + SIDE) == side) FRIENDS else FOES
      break
    }
    if (shown and 4 != 0) whose = CHOSEN
    val turned = atan2(m.f32(frame + 0x20), -m.f32(frame + 0x28)) * 180 / PI.toFloat()
    val facing = if (turned.isFinite()) turned.roundToInt().mod(360) else 0
    val look = CombatGauges.VEHICLE or (type shl 3) or (whose shl 12) or (facing shl 16) or faded(m.f32(vehicle + VEHICLE_FADE))
    circle.put(m.f32(frame + 0x30), m.f32(frame + 0x38), look, type == FIXED_GUN || type == FIXED_GUN + 1)
  }

  private fun seats(m: GuestMemory, vehicle: Int): Int {
    val first = m.pointer(vehicle + VEHICLE_SEATS)
    return if (first == 0) 0 else ((m.pointer(vehicle + VEHICLE_SEATS + 4) - first) / 4).coerceIn(0, CombatGauges.SEATS)
  }

  private fun dead(m: GuestMemory, soldier: Int) = m.u8(soldier + SOLDIER_STATE + 5) and 4 != 0
  private fun alive(m: GuestMemory, player: Int) = m.u8(player + PLAYER_FLAGS) and 0x20 != 0

  private fun soldiers(m: GuestMemory, list: Int, player: Int, side: Int, circle: Radar) = each(m, list) { other ->
    val soldier = m.pointer(other + SOLDIER)
    if (soldier == 0 || other == player || m.i32(other + RIDES) != 0 || !alive(m, other)) return@each
    if (dead(m, soldier) || m.u8(soldier + SOLDIER_STATE + 7) and 0x10 == 0) return@each
    val whose = if (m.u8(other + SIDE) == side) FRIENDS else FOES
    circle.put(m.f32(soldier + 0x80), m.f32(soldier + 0x88), CombatGauges.SOLDIER or (whose shl 12) or faded(m.f32(soldier + SOLDIER_FADE)))
  }

  // ---- What he has ----

  /** The weapons he has with him, as the game shows them when he takes another one. */
  private fun weapons(m: GuestMemory, f: GamePanelFrame, soldier: Int): Boolean {
    val first = m.pointer(soldier + SOLDIER_WEAPONS)
    val end = m.pointer(soldier + SOLDIER_WEAPONS + 4)
    val inHand = m.i32(m.pointer(soldier + SOLDIER_WEAPON) + 4)
    for (i in 0 until CombatGauges.CARRIED) {
      if (first == 0 || first + i * 4 >= end) break
      val weapon = m.pointer(first + i * 4)
      val rounds = m.pointer(weapon + 0x10)
      val kind = m.pointer(rounds + 0xc)
      val picture = m.i32(weapon + 0x14)
      if (weapon == 0 || rounds == 0 || kind == 0 || picture !in 0 until PICTURES) continue
      if (i != inHand && m.u8(WEAPON_SHOWN + f[Field.Kit] * CombatGauges.CARRIED + i) == 0) continue
      val size = m.i32(kind + 0x20)
      var loaded = m.i32(rounds + 0x54)
      var spare = m.i32(rounds + 0x58)
      // One that takes a single round shows them all together, and one with a single load has no others.
      if (size == 1) loaded += spare
      if (size == 1 || m.i32(kind + 0x24) < 2) spare = -1
      if (loaded > 999 || spare > 9999) return false
      if (i == inHand) {
        f[Field.Selected] = f[Field.Weapons]
        f[Field.Clip] = loaded.coerceAtLeast(-1)
        f[Field.Reserve] = spare.coerceAtLeast(-1)
      }
      f.values[Field.Points.ordinal + f[Field.Weapons]++] =
        picture or ((if (loaded < 0) 0x3ff else loaded) shl 6) or ((if (spare < 0) 0x3fff else spare) shl 16)
    }
    return true
  }

  /**
   * The vehicle or the fixed gun that he uses, with who sits in it. The display has a list with the same, but that is full only for
   * a part of every frame. Only the weapon is the display's.
   */
  private fun ride(m: GuestMemory, f: GamePanelFrame, ride: Int, display: Int): Boolean {
    val kind = kind(m, m.pointer(ride + VEHICLE_KIND), VEHICLE_KINDS)
    if (kind == 0) return false
    val weapon = m.i32(display + CAR_WEAPON)
    val rounds = m.i32(display + CAR_ROUNDS)
    f[Field.Held] = if (weapon in 0 until PICTURES) weapon else -1
    f[Field.Clip] = if (f[Field.Held] >= 0 && rounds in 0..9999) rounds else -1
    f[Field.Reserve] = -1
    // A fixed gun has no name, and the game shows no picture, seats or damage of it.
    val name = string(m, kind + KIND_NAME)
    if (name.isEmpty()) return true
    val health = m.f32(ride + VEHICLE_HEALTH)
    if (!(health >= 0 && health <= 100)) return false
    f[Field.Vehicle] = number(name)
    f[Field.Condition] = (health * 10).roundToInt()
    val seats = m.pointer(ride + VEHICLE_SEATS)
    for (i in 0 until seats(m, ride)) {
      val seat = m.pointer(seats + i * 4)
      f[Field.Seats] = f[Field.Seats] or ((if (seat != 0 && m.i32(seat + SEAT_PLAYER) != 0) 2 else 1) shl i * 2)
    }
    return true
  }

  /** The gauge of how the battle goes, which comes up only for a while, and the time that it counts down. */
  private fun effort(m: GuestMemory, f: GamePanelFrame, gauge: Int) {
    if (gauge == 0) return
    if (m.f32(gauge + 0xbc) > 0) {
      val ours = m.i32(gauge + 0x58)
      val theirs = m.i32(gauge + 0x54)
      val wedges = m.i32(gauge + 0x68)
      val mode = m.i32(gauge + 0xc4).let { if (it != 0) it else m.i32(gauge + 0x5c) }
      if (m.f32(gauge + 0x50) > 0 && ours in 0..1000 && theirs in 0..1000) {
        // In some missions the ring is full with 10, in the others the two sides share it.
        val full = mode in 2..4
        val part = if (full) min(ours, 10) * 10 else if (ours + theirs > 0) ours * 100 / (ours + theirs) else 50
        f[Field.Effort] = CombatGauges.EFFORT_RING or (if (full) 0 else CombatGauges.EFFORT_FOES) or (part shl 8)
      }
      if (m.f32(gauge + 0x64) > 0 && wedges in 0..6) {
        f[Field.Effort] = f[Field.Effort] or CombatGauges.EFFORT_WEDGES or (6 - wedges shl 4)
      }
    }
    val owner = m.pointer(gauge + 0x74)
    val clock = m.pointer(gauge + 0x78)
    if (owner == 0 || clock == 0 || m.u8(owner + 2) == 0) return
    val left = m.f32(clock + if (m.u8(clock + 0x14) and 8 != 0) 0xc else 8)
    if (left > 0 && left < 6000) f[Field.TimeLeft] = (left * 100).toInt()
  }

  // ---- The texts ----

  /** The game's own kind of text, with its length and, for a long one, the place where it is. */
  private fun string(m: GuestMemory, at: Int): String {
    val size = m.i32(at + 0x14)
    return if (size in 1..63) m.text(if (m.i32(at + 0x18) < 16) at + 4 else m.pointer(at + 4), size) else ""
  }

  private fun number(name: String) = name.hashCode() ushr 8 or 1

  private fun letters(m: GuestMemory, at: Int) = buildString {
    if (at < 0x10000) return@buildString
    for (i in 0 until MOST_LETTERS) {
      val code = m.u16(at + i * 2)
      if (code == 0) break
      append(if (code < 0x20) ' ' else code.toChar())
    }
  }.trim()

  // ---- The pictures ----

  /** A part of one of the game's textures, and where it goes in a picture of cells. */
  private class Piece(val texture: GuestTexture, val cell: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val x: Int = -1, val y: Int = -1)

  /** The game's small pictures of one sort, each in the middle of its cell, and [larger], for they are too small for a whole screen. */
  private class Cells(
    private val pieces: List<Piece>, private val columns: Int, private val rows: Int, private val width: Int, private val height: Int,
    private val larger: Int = CombatGauges.FINER, private val change: (Int) -> Int = { it },
  ) : GuestPicture {
    override fun image(name: String): RwImage {
      val row = columns * width
      val pixels = IntArray(row * rows * height)
      for ((texture, parts) in pieces.groupBy { it.texture }) {
        val from = texture.image(name)
        for (part in parts) {
          if (part.cell !in 0 until columns * rows) continue
          val wide = min(part.right - part.left, width)
          val high = min(part.bottom - part.top, height)
          val x = part.cell % columns * width + if (part.x < 0) (width - wide) / 2 else part.x.coerceIn(0, width - wide)
          val y = part.cell / columns * height + if (part.y < 0) (height - high) / 2 else part.y.coerceIn(0, height - high)
          for (line in 0 until high) for (i in 0 until wide) {
            pixels[(y + line) * row + x + i] = change(from.pixels[(part.top + line) * from.width + part.left + i])
          }
        }
      }
      val image = RwImage(name, row, rows * height, pixels)
      return if (larger == 1) image else Smooth.larger(name, image, larger)
    }
  }

  private class Collector(private val m: GuestMemory) {
    private val textures = HashMap<Int, GuestTexture?>()

    /** The part of a texture that one of the game's pictures is, or null when it is none. */
    fun piece(picture: Int, cell: Int): Piece? {
      val texture = m.pointer(picture + 4)
      if (picture == 0 || texture == 0 || m.i32(picture) != PICTURE_CLASS) return null
      val from = textures.getOrPut(texture) {
        val known = m.pointer(m.pointer(texture + 0xc) + 0x24)
        if (known == 0) null else GuestTexture.read(m, known)
      } ?: return null
      val parts = m.pointer(picture + 8)
      if (parts == 0) return Piece(from, cell, 0, 0, from.width, from.height)
      val part = m.pointer(parts + 8) + m.i32(picture + 0xc) * PART_SIZE
      val (left, top, right, bottom) = List(4) { m.i32(part + it * 4) }
      if (left < 0 || top < 0 || right <= left || bottom <= top || right > from.width || bottom > from.height) return null
      return Piece(from, cell, left, top, right, bottom)
    }
  }

  /** Goes through one of the game's trees, whose [nodes] each have two more. */
  private fun tree(m: GuestMemory, head: Int, nodes: (Int) -> Unit) {
    if (head == 0) return
    val open = ArrayList<Int>()
    open += m.pointer(head + 4)
    var n = 0
    while (open.isNotEmpty() && n++ < PICTURE_COUNT) {
      val node = open.removeAt(open.size - 1)
      if (node == 0 || node == head) continue
      open += m.pointer(node)
      open += m.pointer(node + 8)
      nodes(node + 0xc)
    }
  }

  /** Every picture that the game has loaded is in a tree by its name. They stay for the mission, and the map says which one it is. */
  private fun pictures(m: GuestMemory, gauges: Int, radar: Int) {
    val map = m.pointer(radar + RADAR_MAP)
    val picture = m.pointer(m.pointer(m.pointer(map + 4) + 0xc) + 0x24)
    val now = picture * 31 + m.i32(picture + 4)
    if (map == 0 || picture == 0 || now == mapped) return
    val to = Collector(m)
    val ground = to.piece(map, 0) ?: return
    mapped = now
    outlined = 0
    val found = HashMap<String, GuestPicture>()
    val sorts = HashMap<String, ArrayList<Piece>>()
    fun put(sort: String, picture: Int, cell: Int) {
      to.piece(picture, cell)?.let { sorts.getOrPut(sort) { ArrayList() } += it }
    }
    tree(m, m.pointer(m.pointer(gauges + WEAPON_GAUGE) + 0x1c)) { put("weapons", m.pointer(it + 4), m.i32(it)) }
    for (i in 1..MOST_TYPES) put("signs", m.pointer(radar + RADAR_SIGNS + i * 4), VEHICLE_SIGNS + i)
    for (i in 1..4) put("signs", m.pointer(radar + RADAR_GATES + i * 4), GATE_SIGNS + i)
    val vehicles = ArrayList<Int>()
    var font = 0
    tree(m, m.pointer(m.pointer(gauges + 4) + PICTURES_AT)) {
      val name = string(m, it)
      val one = m.pointer(it + 0x1c)
      if (name.startsWith("vehicles/") && vehicles.size < 32) {
        put("vehicles", one, vehicles.size)
        vehicles += number(name)
      } else if (name == "EAFont/Univer24.tga") {
        font = one
      } else {
        SIGNS[name]?.let { cell -> put("signs", one, cell) }
        WEDGES.indexOf(name).let { cell -> if (cell >= 0) put("wedges", one, cell) }
        BAND.indexOf(name).let { cell -> if (cell >= 0) put("band", one, cell) }
      }
    }
    found["map"] = GuestPicture { dimmed(ground.texture.image(it)) }
    found["ground"] = GroundOf(ground.texture)
    sorts["weapons"]?.let { found["weapons"] = Cells(it, CombatGauges.GUNS, PICTURES / CombatGauges.GUNS, CombatGauges.GUN_WIDTH, CombatGauges.GUN_HEIGHT) }
    sorts["vehicles"]?.let { found["vehicles"] = Cells(it, 4, 8, CombatGauges.CAR_WIDTH, CombatGauges.CAR_HEIGHT) }
    sorts["wedges"]?.let { found["wedges"] = Cells(it, 7, 1, CombatGauges.WEDGES, CombatGauges.WEDGES, larger = 1) }
    sorts["band"]?.let { found["band"] = Cells(it, 2, 1, CombatGauges.BAND_WIDTH / 2, CombatGauges.BAND_HEIGHT, larger = 1) }
    sorts["signs"]?.let {
      found["signs"] = Cells(it, CombatGauges.SIGNS, 6, CombatGauges.SIGN, CombatGauges.SIGN)
      // The signs without their dark edges, to be drawn over them in a colour.
      found["fills"] = Cells(it, CombatGauges.SIGNS, 6, CombatGauges.SIGN, CombatGauges.SIGN) { p -> (p ushr 24) * (p ushr 8 and 255) / 255 shl 24 or 0xffffff }
    }
    found["names"] = RoadNumbers(FloatArray(32) { Float.fromBits(vehicles.getOrElse(it) { 0 }) })
    letters(m, to.piece(font, 0), found)
    textures = found
  }

  /** The letters of the font. A record has the character, its size and place, where it goes, and how far the next one is. */
  private fun letters(m: GuestMemory, sheet: Piece?, found: HashMap<String, GuestPicture>) {
    val font = m.pointer(FONT)
    if (sheet == null || font == 0 || m.i32(font) != FONT_KIND) return
    val wide = FloatArray(LETTER_COUNT)
    val pieces = ArrayList<Piece>()
    for (i in 0 until m.u16(font + 10).coerceAtMost(300)) {
      val letter = font + m.i32(font + 0x14) + i * 16
      val code = m.u16(letter) - 0x20
      if (code !in 0 until LETTER_COUNT) continue
      wide[code] = m.u8(letter + 14).toFloat()
      val left = m.u16(letter + 4)
      val top = m.u16(letter + 6)
      val right = left + m.u8(letter + 2)
      val bottom = top + m.u8(letter + 3)
      if (right == left || bottom == top || right > sheet.texture.width || bottom > sheet.texture.height) continue
      val x = (m.u8(letter + 9).toByte() + 1).coerceAtLeast(0)
      val y = (m.u8(letter + 10).toByte() + CombatGauges.LETTER_LINE.toInt()).coerceAtLeast(0)
      pieces += Piece(sheet.texture, code, left, top, right, bottom, x, y)
    }
    found["letters"] = Cells(pieces, CombatGauges.LETTERS, LETTER_COUNT / CombatGauges.LETTERS, CombatGauges.LETTER_WIDTH, CombatGauges.LETTER_HEIGHT)
    found["wide"] = RoadNumbers(wide)
  }

  /** The outlines of the areas to look at that the radar has now, in pixels of the map. */
  private fun areas(m: GuestMemory, radar: Int) {
    val pictures = textures ?: return
    val used = m.i32(radar + RADAR_AREAS_USED)
    val corners = ArrayList<Float>()
    for (i in 0 until RADAR_AREA_COUNT) {
      val area = radar + RADAR_AREAS + i * RADAR_AREA_SIZE
      val points = m.pointer(area + 4)
      if (used ushr i and 1 == 0 || points == 0) continue
      for (k in 0 until m.i32(area + 8).coerceIn(0, AREA_CORNERS)) {
        corners += i.toFloat()
        corners += m.f32(points + k * 8) / MAP_PIXEL
        corners += m.f32(points + k * 8 + 4) / MAP_PIXEL
      }
    }
    val now = corners.hashCode() or 1
    if (now == outlined) return
    outlined = now
    // With some that are nowhere, for the numbers go to the page four at a time.
    do repeat(3) { corners += -1f } while (corners.size % 4 != 0)
    textures = pictures + ("areas" to RoadNumbers(corners.toFloatArray()))
  }

  /** Which part of the map the mission goes to: left, top, right and bottom in pixels of a map of 256. */
  private class GroundOf(private val map: GuestTexture) : GuestPicture {
    override fun image(name: String): RwImage {
      val image = dimmed(map.image(name))
      var left = image.width
      var top = image.height
      var right = 0
      var bottom = 0
      for ((i, pixel) in image.pixels.withIndex()) {
        if (pixel ushr 24 < 0x40) continue
        left = min(left, i % image.width)
        right = maxOf(right, i % image.width + 1)
        top = min(top, i / image.width)
        bottom = maxOf(bottom, i / image.width + 1)
      }
      val k = 256f / image.width
      val sides = if (right > left && bottom > top) floatArrayOf(left * k, top * k, right * k, bottom * k) else floatArrayOf(0f, 0f, 256f, 256f)
      return RoadNumbers(sides).image(name)
    }
  }

  internal companion object {
    /** The game's own world, with the lists of all soldiers and vehicles. */
    const val WORLD = 0x495774
    const val PLAYER = 0x444748

    /** What the gauges show. */
    const val DISPLAY = 0x438ac4

    /** What he gets for shooting well. */
    const val BOOST = 0x438d2c
    const val GOALS = 0x4447d4

    /** The lists of what the disc says about each kind. */
    const val SOLDIER_KINDS = 0x445310
    const val VEHICLE_KINDS = 0x445338

    /** Whether the game shows this weapon of this kind of soldier. */
    const val WEAPON_SHOWN = 0x493b0c
    const val FONT = 0x46232c
    const val FONT_KIND = 0x53746e46 // FntS

    /** Of the display. */
    const val DISPLAY_MENU = 0x490
    const val DISPLAY_PAUSED = 0x498
    const val DISPLAY_ON = 0x588
    const val DISPLAY_OPEN = 0x5bc // a bit for each gauge that shows
    const val DISPLAY_GAUGES = 0x5c0
    const val OPEN_MAP = 0x40

    /** Which vehicle of the display's list he is in, and its weapon. */
    const val CAR = 0x5d4
    const val CAR_WEAPON = 0x5d8
    const val CAR_ROUNDS = 0x5dc

    /** Of the gauges. */
    const val WEAPON_GAUGE = 0x14
    const val NAMES = 0x2c
    const val EFFORT = 0x30
    const val RADAR = 0x40

    /** Of the radar. */
    const val RADAR_CLASS = 0x3f38e8
    const val RADAR_MAP = 0xc
    const val RADAR_SIGNS = 0x24
    const val RADAR_GATES = 0x60
    const val RADAR_TURNED = 0x88
    const val RADAR_MIDDLE = 0x1fc
    const val RADAR_REACH = 0x254
    const val RADAR_MARKS = 0x264
    const val RADAR_MARK_SIZE = 0x20
    const val RADAR_MARK_COUNT = 32
    const val RADAR_MARKS_USED = 0x664
    const val RADAR_AREAS = 0x668
    const val RADAR_AREA_SIZE = 0x10
    const val RADAR_AREA_COUNT = 10
    const val RADAR_AREAS_USED = 0x708
    private const val AREA_CORNERS = 48

    /** In metres. */
    private const val MAP_PIXEL = 4f

    /** In sixteenths of a pixel. */
    private const val MAP_END = 256 * 16 - 1

    /** Of a player. */
    const val SOLDIER = 0x38
    const val RIDES = 0x40
    const val PLAYED = 0x5c
    const val PLAYER_FLAGS = 0x60
    const val SIDE = 0x64
    const val REWARD = 0x13c

    /** Of a soldier. */
    const val SOLDIER_HEALTH = 0xd0
    const val SOLDIER_KIND = 0x14c
    const val SOLDIER_POSE = 0x154
    const val SOLDIER_WEAPON = 0x174
    const val SOLDIER_WEAPONS = 0x188
    const val SOLDIER_STATE = 0x36c
    const val SOLDIER_FADE = 0x374
    const val SOLDIER_CAPACITY = 0x3e8
    const val KIND_KIT = 0x80
    private const val KITS = 5

    /** Of a vehicle, and of one of its seats. The display has only those with the bit in their flags. */
    const val FRAME = 0x54
    const val VEHICLE_FLAGS = 0x7c
    const val VEHICLE_LISTED = 0x10
    const val VEHICLE_HEALTH = 0x94
    const val VEHICLE_SEATS = 0xb4
    const val VEHICLE_KIND = 0xfc
    const val VEHICLE_SHOWN = 0x210
    const val VEHICLE_FADE = 0x214
    const val SEAT_PLAYER = 0x120
    const val SEAT_SOLDIER = 0x124
    const val KIND_NAME = 0xc
    const val KIND_TYPE = 0x28
    private const val MOST_TYPES = 15
    private const val FIXED_GUN = 13

    /** How far a list is followed at most. The largest battles have about half as many. */
    private const val MOST_LISTED = 64
    private const val MOST_GOALS = 15
    private const val MOST_LETTERS = 95

    /** In the order of the page's colours. */
    private const val FRIENDS = 0
    private const val FOES = 1
    private const val NOBODYS = 2
    private const val CHOSEN = 3

    /** The game's pictures. */
    const val PICTURE_CLASS = 0x3f6198
    const val PICTURES_AT = 0xa0
    private const val PICTURE_COUNT = 3000
    private const val PART_SIZE = 0x2c
    private const val PICTURES = 64 // of weapons
    private const val LETTER_COUNT = 224
    private const val VEHICLE_SIGNS = 16
    private const val GATE_SIGNS = 10

    /** The other signs, by the page's numbers for them. */
    private val SIGNS = mapOf(
      "Symbols/Kiticon_assault" to 0, "Symbols/Kiticon_engineer" to 1, "Symbols/Kiticon_sniper" to 2, "Symbols/Kiticon_specops" to 3,
      "Symbols/Kiticon_support" to 4, "Hud/Stand" to 5, "Hud/Crouch" to 6, "Hud/Prone" to 7, "Hud/Swim" to 8, "Hud/vehiclecirclefill" to 32,
      "Hud/vehiclecircle" to 33, "hud/multiply_x.tga" to 34, "Hud/2" to 36, "Hud/3" to 37, "Hud/4" to 38, "Hud/5" to 39, "Hud/6" to 40,
      "Hud/7" to 41, "Hud/8" to 42, "Hud/9" to 43,
    )
    private val WEDGES = List(7) { "Hud/Battleometer/task$it" }
    private val BAND = listOf("Pause_Composite7.tga", "Pause_Composite9.tga")

    /** Where the map has yellow and black stripes the mission does not go. They stay, but much darker, so that the ground stands out. */
    private fun dimmed(map: RwImage) = RwImage(
      map.name, map.width, map.height,
      IntArray(map.pixels.size) {
        val pixel = map.pixels[it]
        val red = pixel ushr 16 and 255
        val green = pixel ushr 8 and 255
        val blue = pixel and 255
        if (red + green + blue < 30) 0 else if (red > blue + 40 && green > blue + 40) 0x20ffff00 else pixel
      },
    )
  }
}
