// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/UltimateAlliance.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of
// the Xbox version.

package com.rfandango.haku_x.companion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Marvel: Ultimate Alliance. [Field.Points] has the values of each of the team's four places, in the order of [Hero] and of the
 * directional buttons that choose them: up, right, left, down. A place without a hero has the level 0. Then come the powers on the
 * four buttons of the one the first player leads ([Field.Selected]), [Field.Goals] goals, and [Field.Nearby] marks of the map.
 */
internal class AllianceReader : GameReader {
  /** The level has the points for powers above its lowest 8 bits, and the gauges of health and energy have the most in their lower half. */
  enum class Hero { Level, Health, Energy, ToNext, Progress, Gauges, Colour }

  /** What the game's map marks. Of the first two it shows at the rim where they are, however far away. */
  enum class Mark { Goal, Person, Door, Shield, Case }

  /** One of the team: what is in the level, and what the game saves of the hero. */
  private class Member(val actor: Int, val hero: Int)

  private class Goal(val title: Int, val state: Int, val kind: Int)

  override var textures: Map<String, GuestPicture>? = null
    private set

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    if (m.i32(DISPLAY_STATE) and (SHOWN or IN_MENU) != SHOWN) return false
    val members = arrayOfNulls<Member>(TEAM_SIZE)
    f[Field.Selected] = -1
    for (i in 0 until TEAM_SIZE) {
      if (m.i32(TEAM + i * 4) == 0) continue
      val member = member(m, i) ?: return false
      members[i] = member
      if (!hero(m, i, member, f)) return false
      // The one of the first player, or else of the first who has one.
      val leaders = f.values[Field.Points.ordinal + i * Hero.entries.size + Hero.Gauges.ordinal] and LED * 15
      if (leaders and LED != 0 || leaders != 0 && f[Field.Selected] < 0) f[Field.Selected] = i
    }
    val led = members.getOrNull(f[Field.Selected]) ?: return false
    val belongings = m.pointer(BELONGINGS)
    f[Field.Money] = if (belongings == 0) 0 else m.i32(belongings + COINS)
    if (f[Field.Money] !in 0..99999999) return false
    powers(m, led, f)

    val east = m.f32(PLAYER_PLACE)
    val north = m.f32(PLAYER_PLACE + 4)
    if (!(abs(east) < 1e6f && abs(north) < 1e6f)) return false
    f[Field.East] = east.roundToInt()
    f[Field.North] = north.roundToInt()
    // The game counts from the east to the north.
    val angle = m.f32(led.actor + 0x34)
    if (abs(angle) < 100) f[Field.Facing] = (90 - angle * 180 / PI.toFloat()).roundToInt().mod(360)
    marks(m, f)

