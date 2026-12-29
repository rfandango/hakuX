// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/DarkAlliance.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// Xbox discs.

package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.SnowblindGauges.Companion.MARKS
import com.rfandango.haku_x.companion.SnowblindGauges.Companion.MARKS_AT
import com.rfandango.haku_x.companion.SnowblindGauges.Companion.QUESTS
import com.rfandango.haku_x.companion.SnowblindGauges.Companion.QUEST_LINE
import kotlin.math.min
import kotlin.math.roundToInt

/** Where one of the two games has what the panel reads. An offset is into the player, and what is 0 is not there. */
internal class DarkAlliance(
  val engine: Snowblind,
  /** Pointers to the font and to the area that is loaded, and that one's short name. */
  val font: Int, val world: Int, val area: Int,
  /** What is 0 while the game shows its gauges: a shop, a page of a menu, a scene, loading. The last one is a byte. */
  val busy: IntArray, val noGauges: Int,
  /** Where the game shows none at all. */
  val bareArea: String?,
  val players: Int, val player: Int,
  /** Offsets of the weight, his things and his figure, and the size of what stands for a thing. */
  val weight: Int, val things: Int, val thingSize: Int, val figure: Int,
  /** Offsets of bytes: what his things add. */
  val moreHealth: Int, val moreMagic: Int,
  /** The experience for each level, from the first on. */
  val needed: Int,
  val quests: Int,
  /** Offsets of his spells and of the number of the one that he casts. */
  val spells: Int, val spellSize: Int, val spellCount: Int, val chosen: Int,
  /** Pointers to the pictures of the spells. */
  val icons: Int, val iconCount: Int,
  val mapMiddle: Int, val mapSeen: Int, val turn: Int, val signs: Int, val signCount: Int, val signsMost: Int,
  /** The size of what says how much of the map he has seen, and the pixels of the map to one unit of the world. */
  val mapSide: Int, val mapScale: Float,
  val name: (GuestMemory, Snowblind, Int) -> String,
  /** Which of the frames each of the characters has. */
  val faces: IntArray, val frames: Int,
)

