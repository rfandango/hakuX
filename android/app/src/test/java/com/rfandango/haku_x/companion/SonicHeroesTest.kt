package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.SonicHeroesReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SonicHeroesTest {
  private val guest = FakeGuest()
  private val reader = SonicHeroesReader()
  private val flags = guest.room(0x80)
  private val stage = guest.room(16)
  private val team = guest.room(0x300)
  private val emblems = guest.room(0x80)
  private val meter = guest.room(0x40)

  private fun play() = with(guest) {
    int(At.MODE, At.IN_PLAY)
    int(At.FLAGS, flags)
    int(flags + At.IN_SCENE, -1)
    for (flag in At.HAS_DISPLAY) byte(flags + flag, 1)
    int(At.STAGE, stage)
    int(stage + At.STAGE_NUMBER, 1)
    int(At.TEAM, team)
    int(team, At.TEAM_CLASS)
    int(team + At.TEAM_NUMBER, 2)
    int(team + At.FORMATION, 1)
    byte(team + At.LEVELS, 1, 2, 3)
    int(At.EMBLEMS, emblems)
    int(emblems + At.SIGNS, 0x2f)
    int(At.METER, meter)
    int(At.SCORE, 80, 1000, 5)
    byte(At.TIME, 1, 24, 27)
    int(At.RINGS, 8)
    float(At.CHARGE, 8f)
  }

  @Test
  fun displayOfAStage() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(1085, f[SonicHeroesGauges.SCORE])
    assertEquals("01:27:40", SonicHeroesGauges.timeOf(f[SonicHeroesGauges.TIME]))
    assertEquals(8, f[SonicHeroesGauges.RINGS])
    assertEquals(SonicHeroesGauges.CHARGING to 80, f[SonicHeroesGauges.BLAST] to f[SonicHeroesGauges.CHARGE])
    // Power leads team Rose; the levels are of speed, power and flight.
    assertEquals(1 to 2, f[SonicHeroesGauges.LEADER] to f[SonicHeroesGauges.TEAM])
    assertEquals(listOf(1, 3, 2), (0..2).map { f[SonicHeroesGauges.LEVEL + it] })
    assertEquals(2 to -1, f[SonicHeroesGauges.BLOCKED] to f[SonicHeroesGauges.FLIGHT])

    guest.int(At.BLAST, 3)
    guest.float(At.REMAINS, .5f)
    guest.int(meter + At.METER_SHOWN, 1)
    guest.float(meter + At.USED, .25f)
    val burning = guest.read(reader)!!
    assertEquals(SonicHeroesGauges.BURNING to 500, burning[SonicHeroesGauges.BLAST] to burning[SonicHeroesGauges.CHARGE])
    assertEquals(750, burning[SonicHeroesGauges.FLIGHT])

    guest.byte(flags + 5, 1)
    assertNull(guest.read(reader))
    guest.byte(flags + 5, 0)
    guest.int(stage + At.STAGE_NUMBER, 0x28)
    assertNull(guest.read(reader))
  }

  @Test
  fun packedData() {
    // "abc", then copies: 5 bytes from 3 back, 10 from 8 back and 3 from 4 back, each written in another way.
    val data = intArrayOf(103, 97, 98, 99, 253, 21, 192, 255, 9, 225, 255, 0, 0)
    assertEquals("abcabcababcabcabababa", String(SonicHeroesPictures.unpack(ByteArray(data.size) { data[it].toByte() })))
  }

  @Test
  fun headsOfATeam() {
    // One file with no packing but its marks: a dictionary with a 32-bit picture of one of the heads.
    val dictionary = ByteBuffer.allocate(28 + 24 + 0x5c + 64).order(ByteOrder.LITTLE_ENDIAN)
    dictionary.putInt(0, 0x16).putInt(12, 1).putInt(16, 4).putInt(28, 0x15).putInt(32, dictionary.capacity() - 40)
    val at = 28 + 24
    "fchg_013".forEachIndexed { i, c -> dictionary.put(at + 8 + i, c.code.toByte()) }
    dictionary.putInt(at + 0x48, 0x500).putShort(at + 0x50, 4).putShort(at + 0x52, 4).put(at + 0x54, 32)
    dictionary.putInt(at + 0x5c + 4, 0x11223344)
    val packed = ArrayList<Byte>()
    for (part in dictionary.array().toList().chunked(8)) packed += listOf((255 shr (8 - part.size)).toByte()) + part
    // The end mark's two bits come after a full byte of them.
    packed += listOf<Byte>(2, 0, 0)
    val archive = ByteBuffer.allocate(0x18 + 256 * 64 + 12 + packed.size).order(ByteOrder.LITTLE_ENDIAN)
    "GAME_DISP.TXD".forEachIndexed { i, c -> archive.put(0x18 + 5 * 64 + i, c.code.toByte()) }
    archive.putInt(0x18 + 256 * 64, 5).putInt(0x18 + 256 * 64 + 4, packed.size)
    packed.forEachIndexed { i, b -> archive.put(0x18 + 256 * 64 + 12 + i, b) }
    val head = SonicHeroesPictures.pictures(archive.array(), 3).single()
    assertEquals(SonicHeroesGauges.head(3, 1), head.name)
    assertEquals(0x11223344, head.pixels[1])
  }
}
