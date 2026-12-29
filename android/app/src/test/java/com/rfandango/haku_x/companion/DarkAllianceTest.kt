package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.DarkAllianceReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkAllianceTest {
  private val guest = FakeGuest()
  private val p = At.FIRST
  private val reader = DarkAllianceReader(p)
  private val figure = guest.room(0x80)
  private var nextFile = 0

  /** A text under its name, at the place that the game would look for it first. */
  private fun words(name: String, text: String, texts: Int = TEXTS) = with(guest) {
    var sum = 0
    for (letter in name) {
      sum += letter.code
      sum += sum shl 10
      sum = sum xor (sum shr 6)
    }
    sum += sum shl 3
    sum = sum xor (sum shr 11)
    val at = room(name.length + 4 + text.length * 2)
    text(at, name)
    short(at + (name.length + 2 and 1.inv()), *text.map { it.code }.toIntArray(), 0)
    var place = sum and 0xfff
    while (bytes.getInt(texts + place * 4) != 0) place = place + 1 and 0xfff
    int(texts + place * 4, at)
  }

  /** A picture of eight by eight pixels, of which the first [width] by [height] are used, with all of them in one colour. */
  private fun picture(width: Int, height: Int, colour: Int): Int = with(guest) {
    val at = room(0x40)
    short(at, width, height)
    val texture = room(0x20)
    val palette = room(0x20)
    int(at + SnowblindPicture.TEXTURE, texture)
    int(at + SnowblindPicture.COLOURS, palette)
    val pixels = room(64)
    val colours = room(1024)
    int(texture, 0x40001, pixels, 0, 0x3300b29)
    int(palette, 0x30001, colours)
    byte(pixels, *IntArray(64) { 5 })
    int(colours + 5 * 4, colour)
    at
  }

  private fun file(name: String, parts: Map<String, Int>) = with(guest) {
    val start = room(4 + parts.size * 0x40)
    val entry = FILES + nextFile++ * 0x44
    text(entry, name)
    int(entry + 0x30, start)
    int(start, parts.size)
    for ((i, part) in parts.toSortedMap().entries.withIndex()) {
      text(start + 4 + i * 0x40, part.key)
      int(start + 4 + i * 0x40 + 0x38, part.value)
    }
  }

  private fun start() = with(guest) {
    int(p.players, 1)
    int(p.world, room(0x80))
    text(p.area, "cellar1")
    text(p.player, "Vahn")
    byte(p.player + At.LEVEL_BEFORE, 2, 3)
    int(p.player + At.EXPERIENCE, 3100)
    int(p.needed, 0, 1000, 3000, 6000)
    float(p.player + At.HEALTH, 12.5f, 14f)
    float(p.player + At.MAGIC, 10f, 10f)
    int(p.player + At.GOLD, 250)
    float(p.player + p.weight, 9f, 170f)
    int(p.player + p.figure, figure)
    float(figure + At.FIGURE_PLACE, 0f, 0f)
    for (i in 0 until p.spellCount) short(p.player + p.spells + i * p.spellSize + At.SPELL_ICON, 0xffff)
    byte(p.player + p.chosen, 0xff)
  }

  /** A thing in one of the three lists. */
  private fun thing(list: Int, kind: String, count: Int, low: Int = 0, high: Int = 0): Int = with(guest) {
    val lists = p.player + p.things + list * (At.THINGS_MOST * p.thingSize + 8)
    val number = bytes.getInt(lists + At.THINGS_MOST * p.thingSize)
    val at = lists + number * p.thingSize
    int(lists + At.THINGS_MOST * p.thingSize, number + 1)
    val name = room(32)
    text(name, kind)
    val its = room(0x30)
    int(its, name)
    int(at, its, count, low, high)
    at
  }

  @Test
  fun person() {
    assertNull(guest.read(reader))
    start()
    words("cellar", "The Cellar")
    val f = guest.read(reader)!!
    assertEquals(listOf(12, 14, 10, 10), listOf(f[Field.Health], f[Field.Capacity], f[Field.Magic], f[Field.MagicCap]))
    assertEquals(listOf(3, 1, 2000, 2000), listOf(f[Field.Level], f[Field.Learning], f[Field.Experience], f[Field.ExperienceCap]))
    assertEquals(listOf(250, 90, 170, -1), listOf(f[Field.Money], f[Field.Burden], f[Field.BurdenCap], f[Field.Reserve]))
    assertEquals(-1, f[Field.Selected])
    assertEquals(listOf("Vahn", "The Cellar"), f.lines.take(2))
    guest.byte(p.noGauges, 1)
    assertNull(guest.read(reader))
    guest.byte(p.noGauges, 0)
    guest.int(p.players, 2)
    assertNull(guest.read(reader))
  }

  @Test
  fun belongings() = with(guest) {
    start()
    words("longsword_name", "Long Sword")
    words("it_flaming", "Flaming")
    words("it_mithral", "Mithral")
    words("it_darkwood", "Darkwood")
    words("it_speed", "of Speed")
    // The letters of some texts are counted from another number on.
    words("flamingarrow_name", "Arrow".map { (it.code - 0x20 + 0xf800).toChar() }.joinToString(""))
    val sword = thing(0, "longsword", 1, low = (1 shl 4) or (1 shl 9) or 2, high = 1 shl 10)
    val quiver = thing(0, "arrow", 40)
    thing(2, "healingpotion", 3)
    thing(2, "exhealingpotion", 1)
    thing(2, "rejuvpotion", 2)
    int(p.player + p.figure + At.WORN + At.RIGHT_HAND * 4, sword)
    int(p.player + p.figure + At.WORN + At.QUIVER * 4, quiver)
    val spell = p.player + p.spells + 5 * p.spellSize
    text(spell, "flamingarrow")
    short(spell + At.SPELL_ICON, 6)
    byte(p.player + p.chosen, 5)
    val f = read(reader)!!
    assertEquals(listOf(4, 2, 40), listOf(f[Field.HealthPotions], f[Field.ManaPotions], f[Field.Reserve]))
    assertEquals(7 shl 8, f[1])
    assertEquals(5, f[Field.Selected])
    assertEquals("Flaming Darkwood Long Sword of Speed +2", f.lines[2])
    assertEquals("Arrow", f.lines.last())
    // Nobody has looked at it closely.
    int(sword + At.THING_STATE, 1 shl 24)
    assertEquals("Long Sword", read(reader)!!.lines[2])
  }

  /** In the second game stones are set in things, which has a name of its own for each pair of them. */
  @Test
  fun secondGame() = with(guest) {
    val p = At.SECOND
    int(p.players, 1)
    int(p.world, room(0x80))
    text(p.area, "caravan")
    text(p.player, "Dorn")
    int(p.player + At.CHARACTER, 9)
    byte(p.player + At.LEVEL_BEFORE, 1, 1)
    int(p.needed, 0, 1000)
    float(p.player + At.HEALTH, 17f, 17f)
    float(p.player + At.MAGIC, 8f, 8f)
    byte(p.player + p.moreHealth, 5)
    float(p.player + p.weight, 12f, 240f)
    int(p.player + p.figure, figure)
    for (i in 0 until p.spellCount) short(p.player + p.spells + i * p.spellSize + At.SPELL_ICON, 0xffff)
    val sword = p.player + p.things
    val kind = room(0x30)
    val names = listOf("shortsword", "itm_Keen", "itm_Speed").associateWith { room(32).also { at -> text(at, it) } }
    int(kind, names.getValue("shortsword"))
    int(sword, kind, 1, 3)
    byte(sword + At.MADE, 1, 2, 3, 1)
    int(At.STONES_FRONT + (2 * 14 + 3) * 4, names.getValue("itm_Keen"))
    int(At.STONES_BACK + (2 * 14 + 3) * 4, names.getValue("itm_Speed"))
    int(p.player + p.figure + At.WORN, sword)
    words("shortsword_name", "Short Sword", SECOND_TEXTS)
    words("itm_Keen", "Keen", SECOND_TEXTS)
    words("itm_Speed", "of Speed", SECOND_TEXTS)
    val f = read(DarkAllianceReader(p))!!
    assertEquals(listOf(17, 22, 5, -1), listOf(f[Field.Health], f[Field.Capacity], f[Field.Face], f[Field.Selected]))
    assertEquals("+3 Keen Short Sword of Speed", f.lines[2])
  }

  @Test
  fun quests() = with(guest) {
    start()
    for (i in 1..6) {
      text(p.quests + (i - 1) * At.QUEST_SIZE, "Title$i")
      text(p.quests + (i - 1) * At.QUEST_SIZE + At.QUEST_TEXT, "Body$i")
      words("Title$i", "Quest $i")
      words("Body$i", "Do it $i times")
    }
    int(p.quests + At.QUEST_COUNT, 6)
    val f = read(reader)!!
    assertEquals(6, f[Field.Quests])
    assertEquals(listOf("Quest 6", "Do it 6 times", "Quest 5"), f.lines.drop(4).take(3))
    assertEquals("Do it 3 times", f.lines[11])
  }

  @Test
  fun map() = with(guest) {
    start()
    val crystal = picture(8, 8, 0x7f00ff00)
    val names = listOf("crystal", "up", "down", "north", "south", "west", "east")
    file("mapicons.lmp", names.associate { "$it.tex" to if (it == "crystal") crystal else picture(8, 8, -1) })
    file("hud.lmp", mapOf("hud_statusbar00.tex" to picture(7, 5, 0xfe102030.toInt())))
    val font = room(0x20)
    val glyphs = room(0x20)
    int(p.font, font)
    int(font, 1, 0, glyphs, 0, picture(8, 8, -1))
    short(glyphs, 'A'.code, 0, 6, 0, 8, 4, 7, -1)

    // A map that is a little more than one cell, and he is right of its middle.
    val world = bytes.getInt(p.world)
    int(world + At.MAP_PICTURE, picture(8, 6, 0x40ffffff))
    float(p.mapMiddle, 100f, 50f)
    float(figure + At.FIGURE_PLACE, 100f + 2 / p.mapScale, 50f - .99f / p.mapScale)
    short(figure + At.FIGURE_TURN, 0x4000)
    short(p.turn, 0x2000)
    byte(p.mapSeen, 128, 128)
    byte(p.mapSeen + p.mapSide, 128, 128)
    int(p.signCount, 2)
    float(p.signs, 100f, 50f)
    int(p.signs + At.SIGN_PICTURE, crystal)
    float(p.signs + At.SIGN_SIZE, 100f, 50f)
    int(p.signs + At.SIGN_SIZE + At.SIGN_PICTURE, crystal)
    int(p.signs + At.SIGN_SIZE + At.SIGN_NEEDS, 7)
    val f = read(reader)!!
    assertEquals(listOf(75, 25), listOf(f[Field.East], f[Field.North]))
    assertEquals(listOf(0, 45), listOf(f[Field.Facing], f[Field.View]))
    assertEquals(33, f[Field.Uncovered])
    assertEquals(1, f[Field.Nearby])
    assertEquals((15 shl 24) or (8 shl 12) or 6, f[SnowblindGauges.MARKS_AT])

    val found = reader.textures!!
    assertTrue(found.keys.containsAll(listOf("frame0", "letters", "crystal", "skills", "map", "map at")))
    val frame = found.getValue("frame0").image("frame0")
    assertEquals(listOf(7, 5, 0xfe102030.toInt()), listOf(frame.width, frame.height, frame.pixels[34]))
    val letters = found.getValue("letters").image("letters")
    assertTrue(letters.pixels.any { it ushr 24 == 255 })
    // It is there at least three times as large as a point, and shines through where the game's does.
    val map = found.getValue("map").image("map")
    val at = (found.getValue("map at") as RoadNumbers).numbers
    assertEquals(f[Field.Area], at[0].toInt())
    assertEquals(listOf(at[3].toInt() * 8, at[4].toInt() * 8), listOf(map.width, map.height))
    val corner = -at[1].toInt() * 8 + (((at[2] + at[4]) * 8).toInt() - 6) * map.width
    assertEquals(192 * 128 / 191, map.pixels[corner] ushr 24)

    // The same as long as he sees no more.
    assertTrue(found === read(reader).let { reader.textures })
    byte(p.mapSeen + 2, 128)
    repeat(12) { assertNotNull(read(reader)) }
    assertTrue(found !== reader.textures)
    assertTrue(found["frame0"] === reader.textures!!["frame0"])
  }

  @Test
  fun wrapped() {
    val lines = SnowblindGauges.wrap("one two three four", 2) { it.length <= 9 }
    assertEquals(listOf("one two", "three..."), lines)
  }

  private companion object {
    const val FILES = 0x27e708
    const val TEXTS = 0x430d00
    const val SECOND_TEXTS = 0x4bfc50
  }
}
