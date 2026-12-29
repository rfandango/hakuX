// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// Which pictures there are and how they are made larger is ARMSX2's (pcsx2/GamePanels/OutRun2006.cpp and Enlarge.h,
// github.com/ARMSX2/ARMSX2, 2b4df4a). Their numbers and their form are the Xbox version's.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.floor

/**
 * One of the game's groups of pictures (Sprite/spr_..._xst.sz): textures that are kept upside down, and the part of one of them
 * that each picture is.
 */
internal class SpriteGroup(private val b: ByteBuffer) {
  private class Texture(val width: Int, val height: Int, val pixels: IntArray)

  private val textures = arrayOfNulls<Texture>(b.getInt(0x10).also { require(it in 1..64) { "not a group of pictures" } })
  private val described: Int
  private val sprites = b.getInt(0x24) + 8
  val count = b.getInt(0x20)

  init {
    // A number for each texture stands before the first of them.
    var at = b.getInt(0xc) + 8
    while (b.getInt(at) != TEXTURE) at += 4
    described = at
  }

  private fun texture(number: Int): Texture = textures[number] ?: run {
    val at = described + number * 20
    val format = b.getInt(at + 12)
    val kind = format shr 8 and 0xff
    require(kind == 0xc || kind == 0xe || kind == 0xf) { "a texture of kind $kind" }
    val w = 1 shl (format shr 20 and 15)
    val h = 1 shl (format shr 24 and 15)
    Texture(w, h, RenderWare.dxt(b, b.getInt(0) + 8 + b.getInt(at + 4), w, h, kind)).also { textures[number] = it }
  }

  /** A picture by its number, upright. Null when there is none, or nothing in it. */
  fun picture(number: Int): RwImage? {
    if (number !in 0 until count) return null
    val at = sprites + number * 28
    val t = texture(b.getInt(at))
    val left = b.getShort(at + 20).toInt()
    val top = b.getShort(at + 22).toInt()
    val w = b.getShort(at + 24) - left
    val h = b.getShort(at + 26) - top
    if (w <= 0 || h <= 0 || left < 0 || top < 0 || left + w > t.width || top + h > t.height) return null
    return RwImage("", w, h, IntArray(w * h) { t.pixels[(t.height - 1 - top - it / w) * t.width + left + it % w] })
  }

  companion object {
    private const val TEXTURE = 0x40001
    private const val MOST = 16 shl 20

    fun of(packed: ByteArray): SpriteGroup {
      val inflater = Inflater()
      try {
        inflater.setInput(packed)
        var out = ByteArray(packed.size * 6)
        var size = 0
        while (!inflater.finished()) {
          val n = inflater.inflate(out, size, out.size - size)
          size += n
          if (size == out.size) out = out.copyOf(out.size * 2)
          else if (n == 0) break
          require(size < MOST) { "too large" }
        }
        return SpriteGroup(ByteBuffer.wrap(out, 0, size).order(ByteOrder.LITTLE_ENDIAN))
      } finally {
        inflater.end()
      }
    }
  }
}

/** Makes a game's small pictures larger, with smooth curves and with sharp edges. */
internal object Enlarge {
  private fun weights(t: Float, into: FloatArray) {
    into[0] = (1 - t) * (1 - t) * (1 - t) / 6
    into[1] = (3 * t * t * t - 6 * t * t + 4) / 6
    into[2] = (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6
    into[3] = t * t * t / 6
  }

  /** One way of the two: lines of [size] pixels, of which [lines] are there, [step] and [across] apart in [from]. */
  private fun stretch(from: FloatArray, size: Int, lines: Int, step: Int, across: Int, k: Int, toStep: Int, toAcross: Int): FloatArray {
    val to = FloatArray(size * k * lines * 4)
    val w = FloatArray(4)
    for (i in 0 until size * k) {
      val x = (i + .5f) / k - .5f
      val first = floor(x).toInt()
      weights(x - first, w)
      for (j in 0..3) {
        val at = first - 1 + j
        if (at !in 0 until size) continue
        for (l in 0 until lines) for (c in 0..3) to[(i * toStep + l * toAcross) * 4 + c] += w[j] * from[(at * step + l * across) * 4 + c]
      }
    }
    return to
  }

  /** The picture [k] times as wide and as high. */
  fun by(k: Int, image: RwImage): RwImage {
    val w = image.width
    val h = image.height
    // Red, green and blue as far as they cover, and how much that is.
    val from = FloatArray(w * h * 4)
    for ((i, p) in image.pixels.withIndex()) {
      val covers = (p ushr 24) / 255f
      for (c in 0..2) from[i * 4 + c] = (p shr (16 - 8 * c) and 0xff) * covers / 255
      from[i * 4 + 3] = covers
    }
    val wide = stretch(from, w, h, 1, w, k, 1, w * k)
    val all = stretch(wide, h, w * k, w * k, 1, k, w * k, 1)
    fun part(x: Float) = (x.coerceIn(0f, 1f) * 255 + .5f).toInt()
    return RwImage(image.name, w * k, h * k, IntArray(w * k * h * k) {
      val covers = all[it * 4 + 3]
      if (covers <= .01f) 0
      else part((covers - .42f) * k * 1.4f + .5f) shl 24 or (part(all[it * 4] / covers) shl 16) or (part(all[it * 4 + 1] / covers) shl 8) or
        part(all[it * 4 + 2] / covers)
    })
  }
}

/** OutRun 2006's lettering, words, names of stages, passengers and dials. */
internal object OutRunPictures {
  private const val ETC = "ETC_CVT_E"
  private const val GAME = "GAME_CVT_E"
  private const val PASSENGERS = "FRUITY_CVT_E"

