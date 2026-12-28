// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/UltimateSpiderMan.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the packs of the Xbox version,
// which are not compressed.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The pictures of Ultimate Spider-Man: the city from above, and the portraits of everybody who has a gauge. */
internal object UltimateSpiderManCity {
  /** The middle of the city's picture, in metres. */
  const val MIDDLE_X = -350f
  const val MIDDLE_Z = 200f

  // The city's blocks are 200 metres wide, and every other row starts half of one further east. Their packs have two letters for
  // a name, for the row and the column, and a picture of the block for the game's small map, whose name is the pack's number.
  private const val SIDE = 64
  private const val FIRST_ROW = 'B'
  private const val FIRST_COLUMN = 'C'
  private const val LAST_COLUMN = 'O'
  private const val ROWS = 19
  const val WIDTH = 864
  const val HEIGHT = ROWS * SIDE

  /** As it is far from the city. */
  private const val SEA = 0xff17314c.toInt()

  /** A pack that has each portrait: many do. */
  private val PORTRAITS = mapOf(
    "peter" to 0x92cbc372, "spiderman" to 0x003a261a, "venom" to 0x0fd47256, "beetle" to 0x69836d94, "carnage" to 0x10c83fba,
    "wolverine" to 0x0d02266c, "rhino" to 0xb2705383, "sable" to 0x0fd47256, "goblin" to 0xfc534056, "shocker" to 0x46e5cc41,
    "electro_nosuit" to 0xd81816cd, "electro" to 0x7821a050,
  ).mapValues { it.value.toInt() }

  // The file with all packs: where the first starts, how far its list goes, and in the list each one's number, place and name.
  private const val HEAD = 0x10000
  private const val FIRST = 0x38
  private const val ROW = 0x50
  private const val NAME = 0x30

  // A pack: how far its list goes, and in the list each thing's number, its kind with its size, and its place after the list.
  private const val PACK_HEAD = 0x30
  private const val PICTURE = 1
  private const val MOST_LIST = 0x10000

  // A picture: a DDS file.
  private const val DDS = 0x20534444
  private const val DDS_HEAD = 128
  private val FORMS = mapOf(0x31545844 to 0xc, 0x33545844 to 0xe, 0x35545844 to 0xf)

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val file = disc.file("data/packs/amalga_xb.pak") ?: return emptyMap()
    return pictures { at, size -> if (at + size <= file.size) disc.read(file.start + at, size) else null }
      .associate { it.name to it.bitmap() }
  }

  /** The city as "map" and the portraits, out of the file with all packs. */
  fun pictures(read: (at: Long, size: Int) -> ByteArray?): List<RwImage> {
    val head = words(read(0, HEAD) ?: return emptyList())
    val start = head.getInt(0x18)
    val rows = (FIRST until minOf(FIRST + head.getInt(0x20), HEAD) - ROW step ROW).sortedBy { head.getInt(it + 8) }
    val city = IntArray(WIDTH * HEIGHT).apply { fill(SEA) }
    val found = ArrayList<RwImage>()
    for (row in rows) {
      val number = head.getInt(row)
      val line = head.get(row + NAME).toInt() - FIRST_ROW.code
      val letter = head.get(row + NAME + 1).toInt()
      val isBlock = head.get(row + NAME + 2).toInt() == 0 && line in 0 until ROWS && letter in FIRST_COLUMN.code..LAST_COLUMN.code
      val faces = PORTRAITS.filterValues { it == number }.keys
      if (!isBlock && faces.isEmpty()) continue
      val pack = Pack(read, start + (head.getInt(row + 8).toLong() and 0xffffffff))
      for (name in faces) pack.picture(name, numberOf("i_hg_${name}_icon"))?.let { found += it }
      val block = (if (isBlock) pack.picture("", number) else null) ?: continue
      val left = (letter - FIRST_COLUMN.code) * SIDE + if (line % 2 == 1) 0 else SIDE / 2
      for (y in 0 until SIDE) for (x in 0 until minOf(SIDE, WIDTH - left)) {
        city[(line * SIDE + y) * WIDTH + left + x] = block.pixels[y * block.height / SIDE * block.width + x * block.width / SIDE]
      }
    }
    return found + RwImage("map", WIDTH, HEIGHT, city)
  }

  /** The game knows its things by this number for their name. */
  fun numberOf(name: String) = name.fold(0) { number, letter -> number * 33 + letter.code }

  private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  private class Pack(private val read: (Long, Int) -> ByteArray?, private val at: Long) {
    private val top = read(at, PACK_HEAD)?.let { words(it).getInt(0x1c) } ?: 0
    private val list = if (top in PACK_HEAD..MOST_LIST) read(at, top)?.let(::words) else null

    /** The picture with this number, or null. */
    fun picture(name: String, number: Int): RwImage? {
      val list = list ?: return null
      for (entry in PACK_HEAD..top - 12 step 4) {
        val size = list.getInt(entry + 4) ushr 8
        // Other things have the same number.
        if (list.getInt(entry) != number || list.get(entry + 4).toInt() != PICTURE || size !in DDS_HEAD..0x40000) continue
        val file = words(read(at + top + list.getInt(entry + 8), size) ?: continue)
        val kind = FORMS[file.getInt(84)]
        if (file.getInt(0) != DDS || kind == null) continue
        val height = file.getInt(12)
        val width = file.getInt(16)
        if (width !in 4..256 || height !in 4..256 || size < DDS_HEAD + width * height / if (kind == 0xc) 2 else 1) continue
        return RwImage(name, width, height, RenderWare.dxt(file, DDS_HEAD, width, height, kind))
      }
      return null
    }
  }
}
