package com.rfandango.haku_x.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnOfTheKingTest {
  private val guest = FakeGuest()

  private fun part(place: Int, shown: Boolean, value: Float = 0f) = guest.room(0x100).also {
    guest.int(ReturnOfTheKingReader.DISPLAY + place, it)
    guest.int(it, PAGE)
    guest.int(it + ReturnOfTheKingReader.STATE, 0x640000 or if (shown) 1 else 0)
    guest.float(it + ReturnOfTheKingReader.VALUE, value)
  }

  private fun play() {
    guest.int(ReturnOfTheKingReader.DRAWN, 1)
    guest.int(ReturnOfTheKingReader.PAGE, PAGE)
    part(0, true)
    part(ReturnOfTheKingReader.HEAD_RING, true)
    part(ReturnOfTheKingReader.HEALTH, true, .375f)
    part(ReturnOfTheKingReader.EXPERIENCE, true, .36f)
    part(ReturnOfTheKingReader.MOMENTUM, true, 1.5f)
    part(ReturnOfTheKingReader.ARROWS, true, 30f)
    for (place in ReturnOfTheKingReader.HEADS) part(place, place == 0x58)
    for (place in ReturnOfTheKingReader.WEAPONS) part(place, place == 0x74)
    val text = guest.room(20)
    guest.text(text, "@360/1000")
    guest.int(part(ReturnOfTheKingReader.POINTS, true) + ReturnOfTheKingReader.LETTERS, text)
  }

  @Test
  fun partsOfTheDisplay() {
    assertNull(guest.read(ReturnOfTheKingReader()))
    play()
    val f = guest.read(ReturnOfTheKingReader())!!
    assertEquals(listOf(2, 3, 375, 1000, 360, 30, 360, 1000), (0..7).map { f[it] })
    // The pause menu is another page.
    guest.int(ReturnOfTheKingReader.PAGE, PAGE + 0x100)
    assertNull(guest.read(ReturnOfTheKingReader()))
  }

  @Test
  fun picturesOfTheDisplay() {
    play()
    val names = listOf("1p", "headring") + ReturnOfTheKingGauges.PICTURES.filter { it != "headring" }
    val list = guest.room(ReturnOfTheKingReader.ENTRIES + names.size * ReturnOfTheKingReader.ENTRY + names.size * ReturnOfTheKingReader.TEXTURE)
    val first = list + ReturnOfTheKingReader.ENTRIES
    val textures = first + names.size * ReturnOfTheKingReader.ENTRY
    guest.int(list + ReturnOfTheKingReader.TEXTURES, textures)
    val pixels = guest.room(8)
    for ((i, name) in names.withIndex()) {
      guest.text(first + i * ReturnOfTheKingReader.ENTRY, name)
      guest.int(first + i * ReturnOfTheKingReader.ENTRY + ReturnOfTheKingReader.NUMBER, i)
      guest.int(textures + i * ReturnOfTheKingReader.TEXTURE, 0x40001, pixels, 0, 0x02210c29)
    }
    guest.int(guest.bytes.getInt(ReturnOfTheKingReader.DISPLAY + ReturnOfTheKingReader.HEAD_RING) + ReturnOfTheKingReader.PICTURE, first + ReturnOfTheKingReader.ENTRY)
    val font = guest.room(0x500)
    guest.int(ReturnOfTheKingReader.FONT, font)
    guest.int(font + ReturnOfTheKingReader.FONT_TEXTURE, 0x40001, guest.room(512 * 512), 0, 0x09910b29)
    val reader = ReturnOfTheKingReader()
    guest.read(reader)
    assertTrue(reader.textures!!.keys.containsAll(ReturnOfTheKingGauges.PICTURES + "digits"))
    assertEquals(12, reader.textures!!.getValue("gandalf").image("gandalf").width)
    val digits = reader.textures!!.getValue("digits").image("digits")
    assertEquals(11 * 96 to 136, digits.width to digits.height)
  }

  private companion object {
    const val PAGE = 0x600000
  }
}
