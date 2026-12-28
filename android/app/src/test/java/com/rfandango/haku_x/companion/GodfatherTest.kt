package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.GodfatherReader.Companion as At
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GodfatherTest {
  private val guest = FakeGuest()
  private val reader = GodfatherReader()
  private val display = guest.room(0x400)
  private val map = guest.room(0x1700)
  private val player = guest.room(0x1800)
  private val families = guest.room(0x100)
  private val missions = guest.room(0xd00)
  private val signs = List(3) { part("CrimewatchLevel${it + 1}", it < 2) }

  private fun part(name: String, shown: Boolean, vararg children: Int): Int = with(guest) {
    val text = room(name.length + 1).also { text(it, name) }
    room(0x80).also {
      int(it + At.PART_NAME, text)
      int(it + At.PART_FLAGS, if (shown) 1 else 0)
      int(it + At.PART_FIRST, children.firstOrNull() ?: 0)
      children.toList().zipWithNext { one, next -> int(one + At.PART_NEXT, next) }
    }
  }

  private fun words(at: Int, text: String) = with(guest) {
    int(at, room(text.length + 1).also { text(it, text) })
    short(at + 4, text.length)
  }

  private fun mark(index: Int, x: Float, z: Float, flags: Int, color: Int) = with(guest) {
    val kind = room(0x30)
    float(kind + At.KIND_CUT, .5f, .25f, .125f, .0625f)
    int(kind + At.KIND_FLAGS, flags)
    int(kind + At.KIND_COLOR, color)
    val at = map + At.MARKS + index * At.MARK_SIZE
    float(at + At.MARK_PLACE, x, 0f, z)
    int(at + At.MARK_KIND, kind)
    byte(at + At.MARK_ON, 1)
  }

  private fun weapon(place: Int, name: String, number: Int, gun: Boolean, count: Int) = with(guest) {
    val weapon = room(0x200)
    int(player + At.CARRIED + place * At.CARRIED_SIZE, weapon + At.WEAPON_INSIDE)
    int(player + At.CARRIED + place * At.CARRIED_SIZE + At.COUNT, count)
    byte(weapon + At.IS_GUN, if (gun) 1 else 0)
    byte(weapon + At.NUMBER, number)
    words(weapon + At.NAME, name)
    int(weapon + At.STORE, room(0x20).also { int(it + 2 * 4, count) })
    int(weapon + At.IN_CLIP, 6)
    int(weapon + At.KIND, 2)
  }

  private fun play() = with(guest) {
    int(At.DISPLAY, display)
    int(At.PLAYERS, room(8).also { holder -> int(holder + 4, room(4).also { int(it, player + At.PLAYER_INSIDE) }) })
    int(At.WALLET, room(0x20).also { int(it + At.MONEY, 1250) })
    int(At.FAMILIES, families)
    int(At.NEIGHBORHOODS, room(0x400))
    int(At.MISSIONS, missions)
    int(At.STATISTICS, room(0x40).also { int(it + 0x28, statistics()) })

    val corner = part("hudcontrol_minimap", true, part("On_Street", true), part("Cross_Street", false), *signs.toIntArray())
    int(display + At.ROOT, part("gfhud_root", true))
    int(display + At.GAUGES, part("normal_HUD", true, part("hudcontrol_playerhealth", true), corner))
    int(display + At.SMALL_MAP, map)
    int(display + At.HEALTH_BAR, room(0x80).also { int(it + At.BAR_FULL, 1500, 1095) })
    int(display + At.HEALING_BAR, room(0x80).also { int(it + At.BAR_FULL, 1500, 1200) })
    byte(display + At.WEAPON, 7)
    int(display + At.ROUNDS, 6)
    int(display + At.SPARE, 30)
    words(display + At.STREET, "Bowery_St.")
    words(display + At.CROSSING, "Canal St.")
    words(display + At.TIME, "Jeudi, 23h30")

    val way = room(0x50)
    int(player + At.WAY, way)
    float(way + 0x30, 1f, 0f, 0f)
    int(player + At.STRIPES, 2)
    weapon(1, "[c=0xff]Pistolet[c] .38", 7, gun = true, count = 30)
    weapon(5, "Dynamite", 9, gun = false, count = 3)

    float(map + At.HERE, 100f, 0f, -50f)
    mark(0, 0f, 0f, 0, 0xff0000ff.toInt())
    mark(1, 10f, 10f, At.BOUND, -1)

    float(families + At.FAMILY_LIMITS, 99f, 299f, 499f, 749f)
    float(families + At.FAMILY_FIRST + At.FAMILY_SIZE, 300f, 0f, 0f, 1f)

    short(missions + At.GOAL_COUNTS, 1)
    words(missions + At.GOALS[0], "Allez \u00e0 la planque")
  }

  /** The third level, half way from the second one's points to its own. */
  private fun statistics() = with(guest) {
    val line = room(0x20).also { float(it, Float.NEGATIVE_INFINITY, 0f, 0f, 500f, 1f, 1000f, 2f, 3000f) }
    val values = room(0x40)
    int(values, At.RESPECT)
    float(values + 8, 2000f)
    int(values + 0x14, At.LEVEL)
    float(values + 0x14 + 8, 2f)
    room(0x30).also { table ->
      int(table + 4, 1, 2)
      int(table + 0x1c, room(12).also { int(it, At.LEVEL_LINE, 4, line) }, values)
    }
  }

  @Test
  fun inTheCity() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(GodfatherGauges.GAUGES_SHOWN, f[Field.Shown])
    assertEquals(listOf(1500, 1095, 1200), listOf(f[Field.Capacity], f[Field.Health], f[Field.Healing]))
    assertEquals(1250, f[Field.Money])
    assertEquals(listOf(2, 2, 500), listOf(f[Field.Rank], f[Field.Level], f[Field.Progress]))
    assertEquals(((100 * At.MAP_SCALE + At.MAP_X) * 16).toInt(), f[Field.East])
    assertEquals(90, f[Field.Facing])
    assertEquals(2, f[Field.Heat])
    assertEquals(-1, f[Field.Chase])
    assertEquals(0, f[Field.Indoors])
    assertEquals(2 or (1 shl 8), f[1])
    // The marks: one that stays, whose red is in the lowest byte, and one that is bound to somebody.
    assertArrayEquals(intArrayOf(19863 shl 16 or 15922, 0x80402010.toInt(), 0xffff0000.toInt()), f.places)
    assertEquals(1, f[Field.Nearby])
    assertEquals(-1, f[GodfatherGauges.MARKS_AT + 2])
    // What he carries.
    assertEquals(1, f[Field.Selected])
    assertEquals(7 or (36 shl 8) or (1 shl 24) or (1 shl 25), f[GodfatherGauges.CARRIED_AT + 1])
    assertEquals(9 or (3 shl 8) or (1 shl 25), f[GodfatherGauges.CARRIED_AT + 5])
    assertEquals(listOf("Bowery St.", "", "", "Jeudi, 23h30"), f.lines.take(4))
    assertEquals("Pistolet .38", f.lines[GodfatherGauges.NAMES + 1])
    assertEquals(listOf("-Allez \u00e0 la planque"), f.lines.drop(GodfatherGauges.NAMES + GodfatherGauges.WEAPONS))
  }

  @Test
  fun closed() {
    play()
    guest.int(display + At.PAUSED, 2)
    assertNull(guest.read(reader))
    guest.int(display + At.PAUSED, 0)
    val words = guest.read(reader)!![Field.Words]
    guest.short(missions + At.GOALS[0] + At.GOAL_FLAGS, 8)
    val f = guest.read(reader)!!
    assertEquals("+Allez \u00e0 la planque", f.lines.last())
    assertEquals(false, words == f[Field.Words])
  }

  @Test
  fun unpacks() {
    // Three bytes on their own with four copied, then a long run of the last one, and the end with two more.
    val packed = byteArrayOf(0, 0x10, 0xfb.toByte(), 0, 0, 13, 7, 2, 1, 2, 3, 0x80.toByte(), 0, 0, 0xfe.toByte(), 8, 9)
    assertArrayEquals(byteArrayOf(1, 2, 3, 1, 2, 3, 1, 1, 1, 1, 1, 8, 9), GodfatherPictures.unpack(packed, 1))
    assertNull(GodfatherPictures.unpack(packed, 0))
  }

  @Test
  fun signs() {
    // A file with the two entries it needs, of which only the signs can be read.
    val part = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN)
    part.position(0xb8)
    part.put("hud001".toByteArray())
    part.putInt(0xb8 + 0x74, 4).putInt(0xb8 + 0x78, 4).put(0xb8 + 0xad, 0xc).putInt(0xb8 + 0xb8, 0x110)
    part.putShort(0x190, 0xf800.toShort())
    val packed = ByteBuffer.allocate(0x98000 + 0x400)
    packed.position(0x98000)
    packed.put(byteArrayOf(0x10, 0xfb.toByte(), 0, 2, 0))
    for (i in 0 until 0x200 step 0x70) {
      val size = minOf(0x70, 0x200 - i)
      packed.put((0xe0 or (size / 4 - 1)).toByte()).put(part.array(), i, size)
    }
    packed.put(0xfc.toByte())
    val head = ByteBuffer.allocate(16 + 12).order(ByteOrder.LITTLE_ENDIAN)
    head.putInt(8, 1).putInt(16, 0x1000).putInt(20, packed.capacity()).putInt(24, 0x2c792f84)
    val found = ArrayList<RwImage>()
    GodfatherPictures.pictures({ at, size ->
      if (at < 0x1000) head.array().copyOfRange(at.toInt(), at.toInt() + size) else packed.array().copyOf(size)
    }) { found += it }
    assertEquals(listOf("signs"), found.map { it.name })
    assertEquals(0xffff0000.toInt(), found[0].pixels[0])
  }
}