/** Baldur's Gate: Dark Alliance and Dark Alliance II, for one player. */
internal class DarkAllianceReader(private val p: DarkAlliance) : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    if (p.busy.any { m.i32(it) != 0 } || m.u8(p.noGauges) != 0) return false
    val area = m.text(p.area, AREA_NAME)
    val figure = m.pointer(p.player + p.figure)
    // Two players share one screen, and there is no room for both of them here.
    if (area == p.bareArea || m.i32(p.players) != 1 || m.pointer(p.world) == 0) return false
    if (figure == 0 || m.i32(figure + FIGURE_FLAGS) and FIGURE_GONE != 0) return false
    if (!person(m, f)) return false
    belongings(m, f)
    f[Field.Area] = area.hashCode() and 0x7fffff or 1 // a float has it as it is
    words(m, f, area)
    map(m, f, figure)
    pictures(m, f)
    return true
  }

  private fun person(m: GuestMemory, f: GamePanelFrame): Boolean {
    fun value(offset: Int) = m.f32(p.player + offset)
    fun more(offset: Int) = if (offset == 0) 0 else m.u8(p.player + offset)
    val healthy = value(HEALTH + 4) + more(p.moreHealth)
    val health = min(value(HEALTH), healthy)
    val magical = value(MAGIC + 4) + more(p.moreMagic)
    val magic = min(value(MAGIC), magical)
    val weight = value(p.weight)
    val strength = value(p.weight + 4)
    val before = m.u8(p.player + LEVEL_BEFORE)
    val level = m.u8(p.player + LEVEL)
    if (healthy !in 1f..MOST || listOf(health, magic, magical, weight, strength).any { it !in 0f..MOST }) return false
    if (before < 1 || level !in before..LEVELS_MOST) return false
    f[Field.Health] = health.toInt()
    f[Field.Capacity] = healthy.toInt()
    f[Field.Magic] = magic.toInt()
    f[Field.MagicCap] = magical.toInt()
    f[Field.Burden] = (weight * 10).roundToInt()
    f[Field.BurdenCap] = strength.toInt()
    f[Field.Level] = level
    f[Field.Learning] = if (level > before) 1 else 0
    val from = m.i32(p.needed + (before - 1) * 4)
    val to = m.i32(p.needed + before * 4)
    if (to > from && to != NO_LEVEL) {
      f[Field.ExperienceCap] = to - from
      f[Field.Experience] = (m.i32(p.player + EXPERIENCE) - from).coerceIn(0, to - from)
    }
    f[Field.Money] = m.i32(p.player + GOLD).coerceAtLeast(0)
    f[Field.Face] = p.faces.getOrElse(m.i32(p.player + CHARACTER)) { 0 }
    return true
  }

  private val listSize = THINGS_MOST * p.thingSize + 8

  private fun belongings(m: GuestMemory, f: GamePanelFrame) {
    val potions = p.player + p.things + POTION_LIST * listSize
    for (i in 0 until m.i32(potions + THINGS_MOST * p.thingSize).coerceIn(0, THINGS_MOST)) {
      val thing = potions + i * p.thingSize
      val name = kindName(m, m.pointer(thing))
      if (name in MANA) f[Field.ManaPotions] += m.u16(thing + THING_COUNT)
      if (name in HEALING) f[Field.HealthPotions] += m.u16(thing + THING_COUNT)
    }
    val quiver = worn(m, QUIVER)
    f[Field.Reserve] = if (quiver == 0) -1 else m.u16(quiver + THING_COUNT)

    for (i in 0 until p.spellCount) {
      val spell = p.player + p.spells + i * p.spellSize
      val icon = m.u16(spell + SPELL_ICON)
      val at = Field.Points.ordinal + i / 4
      if (icon < p.iconCount && m.u8(spell) != 0) f.values[at] = f.values[at] or (icon + 1 shl i % 4 * 8)
    }
    f[Field.Selected] = if (p.chosen == 0) -1 else m.u8(p.player + p.chosen).takeIf { it < p.spellCount } ?: -1
  }

  /** What he wears at one of the places, or 0. */
  private fun worn(m: GuestMemory, place: Int): Int {
    val thing = m.i32(p.player + p.figure + WORN + place * 4)
    val at = thing - p.player - p.things
    if (at !in 0 until 3 * listSize) return 0
    return if (at % listSize < THINGS_MOST * p.thingSize && at % listSize % p.thingSize == 0) thing else 0
  }

  private fun inRightHand(m: GuestMemory) = worn(m, RIGHT_HAND).takeIf { it != 0 } ?: worn(m, BOW)

  // ---- What the page has in words ----

  private var lines = emptyList<String>()
  private var linesOf = 0

  /** His name, the area, what he has in his hands, two for each quest, the last one first, and the spell that he casts. */
  private fun words(m: GuestMemory, f: GamePanelFrame, area: String) {
    val count = m.i32(p.quests + QUEST_COUNT).coerceIn(0, QUESTS_MOST)
    f[Field.Quests] = count
    // The texts are only looked up again when one of the things that they are made of has changed.
    val hands = listOf(inRightHand(m), worn(m, LEFT_HAND))
    var sum = m.text(p.player, NAME_SIZE).hashCode() * 31 + f[Field.Area]
    fun add(at: Int, size: Int) = repeat(size / 4) { sum = sum * 31 + m.i32(at + it * 4) }
    for (thing in hands) if (thing == 0) sum = sum * 31 + 1 else add(thing, p.thingSize)
    val spell = if (f[Field.Selected] < 0) 0 else p.player + p.spells + f[Field.Selected] * p.spellSize
    if (spell != 0) add(spell, SPELL_ICON)
    val shown = (count - 1 downTo (count - QUESTS).coerceAtLeast(0)).map { p.quests + it * QUEST_SIZE }
    for (quest in shown) add(quest, QUEST_SIZE)
    if (sum == 0) sum = 1
    if (sum != linesOf) {
      val all = Array(QUEST_LINE + 2 * QUESTS + 1) { "" }
      all[0] = m.text(p.player, NAME_SIZE)
      all[1] = p.engine.area(m, area)
      for ((i, thing) in hands.withIndex()) if (thing != 0) all[2 + i] = p.name(m, p.engine, thing)
      for ((i, quest) in shown.withIndex()) for (part in 0..1)
        all[QUEST_LINE + 2 * i + part] = p.engine.text(m, m.text(quest + part * QUEST_TEXT, QUEST_TEXT))
      if (spell != 0) all[QUEST_LINE + 2 * QUESTS] = p.engine.text(m, m.text(spell, SPELL_ICON) + "_name")
      lines = all.map(String::trim)
      linesOf = sum
    }
    f[Field.Words] = sum
    f.lines = lines
  }

  // ---- The map ----

  private class Ground(val picture: Int, val width: Int, val height: Int, val east: Float, val north: Float)

  private fun findMap(m: GuestMemory): Ground? {
    val picture = m.pointer(m.pointer(p.world) + MAP_PICTURE)
    if (picture == 0) return null
    val map = Ground(picture, m.u16(picture), m.u16(picture + 2), m.f32(p.mapMiddle), m.f32(p.mapMiddle + 4))
    val most = p.mapSide * SnowblindMap.STEP
    return map.takeIf { it.width in 1..most && it.height in 1..most && it.east in -FAR..FAR && it.north in -FAR..FAR }
  }

  private val signKinds = HashMap<Int, Int>()

  private fun map(m: GuestMemory, f: GamePanelFrame, figure: Int) {
    val map = findMap(m)
    val x = m.f32(figure + FIGURE_PLACE)
    val y = m.f32(figure + FIGURE_PLACE + 4)
    if (map == null || x !in -FAR..FAR || y !in -FAR..FAR) {
      place = 0
      return
    }
    // In pixels from the lower left corner.
    fun across(at: Float) = (at - map.east) * p.mapScale + map.width / 2
    fun up(at: Float) = (at - map.north) * p.mapScale + (map.height - map.height / 2)
    fun cells(at: Float, most: Int) = (at.coerceIn(0f, most.toFloat()) * 100 / SnowblindMap.CELL).toInt()
    f[Field.East] = cells(across(x), map.width)
    f[Field.North] = cells(up(y), map.height)
    // He turns counter-clockwise from the east, and the map clockwise from the north.
    f[Field.Facing] = (90 - m.u16(figure + FIGURE_TURN) * 360 / 0x10000 + 360) % 360
    f[Field.View] = m.u16(p.turn) * 360 / 0x10000

    // In sixteenths, so that the map is not made again at every step.
    val seen = ByteArray(p.mapSide * p.mapSide) { m.u8(p.mapSeen + it).toByte() }
    f[Field.Uncovered] = 1 + seen.sumOf { (it.toInt() and 0xff) shr 4 }
    uncovered(m, map.picture, seen, f)

    for (i in 0 until m.i32(p.signCount).coerceIn(0, p.signsMost)) {
      if (f[Field.Nearby] == MARKS) break
      val sign = p.signs + i * SIGN_SIZE
      val picture = m.pointer(sign + SIGN_PICTURE)
      val east = across(m.f32(sign))
      val north = up(m.f32(sign + 4))
      // Some are only there once something has happened in the story, which the game's scripts know.
      if (picture == 0 || m.i32(sign + SIGN_NEEDS) != 0 || m.i32(sign + SIGN_NEEDS + 4) != 0) continue
      if (east !in 0f..map.width - 1f || north !in 0f..map.height - 1f) continue
      // The game shows a sign as strongly as the map is there.
      val point = (map.height - north.toInt()) / SnowblindMap.STEP * p.mapSide + east.toInt() / SnowblindMap.STEP
      val clear = min((seen.getOrNull(point) ?: 0).toInt() and 0xff, 128) * 15 / 128
      if (clear == 0) continue
      val kind = signKinds.getOrPut(picture) { SIGNS.indexOfFirst { p.engine.find(m, "mapicons.lmp", it) == picture } }
      if (kind < 0) continue
      f.values[Field.Points.ordinal + MARKS_AT + f[Field.Nearby]++] =
        (kind shl 28) or (clear shl 24) or ((east * 16 / SnowblindMap.CELL).toInt() shl 12) or (north * 16 / SnowblindMap.CELL).toInt()
    }
  }

  // ---- The game's pictures ----

  override var textures: Map<String, GuestPicture>? = null
    private set

  private var fixed: Map<String, GuestPicture>? = null
  private var known = emptyMap<String, GuestPicture>()
  private var shown = emptyMap<String, GuestPicture>()
  private var wait = 0

  // The map's picture, and which one that is: the area, and how much of it he had seen.
  private var whole: SnowblindPicture? = null
  private var place = 0
  private var amount = 0
  private var waitForMap = 0

  private fun uncovered(m: GuestMemory, picture: Int, seen: ByteArray, f: GamePanelFrame) {
    if (waitForMap > 0) waitForMap--
    val area = f[Field.Area]
    if (area == place && (amount == f[Field.Uncovered] || waitForMap > 0)) return
    if (area != place || whole == null) whole = SnowblindPicture.read(m, picture)
    place = area
    amount = if (whole == null) 0 else f[Field.Uncovered] // to look again soon
    waitForMap = MAP_PAUSE
    known = whole?.let { SnowblindMap(it, seen, p.mapSide).pictures(area) } ?: emptyMap()
  }

  /** Sees to it that [textures] has the pictures and letters, which stay, and the map as far as he has seen it. */
  private fun pictures(m: GuestMemory, f: GamePanelFrame) {
    if (fixed == null) {
      if (wait-- > 0) return
      wait = PAUSE
      fixed = display(m) ?: return
    }
    if (textures != null && known === shown) return
    textures = fixed.orEmpty() + known
    shown = known
  }

  private fun display(m: GuestMemory): Map<String, GuestPicture>? {
    val letters = SnowblindLetters.read(m, m.pointer(p.font)) ?: return null
    fun found(name: String, file: String) = PARTS.getValue(name).let { SnowblindPicture.read(m, p.engine.find(m, "$file.lmp", "$it.tex")) }
    val all = HashMap<String, GuestPicture>(letters.pictures())
    for (i in 0 until p.frames) all["frame$i"] = SnowblindPicture.read(m, p.engine.find(m, "hud.lmp", "hud_statusbar0$i.tex")) ?: return null
    for ((file, names) in FILES) for (name in names) found(name, file)?.let { all[name] = it }
    val icons = List(p.iconCount) { SnowblindPicture.read(m, m.pointer(p.icons + it * 4)) }
    all["skills"] = GuestPicture { name -> skills(name, icons) }
    return all
  }

  /** The pictures of all spells in rows of eight. Some numbers have none. */
  private fun skills(name: String, icons: List<SnowblindPicture?>): RwImage {
    val across = ICON * ICON_COLUMNS
    val pixels = IntArray(across * ICON * ((icons.size + ICON_COLUMNS - 1) / ICON_COLUMNS))
    for ((i, icon) in icons.withIndex()) {
      if (icon == null) continue
      for (y in 0 until min(icon.height, ICON)) for (x in 0 until min(icon.width, ICON))
        pixels[(i / ICON_COLUMNS * ICON + y) * across + i % ICON_COLUMNS * ICON + x] = icon.pixels[y * icon.width + x]
    }
    return RwImage(name, across, pixels.size / across, pixels)
  }

  internal companion object {
    private const val MOST = 99999f
    private const val FAR = 100000f
    private const val PAUSE = 30
    private const val MAP_PAUSE = 10

    // In the player. The first level stays behind until he has chosen what to learn.
    const val NAME_SIZE = 32
    const val CHARACTER = 0x50
    const val LEVEL_BEFORE = 0x54
    const val LEVEL = 0x55
    const val EXPERIENCE = 0x58
    const val HEALTH = 0xa4
    const val MAGIC = 0xbc
    const val GOLD = 0xdc
    private const val LEVELS_MOST = 99
    private const val NO_LEVEL = 99999999 // what stands behind the last one
    private const val AREA_NAME = 16

    /** He carries three lists of things, each with its count behind it, and the last one has the potions. */
    const val THINGS_MOST = 64
    const val THING_COUNT = 4
    const val THING_STATE = 8
    const val POTION_LIST = 2

    // Behind the pointer to his figure are pointers to what he wears.
    const val WORN = 8
    const val RIGHT_HAND = 0
    const val BOW = 1
    const val LEFT_HAND = 2
    const val QUIVER = 7
    const val FIGURE_FLAGS = 0x10
    const val FIGURE_PLACE = 0x14
    const val FIGURE_TURN = 0x38
    const val FIGURE_GONE = 4

    const val QUEST_SIZE = 0x40
    const val QUEST_TEXT = 0x20
    const val QUEST_COUNT = 0x1000
    private const val QUESTS_MOST = 64
    const val SPELL_ICON = 0x20

    const val MAP_PICTURE = 0x6c
    const val SIGN_SIZE = 0x20
    const val SIGN_PICTURE = 0xc
    const val SIGN_NEEDS = 0x18
    private val SIGNS = listOf("crystal.tex", "up.tex", "down.tex", "north.tex", "south.tex", "west.tex", "east.tex") // as in MARK_PICTURES

    private const val ICON = 44
    private const val ICON_COLUMNS = 8

    /** The parts of the files that the page has as pictures. */
    private val PARTS = mapOf(
      "red" to "bar_red00", "green" to "bar_green00", "blue" to "bar_blue00", "plate" to "menulong", "slot" to "hudbox",
      "health" to "counthealth", "mana" to "countmana", "arrows" to "countarrows", "levelup" to "levelup",
      "gold" to "gold03", "sword" to "tabweaponglow", "shield" to "tabarmorglow", "ground" to "tilecenter", "corner" to "tiletopleft",
      "edge" to "tiletop", "side" to "tileleft",
      "crystal" to "crystal", "stairs" to "up", "down" to "down", "north" to "north", "south" to "south", "west" to "west", "east" to "east",
    )
    private val FILES = mapOf(
      "hud" to listOf("red", "green", "blue", "plate", "slot"),
      "icons" to listOf("health", "mana", "arrows", "levelup"),
      "inventry" to listOf("gold", "sword", "shield", "ground", "corner", "edge", "side"),
      "mapicons" to listOf("crystal", "stairs", "down", "north", "south", "west", "east"),
    )

    // ---- The names of things ----

    /** The name of a thing's kind, or nothing. */
    private fun kindName(m: GuestMemory, kind: Int) = if (kind == 0) "" else m.text(m.i32(kind), 32)

    private const val UNKNOWN = 1 shl 24 // of a thing's state: nobody has looked at it closely
    private const val BETTER = 0xf // and what it adds

    private fun put(words: List<String>) = words.filter(String::isNotEmpty).joinToString(" ")

    /** One bit of a thing's state, and its word. The [other] word is for a blunt weapon, or for one that is less good. */
    private class Word(val bit: Int, val name: String, val other: String? = null)

    private const val GOOD = 43
    private const val SHARP = 40
    private const val KIND_FLAGS = 0x1c
    private const val BLUNT = 1

    /** From the name to the front, and then behind it. */
    private val FRONT = listOf(
      Word(42, "it_mithral", "it_darkwood"), Word(41, "it_adamantine", "it_oak"), Word(21, "it_masterwork"), Word(44, "it_rusty", "it_worn"),
      Word(39, "it_fine"), Word(SHARP, "it_serrated", "it_spiked"), Word(8, "it_wounding"), Word(13, "it_shockburst"), Word(7, "it_shock"),
      Word(12, "it_frostburst"), Word(6, "it_frost"), Word(11, "it_flameburst"), Word(4, "it_flaming"), Word(38, "it_jeweled"),
      Word(15, "it_elven"), Word(10, "it_keen"),
    )
    private val BACK = listOf(
      Word(9, "it_speed"), Word(23, "it_superhaste"), Word(14, "it_disruption"), Word(5, "it_defense"), Word(31, "it_protection"),
      Word(32, "it_dexterity"), Word(33, "it_constitution"), Word(34, "it_strength"), Word(35, "it_intellect"), Word(36, "it_health"),
      Word(37, "it_mana"),
    )

    /** In the first game each bit of its state is a word of its name. */
    private fun firstName(m: GuestMemory, engine: Snowblind, thing: Int): String {
      val kind = m.pointer(thing)
      val name = engine.text(m, kindName(m, kind) + "_name")
      val low = m.i32(thing + THING_STATE)
      val high = m.i32(thing + THING_STATE + 4)
      if (name.isEmpty() || low and UNKNOWN != 0) return name
      fun has(bit: Int) = (if (bit < 32) low ushr bit else high ushr bit - 32) and 1 != 0
      val blunt = m.i32(kind + KIND_FLAGS) and BLUNT != 0
      fun text(word: Word): String {
        val other = word.other?.takeIf { if (word.bit == SHARP) blunt else !has(GOOD) }
        return engine.text(m, other ?: word.name)
      }
      val whole = put(FRONT.filter { has(it.bit) }.map(::text).reversed() + name + BACK.filter { has(it.bit) }.map(::text))
      return if (low and BETTER == 0) whole else "$whole +${low and BETTER}"
    }

    // In a thing of the second game: how well it is made, the two stones in it, and whether they are.
    const val MADE = 0x10
    const val STONE = 0x11
    const val OTHER_STONE = 0x12
    const val STONES = 0x13
    private const val PLAIN = 1
    private const val STONE_KINDS = 14
    private const val QUALITIES = 0x218268 // pointers to names
    private const val QUALITY_COUNT = 8

    // Pointers to names for each pair of stones, in front of the thing and behind it, and as many for armour behind those for a weapon.
    const val STONES_FRONT = 0x2182e8
    const val STONES_BACK = 0x2185f8
    private const val STONES_ARMOUR = 0x620
    private const val KIND_PLACE = 0x18
    private const val KIND_GROUP = 0x19
    private const val GLOVES = 8

    /** In the second one it goes by how well it is made and by the two stones in it. */
    private fun secondName(m: GuestMemory, engine: Snowblind, thing: Int): String {
      val kind = m.pointer(thing)
      val name = engine.text(m, kindName(m, kind) + "_name")
      val state = m.i32(thing + THING_STATE)
      if (name.isEmpty() || state and UNKNOWN != 0) return name
      fun word(pointer: Int) = engine.text(m, m.text(m.i32(pointer), 32))
      val made = m.u8(thing + MADE)
      val stone = m.u8(thing + STONE)
      val other = m.u8(thing + OTHER_STONE)
      val set = m.u8(thing + STONES) != 0 && stone + other != 0 && stone < STONE_KINDS && other < STONE_KINDS
      val armour = if (m.u8(kind + KIND_GROUP) != 0 && m.u8(kind + KIND_PLACE) != GLOVES) STONES_ARMOUR else 0
      val pair = armour + (stone * STONE_KINDS + other) * 4
      val whole = put(
        listOf(
          if (made != PLAIN && made < QUALITY_COUNT) word(QUALITIES + made * 4) else "", if (set) word(STONES_FRONT + pair) else "",
          name, if (set) word(STONES_BACK + pair) else "",
        ),
      )
      return if (state and BETTER == 0) whole else "+${state and BETTER} $whole"
    }

    private val MANA = setOf("rejuvpotion", "lesrejuvpotion", "exrejuvpotion")
    private val HEALING = setOf("healingpotion", "leshealingpotion", "exhealingpotion")

    val FIRST = DarkAlliance(
      engine = Snowblind(files = 0x27e708, fileSize = 0x44, texts = 0x430d00),
      font = 0x234504, world = 0x260bb4, area = 0x234268,
      busy = intArrayOf(0x260bc0, 0x260bd0, 0x260ab0, 0x260bc8), noGauges = 0x260ca0, bareArea = "snowpeak",
      players = 0x156dd8, player = 0x40f978,
      weight = 0x124, things = 0x138, thingSize = 16, figure = 0x3368, moreHealth = 0, moreMagic = 0,
      needed = 0x156670,
      quests = 0x40f978 + 0x2358,
      spells = 0x33b8, spellSize = 0x50, spellCount = 15, chosen = 0x3883, icons = 0x262768, iconCount = 24,
      mapMiddle = 0x2606f0, mapSeen = 0x260050, turn = 0x26083c, signs = 0x260528, signCount = 0x25ff28,
      signsMost = 14, // the middle of the map is not far behind them
      mapSide = 33, mapScale = .12f,
      name = ::firstName, faces = intArrayOf(0), frames = 1,
    )

    val SECOND = DarkAlliance(
      engine = Snowblind(files = 0x2b2668, fileSize = 0x44, texts = 0x4bfc50),
      font = 0x265b1c, world = 0x293ca0, area = 0x265880,
      busy = intArrayOf(0x293cac, 0x293cc0, 0x293b98, 0x293cb4), noGauges = 0x293dbc, bareArea = null,
      players = 0x2101f0, player = 0x4945f0,
      weight = 0x164, things = 0x188, thingSize = 24, figure = 0x57b8, moreHealth = 0x630b, moreMagic = 0x6301,
      needed = 0x20f4b8, quests = 0x457560,
      spells = 0x6058, spellSize = 0x58, spellCount = 4, chosen = 0, icons = 0x2965d0, iconCount = 86,
      mapMiddle = 0x2937c0, mapSeen = 0x292e90, turn = 0x293920, signs = 0x293378, signCount = 0x292d38,
      signsMost = 34, // as in the first one
      mapSide = 33, mapScale = .12f,
      name = ::secondName, faces = intArrayOf(0, 1, 0, 6, 0, 1, 2, 4, 3, 5), frames = 7,
    )
  }
}

