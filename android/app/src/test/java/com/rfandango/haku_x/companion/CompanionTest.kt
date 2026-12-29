package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionTest {
  /** 8 MiB from address 0, but for the first 64 KiB. */
  private class Ram {
    val bytes: ByteBuffer = ByteBuffer.allocate(8 shl 20).order(ByteOrder.LITTLE_ENDIAN)
    val memory = GuestMemory { va, into ->
      if (va < 0x10000 || va + into.size > bytes.capacity()) false
      else true.also { bytes.array().copyInto(into, 0, va, va + into.size) }
    }

    fun int(at: Int, v: Int) = bytes.putInt(at, v)
    fun float(at: Int, v: Float) = bytes.putFloat(at, v)
    fun byte(at: Int, v: Int) = bytes.put(at, v.toByte())
    fun short(at: Int, v: Int) = bytes.putShort(at, v.toShort())
  }

  private val ped = 0x700000

  private fun libertyCity() = Ram().apply {
    byte(0x31ea73, 21)
    byte(0x31ea72, 5)
    int(0x419678, ped)
    int(0x419728, 1234)
    float(ped + 0x2c4, 87.6f)
    float(ped + 0x2c8, 50f)
    int(ped + 0x540, 0x710000)
    int(0x710018, 3)
    float(ped + 4 + 0x10, 1f) // facing east
    float(ped + 4 + 0x30, 100f)
    float(ped + 4 + 0x34, -200f)
    float(0x408ae4, 0f)
    float(0x408ae8, 1f)
  }

  private fun Ram.read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { CityReader(CityReader.LIBERTY_CITY).read(memory, it) }
  }

  @Test
  fun aPlayerOnFoot() {
    val f = libertyCity().read()!!
    assertEquals(listOf(21, 5, 87, 50, 1234, 3), listOf(Field.Hour, Field.Minute, Field.Health, Field.Armour, Field.Money, Field.Wanted).map { f[it] })
    assertEquals(1000, f[Field.East])
    assertEquals(-2000, f[Field.North])
    assertEquals(90, f[Field.Facing])
    assertEquals(0, f[Field.Turned])
    assertEquals(0, f[Field.Vehicle])
  }

  @Test
  fun nothingWithoutAPlayerOrWithValuesThatCantBe() {
    assertEquals(null, Ram().read())
    assertEquals(null, libertyCity().apply { byte(0x31ea73, 99) }.read())
    assertEquals(null, libertyCity().apply { float(ped + 0x2c4, Float.NaN) }.read())
    assertEquals(null, libertyCity().apply { int(0x710018, 40) }.read())
  }

  @Test
  fun aCarHeDrivesHasASpeed() {
    val ram = libertyCity()
    val car = 0x720000
    ram.int(ped + 0x314, car)
    ram.byte(ped + 0x318, 1)
    ram.int(car + 0x1a4, ped)
    ram.float(car + 0x78, 0.5f)
    ram.float(car + 0x200, 750f)
    ram.float(car + 4 + 0x14, 1f)
    val f = ram.read()!!
    assertEquals(listOf(1, 90, 750, 0), listOf(Field.Vehicle, Field.Speed, Field.Condition, Field.East).map { f[it] })
  }

  @Test
  fun markersFromTheNearestOn() {
    val ram = libertyCity()
    for ((i, east) in listOf(400f, 150f).withIndex()) {
      val at = 0x418ea8 + 0x30 * i
      ram.int(at + 4, 4)
      ram.float(at + 0xc, east)
      ram.float(at + 0x10, -200f)
      ram.byte(at + 0x23, 1)
      ram.short(at + 0x2a, 2)
      ram.short(at + 0x2c, i + 7)
    }
    val f = ram.read()!!
    assertEquals(2, f[Field.Nearby])
    assertEquals(listOf(8, 7), (0..1).map { Marker(f, it).icon })
    assertEquals(listOf(1500, 4000), (0..1).map { Marker(f, it).east })
    assertEquals(-2000, Marker(f, 0).north)
  }

  @Test
  fun aValueAcrossTwoPagesAndOneThatIsntThere() {
    val ram = Ram()
    ram.int(0x20ffe, 0x12345678)
    assertEquals(0x12345678, ram.memory.i32(0x20ffe))
    assertEquals(0, ram.memory.i32(0x100))
    assertEquals(0, ram.memory.i32(-4))
    ram.int(0x30000, 0x30001)
    assertEquals(0, ram.memory.pointer(0x30000))
  }

  @Test
  fun aGameIsKnownByItsTitleAndItsBuild() {
    assertEquals(PanelGame.LibertyCity, PanelGame.of(0x5454000e_3fcbd828))
    assertEquals(null, PanelGame.of(0x5454000e_3fcbd829))
    assertEquals(null, PanelGame.of(0))
  }

  @Test
  fun packedData() {
    // "abc", then 6 bytes from 3 back, then the end mark.
    val block = byteArrayOf(20, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), (5 shl 5 or (2 shl 2)).toByte(), 0, 17, 0, 0)
    val b = ByteBuffer.allocate(24 + block.size).order(ByteOrder.LITTLE_ENDIAN)
    b.putInt(0x67a3a1ce).putInt(0).putInt(12 + block.size).putInt(4).putInt(9).putInt(block.size).put(block)
    assertArrayEquals("abcabcabc".toByteArray(), RenderWare.unpack(b.array()))
    val plain = ByteArray(40) { 7 }
    assertTrue(RenderWare.unpack(plain) === plain)
  }

  @Test
  fun aPictureWithAPalette() {
    val b = ByteBuffer.allocate(28 + 24 + 0x5c + 128 + 16).order(ByteOrder.LITTLE_ENDIAN)
    b.putInt(0, 0x16).putInt(12, 1).putInt(16, 4)
    b.putInt(28, 0x15).putInt(32, b.capacity() - 40)
    val at = 28 + 24
    "Font1".forEachIndexed { i, c -> b.put(at + 8 + i, c.code.toByte()) }
    b.putInt(at + 0x48, 0x4500).putShort(at + 0x50, 4).putShort(at + 0x52, 4)
    b.putInt(at + 0x5c + 4 * 5, 0x80ffffff.toInt())
    b.put(at + 0x5c + 128 + 6, 5) // 6 is 110: y bit 0, x bit 1
    val image = RenderWare.pictures(b.array()) { true }.single()
    assertEquals("font1", image.name)
    assertEquals(listOf(4 + 2), image.pixels.indices.filter { image.pixels[it] == 0x80ffffff.toInt() })
    assertFalse(RenderWare.pictures(b.array()) { false }.isNotEmpty())
  }
}
