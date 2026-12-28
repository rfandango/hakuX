package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.BatmanBeginsReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BatmanBeginsTest {
  private val bytes = ByteBuffer.allocate(16 shl 20).order(ByteOrder.LITTLE_ENDIAN)
  private val memory = GuestMemory { va, into ->
    val at = va and Int.MAX_VALUE
    if (at < 0x10000 || at + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, at, at + into.size) }
  }
  private val reader = BatmanBeginsReader()
  private var free = 0x900000
  private fun room(size: Int) = free.also { free += size + 15 and 15.inv() }
  private fun text(text: String) = room(text.length * 2 + 2).also { for ((i, c) in text.withIndex()) bytes.putShort(it + i * 2, c.code.toShort()) }

  private val screen = room(0x7000)
  private val actor = room(0x600)

  private fun play() {
    bytes.putInt(At.SCREEN, screen)
    for ((part, type) in At.PARTS) bytes.putInt(screen + part, type)
    val player = room(0x200)
    bytes.putInt(At.PLAYER, player).putInt(player + At.ACTOR, actor).putFloat(actor + At.POINTS, 25f)
    bytes.putFloat(screen + At.HEALTH, 5.5f / 7)
    bytes.putInt(screen + At.NAME_TEXT + At.LETTERS, text("Crane Thug")).putInt(screen + At.HEART_TEXT + At.LETTERS, text("106"))
    bytes.putInt(screen + At.WEAPON_PIECE + At.PICTURE, 0x6000273).putInt(screen + At.HEART_COLOUR, 0x112233)
    bytes.putFloat(screen + At.FOE_HEALTH, .833f)
    bytes.putFloat(screen + At.FEAR + At.SHARE, .5f).putFloat(screen + At.FEAR_COLOUR, .742f)
    bytes.putInt(screen + At.WEAKNESS + At.FLAGS, 0x10)
  }

  private fun read(): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { reader.read(memory, it) }
  }

  private operator fun GamePanelFrame.get(at: Int) = values[Field.Points.ordinal + at]

  @Test
  fun gaugesAndEnemy() {
    assertNull(read())
    play()
    val f = read()!!
    assertEquals(5 to 2, f[BatmanBeginsGauges.HEALTH] to f[BatmanBeginsGauges.PART])
    assertEquals("Crane Thug", f.text(BatmanBeginsGauges.NAME, BatmanBeginsGauges.NAME_SIZE))
    assertEquals(listOf(1, 3, 106, 0xff332211.toInt(), 833), (BatmanBeginsGauges.FOE..BatmanBeginsGauges.FOE_HEALTH).map { f[it] })
    assertEquals(listOf(250, 500, 2, -1), (BatmanBeginsGauges.REPUTATION..BatmanBeginsGauges.WEAKNESS).map { f[it] })
    // A door has a name and nothing else.
    for (part in listOf(At.WEAPON_PIECE, At.HEART_TEXT, At.HEALTH_BAR)) bytes.putInt(screen + part + At.FLAGS, 1)
    val door = read()!!
    assertEquals(listOf(1, 0, -1, -1), listOf(BatmanBeginsGauges.FOE, BatmanBeginsGauges.WEAPON, BatmanBeginsGauges.HEART, BatmanBeginsGauges.FOE_HEALTH).map { door[it] })
    bytes.putInt(screen + At.FLAGS, At.PAUSED)
    assertNull(read())
    bytes.putInt(screen + At.FLAGS, 0).putInt(screen + At.CORNER + At.FLAGS, 8)
    assertNull(read())
  }

  @Test
  fun pictures() {
    play()
    read()
    assertNull(reader.textures)
    // Both packs, with a number and a texture for each picture: 4 by 4 pixels, the second one the brightest.
    val packs = room(16)
    bytes.putInt(At.PACKS, packs).putInt(At.PACK_COUNT, 2)
    for ((p, pack) in listOf(At.WEAPON_PACK, At.GAUGES).withIndex()) {
      val numbers = At.PICTURES.values.filter { it.first == pack }.map { it.second }
      val entry = room(0x40)
      val at = room(0x200)
      val store = room(16)
      val blocks = room(4)
      val block = room(numbers.size * At.TEXTURE_SIZE)
      bytes.putInt(packs + p * 8, pack).putInt(packs + p * 8 + 4, entry).putInt(entry + At.PACK, at)
      bytes.putShort(at + At.NUMBERS + 2, (-numbers.size).toShort()).putInt(at + At.NUMBERS + 4, 0x20 + numbers.size * 4)
      bytes.putInt(at + At.TEXTURES, store).putInt(store + 8, blocks).putInt(blocks, block)
      for ((i, number) in numbers.withIndex()) {
        bytes.putInt(at + At.NUMBERS + 4 + 0x20 + i * 4, number)
        val texture = block + i * At.TEXTURE_SIZE + At.DIRECT3D
        bytes.putInt(texture + 4, room(64).also { bytes.putInt(it + 4, -1) }).putInt(texture + 12, 0x02210629)
      }
    }
    read()
    val made = reader.textures
    assertNotNull(made)
    assertEquals(BatmanBeginsGauges.NEEDED, made!!.keys)
    val image = made.getValue("emblem").image("emblem")
    assertEquals(listOf(4, 4, 0, -1), listOf(image.width, image.height, image.pixels[0], image.pixels[1]))
  }
}
