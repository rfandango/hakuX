// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/Godfather.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's files and textures.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max

/** The pictures of The Godfather: the map of its pause menu, its signs, and its letters. */
internal object GodfatherPictures {
  // The file with all others: how many there are, and of each its place, its size and its name's number.
  private const val ARCHIVE = "godfath0.viv"
  private const val HEAD = 16
  private const val ROW = 12
  private const val MOST_FILES = 200_000
  private const val MAPS = 0x62b800c6
  private const val COMMON = 0x2c792f84

  /** The parts of the two files, each packed on its own and at the start of a sector. */
  private val MAP_PARTS = intArrayOf(0x800, 0x7800, 0x10000, 0x1b800, 0x22800, 0x2b800, 0x32800)
  private const val SIGNS = 0x98000
  private const val FRAMES = 0x77800
  private const val TITLES = 0xa1800
  private const val TABLES = 0x2d0000

  // The textures of a part, from the name of each.
  private const val FIRST = 0xb8
  private const val ENTRY = 0xd8
  private const val WIDTH = 0x74
  private const val HEIGHT = 0x78
  private const val FORM = 0xad
  private const val DATA = 0xb8
  private const val BASE = 0x80

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val file = disc.file(ARCHIVE) ?: return emptyMap()
    val found = HashMap<String, Bitmap>()
    pictures({ at, size -> if (at >= 0 && at + size <= file.size) disc.read(file.start + at, size) else null }) { found[it.name] = it.bitmap() }
    return found
  }

  /** Gives the pictures out of the file with all others: "signs", "frames", "letters", "headline", "city" and "map". */
  fun pictures(read: (at: Long, size: Int) -> ByteArray?, give: (RwImage) -> Unit) {
    val head = read(0, HEAD)?.let(::words) ?: return
    val count = head.getInt(8)
    if (count !in 1..MOST_FILES) return
    val rows = read(HEAD.toLong(), count * ROW)?.let(::words) ?: return
    fun file(name: Int): ByteArray? {
      val row = (0 until count).firstOrNull { rows.getInt(it * ROW + 8) == name } ?: return null
      return read(rows.getInt(row * ROW).toLong() and 0xffffffffL, rows.getInt(row * ROW + 4))
    }
    file(COMMON)?.let { common(it, give) }
    file(MAPS)?.let { map(it, give) }
  }

  private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  private fun common(file: ByteArray, give: (RwImage) -> Unit) {
    val signs = textures(unpack(file, SIGNS) ?: return)
    signs.firstOrNull()?.let { give(RwImage("signs", it.width, it.height, it.pixels)) }
    unpack(file, FRAMES)?.let(::textures)?.firstOrNull()?.let { give(RwImage("frames", it.width, it.height, it.pixels)) }
    val tables = unpack(file, TABLES)?.let(::words) ?: return
    signs.getOrNull(1)?.let { letters(CONDENSED, tables, it)?.let(give) }
    unpack(file, TITLES)?.let(::textures)?.firstOrNull()?.let { letters(HEADLINE, tables, it)?.let(give) }
  }

  /** All of a part's compressed textures. */
  private fun textures(part: ByteArray): List<RwImage> {
    val b = words(part)
    val found = ArrayList<RwImage>()
    var at = FIRST
    while (at + ENTRY <= part.size) {
      val name = String(part, at, 32, Charsets.ISO_8859_1).substringBefore('\u0000')
      val width = b.getInt(at + WIDTH)
      val height = b.getInt(at + HEIGHT)
      val form = part[at + FORM].toInt()
      val data = b.getInt(at + DATA) + BASE
      if (name.isEmpty() || width !in 4..1024 || height !in 4..1024 || form != 0xc && form != 0xe && form != 0xf) break
      if (data < 0 || data + width * height / (if (form == 0xc) 2 else 1) > part.size) break
      found += RwImage(name, width, height, RenderWare.dxt(b, data, width, height, form))
      at += ENTRY
    }
    return found
  }

  /** Unpacks a part of a file, which is made of bytes and of copies of what came before them. Null when it is something else. */
  fun unpack(from: ByteArray, start: Int): ByteArray? {
    var at = start
    fun next() = if (at < from.size) from[at++].toInt() and 0xff else 0
    if (start + 5 > from.size || next() != 0x10 || next() != 0xfb) return null
    val to = ByteArray(next() shl 16 or (next() shl 8) or next())
    var put = 0
    while (at < from.size) {
      val first = next()
      var plain = first and 3
      var copied = 0
      var back = 0
      when {
        first < 0x80 -> {
          back = (first and 0x60 shl 3 or next()) + 1
          copied = (first shr 2 and 7) + 3
        }
        first < 0xc0 -> {
          val second = next()
          plain = second shr 6
          back = (second and 0x3f shl 8 or next()) + 1
          copied = (first and 0x3f) + 4
        }
        first < 0xe0 -> {
          back = (first and 0x10 shl 12 or (next() shl 8) or next()) + 1
          copied = (first and 0xc shl 6 or next()) + 5
        }
        first < 0xfc -> plain = (first and 0x1f shl 2) + 4
      }
      if (plain > from.size - at || put + plain + copied > to.size || back > put + plain) return null
      from.copyInto(to, put, at, at + plain)
      at += plain
      put += plain
      repeat(copied) {
        to[put] = to[put - back]
        put++
      }
      if (first >= 0xfc) break
    }
    return to.takeIf { put == to.size }
  }

  // ---- The map ----

  // It is made of pictures side by side, on a ground of one colour.
  private const val MAP_WIDTH = 2048
  private const val MAP_HEIGHT = 1536

  /** The number of the picture that has the whole city. */
  private const val WHOLE = 43

  /** Where each goes: its number, and its place in 128 pixels of the map. */
  private val PIECES = arrayOf(
    intArrayOf(40, 4, 0), intArrayOf(39, 6, 0), intArrayOf(38, 8, 0), intArrayOf(37, 4, 1), intArrayOf(36, 10, 1), intArrayOf(35, 2, 2),
    intArrayOf(34, 4, 2), intArrayOf(33, 8, 2), intArrayOf(32, 10, 2), intArrayOf(31, 1, 3), intArrayOf(30, 10, 3), intArrayOf(29, 0, 4),
    intArrayOf(28, 2, 4), intArrayOf(27, 8, 4), intArrayOf(26, 2, 5), intArrayOf(25, 0, 6), intArrayOf(24, 2, 6), intArrayOf(23, 7, 6),
    intArrayOf(22, 9, 6), intArrayOf(21, 2, 7), intArrayOf(4, 6, 7), intArrayOf(20, 10, 7), intArrayOf(19, 11, 7),
    intArrayOf(18, 13, 7), intArrayOf(17, 15, 7), intArrayOf(16, 5, 8), intArrayOf(15, 10, 8), intArrayOf(14, 12, 8), intArrayOf(13, 11, 9),
    intArrayOf(12, 13, 9), intArrayOf(11, 15, 9), intArrayOf(10, 5, 10), intArrayOf(9, 13, 10), intArrayOf(8, 5, 9), intArrayOf(7, 3, 7),
    intArrayOf(6, 15, 8),
  )

  /**
   * Three gaps have a part of a picture, drawn out: two bridges and a street. [area] is from the left, the top, to the
   * right and the bottom, and [place] says where in the picture a pixel of it is, first for the columns and then for the rows.
   */
  private class Stretch(val number: Int, val area: IntArray, val place: FloatArray)

  private val STRETCHES = listOf(
    Stretch(12, intArrayOf(1536, 1152, 1664, 1280), floatArrayOf(.1547f, 0f, -236.579f, 0f, .9844f, -1133.41f)),
    Stretch(19, intArrayOf(1536, 895, 1664, 1023), floatArrayOf(.05f, 0f, 43.8f, 0f, .9844f, -880.035f)),
    Stretch(4, intArrayOf(1280, 1184, 1408, 1218), floatArrayOf(.2344f, 0f, 180.985f, 0f, 1f, -896.6f)),
  )

  /**
   * The tunnel to New Jersey, from the left, the top, to the right and the bottom: this disc does not have its picture, which had the
   * upper half of a word too. The rest of that name is left out: the page has it above the map.
   */
  private val TUNNEL = intArrayOf(512, 896, 768, 984)
  private val NAME = intArrayOf(512, 984, 912, 1046)

  private fun map(file: ByteArray, give: (RwImage) -> Unit) {
    val pictures = arrayOfNulls<RwImage>(WHOLE + 1)
    for (start in MAP_PARTS) {
      // The number of a picture and then "_maps". Small ones are signs.
      for (image in textures(unpack(file, start) ?: return)) {
        val number = image.name.substringBefore('_').toIntOrNull() ?: continue
        if (image.width >= 128 && number in pictures.indices) pictures[number] = image
      }
    }
    // The whole city in one, for a look from far away. Its lower quarter is empty.
    pictures[WHOLE]?.let { give(RwImage("city", it.width, it.height * 3 / 4, it.pixels.copyOf(it.width * (it.height * 3 / 4)))) }

    val map = IntArray(MAP_WIDTH * MAP_HEIGHT) { GodfatherGauges.LAND }
    for (stretch in STRETCHES) {
      val from = pictures[stretch.number] ?: continue
      val (left, top, right, bottom) = stretch.area
      val at = stretch.place
      for (y in top until bottom) for (x in left until right) {
        val u = (x * at[0] + y * at[1] + at[2]).toInt()
        val v = (x * at[3] + y * at[4] + at[5]).toInt()
        if (u in 0 until from.width && v in 0 until from.height) map[y * MAP_WIDTH + x] = from.pixels[v * from.width + u]
      }
    }
    for ((number, x, y) in PIECES) {
      val from = pictures[number] ?: continue
      for (row in 0 until from.height)
        from.pixels.copyInto(map, (y * 128 + row) * MAP_WIDTH + x * 128, row * from.width, (row + 1) * from.width)
    }
    tunnel(map)
    give(RwImage("map", MAP_WIDTH, MAP_HEIGHT, map))
  }

  /** Fills that gap with the ends of the roads on both of its sides, drawn out until they meet. */
  private fun tunnel(map: IntArray) {
    val (left, top, right, bottom) = TUNNEL
    for (y in top until bottom) {
      val row = y * MAP_WIDTH
      for (x in left until right) map[row + x] = map[row + if (x < (left + right) / 2) left - 1 else right]
    }
    for (y in NAME[1] until NAME[3]) map.fill(GodfatherGauges.LAND, y * MAP_WIDTH + NAME[0], y * MAP_WIDTH + NAME[2])
  }

  // ---- The letters ----

  /** One of the game's fonts: the place of its table, what is taken of it, and the size of a cell in the font's pixels. */
  private class Font(val sheet: Sheet, val table: Int, val width: Int, val height: Int)

  private val CONDENSED = Font(GodfatherGauges.LETTERS, 0x10b0, 14, 24)
  private val HEADLINE = Font(GodfatherGauges.HEADLINE, 0x2ba0, 20, 20)
  private const val LARGER = 4
  private const val MAGIC = 0x464f4e54 // "TNOF"
  private const val LETTERS = 0x434
  private const val LETTER = 24

  /** Draws the font's letters larger, each in a cell of its own, white with smooth edges. */
  private fun letters(font: Font, tables: ByteBuffer, texture: RwImage): RwImage? {
    if (tables.capacity() < font.table + LETTERS || tables.getInt(font.table) != MAGIC) return null
    val first = font.table + LETTERS
    val count = tables.getShort(font.table + 10).toInt()
    if (count !in 1..1000 || tables.capacity() < first + count * LETTER) return null
    val places = (first until first + count * LETTER step LETTER).associateBy { tables.getShort(it).toInt() }
    val characters = font.sheet.characters
    val columns = font.sheet.columns
    val wide = font.width * LARGER
    val high = font.height * LARGER
    val across = columns * wide
    val sheet = IntArray(across * ((characters.length + columns - 1) / columns * high)) { 0xffffff }
    for ((i, character) in characters.withIndex()) {
      val at = places[character.code] ?: continue
      fun number(n: Int) = tables.getShort(at + n * 2).toInt()
      val w = number(1)
      val h = number(2)
      val right = max(number(4), 0)
      val down = number(5)
      val left = number(6) / 16
      val top = number(7) / 16
      if (left < 0 || top < 0 || left + w > texture.width || top + h > texture.height) continue
      if (right + w > font.width || down < 0 || down + h > font.height) continue
      fun ink(x: Int, y: Int) = if (x < 0 || y < 0 || x >= w || y >= h) 0f else (texture.pixels[(top + y) * texture.width + left + x] ushr 24).toFloat()
      val cell = i / columns * high * across + i % columns * wide
      for (y in -LARGER until (h + 1) * LARGER) for (x in -LARGER until (w + 1) * LARGER) {
        val toX = right * LARGER + x
        val toY = down * LARGER + y
        if (toX !in 0 until wide || toY !in 0 until high) continue
        // Between the middles of four pixels, with the edge where the letter covers a half.
        val fx = (x + .5f) / LARGER - .5f
        val fy = (y + .5f) / LARGER - .5f
        val px = floor(fx).toInt()
        val py = floor(fy).toInt()
        val covered = (ink(px, py) * (1 - fx + px) + ink(px + 1, py) * (fx - px)) * (1 - fy + py) +
          (ink(px, py + 1) * (1 - fx + px) + ink(px + 1, py + 1) * (fx - px)) * (fy - py)
        sheet[cell + toY * across + toX] = ((covered - 128) * 2.5f + 128).coerceIn(0f, 255f).toInt() shl 24 or 0xffffff
      }
    }
    return RwImage(font.sheet.name, across, sheet.size / across, sheet)
  }
}
