package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.MostWantedReader.Companion as At
import com.rfandango.haku_x.companion.MostWantedReader.Gauge
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MostWantedTest {
  private class Drive(private val at: MostWantedReader.Places) {
    val guest = FakeGuest()
    val reader = MostWantedReader(at)
    val display = guest.room(0x400)
    private val gauges = HashMap<Gauge, Int>()

    fun gauge(g: Gauge) = gauges.getOrPut(g) {
      guest.room(0x400).also {
        guest.int(display + g.place, it)
        guest.int(it, at.gauges[g]!!)
        guest.int(it + if (g.high) 0x1c else 0x18, g.bits)
      }
    }

    fun car(list: Int, east: Float, north: Float) = with(guest) {
      val car = room(0x120)
      val state = room(0xb0)
      float(state + 0x10, -north, 5f, east)
      float(state + 0xa0, 0f, 0f, 1f)
      int(car + 0x40, room(0x30).also { body -> int(body + 0x28, room(4).also { int(it, state) }) })
      int(car + At.ACTIVE, 1)
      int(list, 1, car)
      car
    }

    /** 20 metres a second in second gear, in the middle of a map that is 1000 metres wide, heading for the east. */
    fun start() = with(guest) {
      int(at.displays, 1, display)
      int(display, at.display, display + 8)
      int(display + At.SHOWN, At.ALWAYS)
      int(at.profile, room(0x20).also { profile -> int(profile + 0x10, room(0x50).also { byte(it + At.UNITS, 1); int(it + At.FILTER, 0x80) }) })
      float(gauge(Gauge.Speed) + 0x48, 20f)
      float(gauge(Gauge.Revs) + 0x54, 4302f, 6500f, 7000f)
      int(gauge(Gauge.Revs) + 0x60, 3)
      float(gauge(Gauge.Bottle) + 0x38, .5f)
      car(at.players, 500f, 500f)
      gauge(Gauge.SmallMap)
      int(at.track, room(0xc0).also { float(it + 0xac, 0f, 0f, 1000f) })
      val pieces = room(0x150)
      int(at.map, pieces)
      int(pieces, MostWantedMap.COUNT)
      text(pieces + 8, "MAP")
      val piece = room(32)
      int(piece + 8, MostWantedMap.BYTES, 4)
      int(pieces + 0x48, *IntArray(MostWantedMap.COUNT) { piece })
      int(at.kinds + 2 * 20, 0x80) // circuits are on the map, and no other places
    }

    fun race(kind: String) = with(guest) {
      // The race has its kind from the one it is derived from.
      val name = room(16)
      text(name + 1, kind)
      val entries = room(12)
      int(entries, At.RACE_KIND, name + 1, 0x20 shl 24)
      val base = room(0x20).also { int(it, entries, 1, 1) }
      val event = room(8).also { event -> int(event + 4, room(0x20).also { int(it + 0x10, base) }) }
      val race = room(12).also { int(it + 8, event) }
      val status = room(0x4600)
      int(status + 0x1a28, 1, 0, race)
      float(status + At.LENGTH, 5000f)
      int(at.race, status)
    }

    fun place(kind: Int, east: Float, north: Float) = with(guest) {
      val icon = room(0x20)
      short(icon, kind, 3)
      float(icon + 0x10, east, north, 5f)
      icon
    }
  }

  private val editions = listOf(At.EUROPE, At.BLACK_EDITION)

  @Test
  fun city() = editions.forEach { at ->
    with(Drive(at)) {
      assertNull(guest.read(reader))
      start()
      val icons = guest.room(8).also { guest.int(it, place(2, 700f, 500f), place(1, 500f, 600f)) }
      val game = guest.room(0x300)
      guest.int(at.game, game)
      guest.int(game + At.ICON_COUNT, 2, 0, icons)
      val f = guest.read(reader)!!
      assertEquals(listOf(72, 2, 4302, 6500, 8000, 500, -1), listOf(Field.Speed, Field.Gear, Field.Revs, Field.RedLine, Field.DialEnd, Field.Nitrous, Field.SlowMotion).map { f[it] })
      assertEquals(listOf(0, 0, 90, 0, 0, -1), listOf(Field.East, Field.North, Field.Facing, Field.Shown, Field.Chase, Field.Money).map { f[it] })
      assertEquals(setOf("city", "course"), reader.textures!!.keys)
      assertEquals(1, f[Field.Nearby])
      assertEquals(RoadMark.Circuit, RoadSign(f, 0).kind)
      assertEquals(RoadSign.MAP / 5, RoadSign(f, 0).east.toFloat(), 1f)
      // Nothing while he does not drive.
      guest.int(display + At.SHOWN, 0)
      assertNull(guest.read(reader))
    }
  }

  @Test
  fun race() = editions.forEach { at ->
    with(Drive(at)) {
      start()
      race("circuit")
      guest.int(gauge(Gauge.RaceData) + 0x38, 2, 3, 2, 1)
      guest.float(gauge(Gauge.RaceData) + 0x48, 12.5f)
      val table = gauge(Gauge.Table)
      guest.int(table + 0x38, 2, 4, 1)
      guest.text(table + 0x48, "RIVAL")
      guest.float(table + 0x58, 10f)
      guest.text(table + 0xc0, "ME")
      guest.float(table + 0xd0, 8f)
      car(at.rivals, 600f, 500f)
      val f = guest.read(reader)!!
      assertEquals(RaceText.RANK or RaceText.LAP or RaceText.CLOCK, f[Field.Shown])
      assertEquals(listOf(2, 2, 1, 3, 12500, 2), listOf(Field.Rank, Field.Cars, Field.Lap, Field.Laps, Field.LapTime, Field.Board).map { f[it] })
      assertEquals(listOf("RIVAL" to -100, "ME" to 0), List(2) { RoadRacer(f, it).let { r -> r.name to r.gap } })
      assertEquals(RoadMark.Rival, RoadSign(f, 0).kind)

      race("p2p")
      guest.float(gauge(Gauge.RaceData) + 0x50, 42.9f)
      val sprint = guest.read(reader)!!
      assertEquals(listOf(RaceText.RANK or RaceText.CLOCK, 42), listOf(Field.Shown, Field.Covered).map { sprint[it] })

      // A drag has a dial of its own, and neither a table nor a map.
      guest.int(display + Gauge.Revs.place, 0)
      guest.int(display + Gauge.SmallMap.place, 0)
      guest.float(gauge(Gauge.DragRevs) + 0x54, 7000f, 7000f, 8000f)
      guest.int(gauge(Gauge.DragRevs) + 0x60, 2)
      val drag = guest.read(reader)!!
      assertEquals(listOf(7000, 1, 9000, 0, 0, 2), listOf(Field.Revs, Field.Gear, Field.DialEnd, Field.Board, Field.Scene, Field.Rank).map { drag[it] })
    }
  }

  @Test
  fun chase() = editions.forEach { at ->
    with(Drive(at)) {
      start()
      guest.float(gauge(Gauge.Heat) + 0x40, 2.5f)
      val chase = gauge(Gauge.Chase)
      guest.byte(chase + 0x38, 1)
      guest.float(chase + 0x40, .64f)
      guest.float(chase + 0x4c, 14.17f, 13f, 13f)
      guest.int(chase + 0x58, 5, 1, 2)
      guest.int(chase + 0x6c, 100)
      guest.int(gauge(Gauge.Cost) + 0x3c, 2000)
      val board = gauge(Gauge.Milestones)
      guest.byte(board + 0x38, 1)
      guest.int(board + 0x40, 1)
      guest.int(board + 0x50, At.MILESTONES[1])
      guest.float(board + 0x54, 60f, 14.17f)
      guest.int(board + 0x5c, 1)
      val police = car(at.police, 500f, 450f)
      assertEquals(0, guest.read(reader)!![Field.Nearby]) // not after him
      val parts = guest.room(16)
      val mind = guest.room(0x40)
      guest.int(parts, 7, 0, at.pursuer, mind)
      guest.byte(mind + 0x22, 1)
      guest.int(police + 4, guest.room(12).also { guest.int(it + 4, parts, parts + 16) })
      val f = guest.read(reader)!!
      assertEquals(listOf(2500, RoadChase.On.ordinal, 14170, 640, 5, 1, 2, 2000, 100),
        listOf(Field.Heat, Field.Chase, Field.ChaseTime, Field.Caught, Field.Police, Field.Wrecked, Field.Damaged, Field.Cost, Field.Bounty).map { f[it] })
      val goal = RoadGoal(f, 0)
      assertEquals(listOf(1, RoadMilestone.Length, false, 14170, 60000), listOf(f[Field.Milestones], goal.kind, goal.done, goal.now, goal.goal))
      assertEquals(RoadMark.Police, RoadSign(f, 0).kind)

      guest.float(chase + 0x40, -1f)
      guest.float(chase + 0x50, 4f, 16f)
      val hidden = guest.read(reader)!!
      assertEquals(listOf(RoadChase.Cooldown.ordinal, 750), listOf(Field.Chase, Field.Hidden).map { hidden[it] })
    }
  }

  private fun packed(kind: String, size: Int, data: ByteArray) =
    kind.toByteArray() + ByteArray(4) + byteArrayOf(size.toByte(), 0, 0, 0, data.size.toByte(), 0, 0, 0) + data

  @Test
  fun unpacking() {
    // Two bytes, and a copy of ten from one place back.
    val copies = byteArrayOf(0x04, 0x01, 'A'.code.toByte(), 'B'.code.toByte(), 0x00, 0x07)
    assertArrayEquals("ABBBBBBBBBBB".toByteArray(), RoadPacking.unpack(packed("JDLZ", 12, copies)))
    assertNull(RoadPacking.unpack(packed("JDLZ", 40, copies)))
    val codes = "30fb00000effb822c06029b7843e40".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    assertArrayEquals("ABBAAAAAAAAAAC".toByteArray(), RoadPacking.unpack(packed("HUFF", 14, codes)))
    assertNull(RoadPacking.unpack(packed("HUFF", 13, codes)))
    assertNull(RoadPacking.unpack(packed("ELSE", 14, codes)))
  }

  @Test
  fun aroundTheMap() {
    val width = 100
    val grey = 0xff404040.toInt()
    val map = IntArray(width * width) { if (it % width < 60) grey else 0xff000000.toInt() }
    MostWantedMap.fillAround(map, width)
    assertEquals(setOf(grey), map.toSet())
  }
}
