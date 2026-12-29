package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.CallOfDuty3Reader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallOfDuty3Test {
  private val guest = FakeGuest()
  private val gauges = guest.room(0x40)
  private val compass = guest.room(0x1ac0)
  private val map = guest.room(0xa0)
  private val rounds = guest.room(0x40)
  private val grenades = guest.room(0x40)
  private val moment = guest.room(0x560)
  private val player = guest.room(0x400)
  private val state = moment + At.STATE

  private fun sprite(texture: Int): Int {
    val sprite = guest.room(0x40)
    val quads = guest.room(4)
    val quad = guest.room(0x70)
    guest.int(sprite + 0x20, quads)
    guest.int(quads, quad)
    guest.int(quad + 0x64, texture - At.RECORD_TEXTURE)
    return sprite
  }

  private fun mark(at: Int, right: Float, down: Float, turned: Float, flags: Int) {
    guest.float(compass + at, 102f + right, 388f + down, 1f)
    guest.byte(compass + at + At.MARK_SHOWN, 1)
    guest.float(compass + at + 0x14, turned)
    guest.int(compass + at + 0x20, flags)
  }

  private fun play() {
    guest.int(At.GAUGES, gauges)
    for ((place, part) in listOf(At.COMPASS to compass, At.DRIVE_MAP to map, At.ROUNDS to rounds, At.GRENADES to grenades)) {
      guest.int(gauges + place, part)
      guest.byte(part + At.SHOWN, 1)
    }
    guest.int(compass, At.COMPASS_CLASS)
    val glass = guest.room(0x40)
    guest.int(compass + At.GLASS, glass)
    guest.float(glass + At.SPRITE_X, 102f, 388f)
    guest.float(compass + At.TURNED, -30f)
    guest.float(compass + At.SOLID, 1f)
    guest.float(At.HEADING, 90f)
    guest.int(At.MOMENT, moment)
    guest.int(At.PLAYER, guest.room(8).also { guest.int(it + 4, player) })
    guest.int(At.TIME, 5000)
    guest.int(state + At.HEALTH, 600)
    guest.int(state + At.POSE_FLAGS, 2)

    // The second of the things in the world is what he has in his hands.
    guest.int(moment + At.IN_HAND, 0x1001)
    val hands = guest.room(8)
    guest.int(At.THINGS + 8, hands, 1)
    guest.byte(hands + 3, 2)
    val kinds = guest.room(0x40)
    guest.int(At.WEAPONS, kinds)
    guest.int(At.WEAPON_COUNT, 12)
    guest.int(state + At.CARRIED, (1 shl 2) or (1 shl 3) or (1 shl 12))
    for ((weapon, use, slot) in listOf(Triple(2, 0, 1), Triple(3, 1, 4), Triple(12, 0, 1))) {
      val kind = guest.room(0x5d0)
      guest.int(kinds + 4 * weapon, kind)
      guest.int(kind + At.KIND_USE, use)
      guest.int(kind + At.KIND_SLOT, slot)
      guest.int(kind + At.KIND_MAGAZINE, 8)
      val name = guest.room(20)
      guest.text(name, mapOf(2 to "M1 Garand", 3 to "Grenade", 12 to "Thompson").getValue(weapon))
      guest.int(At.WEAPON_NAMES + weapon * At.WEAPON_NAME, name)
    }
    guest.int(rounds + 0x14, 5, 120)
    guest.int(grenades + 0x1c, 4, 2)

    // A goal with a part that is done, and one that has not come yet.
    val first = At.GOALS + At.GOAL_SIZE
    val part = At.GOALS + At.FIRST_PART * At.GOAL_SIZE
    guest.int(first, 4)
    guest.int(first + At.GOAL_NEXT, part)
    guest.text(first + At.GOAL_TEXT, "Terminez l'entra\u00eenement")
    guest.int(part, 3)
    guest.text(part + At.GOAL_TEXT, "Prenez le M1 Garand")
    guest.text(first + At.GOAL_SIZE + At.GOAL_TEXT, "Later")
  }

  private fun marks(f: GamePanelFrame) = (0 until f[Field.Nearby]).map { f[it * 2 + 1].let { look -> look and 7 to (look ushr 16) } }

  @Test
  fun weaponsAndGoals() {
    assertNull(guest.read(CallOfDuty3Reader()))
    play()
    val f = guest.read(CallOfDuty3Reader())!!
    assertEquals(listOf("M1 Garand", "Thompson", "Terminez l'entra\u00eenement", "\tPrenez le M1 Garand"), f.lines)
    assertEquals(1 or (DutyGauges.DONE shl 2), f[Field.PrimaryDone])
    assertEquals(listOf(5, 120, 8, 4, 2), listOf(Field.Clip, Field.Reserve, Field.Magazine, Field.Grenades, Field.Special).map { f[it] })
    assertEquals(2, f[Field.Pose])

    guest.byte(At.FILM, 1)
    assertNull(guest.read(CallOfDuty3Reader()))
    guest.byte(At.FILM, 0)
    guest.int(At.TIME, 500)
    assertNull("while it loads", guest.read(CallOfDuty3Reader()))
  }

  @Test
  fun compass() {
    play()
    mark(At.FRIENDS, 10f, -20f, 45f, 0)
    mark(At.FRIENDS + At.MARK_SIZE, 0f, 5f, 45f, 0x20)
    mark(At.FOES, 3f, 4f, 100f, 2)
    mark(At.FOES + At.FOE_SIZE, 3f, 4f, 100f, 0)
    mark(At.TANKS, 1f, 1f, 90f, 2)
    guest.float(compass + At.GOAL_MARKS + At.GOAL_MARK_SIZE, 100f, 380f, 1f)
    guest.byte(compass + At.GOAL_MARKS + At.GOAL_MARK_SIZE + At.MARK_SHOWN, 1)
    guest.float(compass + At.GOAL_MARKS + At.GOAL_MARK_SIZE + 0x10, 1f, 1.5f)
    guest.byte(compass + At.GOAL_MARKS + At.GOAL_MARK_SIZE + 0x18, 1, 1)
    var f = guest.read(CallOfDuty3Reader())!!
    assertEquals(1 to 3300, f[Field.Radar] to f[Field.Facing])
    assertEquals(listOf(5 to 150, DutyGauges.FOE_TANK to 0, DutyGauges.FRIEND to 45, DutyGauges.FRIEND to 0), marks(f))
    assertEquals(-32 to -128, f.pointX(0) to f.pointY(0))
    guest.int(At.FOES_SHOWN, 1)
    f = guest.read(CallOfDuty3Reader())!!
    assertEquals(listOf(DutyGauges.FOE to 350), marks(f).filter { it.first == DutyGauges.FOE })
    // It fades when he stands still.
    guest.byte(compass + At.AWAY, 1)
    assertEquals(0, guest.read(CallOfDuty3Reader())!!.let { it[Field.Radar] + it[Field.Nearby] })
  }

  @Test
  fun mapOfTheRoads() {
    play()
    mark(At.FRIENDS, 10f, -20f, 45f, 0)
    guest.int(At.DRIVES_BY_MAP, 1)
    guest.int(map, At.DRIVE_MAP_CLASS)
    assertEquals("without its picture", 0, guest.read(CallOfDuty3Reader())!![Field.Radar])
    val record = guest.room(0x40)
    guest.int(record + At.RECORD_TEXTURE, 0x40001, guest.room(8), 0, 0x02200c29)
    guest.int(map + 8, sprite(record + At.RECORD_TEXTURE))
    guest.float(map + 0x2c, .4f, 0f, .6f)
    guest.float(map + 0x3c, .1f, .3f)
    guest.float(map + 0x50, 1.5707964f)
    val reader = CallOfDuty3Reader()
    val f = guest.read(reader)!!
    assertEquals(listOf(DutyGauges.BY_MAP, 32768, 13107, 900, 0), listOf(Field.Radar, Field.East, Field.North, Field.Facing, Field.Nearby).map { f[it] })
    assertEquals(setOf("map"), reader.textures!!.keys)
  }

  @Test
  fun inATank() {
    play()
    val tank = guest.room(0x300)
    guest.int(At.THINGS + 16, tank, 3)
    guest.int(player + At.PLAYER_VEHICLE, 0x3002)
    guest.int(tank + 0x20c, 1)
    guest.int(tank + 0x2f8, 250, 1000)
    guest.int(state + At.FLAGS, At.FLAG_SEATED)
    val gauge = guest.room(8)
    guest.int(gauges + At.TANK, gauge)
    guest.byte(gauge + At.SHOWN, 1)
    var f = guest.read(CallOfDuty3Reader())!!
    assertEquals("on another seat", listOf(0, 0, -1), listOf(Field.Vehicle, Field.Pose, Field.Clip).map { f[it] })
    guest.int(state + At.SEAT, At.SEAT_OF_TANK)
    f = guest.read(CallOfDuty3Reader())!!
    assertEquals(1 to 250, f[Field.Vehicle] to f[Field.Condition])
  }

  @Test
  fun longGoalsTakeSeveralLines() {
    val goal = "Get a Thompson sub-machine gun from the supply crate."
    fun rows(room: Int) = DutyGauges.wrapped(goal, room.toFloat()) { it.length.toFloat() }
    assertEquals(listOf("Get a Thompson", "sub-machine gun", "from the supply", "crate."), rows(16))
    assertEquals(listOf(goal), rows(goal.length))
  }
}
