package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.SpiderMan2002Gauges.Companion as Page
import com.rfandango.haku_x.companion.SpiderMan2002Reader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpiderMan2002Test {
  private val guest = FakeGuest()
  private val reader = SpiderMan2002Reader()
  private val hero = part(At.HERO_KIND)
  private val compass = part(At.COMPASS_KIND)
  private val altimeter = part(At.ALTIMETER_KIND)
  private val game = guest.room(0x200)
  private val player = character(150, 200)

  private fun part(kind: Int, across: Float = 0f, down: Float = 0f) = guest.room(0x200).also {
    guest.int(it, kind, At.SHOWN)
    guest.float(it + At.ACROSS, across, down)
  }

  private fun character(now: Int, most: Int) = with(guest) {
    val life = room(0x20)
    int(life + At.LIFE_NOW, now)
    int(life + At.LIFE_MOST, most)
    room(0x100).also { int(it + At.LIFE, life) }
  }

  /** A part with a picture of 4 by 4 pixels that has this name. */
  private fun picture(name: String, across: Float = 0f) = with(guest) {
    val picture = room(0x60)
    val direct3d = room(0x10)
    text(picture + At.NAME, name)
    int(picture + At.DIRECT3D, direct3d)
    int(direct3d + 4, room(64), 0, 0x02210629)
    part(At.PICTURE_KIND, across).also { int(it + At.PICTURE, picture) }
  }

  private fun list(at: Int, items: List<Int>) = with(guest) {
    val from = room(items.size * 4 + 4)
    int(from, *items.toIntArray())
    int(at, from, from + items.size * 4)
  }

  private fun play(foes: List<Int> = emptyList(), goals: List<Int> = emptyList()) = with(guest) {
    val display = part(At.INTERFACE_KIND)
    val script = part(At.SCRIPT_KIND)
    int(At.GAME, game)
    int(game + At.INTERFACE, display, script)
    int(display + At.HERO, hero)
    int(display + At.COMPASS, compass, altimeter)
    list(display + At.PARTS, listOf(hero, compass, altimeter) + foes)
    list(script + At.PARTS, goals)
    val (body, abilities, characters) = List(3) { room(0x100) }
    int(At.CHARACTERS, characters)
    int(characters + At.PLAYER, player)
    int(player + At.BODY, body)
    int(player + At.ABILITIES, abilities)
    float(body + At.POSITION, 10f, 200f, 20f)
    val web = room(0x320)
    int(web + At.ID, At.WEB_ID, At.WEB_ID_2)
    float(web + At.WEB_NOW, 60f, 0f, 100f)
    list(abilities + At.ABILITY_LIST, listOf(room(0x40), web))
    val ground = room(0x800)
    int(abilities + At.PLACE, ground)
    float(ground + At.FLOOR, 90f, 255f)
    float(altimeter + At.TARGET_HEIGHT, 90f)
    float(hero + At.FLASH, .5f)
    // The camera looks along the z axis, and the goal is to its right.
    val (cameras, lens, camera, matrix) = List(4) { room(0x100) }
    int(At.CAMERAS, cameras)
    int(cameras + 0x18, lens)
    int(lens + 0x38, camera)
    int(camera + 0x60, matrix)
    float(matrix, 1f, 0f, 0f)
    float(matrix + 0x20, 0f, 0f, 1f)
    float(compass + At.TARGET, 60f, 0f, 20f)
    int(hero + At.FACE, picture("ib_spidey"))

  }

  @Test
  fun gauges() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(Page.HAS_HERO or Page.HAS_COMPASS or Page.HAS_ALTIMETER, f[Page.PARTS])
    assertEquals(listOf(750, 500, 600, 900, 8, 23, 0, 0, -1, -1, 0), (Page.HEALTH..Page.KEYS).map { f[it] })
    assertEquals(setOf("hero"), reader.textures!!.keys)
    // Pause, or a film.
    guest.byte(game + At.IS_ELSEWHERE, 1)
    assertNull(guest.read(reader))
  }

  @Test
  fun foesAndGoals() {
    val foe = part(At.FOE_KIND)
    val glider = part(At.SHIELD_KIND)
    guest.int(foe + At.FOE_LIFE, character(25, 100), 1)
    guest.int(glider + At.FOE_LIFE, character(80, 80))
    guest.float(glider + At.SHIELD_MOST, 50f, 10f)
    guest.int(foe + At.FOE_FACE, picture("ib_skull"))
    val texts = part(At.TEXTS_KIND, .781f, .25f)
    val number = part(At.TEXT_KIND)
    guest.int(number + At.STRING, guest.room(8).also { guest.text(it, "12") })
    list(texts + At.PARTS, listOf(number))
    play(
      listOf(foe, glider),
      listOf(texts, picture("ib_bomb"), picture("e_chase_bar"), picture("e_chase_bar_spider", .434f + .448f / 4), picture("a_green_on"), picture("d_red_off")),
    )
    val f = guest.read(reader)!!
    assertEquals(listOf(12, 250, 0x11 or 8), listOf(f[Page.COUNT], f[Page.CHASE], f[Page.KEYS]))
    assertEquals(Page.HAS_COUNT, f[Page.PARTS] and Page.HAS_COUNT)
    assertEquals(listOf(1 or Page.FOE_LEFT, 250, 0, 1 or Page.FOE_SHIELD, 1000, 200, 0), (0..6).map { f[Page.FOES_FIRST + it] })
    val made = reader.textures
    assertEquals(setOf("hero", "foe 0", "count", "chase", "chaser"), made!!.keys)
    // The pictures stay the same ones as long as nothing new is needed.
    guest.read(reader)
    assertEquals(true, made === reader.textures)
  }

  @Test
  fun clock() = with(guest) {
    play()
    val clock = part(At.CLOCK_KIND)
    val digits = List(10) { picture("bombnumber$it") }
    int(clock + At.DIGITS, *digits.toIntArray())
    int(clock + At.TIME, 1, 2, 3, 4)
    float(digits[0] + At.COLOUR, 1f, 0f, 0f)
    int(bytes.getInt(game + At.SCRIPT) + At.CLOCK, clock)
    val f = read(reader)!!
    assertEquals(((1 * 6 + 2) * 10 + 3) * 10 + 4, f[Page.TIME])
    assertEquals(0xff0000, f[Page.TIME_COLOUR])
    assertEquals(11, reader.textures!!.size)
  }
}
