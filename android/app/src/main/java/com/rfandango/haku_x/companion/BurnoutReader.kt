// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// What to read is ARMSX2's (pcsx2/GamePanels/Burnout3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). The addresses are those of the
// European disc for the Xbox.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Burnout 3: Takedown. The cars of the race are a table, with the player's first. */
internal class BurnoutReader : GameReader {
  override fun read(m: GuestMemory, f: GamePanelFrame): Boolean {
    val count = m.i32(CARS - 4)
    val player = m.pointer(CARS)
    if (player != PLAYER || count !in 1..6 || count > m.i32(CARS - 8)) return false
    val x = m.f32(player + PLACE)
    val z = m.f32(player + PLACE + 8)
    val dx = m.f32(player + AHEAD)
    val dz = m.f32(player + AHEAD + 8)
    val speed = m.f32(player + SPEED)
    val length = hypot(dx, dz)
    // The speed is checked against the copy the game's own gauge uses.
    if (!(abs(x) < 100000 && abs(z) < 100000 && length > .25f && length < 1.01f && speed >= 0 && speed < 250 &&
        abs(speed - m.f32(GAUGE_SPEED)) < 3)
    ) return false
    f[Field.Speed] = (speed * 100).roundToInt()
    // The other cars in decimetres, turned so that the player drives up the screen.
    for (i in 1 until count) {
      val car = m.pointer(CARS + i * 4)
      if (car != RIVALS + (i - 1) * RIVAL_SIZE) continue
      val rx = m.f32(car + PLACE) - x
      val rz = m.f32(car + PLACE + 8) - z
      if (rx * rx + rz * rz < 3000f * 3000) {
        f.values[Field.Points.ordinal + f[Field.Nearby]++] = GamePanelFrame.point((rz * dx - rx * dz) * 10 / length, -(rx * dx + rz * dz) * 10 / length)
      }
    }
    return true
  }

  internal companion object {
    const val CARS = 0x73a4b8 // of the pointers to the cars, with how many there are before it
    const val PLAYER = 0x73a4e0
    const val RIVALS = 0x73f4a0
    const val RIVAL_SIZE = 0x2470
    const val GAUGE_SPEED = 0x66825c

    // Of a car.
    const val AHEAD = 0x30
    const val PLACE = 0x40
    const val SPEED = 0x64 // in metres per second
  }
}

/** Burnout 3's pictures: the plate of its speedometer, and the tread that its boost burns along. */
internal object BurnoutPictures {
  private val WANTED = mapOf("hud_element01" to "speedo", "boostbits" to "tread")

  /** Of a picture in the game's dictionary: the format of Direct3D, the size, the name, and where its pixels start. */
  private const val FORMAT = 0xc
  private const val WIDTH = 0x38
  private const val NAME = 0x48
  private const val PIXELS = 0x80

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val file = disc.file("Data/Global.txd") ?: return emptyMap()
    return pictures { at, size -> if (at + size <= file.size) disc.read(file.start + at, size) else null }.mapValues { it.value.bitmap() }
  }

  /** The dictionary is a list with a number and a place for each picture; [read] gives a part of it. */
  fun pictures(read: (at: Int, size: Int) -> ByteArray?): Map<String, RwImage> {
    fun part(at: Int, size: Int) = read(at, size)?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
    val count = part(0, 16)?.getInt(8)?.coerceIn(0, 1024) ?: return emptyMap()
    val list = part(16, count * 16) ?: return emptyMap()
    val found = HashMap<String, RwImage>()
    for (i in 0 until count) {
      if (found.size == WANTED.size) break
      val at = list.getInt(i * 16 + 8)
      val header = part(at, PIXELS) ?: continue
      val name = StringBuilder().apply {
        for (c in 0 until 32) header.get(NAME + c).toInt().let { if (it == 0) return@apply else append(it.toChar()) }
      }.toString()
      val wanted = WANTED[name.lowercase(java.util.Locale.ROOT)] ?: continue
      val width = header.getInt(WIDTH)
      val height = header.getInt(WIDTH + 4)
      if (header.getInt(FORMAT) ushr 8 and 0xff != 0xf || width !in 4..512 || height !in 4..512) continue
      val pixels = part(at + PIXELS, width * height) ?: continue
      found[wanted] = RwImage(name, width, height, RenderWare.dxt(pixels, 0, width, height, 0xf))
    }
    return found
  }
}
