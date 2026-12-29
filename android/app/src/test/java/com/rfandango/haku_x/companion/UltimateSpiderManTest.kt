package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.UltimateSpiderManReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UltimateSpiderManTest {
  private val guest = FakeGuest()
  private val reader = UltimateSpiderManReader()
  private val map = guest.room(0x400)
  private val menus = guest.room(0x40)
  private val game = guest.room(0x200)
  private val world = guest.room(0x400)
  private val actors = guest.room(0x100)
  private val hero = guest.room(0x100)
  private val region = guest.room(0x80)

  private fun mark(x: Float, z: Float, kind: Int, flags: Int = 1, y: Float = 0f) = with(guest) {
    room(0x30).also {
      float(it + At.MARK_PLACE, x, y, z)
      int(it + At.MARK_KIND, kind, flags)
    }
  }

  private fun marks(vararg marks: Int) = with(guest) {
    val list = room(marks.size * 4 + 4)
    int(list, *marks)
    int(map + At.MARKS, list, list + marks.size * 4)
  }

  /** Somebody at a place in the list, and the gauge of that one. */
  private fun gauge(owner: Int, row: Int, look: Int, health: Float, most: Float, yellow: Int = 0) = with(guest) {
    val (gauge, life, level) = List(3) { room(0x210) }
    int(actors + row * 8, owner, 0x4000 + row)
    int(owner + At.LIFE, life)
    float(life + At.HEALTH, health, 0f, most)
    int(gauge + At.OWNER, 0x4000 + row)
    int(gauge + At.LOOK, look)
    int(gauge + At.YELLOW, level)
    byte(level + At.LEVEL_FLAGS, yellow)
    byte(gauge + At.IS_SHOWN, 1)
    gauge
  }

  private fun play() = with(guest) {
    val display = room(0x40)
    int(At.DISPLAY, display, menus)
    int(At.ACTORS, actors)
    int(At.WORLD, world)
    int(At.GAME, game)
    byte(game + At.IS_PLAYED, 1)
    int(menus + At.OPEN_MENU, -1)
    int(map, At.MAP_KIND)
    byte(map + At.IS_MAP_SHOWN, 1)
    float(map + At.HIGHEST, 100f)
    int(display + At.MAP, map, gauge(room(0x100), 3, 1, 30f, 150f), gauge(hero, 2, 4, 91f, 100f, yellow = 4), room(0x60))
    int(world + At.HERO, hero)
    val body = room(0x40)
    int(hero + At.BODY, body)
    int(hero + At.REGION, region)
    // He looks east, and is 50 metres north and 20 east of the middle.
    float(body + At.AHEAD, -1f, 0f, 0f)
    float(body + At.PLACE, -370f, 0f, 150f)
    // The last ones are the player, one that is hidden, one that is not there, and one that is too high.
    marks(
      mark(-470f, 150f, 13), mark(-370f, 140f, 15), mark(-370f, 150f, 0), mark(-370f, 150f, 1, 0x010001), mark(-370f, 150f, 1, 0x100),
      mark(-370f, 150f, 1, y = 101f),
    )
  }

  @Test
  fun reading() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(
      listOf(910, 3, 1, 3, 200, 0, 200, 500, 90, 0),
      listOf(
        Field.Health, Field.Face, Field.Weak, Field.Foe, Field.FoeHealth, Field.PartnerCapacity, Field.East, Field.North, Field.Facing,
        Field.Indoors,
      ).map { f[it] },
    )
    assertEquals(
      listOf(listOf(200, 600, 0xffd53b3b.toInt()), listOf(1200, 500, 0xff24dd26.toInt())),
      List(f[Field.Nearby]) { i -> Marker(f, i).let { listOf(it.east, it.north, it.color) } },
    )
    guest.int(region + At.REGION_FLAGS, 0x100)
    assertEquals(listOf(1, 0), guest.read(reader)!!.let { listOf(it[Field.Indoors], it[Field.Nearby]) })
  }

  @Test
  fun farMarks() {
    play()
    marks(*IntArray(14) { mark(-370f - 30 * it, 150f, 13) })
    // Those after the eleventh are 330 metres away and more.
    assertEquals(11, guest.read(reader)!![Field.Nearby])
    marks(*IntArray(14) { mark(-370f - 10 * it, 150f, 13) })
    assertEquals(14, guest.read(reader)!![Field.Nearby])
  }

  @Test
  fun hidden() {
    play()
    for ((flag, playing) in listOf(game + At.IS_PLAYED to 1, game + At.IS_PAUSED to 0, game + At.IS_BARE to 0, world + At.IS_SCENE to 0)) {
      guest.byte(flag, 1 - playing)
      assertNull(guest.read(reader))
      guest.byte(flag, playing)
    }
    guest.int(menus + At.OPEN_MENU, 2)
    assertNull(guest.read(reader))
  }

  @Test
  fun pictures() {
    val file = ByteBuffer.allocate(0x14000).order(ByteOrder.LITTLE_ENDIAN)
    fun ints(at: Int, vararg values: Int) = values.forEachIndexed { i, value -> file.putInt(at + i * 4, value) }
    fun pack(at: Int, number: Int, colour: Int) {
      ints(at + 0x1c, 0x60)
      // Something else with the same number is before the picture.
      ints(at + 0x30, number, 0x2003, 0, number, 0x9001, 0x100)
      val picture = at + 0x160
      ints(picture, 0x20534444, 0x7c, 0, 4, 8)
      ints(picture + 84, 0x31545844)
      for (block in 0..1) ints(picture + 128 + block * 8, colour, 0)
    }
    ints(0x18, 0x10000)
    ints(0x20, 2 * 0x50 + 0x18)
    ints(0x38, 0x92cbc372.toInt(), 0, 0x1000)
    ints(0x38 + 0x50, 77, 0, 0)
    file.put(0x38 + 0x50 + 0x30, 'C'.code.toByte()).put(0x38 + 0x50 + 0x31, 'D'.code.toByte())
    pack(0x10000, 77, 0x001f)
    pack(0x11000, UltimateSpiderManCity.numberOf("i_hg_peter_icon"), 0xf800)
    val (peter, city) = UltimateSpiderManCity.pictures { at, size -> file.array().copyOfRange(at.toInt(), at.toInt() + size) }
    assertEquals(listOf("peter", 8, 4), listOf(peter.name, peter.width, peter.height))
    assertArrayEquals(IntArray(32) { 0xffff0000.toInt() }, peter.pixels)
    val block = city.pixels.withIndex().filter { it.value == 0xff0000ff.toInt() }.map { it.index }
    assertEquals(listOf("map", 64 * 64, 64 * 864 + 64), listOf(city.name, block.size, block.first()))
  }
}