  /** Several pictures beside and below each other, each at the upper left of its cell of [width] by [height], [larger] times as large. */
  private class Cells(val columns: Int, val width: Int, val height: Int, val larger: Int, val pictures: List<Pair<String, Int>>)

  private fun etc(vararg numbers: Int) = numbers.map { ETC to it }

  private val SHEETS = mapOf(
    // From 0 to 9. The large ones are the time, and the others the speed, in the slipstream the blue ones.
    "large" to Cells(5, 58, 60, 3, etc(0x16d, 0x16c, 0xeb, 0x179, 0x178, 0x177, 0x176, 0x175, 0x174, 0x173)),
    "speed" to Cells(5, 34, 34, 4, etc(0x15e, 0x15d, 0x15c, 0x15b, 0x15a, 0x159, 0x158, 0x157, 0x156, 0x155)),
    "slipstream" to Cells(5, 34, 34, 4, etc(0x152, 0x151, 0xed, 0x16a, 0x169, 0x168, 0x167, 0x166, 0x165, 0x164)),
    // 0 to 9, ' and ".
    "small" to Cells(6, 24, 24, 3, etc(0x66, 0x65, 0x64, 0x63, 0x62, 0x61, 0x60, 0x5f, 0x5e, 0x5d, 0x48, 0x47)),
    // In the order of OutRunGauges.Word.
    "words" to Cells(
      3, 150, 64, 2,
      etc(0x245, 0x28b, 0x28a, 0x289) + (GAME to 0x69) + etc(0x299, 0x15f, 0xc1, 0xc0, 0xbf, 8, 0x154, 0x153, 7, 0xe8, 0x285, 0x288, 0x110),
    ),
    // In the order of the numbers that the stages have for them.
    "names" to Cells(
      3, 126, 38, 2,
      etc(
        0xad, 0xc6, 0xc5, 0xc4, 0xac, 0xc9, 0xc8, 0xc7, 0xab, 0xcc, 0xcb, 0xca, 0xaa, 0xcf, 0xce, 0xcd, 0xa9, 0xd2, 0xd1, 0xd0,
        0x298, 0x297, 0x296, 0x243, 0x2a4, 0x2a3, 0x2a2, 0x2a1, 0x2a0, 0x29f,
      ),
    ),
    "passengers" to Cells(3, 126, 126, 2, listOf(PASSENGERS to 0x70, ETC to 0x17d, PASSENGERS to 0x71)),
  )

  /** The cars by the number of the group their dial is in. */
  private val DIALS = mapOf(
    0x23 to "246gts", 0x24 to "288gts", 0x25 to "360", 0x26 to "365gts", 0x27 to "f40", 0x28 to "f50", 0x29 to "fx", 0x2a to "testa",
    0x30 to "512bb", 0x31 to "250gto",
  )

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val made = HashMap<String, Bitmap>()
    // One group at a time: their textures are large.
    val sheets = SHEETS.mapValues { (_, s) ->
      IntArray(s.columns * s.width * s.larger * ((s.pictures.size + s.columns - 1) / s.columns) * s.height * s.larger)
    }
    for (name in listOf(ETC, GAME, PASSENGERS)) {
      val group = group(disc, name) ?: continue
      for ((sheet, s) in SHEETS) for ((i, picture) in s.pictures.withIndex()) {
        if (picture.first != name) continue
        group.picture(picture.second)?.let { put(it, s, i, sheets.getValue(sheet)) }
      }
    }
    for ((name, pixels) in sheets) {
      val across = SHEETS.getValue(name).let { it.columns * it.width * it.larger }
      if (pixels.any { it != 0 }) made[name] = Bitmap.createBitmap(pixels, across, pixels.size / across, Bitmap.Config.ARGB_8888)
    }
    for ((number, car) in DIALS) {
      val dial = group(disc, "meter_${car}_")?.picture(0) ?: continue
      made["dial$number"] = Enlarge.by(2, dial).bitmap()
    }
    return made
  }

  private fun group(disc: XboxDisc, name: String): SpriteGroup? {
    val file = disc.file("Sprite/spr_SPRANI_${name}xst.sz") ?: return null
    return SpriteGroup.of(disc.read(file.start, file.size.toInt()) ?: return null)
  }

  private fun put(image: RwImage, s: Cells, cell: Int, into: IntArray) {
    val k = s.larger
    val large = Enlarge.by(k, image)
    val across = s.columns * s.width * k
    val left = cell % s.columns * s.width * k
    val top = cell / s.columns * s.height * k
    val w = large.width.coerceAtMost(s.width * k)
    for (y in 0 until large.height.coerceAtMost(s.height * k)) {
      large.pixels.copyInto(into, (top + y) * across + left, y * large.width, y * large.width + w)
    }
  }
}
