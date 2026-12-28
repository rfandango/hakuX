package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.MidnightClubReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MidnightClubTest {
  private val at = At.DUB_EDITION
  private val guest = FakeGuest()
  private val reader = MidnightClubReader(at)
  private val players = guest.room(0x40)
  private val player = guest.room(0x100)
  private val flow = guest.room(0x10)
  private val race = guest.room(0x1300)
  private val racers = guest.room(0x40)
  private val clock = guest.room(0x20)

  /** A car at a place, and turned so far to the left from the north. */
  private fun vehicle(x: Float, z: Float, backX: Float, backZ: Float): Int = with(guest) {
    val body = room(0x40)
    float(body + 0x28, backX, 0f, backZ, x, 0f, z)
    room(0x20).also { int(it + 0x1c, body) }
  }

  private fun play(kind: Int) = with(guest) {
    int(at.flow, flow)
    int(flow + 4, 2)
    int(at.clock, clock)
    float(clock + 0xc, 61.5f)
    int(at.players, players)
    int(players + 0x28, 1)
    int(players + 8, player)
    int(at.race, room(8).also { int(it + 4, race) })
    int(race + 0x10, kind)
    int(at.racers, racers)
    int(racers + 0x28, 1)
    // A square of 2,000 with the middle of the map at its centre.
    float(at.borders, -1000f, 1000f)
    float(at.borders + 0x10, -1000f, 1000f)

    val vehicle = vehicle(100f, -200f, -1f, 0f)
    int(player + 0x14, vehicle)
    val car = room(0x190)
    int(vehicle + 8, car)
    float(car + 0xb0, -44.704f)
    val engine = room(0x48)
    int(car + 0x10, engine)
    float(engine + 8, 500f)
    float(engine + 0x40, 733.04f, 680.67f)
    int(car + 0x14, room(0x18).also { int(it + 0x14, 4) })
    val body = room(0x28)
    int(vehicle + 0x14, body)
    float(body + 0x24, 25f)
    int(body + 0xc, room(0x10).also { float(it + 0xc, 100f) })
    val bottles = room(0x24)
    int(car + 0x180, bottles)
    short(bottles + 0xe, 3)
    short(bottles + 0x12, 2)
    int(player + 0xf8, 9)

    val display = room(0x60)
    int(player + 0x58, display)
    int(display + 0x28, room(0x40).also { float(it + 0x3c, 1 / 175f) })
    int(display + 0x18, room(0xb0))
  }

  @Test
  fun drivingAround() = with(guest) {
    play(0)
    int(at.mode, 2)
    val career = room(0x840)
    int(at.career, room(0x10).also { int(it + 0xc, career) })
    int(career + at.money, 1500)
    int(at.target, -1)
    // One of the policemen is after him, one after another, and one only waits.
    int(at.police, 3)
    for ((i, one) in listOf(7 to player, 6 to racers, 3 to player).withIndex()) {
      val cop = room(0x220)
      int(at.policeCars + i * 4, cop)
      int(cop + 0x1b4, one.first)
      int(cop + 0x20c, one.second)
      int(cop + 0xc, room(0x24).also { int(it + 0x20, vehicle(0f, 0f, 0f, 1f)) })
    }
    // Of the two others who drive around, one has a race for him.
    int(racers + 0x28, 3)
    for ((i, number) in listOf(4, 2).withIndex()) {
      int(racers + 4 + i * 4, room(0x50).also { other ->
        int(other + 0x14, vehicle(100f, 0f, 1f, 0f))
        int(other + 0x4c, room(0x8c).also { int(it + 0x88, number) })
      })
    }
    val offered = room(At.RACE_SIZE)
    byte(offered + 8, 0, 2, 0xff)
    int(career + at.careerRaces, offered, offered + At.RACE_SIZE)
    int(at.cities, room(0x50).also { int(it + 0x20, room(0x30)) })
    val f = read(reader)!!
    assertEquals(100, f[Field.Speed])
    assertEquals(175, f[Field.Dial])
    assertEquals(3, f[Field.Gear])
    assertEquals(4774, f[Field.Revs])
    assertEquals(7000, f[Field.DialEnd])
    assertEquals(75, f[Field.Condition])
    assertEquals(3, f[Field.Magazine])
    assertEquals(2, f[Field.Clip])
    assertEquals(0, f[Field.MidnightClubSpecial])
    assertEquals(1500, f[Field.Money])
    assertEquals(1, f[Field.Scene])
    assertEquals(90, f[Field.Facing]) // with his back to the west
    assertEquals(1, f[Field.Police])
    assertEquals(RoadChase.On.ordinal, f[Field.Chase])
    assertEquals(2, f[Field.Nearby])
    assertEquals(0, f[RoadSign.HEADING_AT])
    assertEquals(270, f[RoadSign.HEADING_AT + 1])
  }

  @Test
  fun race() = with(guest) {
    play(7)
    int(racers + 0x28, 2)
    int(racers + 4, room(0x20).also { int(it + 0x14, vehicle(0f, 0f, 1f, 0f)) })
    val own = race + At.OWN
    val other = room(0x120)
    int(own, at.playerEntry)
    int(own + 0x14, 2)
    short(own + 0x34, 3)
    short(own + 0x64, *"Player 1".map { it.code }.toIntArray())
    int(other + 0x14, 1)
    int(other + 0x5c, room(0x20).also { name -> short(name, *"Vanessa".map { it.code }.toIntArray()) })
    int(race + 0x65c, room(8).also { int(it, own, other) })
    int(race + At.GATES, 10)
    int(race + At.LAPS, 1)
    val f = read(reader)!!
    assertEquals(RaceText.CLOCK or RaceText.RANK, f[Field.Shown])
    assertEquals(61500, f[Field.LapTime])
    assertEquals(2, f[Field.Rank])
    assertEquals(2, f[Field.Cars])
    assertEquals(3, f[Field.Gate])
    assertEquals(10, f[Field.Gates])
    assertEquals(-1, f[Field.Money])
    assertEquals(2, f[Field.Board])
    fun name(row: Int) = (0 until 16).map { f[RoadRacer.AT + row * RoadRacer.SIZE + it / 4] ushr it % 4 * 8 and 0xff }
      .takeWhile { it != 0 }.joinToString("") { it.toChar().toString() }
    assertEquals("Vanessa", name(0))
    assertEquals("Player 1", name(1))
    assertEquals(0, f[RoadRacer.AT + 5])
    assertEquals(1, f[RoadRacer.AT + RoadRacer.SIZE + 5])
  }

  @Test
  fun checkpointsInAnyOrder() = with(guest) {
    play(4)
    int(race + At.GATES, 40)
    int(race + At.OWN + 0x4c, 5, 1 shl 7)
    val f = read(reader)!!
    assertEquals(3, f[Field.Gate])
    assertEquals(5, f[Field.MidnightClubPassed])
    assertEquals(1 shl 7, f[Field.MidnightClubPassedLater])
  }

  @Test
  fun nothingInAMenu() = with(guest) {
    play(0)
    int(clock + 4, 8)
    assertNull(read(reader))
    int(clock + 4, 0)
    byte(flow + 9, 1)
    assertNull(read(reader))
  }
}
