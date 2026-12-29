package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.SpiderMan2Reader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpiderMan2Test {
  private val guest = FakeGuest()
  private val reader = SpiderMan2Reader()
  private val map = guest.room(0x100)
  private val menus = guest.room(0x40)
  private val story = guest.room(0x400)
  private val regions = guest.room(0x20)

  private fun mark(x: Float, z: Float, kind: Int, flags: Int) = with(guest) {
    room(0x30).also {
      float(it + At.PLACE_OF_MARK, x, 0f, z)
      int(it + At.MARK_KIND, kind, flags)
    }
  }

  private fun region(x: Float, half: Float, flags: Int) = with(guest) {
    val box = room(0x40)
    float(box + At.MIDDLE, x, 0f, 150f)
    float(box + At.HALF, half, half, half)
    room(0x80).also {
      int(it + At.BOX, box)
      byte(it + At.REGION_FLAGS, flags)
    }
  }

  private fun list(at: Int, items: List<Int>) = with(guest) {
    val from = room(items.size * 4 + 4)
    int(from, *items.toIntArray())
    int(at, from, from + items.size * 4)
  }

  private fun play() = with(guest) {
    val (display, gauges, banner, world, game) = List(5) { room(0x200) }
    int(At.DISPLAY, display, menus)
    int(At.WORLD, world)
    int(At.GAME, game)
    int(display + At.GAUGES, gauges)
    int(display + At.MAP, map)
    int(display + At.BANNER, banner)
    int(gauges, At.GAUGES_KIND, 1)
    int(map, At.MAP_KIND, 1)
    float(map + At.SCALE, .01f, Float.MAX_VALUE)
    int(menus + At.OPEN_MENU, -1)
    int(game + At.STORY, story)
    byte(story + At.HAS_MAP, 1)
    val (hero, body, life, actor, things) = List(5) { room(0x200) }
    int(world + At.REGIONS, regions, hero)
    int(hero + At.BODY, body)
    int(hero + At.ACTOR, actor, life)
    int(life + At.HEALTH, 150, 0, 200)
    // He looks north, and is 50 metres north and 20 east of the middle.
    float(body + At.AHEAD, -1f, 0f, 0f)
    float(body + At.PLACE, 1000f, 0f, 170f)
    val legs = room(0x1600)
    int(actor + At.LEGS, legs, things)
    float(legs + At.JUMP_LEAST, .2f, 1f)
    float(legs + At.JUMP_HELD, .6f)
    val reflexes = room(0x600)
    list(things + 4, listOf(room(0x40), reflexes))
    text(reflexes + At.THING_NAME, "SPIDERMANX")
    float(reflexes + At.REFLEXES + At.MOST, 1000f, 3000f, 7000f)
    int(reflexes + At.REFLEXES + At.LEVEL, 1)
    float(reflexes + At.REFLEXES + At.NOW, 750f)
    // The last ones are the player, one that is hidden, one that is not there, and one that is too far away.
    list(map + At.MARKS, listOf(
      mark(500f, 170f, 0, 0x010001), mark(990f, 170f, 2, 1), mark(1000f, 170f, 10, 1), mark(1000f, 180f, 2, 0x01000001),
      mark(1000f, 180f, 2, 0x100), mark(800f, 170f, 2, 1),
    ))
    int(regions, room(0x10).also { int(it, region(1000f, 100f, 0), region(1000f, 60f, At.IS_INSIDE)) })
    int(regions + At.REGION_COUNT, 2)
  }

  @Test
  fun reading() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(listOf(750, 500, 250, 200, 500, 0, 0), listOf(Field.Health, Field.Charging, Field.SlowMotion, Field.East, Field.North, Field.Facing, Field.Indoors).map { f[it] })
    assertEquals(2, f[Field.Nearby])
    val enemy = Marker(f, 0)
    assertEquals(listOf(200, 600, 0xffd23b3b.toInt(), true), listOf(enemy.east, enemy.north, enemy.color, enemy.near))
    val asking = Marker(f, 1)
    assertEquals(listOf(200, 5500, 0xff3cb43c.toInt(), false), listOf(asking.east, asking.north, asking.color, asking.near))
    guest.int(menus + At.OPEN_MENU, 3)
    assertNull(guest.read(reader))
  }

  @Test
  fun withoutMap() {
    play()
    guest.byte(story + At.HAS_MAP, 0)
    assertEquals(1, guest.read(reader)!![Field.Indoors])
    guest.byte(story + At.HAS_MAP, 1)
    // Only the inside is left of the regions.
    guest.int(regions, guest.bytes.getInt(regions) + 4)
    guest.int(regions + At.REGION_COUNT, 1)
    val f = guest.read(reader)!!
    assertEquals(listOf(1, 0), listOf(f[Field.Indoors], f[Field.Nearby]))
  }

  @Test
  fun city() {
    val pack = ByteBuffer.allocate(0xa000).order(ByteOrder.LITTLE_ENDIAN)
    fun text(at: Int, text: String) = text.forEachIndexed { i, c -> pack.put(at + i, c.code.toByte()) }
    fun ints(at: Int, vararg values: Int) = values.forEachIndexed { i, value -> pack.putInt(at + i * 4, value) }
    pack.putInt(16, 0x8800)
    text(0x30, "C20")
    ints(0x30 + 28, 0x13000000, 0)
    pack.putInt(0x8800 + 24, 0x80)
    text(0x8800 + 0x40, "MINIMAP_C20")
    ints(0x8800 + 0x40 + 28, 0x11000000, 0x40, 0x400)
    val at = 0x8800 + 0x80 + 0x40
    // One item, which has one part with a square of 45 metres in the middle.
    ints(at + 8, 1, 0x20)
    ints(at + 0x20, 0x02000234, 0x40)
    ints(at + 0x40 + 8, 1, 0x60)
    ints(at + 0x60, 0, 0x80)
    ints(at + 0x80 + 0x28, 8, 0, 0)
    ints(at + 0x80 + 0x40, 4, 0x100, 96, 0, 24)
    for ((i, corner) in listOf(0f to 0f, 45f to 0f, 45f to 45f, 0f to 45f).withIndex()) {
      val c = at + 0x100 + i * 24
      pack.putFloat(c, SpiderMan2Map.MIDDLE_X + corner.first).putFloat(c + 4, 30f).putFloat(c + 8, SpiderMan2Map.MIDDLE_Z + corner.second)
      pack.putInt(c + 20, 0xff454545.toInt())
    }
    val faces = SpiderMan2Map.shapes { from, size -> pack.array().copyOfRange(from.toInt(), from.toInt() + size) }!!
    assertEquals(2, faces.size)
    val image = SpiderMan2Map.draw(faces)
    val middle = image.pixels.withIndex().filter { it.value == 0xff454545.toInt() }.map { it.index }
    assertEquals(400, middle.size)
    assertEquals(SpiderMan2Map.HEIGHT / 2 * image.width + image.width / 2, middle.first())
    assertTrue(image.pixels.all { it == 0xff454545.toInt() || it == 255 shl 24 })
  }
}
