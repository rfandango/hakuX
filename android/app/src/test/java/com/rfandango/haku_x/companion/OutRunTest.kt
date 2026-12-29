package com.rfandango.haku_x.companion

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutRunTest {
  private val bytes = ByteBuffer.allocate(8 shl 20).order(ByteOrder.LITTLE_ENDIAN)
  private val memory = GuestMemory { va, into ->
    if (va < 0x10000 || va + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, va, va + into.size) }
  }
  private val reader = OutRunReader()
  private val car = 0x57d9e0

  /** A road of 101 points, straight to the north and 10 apart, from [x]. */
  private fun way(at: Int, number: Int, x: Float) {
    bytes.putInt(at, number).putInt(at + OutRunReader.WAY_LAST, 100).putInt(at + OutRunReader.WAY_LENGTH, 101)
    for (i in 0..100) bytes.putFloat(at + OutRunReader.WAY_POINTS + i * 16, x).putFloat(at + OutRunReader.WAY_POINTS + i * 16 + 8, -10f * i)
  }

  /** The first of three stages in a drive for the score, of which the other two follow it. */
  private fun drive(mode: Int = OutRunGauges.SCORE) {
    bytes.putInt(OutRunReader.MODE, mode).putInt(OutRunReader.STATE, OutRunReader.PLAYS)
    bytes.putInt(OutRunReader.CARS, car).put(OutRunReader.CAR_USED, 2)
    bytes.putFloat(car + OutRunReader.SPEED, 143.6f).putInt(car + OutRunReader.REVS, 6800).putInt(car + OutRunReader.GEAR, 3)
    bytes.putInt(OutRunReader.TIME_LEFT, 5400).putInt(OutRunReader.TIME, 602)
    val stages = 0x700000
    bytes.putInt(OutRunReader.STAGES, stages).putInt(OutRunReader.STAGE_COUNT, 3).putInt(OutRunReader.VISITED + 4, -1)
    for (i in 0..2) {
      val at = stages + i * OutRunReader.STAGE_SIZE
      bytes.putInt(at + OutRunReader.NUMBER, i).putInt(at + OutRunReader.ROW, if (i == 0) 0 else 1).putInt(at + OutRunReader.COLUMN, if (i == 2) 1 else 0)
      bytes.putInt(at + OutRunReader.LEFT, if (i == 0) 1 else -1).putInt(at + OutRunReader.RIGHT, if (i == 0) 2 else -1)
    }
    bytes.putInt(OutRunReader.ROADS, 0x710000).putInt(0x710000, 1).putInt(0x710004, 0x711000)
    way(0x711000, 7, 0f)
    bytes.putShort(car + OutRunReader.PART, 50)
  }

  private fun read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { reader.read(memory, it) }
  }

  @Test
  fun aDriveForTheScore() {
    drive()
    val f = read()!!
    assertEquals(
      listOf(143, 3, 6800, 90, 10000, 1, 0, -1, -1, -1),
      listOf(
        Field.Speed, Field.Gear, Field.Revs, Field.TimeLeft, Field.LapTime, Field.Lap, Field.Score, Field.Orbs, Field.Aim, Field.Covered,
      ).map { f[it] },
    )
    val stages = List(f[Field.Laps]) { OutRunStage(f.values[Field.Points.ordinal + it]) }
    assertEquals(listOf(true, false, false), stages.map { it.passed })
    assertEquals(listOf(1, 15, 15), stages.map { it.left })
    assertEquals(listOf(0, 0, 1), stages.map { it.column })
  }

  @Test
  fun theRoadAndWhereHeIsOnIt() {
    drive()
    val f = read()!!
    assertEquals(0, f[Field.Facing])
    val me = f.values[Field.Points.ordinal + OutRunGauges.STAGES]
    assertEquals(0x8000, me ushr 16)
    assertEquals(0x8000, me and 0xffff)
    val road = f.road!!
    assertEquals(202, road.size)
    assertEquals(listOf(.5f, 1f, .5f, 0f), listOf(road[0], road[1], road[200], road[201]))
    assertTrue(read()!!.road === road)
  }

  @Test
  fun behindAStageBothWaysOfTheFork() {
    drive()
    val before = read()!![Field.Scene]
    bytes.putInt(car + 0x5c, 1).putInt(car + 0x60, 8)
    bytes.putInt(OutRunReader.ROADS + 4, 0x720000).putInt(0x720000, 4).putInt(0x720004, 0x721000).putInt(0x720008, 0x722000)
    way(0x721000, 8, 0f)
    way(0x722000, 9, 500f)
    val f = read()!!
    assertTrue(f[Field.Scene] != before)
    val road = f.road!!
    assertEquals(2 * 101 * 2 + 2, road.size)
    assertEquals(-1f, road[202])
    // The only way when no fork follows.
    bytes.putInt(car + 0x68, 1)
    assertEquals(202, read()!!.road!!.size)
  }

  @Test
  fun theHeartsOfAMission() {
    drive(OutRunGauges.MISSION)
    bytes.putInt(0x5dbea0, 71).putInt(0x5d67a4, 15).putInt(0x5d67a8, 21).putInt(0x5d6810, 1).putInt(0x5da0c4 + 15 * 0x74, 7).putInt(0x5da0c4 + 21 * 0x74, 64)
    val f = read()!!
    assertEquals(71, f[Field.Orbs])
    val won = Field.Points.ordinal + OutRunGauges.STAGES + OutRunGauges.CARS
    assertEquals(listOf(7, 64, OutRunGauges.UNKNOWN), (0..2).map { f.values[won + it] })
  }

  @Test
  fun nothingOutsideADrive() {
    assertNull(read())
    drive()
    bytes.putInt(OutRunReader.STATE, 35)
    assertNull(read())
    drive()
    bytes.putInt(OutRunReader.TIME_LEFT, -1)
    assertNull(read())
    drive(4)
    assertNull(read())
  }

  /** A group with one texture of 4 by 4, whose lowest row in the file is the picture's upper one. */
  private fun group(): ByteArray {
    val b = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
    b.putInt(0, 0x80).putInt(0xc, 0x28).putInt(0x10, 1).putInt(0x20, 1).putInt(0x24, 0x50)
    b.putInt(0x30, 5).putInt(0x34, 0x40001).putInt(0x40, 0x02200c00)
    b.putShort(0x58 + 20, 0).putShort(0x58 + 22, 0).putShort(0x58 + 24, 4).putShort(0x58 + 26, 1)
    b.putShort(0x88, 0xf800.toShort()).putShort(0x8a, 0x001f).putInt(0x8c, 0x55000000) // the last row in blue
    return b.array()
  }

  @Test
  fun aPictureOfAGroupIsUpright() {
    val packed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(group()) } }.toByteArray()
    val sprites = SpriteGroup.of(packed)
    val image = sprites.picture(0)!!
    assertEquals(listOf(4, 1), listOf(image.width, image.height))
    assertTrue(image.pixels.all { it == 0xff0000ff.toInt() })
    assertNull(sprites.picture(1))
  }

  @Test
  fun aLargerPictureKeepsItsColourAndItsEdge() {
    val white = 0xffffffff.toInt()
    val large = Enlarge.by(3, RwImage("", 6, 6, IntArray(36) { if (it % 6 in 2..3) white else 0 }))
    assertEquals(listOf(18, 18), listOf(large.width, large.height))
    val row = IntArray(18) { large.pixels[9 * 18 + it] }
    assertEquals(white, row[9])
    assertEquals(0, row[0] ushr 24)
    assertEquals(0, row[17] ushr 24)
    assertTrue(row.count { it ushr 24 > 128 } in 5..7)
  }
}
