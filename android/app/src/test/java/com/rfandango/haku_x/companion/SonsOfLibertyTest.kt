package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SonsOfLibertyTest {
  private val bytes = ByteBuffer.allocate(16 shl 20).order(ByteOrder.LITTLE_ENDIAN)

  /** What the title loads is in the window on physical memory, from 0x83000000 on here. */
  private val memory = GuestMemory { va, into ->
    val at = if (va < 0) va - HEAP else va
    if (at < 0x10000 || at + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, at, at + into.size) }
  }
  private val reader = SonsOfLibertyReader()
  private var free = 0x900000

  private fun room(size: Int) = HEAP + free.also { free += size + 15 and 15.inv() }

  private fun int(at: Int, value: Int) { bytes.putInt(if (at < 0) at - HEAP else at, value) }
  private fun short(at: Int, value: Int) { bytes.putShort(if (at < 0) at - HEAP else at, value.toShort()) }
  private fun float(at: Int, value: Float) = int(at, value.toRawBits())
  private fun text(text: String) = room(text.length + 1).also { for ((i, c) in text.withIndex()) bytes.put(it - HEAP + i, c.code.toByte()) }
  private fun task(name: String) = room(0x800).also { int(it + 0x28, text(name)) }

  private val saved = 0x73d040
  private val player = task("raiden.c")
  private val radar = task("radar.c")

  private fun play() {
    int(SonsOfLibertyReader.GAME, saved)
    int(SonsOfLibertyReader.PLAYER, player)
    val first = task("wp_chng2.c")
    int(SonsOfLibertyReader.TASKS + 10 * 100, first)
    int(first, radar)
    short(saved + SonsOfLibertyReader.HEALTH, 80)
    short(saved + SonsOfLibertyReader.HEALTH + 2, 100)
    // 106 of 109 rounds for the SOCOM, 9 of 12 in its magazine, and 2 of 3 rations.
    short(saved + SonsOfLibertyReader.WEAPON, 3)
    short(saved + SonsOfLibertyReader.ITEM, 1)
    int(SonsOfLibertyReader.GEAR + 3 * 4, text("SOCOM"))
    int(SonsOfLibertyReader.GEAR + SonsOfLibertyReader.WEAPON_BITS + 3 * 4, 8)
    int(SonsOfLibertyReader.GEAR + SonsOfLibertyReader.ITEM_NAMES + 4, text("RATION"))
    for ((i, count) in listOf(3 to 106, 3 to 109, 1 to 2, 1 to 3).withIndex()) {
      val counts = room(82)
      int(SonsOfLibertyReader.COUNTS + i * 4, counts)
      short(counts + count.first * 2, count.second)
    }
    int(SonsOfLibertyReader.MAGAZINE, 12)
    int(SonsOfLibertyReader.MAGAZINE + 4, 9)
    int(radar + SonsOfLibertyReader.MODE, 0x5000f)
    float(SonsOfLibertyReader.CENTRE, 1000f)
    float(SonsOfLibertyReader.CENTRE + 8, 2000f)
  }

  private var marks = 0

  private fun mark(x: Float, z: Float, bits: Int, kind: Int, open: Int = 0) {
    val mark = room(0x40)
    val place = room(16)
    float(place, x)
    float(place + 8, z)
    int(mark, marks)
    short(mark + 4, bits)
    short(mark + 6, 0x400)
    short(mark + 8, open)
    short(mark + 10, kind)
    float(mark + 0x14, 6000f)
    int(mark + 0x20, place)
    marks = mark
    int(SonsOfLibertyReader.MARKS, mark)
  }

  /** One part with one chain of three points, and a door. */
  private fun map() {
    val header = room(16)
    val parts = room(0x5c)
    val map = room(16)
    val cube = room(0x34)
    val chain = room(0x20)
    val points = room(3 * 8)
    val count = room(4)
    int(SonsOfLibertyReader.MAPS, map)
    int(SonsOfLibertyReader.MAPS + 4, 0x40000000)
    int(map, header)
    int(map + 4, parts)
    short(header + 2, 1)
    short(parts + 0x50, 1)
    int(parts + 0x54, cube)
    int(cube, 1000)
    int(cube + 4, 2000)
    short(cube + 0x14, 1)
    int(cube + 0x20, chain)
    int(chain + 0x10, points)
    int(chain + 0x18, 3)
    int(chain + 0x1c, count)
    int(count, 3)
    for ((i, p) in listOf(0 to 0, 500 to 0, 500 to -500).withIndex()) {
      short(points + i * 8, p.first)
      short(points + i * 8 + 4, p.second)
      short(points + i * 8 + 6, 1500)
    }
    val doors = room(16)
    val door = room(0x40)
    int(parts + 0x58, doors)
    int(doors, door)
    int(doors + 12, 1)
    int(door, 0x2000000)
    for ((i, v) in listOf(1000, 0, 1000, 1500, 21000, 0, 1000, 1500).withIndex()) int(door + 0x20 + i * 4, v)
  }

  private fun read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { reader.read(memory, it) }
  }

  @Test
  fun lifeAndWhatHeUses() {
    play()
    val f = read()!!
    assertEquals(80, f[Field.Health])
    assertEquals(100, f[Field.Capacity])
    assertEquals(listOf("SOCOM", "RATION"), f.lines)
    assertEquals(3, f[Field.Held])
    assertEquals(SonsOfLibertyReader.FIRST_ITEM + 1, f[Field.Equipped])
    assertEquals(12, f[Field.Magazine])
    assertEquals(9, f[Field.Clip])
    assertEquals(106 shl 16 or 109, f.values[Field.Points.ordinal])
    assertEquals(2 shl 16 or 3, f.values[Field.Points.ordinal + 1])
    // With a suppressor.
    short(saved + SonsOfLibertyReader.STATE_BITS, 0x10)
    assertEquals(22, read()!![Field.Held])
  }

  @Test
  fun hiddenOutsideThePlay() {
    assertNull(read())
    play()
    assertNotNull(read())
    int(SonsOfLibertyReader.PAUSED, 2)
    assertNull(read())
    int(SonsOfLibertyReader.PAUSED, SonsOfLibertyReader.WINDOW)
    assertNotNull(read())
    int(SonsOfLibertyReader.LOADING, 1)
    assertNull(read())
    int(SonsOfLibertyReader.LOADING, 0)
    int(SonsOfLibertyReader.STATUS, 0x40000000)
    assertNull(read())
    int(SonsOfLibertyReader.STATUS, 0)
    int(player + 0x28, text("title.c"))
    assertNull(read())
  }

  @Test
  fun breathAndOtherGauges() {
    play()
    val life = player + SonsOfLibertyReader.LIFE
    short(life + 0x26, 0x20)
    short(life + 0x28, 300)
    short(life + 0x2a, 400)
    val grip = room(0x60)
    for ((i, c) in "GRIP".withIndex()) bytes.put(grip - HEAP + i, c.code.toByte())
    short(grip + 0x18, 1)
    short(grip + 0x1a, 4)
    int(SonsOfLibertyReader.GAUGES, life)
    int(life + 0x3c, grip)
    val f = read()!!
    assertEquals(750, f[Field.Breath])
    assertEquals(1, f[Field.Others])
    assertEquals("GRIP", f.lines[2])
    assertEquals(250, f.values[Field.Points.ordinal + SonsOfLibertyReader.OTHERS_AT])
  }

  @Test
  fun radarHasWallsMarksAndDoors() {
    play()
    map()
    mark(1000f, 2000f, 1, 0)
    mark(3000f, 1000f, 3, 1, 4 shl 8)
    mark(41000f, 2000f, 0x11, 1)
    val f = read()!!
    assertEquals(7, f[Field.Radar])
    assertArrayEquals(floatArrayOf(1000f, 2000f, 0f, 1500f, 1500f, 2000f, 0f, 1500f, 0f), f.walls!!.copyOf(9), 0f)
    assertEquals(18, f.walls!!.size)
    assertEquals(1, f[Field.RoomsShown])
    val reading = SolitonReading(f)
    assertEquals(3, reading.blips.size)
    // Where he has to go is far to the right.
    assertTrue(reading.blips[0].away)
    assertEquals(SonsOfLibertyReader.ACROSS, reading.blips[0].x, SonsOfLibertyReader.STEP)
    val guard = reading.blips[1]
    assertEquals(1, guard.kind)
    assertEquals(2000f, guard.x, 0f)
    assertEquals(-1000f, guard.y, 0f)
    assertTrue(guard.sees)
    assertEquals(4, guard.angle)
    assertEquals(0x400, guard.direction)
    assertEquals(6000f, guard.reach, 0f)
    assertEquals(0f, reading.blips[2].x, 0f)
    // The door ends at the radar's edge.
    val door = reading.doors.single()
    assertEquals(0f, door.x, 0f)
    assertEquals(-1000f, door.y, 0f)
    assertEquals(SonsOfLibertyReader.ACROSS, door.x2, 0f)
    assertTrue(door.locked)
    assertFalse(door.elsewhere)
    // The walls are read once for an area.
    assertSame(f.walls, read()!!.walls)
  }

  @Test
  fun alertHasNoRadar() {
    play()
    val bar = room(0x90)
    int(radar + SonsOfLibertyReader.BAR, bar)
    float(bar + 0x84, 42f)
    int(radar + SonsOfLibertyReader.MODE, 1)
    int(radar + SonsOfLibertyReader.RADAR_PHASE, AlertPhase.Alert.ordinal)
    val f = read()!!
    assertEquals(AlertPhase.Alert.ordinal, f[Field.Phase])
    assertEquals(350, f[Field.Alarm])
    assertEquals(1, f[Field.Radar])
  }

  /** The game's three packs of pictures, each on a texture of 64 by 64 with one picture. */
  @Test
  fun picturesOnceAllAreThere() {
    play()
    val numbers = listOf(SonsOfLibertyReader.GEAR_PACK, SonsOfLibertyReader.RADAR_PACK, SonsOfLibertyReader.TYPE_PACK)
    for ((i, number) in numbers.withIndex()) {
      val pack = room(0x340)
      val header = room(0x20)
      val record = room(0x90)
      val texture = room(16)
      val data = room(64 * 64)
      int(SonsOfLibertyReader.PACKS + i * 4, pack)
      int(pack + 0x328, number)
      int(pack + 0x334, header)
      int(pack + 0x338, record)
      int(header + 16, 1)
      // 8 by 4 at 16, 32.
      for ((k, v) in listOf(16.5f, 32.5f, 7f, 3f).withIndex()) float(record + k * 4, v / 64)
      int(record + 16, 0x015e24)
      int(record + 0x80, texture)
      int(texture + 4, data and 0x7fffffff)
      int(texture + 12, 0xf shl 8 or (6 shl 20) or (6 shl 24))
      int(data, 0x12345678)
      assertNull(read()!!.sheets)
      int(SonsOfLibertyReader.PACK_COUNT, i + 1)
    }
    val sheets = read()!!.sheets!!
    assertSame(sheets, read()!!.sheets)
    assertEquals(64, sheets.gear.width)
    assertEquals(0x12345678, sheets.gear.data.getInt(0))
    val cell = sheets.gear.cells.getValue(0x015e24)
    assertEquals(listOf(16, 32, 8, 4), listOf(cell.x, cell.y, cell.width, cell.height))
  }

  @Test
  fun linesAreCutAtTheEdge() {
    assertArrayEquals(floatArrayOf(-10f, 0f, 10f, 0f), SonsOfLibertyReader.clipped(-30f, 0f, 50f, 0f, 10f, 5f), 1e-4f)
    assertNull(SonsOfLibertyReader.clipped(-30f, 6f, 50f, 6f, 10f, 5f))
    assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), SonsOfLibertyReader.clipped(1f, 2f, 3f, 4f, 10f, 5f), 0f)
  }

  private companion object {
    val HEAP = 0x83000000.toInt()
  }
}
