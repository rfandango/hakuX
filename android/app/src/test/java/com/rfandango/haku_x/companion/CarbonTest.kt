package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.CarbonReader.Companion as At
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarbonTest {
  /** 20 metres a second in second gear, in the middle of the city and heading for the east. */
  private class Drive {
    val guest = FakeGuest()
    val reader = CarbonReader()
    val player = guest.room(0x100)
    val display = guest.room(0x40)
    private val square = CarbonMap.REGIONS[0].square
    val east = 3250f
    val north = 1000f

    /** A car's parts are behind the pointers in a list of its own. */
    fun car(east: Float, north: Float, vararg parts: Pair<Int, Int>) = with(guest) {
      val car = room(0x200)
      val list = room(parts.size * 8 + 8)
      parts.forEachIndexed { i, (number, part) -> int(list + i * 8, number, part) }
      val ends = room(8).also { int(it, list, list + parts.size * 8) }
      int(car + 4, ends)
      int(car + At.BODY_IN_CAR + 4, ends)
      val state = room(0xb0)
      float(state + 0x10, -north, 5f, east)
      float(state + 0xa0, 0f, 0f, 1f)
      int(car + 0x58, room(0x40).also { body -> int(body + 0x30, room(4).also { int(it, state) }) })
      car
    }

    val body = guest.room(0x80).also { guest.float(it + 0x68, 20f) }
    val engine = guest.room(0x120).also { engine ->
      guest.float(engine + 0x118, 4302f)
      guest.int(engine + 0xec, guest.room(0x60).also { guest.float(it + 0x54, 8000f, 7000f) })
      guest.float(engine + 0xa4, .5f)
      guest.int(engine + 0xcc, guest.room(0x20).also { guest.float(it + 0x10, 2f) })
    }
    val gears = guest.room(0x40).also { guest.int(it + 0x38, 3) }
    val driver = guest.room(0x300)
    val fame = guest.room(0x20)
    val own = car(east, north, At.BODY to body, At.ENGINE to engine, At.GEARS to gears, At.DRIVER to driver, At.FAME to fame)
    val profile = guest.room(0x24400)

    init {
      with(guest) {
        int(At.PLAYERS, room(4).also { int(it, player) }, 1, 1)
        int(player + 4, At.PLAYER_KIND)
        int(player + 0x3c, own)
        int(player + 0x6c, display)
        float(player + 0x7c, .25f)
        int(display, At.DISPLAY_KIND, display + 0x10)
        int(display + At.SHOWN, At.ALWAYS)
        int(At.OPTIONS, room(0xe0).also { options -> int(options + 0xd4, room(4).also { int(it, profile) }) })
        byte(profile + At.UNITS, 1)
        int(profile + At.MONEY, 5000)
      }
    }

    fun list(number: Int, vararg cars: Int) = with(guest) {
      val items = room(cars.size * 4)
      int(items, *cars.map { it + At.BODY_IN_CAR }.toIntArray())
      int(At.LISTS + number * At.LIST_SIZE, items, 10, cars.size)
    }

    fun driver(status: Int, index: Int) = status + At.DRIVERS + index * At.DRIVER_SIZE

    fun race(kind: Int, laps: Int, cars: Int): Int = with(guest) {
      val status = room(0x2000)
      val race = room(0x40)
      int(At.STATUS, status)
      int(status + 0xe70, cars)
      int(status + 0xe7c, 1)
      int(status + 0xe84, race)
      int(race + 4, room(0x40).also { byte(it + 0x28, laps); byte(it + 0x2b, kind) })
      byte(race + 0x1f, 1)
      int(At.CARS, room(8).also { int(it, 150, own) }, 64, 1)
      for (i in 0 until cars) {
        int(driver(status, i), 150 + i)
        text(driver(status, i) + 8, if (i == 0) "NOM" else "RIVAL $i")
        int(driver(status, i) + 0x2c, i % 2)
      }
      status
    }

    fun part(east: Float) = square.east(east)
    fun partNorth(north: Float) = square.north(north)
  }

  @Test
  fun `the free ride has the car, the money and the police behind it`() = with(Drive()) {
    var f = guest.read(reader)!!
    assertEquals(listOf(72, 2, 4302, 7000, 8000, 0), listOf(Field.Speed, Field.Gear, Field.Revs, Field.RedLine, Field.DialEnd, Field.Miles).map { f[it] })
    assertEquals(listOf(500, 250, 5000, -1, 0), listOf(Field.Nitrous, Field.SlowMotion, Field.Money, Field.Crew, Field.Heat).map { f[it] })
    assertEquals(listOf(1, part(east), partNorth(north), 90), listOf(Field.Scene, Field.East, Field.North, Field.Facing).map { f[it] })

    // As in a chase that was on the screen, with the game's own numbers.
    val chase = guest.room(0x200)
    guest.int(driver + 0xbc, chase)
    guest.float(chase + 0xc0, 17.15f)
    guest.float(chase + 0x10c, 38f, 45f)
    guest.float(chase + 0x11c, .409f)
    guest.int(chase + 0x150, 7, 1)
    guest.float(fame + 0x1c, 2.065f)
    guest.int(At.HEAT, guest.room(0x30).also { guest.int(it, At.HEAT_KIND); guest.byte(it + 0x28, 1) })
    list(At.POLICE, car(east + 100, north))
    f = guest.read(reader)!!
    assertEquals(0, f[Field.Chase]) // the display does not have it yet
    guest.int(display + At.SHOWN, At.ALWAYS or At.SHOWS_CHASE)
    f = guest.read(reader)!!
    assertEquals(listOf(RoadChase.On.ordinal, 17150, 7, 1, 409, 0, 2065, -1),
      listOf(Field.Chase, Field.ChaseTime, Field.Police, Field.Wrecked, Field.Caught, Field.Backup, Field.Heat, Field.Money).map { f[it] })
    val sign = RoadSign(f, 0)
    assertEquals(listOf(1, RoadMark.Police, part(east + 100), 90), listOf(f[Field.Nearby], sign.kind, sign.east, sign.heading))

    // They have had him for a part of the five seconds.
    guest.float(chase + 0xe8, 2.5f)
    assertEquals(704, guest.read(reader)!![Field.Caught])
    // They have lost him.
    guest.float(chase + 0xe8, 0f)
    guest.float(chase + 0x108, 19f, 19f)
    guest.float(chase + 0x1f4, 30f)
    guest.int(chase + 0x1f8, 1)
    f = guest.read(reader)!!
    assertEquals(listOf(RoadChase.Cooldown.ordinal, 500, 30000), listOf(Field.Chase, Field.Hidden, Field.Backup).map { f[it] })

    guest.int(display + At.SHOWN, 0)
    assertNull(guest.read(reader))
  }

  @Test
  fun `a circuit has its laps, and the drivers with the time to each`() = with(Drive()) {
    val status = race(kind = 1, laps = 3, cars = 4)
    for ((i, rank) in listOf(2, 1, 3, 4).withIndex()) with(guest) {
      val driver = driver(status, i)
      int(driver + 0x34, rank)
      float(driver + 0x3c, 40.5f)
      float(driver + At.TIMES + 40 * 4, 60f + rank * 1.5f)
    }
    guest.byte(driver(status, 3) + 0x41, 1)
    guest.int(driver(status, 0) + 0x4c, 1)
    guest.float(At.CLOCK, 100f)
    guest.float(driver(status, 0) + 0x180, 90f, 55f)
    guest.byte(driver(status, 0) + 0x188, 1)
    list(At.RIVALS, car(east, north + 50))
    val f = guest.read(reader)!!
    assertEquals(RaceText.RANK or RaceText.LAP or RaceText.CLOCK, f[Field.Shown])
    assertEquals(listOf(2, 4, 2, 3, 65000, -1), listOf(Field.Rank, Field.Cars, Field.Lap, Field.Laps, Field.LapTime, Field.Covered).map { f[it] })
    val rows = (0 until f[Field.Board]).map { RoadRacer(f, it) }
    assertEquals(listOf("RIVAL 1", "NOM", "RIVAL 2", "RIVAL 3"), rows.map { it.name })
    assertEquals(listOf(-1500, 0, 1500, null), rows.map { it.gap })
    assertEquals(listOf(false, true, false, false), rows.map { it.own })
    assertEquals(listOf(false, false, true, false), rows.map { it.crew })
    assertEquals(RoadMark.Rival, RoadSign(f, 0).kind)
  }

  @Test
  fun `a drift has the points of all, out of the game's tree`() = with(Drive()) {
    race(kind = At.DRIFT, laps = 2, cars = 1)
    fun node(number: Int, name: String, points: Int, left: Int = 0, right: Int = 0) = guest.room(0x60).also {
      guest.int(it, left, right)
      guest.int(it + 0x10, number)
      guest.int(it + 0x20, points)
      guest.text(it + 0x4c, name)
    }
    val tree = node(2, "LIGHTNING", 900, node(0, "NOM", 28), node(3, "DRIFTWAGON", 5))
    guest.int(At.DRIFT_BOARD, guest.room(0x100).also { guest.int(it + 0xfc, tree) })
    val f = guest.read(reader)!!
    assertEquals(RaceText.POINTS or RaceText.RANK or RaceText.LAP, f[Field.Shown])
    assertEquals(listOf(28, 2, 3, 3, -1), listOf(Field.Score, Field.Rank, Field.Cars, Field.Board, Field.SlowMotion).map { f[it] })
    assertEquals(listOf("LIGHTNING", "NOM", "DRIFTWAGON"), (0..2).map { RoadRacer(f, it).name })
  }

  @Test
  fun `the numbers of names are the game's`() {
    assertEquals(0x94af4029.toInt(), CarbonMap.numberOf("FONT_NFS_BODY"))
    assertEquals(0x2bd9f6bd, CarbonMap.numberOf("FONT_NFS_TITLE"))
    assertEquals(2, CarbonSigns.numberOf(CarbonMap.numberOf("MINIMAP_ICON_EVENT"), 0xf0e600))
    assertEquals(-1, CarbonSigns.numberOf(5, 0))
  }

  @Test
  fun `numbers go into a picture and back`() {
    val image = RoadNumbers(floatArrayOf(1.5f, -3f, 0f, 25600f, -.1f, 2f, 3f, 4f)).image("course")
    assertEquals(8 to 2, image.width to image.height)
    val back = FloatArray(image.pixels.size / 2) { Float.fromBits(image.pixels[2 * it] shl 16 or (image.pixels[2 * it + 1] and 0xffff)) }
    assertArrayEquals(floatArrayOf(1.5f, -3f, 0f, 25600f, -.1f, 2f, 3f, 4f), back, 0f)
  }
}
