package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.TrueCrimeReader.Companion as At
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrueCrimeTest {
  private val guest = FakeGuest()
  private val reader = TrueCrimeReader()
  private val player = guest.room(0x200)
  private val game = guest.room(0x2b00)
  private val arms = guest.room(0x100)

  private fun weapon(kind: Int, picture: Int, rounds: Int) = with(guest) {
    room(0x400).also {
      text(it + At.NAME, "PM cal. 45")
      int(it + At.WEAPON_KIND, kind)
      int(it + At.PICTURE, picture)
      int(it + At.ROOM, 25)
      int(it + if (kind == At.GUN) At.ROUNDS else At.ROUNDS - 4, rounds)
    }
  }

  private fun mark(kind: Int, whose: Int, x: Float, z: Float) = guest.room(0x30).also {
    guest.int(it, whose)
    guest.float(it + At.MARK_PLACE, x, 0f, z)
    guest.int(it + At.MARK_KIND, kind)
  }

  private fun play() = with(guest) {
    int(At.PLAYER, player)
    int(At.GAME, game)
    int(At.DISPLAY + At.IS_SHOWN, room(0x20))
    val (health, body) = List(2) { room(0x100) }
    int(player + At.HEALTH, health)
    int(player + At.ARMS, arms)
    int(player + At.BODY, body)
    float(health + 8, 400f, 0f, 100f)
    float(body + At.STAMINA, 80f)
    int(body + At.STYLE, 2)
    float(player + At.AXES + 0x20, 1f, 0f, 0f)
    float(player + At.PLACE, 100f, 0f, 200f)
    // A detective of the third rank is half way to the next one.
    for (i in 0..6) float(At.STEPS + i * 4, listOf(0f, 450f, 400f, 350f, 300f, 100f, 50f)[i])
    int(game + At.CAREER + At.MONEY, 1000)
    int(game + At.CAREER + At.POINTS, 1000, 70, 30, 3)
    float(game + At.CAREER + At.COMPLAINTS, 15f)
    for (i in 0..2) float(At.LIMITS + i * 4, 100f * (i + 1))
    for (i in 0 until At.PRECINCTS) float(At.CRIME + i * At.CRIME_SIZE, 50f)
    float(At.CRIME + 11 * At.CRIME_SIZE, 250f)
    int(arms + At.HANDS, weapon(At.GUN, 18, 10), weapon(At.OTHER, 4, 40))
    text(At.DISPLAY + At.TASK, "Trouver Kev")
    int(At.DISPLAY + At.GOAL, 9)
  }

  @Test
  fun onFoot() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(
      listOf(250, 800, 1000, 3, 70, 30, 500, 250, 0, 2 shl 2, 3, 0, 90, 0),
      listOf(
        Field.Health, Field.Stamina, Field.Money, Field.Rank, Field.TrueCrimeGood, Field.TrueCrimeBad, Field.Progress, Field.Wanted,
        Field.TrueCrimeSouth, Field.TrueCrimeNorth, Field.TrueCrimeStance, Field.Held, Field.Facing, Field.Vehicle,
      ).map { f[it] },
    )
    assertEquals(listOf(((195 + 21.8109f) * 16).toInt(), ((825 - 43.6218f) * 16).toInt()), listOf(f[Field.East], f[Field.North]))
    assertEquals("Trouver Kev", f.text(TrueCrimeGauges.TASK, TrueCrimeGauges.TASK_SIZE))
    // Now with a weapon in each hand, which he is about to put away.
    guest.int(arms + At.STATE - 4, At.DRAWN, At.BETWEEN)
    val armed = guest.read(reader)!!
    assertEquals(
      listOf(19, 10, 25, 5, 12, 12, 0),
      listOf(
        Field.Held, Field.Clip, Field.Magazine, Field.TrueCrimeLeft, Field.TrueCrimeLeftClip, Field.TrueCrimeLeftRoom, Field.TrueCrimeStance,
      ).map { armed[it] },
    )
    assertEquals("PM cal. 45", armed.text(TrueCrimeGauges.WEAPON, TrueCrimeGauges.WEAPON_SIZE))
    guest.int(At.DISPLAY + At.IS_SHOWN, 0)
    assertNull(guest.read(reader))
  }

  @Test
  fun inCar() {
    play()
    val car = guest.room(0x400)
    guest.int(player + At.CARRIER, car)
    guest.byte(car + At.KIND, At.IS_VEHICLE)
    guest.float(car + At.WHOLE, 400f, 100f, 50f, 80f, 0f)
    // It stands across, so what is in front in it is to the east.
    for ((i, axis) in listOf(floatArrayOf(0f, 0f, -1f), floatArrayOf(0f, 1f, 0f), floatArrayOf(1f, 0f, 0f)).withIndex()) guest.float(car + At.AXES + i * 16, *axis)
    guest.float(car + At.PLACE, 500f, 0f, 500f)
    guest.float(player + At.AXES + 0x20, 0f, 0f, 1f)
    guest.float(player + At.PLACE, 0f, 0f, 2f)
    val f = guest.read(reader)!!
    assertEquals(listOf(1, 90), listOf(f[Field.Vehicle], f[Field.Facing]))
    // In front, behind, left and right.
    assertEquals(listOf(0, 250, 50, 125), List(4) { f[Field.TrueCrimeSides] ushr it * 8 and 255 })
    assertEquals(TrueCrimeReader.onMap(502f, 500f), f[Field.East] shl 16 or f[Field.North])
  }

  @Test
  fun marks() {
    play()
    val (gone, there) = List(2) { guest.room(0x100) }
    guest.int(gone + At.USES, -1)
    guest.float(there + At.PLACE, 10f, 0f, 20f)
    guest.float(there + At.AXES + 0x20, 0f, 0f, 1f)
    val all = listOf(mark(2, there, 0f, 0f), mark(2, gone, 0f, 0f), mark(16, 0, 1f, 1f), mark(5, 0, 1f, 1f), mark(26, 0, 30f, 40f))
    var last = guest.room(16)
    for (mark in all.reversed()) last = guest.room(16).also { guest.int(it, last, 0, mark) }
    guest.int(At.DISPLAY + At.MARKS, last)
    guest.byte(game + At.WITHOUT_CARS, 1)
    guest.int(At.HAS_OWN, 1)
    guest.float(At.OWN, 50f, 0f, 60f)
    guest.float(At.DISPLAY + At.GOAL - 0x10, 70f, 0f, 80f)
    guest.int(At.DISPLAY + At.GOAL, 1)
    guest.float(At.STATIONS, -10f, 0f, -20f)
    guest.int(At.STATION_COUNT, 1)
    guest.short(0x2eb4ac, -88, -755)
    guest.int(0x2eb4b0, 1)
    val f = guest.read(reader)!!
    val marks = List(f[Field.Nearby]) { f[it * 2 + 1] to f[it * 2] }
    fun at(x: Float, z: Float) = TrueCrimeReader.onMap(x, z)
    assertEquals(listOf(17 to at(50f, 60f), 3 to at(10f, 20f), 26 to at(30f, 40f), 2 to at(70f, 80f)), marks)
    assertArrayEquals(intArrayOf(at(-10f, -20f), 10, at(-88f, -755f), 1), f.places)
  }

  @Test
  fun picture() {
    val file = TrueCrimePictures.words(ByteArray(0x80))
    // Three pixels in rows of four.
    file.putInt(0, 0x12).putShort(4, 3).putShort(6, 2).putInt(12, 0x20).putInt(24, 32)
    for (i in 0 until 8) file.putInt(0x20 + i * 4, i)
    assertArrayEquals(intArrayOf(0, 1, 2, 4, 5, 6), TrueCrimePictures.picture(file, 0, "one")!!.pixels)
    file.putInt(24, 16)
    assertNull(TrueCrimePictures.picture(file, 0, "one"))
  }
}
