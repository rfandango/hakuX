package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.ModernCombatReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernCombatTest {
  private val guest = FakeGuest()
  private val display = guest.room(0x600)
  private val gauges = guest.room(0x60)
  private val radar = guest.room(0x710)
  private val effort = guest.room(0xd0)
  private val player = guest.room(0x150)
  private val soldier = guest.room(0x400)
  private val reward = guest.room(0x20)
  private val worldsPlayers = guest.room(0x20)
  private val worldsVehicles = guest.room(0x60)

  private fun string(at: Int, text: String) {
    val long = text.length > 15
    guest.text(if (long) guest.room(text.length + 1).also { guest.int(at + 4, it) } else at + 4, text)
    guest.int(at + 0x14, text.length, if (long) 31 else 15)
  }

  private fun wide(text: String) = guest.room(text.length * 2 + 2).also { at -> guest.short(at, *text.map { it.code }.toIntArray()) }

  /** What the disc says about some kinds, and something of the kind [number]. */
  private fun kinds(lists: Int, vararg all: Int) {
    val list = guest.room(0x40)
    val first = guest.room(all.size * 4)
    guest.int(lists, list)
    guest.int(list + 0x34, first, first + all.size * 4)
    all.forEachIndexed { i, kind -> guest.int(first + i * 4, guest.room(4).also { guest.int(it, kind) }) }
  }

  private fun of(number: Int) = guest.room(8).also { guest.int(it + 4, number) }

  private fun list(at: Int, vararg of: Int) {
    val nodes = List(of.size + 1) { guest.room(12) }
    guest.int(at, nodes[0])
    nodes.forEachIndexed { i, node -> guest.int(node, nodes[(i + 1) % nodes.size], 0, if (i > 0) of[i - 1] else 0) }
  }

  private fun frame(x: Float, z: Float) = guest.room(0x40).also {
    guest.float(it + 0x20, 1f, 0f, 0f)
    guest.float(it + 0x30, x, 0f, z)
  }

  private fun someone(side: Int, x: Float, z: Float, shown: Boolean = true): Int {
    val one = guest.room(0x150)
    val body = guest.room(0x400)
    guest.int(one + At.SOLDIER, body)
    guest.byte(one + At.PLAYER_FLAGS, 0x20)
    guest.byte(one + At.SIDE, side)
    guest.float(body + 0x80, x, 0f, z)
    if (shown) guest.byte(body + At.SOLDIER_STATE + 7, 0x10)
    guest.float(body + At.SOLDIER_FADE, 1f)
    return one
  }

  private fun weapon(picture: Int, size: Int, loads: Int, loaded: Int, spare: Int): Int {
    val kind = guest.room(0x30)
    guest.int(kind + 0x20, size, loads)
    val rounds = guest.room(0x60)
    guest.int(rounds + 0xc, kind)
    guest.int(rounds + 0x54, loaded, spare)
    return guest.room(0x20).also { guest.int(it + 0x10, rounds, picture) }
  }

  private val tank = guest.room(0x220)

  private fun play() {
    guest.int(At.DISPLAY, display)
    // Only the lowest byte says it.
    guest.byte(display + At.DISPLAY_ON, 1, 0, 0x38, 1)
    guest.int(display + At.DISPLAY_OPEN, -1)
    guest.int(display + At.DISPLAY_GAUGES, gauges)
    guest.int(display + At.CAR, -1, -1, 0)
    guest.int(gauges + At.RADAR, radar)
    guest.int(gauges + At.EFFORT, effort)
    guest.int(radar, At.RADAR_CLASS)
    guest.int(At.PLAYER, player)
    guest.int(player + At.SOLDIER, soldier)
    guest.int(player + At.REWARD, reward)
    guest.float(player + At.PLAYED, 12.5f)
    guest.int(reward + 0xc, 1200)
    guest.int(reward + 0x14, 3)
    guest.float(guest.room(8).also { guest.int(At.BOOST, it) }, 30f)

    val world = guest.room(0x40)
    guest.int(At.WORLD, world)
    guest.int(world + 0x20, worldsPlayers)
    guest.int(world + 0x30, worldsVehicles)

    guest.float(soldier + At.SOLDIER_HEALTH, 70f)
    guest.float(soldier + At.SOLDIER_CAPACITY, 140f)
    val of = guest.room(0x90)
    guest.int(of + At.KIND_KIT, 4)
    kinds(At.SOLDIER_KINDS, 0, of)
    guest.int(soldier + At.SOLDIER_KIND, of(1))
    val stand = guest.room(0x30)
    val body = guest.room(0x30)
    guest.int(soldier + At.SOLDIER_POSE, stand)
    guest.int(stand + 0x1c, body)
    guest.int(body + 0x20, 1)

    // The game does not show the second one, nor how many of the third he has besides.
    val weapons = intArrayOf(weapon(20, 25, 6, 19, 125), weapon(17, 12, 1, 12, 0), weapon(19, 1, 3, 1, 2), weapon(18, 15, 3, 15, 30))
    val first = guest.room(16)
    guest.int(first, *weapons)
    guest.int(soldier + At.SOLDIER_WEAPONS, first, first + 16)
    guest.int(soldier + At.SOLDIER_WEAPON, guest.room(8).also { guest.int(it + 4, 3) })
    guest.byte(At.WEAPON_SHOWN + 4 * 5, 1, 0, 1, 0, 0)

    val names = guest.room(0x70)
    guest.int(gauges + At.NAMES, names)
    guest.int(names + 0x68, wide("2E CLASSE"), wide("JJJ"))
    // Behind the byte that says whether it is done there is what was there before.
    guest.int(guest.room(0x20).also { guest.int(At.GOALS, it) }, 2, wide("Rejoignez l'unité"), 7, 0x73090a00, wide("Tenez bon"), 7, 0x73090a01)

    guest.float(radar + At.RADAR_MIDDLE, 400f, 50f, 440f)
    guest.float(radar + At.RADAR_TURNED, (Math.PI / 2).toFloat())
    guest.float(radar + At.RADAR_REACH, 40f)
    // A goal far to the east, one of the game's own that goes with an object, and one that is too new.
    guest.int(radar + At.RADAR_MARKS_USED, 0b111)
    guest.short(radar + At.RADAR_MARKS, 10)
    guest.float(radar + At.RADAR_MARKS + 0xc, 900f, 0f, 440f)
    val second = radar + At.RADAR_MARKS + At.RADAR_MARK_SIZE
    val thing = guest.room(0x60)
    guest.int(thing + At.FRAME, frame(400f, 420f))
    guest.byte(second, 4, 0, 0, 3, 1)
    guest.byte(second + 8, 0xff, 0x80, 0x10)
    guest.int(second + 0x18, guest.room(4).also { guest.byte(it + 2, 1) }, thing)

    val kind = guest.room(0x30)
    guest.int(kind + At.KIND_TYPE, 3)
    string(kind + At.KIND_NAME, "vehicles/blackhawk")
    val gun = guest.room(0x30)
    guest.int(gun + At.KIND_TYPE, 13)
    kinds(At.VEHICLE_KINDS, gun, kind)
    guest.int(tank + At.VEHICLE_KIND, of(1))
    guest.int(tank + At.FRAME, frame(420f, 440f))
    guest.int(tank + At.VEHICLE_SHOWN, 0x3f800009)
    guest.float(tank + At.VEHICLE_FADE, .5f)
    guest.byte(tank + At.VEHICLE_FLAGS, At.VEHICLE_LISTED)
    guest.float(tank + At.VEHICLE_HEALTH, 80f)
    val seats = guest.room(12)
    val driver = guest.room(0x130)
    guest.int(seats, guest.room(0x130), driver, guest.room(0x130))
    guest.int(tank + At.VEHICLE_SEATS, seats, seats + 12)
    val foe = someone(1, 0f, 0f)
    guest.int(driver + At.SEAT_PLAYER, foe, guest.room(0x400))
    list(worldsVehicles + 0x48, tank)
    list(worldsPlayers + 0xc, player, someone(0, 400f, 460f), someone(1, 400f, 400f, shown = false), someone(1, 380f, 440f))
  }

  @Test
  fun `on foot he has his weapons`() {
    play()
    val frame = guest.read(ModernCombatReader())!!
    val fields = listOf(Field.Health, Field.Kit, Field.Pose, Field.Played, Field.Score, Field.Boost, Field.Vehicle, Field.Held)
    assertEquals(listOf(500, 4, 1, 12, 1200, 1200, 0, -1), fields.map { frame[it] })
    assertEquals("three shots in a row are not there yet", 0, frame[Field.Factor])
    assertEquals(listOf(3, 2, 15, 30), listOf(Field.Weapons, Field.Selected, Field.Clip, Field.Reserve).map { frame[it] })
    assertEquals(20 or (19 shl 6) or (125 shl 16), frame[0])
    assertEquals(19 or (3 shl 6) or (0x3fff shl 16), frame[1])
    assertEquals(listOf("2E CLASSE", "JJJ", "Rejoignez l'unité", "Tenez bon"), frame.lines)
    assertEquals(2, frame[Field.PrimaryDone])
    guest.float(reward, 1f)
    assertEquals(3, guest.read(ModernCombatReader())!![Field.Factor])
  }

  @Test
  fun `the radar has only what the game's shows`() {
    play()
    val frame = guest.read(ModernCombatReader())!!
    assertEquals(listOf(1600, 1760, 270, 160, 5), listOf(Field.East, Field.North, Field.Facing, Field.Radar, Field.Nearby).map { frame[it] })
    val marks = List(5) { frame[5 + it * 2] to frame[6 + it * 2] }
    val solid = 15 shl 8
    assertEquals("on the edge", (1760 shl 16 or 1760) to (CombatGauges.ARROW or CombatGauges.BEYOND or solid or (0x0f0 shl 16)), marks[0])
    assertEquals((1600 shl 16 or 1680) to (CombatGauges.ARROW or solid or (0xf81 shl 16)), marks[1])
    assertEquals((1680 shl 16 or 1760) to (CombatGauges.VEHICLE or (3 shl 3) or (7 shl 8) or (1 shl 12) or (90 shl 16)), marks[2])
    assertEquals((1600 shl 16 or 1840) to (CombatGauges.SOLDIER or solid), marks[3])
    assertEquals((1520 shl 16 or 1760) to (CombatGauges.SOLDIER or solid or (1 shl 12)), marks[4])
    guest.int(display + At.DISPLAY_OPEN, At.OPEN_MAP.inv())
    val without = guest.read(ModernCombatReader())!!
    assertEquals(0 to 0, without[Field.Radar] to without[Field.Nearby])
  }

  @Test
  fun `in a vehicle he has that one's weapon`() {
    play()
    guest.int(player + At.RIDES, tank)
    assertNull("the display does not know it yet", guest.read(ModernCombatReader()))
    guest.int(display + At.CAR, 0, 23, 184)
    val frame = guest.read(ModernCombatReader())!!
    assertNotEquals(0, frame[Field.Vehicle])
    val fields = listOf(Field.Condition, Field.Seats, Field.Held, Field.Clip, Field.Reserve, Field.Weapons)
    assertEquals(listOf(800, 0b011001, 23, 184, -1, 0), fields.map { frame[it] })
    guest.int(tank + At.VEHICLE_KIND, of(0))
    assertEquals("a fixed gun has no name", 0, guest.read(ModernCombatReader())!![Field.Vehicle])
  }

  @Test
  fun `the battle's gauge comes up for a while`() {
    play()
    guest.int(effort + 0x54, 6, 2)
    assertEquals(0, guest.read(ModernCombatReader())!![Field.Effort])
    guest.float(effort + 0xbc, 1f)
    guest.float(effort + 0x50, 1f)
    assertEquals(CombatGauges.EFFORT_RING or CombatGauges.EFFORT_FOES or (25 shl 8), guest.read(ModernCombatReader())!![Field.Effort])
    guest.int(effort + 0x5c, 4)
    guest.float(effort + 0x64, 1f)
    guest.int(effort + 0x68, 2)
    val clock = guest.room(0x20)
    guest.float(clock + 8, 23.5f)
    guest.int(effort + 0x74, guest.room(4).also { guest.byte(it + 2, 1) }, clock)
    val frame = guest.read(ModernCombatReader())!!
    assertEquals(CombatGauges.EFFORT_RING or CombatGauges.EFFORT_WEDGES or (4 shl 4) or (20 shl 8), frame[Field.Effort])
    assertEquals(2350, frame[Field.TimeLeft])
  }

  @Test
  fun `there is no page outside of a mission`() {
    assertNull(guest.read(ModernCombatReader()))
    play()
    guest.byte(display + At.DISPLAY_ON, 0)
    assertNull(guest.read(ModernCombatReader()))
    guest.byte(display + At.DISPLAY_MENU, 1)
    guest.byte(display + At.DISPLAY_PAUSED, 1)
    assertNotNull("the pause keeps it", guest.read(ModernCombatReader()))
    guest.float(player + At.PLAYED, 0f)
    assertNull("the orders are still there", guest.read(ModernCombatReader()))
  }

  @Test
  fun `the pictures come with the map`() {
    play()
    val texture = guest.room(0x20)
    val picture = guest.room(0x30)
    val known = guest.room(0x10)
    val pixels = guest.room(256)
    // Sixteen by sixteen, compressed like all of the game's.
    guest.int(known, 0, pixels, 0, 0x04410f29)
    guest.int(picture + 0x24, known)
    guest.int(texture + 0xc, picture)
    val map = guest.room(0x20)
    guest.int(map, At.PICTURE_CLASS, texture, 0)
    guest.int(radar + At.RADAR_MAP, map)
    val reader = ModernCombatReader()
    guest.read(reader)
    val pictures = reader.textures!!
    assertTrue(setOf("map", "ground", "names", "areas").all { it in pictures })
    assertEquals(16, pictures["map"]!!.image("map").width)
    val points = guest.room(24)
    guest.float(points, 40f, 80f, 60f, 80f, 60f, 100f)
    guest.int(radar + At.RADAR_AREAS + 4, points, 3)
    guest.int(radar + At.RADAR_AREAS_USED, 1)
    guest.read(reader)
    assertTrue("the others stay", pictures["map"] === reader.textures!!["map"])
    val areas = (reader.textures!!["areas"] as RoadNumbers).numbers
    assertEquals(listOf(0f, 10f, 20f, 0f, 15f, 20f, 0f, 15f, 25f, -1f), areas.take(10))
    assertEquals(0, areas.size % 12)
  }
}