/**
 * The part of an area's map that he has seen. The map is one picture, with the southern side first, and what he has seen of it is there for one
 * point in every [STEP] pixels, from the north-western corner on.
 */
internal class SnowblindMap(private val whole: SnowblindPicture, private val seen: ByteArray, private val side: Int) {
  // The part in cells, from the west and from the north.
  private var west: Int
  private var east: Int
  private var top: Int
  private var low: Int

  init {
    val width = (whole.width + CELL - 1) / CELL
    val height = (whole.height + CELL - 1) / CELL
    val known = seen.indices.filter { seen[it].toInt() != 0 }
    west = (((known.minOfOrNull { it % side } ?: 0) - 1) * POINT).coerceAtLeast(0)
    east = min(((known.maxOfOrNull { it % side } ?: side) + 1) * POINT, width)
    top = (((known.minOfOrNull { it / side } ?: 0) - 1) * POINT).coerceAtLeast(0)
    low = min(((known.maxOfOrNull { it / side } ?: side) + 1) * POINT, height)
    // It has some size at least, and grows by some cells at once.
    fun widened(first: Int, last: Int): Pair<Int, Int> {
      val more = (LEAST - (last - first)).coerceAtLeast(0)
      return Math.floorDiv(first - more / 2, GROWS) * GROWS to -Math.floorDiv(-(last + more / 2), GROWS) * GROWS
    }
    widened(west, east).let { (a, b) -> west = a; east = b }
    widened(top, low).let { (a, b) -> top = a; low = b }
  }

