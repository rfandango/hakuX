package com.rfandango.haku_x.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShaolinMonksTest {
  private val guest = FakeGuest()
  private val progress = guest.room(0x5000)
  private val fighters = List(2) { guest.room(0x2000) }
  private val bodies = List(2) { guest.room(0x400) }

  private fun play(mode: Int = ShaolinMonksReader.STORY) = with(ShaolinMonksReader) {
    guest.byte(SHOWN, 1)
    guest.byte(PLAYED, 1)
    guest.int(PROGRESS, progress)
    guest.int(progress + MODE, mode, 0, 2, 100)
    for (i in 0..1) {
      guest.int(FIGHTERS + i * FIGHTERS_STEP, fighters[i])
      guest.int(fighters[i] + NUMBER, i + 1)
      guest.short(fighters[i] + CHARACTER, if (i == 0) 0 else 0x52)
      guest.int(fighters[i] + BODY, bodies[i] + BODY_IN)
      guest.int(bodies[i] + HEALTH, 90 - 30 * i)
      guest.float(ENERGY + i * ENERGY_STEP, 60.4f)
      guest.byte(progress + MOVES + i * MOVES_STEP, 1, 2, 3, 4 - i)
      guest.byte(progress + MOVES + i * MOVES_STEP + FIRST_COMBO + 3, 1)
      val results = progress + RESULTS + i * RESULTS_STEP
      guest.int(results, 9, 5000 + i, 12)
      guest.float(results + RAGE, 700f)
      guest.int(results + RAGE_PARTS, 2)
    }
    guest.byte(ROOMS, *IntArray(ROOM_COUNT * ROOM_SIZE) { NO_SECRET })
  }

  @Test
  fun onePlayerAndTwo() {
    assertNull(guest.read(ShaolinMonksReader()))
    play()
    guest.int(ShaolinMonksReader.FOUND, 0x427, 0x432)
    guest.int(ShaolinMonksReader.FOUND + ShaolinMonksReader.FOUND_COUNT, 2)
    val f = guest.read(ShaolinMonksReader())!!
    assertEquals(listOf(1, 90, 200), listOf(f[Field.Members], f[Field.Health], f[Field.Capacity]))
    val first = MonksFighter(f, 0)
    assertEquals("Liu Kang", first.name)
    assertEquals(listOf(1, 2, 3, 4), List(4) { first.level(it) })
    assertEquals(listOf(3), (0..4).filter { first.hasCombo(it) })
    assertEquals("the other one is another character's", listOf(1), (0..11).filter { first.found(it) })
    assertEquals(listOf(60, 700, 2, 5000, 12), listOf(first.energy, first.rage, first.parts, first.experience, first.bestCombo))
    assertFalse(first.onMap)

    guest.int(progress + ShaolinMonksReader.MODE, ShaolinMonksReader.KO_OP)
    val both = guest.read(ShaolinMonksReader())!!
    assertEquals(listOf(2, 150), listOf(both[Field.Members], both[Field.Health]))
    assertEquals("Scorpion" to 5001, MonksFighter(both, 1).let { it.name to it.experience })
  }

  @Test
  fun notInMenusAndScenes() {
    play()
    for (flag in listOf(ShaolinMonksReader.SHOWN, ShaolinMonksReader.PLAYED)) {
      guest.byte(flag, 0)
      assertNull(guest.read(ShaolinMonksReader()))
      guest.byte(flag, 1)
    }
    assertTrue(guest.read(ShaolinMonksReader()) != null)
  }

  @Test
  fun aRoomCountsWithAllItsSecrets() {
    play()
    val row = ShaolinMonksReader.ROOMS + 7 * ShaolinMonksReader.ROOM_SIZE + 2
    guest.byte(row, 13) // bit 0x65 + 13
    guest.byte(row + 9, 65) // bit 0xa6 + 65
    guest.byte(ShaolinMonksReader.ROOMS + 2 + 19, 11) // another room's
    val reader = ShaolinMonksReader()
    fun take(bit: Int) = (ShaolinMonksReader.TAKEN + bit / 32 * 4).let { guest.int(it, guest.bytes.getInt(it) or (1 shl bit % 32)) }
    take(0x65 + 13)
    assertEquals(0 to 2, guest.read(reader)!!.let { it[Field.Secrets] to it[Field.SecretsCap] })
    take(0xa6 + 65)
    assertEquals(1 to 2, guest.read(reader)!!.let { it[Field.Secrets] to it[Field.SecretsCap] })
  }

  @Test
  fun placesOnTheMap() = with(ShaolinMonksReader) {
    play()
    val pixels = guest.room(256 * 256)
    val list = guest.room(6 * TEXTURE)
    val names = DISPLAY.values + 0xb2e
    val all = guest.room(0x40)
    guest.int(TEXTURES, all)
    guest.int(all + FIRST_TEXTURE, list, list + names.size * TEXTURE)
    for ((i, number) in names.withIndex()) {
      val texture = guest.room(20)
      guest.int(texture, 0x40001, pixels, 0, 0x07710f29)
      guest.int(list + i * TEXTURE, 0x10001, 1, number, 8, texture, pixels)
    }
    guest.int(ROOM_PICTURE, 0xb2e, 3, 4 shl 16)
    val scale = guest.room(20)
    guest.float(scale, 407f, 407f, 0f)
    guest.int(scale + 12, 22, 70)
    guest.byte(MAP + MAP_SHOWN, 1, 1)
    guest.int(MAP + MAP_SCALE, scale)
    guest.float(MAP + MAP_X, -2777f, -1243f, 940f)
    guest.float(fighters[0] + X, 1293f, 0f, 940f + 814f)
    guest.float(fighters[0] + TURN, -1024f)
    val thing = guest.room(16)
    guest.float(thing + 4, -2777f, 0f, 940f)
    guest.int(MAP + ICONS + 3 * ICON, thing, 1, 0, 2)
    val reader = ShaolinMonksReader()
    val f = guest.read(reader)!!
    assertEquals(0xb2e, f[Field.Room])
    val fighter = MonksFighter(f, 0)
    assertEquals(listOf(-32f, -4f), listOf(fighter.east, fighter.north))
    assertEquals(90, fighter.facing)
    assertEquals(1, f[Field.Nearby])
    assertEquals(listOf(2f, -42f, -6f), MonksMark(f, 0).let { listOf(it.kind.toFloat(), it.east, it.north) })
    val before = reader.textures!!
    assertEquals(DISPLAY.keys + "room${0xb2e}", before.keys)

    // On the way to another room there is no map, and the rest stays.
    guest.byte(MAP + MAP_SHOWN, 0)
    assertEquals(0, guest.read(reader)!![Field.Room])
    assertEquals(DISPLAY.keys, reader.textures!!.keys)
    assertSame(before["letters"], reader.textures!!["letters"])
  }

  @Test
  fun movesOfTheMenu() = with(ShaolinMonksReader) {
    play()
    val texts = guest.room(1751 * 4)
    guest.int(TEXTS, texts)
    fun say(number: Int, text: String) = guest.room(text.length + 1).also { guest.text(it, text); guest.int(texts + number * 4, it) }
    fun node(name: Int, text: Int = -1, cost: Int = -1, vararg children: Int): Int = guest.room(0x40).also {
      guest.int(it + NODE_COUNT, children.size, 0, guest.room(children.size * 4 + 4).also { list -> guest.int(list, *children) }, name, text)
      guest.int(it + NODE_COST, cost)
    }
    say(COMBOS, "Combos")
    say(FATALITIES, "Fatalities")
    say(1, "Fireball.\nLiu Kang fires a single,\nfirey projectile.\n\$ + *")
    say(2, "Combo: Fire-Ender\n ~ , * , *")
    say(3, "<  >  }  }  *")
    say(0x428, "Fire/Kick Combo")
    val special = node(SPECIAL_MOVES, -1, -1, node(5), node(5, -1, -1, node(5, 1, 3000)))
    val character = node(
      0, -1, -1, node(0x192, -1, -1, node(5)), special, node(COMBOS, -1, -1, node(5, 2, 5000)), node(FATALITIES, -1, -1, node(0x428, 3)),
    )
    val tree = guest.room(0x40)
    guest.int(TREE, tree, 0, 1)
    guest.int(tree + NODE_COUNT, 1, guest.room(4).also { guest.int(it, character) })
    val f = guest.read(ShaolinMonksReader())!!
    val moves = f.lines.map(MonksMove::of)
    assertEquals(listOf("Fireball", "Fire-Ender", "Fire/Kick Combo"), moves.map { it.name })
    assertEquals(listOf("\$ + *", "~ , * , *", "<  >  }  }  *"), moves.map { it.buttons })
    assertEquals(listOf(3000, 5000, 0), moves.map { it.cost })
    assertEquals(listOf(MonksMove.SPECIAL, MonksMove.COMBO, MonksMove.FATALITY), moves.map { it.kind })
    assertEquals(listOf(1, 0, 0), moves.map { it.button })
    assertEquals(listOf(0, 0, 2), moves.map { it.number })
    assertTrue(f[Field.Words] != 0)
  }

  @Test
  fun itTellsNoMoreThanTheGamesMenu() {
    val gauges = ShaolinMonksGauges()
    val v = GamePanelFrame()
    v.values[Field.Points.ordinal + 1] = 2 or (0b01000 shl 16) // two levels of the first kind, and the fourth combo
    v.values[Field.Points.ordinal + 6] = 5000
    fun sale(kind: Int, number: Int, cost: Int) = gauges.sale(MonksFighter(v, 0), MonksMove(0, kind, 0, number, cost, "", ""))
    assertEquals(ShaolinMonksGauges.Sale.Has, sale(MonksMove.SPECIAL, 1, 3000))
    assertEquals(ShaolinMonksGauges.Sale.CanBuy, sale(MonksMove.SPECIAL, 2, 5000))
    assertEquals(ShaolinMonksGauges.Sale.TooDear, sale(MonksMove.SPECIAL, 2, 5001))
    assertEquals(ShaolinMonksGauges.Sale.Later, sale(MonksMove.SPECIAL, 3, 0))
    assertEquals(ShaolinMonksGauges.Sale.Has, sale(MonksMove.COMBO, 3, 9000))
    assertEquals(ShaolinMonksGauges.Sale.CanBuy, sale(MonksMove.COMBO, 4, 5000))
  }
}
