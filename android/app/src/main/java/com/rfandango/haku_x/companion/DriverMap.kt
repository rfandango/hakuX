// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/Driver3.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's archive, models and textures.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Driv3r's pictures: its title, letters and icons, and the maps of its cities, which the game draws from flat triangles. */
internal object DriverMap {
  /** The middle of a city's picture, in metres to the east and the south, and the size of one of its eight by eight squares in pixels. */
  class City(val file: Int, val x: Float, val z: Float, val width: Int, val height: Int)

  val CITIES = listOf(
    City(0xb39b418a.toInt(), -250f, -150f, 264, 248), // Miami
    City(0x6a0892f9, 34f, -47f, 312, 168), // Nice
    City(0x4d2cb8fa, 575f, 209f, 248, 224), // Istanbul
  )
  private const val SQUARES = 8
  private const val METRES = 500f // to a unit of the map
  private const val PIXEL = 3f // metres
  private const val LAND = 512
  private const val LAND_PIXEL = 20f

  /** Other files by the numbers of their names: what the game draws over its picture, one with its title, and its letters. */
  private const val OVERLAYS = 0xb34cfa02.toInt()
  private const val LOADING = 0xa8f2fbda.toInt()
  private const val FONT = 0x34ff3c68

  private val ICONS = (6..14).associateWith { "weapon$it" } + mapOf(18 to "health", 19 to "damage", 20 to "felony")

