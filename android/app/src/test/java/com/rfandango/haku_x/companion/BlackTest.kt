package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.BlackReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackTest {
  private val guest = FakeGuest()
  private val game = guest.room(0x22000)
  private val player = guest.room(0x6000)
  private val display = guest.room(0x100)
  private val data = guest.room(0x1000)
  private val table = guest.room(At.KINDS * At.ENTRY)
  private val carried = guest.room(8)
  private val achieved = guest.room(0x40)

  private fun texts(vararg texts: Pair<Int, String>) {
    val all = guest.room(0x10)
    val list = guest.room(4 * texts.size)
    guest.int(data + At.TEXTS, all)
    guest.int(all + 8, texts.size, list)
    for ((i, text) in texts.sortedBy { it.first }.withIndex()) {
      val entry = guest.room(80)
      guest.int(list + 4 * i, entry)
      guest.int(entry, text.first)
      guest.byte(entry + 4, *text.second.toByteArray().map { it.toInt() }.toIntArray())
    }
  }

  private fun weapon(slot: Int, kind: Int, loaded: Int, magazine: Int, rounds: Int, name: Int): Int {
    val entry = table + At.ENTRY * kind
    val build = guest.room(0x100)
    val look = guest.room(0x10)
    val gun = guest.room(0x110)
    val state = guest.room(0x30)
    guest.int(entry, kind, 0x54461400, build)
    guest.int(entry + 0x18, look)
    guest.int(look + 0xc, name)
    guest.int(build + 0x60, magazine, rounds)
    guest.byte(gun, kind)
    guest.int(gun + 0xe8, entry, build, player + At.PERSON, state)
    guest.int(state + 4, gun, build)
    guest.short(state + 0x18, loaded)
    guest.int(carried + 4 * slot, gun)
    return gun
  }

  private fun play() {
    guest.int(At.GAME, game)
    guest.int(At.PLAYER, player)
    guest.int(At.DISPLAY, display)
    guest.int(At.MISSION_DATA, data)
    guest.int(game + At.PLAY, game + At.MISSION)
    guest.int(game + At.DIFFICULTY, 1)
    guest.byte(game + At.LEVEL, 5)
    guest.int(display + At.DISPLAY_MODE, At.WHOLE_DISPLAY)
    guest.int(player + At.PERSON, At.PERSON_CLASS)
    guest.float(player + At.HEALTH, 599.5f)
    guest.byte(player + At.FIRST_AID, 2)
    guest.short(player + At.ROUNDS, 30)
    guest.short(player + At.ROUNDS + 2 * At.GRENADES, 4)

    val kinds = guest.room(8)
    guest.int(At.WEAPONS, guest.room(4).also { guest.int(it, kinds) })
    guest.byte(kinds + 1, At.KINDS)
    guest.int(kinds + 4, table)
    guest.int(player + At.CARRIED, carried)
    weapon(0, 0, 15, 15, 0, 100)
    val rifle = weapon(1, 3, 7, 30, 2, 101)
    guest.short(player + At.ROUNDS + 4, 90)
    guest.byte(rifle + 0x108, 1)
    guest.int(player + At.IN_HAND, rifle)

    // One done, the one he is at, and two kinds of secondary ones.
    val list = guest.room(4 * 12)
    guest.int(player + At.OBJECTIVES, list, 4)
    for ((i, it) in listOf(listOf(1, 0, 3, 200), listOf(5, 0, 2, 201), listOf(3, 2, 1, 0), listOf(9, 1, 1, 0)).withIndex()) {
      val about = guest.room(0x18)
      guest.int(about + 0x10, it[3])
      guest.byte(about + 0x14, it[0])
      guest.byte(about + 0x15, it[1] shl 1)
      guest.int(list + 12 * i, about, if (i == 1) 3 else 0, it[2])
    }
    guest.int(At.ACHIEVED, guest.room(4).also { guest.int(it, achieved) })
    guest.byte(achieved + At.PRIMARY_DONE, 1)
    guest.byte(achieved + At.SECONDARY_DONE + 1, 2)
    for ((i, level) in listOf(0, 1, 5).withIndex()) guest.byte(At.ORDER + i, level)
    guest.short(At.WANTED + 2 * At.WANTED_MISSION + At.WANTED_DIFFICULTY, 3)

    texts(
      100 to "dc3 elite", 101 to "m16a2", 201 to "find the général", At.LEVEL_NAMES[5] to "tivliz asylum", At.DIFFICULTIES[1] to "normal",
      At.ROUNDS_OF[3] to "lead tip",
    )
  }

  @Test
  fun playerWeaponsAndMission() {
    assertNull(guest.read(BlackReader()))
    play()
    val f = guest.read(BlackReader())!!
    assertEquals(listOf(600, 1200, 2, 4), listOf(f[Field.Health], f[Field.Capacity], f[Field.FirstAid], f[Field.Grenades]))
    assertEquals(listOf("tivliz asylum", "normal", "find the général", "", "lead tip", "dc3 elite", "m16a2"), f.lines)
    val (pistol, rifle) = List(f[Field.Weapons]) { BlackWeapon(f, it) }
    assertEquals(listOf(15, 15, 30), listOf(pistol.loaded, pistol.magazine, pistol.spare))
    assertEquals(listOf(7, 30, 90), listOf(rifle.loaded, rifle.magazine, rifle.spare))
    assertEquals(listOf(false, false, false), listOf(pistol.inHand, pistol.hasSuppressor, pistol.suppressed))
    assertEquals(listOf(true, true, true), listOf(rifle.inHand, rifle.hasSuppressor, rifle.suppressed))
    assertEquals("M16A2" to "weapon3", rifle.name to rifle.picture)
    assertEquals(2 to 5, f.pointX(BlackGauges.PARTS) to f.pointY(BlackGauges.PARTS))
    // Destruction is there for the hardest difficulty only.
    assertEquals(listOf(0 to 0, 2 to 3), listOf(0, 1).map { f.pointX(BlackGauges.COUNTS + it) to f.pointY(BlackGauges.COUNTS + it) })
    assertEquals(listOf(1, 2, 3, 3), listOf(Field.PrimaryDone, Field.SecondaryDone, Field.SecondaryAll, Field.SecondaryWanted).map { f[it] })

    guest.byte(player + At.HELD, 1)
    assertNull("the words with which it begins", guest.read(BlackReader()))
    guest.byte(player + At.HELD, 0)
    guest.int(game + At.PLAY, game + 0x20220)
    assertNull("a film", guest.read(BlackReader()))
  }

  @Test
  fun modelOfAWeapon() {
    play()
    val pack = guest.room(0x10)
    val list = guest.room(0x10)
    val model = guest.room(0x40)
    val mesh = guest.room(At.MESH)
    val part = guest.room(0x30)
    val corners = guest.room(4 * At.VERTEX)
    val order = guest.room(8)
    val look = guest.room(8)
    val texture = guest.room(0x10)
    val pixels = guest.room(8)
    guest.int(data + At.MODELS, pack)
    guest.int(pack + 8, 1, list)
    guest.int(list, 3 + At.LOW_DETAIL.toInt(), 0x54461400, model)
    guest.int(model + 0x10, At.MODEL_KIND.toInt(), (At.MODEL_KIND ushr 32).toInt())
    guest.int(model + 0x1c, mesh)
    guest.int(model + 0x24, 1)
    guest.int(model + 0x38, look)
    guest.int(look + 4, texture)
    guest.int(texture, 0x40001, pixels, 0, 0x02200c29)
    guest.short(pixels, 0xffff)
    guest.int(mesh, 1, corners, 0, part, 1, At.VERTEX)
    guest.int(part + 0x20, At.STRIP, 4, order)
    for (i in 0 until 4) {
      guest.short(order + 2 * i, i)
      guest.float(corners + At.VERTEX * i + 4, i % 2 * .1f)
      guest.float(corners + At.VERTEX * i + 8, i / 2 * .4f)
    }
    val reader = BlackReader()
    guest.read(reader)
    assertEquals(setOf("weapon3"), reader.textures!!.keys)
    val picture = reader.textures!!.getValue("weapon3").image("weapon3")
    assertEquals(640 to 160, picture.width to picture.height)
    assertTrue(picture.pixels.all { it ushr 24 == 255 && it and 255 > 200 })
    val before = reader.textures
    guest.read(reader)
    assertTrue(before === reader.textures)
  }

  @Test
  fun barsAndRows() {
    assertEquals(listOf(0, 1, 11, 22, 22), listOf(0, 1, 600, 1199, 1200).map { BlackGauges.stripes(it, 1200) })
    assertEquals(0, BlackGauges.stripes(0, 0))
    assertEquals(listOf("RENDEZVOUS WITH", "BLACK CELL"), BlackGauges.wrap("RENDEZVOUS WITH BLACK CELL", 3, 17))
  }
}
