package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BurnoutTest {
  private val bytes = ByteBuffer.allocate(16 shl 20).order(ByteOrder.LITTLE_ENDIAN)
  private val memory = GuestMemory { va, into ->
    if (va < 0x10000 || va + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, va, va + into.size) }
  }

  private fun car(at: Int, x: Float, z: Float) {
    bytes.putFloat(at + BurnoutReader.PLACE, x).putFloat(at + BurnoutReader.PLACE + 8, z)
  }

  private fun race() {
    bytes.putInt(BurnoutReader.CARS - 8, 6).putInt(BurnoutReader.CARS - 4, 3)
    bytes.putInt(BurnoutReader.CARS, BurnoutReader.PLAYER)
    for (i in 0..1) bytes.putInt(BurnoutReader.CARS + 4 + i * 4, BurnoutReader.RIVALS + i * BurnoutReader.RIVAL_SIZE)
    car(BurnoutReader.PLAYER, 100f, 200f)
    // He drives towards +x at 50 m/s.
    bytes.putFloat(BurnoutReader.PLAYER + BurnoutReader.AHEAD, 1f)
    bytes.putFloat(BurnoutReader.PLAYER + BurnoutReader.SPEED, 50f).putFloat(BurnoutReader.GAUGE_SPEED, 49.5f)
    car(BurnoutReader.RIVALS, 130f, 200f)
    car(BurnoutReader.RIVALS + BurnoutReader.RIVAL_SIZE, 100f, 210f)
  }

  private fun read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { BurnoutReader().read(memory, it) }
  }

  @Test
  fun speedAndRivals() {
    assertNull(read())
    race()
    val f = read()!!
    assertEquals(5000, f[Field.Speed])
    assertEquals(2, f[Field.Nearby])
    // The first is 30 metres ahead, which is up, and the other 10 metres to the right.
    assertEquals(0 to -300, f.pointX(0) to f.pointY(0))
    assertEquals(100 to 0, f.pointX(1) to f.pointY(1))
    bytes.putFloat(BurnoutReader.GAUGE_SPEED, 20f)
    assertNull(read())
  }

  @Test
  fun picturesOfTheDictionary() {
    val data = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN)
    data.putInt(8, 2)
    for ((i, name) in listOf("star", "BoostBits").withIndex()) {
      val at = 0x100 + i * 0x100
      data.putInt(16 + i * 16 + 8, at).putInt(at + 0xc, 0xf00).putInt(at + 0x38, 4).putInt(at + 0x3c, 4)
      for ((c, letter) in name.withIndex()) data.put(at + 0x48 + c, letter.code.toByte())
    }
    // White, and as opaque as the first of the two values says.
    data.put(0x280, 0xff.toByte()).putShort(0x288, -1)
    val made = BurnoutPictures.pictures { at, size -> data.array().copyOfRange(at, at + size) }
    assertEquals(setOf("tread"), made.keys)
    assertEquals(16, made.getValue("tread").pixels.count { it == -1 })
  }
}
