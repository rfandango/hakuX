package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.AllianceReader.Companion as At
import com.rfandango.haku_x.companion.AllianceReader.Hero
import com.rfandango.haku_x.companion.AllianceReader.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AllianceTest {
  private val guest = FakeGuest()
  private val reader = AllianceReader()
  private var things = 0

  /** Something in the level, and its number. */
  private fun thing(functions: Int, east: Float = 0f, north: Float = 0f, role: Int = 0): Pair<Int, Int> = with(guest) {
    val at = room(0x420)
    val place = ++things
    val number = 0x500 or place
    int(at, functions, 0x100000)
    float(at + 0x20, east, north)
    byte(at + 0x242, role)
    int(At.WORLD + 4 + place * 4, at)
    int(At.WORLD + 0x834 + place * 4, number)
    int(At.WORLD + 0x810, (2 shl place) - 1)
    at to number
  }

  private fun hero(place: Int, name: String, level: Int): Int = with(guest) {
    val (actor, number) = thing(At.ACTOR)
    int(At.TEAM + place * 4, number)
    float(actor + 0x264, 11.4f, 0f, 51f)
    float(actor + 0x270, 4f)
    float(actor + 0x288, 46f)
    float(actor + 0x40c, .5f)
    val hero = room(0x310)
    int(actor + 0x350, hero)
    int(hero, 2)
    byte(hero + 0x14, level)
    text(hero + 0x1dd, name)
    val numbers = room(0x4c)
    int(hero + 0x120, numbers)
    float(numbers + 0x10, 1f, .5f, 0f)
    int(numbers + 0x3c, 1000)
    actor
  }

  private fun play() = with(guest) {
    int(At.WORLD + 0xc34, 0xff)
    int(At.DISPLAY_STATE, 0x18be)
    int(At.LEVELS + 4, 0, 2960, 6845)
    int(At.BELONGINGS, room(0x7e60).also { int(it + At.COINS, 227) })
    float(At.PLAYER_PLACE, -1721f, 27f)
    text(At.LEVEL_NAME, "Flight Deck")
  }

  @Test
  fun team() = with(guest) {
    play()
    hero(0, "Thor", 1)
    val led = hero(2, "Captain America", 2)
    int(At.LEADERS, 0x502)
    float(led + 0x34, (Math.PI / 2).toFloat())
    val f = read(reader)!!
    assertEquals(227, f[Field.Money])
    assertEquals(2, f[Field.Selected])
    assertEquals(-1721, f[Field.East])
    assertEquals(0, f[Field.Facing])
    assertEquals(listOf("Flight Deck", "Thor", "", "Captain America", ""), f.lines.take(5))
    fun value(place: Int, what: Hero) = f[place * Hero.entries.size + what.ordinal]
    assertEquals(1 or (2 shl 8), value(0, Hero.Level))
    assertEquals(12 shl 16 or 51, value(0, Hero.Health))
    assertEquals(4 shl 16 or 46, value(0, Hero.Energy))
    assertEquals(1960, value(0, Hero.ToNext))
    assertEquals(337, value(0, Hero.Progress))
    assertEquals(50, value(0, Hero.Gauges))
    assertEquals(0xff7f00, value(0, Hero.Colour))
    assertEquals(0, value(1, Hero.Level))
    assertEquals(50 or At.LED, value(2, Hero.Gauges))
    // Nothing is shown over a menu of the game.
    int(At.DISPLAY_STATE, 0x18bf)
    assertNull(read(reader))
  }

  @Test
  fun powerOnAButton() = with(guest) {
    play()
    val hero = memory.apply { begin() }.pointer(hero(0, "Captain America", 1) + 0x350)
    int(At.LEADERS, 0x501)
    // He has learned the talent 7 with the first of its powers, and has that on the second button.
    int(hero + 0x11c, 1)
    short(hero + 0x1c, 7, 1)
    text(hero + 0x124 + 22, "power1")
    short(hero + 0x30e, 3)
    int(At.TALENT_TREE, 1)
    int(At.TALENT_TREE + 8 + 16, 0, 0, 0x3fffffff, 9)
    int(At.TALENT_TREE + 8, 1, 0x3fffffff, 0x3fffffff, 7)
    int(At.TALENT_TREE + 0xbe4, 0x302)
    int(At.TALENT_MASK, 0xff)
    int(At.TALENT_IDS + 2 * 4, 0x302)
    val talent = At.TALENTS + 2 * 0x2c
    val element = room(0x30)
    int(talent + 8, element)
    text(talent + 12, "power1")
    short(element + 12, 2)
    for ((i, word) in listOf("name", "captam_p1", "descname", "Shield Throw").withIndex()) int(element + 16 + i * 4, room(16).also { text(it, word) })
    // It takes 5 of the energy.
    int(At.VALUE_NAMES, 0)
    text(At.VALUE_NAMES + 8 + 12, "captam_p1_pwr")
    short(At.VALUE_IDS, 0x21)
    int(At.VALUE_TREE, 0)
    int(At.VALUE_TREE + 8 + 12, 0x21 shl 16 or (3 shl 3))
    float(At.VALUES, 5f)
    val f = read(reader)!!
    assertEquals("Shield Throw", f.lines[At.POWERS + 1])
    assertEquals(0, f[At.POWERS_AT])
    // More than the 4 that he has.
    assertEquals(At.POWER_THERE or 5 * At.POWER_COST, f[At.POWERS_AT + 1])
  }

  @Test
  fun goalsAndMarks() = with(guest) {
    play()
    hero(0, "Thor", 1)
    int(At.LEADERS, 0x501)
    int(At.PARTS, 5)
    int(At.PARTS + 0x10, 1)
    // The second need not be met, the third is met, and the fourth is of another part.
    int(At.GOAL_COUNT, 5)
    val kinds = listOf(0x83, 3, 0, 0, 0x40)
    for ((i, kind) in kinds.withIndex()) {
      val title = At.GOALS + i * At.GOAL_ROW
      text(title, "Goal $i")
      text(title + 0xa1, "Find %d of %d")
      byte(title + 0x173, i, kind)
      int(title + 0x176, if (i == 3) 6 else 5)
    }
    byte(At.GOAL_STATES, 1, 2, 0x40)
    // The last one of the marks is where nothing is explored.
    val marks = listOf(thing(0, -400f, 200f, role = 2), thing(At.WAY_OUT, 40f, 80f), thing(At.WAY_OUT, 1240f, 80f), thing(0))
    int(At.MARK_COUNT, marks.size)
    int(At.MARKS, *marks.map { it.second }.toIntArray())
    int(AllianceMap.FOG + 4, 1 shl 10)
    short(AllianceMap.FOG + 0x352, 1)
    val f = read(reader)!!
    assertEquals(2, f[Field.Goals])
    assertEquals(listOf("Goal 1", "Find 2 of 3", "Goal 0", "Find 1 of 3"), f.lines.drop(At.GOAL_LINES))
    assertEquals(3 or (2 shl 8), f[At.GOALS_AT])
    assertEquals(3 or (1 shl 8) or At.GOAL_EXTRA, f[At.GOALS_AT + 1])
    assertEquals(2, f[Field.Nearby])
    assertEquals(Mark.Goal.ordinal shl 28 or (-100 and 0x3fff shl 14) or 50, f[At.MARKS_AT])
    assertEquals(Mark.Door.ordinal shl 28 or (10 shl 14) or 20, f[At.MARKS_AT + 1])
  }

  @Test
  fun mapGrowsWithWhatIsExplored() = with(guest) {
    play()
    hero(0, "Thor", 1)
    int(At.LEADERS, 0x501)
    text(AllianceMap.LEVEL_PATH, "act1/heli1")
    val grid = room(AllianceMap.GRID * AllianceMap.GRID * 4)
    for (i in 0 until AllianceMap.GRID * AllianceMap.GRID) int(grid + i * 4, AllianceMap.NO_STRIP)
    val strip = room(16) + 2 // they have no more than even addresses
    int(grid, strip)
    short(strip, 4, 0, 1, 2, 3)
    val points = room(24)
    for ((i, at) in listOf(0 to 0, 200 to 0, 0 to 200, 200 to 200).withIndex()) {
      short(points + i * 6, at.first, at.second)
      byte(points + i * 6 + 4, 255)
    }
    int(AllianceMap.SURFACE + 8, room(4), room(4), points, grid)
    int(AllianceMap.FOG + 4, 1 shl 20)
    assertNotNull(read(reader))
    val first = reader.textures!!
    // 200 each way with a margin of 60 around it, and four of the game's units to a pixel.
    val map = first["map"]!!.image("map")
    assertEquals(81, map.width)
    assertEquals(0, map.pixels[0])
    assertEquals(-1, map.pixels[40 * map.width + 40])
    val place = first["mapat"]!!.image("mapat").pixels
    assertEquals(-60f, Float.fromBits(place[0] shl 16 or (place[1] and 0xffff)))
    read(reader)
    assertSame(first, reader.textures)
    int(AllianceMap.FOG + 4, 1)
    read(reader)
    assertNotSame(first["map"], reader.textures!!["map"])
    assertTrue(reader.textures!!["map"]!!.image("map").pixels[17 * map.width + 63] != -1)
  }
}
