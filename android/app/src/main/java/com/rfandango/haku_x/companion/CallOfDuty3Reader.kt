// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/CallOfDuty3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses, the form of the
// pictures and how to find them are those of the disc for the Xbox.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Call of Duty 3: the compass, or the map in its place, the goals, the weapons, the grenades, and how he stands. The compass has
 * lists of what it shows, with the places on it that the game has worked out for this frame, and the page takes those: it cannot
 * know more than the compass does.
 */
internal class CallOfDuty3Reader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set

  /** Where the texture of the map that [textures] has is, and an edge of the land on it. */
  private var mapped = 0 to 0

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val gauges = m.pointer(GAUGES)
    val moment = m.pointer(MOMENT)
    val player = m.pointer(m.pointer(PLAYER) + 4)
    if (gauges == 0 || moment == 0 || player == 0) return false
    val compass = m.pointer(gauges + COMPASS)
    val state = moment + STATE
    if (compass == 0 || m.i32(compass) != COMPASS_CLASS || m.u8(FILM) != 0) return false
    if (m.i32(TIME) < STARTS || m.i32(state + HEALTH) <= 0) return false

    pictures(m)
    compass(m, f, gauges, compass)
    val seated = m.i32(state + FLAGS) and FLAG_SEATED != 0
    for (field in arrayOf(Field.Clip, Field.Reserve, Field.Grenades, Field.Special)) f[field] = -1
    if (seated) {
      if (m.i32(state + SEAT) == SEAT_OF_TANK) tank(m, f, gauges, player)
    } else {
      weapons(m, f, gauges)
      val pose = m.i32(state + POSE_FLAGS)
      f[Field.Pose] = if (pose and 1 != 0) 3 else if (pose and 2 != 0) 2 else 1
    }
    f[Field.Weapons] = if (seated) 0 else otherWeapon(m, state, f[Field.Held])
    val goals = goals(m)
    f.lines = listOf(name(m, f[Field.Held]), name(m, f[Field.Weapons])) + goals.map { it.text }
    f[Field.Words] = f.lines.hashCode() or 1
    goals.forEachIndexed { i, goal -> f[Field.PrimaryDone] = f[Field.PrimaryDone] or (goal.look shl i * 2) }
    return true
  }

  // ---- The compass ----

  private fun compass(m: GuestMemory, f: GamePanelFrame, gauges: Int, compass: Int) {
    val turned = m.f32(compass + TURNED)
    // It fades when he stands still for ten seconds. The dial stays on the page then, and what is on it goes, as in the game.
    val there = m.u8(compass + SHOWN) != 0 && m.u8(compass + AWAY) == 0
    val byMap = m.i32(DRIVES_BY_MAP) == 1
    val roads = there && byMap && roads(m, f, m.pointer(gauges + DRIVE_MAP))
    if (!roads && (!there || byMap || !(abs(turned) < 10000))) return
    if (!roads) {
      f[Field.Radar] = 1
      f[Field.Facing] = (turned * 10).roundToInt().mod(3600)
    }
    val glass = m.pointer(compass + GLASS)
    val list = Marks(m, f, compass, m.f32(glass + SPRITE_X), m.f32(glass + SPRITE_Y), m.f32(compass + SOLID), m.f32(HEADING))
    list.goals()
    if (m.i32(FOES_SHOWN) == 1) list.others(FOES, FOE_SIZE, FOE_COUNT) { if (it and 2 != 0) DutyGauges.FOE else null }
    list.others(TANKS, MARK_SIZE, TANK_COUNT) { if (it and 2 != 0) DutyGauges.FOE_TANK else DutyGauges.FRIEND_TANK }
    // On the map the game has no friends, only him.
    if (!roads) list.others(FRIENDS, MARK_SIZE, FRIEND_COUNT) { DutyGauges.FRIEND }
  }

  private class Marks(
    private val m: GuestMemory, private val f: GamePanelFrame, private val compass: Int, private val x: Float, private val y: Float,
    private val solid: Float, private val heading: Float,
  ) {
    private fun put(mark: Int, whole: Boolean, look: Int) {
      val right = m.f32(mark) - x
      val down = m.f32(mark + 4) - y
      val seen = m.f32(mark + 8) * solid
      if (!(abs(right) < 100 && abs(down) < 100 && seen > 0) || f[Field.Nearby] >= DutyGauges.MARKS) return
      val at = Field.Points.ordinal + f[Field.Nearby]++ * 2
      f.values[at] = GamePanelFrame.point(right * 16, down * 16)
      // The game does not fade foes: they are there or not.
      f.values[at + 1] = look or ((if (whole) 15 else (min(seen, 1f) * 15).toInt()) shl 4)
    }

    fun goals() {
      for (i in 0 until GOAL_MARK_COUNT) {
        val mark = compass + GOAL_MARKS + i * GOAL_MARK_SIZE
        if (m.u8(mark + MARK_SHOWN) == 0) continue
        var look = if (m.u8(mark + 0x19) != 0) DutyGauges.GOAL_ABOVE else if (m.u8(mark + 0x1a) != 0) DutyGauges.GOAL_BELOW else DutyGauges.GOAL
        // A ring around a new goal grows and fades again and again.
        val ring = m.f32(mark + 0x10)
        val wide = m.f32(mark + 0x14)
        if (m.u8(mark + 0x18) != 0 && ring > 0 && wide > 0 && wide < 10) {
          look = look or ((min(ring, 1f) * 15).toInt() shl 8) or ((wide * 100).toInt() shl 16)
        }
        put(mark, false, look)
      }
    }

    /** One of the lists of what turns where it looks. [kind] tells by the flags of one what it is. */
    fun others(list: Int, size: Int, count: Int, kind: (Int) -> Int?) {
      for (i in 0 until count) {
        val mark = compass + list + i * size
        if (m.u8(mark + MARK_SHOWN) == 0) continue
        val flags = m.i32(mark + 0x20)
        val look = kind(flags) ?: continue
        val turned = heading - m.f32(mark + 0x14)
        val turns = abs(turned) < 1000 && !(list == FRIENDS && flags and 0x20 != 0)
        put(mark, list == FOES, look or if (turns) turned.roundToInt().mod(360) shl 16 else 0)
      }
    }
  }

  /**
   * Three missions have a map of the roads, which takes the place of the compass while he drives. It is one picture of the whole
   * mission, of which the game shows a part around him, turned so that ahead is up.
   */
  private fun roads(m: GuestMemory, f: GamePanelFrame, map: Int): Boolean {
    if (map == 0 || m.i32(map) != DRIVE_MAP_CLASS || m.u8(map + SHOWN) == 0) return false
    val texture = texture(m, m.pointer(map + 8))
    val left = m.f32(map + 0x2c)
    val right = m.f32(map + 0x34)
    val top = m.f32(map + 0x3c)
    val bottom = m.f32(map + 0x40)
    val turned = m.f32(map + 0x50)
    if (texture == 0 || !(left >= 0 && left < right && right <= 1 && top >= 0 && top < bottom && bottom <= 1)) return false
    if (!(abs(turned) < 100)) return false
    val these = texture to m.i32(map + 0x18)
    if (these != mapped) {
      mapped = these
      GuestTexture.read(m, texture)?.let { textures = textures.orEmpty() + ("map" to it) }
    }
    f[Field.Radar] = DutyGauges.BY_MAP
    f[Field.East] = ((left + right) / 2 * DutyGauges.MAP).roundToInt()
    f[Field.North] = ((top + bottom) / 2 * DutyGauges.MAP).roundToInt()
    f[Field.Facing] = (turned * 1800 / PI.toFloat()).roundToInt().mod(3600)
    return true
  }

  // ---- The weapons ----

  /** An object in the game's world, by a number with its place in this list and a count of those that had it before. */
  private fun thing(m: GuestMemory, number: Int): Int {
    val place = number and 0xfff
    return if (place < THING_COUNT && m.i32(THINGS + place * 8 + 4) == number ushr 12) m.pointer(THINGS + place * 8) else 0
  }

  /** What the disc says about a weapon. */
  private fun kind(m: GuestMemory, weapon: Int) = m.pointer(m.pointer(WEAPONS) + weapon * 4)

  private fun name(m: GuestMemory, weapon: Int) = if (weapon == 0) "" else letters(m, m.pointer(WEAPON_NAMES + weapon * WEAPON_NAME))

  private fun weapons(m: GuestMemory, f: GamePanelFrame, gauges: Int) {
    val hands = thing(m, m.i32(m.pointer(MOMENT) + IN_HAND))
    val weapon = if (hands == 0) 0 else m.u8(hands + 3)
    if (weapon != 0 && weapon <= m.i32(WEAPON_COUNT)) f[Field.Held] = weapon
    val kind = if (f[Field.Held] == 0) 0 else kind(m, f[Field.Held])
    val rounds = m.pointer(gauges + ROUNDS)
    if (kind != 0 && rounds != 0 && m.u8(rounds + SHOWN) != 0 && m.u8(rounds + 0x1c) == 0) {
      // The game leaves the numbers of the last gun while he throws something or looks through his glasses.
      if (m.i32(kind + KIND_USE) != 1 && m.i32(kind + KIND_SLOT) != 7) {
        f[Field.Clip] = m.i32(rounds + 0x14).coerceIn(-1, 999)
        f[Field.Reserve] = m.i32(rounds + 0x18).coerceIn(-1, 999)
        f[Field.Magazine] = m.i32(kind + KIND_MAGAZINE).coerceIn(0, 999)
      }
    }
    val grenades = m.pointer(gauges + GRENADES)
    if (grenades != 0 && m.u8(grenades + SHOWN) != 0 && m.u8(grenades + 0x24) == 0) {
      f[Field.Grenades] = m.i32(grenades + 0x1c).coerceIn(0, 999)
      f[Field.Special] = m.i32(grenades + 0x20).coerceIn(0, 999)
      f[Field.Kit] = if (m.i32(grenades + 0x28) == 1) 1 else 0
    }
  }

  /** The other gun that he carries, or 0. */
  private fun otherWeapon(m: GuestMemory, state: Int, inHand: Int) = (1..m.i32(WEAPON_COUNT).coerceIn(0, 63)).firstOrNull {
    if (it == inHand || m.i32(state + CARRIED + it / 32 * 4) ushr it % 32 and 1 == 0) return@firstOrNull false
    val kind = kind(m, it)
    kind != 0 && m.i32(kind + KIND_USE) == 0 && m.i32(kind + KIND_SLOT) == 1
  } ?: 0

  private fun tank(m: GuestMemory, f: GamePanelFrame, gauges: Int, player: Int) {
    val gauge = m.pointer(gauges + TANK)
    val tank = thing(m, m.i32(player + PLAYER_VEHICLE))
    if (gauge == 0 || tank == 0 || m.u8(gauge + SHOWN) == 0 || m.i32(tank + 0x20c) == 0) return
    val whole = m.i32(tank + 0x2fc)
    if (whole <= 0) return
    f[Field.Vehicle] = 1
    f[Field.Condition] = (m.i32(tank + 0x2f8).toFloat() / whole).coerceIn(0f, 1f).times(1000).toInt()
  }

  // ---- The goals ----

  private class Goal(val text: String, val look: Int)

  /** The goals in the order of the game's list. One that is a part of the goal before it starts with a tab. */
  private fun goals(m: GuestMemory): List<Goal> {
    val all = ArrayList<Goal>()
    for (i in 0 until FIRST_PART) {
      var goal = GOALS + i * GOAL_SIZE
      if (m.i32(goal) !in 3..5 && m.i32(goal) != 1) continue
      var n = 0
      while (goal != 0 && n < GOAL_COUNT) {
        val text = letters(m, goal + GOAL_TEXT)
        val look = when (m.i32(goal)) {
          3 -> DutyGauges.DONE
          4 -> 1
          5 -> 3
          else -> 0
        }
        if (text.isNotEmpty()) all += Goal(if (n > 0) "\t" + text else text, look)
        goal = m.pointer(goal + GOAL_NEXT)
        n++
      }
    }
    // There is no room for more, and the last ones are the new ones.
    return all.takeLast(MOST_GOALS)
  }

  private fun letters(m: GuestMemory, at: Int) = buildString {
    if (at == 0) return@buildString
    for (i in 0 until MOST_LETTERS) {
      val code = m.u8(at + i)
      if (code == 0) break
      append(if (code < 0x20) ' ' else code.toChar())
    }
  }.trimEnd()

  // ---- The pictures ----

  /** What Direct3D has for the picture that a part of the display is drawn with. */
  private fun texture(m: GuestMemory, sprite: Int): Int {
    val record = m.pointer(m.pointer(m.pointer(sprite + 0x20)) + 0x64)
    return if (sprite == 0 || record == 0) 0 else record + RECORD_TEXTURE
  }

  /** All pictures of the display but the map are in one pack that stays, with both fonts. */
  private fun pictures(m: GuestMemory) {
    if (textures != null) return
    val title = m.pointer(TITLE_FONT)
    val small = m.pointer(LETTER_FONT)
    val pack = m.pointer(m.pointer(title + 4) + RECORD_PACK)
    if (title == 0 || small == 0 || pack == 0) return
    val list = (pack until pack + 0x200 step 4).firstOrNull { m.i32(it) == LIST_OF_TEXTURES } ?: return
    val first = m.pointer(list + 0xc)
    val count = m.i32(list + 0x10)
    if (first == 0 || count !in 1..400) return
    val records = HashMap<String, Int>()
    for (i in 0 until count) {
      val record = m.pointer(first + i * 12 + 4)
      if (record != 0) records[m.text(m.pointer(record + RECORD_NAME) + 4, 0x1c)] = record
    }
    fun picture(name: String) = records[name]?.let { GuestTexture.read(m, it + RECORD_TEXTURE) }
    fun sheet(names: List<String>, width: Int, height: Int): GuestPicture? {
      val cells = names.map { picture(it) ?: return null }
      return GuestPicture { name -> cells(name, cells.map { it.image(name) }, width, height) }
    }
    val found = HashMap<String, GuestPicture>()
    for ((name, of) in SINGLE) found[name] = picture(of) ?: return
    found["marks"] = sheet(MARKS, 32, 32) ?: return
    found["poses"] = sheet(POSES, 64, 64) ?: return
    found["grenades"] = sheet(GRENADE_KINDS, 64, 64) ?: return
    found["boxes"] = sheet(BOXES, 16, 16) ?: return
    for ((name, font) in listOf("title" to title, "letters" to small)) {
      val texture = GuestTexture.read(m, m.pointer(font + 4) + RECORD_TEXTURE) ?: return
      found[name] = GuestPicture { ink(texture.image(it)) }
      val letters = m.pointer(font + 8)
      if (letters == 0) return
      found[name + "At"] = RoadNumbers(FloatArray(LETTER_COUNT * 7) { Float.fromBits(m.i32(letters + it * 4)) })
    }
    textures = found
  }

  /** Letters without their shadow, to be drawn in any colour. */
  private fun ink(image: RwImage) = RwImage(
    image.name, image.width, image.height,
    IntArray(image.pixels.size) { image.pixels[it].let { p -> (p ushr 24) * (p ushr 8 and 255) / 255 shl 24 or 0xffffff } },
  )

  private fun cells(name: String, images: List<RwImage>, width: Int, height: Int): RwImage {
    val row = images.size * width
    val pixels = IntArray(row * height)
    for ((i, image) in images.withIndex()) {
      val x = i * width + (width - image.width) / 2
      val y = (height - image.height) / 2
      for (line in 0 until image.height) image.pixels.copyInto(pixels, (y + line) * row + x, line * image.width, (line + 1) * image.width)
    }
    return RwImage(name, row, height, pixels)
  }

  internal companion object {
    /** The objects that draw the gauges. Each has first its class, which is a table of functions, and then whether it is there. */
    const val GAUGES = 0xa4ee34
    const val COMPASS = 4
    const val DRIVE_MAP = 8
    const val ROUNDS = 0x14
    const val TANK = 0x20
    const val GRENADES = 0x28
    const val SHOWN = 4

    /** The game draws none of its gauges while this is set. */
    const val FILM = 0xa4ee63

    /** The last state of the game's world that has come to the display, with his own in it. */
    const val MOMENT = 0xa716d0
    const val IN_HAND = 0x90
    const val STATE = 0x10

    /**
     * Of the mission, in milliseconds. It runs for a second behind the picture that is there while it loads, and only then does
     * its first film begin.
     */
    const val TIME = 0xa132e4
    const val STARTS = 2000
    const val PLAYER = 0xa62948
    const val PLAYER_VEHICLE = 0x1b0

    /** Where he looks, in degrees counterclockwise. */
    const val HEADING = 0xa72874

    /** Of his state. */
    const val POSE_FLAGS = 0x2c
    const val FLAGS = 0xd0
    const val HEALTH = 0x110
    const val CARRIED = 0x400
    const val SEAT = 0x4f8
    const val FLAG_SEATED = 0x100000
    const val SEAT_OF_TANK = 2

    const val THINGS = 0xa164c8
    const val THING_COUNT = 0x540

    const val WEAPONS = 0xa62104
    const val WEAPON_COUNT = 0xa620fc
    const val WEAPON_NAMES = 0xa768bc
    const val WEAPON_NAME = 0xc4
    const val KIND_USE = 0xac
    const val KIND_SLOT = 0xb4
    const val KIND_MAGAZINE = 0x5c4

    /** The compass, and its lists. In each entry come the place, how solid it is and whether it shows. */
    const val COMPASS_CLASS = 0x86fab0
    const val DRIVE_MAP_CLASS = 0x86f0d8
    const val GLASS = 0x80
    const val TURNED = 0x88
    const val AWAY = 0x8c
    const val SOLID = 0x1508
    const val FOES_SHOWN = 0xa0997c
    const val DRIVES_BY_MAP = 0xa09a9c
    const val SPRITE_X = 0x14
    const val SPRITE_Y = 0x18
    const val MARK_SHOWN = 0xc
    const val MARK_SIZE = 0x24
    const val FRIENDS = 0x90
    const val FRIEND_COUNT = 32
    const val FOES = 0x510
    const val FOE_SIZE = 0x28
    const val FOE_COUNT = 32
    const val TANKS = 0xd94
    const val TANK_COUNT = 25
    const val GOAL_MARKS = 0x1118
    const val GOAL_MARK_SIZE = 0x1c
    const val GOAL_MARK_COUNT = 36

    /** The goals. Those from the first part on are parts of the others. */
    const val GOALS = 0xa72d9c
    const val GOAL_SIZE = 0xa4
    const val GOAL_COUNT = 36
    const val FIRST_PART = 16
    const val GOAL_NEXT = 0x1c
    const val GOAL_TEXT = 0x24
    private const val MOST_GOALS = 12
    private const val MOST_LETTERS = 95

    /** The fonts. For each letter from the blank on: its place on the sheet, its size, where it is put, and how far the pen goes. */
    const val TITLE_FONT = 0xa4ee24
    const val LETTER_FONT = 0xa4ee2c
    const val LETTER_COUNT = 224

    /** What the game keeps for a picture, and the pack that it is in. */
    const val RECORD_PACK = 8
    const val RECORD_NAME = 0x10
    const val RECORD_TEXTURE = 0x2c
    const val LIST_OF_TEXTURES = 0x584554 // TEX

    private val SINGLE = listOf("dial" to "compassface", "glass" to "compasshighlight", "plate" to "ammocounterback")

    /** In the order of the page's marks, and the ring at the end. */
    private val MARKS = listOf(
      "i_guy_good_c", "i_guy_bad_c", "i_tank_friend_c", "i_tank_enemy_c", "i_objective_c", "i_objective_c_up", "i_objective_c_down",
      "i_objective_c_ring",
    )
    private val POSES = listOf("stance_stand", "stance_crouch", "stance_prone")

    /** Of the two sides, and with smoke. */
    private val GRENADE_KINDS = listOf("hud_us_grenade", "hud_steilhandgrenate", "hud_smokegrenade")
    private val BOXES = listOf("checkbox_clear", "checkbox_checked", "checkbox_fail")
  }
}