  private fun light(x: Int, y: Int) = if (x !in 0 until side || y !in 0 until side) 0 else min(seen[y * side + x].toInt() and 0xff, SEEN_MOST)

  /** The map, and as "map at" the [area] and where the picture begins from the west and the south, and its size, in cells. */
  fun pictures(area: Int): Map<String, GuestPicture> = mapOf(
    "map" to GuestPicture(::image),
    "map at" to RoadNumbers(
      floatArrayOf(area.toFloat(), west.toFloat(), (whole.height - low * CELL) / CELL.toFloat(), (east - west).toFloat(), (low - top).toFloat(), 0f, 0f, 0f),
    ),
  )

  private fun image(name: String): RwImage {
    val skip = if (maxOf(east - west, low - top) > LARGE) 2 else 1
    val width = (east - west) * CELL / skip
    val height = (low - top) * CELL / skip
    val colours = whole.pixels
    val pixels = IntArray(width * height) { i ->
      val x = west * CELL + i % width * skip
      val y = top * CELL + i / width * skip
      if (x !in 0 until whole.width || y !in 0 until whole.height) return@IntArray 0
      val px = x / STEP
      val py = y / STEP
      val upper = light(px, py) * (STEP - x % STEP) + light(px + 1, py) * (x % STEP)
      val lower = light(px, py + 1) * (STEP - x % STEP) + light(px + 1, py + 1) * (x % STEP)
      val pixel = colours[(whole.height - 1 - y) * whole.width + x]
      val alpha = min(255, (pixel ushr 24) * STRENGTH) * (upper * (STEP - y % STEP) + lower * (y % STEP)) / (STEP * STEP * SEEN_MOST)
      (alpha shl 24) or (pixel and 0xffffff)
    }
    return RwImage(name, width, height, pixels)
  }

  companion object {
    const val STEP = 32
    const val CELL = 8
    private const val POINT = STEP / CELL
    private const val SEEN_MOST = 191 // where he stands, and the game shows no more than that
    private const val STRENGTH = 3 // the game shows it as thin as a haze over its picture
    private const val GROWS = 4
    private const val LEAST = 24
    private const val LARGE = 110
  }
}
