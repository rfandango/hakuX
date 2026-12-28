package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.FlatOutReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class FlatOutTest {
  private val guest = FakeGuest()
  private val reader = FlatOutReader()
  private val game = guest.room(0xa00)
  private val race = guest.room(0x40)
  private val display = guest.room(0x800)
  private val drivers = List(2) { guest.room(0xb00) }
  private val entries = List(2) { guest.room(0x400) }

  private fun wide(at: Int, text: String) = guest.short(at, *text.map { it.code }.toIntArray(), 0)

  private fun list(at: Int, all: List<Int>) = with(guest) {
    val first = room(0x20)
    int(first, *all.toIntArray())
    int(at, first, first + all.size * 4)
  }

  /** The player is behind Katie Jackson. */
  private fun start(kind: Int, shown: List<Int> = drivers) = with(guest) {
    int(At.GAME, game)
    int(At.RACES, race)
    int(At.MILES, 1)
    int(game + At.KIND, kind)
    list(game + At.DRIVERS, shown)
    list(race + At.ENTRIES, entries.reversed())
    int(race + At.LAPS, 3)
    int(race + At.TIME, 14310)
    for ((i, driver) in drivers.withIndex()) {
      val car = room(0x700)
      int(driver + At.CAR, car)
      int(driver + At.NUMBER, i + 1, if (i == 0) 1 else 4)
      int(driver + At.COLOUR, if (i == 0) 0xffe8e8e8.toInt() else 0xffcc1414.toInt())
      float(car + At.AHEAD, 1f, 0f, 0f)
      float(car + At.STANDS, if (i == 0) 0f else 250f, 2f, if (i == 0) 0f else 500f)
      float(car + At.NITRO, 1.25f, 5f)
      int(entries[i] + At.WHO, i)
    }
    wide(drivers[0] + At.NAME, "PLAYER")
    int(drivers[0] + At.NAME_ROOM, 7)
    val name = room(0x40)
    wide(name, "KATIE JACKSON")
    int(drivers[1] + At.NAME, name)
    int(drivers[1] + At.NAME_ROOM, 15)
    int(drivers[1] + At.FACE, 2)
    int(drivers[0] + At.DISPLAY, display, 1)
    int(display + At.AIMED_AT, drivers[1])
    int(display + At.SPEED, 66)
    float(display + At.REVS, .618f)
    int(display + At.GEAR, 4)
    float(entries[0] + At.DAMAGE, .25f)
    float(entries[1] + At.DAMAGE, 1.1f)
    byte(entries[1] + At.OUT, 1)
    int(entries[0] + At.LAP, 1)
  }

  @Test
  fun race() {
    assertNull(guest.read(reader))
    start(At.RACE)
    with(guest) {
      val track = room(0x4f00)
      val map = room(0x240)
      val picture = room(0x60)
      val file = room(0x40)
      int(At.TRACK, track)
      int(track + At.MAP, map)
      int(map, 1)
      int(map + At.MAP_PICTURE, picture)
      float(map + At.WEST, -500f, 0f, 500f, 500f, 0f, -500f)
      int(picture + At.FILE_NAME, file)
      text(file, "data/global/map/map_forest2a.tga")
    }
    val f = guest.read(reader)!!
    assertEquals(listOf(2, 2, 2, 3), listOf(f[Field.Rank], f[Field.Cars], f[Field.Lap], f[Field.Laps]))
    assertEquals(listOf(66, 3, 6180, 250, 1, 90), listOf(Field.Speed, Field.Gear, Field.Revs, Field.Nitrous, Field.Miles, Field.Facing).map { f[it] })
    assertTrue(f[Field.Scene] != 0)
    val katie = FlatOutDriver(f, 0)
    val me = FlatOutDriver(f, 1)
    assertEquals(listOf("KATIE JACKSON", "PLAYER"), listOf(katie.name, me.name))
    assertEquals(listOf(0xffcc1414.toInt(), 0, 4), listOf(katie.color, katie.left, katie.face))
    assertEquals(listOf(true, true, false), listOf(katie.wrecked, katie.seen, katie.own))
    assertEquals(listOf(75, 0), listOf(me.left, me.face))
    assertEquals(listOf(true, false, false), listOf(me.own, me.wrecked, me.seen))
    // The map has its upper left corner at -500 and 500.
    assertEquals(listOf(.75f, 0f, .5f, .5f), listOf(katie.east, katie.south, me.east, me.south).map { (it * 100).roundToInt() / 100f })
    // The pause menu puts the display aside.
    guest.int(drivers[0] + At.SHOWS_DISPLAY, 0)
    assertNull(guest.read(reader))
  }

  @Test
  fun derby() {
    start(At.DERBY)
    guest.int(At.SECONDS, 45)
    guest.int(entries[0] + At.LAST_HIT, 10900)
    val f = guest.read(reader)!!
    assertEquals(listOf(0, 0, 45000 - 3410), listOf(f[Field.Scene], f[Field.Laps], f[Field.TimeLeft]))
    assertTrue(FlatOutDriver(f, 1).seen)
  }

  @Test
  fun stunt() {
    start(At.STUNT, drivers.take(1))
    with(guest) {
      int(game + At.STUNT_NUMBER, 3)
      for ((i, name) in listOf("PLAYER", "JACK BENTON").withIndex()) wide(game + At.NAMES + i * At.NAMES_SIZE, name)
      int(race + At.ROUND, 2, 1, 3)
      float(drivers[0] + At.ANGLE, .604f)
      float(entries[0] + At.ATTEMPTS, 0f)
      float(entries[1] + At.ATTEMPTS, 128.55f)
      float(entries[0] + At.ATTEMPTS + At.ATTEMPT_SIZE, 42.049f)
    }
    val f = guest.read(reader)!!
    assertEquals(listOf(3, 2, 3, 48, 4204), listOf(Field.Aim, Field.Lap, Field.Laps, Field.Dial, Field.Score).map { f[it] })
    val jack = FlatOutDriver(f, 0)
    assertEquals(listOf("JACK BENTON", -1, 12855, false), listOf(jack.name, jack.before, jack.last, jack.own))
    assertTrue(FlatOutDriver(f, 1).own)
  }

  @Test
  fun course() {
    // A road of two by four pixels that is as solid as the game has it.
    val image = RwImage("map", 8, 8, IntArray(64) { if (it % 8 in 3..4 && it / 8 in 2..5) 0x60ffffff else 0 })
    val made = FlatOutPictures.course { image }
    val course = made.getValue("course").image("course")
    // Two pixels of nothing around the road, each ten times as large.
    assertEquals(listOf(60, 80), listOf(course.width, course.height))
    assertEquals(0, course.pixels[0] ushr 24)
    assertTrue(course.pixels[40 * 60 + 30] ushr 24 > 100)
    val frame = (made.getValue("frame").image("frame"))
    assertEquals(8 to 1, frame.width to frame.height)
  }
}