  /** The pictures that are the same everywhere. */
  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val index = index(disc) ?: return emptyMap()
    val found = ArrayList<RwImage>()
    file(disc, index, OVERLAYS)?.let(::models)?.let { all -> for ((number, name) in ICONS) all.picture(number, name)?.let { found += it } }
    file(disc, index, LOADING)?.let(::models)?.picture(0, "title")?.let { found += it }
    file(disc, index, FONT)?.let(::letters)?.let { found += it }
    return found.associate { it.name to it.bitmap() }
  }

  /** Those of a city, by its number from 1. */
  fun load(disc: XboxDisc, scene: Int): Map<String, Bitmap> {
    val city = CITIES.getOrNull(scene - 1) ?: return emptyMap()
    val file = index(disc)?.let { file(disc, it, city.file) } ?: return emptyMap()
    val found = HashMap<String, Bitmap>()
    city(city, file) { found[it.name] = it.bitmap() }
    return found
  }

  // ---- The archive ----

  /** Of each file the number of its name, its place and its size. */
  private const val ROW = 12

  private fun index(disc: XboxDisc): ByteBuffer? {
    val file = disc.file("driver3.img") ?: return null
    return words(index(disc.read(file.start, file.size.toInt()) ?: return null))
  }

  /** Takes off what the game has added to each byte of its list of files. */
  fun index(file: ByteArray): ByteArray {
    val size = words(file).getInt(4) * ROW
    require(size in 0..file.size - 16) { "not a list of files" }
    var key = 27
    return ByteArray(size) { i ->
      (file[16 + i] - key).toByte().also { key += if (i % 32 < 7) 21 else 11 }
    }
  }

  private fun file(disc: XboxDisc, index: ByteBuffer, name: Int): ByteArray? {
    val at = (0 until index.capacity() step ROW).firstOrNull { index.getInt(it) == name } ?: return null
    // The lowest byte is for the volume, and the rest a sector of it.
    val place = index.getInt(at + 4)
    val volume = disc.file("driver3.L%02d".format(java.util.Locale.ROOT, place and 0xff)) ?: return null
    return disc.read(volume.start + (place ushr 8) * 2048L, index.getInt(at + 8))
  }

  private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  // ---- A file ----

  private const val CHUNK = 0x4b4e4843 // "CHNK"
  private const val MODEL_PART = 0x4258444d // "MDXB"
  private const val LIST_OF_LETTERS = 0x4b4e4246 // "FBNK"

  /** Where the part of a file with this name begins, or -1: parts can have parts. */
  private fun part(b: ByteBuffer, name: Int, start: Int = 0): Int {
    if (start + 16 > b.capacity() || b.getInt(start) != CHUNK) return -1
    for (i in 0 until b.getInt(start + 8).coerceIn(0, 64)) {
      val at = start + 16 + i * 16
      val place = start + b.getInt(at + 4)
      if (b.getInt(at) == name) return place
      part(b, name, place).let { if (it >= 0) return it }
    }
    return -1
  }

  private fun models(file: ByteArray): Package? {
    val b = words(file)
    val start = part(b, MODEL_PART)
    return if (start < 0) null else Package(b, start)
  }

  /** Models, and the pictures on them. */
  private class Package(val b: ByteBuffer, val start: Int) {
    private val materials = start + b.getInt(start + 0x2c)
    private val textures = b.getInt(materials + 0x38)
    private val list = materials + b.getInt(materials + 0x3c)
    private val pixels = materials + b.getInt(materials + 0x40)

    /** The place of each picture's palette, by the picture's place in the list. Both are named where they are used together. */
    private val palettes = HashMap<Int, Int>()

    init {
      for (i in 0 until b.getInt(materials + 0x18)) {
        val use = materials + b.getInt(materials + 0x1c) + i * 28
        val picture = b.getInt(use + 8)
        val palette = b.getInt(use + 16)
        if (picture != 0 && palette != 0)
          palettes[b.getInt(materials + picture)] = materials + b.getInt(materials + 0x44) + b.getInt(materials + b.getInt(materials + palette) + 4)
      }
    }

    private fun form(number: Int) = if (number in 0 until textures) b.getInt(list + number * 32 + 24) else 0
    fun width(number: Int) = 1 shl (form(number) shr 20 and 15)
    fun height(number: Int) = 1 shl (form(number) shr 24 and 15)

    /** One of the pictures, by its number, or null when it is not of a form that is known here. */
    fun picture(number: Int, name: String): RwImage? {
      val at = pixels + b.getInt(list + number * 32 + 16)
      val w = width(number)
      val h = height(number)
      val out = when (val kind = form(number) shr 8 and 0xff) {
        0xc, 0xe, 0xf -> RenderWare.dxt(b, at, w, h, kind)
        0xb -> palettes[b.getInt(materials + b.getInt(materials + 0x34) + number * 4)]?.let { palette ->
          IntArray(w * h) { b.getInt(palette + (b.get(at + RenderWare.swizzled(it % w, it / w, w, h)).toInt() and 0xff) * 4) }
        }
        else -> null
      }
      return out?.let { RwImage(name, w, h, it) }
    }

    /** Takes the triangles out of a model, which are in strips. Its places are numbers of 16 bits, and so are those on a picture. */
    fun model(number: Int, take: (picture: Int, corners: FloatArray) -> Unit) {
      if (number >= b.getInt(start + 8)) return
      val part = start + b.getInt(start + 0xc) + number * PART
      val acrossX = b.getFloat(part + 8) * METRES
      val acrossZ = b.getFloat(part + 12) * METRES
      val group = start + b.getInt(part + 0xa4)
      val order = start + b.getInt(start + 0x38)
      val buffer = start + b.getInt(start + 0x40)
      val places = start + b.getInt(buffer + 8)
      val size = b.getInt(buffer + 12)
      val corners = FloatArray(12)
      for (i in 0 until b.getShort(group + 0x44)) {
        val mesh = start + b.getInt(group) + i * MESH
        val first = order + b.getInt(mesh + 4)
        for (n in 0 until b.getInt(mesh) - 2) {
          val (one, two, three) = List(3) { b.getShort(first + (n + it) * 2).toInt() and 0xffff }
          if (one == two || two == three || one == three) continue
          for ((c, index) in intArrayOf(one, two, three).withIndex()) {
            val at = places + index * size
            corners[c * 4] = -b.getShort(at) * acrossX
            corners[c * 4 + 1] = b.getShort(at + 2) * acrossZ
            corners[c * 4 + 2] = b.getShort(at + 9) / 512f
            corners[c * 4 + 3] = b.getShort(at + 11) / 512f
          }
          take(b.getInt(mesh + 20) and 0xffff, corners)
        }
      }
    }

    private companion object {
      const val PART = 0x14c
      const val MESH = 24
    }
  }

  // ---- A city ----

  private const val ROADS = 0
  private const val GROUND = 1
  private const val NAMES = 2

  /** Triangles in metres from the middle of the picture, six numbers for each, and their colours. */
  private class Flats {
    val places = ArrayList<FloatArray>()
    val colours = ArrayList<Int>()
  }

  /**
   * Gives the pictures of a city out of its file: its streets as "map", the land around it, the names of its districts, the marks on the
   * map, and as "signs" where the names and the places to save at go: see [DriverGauges.SIGN].
   */
  fun city(city: City, file: ByteArray, give: (RwImage) -> Unit) {
    val all = models(file) ?: return
    val flats = Flats()
    val signs = ArrayList<FloatArray>()
    val colours = HashMap<Int, RwImage?>()
    var names = -1
    for (model in intArrayOf(GROUND, ROADS, NAMES)) {
      var before: Pair<Int, FloatArray>? = null
      all.model(model) { picture, c ->
        if (all.width(picture) == 16) {
          // The colours of the map are a picture with four by four pixels of each, and a triangle points at one.
          val from = colours.getOrPut(picture) { all.picture(picture, "") } ?: return@model
          fun pixel(n: Int) = ((c[n] + c[n + 4] + c[n + 8]) / 3).let { ((it - floor(it)) * 16).toInt() and 15 }
          flats.colours += from.pixels[pixel(3) * 16 + pixel(2)] or (255 shl 24)
          flats.places += FloatArray(6) { if (it % 2 == 0) c[it / 2 * 4] - city.x else c[it / 2 * 4 + 1] - city.z }
          return@model
        }
        // Two triangles are one sign. Between them they have all of its corners, and so has each one alone.
        if (before?.first != picture) {
          before = picture to c.copyOf()
          return@model
        }
        before = null
        fun low(n: Int) = minOf(c[n], c[n + 4], c[n + 8])
        fun high(n: Int) = maxOf(c[n], c[n + 4], c[n + 8])
        val w = all.width(picture)
        val h = all.height(picture)
        if (w == NAMES_WIDTH) names = picture
        signs += floatArrayOf(
          if (w == NAMES_WIDTH) 0f else 1f, ((low(0) + high(0)) / 2 - city.x) * 10, (city.z - (low(1) + high(1)) / 2) * 10,
          (high(0) - low(0)) * 10, (high(1) - low(1)) * 10, low(2) * w, low(3) * h, high(2) * w, high(3) * h,
        )
      }
    }
    if (flats.places.isEmpty()) return
    all.picture(names, "names")?.let { image ->
      for (sign in signs) if (sign[0] == 0f) fitRows(sign, image)
      give(image)
      // The marks have their pictures around that one.
      for ((number, name) in listOf(names - 1 to "safehouse", names + 2 to "police", names + 4 to "goal", names + 7 to "chaser"))
        all.picture(number, name)?.let(give)
    }
    val numbers = FloatArray((signs.size * DriverGauges.SIGN + 3) / 4 * 4)
    signs.forEachIndexed { i, sign -> sign.copyInto(numbers, i * DriverGauges.SIGN) }
    if (signs.isNotEmpty()) give(RoadNumbers(numbers).image("signs"))

    val land = IntArray(LAND * LAND)
    draw(flats, -LAND / 2 * LAND_PIXEL, -LAND / 2 * LAND_PIXEL, LAND, LAND, LAND_PIXEL, land, 0, LAND)
    give(RwImage("land", LAND, LAND, land))
    val across = city.width * SQUARES
    val map = IntArray(across * city.height * SQUARES)
    for (square in 0 until SQUARES * SQUARES) {
      val x = square % SQUARES
      val y = square / SQUARES
      draw(
        flats, (x - SQUARES / 2) * city.width * PIXEL, (y - SQUARES / 2) * city.height * PIXEL, city.width, city.height, PIXEL, map,
        y * city.height * across + x * city.width, across,
      )
    }
    give(RwImage("map", across, map.size / across, map))
  }

  private const val NAMES_WIDTH = 256

  /** Corrects the first and the last row of a name in the picture. The game's own are some rows off, and have a part of the next one. */
  private fun fitRows(sign: FloatArray, image: RwImage) {
    val left = sign[5].toInt().coerceIn(0, image.width)
    val right = sign[7].toInt().coerceIn(0, image.width)
    fun hasLetters(row: Int) = row in 0 until image.height && (left until right).any { image.pixels[row * image.width + it] ushr 24 > 40 }
    val middle = (sign[6] + sign[8]).toInt() / 2
    var top = middle
    var bottom = middle
    while (hasLetters(top - 1)) top--
    while (hasLetters(bottom)) bottom++
    sign[4] = sign[4] * (bottom - top) / max(sign[8] - sign[6], 1f)
    sign[6] = top.toFloat()
    sign[8] = bottom.toFloat()
  }

  /** Draws a part of the map from its upper left corner on. It is drawn twice as large first, so that edges come out smooth. */
  private fun draw(
    flats: Flats, left: Float, top: Float, width: Int, height: Int, metres: Float, into: IntArray, start: Int, across: Int,
  ) {
    val wide = 2 * width
    val high = 2 * height
    val large = IntArray(wide * high) { 255 shl 24 }
    val x = FloatArray(3)
    val y = FloatArray(3)
    for ((i, flat) in flats.places.withIndex()) {
      for (c in 0..2) {
        x[c] = (flat[c * 2] - left) * 2 / metres
        y[c] = (flat[c * 2 + 1] - top) * 2 / metres
      }
      if (x.max() > 0 && x.min() < wide && y.max() > 0 && y.min() < high) fill(large, wide, high, x, y, flats.colours[i])
    }
    for (row in 0 until height) for (column in 0 until width) {
      // The mean of four, two channels at a time.
      val from = row * 2 * wide + column * 2
      var even = 0
      var odd = 0
      for (at in intArrayOf(from, from + 1, from + wide, from + wide + 1)) {
        even += large[at] and 0xff00ff
        odd += large[at] shr 8 and 0xff
      }
      into[start + row * across + column] = 255 shl 24 or (even shr 2 and 0xff00ff) or (odd shr 2 shl 8)
    }
  }

  /** Fills the pixels of a wide by high picture whose middles are inside a triangle. */
  private fun fill(to: IntArray, wide: Int, high: Int, x: FloatArray, y: FloatArray, colour: Int) {
    val first = ceil((y.min() - .5f).coerceIn(0f, high.toFloat())).toInt()
    val last = floor((y.max() - .5f).coerceIn(-1f, high - 1f)).toInt()
    for (row in first..last) {
      var left = wide.toFloat()
      var right = -1f
      for (i in 0..2) {
        val j = (i + 1) % 3
        val from = y[i] - (row + .5f)
        val until = y[j] - (row + .5f)
        if (from < 0 == until < 0) continue
        val at = x[i] + (x[j] - x[i]) * from / (from - until)
        left = min(left, at)
        right = max(right, at)
      }
      val start = ceil((left - .5f).coerceIn(0f, wide.toFloat())).toInt()
      val end = floor((right - .5f).coerceIn(-1f, wide - 1f)).toInt()
      if (start <= end) to.fill(colour, row * wide + start, row * wide + end + 1)
    }
  }

  // ---- The letters ----

  /** The characters that the panel writes with, as cells of one size in a row. */
  fun letters(file: ByteArray): RwImage? {
    val sheet = DriverGauges.LETTERS
    val font = models(file)?.picture(0, "") ?: return null
    val b = words(file)
    val list = part(b, LIST_OF_LETTERS)
    if (list < 0) return null
    val across = sheet.characters.length * sheet.width
    val cells = IntArray(across * sheet.height) { 0xffffff }
    for (i in 0 until b.getShort(list + 4)) {
      val at = list + 12 + i * 8
      val cell = sheet.characters.indexOf(b.getShort(at).toInt().toChar())
      val width = b.get(at + 2).toInt() and 0xff
      val height = b.get(at + 3).toInt() and 0xff
      val place = b.getInt(at + 4)
      val left = place and 0xff
      val top = place shr 8 and 0x3fff
      val down = (place ushr 22) - 0x106
      if (cell < 0 || width > sheet.width - 2 || left + width > font.width || top + height > font.height || down < 0 || down + height > sheet.height) continue
      for (y in 0 until height) for (x in 0 until width) {
        // The letters are white with a dark edge, which would make them fat in one colour.
        val pixel = font.pixels[(top + y) * font.width + left + x]
        cells[(down + y) * across + cell * sheet.width + 1 + x] = (pixel ushr 24) * (pixel and 0xff) / 255 shl 24 or 0xffffff
      }
    }
    return RwImage(sheet.name, across, sheet.height, cells)
  }

  /** For tests: the pictures of a file by their numbers. */
  fun picture(file: ByteArray, number: Int): RwImage? = models(file)?.picture(number, "$number")
}
