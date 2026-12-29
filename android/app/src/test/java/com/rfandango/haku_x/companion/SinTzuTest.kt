package com.rfandango.haku_x.companion

import com.rfandango.haku_x.companion.SinTzuReader.Companion as At
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SinTzuTest {
  private val guest = FakeGuest()
  private val reader = SinTzuReader()
  private val pieces = HashMap<Int, Int>()

  /** The tree with these numbers in it, as balanced as it gets. */
  private fun tree(numbers: List<Int>) = with(guest) {
    val tree = room(0x20)
    val head = room(0x20)
    fun node(part: List<Int>): Int {
      if (part.isEmpty()) return head
      val middle = part.size / 2
      val piece = room(0x100).also { pieces[part[middle]] = it }
      int(piece + At.OWN_NUMBER, part[middle])
      byte(piece + At.VISIBLE, 1)
      float(piece + At.LEFT, 48f)
      return room(0x20).also {
        int(it + At.LESS, node(part.take(middle)))
        int(it + At.MORE, node(part.drop(middle + 1)))
        int(it + At.KEY, part[middle], piece)
      }
    }
    int(At.TREE, tree)
    int(tree + At.HEAD, head)
    int(head + At.ROOT, node(numbers.sorted()))
  }

  /** Gives a piece the picture in this place of the table. */
  private fun picture(number: Int, place: Int) = with(guest) {
    val (skin, layers, head, node) = List(4) { room(0x40) }
    val layer = room(0x40)
    int(pieces.getValue(number) + At.SKIN, skin)
    int(skin + At.LAYERS, layers)
    int(layers + 0xc, head)
    int(head, node)
    int(node + 8, layer)
    int(layer + At.PLACE, At.TABLE + place * 4)
  }

  private fun play() = with(guest) {
    val goals = At.GOALS.flatMap { listOf(it.all, it.icon, it.done, it.needed) }
    tree(goals + At.CLOCK + At.PLAYERS.flatMap { listOf(it.frame, it.sign, it.gadget) })
    for (hidden in listOf(At.GOALS[1].all, At.PLAYERS[1].frame)) byte(pieces.getValue(hidden) + At.VISIBLE, 0)
    int(pieces.getValue(At.GOALS[0].done) + At.VALUE, 2)
    int(pieces.getValue(At.GOALS[0].needed) + At.VALUE, 6)
    int(pieces.getValue(At.CLOCK) + At.VALUE, 129621)
    picture(At.GOALS[0].icon, At.PICTURES.getValue("goal1"))
    picture(At.PLAYERS[0].sign, At.PICTURES.getValue("sign1"))
    picture(At.PLAYERS[0].gadget, At.PICTURES.getValue("gadget4"))
    val level = room(0x40)
    val display = room(0x10)
    val status = room(0x500)
    val health = room(0x40)
    val power = room(0x70)
    int(At.LEVEL, level)
    int(level + At.DISPLAYS[0], display)
    int(display + At.STATUS, status)
    int(status, At.STATUS_KIND)
    int(status + At.HEALTH_BAR, health)
    int(status + At.POWER_BAR, power)
    int(status + At.NUMBER_SHOWN, 3)
    int(health + At.DRAWN_HEALTH, 750)
    int(power + At.POWER, 40)
  }

  @Test
  fun gaugesAndGoals() {
    assertNull(guest.read(reader))
    play()
    val f = guest.read(reader)!!
    assertEquals(listOf(1, 2, 6, -1, -1, -1, 129), (0..SinTzuGauges.SECONDS).map { f[it] })
    assertEquals(listOf(1, 1, 750, 40, 3, 4), (0 until SinTzuGauges.PLAYER_VALUES).map { f[SinTzuGauges.PLAYERS + it] })
    assertEquals(0, f[SinTzuGauges.PLAYERS + SinTzuGauges.PLAYER_VALUES])
    // The pause menu puts the display aside.
    guest.float(pieces.getValue(At.PLAYERS[0].frame) + At.LEFT, 1048f)
    assertNull(guest.read(reader))
  }

  @Test
  fun pictures() {
    play()
    guest.read(reader)
    assertNull(reader.textures)
    with(guest) {
      for (place in At.PICTURES.values + At.LETTERS) {
        val (material, layer, texture, at) = List(4) { room(0x60) }
        val direct3d = room(0x10)
        int(At.TABLE + place * 4, material)
        int(material + 0x5c, layer)
        int(layer, texture)
        int(texture, at)
        int(at + At.DIRECT3D, direct3d)
        // 4 by 4 pixels, of which the second one is lit; the sheets of letters are 256 by 256.
        val letters = place in At.LETTERS
        int(direct3d + 4, if (letters) 0xa00000 else room(64).also { int(it + 4, -1) })
        int(direct3d + 12, if (letters) 0x08810629 else 0x02210629)
      }
      read(reader)
    }
    val made = reader.textures
    assertNotNull(made)
    assertEquals(SinTzuGauges.NEEDED.toSet(), made!!.keys)
    // The lit pixel is in the bottom row of the picture the right way up.
    val image = made.getValue("sign0").image("sign0")
    assertEquals(listOf(4, 13), listOf(image.width, image.pixels.indexOf(-1)))
    assertEquals(12 * 38 to 34, made.getValue("digits").image("digits").let { it.width to it.height })
  }
}
