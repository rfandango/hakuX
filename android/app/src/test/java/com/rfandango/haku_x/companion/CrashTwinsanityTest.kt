package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrashTwinsanityTest {
  private val guest = FakeGuest()
  private val root = guest.room(0x1000)
  private val progress = guest.room(0x100)

  private fun play() {
    guest.int(CrashTwinsanityReader.ROOT, root)
    guest.int(root + CrashTwinsanityReader.STATE, 0x600000 or (CrashTwinsanityReader.PLAYING shl 12))
    guest.int(root + CrashTwinsanityReader.PROGRESS, progress)
    // 37 fruits and four lives more, as Cortex in the sixth stage, after the third step of the story.
    guest.int(progress, 37 or (5 shl 7), (1 shl 8) or (5 shl 16) or (3 shl 21))
    val name = guest.room(16)
    guest.text(name, "Level04")
    guest.int(CrashTwinsanityReader.STAGE_TITLES + 5 * 4, name)
    guest.int(CrashTwinsanityReader.STAGE_PLACES + 5 * 4, 2)
    guest.byte(CrashTwinsanityReader.STORY + 3, 12)
    guest.int(progress + CrashTwinsanityReader.PLACES, 0x13f, 0x1, 0x105)
    guest.int(CrashTwinsanityReader.LANGUAGE, 1)
  }

  @Test
  fun progressOfTheGame() {
    assertNull(guest.read(CrashTwinsanityReader()))
    play()
    val f = guest.read(CrashTwinsanityReader())!!
    assertEquals(37, f[CrashTwinsanityGauges.WUMPA])
    assertEquals(4, f[CrashTwinsanityGauges.LIVES])
    assertEquals(1, f[CrashTwinsanityGauges.HEAD])
    assertEquals(4 + 3, f[CrashTwinsanityGauges.TITLE])
    assertEquals(2, f[CrashTwinsanityGauges.CRYSTALS])
    assertEquals(5, f[CrashTwinsanityGauges.GEMS])
    assertEquals(12 + 9 / 3, f[CrashTwinsanityGauges.PERCENT])
    assertEquals(2, f[Field.Scene])
  }

  @Test
  fun notWhilePausedOrWithoutATitle() {
    play()
    guest.int(root + CrashTwinsanityReader.STATE, 14 shl 12)
    assertNull(guest.read(CrashTwinsanityReader()))
    play()
    guest.int(CrashTwinsanityReader.STAGE_TITLES + 5 * 4, 0)
    assertNull(guest.read(CrashTwinsanityReader()))
  }

  @Test
  fun picturesOfAFile() {
    val b = ByteBuffer.allocate(1000).order(ByteOrder.LITTLE_ENDIAN)
    val at = 20
    b.putInt(at + 8, 4 * 8 * 4 + 132).putShort(at + 14, 0xbbcc.toShort()).putShort(at + 16, 2).putShort(at + 18, 3)
    for (i in 0 until 32) b.putInt(at + 144 + i * 4, i)
    "gem-red".forEachIndexed { i, c -> b.put(at + 144 + 128 + 16 + i, c.code.toByte()) }
    val made = CrashTwinsanityPictures.pictures(b).single()
    assertEquals("gem-red", made.name)
    assertEquals(4 to 8, made.width to made.height)
    // The last row comes first.
    assertEquals(listOf(28, 29, 30, 31, 24), made.pixels.take(5))
  }
}
