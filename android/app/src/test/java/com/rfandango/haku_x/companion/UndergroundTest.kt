package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.UndergroundReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UndergroundTest {
  private val guest = FakeGuest()
  private val reader = UndergroundReader()
  private val player = guest.room(0xa00)
  private val race = guest.room(0x600)
  private val cars = List(2) { guest.room(0x500) }
  private val racers = List(2) { guest.room(0x140) }
  private val mode = guest.room(0x10)
  private val names = listOf("Player 1", "Rosie")

  private fun play() = with(guest) {
    int(At.PLAYERS, 1)
    int(At.PLAYER, player)
    int(At.MODE, mode)
    int(mode, At.DRIVING)
    int(At.RACE, race)
    int(player + 4, cars[0])
    int(cars[0] + 0x18, player)
    // The car: 20 metres a second in second gear, and half a bottle.
    val model = room(0x200)
    float(model + 0x1f4, 6500f, 7000f)
    int(cars[0] + 0x20, model)
    float(cars[0] + 0x3d4, -20f)
    int(cars[0] + 0x3d8, 3)
    float(cars[0] + 0x3e0, 5446f)
    int(cars[0] + 0x3f0, 1000)
    int(cars[0] + 0x3f8, 700, At.NEVER)
    // The race: the second one is a tenth of a lap ahead, and a lap takes a hundred seconds.
    int(race, At.ON)
    int(race + 0x24, 2)
    int(race + At.LAPS, 3)
    val course = room(0x900)
    float(course, 100f)
    for (i in 0..255) float(course + 4 + i * 8, .01f, i * 100 / 256f)
    int(race + At.COURSE, course)
    for (i in 0..1) {
      int(race + At.RACERS + i * 4, racers[1 - i])
      int(racers[i], cars[i])
      int(cars[i] + 0x1c, racers[i])
      byte(racers[i] + 9, 1, 2 - i)
      float(racers[i] + 0x20, if (i == 0) 1.25f else 1.35f)
      val driver = room(0x800)
      int(cars[i] + 0x14, driver)
      text(driver + At.NAME, names[i])
    }
    int(racers[0] + 0x24, 4000)
    int(racers[0] + 0x60, 4 * 65430)
    int(At.CLOCK, 4000 + 4 * 15860)
    // The track, 1000 metres wide.
    val track = room(0xa0)
    int(At.TRACK, track)
    int(At.SETTINGS, 1003)
    text(track, "DT1 - Olympic Square")
    int(track + At.TRACK_NUMBER, 1003)
    float(track + 0x8c, 500f, 1500f, 1000f)
    float(cars[0] + 0x60, 750f, 750f)
    byte(cars[0] + 0x3b5, 0x40)
    float(cars[1] + 0x60, 1000f, 1000f)
    val list = room(0x40)
    int(At.CARS, list)
    int(list + 0x1c, 1)
    int(list + 0x24, 2, cars[0], cars[1])
    float(race + At.START, 1500f, 500f)
  }

  @Test
  fun raceAndMap() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(listOf(44, 2, 5446, 6500, 7000), listOf(Field.Speed, Field.Gear, Field.Revs, Field.RedLine, Field.DialEnd).map { f[it] })
    assertEquals(700, f[Field.Nitrous])
    assertEquals(listOf(2, 3, 2, 2, 15860, 65430), listOf(Field.Lap, Field.Laps, Field.Rank, Field.Cars, Field.LapTime, Field.BestLap).map { f[it] })
    val table = List(f[Field.Board]) { RoadRacer(f, it) }
    assertEquals(listOf("Rosie", "Player 1"), table.map { it.name })
    assertEquals(listOf(false, true), table.map { it.own })
    assertEquals(-10000f, table[0].gap!!.toFloat(), 20f)

    assertEquals("Olympic Square", f.text(RoadSign.COURSE_AT, RoadSign.COURSE_SIZE))
    assertEquals(listOf(-12800, -12800, 0), listOf(Field.East, Field.North, Field.Facing).map { f[it] })
    val signs = List(f[Field.Nearby]) { RoadSign(f, it) }
    assertEquals(listOf(RoadMark.Rival, RoadMark.Start), signs.map { it.kind })
    assertEquals(listOf(0 to 0, 25600 to -25600), signs.map { it.east to it.north })
    assertEquals(listOf(90, -1), signs.map { it.heading })

    guest.int(player + At.OVER, 1)
    assertNull(guest.read(reader))
  }

  @Test
  fun driftHasPoints() = with(guest) {
    play()
    byte(At.DRIFT, 1)
    val points = room(0x40)
    int(player + At.DRIFT_POINTS, points)
    float(points + 0x34, 1234f)
    val entries = List(2) { room(0x20) }
    int(cars[0] + 10, 7)
    for ((i, entry) in entries.withIndex()) {
      int(entry, entries.getOrElse(i + 1) { At.DRIFTERS })
      int(entry + 8, 8 - i)
      float(entry + 0x10, 5000f - i * 1000)
      int(entry + 0x18, room(20).also { text(it, names[1 - i]) })
    }
    int(At.DRIFTERS, entries[0])
    val f = read(reader)!!
    assertEquals(listOf(RaceText.LAP or RaceText.POINTS or RaceText.RANK, 1234, 2, 2, -1), listOf(Field.Shown, Field.Score, Field.Rank, Field.Cars, Field.Nitrous).map { f[it] })
    assertEquals(listOf("Rosie" to 5000, "Player 1" to 4000), List(f[Field.Board]) { RoadRacer(f, it) }.map { it.name to it.gap })
  }

  @Test
  fun lettersAreEnlarged() {
    // One full pixel in the middle of a cell of 3 by 3, twice as large.
    val to = IntArray(36)
    GuestFont.enlarge(floatArrayOf(1f), 0, 1, 1, 1, 2, 1, 1, to, 0, 6, 6, 6)
    assertEquals(0, to[0])
    assertEquals(true, to[14] ushr 24 > 60 && to[14] == to[21])
  }
}