    val goals = goals(m)
    f[Field.Goals] = goals.size
    for ((i, goal) in goals.withIndex()) {
      val most = m.u8(goal.title + GOAL_KIND) and HOW_MANY
      f.values[Field.Points.ordinal + GOALS_AT + i] = most or (goal.state and HOW_MANY shl 8) or if (goal.kind and EXTRA != 0) GOAL_EXTRA else 0
    }
    val talents = members.map { if (it == null) emptyList() else talents(m, it.hero) }
    f.lines = lines(m, members, talents, goals)
    f[Field.Words] = f.lines.hashCode() or 1
    pictures(m, members, talents)
    return true
  }

  // ---- How the game keeps things ----

  /** The object with a number, or 0 when it is gone. The lower bits are its place, and the rest counts who has had it. */
  private fun entity(m: GuestMemory, number: Int): Int {
    val place = number and m.i32(WORLD + 0xc34)
    if (number == 0 || place !in 0 until MOST_ENTITIES || m.i32(WORLD + 0x834 + place * 4) != number ||
      m.i32(WORLD + 0x810 + place / 32 * 4) ushr place % 32 and 1 == 0) return 0
    return m.pointer(WORLD + 4 + place * 4)
  }

  /** A text of the game in one line. It has the letters of Western Europe. */
  private fun words(m: GuestMemory, at: Int, most: Int): String = buildString {
    if (at != 0) for (i in 0 until most) {
      val c = m.u8(at + i)
      if (c == 0) break
      append(if (c < 0x20) ' ' else c.toChar())
    }
  }

  /**
   * Finds something in one of the game's sorted trees, or gives -1. A tree starts with the number of its root. From 8 on it has the
   * branches, all of one size: the number of the parent, of the first one before it, of the first one after it, and then the key.
   * [order] says for the address of a key whether the one looked for comes before it (less than 0) or after it.
   */
  private inline fun find(m: GuestMemory, tree: Int, size: Int, most: Int, order: (Int) -> Int): Int {
    var at = m.i32(tree) // a number beyond the last one means that there is none
    for (depth in 0 until 32) {
      if (at !in 0 until most) return -1
      val branch = tree + 8 + at * size
      val way = order(branch + 12)
      if (way == 0) return at
      at = m.i32(branch + if (way < 0) 4 else 8)
    }
    return -1
  }

  /** One attribute of an element of the game's own data files, which stay in memory as they were read. */
  private fun attribute(m: GuestMemory, element: Int, name: String, most: Int): String {
    if (element == 0) return ""
    for (i in 0 until min(m.u16(element + 12), 24)) {
      val pair = element + 16 + i * 8
      if (m.text(m.i32(pair), name)) return words(m, m.i32(pair + 4), most)
    }
    return ""
  }

  // ---- The team ----

  private fun member(m: GuestMemory, place: Int): Member? {
    val actor = entity(m, m.i32(TEAM + place * 4))
    val hero = if (actor != 0 && m.i32(actor) == ACTOR) m.pointer(actor + HERO) else 0
    return if (hero == 0) null else Member(actor, hero)
  }

  /** Two numbers of 16 bits in one, rounded up as the game shows them, or -1 when they cannot be what is left and the most. */
  private fun gauge(now: Float, most: Float): Int =
    if (!(most >= 1 && most < 30000 && now >= 0 && now <= most + 1)) -1
    else ceil(min(now, most)).toInt() shl 16 or most.roundToInt()

  private fun percent(part: Float) = if (part >= .005f) max((min(part, 1f) * 100).toInt(), 1) else 0

  private fun hero(m: GuestMemory, place: Int, member: Member, f: GamePanelFrame): Boolean {
    val actor = member.actor
    val hero = member.hero
    val numbers = m.pointer(hero + 0x120)
    if (numbers == 0) return false
    val level = m.u8(hero + 0x14)
    val health = gauge(max(m.f32(actor + 0x264), 0f), m.f32(actor + 0x26c))
    val energy = gauge(m.f32(actor + ENERGY), m.f32(actor + 0x288))
    if (level !in 1..MOST_LEVEL || health < 0 || energy < 0) return false
    fun put(what: Hero, value: Int) {
      f.values[Field.Points.ordinal + place * Hero.entries.size + what.ordinal] = value
    }
    put(Hero.Level, level or (m.i32(hero).coerceIn(0, MOST_LEVEL) shl 8))
    put(Hero.Health, health)
    put(Hero.Energy, energy)
    val experience = m.i32(numbers + 0x3c)
    val from = m.i32(LEVELS + level * 4)
    val to = m.i32(LEVELS + (level + 1) * 4)
    if (level < MOST_LEVEL && experience >= 0 && from >= 0 && to > from) {
      put(Hero.ToNext, max(to - experience, 0))
      put(Hero.Progress, ((experience - from).coerceIn(0, to - from) * 1000L / (to - from)).toInt())
    }
    put(Hero.Colour, (0 until 3).fold(0) { colour, i ->
      val light = m.f32(numbers + 0x10 + i * 4)
      colour shl 8 or if (light > 0) (min(light, 1f) * 255).toInt() else 0
    })
    var state = if (health ushr 16 == 0) DOWN else 0
    for (i in 0 until PLAYERS) if (m.i32(LEADERS + i * 4) == m.i32(TEAM + place * 4)) state = state or (LED shl i)
    put(Hero.Gauges, percent(m.f32(actor + MOMENTUM)) or (percent(m.u8(numbers + 0x48) / OWN_FULL) shl 8) or state)
    return true
  }

  // ---- The powers ----

  /** The game's record of a talent, by the number that a hero has it under, or 0. */
  private fun talent(m: GuestMemory, number: Int): Int {
    val at = find(m, TALENT_TREE, 16, 187) { number.compareTo(m.i32(it)) }
    val name = if (at < 0) 0 else m.i32(TALENT_TREE + 0xbe4 + at * 4)
    val place = name and m.i32(TALENT_MASK)
    return if (name == 0 || place !in 0 until 0xa0 || m.i32(TALENT_IDS + place * 4) != name) 0 else TALENTS + place * 0x2c
  }

  /**
   * The talents on the four buttons of a hero, or 0 for a button that has none yet. A button has the name of a power, and the hero
   * has learned the talent with that power.
   */
  private fun talents(m: GuestMemory, hero: Int): List<Int> {
    val wanted = List(POWER_COUNT) { m.text(hero + BUTTONS + it * BUTTON_SIZE, BUTTON_SIZE) }
    val found = IntArray(POWER_COUNT)
    for (i in 0 until m.i32(hero + 0x11c).coerceIn(0, 32)) {
      val row = hero + 0x1c + i * 8
      val talent = if (m.s16(row + 2) > 0) talent(m, m.u16(row)) else 0
      val power = if (talent == 0) "" else m.text(talent + TALENT_POWER, 16)
      if (power.isNotEmpty()) for (k in found.indices) if (wanted[k] == power) found[k] = talent
    }
    return found.asList()
  }

  /** The energy that a power takes, or 0 when the game has no such value for the hero. */
  private fun cost(m: GuestMemory, hero: Int, talent: Int): Float {
    // Each talent's values have its name and an ending.
    val name = attribute(m, m.pointer(talent + TALENT_ELEMENT), "name", 24) + "_pwr"
    val at = find(m, VALUE_NAMES, 0x24, 300) { name.compareTo(m.text(it, 20)) }
    if (at < 0) return 0f
    // The key has the value in the upper half, and in the lower one the hero and which of two numbers it is.
    val wanted = m.u16(VALUE_IDS + at * 2) shl 16 or (m.u16(hero + HERO_CODE) shl 3)
    val number = find(m, VALUE_TREE, 16, 400) { wanted.compareTo(m.i32(it)) }
    return if (number < 0) 0f else m.f32(VALUES + number * 4).takeIf { it in 0f..10000f } ?: 0f
  }

  private fun powers(m: GuestMemory, member: Member, f: GamePanelFrame) {
    for ((i, talent) in talents(m, member.hero).withIndex()) {
      if (talent == 0) continue
      val xtreme = m.text(talent + TALENT_POWER, "team_xtreme")
      val cost = if (xtreme) 0f else cost(m, member.hero, talent)
      val ready = if (xtreme) m.f32(member.actor + MOMENTUM) >= 1 else m.f32(member.actor + ENERGY) >= cost
      // The game's menu has the nearest whole number, and of two the even one.
      f.values[Field.Points.ordinal + POWERS_AT + i] = POWER_THERE or (if (ready) POWER_READY else 0) or (round(cost).toInt() * POWER_COST)
    }
  }

  // ---- The goals ----

  /**
   * The goals that the game lists in its pause menu: those of this part of the act that are known and not reached yet, the ones that
   * must be met first.
   */
  private fun goals(m: GuestMemory): List<Goal> {
    val parts = List(m.i32(PARTS + 0x10).coerceIn(0, 4)) { m.i32(PARTS + it * 4) }
    val open = List(m.i32(GOAL_COUNT).coerceIn(0, 75)) { GOALS + it * GOAL_ROW }.mapNotNull { title ->
      val kind = m.u8(title + GOAL_KIND)
      val state = m.u8(GOAL_STATES + m.u8(title + GOAL_KIND - 1))
      if (kind and MISSION != 0 || state and (HIDDEN or DONE) != 0 || m.i32(title + 0x176) !in parts) null else Goal(title, state, kind)
    }
    return open.sortedBy { it.kind and EXTRA }.take(GOALS_SHOWN)
  }

  /** The place's name, those of the heroes and of their powers, and two lines for each goal. The game puts numbers in where some have %d. */
  private fun lines(m: GuestMemory, members: Array<Member?>, talents: List<List<Int>>, goals: List<Goal>): List<String> = buildList {
    add(words(m, LEVEL_NAME, 64))
    for (member in members) add(if (member == null) "" else words(m, member.hero + 0x1fe, 32).ifEmpty { words(m, member.hero + 0x1dd, 32) })
    for (own in talents) for (i in 0 until POWER_COUNT) {
      val talent = own.getOrElse(i) { 0 }
      add(if (talent == 0) "" else attribute(m, m.pointer(talent + TALENT_ELEMENT), "descname", 32))
    }
    for (goal in goals) {
      add(words(m, goal.title, GOAL_TEXT))
      var text = words(m, goal.title + GOAL_TEXT, 160)
      for (number in listOf(goal.state, m.u8(goal.title + GOAL_KIND))) text = text.replaceFirst("%d", "${number and HOW_MANY}")
      add(text)
    }
  }

  // ---- The map ----

  /** What the game marks an object with, by the rules of its own small map, or null for no mark. */
  private fun mark(m: GuestMemory, thing: Int): Mark? {
    val role = m.u8(thing + 0x242)
    return when {
      m.i32(thing + 4) and ON_MAP == 0 -> null
      role == 2 || role == 5 -> Mark.Goal
      role == 4 -> Mark.Person
      role == 9 || m.i32(thing) == WAY_OUT -> Mark.Door
      m.u8(thing + 0xcf) and 0x80 != 0 -> Mark.Shield
      m.u8(thing + 0xd0) and 2 != 0 -> Mark.Case
      else -> null
    }
  }

  private fun marks(m: GuestMemory, f: GamePanelFrame) {
    for (i in 0 until m.i32(MARK_COUNT).coerceIn(0, 32)) {
      val thing = entity(m, m.i32(MARKS + i * 4))
      val mark = (if (thing == 0) null else mark(m, thing)) ?: continue
      val east = m.f32(thing + 0x20)
      val north = m.f32(thing + 0x24)
      if (!(abs(east) < 8191 * STEP && abs(north) < 8191 * STEP)) continue
      if (mark > Mark.Person && AllianceMap.unexplored(m, east, north)) continue
      f.values[Field.Points.ordinal + MARKS_AT + f[Field.Nearby]++] =
        mark.ordinal shl 28 or ((east / STEP).roundToInt() and 0x3fff shl 14) or ((north / STEP).roundToInt() and 0x3fff)
    }
  }

  // ---- The game's pictures ----

  /** What each of the pictures was made of. */
  private val made = HashMap<String, Any>()

  private fun pictures(m: GuestMemory, members: Array<Member?>, talents: List<List<Int>>) {
    val found = HashMap(textures.orEmpty())
    fun make(name: String, of: Any, picture: () -> GuestPicture?) {
      if (made[name] == of) return
      found[name] = picture() ?: return
      made[name] = of
    }
    for (font in AlliancePictures.FONTS) make(font.name, font.name) { AlliancePictures.letters(m, font) }
    make("display", 0) { AlliancePictures.sheet(m, AlliancePictures.DISPLAY + 0x468) }
    for ((i, member) in members.withIndex()) {
      if (member == null) {
        for (name in listOf("face$i", "banner$i") + List(POWER_COUNT) { "power$i$it" }) if (made.remove(name) != null) found.remove(name)
        continue
      }
      // The game loads them some time after the level begins.
      val code = m.u16(member.hero + HERO_CODE)
      val face = AlliancePictures.face(m, i)
      make("face$i", listOf(code, face)) { AlliancePictures.picture(m, face) }
      val icons = AlliancePictures.icons(m, member.actor)
      make("banner$i", listOf(code, icons)) { AlliancePictures.banner(m, icons) }
      for ((k, talent) in talents[i].withIndex()) {
        val icon = if (talent == 0) null else attribute(m, m.pointer(talent + TALENT_ELEMENT), "icon", 3).toIntOrNull()
        if (icon != null) make("power$i$k", listOf(code, icons, icon)) { AlliancePictures.icon(m, icons, icon) }
      }
    }
    // The picture of the map has only what is explored, and goes with the numbers that say where it is.
    val level = AllianceMap.level(m)
    if (level != null && made["map"] != level) AllianceMap.copy(m)?.let {
      found["map"] = it.picture
      found["mapat"] = it.place
      made["map"] = level
    }
    if (found != textures.orEmpty()) textures = found
  }

  companion object {
    const val TEAM_SIZE = 4
    const val POWER_COUNT = 4
    const val GOALS_SHOWN = 8
    val POWERS_AT = TEAM_SIZE * Hero.entries.size
    val GOALS_AT = POWERS_AT + POWER_COUNT
    val MARKS_AT = GOALS_AT + GOALS_SHOWN

    // Of the gauges: the momentum in percent is in the lowest 8 bits, and a gauge of the hero's own in the next 8.
    const val DOWN = 1 shl 16
    const val LED = 1 shl 17 // times 1, 2, 4 or 8 for the player who leads the hero

    // Of a power, with the energy that it takes above the lowest 8 bits.
    const val POWER_THERE = 1
    const val POWER_READY = 2
    const val POWER_COST = 256

    /** Of a goal that need not be met. How many there are of it is in the lowest 8 bits, and how many are done in the next 8. */
    const val GOAL_EXTRA = 0x10000

    /** The places of the marks count in this many of the game's unit. */
    const val STEP = 4f

    // The lines of a reading.
    const val PLACE = 0
    const val HEROES = 1
    const val POWERS = HEROES + TEAM_SIZE
    const val GOAL_LINES = POWERS + TEAM_SIZE * POWER_COUNT

    const val WORLD = 0x691bc0 // everything that is in the level now
    private const val MOST_ENTITIES = 256
    const val TEAM = 0x626f8c // the numbers of the active heroes
    const val PARTS = 0x626fa0 // of the act that the player is in, and how many
    const val LEADERS = 0x6049d4 // for each player the number of the one that is led
    private const val PLAYERS = 4
    const val BELONGINGS = 0x62ffac // what the team has
    const val COINS = 0x7e58
    const val DISPLAY_STATE = 0x72cadc
    const val SHOWN = 0x80
    private const val IN_MENU = 1

    /** The functions of all who can fight, and of what leads to another place. */
    const val ACTOR = 0x4f69dc
    const val WAY_OUT = 0x507cfc

    // Of someone who fights.
    private const val ENERGY = 0x270
    private const val HERO = 0x350
    private const val MOMENTUM = 0x40c

    // Of what the game saves of a hero.
    private const val BUTTONS = 0x124
    private const val BUTTON_SIZE = 22
    private const val HERO_CODE = 0x30e
    private const val OWN_FULL = 253f

    const val LEVELS = 0x6144e8 // the experience that each level needs, by its number
    private const val MOST_LEVEL = 99

    const val TALENTS = 0xd24cc4 // all that the loaded heroes can learn
    const val TALENT_IDS = 0xd26908
    const val TALENT_MASK = 0xd26b60
    const val TALENT_TREE = 0xd26b6c
    private const val TALENT_ELEMENT = 8
    private const val TALENT_POWER = 12

    // What the game's powers need and do.
    const val VALUE_NAMES = 0x6838f0
    const val VALUE_IDS = 0x686810
    const val VALUE_TREE = 0x688478
    const val VALUES = 0x68a404

    const val GOALS = 0xf3ad76 // the title of the first one
    const val GOAL_COUNT = 0xf431a0
    const val GOAL_ROW = 0x1c4
    private const val GOAL_TEXT = 0xa1
    private const val GOAL_KIND = 0x174 // with how many there are of it, and the goal's number before it
    private const val MISSION = 0x40
    private const val EXTRA = 0x80
    const val GOAL_STATES = 0x631360
    private const val HIDDEN = 0x80
    private const val DONE = 0x40
    private const val HOW_MANY = 0x3f

    const val PLAYER_PLACE = 0x72cb40 // of the first player, for the game's small map
    const val MARKS = 0x72cb50
    const val MARK_COUNT = 0x72cbd0
    private const val ON_MAP = 0x100000
    const val LEVEL_NAME = 0x630252
  }
}
