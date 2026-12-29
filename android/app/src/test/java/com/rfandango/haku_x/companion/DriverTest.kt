package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.DriverReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriverTest {
  private val guest = FakeGuest()
  private val reader = DriverReader()
  private val display = guest.room(0x1b00)
  private val list = display + At.LIST
  private val values = guest.room(0x80)
  private val map = guest.room(0x600)
  private var widgets = 0

  private fun widget(number: Int, group: Int, shown: Boolean = true): Int = with(guest) {
    (list + At.FIRST + widgets * At.SIZE).also {
      byte(it + At.IS_SHOWN, if (shown) 1 else 0)
      byte(it + At.GROUP, group)
      short(it + At.NUMBER, number)
      int(list + At.COUNT, ++widgets)
    }
  }

  private fun mark(at: Int, kind: Int, x: Float, z: Float, turned: Float, look: Int = 0) = with(guest) {
    int(at, kind)
    float(at + 4, x, 5f, z, 1f, turned)
    int(at + At.LOOK, look)
  }

  private fun play(city: Int = 2) = with(guest) {
    int(At.DISPLAY, display)
    int(display, At.DISPLAY_KIND, 1)
    int(display + At.VALUES, values, map)
    byte(display + At.DRAWN, 1)
    int(values + 4, list)
    int(map, At.MAP_KIND)
    int(At.MISSION, room(0x20).also { int(it, At.MISSION_KIND, 101, 1, 0, 0, city) })
    for (i in 1..4) byte(list + At.GROUPS + i, 1)
    float(values + 0x10, .75f, .3f, .1f)
    int(values + 0x38, 0, 17, 999)
    byte(values + 0x48, 1)
    widget(-1, 1)
    widget(At.HEALTH, 2)
    widget(At.FELONY, 3)
    widget(At.DAMAGE, 1, shown = false)
    mark(map + At.OWN, 1, 1282.8f, 6.9f, .5236f)
    int(map + At.MARK_COUNT, 3)
    mark(map + At.MARKS, At.GOAL, 1662f, -772f, 0f)
    mark(map + At.MARKS + At.MARK_SIZE, At.POLICE, 1000f, 0f, -1.5708f, look = 1)
    mark(map + At.MARKS + At.MARK_SIZE * 2, 9, 0f, 0f, 0f)
  }

  @Test
  fun onFoot() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(listOf(750, 300, 900), listOf(f[Field.Health], f[Field.Heat], f[Field.Condition]))
    assertEquals(DriverGauges.HEALTH or DriverGauges.FELONY or DriverGauges.MAP, f[Field.Shown])
    assertEquals(listOf(1, 17, -1), listOf(f[Field.Held], f[Field.Clip], f[Field.Reserve]))
    assertEquals(0, f[Field.Vehicle])
    // Miami, whose picture has its middle at -250, -150.
    assertEquals(listOf(1, 15328, -1569, 150), listOf(f[Field.Scene], f[Field.East], f[Field.North], f[Field.Facing]))
    assertEquals(2, f[Field.Nearby])
    assertEquals(listOf(19120, 6220), listOf(f.pointX(0), f.pointY(0)))
    assertEquals(DriverGauges.GOAL shl 16 or 180, f[1])
    assertEquals(DriverGauges.CHASING shl 16 or 270, f[3])
    guest.byte(display + At.MENU, 1)
    assertNull(guest.read(reader))
  }

  @Test
  fun onAMission() {
    play(city = 7)
    with(guest) {
      byte(list + At.GROUPS + 6, 1)
      widget(At.KILOMETRES, 1)
      widget(At.CLOCK, 1)
      int(values + 0x34, 88)
      int(values + 0x54, 1, 2, 34)
      int(widget(19, 6) + At.TEXT, room(0x20).also { text -> "Tanner".forEachIndexed { i, c -> short(text + i * 2, c.code) } })
      widget(20, 6)
      float(values + 0x28, .5f)
      byte(map + At.SIREN, 1)
    }
    val f = guest.read(reader)!!
    assertEquals(listOf(1, 88, 0), listOf(f[Field.Vehicle], f[Field.Speed], f[Field.Miles]))
    assertEquals("01:02.34", DriverGauges.time(f[Field.TimeLeft]))
    assertEquals(listOf(1, 2 shl 16 or 500), listOf(f[Field.DriverMeters], f[Field.DriverFirst]))
    assertEquals("Tanner", f.text(DriverGauges.NAMES_AT, DriverGauges.NAME_SIZE))
    assertEquals(1, f[Field.Chase])
    // No city has this number.
    assertEquals(0, f[Field.Scene])
  }

  @Test
  fun listOfFiles() {
    // The first eight bytes of the game's own list, for one file's name and place.
    val list = byteArrayOf(0x5e, 0xb8.toByte(), 0x6f, 0x54, 0x6f, 0x24, 0x27, 0xb5.toByte(), 0, 0, 0, 0)
    val file = ByteBuffer.allocate(16 + 12).order(ByteOrder.LITTLE_ENDIAN).putInt(0x34474d49).putInt(1).putLong(0).put(list).array()
    val index = ByteBuffer.wrap(DriverMap.index(file)).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(0xfa2a8843.toInt(), index.getInt(0))
    assertEquals(0x78ea000, index.getInt(4))
  }

  @Test
  fun city() {
    val found = HashMap<String, RwImage>()
    DriverMap.city(DriverMap.City(0, 0f, 0f, 20, 20), model()) { found[it.name] = it }
    val map = found.getValue("map")
    assertEquals(listOf(160, 160), listOf(map.width, map.height))
    // One triangle of the picture's colour: its corner is in the middle, and x goes to the west.
    assertEquals(0xffff0000.toInt(), map.pixels[90 * 160 + 70])
    assertEquals(0xff000000.toInt(), map.pixels[70 * 160 + 70])
    assertEquals(0xff000000.toInt(), map.pixels[90 * 160 + 90])
    assertArrayEquals(intArrayOf(512, 512), found.getValue("land").let { intArrayOf(it.width, it.height) })
  }

  /** A file with one model of one triangle, whose picture is red all over. */
  private fun model(): ByteArray {
    val b = ByteBuffer.allocate(0x2000).order(ByteOrder.LITTLE_ENDIAN)
    val start = 0x100
    b.putInt(0, 0x4b4e4843).putInt(8, 1).putInt(16, 0x4258444d).putInt(20, start)
    b.putInt(start + 8, 1).putInt(start + 0xc, 0x80)
    b.putInt(start + 0x2c, 0x800).putInt(start + 0x38, 0x400).putInt(start + 0x40, 0x440)
    b.putFloat(start + 0x88, 1 / 500f).putFloat(start + 0x8c, 1 / 500f).putInt(start + 0x80 + 0xa4, 0x300)
    b.putInt(start + 0x300, 0x380).putShort(start + 0x344, 1)
    b.putInt(start + 0x380, 3)
    b.putShort(start + 0x402, 1).putShort(start + 0x404, 2)
    b.putInt(start + 0x440, 3).putInt(start + 0x448, 0x480).putInt(start + 0x44c, 16)
    for ((i, place) in listOf(0 to 0, 200 to 0, 0 to 200).withIndex()) b.putShort(start + 0x480 + i * 16, place.first.toShort()).putShort(start + 0x482 + i * 16, place.second.toShort())
    val materials = start + 0x800
    b.putInt(materials + 0x38, 1).putInt(materials + 0x3c, 0x80).putInt(materials + 0x40, 0x100)
    b.putInt(materials + 0x80 + 24, 0x04410c29)
    for (i in 0 until 16) b.putShort(materials + 0x100 + i * 8, 0xf800.toShort())
    return b.array()
  }
}
