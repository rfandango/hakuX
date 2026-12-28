package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeyondGoodAndEvilTest {
  private val bytes = ByteBuffer.allocate(16 shl 20).order(ByteOrder.LITTLE_ENDIAN)
  private val memory = GuestMemory { va, into ->
    if (va < 0x10000 || va + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, va, va + into.size) }
  }
  private val reader = BeyondGoodAndEvilReader()
  private val world = 0x900000
  private val display = 0x910000
  private val map = 0x920000
  private var free = 0xa00000

  private fun room(size: Int) = free.also { free += size + 15 and 15.inv() }

  /** Puts something where the game finds it by its number. */
  private fun known(number: Int, thing: Int) {
    val list = BeyondGoodAndEvilReader.LISTS + (number + (number ushr 8) and 0xff) * 16
    if (bytes.getInt(list) == 0) bytes.putInt(list, room(64))
    val count = bytes.getInt(list + 4)
    bytes.putInt(bytes.getInt(list) + count * 8, number).putInt(bytes.getInt(list) + count * 8 + 4, thing).putInt(list + 4, count + 1)
  }

  private fun script(variables: Int) = room(0x50).also { bytes.putInt(it + 0x44, variables) }

  private fun thing(variables: Int): Int {
    val extended = room(0x20)
    bytes.putInt(extended + 4, script(variables))
    return room(0x20).also { bytes.putInt(it + 0x18, extended) }
  }

  private fun texts(number: Int, vararg texts: String) {
    val group = room(16)
    val places = room(texts.size * 4)
    val letters = room(texts.sumOf { it.length + 1 })
    var at = 0
    for ((i, text) in texts.withIndex()) {
      bytes.putInt(places + i * 4, at)
      for (c in text) bytes.put(letters + at++, c.code.toByte())
      bytes.put(letters + at++, 0)
    }
    bytes.putInt(group + 4, texts.size).putInt(group + 8, places).putInt(group + 12, letters)
    known(number, group)
  }

  private fun matrix(x: Float, y: Float) = room(64).also {
    bytes.putFloat(it, 1f).putFloat(it + 0x14, 1f).putFloat(it + 0x28, 1f).putFloat(it + 0x30, x).putFloat(it + 0x34, y)
  }

  private fun play() {
    bytes.putInt(BeyondGoodAndEvilReader.WORLD_SCRIPT, script(world))
    known(BeyondGoodAndEvilReader.DISPLAY_SCRIPT, script(display))
    bytes.putInt(display + BeyondGoodAndEvilReader.SHOWS, 1).putInt(display + BeyondGoodAndEvilReader.PLAYED, 8)
    bytes.putInt(display + BeyondGoodAndEvilReader.FRIEND, 0).putInt(display + BeyondGoodAndEvilReader.HELD, 2)
    bytes.putFloat(world + BeyondGoodAndEvilReader.LIFE + 32, 100f).putFloat(world + BeyondGoodAndEvilReader.MOST_LIFE + 32, 160f)
    bytes.putFloat(world + BeyondGoodAndEvilReader.LIFE, 80f).putFloat(world + BeyondGoodAndEvilReader.MOST_LIFE, 80f)
    bytes.putInt(world + BeyondGoodAndEvilReader.MONEY, 345)
    bytes.putInt(world + BeyondGoodAndEvilReader.PLACE, 0x22).putInt(world + BeyondGoodAndEvilReader.PLACES + 4, 0x22)
    val hers = world + BeyondGoodAndEvilReader.THINGS + 8 * BeyondGoodAndEvilReader.THING_COUNT * 4
    bytes.putInt(hers + 4, 1).putInt(hers + 8, 3).putInt(hers + 12, 5)
    bytes.putInt(display + BeyondGoodAndEvilReader.ICONS + 4, 0xc02c).putInt(display + BeyondGoodAndEvilReader.ICONS + 8, 0xe046)
    texts(BeyondGoodAndEvilReader.PLACE_NAMES, "Elsewhere", "\\c1\\The  Lighthouse")
    texts(BeyondGoodAndEvilReader.THING_NAMES, "", "Dai-jo", "Starkos", "")
  }

  /** A floor with two pieces, each a square of two triangles, of which she has been in the first. */
  private fun floor() {
    bytes.putInt(world + 0x117c, thing(map))
    bytes.putInt(map + 0x30, 1).putInt(map + 4, 40).putInt(map + 0x270, 2)
    bytes.putInt(world + 0x118c + 4, 1 shl 8)
    val points = room(8 * 12)
    val numbers = room(8)
    val colors = room(9 * 4)
    val triangles = room(4 * 20)
    bytes.putInt(colors, 8)
    for (i in 0 until 8) {
      bytes.putFloat(points + i * 12, i / 4 * 20f + i % 2 * 10f).putFloat(points + i * 12 + 4, i / 2 % 2 * 10f)
      bytes.put(numbers + i, (1 + i / 4).toByte()).putInt(colors + 4 + i * 4, 0xff646464.toInt())
    }
    for ((i, n) in listOf(0, 1, 2, 1, 3, 2, 4, 5, 6, 5, 7, 6).withIndex()) bytes.putShort(triangles + i / 3 * 20 + i % 3 * 2, n.toShort())
    val part = room(32)
    bytes.putInt(part, 4).putInt(part + 8, triangles)
    val model = room(64)
    bytes.putInt(model + 8, 8).putInt(model + 0xc, points).putInt(model + 0x20, 1).putInt(model + 0x24, part)
    val visual = room(16)
    bytes.putInt(visual, model).putInt(visual + 0xc, colors)
    val look = room(16)
    bytes.putInt(look, visual).putInt(look + 8, matrix(100f, 0f))
    val pieces = room(0x210)
    bytes.putInt(pieces + 0x204, 8).putInt(pieces + 0x208, numbers)
    val changes = room(16)
    bytes.putInt(changes + 8, pieces)
    val extended = room(32)
    bytes.putInt(extended + 0x1c, changes)
    val floor = room(32)
    bytes.putInt(floor + 0x14, look).putInt(floor + 0x18, extended)
    bytes.putInt(map + 0x38, floor)
    val body = room(16)
    val where = matrix(105f, 5f)
    bytes.putFloat(where + 0x10, -1f).putFloat(where + 0x14, 0f)
    bytes.putInt(body + 0xc, where).putInt(world + 0x3e0 + 32, body)
  }

  private fun read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { reader.read(memory, it) }
  }

  @Test
  fun heartsAndWhatSheCarries() {
    play()
    val f = read()!!
    val points = Field.Points.ordinal
    assertEquals(listOf(5, 8, 345, 2, 0), listOf(Field.Health, Field.Capacity, Field.Money, Field.BagRows, Field.Mapped).map { f[it] })
    assertEquals(listOf(8, 0, 4, 4), f.values.slice(points..points + 3))
    val things = points + BeyondGoodAndEvilGauges.THINGS
    // The third has no name in the game, so it isn't one she knows of.
    assertEquals(listOf(0x1002c, 0x30346), f.values.slice(things..things + 1))
    assertEquals(listOf("The Lighthouse", "", "", "", "", "", "", "Dai-jo", "Starkos"), f.lines)
  }

  @Test
  fun nothingInFilmsAndMenus() {
    assertNull(read())
    play()
    assertNotNull(read())
    bytes.putInt(display + BeyondGoodAndEvilReader.MODE, 4)
    assertNull(read())
    bytes.putInt(display + BeyondGoodAndEvilReader.MODE, 0).putInt(display + BeyondGoodAndEvilReader.SHOWS, 0)
    assertNull(read())
  }

  @Test
  fun theMapHasThePiecesSheHasBeenIn() {
    play()
    floor()
    val f = read()!!
    val first = f.floor!!
    assertEquals(6, first.corners.size)
    assertEquals(0xff787878.toInt(), first.corners.colors[0])
    assertEquals(listOf(80, 80, 90), listOf(Field.East, Field.North, Field.Facing).map { f[it] })
    assertTrue(read()!!.floor === first)
    bytes.putInt(world + 0x118c + 4, 3 shl 8)
    val second = read()!!
    assertEquals(12, second.floor!!.corners.size)
    assertFalse(second[Field.Mapped] == f[Field.Mapped])
  }

  @Test
  fun theMapAsAPicture() {
    val corners = FloorMap.Corners()
    val red = 0xffff0000.toInt()
    val blue = 0xff0000ff.toInt()
    fun square(from: Float, to: Float, z: Float, color: Int) {
      for ((x, y) in listOf(from to from, to to from, from to to, to to from, to to to, from to to)) corners.add(x, y, z, color)
    }
    square(4f, 6f, 1f, blue)
    square(0f, 10f, 0f, red)
    val drawn = FloorMap.draw(FloorMap.Shape(corners, emptyList(), 1))!!
    fun at(x: Float, y: Float) = drawn.pixels[((drawn.top - y) * drawn.scale).toInt() * FloorMap.WIDTH + ((x - drawn.left) * drawn.scale).toInt()]
    assertEquals(listOf(blue, red, red, 0), listOf(at(5f, 5f), at(1f, 1f), at(9f, 5f), at(-.5f, 5f)))
    assertNull(FloorMap.draw(FloorMap.Shape(FloorMap.Corners(), emptyList(), 1)))
  }

  @Test
  fun aTextInLines() {
    assertEquals(listOf("find the", "lighthouse", "now"), BeyondGoodAndEvilGauges.wrapped("find  the lighthouse now", 9f) { it.length.toFloat() })
  }

  @Test
  fun oneBlockOfAnArchive() {
    assertArrayEquals(byteArrayOf(1, 2, 3, 4), RenderWare.block(byteArrayOf(21, 1, 2, 3, 4, 0x11, 0, 0), 4))
    assertArrayEquals(byteArrayOf(9, 9), RenderWare.block(byteArrayOf(9, 9), 2))
  }
}
