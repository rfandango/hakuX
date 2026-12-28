package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.Underground2Reader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Underground2Test {
  private val guest = FakeGuest()
  private val reader = Underground2Reader()
  private val player = guest.room(0xa00)
  private val display = guest.room(0x100)
  private val cars = List(2) { guest.room(0xa00) }
  private val result = guest.room(0x100)
  private val minimap = guest.room(0x40)
  private var last = minimap

  /** In the city, with 1234 dollars. */
  private fun drive() = with(guest) {
    int(At.STATE, At.IN_THE_CITY)
    int(At.PLAYERS, 1)
    int(At.PLAYER, player)
    int(At.MANAGER, room(4).also { int(it, 4) })
    int(player + 4, cars[0])
    int(player + At.DISPLAY, display)
    int(player + At.WANTED, At.DRIVES)
    int(display, At.DISPLAY_KIND)
    int(cars[0] + 0x18, player, result)
    int(result, cars[0])
    int(At.MODE, At.CAREER)
    int(At.MONEY, 1234)
    // 20 metres a second in second gear, and a bottle and a half.
    val model = room(0x200)
    float(model + 0x1f4, 6500f, 7000f)
    int(cars[0] + 0x20, model)
    float(cars[0] + At.SPEED, 20f)
    int(cars[0] + At.GEAR, 3)
    float(cars[0] + At.REVS, 4302f)
    int(cars[0] + At.BOTTLE, 1000, 0, 1500, 0)
    // The map, 1000 metres wide. He is in its middle and heads for the north.
    val track = room(0xc0)
    int(At.MINIMAP, minimap)
    int(minimap, minimap)
    int(minimap + 0x14, track)
    int(At.TRACK, 4000)
    int(track + 0x88, 4000 shl 16)
    float(track + 0xac, 0f, 1000f, 1000f)
    float(cars[0] + 0x50, 500f, 500f)
    int(cars[0] + At.FACING, 0x4000)
    int(At.CARS, room(0x40).also { int(it + 0x18, 2, cars[0], cars[1]) })
  }

  /** Something on the game's map. */
  private fun mark(kind: Int, id: Int, east: Float, north: Float, away: Boolean = false) = with(guest) {
    val item = room(0x20)
    val look = room(8)
    val image = room(0x30)
    val drawn = room(0x24)
    int(item, last, 0, id)
    float(item + 12, east, north)
    int(item + 0x1c, look)
    int(look, image, kind)
    int(image + 0x2c, drawn)
    int(drawn, 0x12, 0x34, 0x56)
    float(drawn + 0x20, if (away) At.AWAY else 10f)
    int(minimap, item)
    last = item
  }

  @Test
  fun city() = with(guest) {
    assertNull(read(reader))
    drive()
    mark(11, 0, 1000f, 500f)
    mark(12, 0, 0f, 0f, away = true)
    mark(3, 100, 0f, 0f)
    short(cars[1] + 10, 100)
    byte(cars[1] + At.ACTIVE, 1)
    float(cars[1] + 0x50, 250f, 500f)
    val f = read(reader)!!
    assertEquals(listOf(44, 2, 4302, 6500, 8000, 1500, 1234), listOf(Field.Speed, Field.Gear, Field.Revs, Field.RedLine, Field.DialEnd, Field.Nitrous, Field.Money).map { f[it] })
    assertEquals(listOf(4000, 0, 0, 0, 0), listOf(Field.Scene, Field.East, Field.North, Field.Facing, Field.Shown).map { f[it] })
    val signs = List(f[Field.Nearby]) { RoadSign(f, it) }
    assertEquals(listOf(RoadMark.Rival, RoadMark.CarLot), signs.map { it.kind })
    assertEquals(listOf(-12800 to 0, 25600 to 0), signs.map { it.east to it.north })
    assertEquals(0xff563412.toInt(), signs[1].color)
    // In a menu.
    int(player + At.WANTED, 0)
    assertNull(read(reader))
  }

  /** Two roads of four points each. He comes along the first one, turns off at its third point, and goes to the end of the second. */
  @Test
  fun wayToTheGoal() = with(guest) {
    drive()
    mark(11, 0, 700f, 900f)
    val roads = List(2) { room(0x8c + 4 * At.POINT_SIZE) }
    fun point(road: Int, index: Int) = roads[road] + 0x8c + index * At.POINT_SIZE
    for (road in 0..1) {
      int(At.ROADS + road * 4, roads[road])
      short(roads[road] + 0x34, 4)
      for (i in 0..3) {
        if (road == 0) float(point(0, i), 500f + i * 100, 500f) else float(point(1, i), 700f, 600f + i * 100)
        int(point(road, i) + 0xc, road)
        int(point(road, i) + 0x1c, -1)
      }
    }
    // The first turning is only passed.
    val turnings = room(0x40)
    int(At.TURNINGS, turnings, 2)
    short(turnings + 4, 0, 1, 1, 0)
    short(turnings + 0x20 + 4, 0, 2, 1, 0)
    int(At.ROUTE_STATE, 2)
    int(At.ROUTE, point(0, 0), point(1, 3))
    short(At.ROUTE + At.ENTRIES, 0, 0x2001)
    byte(At.ROUTE + 0xb9, 2)
    float(At.GOAL, 700f, 900f)
    byte(At.GOAL + 9, 1)
    float(cars[0] + 0x50, 600f, 510f)
    val f = read(reader)!!
    val square = MapSquare(0f, 1000f, 1000f)
    assertEquals(listOf(600f to 500f, 700f to 500f, 700f to 900f).map { (east, north) -> square.pack(east, north) }, List(f[Field.Route]) { f[RoadSign.ROUTE_AT + it] })
    assertEquals(true, RoadSign(f, 0).goal)
  }

  @Test
  fun race() = with(guest) {
    drive()
    int(At.MODE, 2)
    val race = room(0xc00)
    int(At.RACE, race)
    int(At.RACE_KIND, 1)
    int(race + 0x24, 2)
    val other = room(0x100)
    int(race + At.RACERS, other, result)
    int(race + At.LAPS, 3)
    byte(result + 9, 1, 2)
    int(result + 0x30, 4000)
    int(result + 0x6c, 4 * 65430)
    int(At.CLOCK, 4000 + 4 * 15860)
    val board = room(0x180)
    int(display + At.BOARD, board)
    int(board + 0x18, At.TABLE)
    int(board + 0x158, 1, 0)
    int(board + 0x170, 2)
    for ((i, name) in listOf("LL", "Kriby").withIndex()) {
      int(board + 0x20 + i * 0x34, 2 - i, 0, -i * 4 * 5521)
      text(board + 0x20 + i * 0x34 + 12, name)
    }
    val f = read(reader)!!
    assertEquals(-1, f[Field.Money])
    assertEquals(listOf(2, 3, 2, 2, 15860, 65430), listOf(Field.Lap, Field.Laps, Field.Rank, Field.Cars, Field.LapTime, Field.BestLap).map { f[it] })
    val table = List(f[Field.Board]) { RoadRacer(f, it) }
    assertEquals(listOf("Kriby" to -5521, "LL" to 0), table.map { it.name to it.gap })
    assertEquals(listOf(false, true), table.map { it.own })
  }

  @Test
  fun courseIsWhatIsWhite() {
    val picture = RoadCoursePicture { RwImage(it, 4, 4, IntArray(16) { i -> if (i == 5 || i == 10) -1 else 0xff808080.toInt() }) }
    val pixels = picture.image("course").pixels
    val numbers = FloatArray(pixels.size / 2) { Float.fromBits(pixels[2 * it] shl 16 or (pixels[2 * it + 1] and 0xffff)) }
    assertEquals(RoadCourse(-12800f, -12800f, 12800f, 12800f), RoadCourse.of(numbers))
  }
}
