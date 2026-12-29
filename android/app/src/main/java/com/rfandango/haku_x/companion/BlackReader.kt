// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/Black.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses and the form of the
// models are those of the disc for the Xbox.

package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil

/** Black: health, both weapons with pictures of their models, and what the pause menu says about the mission. */
internal class BlackReader : GameReader {
  override var textures: Map<String, GuestPicture>? = null
    private set

  /** The models that [textures] has pictures of. */
  private var drawn = 0L

  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val game = m.pointer(GAME)
    val player = m.pointer(PLAYER)
    val display = m.pointer(DISPLAY)
    if (game == 0 || player == 0 || display == 0) return false
    if (m.i32(game + PLAY) != game + MISSION || m.i32(display + DISPLAY_MODE) != WHOLE_DISPLAY) return false
    // While the words on black with which a mission begins are there, he can do nothing yet.
    if (m.i32(player + PERSON) != PERSON_CLASS || m.u8(player + HELD) != 0) return false
    val difficulty = m.i32(game + DIFFICULTY)
    val level = m.u8(game + LEVEL)
    if (difficulty !in DIFFICULTIES.indices || level !in LEVEL_NAMES.indices) return false
    val most = if (difficulty < 2) 1200 else 750
    val health = m.f32(player + HEALTH)
    val packs = m.u8(player + FIRST_AID)
    val grenades = m.u16(player + ROUNDS + 2 * GRENADES)
    if (!(health > -1e6f && health <= most + 1) || packs > MOST_PACKS || grenades > 99) return false
    f[Field.Health] = ceil(health.coerceIn(0f, most.toFloat())).toInt()
    f[Field.Capacity] = most
    f[Field.FirstAid] = packs
    f[Field.Grenades] = grenades
    val lines = Array(BlackGauges.NAMES + MOST_WEAPONS) { "" }
    val kinds = weapons(m, f, player, lines)
    if (f[Field.Weapons] == 0 || !objectives(m, f, player, level, difficulty, lines)) return false
    lines[BlackGauges.LEVEL] = text(m, LEVEL_NAMES[level])
    lines[BlackGauges.DIFFICULTY] = text(m, DIFFICULTIES[difficulty])
    f.lines = lines.asList()
    f[Field.Words] = f.lines.hashCode() or 1
    models(m, kinds, level)
    return true
  }

  // ---- The game's texts ----

  /** The text with this number, or none. They are sorted by their numbers, which count as signed ones, and lie at any address. */
  private fun text(m: GuestMemory, number: Int): String {
    val texts = m.pointer(m.pointer(MISSION_DATA) + TEXTS)
    val list = m.pointer(texts + 0xc)
    var low = 0
    var high = m.i32(texts + 8)
    if (number == 0 || texts == 0 || list == 0 || high !in 1..MOST_TEXTS) return ""
    while (low < high) {
      val middle = (low + high) / 2
      val entry = m.i32(list + 4 * middle)
      val here = m.i32(entry)
      if (here == number) return letters(m, entry + 4)
      if (here < number) low = middle + 1 else high = middle
    }
    return ""
  }

  private fun letters(m: GuestMemory, at: Int): String {
    val bytes = ByteArray(MOST_LETTERS)
    var size = 0
    while (size < MOST_LETTERS) {
      val letter = m.u8(at + size)
      if (letter == 0) break
      if (letter < 0x20) return ""
      bytes[size++] = letter.toByte()
    }
    return String(bytes, 0, size, Charsets.UTF_8)
  }

  // ---- The weapons ----

  /** Reads what he carries. Returns the table of all kinds of weapons, or 0. */
  private fun weapons(m: GuestMemory, f: GamePanelFrame, player: Int, lines: Array<String>): Int {
    f[Field.Selected] = -1
    val kinds = m.pointer(m.pointer(WEAPONS))
    val table = m.pointer(kinds + 4)
    val carried = m.pointer(player + CARRIED)
    if (kinds == 0 || table == 0 || carried == 0 || m.u8(kinds + 1) != KINDS) return 0
    for (slot in 0 until MOST_WEAPONS) {
      val gun = m.pointer(carried + 4 * slot)
      if (gun != 0) weapon(m, f, player, table, gun, lines)
    }
    return table
  }

  private fun weapon(m: GuestMemory, f: GamePanelFrame, player: Int, table: Int, gun: Int, lines: Array<String>) {
    val kind = m.u8(gun)
    val entry = table + ENTRY * kind
    val build = m.pointer(entry + 8)
    val look = m.pointer(entry + 0x18)
    val state = m.pointer(gun + 0xf4)
    if (kind >= KINDS || build == 0 || look == 0 || state == 0) return
    if (m.i32(gun + 0xf0) != player + PERSON || m.i32(gun + 0xe8) != entry || m.i32(gun + 0xec) != build) return
    if (m.i32(state + 4) != gun || m.i32(state + 8) != build) return
    val loaded = m.u16(state + 0x18)
    val magazine = m.i32(build + 0x60)
    val rounds = m.i32(build + 0x64)
    val mode = m.u8(state + 0x20)
    if (rounds !in 0 until KINDS_OF_ROUNDS || magazine !in 1..999 || loaded > magazine || mode >= FIRE_MODES.size) return
    // The game shows this number when he never runs out.
    val spare = if (m.u8(player + NEVER_RUNS_OUT) != 0) 999 else m.u16(player + ROUNDS + 2 * rounds)
    if (spare > 999) return
    val suppressed = m.u8(gun + 0x108) == 1
    val suppressors = m.pointer(player + SUPPRESSORS)
    val has = suppressed || suppressors != 0 && m.u8(suppressors + kind) == 1
    val index = f[Field.Weapons]++
    val at = Field.Points.ordinal + index * BlackWeapon.SIZE
    f.values[at] = loaded shl 16 or magazine
    f.values[at + 1] = spare shl 16 or (kind shl BlackWeapon.KIND) or
      (if (has) BlackWeapon.HAS_SUPPRESSOR else 0) or (if (suppressed) BlackWeapon.SUPPRESSED else 0)
    lines[BlackGauges.NAMES + index] = text(m, m.i32(look + 0xc))
    if (gun != m.i32(player + IN_HAND)) return
    f[Field.Selected] = index
    if (m.u8(build + 0xc4) != 0) lines[BlackGauges.FIRE_MODE] = text(m, FIRE_MODES[mode])
    lines[BlackGauges.ROUNDS] = text(m, ROUNDS_OF[kind])
  }

  // ---- The mission ----

  /** The primary objective he is at, how many he has achieved, and the kinds of secondary ones, which the easiest difficulty does without. */
  private fun objectives(m: GuestMemory, f: GamePanelFrame, player: Int, level: Int, difficulty: Int, lines: Array<String>): Boolean {
    val list = m.pointer(player + OBJECTIVES)
    val count = m.i32(player + OBJECTIVES + 4)
    val achieved = m.pointer(m.pointer(ACHIEVED))
    if (list == 0 || achieved == 0 || count !in 1..MOST_OBJECTIVES) return false
    val all = IntArray(BlackGauges.KINDS.size)
    var found = false
    for (entry in list until list + 12 * count step 12) {
      val about = m.pointer(entry)
      val step = m.i32(entry + 8)
      val parts = m.u8(about + 0x14)
      if (about == 0 || step !in 0..LAST_STEP || parts > 127) return false
      val kind = m.u8(about + 0x15) shr 1 and 0x1f // a bit for each, or none for a primary one
      if (kind != 0) all[kind.countTrailingZeroBits()] += parts
      if (kind != 0 || found || step != CURRENT && step != BEGUN) continue
      found = true
      lines[BlackGauges.OBJECTIVE] = text(m, m.i32(about + 0x10))
      // The game says how far he has come only after the first part.
      val part = m.i32(entry + 4) - 1
      if (parts > 1 && step == BEGUN && part in 1..parts) f.values[Field.Points.ordinal + BlackGauges.PARTS] = part shl 16 or parts
    }
    if (!found) {
      lines[BlackGauges.OBJECTIVE] = text(m, NO_OBJECTIVE)
      f.values[Field.Points.ordinal + BlackGauges.PARTS] = -1
    }
    for ((kind, most) in all.withIndex()) {
      val done = m.u8(achieved + SECONDARY_DONE + kind)
      if (done > most) return false
      if (difficulty == 0 || kind == DESTRUCTION && difficulty != DIFFICULTIES.lastIndex) continue
      f.values[Field.Points.ordinal + BlackGauges.COUNTS + kind] = done shl 16 or most
      f[Field.SecondaryDone] += done
      f[Field.SecondaryAll] += most
    }
    f[Field.PrimaryDone] = m.u8(achieved + PRIMARY_DONE)
    val mission = (0 until MISSIONS).firstOrNull { m.u8(ORDER + it) == level }
    if (mission != null) {
      val wanted = m.s16(WANTED + WANTED_MISSION * mission + WANTED_DIFFICULTY * difficulty)
      f[Field.SecondaryWanted] = wanted.coerceIn(0, f[Field.SecondaryAll])
    }
    return true
  }

  // ---- The models ----

  /** The models of the weapons that lie about or that others carry: each mission has those that are in it. */
  private fun models(m: GuestMemory, table: Int, level: Int) {
    val pack = m.pointer(m.pointer(MISSION_DATA) + MODELS)
    val list = m.pointer(pack + 0xc)
    val count = m.i32(pack + 8)
    if (table == 0 || pack == 0 || list == 0 || count !in 1..32) return
    val these = pack.toLong() shl 32 or (31L * m.i32(list) + 7 * count + level and 0xffffffffL)
    if (these == drawn) return
    drawn = these
    val names = (0 until count).associate { long(m, list + 16 * it) to m.pointer(list + 16 * it + 8) }
    textures = buildMap {
      for (kind in 0 until KINDS) {
        val model = names[long(m, table + ENTRY * kind) + LOW_DETAIL] ?: continue
        weaponModel(m, model)?.let { put("weapon$kind", it) }
      }
    }
  }

  private fun long(m: GuestMemory, at: Int) = m.i32(at + 4).toLong() shl 32 or (m.i32(at).toLong() and 0xffffffffL)

  /** Copies a model with its texture. Null when it does not hold together. */
  private fun weaponModel(m: GuestMemory, model: Int): GuestPicture? {
    val meshes = m.pointer(model + 0x1c)
    val count = m.i32(model + 0x24)
    val texture = m.pointer(m.pointer(model + 0x38) + 4).takeIf { it != 0 }?.let { GuestTexture.read(m, it) } ?: return null
    if (long(m, model + 0x10) != MODEL_KIND || meshes == 0 || count !in 1..8) return null
    val corners = ArrayList<Float>()
    val order = ArrayList<Int>()
    for (mesh in meshes until meshes + MESH * count step MESH) if (!mesh(m, mesh, corners, order)) return null
    val whole = ModelPicture.Model(corners.toFloatArray(), order.toIntArray())
    return GuestPicture { name ->
      ModelPicture.draw(name, whole, texture.image(name), BlackGauges.PICTURE_WIDTH, BlackGauges.PICTURE_HEIGHT, EXPOSURE)
        ?: RwImage(name, 1, 1, IntArray(1))
    }
  }

  /** A strip of triangles. The barrel points along z, and y is up. */
  private fun mesh(m: GuestMemory, mesh: Int, corners: ArrayList<Float>, order: ArrayList<Int>): Boolean {
    val part = m.pointer(mesh + 0xc)
    val vertices = m.i32(mesh + 4) or (1 shl 31)
    val count = m.i32(part + 0x24)
    val numbers = m.pointer(part + 0x28)
    if (part == 0 || numbers == 0 || m.i32(mesh + 0x14) != VERTEX || m.i32(part + 0x20) != STRIP || count !in 3..6000) return false
    val strip = IntArray(count) { m.u16(numbers + 2 * it) }
    val first = corners.size / ModelPicture.SIZE
    for (i in 0..strip.max()) {
      val at = vertices + VERTEX * i
      val x = m.f32(at)
      val y = m.f32(at + 4)
      val z = m.f32(at + 8)
      if (!(abs(x) < 10 && abs(y) < 10 && abs(z) < 10)) return false
      val faces = m.i32(at + 12)
      val side = (faces shl 21 shr 21) / 1023f
      val up = (faces shl 10 shr 21) / 1023f
      // Seen from the side, with the light from above.
      corners += listOf(z, y, x, m.f32(at + 16), m.f32(at + 20), side * .5f + up * .8f)
    }
    for (i in 2 until count) {
      val (a, b, c) = Triple(strip[i - 2], strip[i - 1], strip[i])
      if (a != b && b != c && a != c) order += listOf(first + a, first + b, first + c)
    }
    return true
  }

  internal companion object {
    /** Pointers to what the game keeps: itself, the player, the display, the kinds of weapons, what is achieved, and the mission's data. */
    const val GAME = 0x2d4610
    const val PLAYER = 0x2d45f4
    const val DISPLAY = 0x2d4614
    const val WEAPONS = 0x2d12f0
    const val ACHIEVED = 0x2d12ec
    const val MISSION_DATA = 0x2d45f8

    /** In the game: which kind of play it is in, and the mission. */
    const val PLAY = 0x21070
    const val MISSION = 0x20f78
    const val DIFFICULTY = 0x2014c
    const val LEVEL = 0x2020c

    const val DISPLAY_MODE = 0x8c
    const val WHOLE_DISPLAY = 1

    /** In the player. There is a number of rounds for each kind, and grenades are one of them. */
    const val PERSON = 0x30
    const val PERSON_CLASS = 0x28d000
    const val ROUNDS = 0x2a8
    const val SUPPRESSORS = 0x2bc
    const val CARRIED = 0x2c8
    const val IN_HAND = 0x2cc
    const val HEALTH = 0x320
    const val FIRST_AID = 0x8c9
    const val HELD = 0x922
    const val OBJECTIVES = 0x930
    const val NEVER_RUNS_OUT = 0x5cb0

    const val KINDS = 17
    const val KINDS_OF_ROUNDS = 10
    const val GRENADES = 7
    const val ENTRY = 0x20
    const val MOST_WEAPONS = 2
    private const val MOST_PACKS = 3

    /** The steps of an objective, and the kind of secondary ones that only the hardest difficulty counts. */
    private const val CURRENT = 1
    private const val BEGUN = 2
    private const val LAST_STEP = 3
    private const val MOST_OBJECTIVES = 64
    private const val DESTRUCTION = 0

    const val PRIMARY_DONE = 0x15
    const val SECONDARY_DONE = 0x16

    /** For each mission in this order, how many secondary objectives each difficulty asks for. */
    const val ORDER = 0x288668
    const val WANTED = 0x2af974
    const val WANTED_MISSION = 0x50
    const val WANTED_DIFFICULTY = 0x14
    private const val MISSIONS = 8

    const val TEXTS = 0xce8
    private const val MOST_TEXTS = 20000
    private const val MOST_LETTERS = 80

    /** The numbers that the game makes of the names of its texts. */
    val LEVEL_NAMES = intArrayOf(
      0xcf4a7ad1.toInt(), 0xb84d4a47.toInt(), 0x21441bfd, 0x56432b6b, 0xc827bec8.toInt(), 0xbf208e5e.toInt(), 0x2629dfe4,
      0x512eef72, 0xc191f2e3.toInt(),
    )
    val DIFFICULTIES = intArrayOf(0xbf4a3fd5.toInt(), 0x87471dcb.toInt(), 0xc8c2ba90.toInt(), 0xe01d3737.toInt())
    const val NO_OBJECTIVE = 0x077adbaa
    val FIRE_MODES = intArrayOf(0x61b5ea23, 0x318cea77, 0xd4ffcb44.toInt())
    private const val HOLLOW_POINT = 0xf65ec77a.toInt()
    private const val SHRAPNEL = 0x39615d5a
    private const val HIGH_CALIBRE = 0x72e086a4
    private const val LEAD_TIP = 0x955fc667.toInt()
    private const val HIGH_VELOCITY = 0x1f3d624f
    private const val ROCKET = 0x3aa0b866
    private const val FRAGMENTS = 0x140e6f33

    /** What the rounds of each kind of weapon are called, or 0. */
    val ROUNDS_OF = intArrayOf(
      HOLLOW_POINT, SHRAPNEL, HIGH_CALIBRE, LEAD_TIP, HIGH_VELOCITY, HIGH_VELOCITY, ROCKET, FRAGMENTS, 0, 0, HIGH_VELOCITY,
      HOLLOW_POINT, HIGH_VELOCITY, SHRAPNEL, HOLLOW_POINT, LEAD_TIP, HIGH_VELOCITY,
    )

    /** A model has the weapon's name with "_LOD" after it, in the game's code for names. */
    const val MODELS = 0xc9c
    const val LOW_DETAIL = 0x60b8b40L
    val MODEL_KIND = 0x95820ad4b8000000uL.toLong()
    const val MESH = 0x1c
    const val VERTEX = 24
    const val STRIP = 6
    private const val EXPOSURE = 1.6f
  }
}
