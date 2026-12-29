package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.ScarfaceReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScarfaceTest {
  private val guest = FakeGuest()
  private val reader = ScarfaceReader()
  private val player = guest.room(0x400)
  private val table = guest.room(0x480)
  private val objects = guest.room(0x40)
  private val parts = ArrayList<Int>()
  private val numbers = HashMap<Int, Int>()

  private val map = part(At.MAP_PART)
  private val health = part(At.HEALTH_PART)
  private val dialog = part(At.DIALOG_PART, shown = false)

  init {
    guest.int(At.PLAYER, player)
    guest.int(player, At.CHARACTER)
    guest.int(At.VALUES, guest.room(0x20).also { guest.int(it + 0x14, table) })
    guest.int(At.OBJECTS, objects)
    guest.int(At.OBJECTS + 8, 0x10007)
    for (value in listOf(At.DIRTY_CASH to 1500, At.CLEAN_CASH to 20, At.PRODUCT to 3, At.HEALTH to 600, At.HEALTH + 1 to 800))
      whole(value.first, value.second)
    for (value in listOf(At.IN_RAGE, At.IN_VEHICLE, At.VEHICLE_KIND, At.WEAPON, At.ROUNDS, At.SPARE_ROUNDS, At.GRENADES)) whole(value, 0)
    for (value in listOf(At.COP_HEAT, At.GANG_HEAT, At.BALLS)) {
      fraction(value, 0f)
      fraction(value + 1, 1000f)
    }
    guest.int(At.REGION, 24, At.READY)
    stand(-1850f, 5f, -920f)
  }

  private fun entry(value: Int, kind: Int) = numbers.getOrPut(value) {
    guest.room(4).also { guest.int(table + 4 + value * 8, it, 0xee0100 or kind) }
  }

  private fun whole(value: Int, number: Int) = guest.int(entry(value, 0), number)
  private fun fraction(value: Int, number: Float) = guest.float(entry(value, 1), number)

  private fun part(kind: Int, shown: Boolean = true, name: Int = 0): Int = guest.room(0xb0).also {
    guest.int(it, kind)
    guest.int(it + 0xc, name)
    guest.int(it + At.PART_FLAGS, 0xee80 or if (shown) 0x1d else 0xd)
    parts += it
  }

  private fun stand(x: Float, y: Float, z: Float) {
    guest.float(player + At.FORWARD, 1f, 0f, 0f)
    guest.float(player + At.PLACE, x, y, z)
  }

  private fun read(): GamePanelFrame? {
    val list = guest.room(parts.size * 4 + 4)
    guest.int(list, *parts.toIntArray())
    guest.int(At.DISPLAY, guest.room(0x20).also { guest.int(it + 8, list, list + parts.size * 4) })
    return guest.read(reader)
  }

  private fun something(number: Int, size: Int) = guest.room(size).also { guest.int(objects + (number and 0x3fff) * 8, it, number) }

  @Test fun readsWhatTheGameShows() {
    part(At.MONEY_PART, name = At.DIRTY_CASH_NAME)
    part(At.MONEY_PART)
    part(At.HEAT_PART, shown = false, name = At.COPS_NAME)
    part(At.WEAPON_PART)
    fraction(At.BALLS, 250f)
    whole(At.WEAPON, 12)
    whole(At.ROUNDS, 30)
    whole(At.SPARE_ROUNDS, 120)
    whole(At.GRENADES, 2)
    val f = read()!!
    assertEquals(
      ScarfaceGauges.MAP or ScarfaceGauges.HEALTH or ScarfaceGauges.CASH or ScarfaceGauges.BANK or ScarfaceGauges.WEAPON, f[Field.Shown],
    )
    assertEquals(listOf(600, 800, 1500, 20, 3, 250), listOf(Field.Health, Field.Capacity, Field.Money, Field.Bank, Field.Drugs, Field.Balls).map { f[it] })
    assertEquals(listOf(12, 30, 120, 2), listOf(Field.Held, Field.Clip, Field.Reserve, Field.Magazine).map { f[it] })
    assertEquals(listOf(ScarfaceMap.MIAMI, 90, -12500, -2950), listOf(Field.Scene, Field.Facing, Field.East, Field.North).map { f[it] })
    // Blades have no rounds, and neither has a weapon that the game shows no number for.
    whole(At.WEAPON, 2)
    assertEquals(-1, read()!![Field.Clip])
    whole(At.WEAPON, 12)
    whole(At.SPARE_ROUNDS, 999)
    assertEquals(-1, read()!![Field.Reserve])
  }

  @Test fun thereIsNothingInMenusAndFilms() {
    assertNotNull(read())
    guest.int(dialog + At.PART_FLAGS, 0x1d)
    assertNull(read())
    guest.int(dialog + At.PART_FLAGS, 0xd)
    guest.int(map + At.LARGE_MAP + 4, 1)
    assertNull(read())
    guest.int(map + At.LARGE_MAP + 4, 0)
    val loading = part(At.LOADING_PART)
    assertNull(read())
    guest.int(loading + At.PART_FLAGS, 0)
    assertNotNull(read())
    guest.int(map + At.PART_FLAGS, 0xd)
    guest.int(health + At.PART_FLAGS, 0xd)
    assertNull(read())
    // A rage has none of the game's display either.
    whole(At.IN_RAGE, 1)
    val f = read()!!
    assertEquals(ScarfaceGauges.HEALTH or ScarfaceGauges.BALLS, f[Field.Shown])
    assertEquals(1, f[Field.Raging])
  }

  @Test fun facesTheWayOfWhatHeDrives() {
    val car = something(0x10003, 0x100)
    guest.int(player + At.HIS_VEHICLE, 0x10003)
    whole(At.IN_VEHICLE, 1)
    whole(At.VEHICLE_KIND, 1)
    fraction(At.VEHICLE_HEALTH, 40f)
    fraction(At.VEHICLE_HEALTH + 1, 100f)
    guest.float(car + At.FORWARD, 0f, 0f, -1f)
    val body = guest.room(0x80)
    val motion = guest.room(0x60)
    guest.int(car + At.BODY, body)
    guest.int(body + At.BODY_MOTION, motion)
    guest.float(motion + At.VELOCITY, 0f, 0f, -20f)
    var f = read()!!
    assertEquals(listOf(1, 400, 180, 0), listOf(Field.Vehicle, Field.Condition, Field.Facing, Field.Speed).map { f[it] })
    guest.byte(body + At.BODY_MOVES, 1)
    f = read()!!
    assertEquals(72, f[Field.Speed])
    // Its number is another one's by now.
    guest.int(objects + 3 * 8 + 4, 0x14003)
    f = read()!!
    assertEquals(listOf(0, 90), listOf(Field.Vehicle, Field.Facing).map { f[it] })
  }

  @Test fun marksOnTheRimComeFirst() {
    val icons = List(3) { guest.room(0x50) }
    val list = guest.room(12)
    guest.int(At.ICONS, list, list + 12)
    guest.int(At.ICONS_READY - 4, icons[0], 1)
    icons.forEachIndexed { i, icon ->
      val shown = guest.room(0x20)
      guest.int(list + i * 4, shown)
      guest.int(shown, icon, icon)
      guest.byte(shown + At.ICON_LEVEL, 1)
      guest.int(icon, At.ICON)
      guest.int(icon + At.ICON_OF, 0x10004 + i)
      guest.int(icon + At.ICON_NUMBER, 15 + i)
    }
    guest.byte(icons[1] + At.ICON_FLAGS, At.WAITS_ON_RIM)
    guest.byte(icons[2] + At.ICON_FLAGS, At.WAITS_ON_RIM or At.IS_A_PLACE)
    guest.float(something(0x10004, 0x80) + At.PLACE, -1850f, 5f, -910f)
    guest.float(something(0x10005, 0x80) + At.PLACE, -1850f, 20f, -625f)
    // Farther than the numbers have room for.
    guest.float(something(0x10006, 0x80) + At.PLACE_OF_PLACE, -1850f, 5f, 19000f)
    val f = read()!!
    assertEquals(3, f[Field.Nearby])
    val marks = List(3) { Marker(f, it) }
    assertEquals(listOf(16, 17, 15), marks.map { it.icon })
    assertEquals(listOf(false, false, true), marks.map { it.near })
    assertEquals(listOf(1, 0, 0), marks.map(ScarfaceGauges::level))
    assertEquals(listOf(-12500 to 0, -12500 to 16550, -12500 to -2850), marks.map { it.east to it.north })
  }

  @Test fun thePoliceHaveCirclesAndATrack() {
    val circle = part(At.CIRCLE_PART)
    part(At.CIRCLE_PART, shown = false)
    guest.float(circle + At.CIRCLE, -1800f, 0f, -900f, 250f)
    val frame = part(At.FRAME_PART)
    val track = guest.room(0x40)
    guest.int(frame + At.TRACK, track)
    guest.int(track, At.TRACK_CLASS)
    guest.float(track + At.TRACK_PLACE, 159.62f)
    val f = read()!!
    assertEquals(1596, f[Field.Seen])
    assertEquals(1, f[Field.Circles])
    val shown = ScarfaceGauges.Companion.Circle(f, 0)
    assertEquals(listOf(-12000, -2750, 2500), listOf(shown.east, shown.north, shown.radius))
    guest.float(circle + At.CIRCLE + 12, Float.NaN)
    assertNull(read())
  }

  @Test fun aBuildingHasAMapForEachFloor() {
    assertEquals(ScarfaceMap.MIAMI, read()!![Field.Scene])
    val floors = List(3) { guest.room(0x30).also { at -> guest.int(at, At.DRAWN) } }
    val maps = guest.room(0x14)
    val list = guest.room(36)
    floors.forEachIndexed { i, floor -> guest.int(list + i * 12, floor) }
    guest.int(maps, list, list + 36)
    guest.int(At.MAPS + 20 * At.MAP_SIZE, 15, 0, At.IS_REGION, 0, 3, maps)
    guest.int(At.REGION, 15)
    floors.forEachIndexed { i, floor -> guest.float(floor + At.FAINTNESS, if (i == 1) 0f else .5f) }
    // The last map stays until the game has the new one.
    assertEquals(ScarfaceMap.MIAMI, read()!![Field.Scene])
    guest.byte(maps + 0x10, 1)
    stand(-2250f, 5f, -1700f)
    val f = read()!!
    assertEquals(listOf(121, 50, 50), listOf(Field.Scene, Field.East, Field.North).map { f[it] })
    // The islands are a part of the world of their own, and so is the first mission.
    guest.int(At.REGION, 24)
    stand(-2925f, 5f, -8290f)
    assertEquals(ScarfaceMap.ISLANDS, read()!![Field.Scene])
    stand(-9369f, 5f, -8073f)
    assertEquals(0, read()!![Field.Scene])
    guest.int(At.LOADED_REGIONS, At.TUTORIAL_REGION)
    assertEquals(ScarfaceMap.TUTORIAL, read()!![Field.Scene])
  }

  // ---- The disc ----

  private fun bytes(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
    ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

  private fun chunk(kind: Int, own: ByteArray, inside: ByteArray = ByteArray(0)) =
    bytes(12) { putInt(kind).putInt(12 + own.size).putInt(12 + own.size + inside.size) } + own + inside

  @Test fun namesHaveTheOrderOfThePlaces() {
    val rows = bytes(24) { putInt(1).putInt(5000).putInt(70).putInt(2).putInt(3000).putInt(60) }
    val names = bytes(8) {} + listOf("frontend\\A.p3d", "b").map { name ->
      bytes(16 + name.length + 1 + 3) { position(12); putInt(name.length + 1); put(name.toByteArray()) }
    }.reduce(ByteArray::plus)
    assertEquals(mapOf("frontend\\a.p3d" to (3000 to 60), "b" to (5000 to 70)), ScarfacePictures.places(rows, names, 2))
  }

  @Test fun drawsAMapOutOfItsStrips() {
    // A square of 40 metres in the middle, in one strip with a corner said twice.
    val places = listOf(-20 to -20, -20 to 20, 20 to -20, 20 to 20)
    val mesh = chunk(0x10005, bytes(4 + 48) { putInt(4); for ((x, z) in places) putFloat(-9369f + x).putFloat(1f).putFloat(-8073f + z) }) +
      chunk(0x10008, bytes(4 + 16) { putInt(4); repeat(4) { putInt(0x00102030) } }) +
      chunk(0x1000a, bytes(4 + 20) { putInt(5); for (i in intArrayOf(0, 1, 2, 2, 3)) putInt(i) } )
    val file = chunk(1, ByteArray(0), chunk(0x10020, ByteArray(8), mesh))
    val map = ScarfacePictures.map(ScarfaceMap.TUTORIAL, listOf(file))!!
    assertEquals(192 to 224, map.width to map.height)
    fun at(x: Int, y: Int) = map.pixels[(112 + y) * 192 + 96 + x]
    assertEquals(0xff102030.toInt(), at(-8, 0))
    assertEquals(ScarfaceGauges.SEA, at(-12, 0))
    assertFalse(map.pixels.any { it ushr 24 != 255 })
    assertNull(ScarfacePictures.map(5, listOf(file)))
  }
}
