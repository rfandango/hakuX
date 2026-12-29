// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// After ARMSX2 (pcsx2/GamePanels/Scarface.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a), for the Xbox's files and textures.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The maps of Scarface. All have the same coordinates, in metres: x goes east and z goes north. A [Field.Scene] is 0 without a map,
 * one of the first three, or that of a floor in a building.
 */
internal object ScarfaceMap {
  const val MIAMI = 1
  const val ISLANDS = 2
  const val TUTORIAL = 3

  /** The part of the world that a picture shows: its middle, the metres of a pixel, and the size of one of its eight by eight squares. */
  class View(val scene: Int, val x: Float, val z: Float, val pixel: Float, val width: Int, val height: Int)
  const val SQUARES = 8

  private const val STREET_PIXEL = 2f
  private const val FLOOR_PIXEL = .2f

  private val VIEWS = listOf(
    View(MIAMI, -600f, -625f, STREET_PIXEL, 288, 204),
    View(ISLANDS, -2925f, -8290f, STREET_PIXEL, 248, 262),
    View(TUTORIAL, -9369f, -8073f, STREET_PIXEL, 24, 28),
    building(13, -1821f, 18f, 60, 50), // the Babylon
    building(15, -2255f, -1705f, 68, 56), // the player's mansion
    building(16, 1227f, -808f, 32, 42), // the penthouse
    building(17, 1154f, -74f, 30, 34), // the bank
    building(18, 1281f, -825f, 150, 76), // the hotel
    building(19, -2755f, -8233f, 82, 50), // the cargo ship
    building(20, -3803f, -8099f, 90, 116), // the tanker
    building(21, -69f, 548f, 100, 114), // Freedomtown
    building(22, -12000f, -4f, 64, 58), // Sosa's mansion
  )

  private fun building(region: Int, x: Float, z: Float, width: Int, height: Int) =
    View(region * ScarfaceGauges.FLOORS, x, z, FLOOR_PIXEL, width, height)

  /** The one of a scene. The floors of a building share theirs. */
  fun view(scene: Int): View? {
    val first = if (ScarfaceGauges.isFloor(scene)) scene - scene % ScarfaceGauges.FLOORS else scene
    return VIEWS.firstOrNull { it.scene == first }
  }

  // The game's files for them. The floors of a building are in the game's order.
  private val STREETS = mapOf(
    MIAMI to listOf(
      "tonymansionisland_all", "downtown_all", "industrial_all", "littlehavana_all", "northbeach_all", "southbeach_all",
    ),
    ISLANDS to listOf("devilscay_all", "tranquil_all", "lobster_all", "fountainrock_all"),
    TUTORIAL to listOf("tutorial_all"),
  )
  private val FLOORS = mapOf(
    13 to listOf("babylonclub_hudmap_lv1"),
    15 to listOf("tonymansion_hudmap_lv1", "tonymansion_hudmap_lv2", "tonymansion_hudmap_tunel"),
    16 to listOf("penthouse_hudmap_lv1", "penthouse_hudmap_lv2", "penthouse_hudmap_lv3"),
    17 to listOf("bank_hudmap_lv1", "bank_hudmap_lv2"),
    18 to listOf("hotel_hudmap_lv1", "hotel_hudmap_lv3", "hotel_hudmap_lv4"),
    19 to (1..5).map { "cargoship_hudmap_lv$it" },
    20 to (1..6).map { "tanker_hudmap_lv$it" },
    21 to listOf("freedomtown_hudmap_lv1"),
    22 to listOf("sosa_mansion_hudmap_lv1", "sosa_mansion_hudmap_lv2"),
  )

  fun files(scene: Int): List<String> =
    (if (ScarfaceGauges.isFloor(scene)) FLOORS[scene / ScarfaceGauges.FLOORS] else STREETS[scene]).orEmpty()
}

/** The pictures of Scarface: its maps, weapons, signs, title and letters, and the film's poster. */
internal object ScarfacePictures {
  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val archive = Archive.of(disc) ?: return emptyMap()
    val found = FILES.flatMap { name -> archive.file(name)?.let(::pictures).orEmpty() } + listOfNotNull(archive.file(FONT)?.let(::letters))
    return found.associate { it.name to it.bitmap() }
  }

  /** The map of a scene. */
  fun load(disc: XboxDisc, scene: Int): Map<String, Bitmap> {
    val archive = Archive.of(disc) ?: return emptyMap()
    val map = map(scene, ScarfaceMap.files(scene).map { archive.file(it) ?: return emptyMap() }) ?: return emptyMap()
    return mapOf(map.name to map.bitmap())
  }

  private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

  // ---- The archive ----

  /** The file with all others, and by the lower case name of each its place and its size. */
  private class Archive(val disc: XboxDisc, val start: Long, val places: Map<String, Pair<Int, Int>>) {
    fun file(name: String): ByteArray? = places["frontend\\$name.p3d"]?.let { (at, size) -> disc.read(start + at, size) }

    companion object {
      private const val HEAD = 0x3c

      fun of(disc: XboxDisc): Archive? {
        val file = disc.file("cement.rcf") ?: return null
        val head = words(disc.read(file.start, HEAD) ?: return null)
        val rows = disc.read(file.start + head.getInt(0x24), head.getInt(0x28)) ?: return null
        val names = disc.read(file.start + head.getInt(0x2c), head.getInt(0x30)) ?: return null
        return Archive(disc, file.start, places(rows, names, head.getInt(0x38)))
      }
    }
  }

  /** The files have a number, a place and a size each, by the numbers. The names have the order of the places. */
  fun places(rows: ByteArray, names: ByteArray, count: Int): Map<String, Pair<Int, Int>> {
    val b = words(rows)
    val n = words(names)
    val found = HashMap<String, Pair<Int, Int>>()
    var at = 8
    for ((place, size) in List(count) { b.getInt(it * 12 + 4) to b.getInt(it * 12 + 8) }.sortedBy { it.first }) {
      val length = n.getInt(at + 12)
      found[String(names, at + 16, length, Charsets.ISO_8859_1).substringBefore('\u0000').lowercase()] = place to size
      at += 16 + length + 3
    }
    return found
  }

  // ---- A file ----

  // A file is made of chunks: a number, the size of the chunk's own part, and its size with the chunks inside it.
  private const val TEXTURE = 0x19001
  private const val PIXELS = 0x19002
  private const val LETTERS = 0x22001
  private const val PLACES = 0x10005
  private const val COLOURS = 0x10008
  private const val STRIP = 0x1000a

  /** Gives each chunk's own part, those inside of another one after it. */
  private fun chunks(file: ByteArray, take: (kind: Int, own: ByteBuffer) -> Unit) {
    val b = words(file)
    var at = 0
    while (at + 12 <= file.size) {
      val own = b.getInt(at + 4)
      val size = b.getInt(at + 8)
      if (own !in 12..size || size > file.size - at) return
      take(b.getInt(at), ByteBuffer.wrap(file, at + 12, own - 12).slice().order(ByteOrder.LITTLE_ENDIAN))
      at += own // and so into the chunks that follow inside
    }
  }

  /** The files with the pictures of the game's display, of its title and of the end of the game, which has the film's poster. */
  private val FILES = listOf("ingame", "scarfacetitle", "gameover")
  private const val FONT = "font"

  /** The names of pictures there, and here. Weapons that share a picture have it for the lowest of their numbers. */
  private val NAMED = mapOf(
    "leadpipe.tga" to "weapon1",
    "machete.tga" to "weapon2",
    "chainsaw.tga" to "weapon5",
    "colt45.tga" to "weapon6",
    "ppk.tga" to "weapon7",
    "deserteagle.tga" to "weapon8",
    "shotgun.tga" to "weapon9",
    "spas12.tga" to "weapon10",
    "ak47.tga" to "weapon11",
    "m16.tga" to "weapon13",
    "sniper.tga" to "weapon15",
    "uzi.tga" to "weapon17",
    "mac10.tga" to "weapon18",
    "law1.tga" to "weapon20",
    "4law2.tga" to "weapon21",
    "m79.tga" to "weapon22",
    "m240.tga" to "weapon24",
    "ScarfaceTWIY.tga" to "title",
    "death_tony.tga" to "poster",
    "metagame_money_32.tga" to "cash",
    "metagame_clean cash_32.tga" to "bank",
    "metagame_grams_32.tga" to "drugs",
    "icon_cops.tga" to "cops",
    "icon_gang.tga" to "gangs",
    "icon_vehicle.tga" to "vehicle1",
    "icon_vehicle_boat.tga" to "vehicle2",
    "health_helicopter.tga" to "vehicle3",
    "icon_vehicle_plane.tga" to "vehicle4",
    "MIcon29.png" to "icon26",
  ) + (2..28).filter { it != 26 }.associate { "MIcon%02d.png".format(java.util.Locale.ROOT, it) to "icon$it" }

  /** The pictures of a file that the page has a use for. */
  fun pictures(file: ByteArray): List<RwImage> {
    val found = ArrayList<RwImage>()
    var name = ""
    chunks(file) { kind, own ->
      if (kind == TEXTURE && own.capacity() > 0) {
        name = String(ByteArray(minOf(own.get(0).toInt() and 0xff, own.capacity() - 1)) { own.get(1 + it) }, Charsets.ISO_8859_1).substringBefore('\u0000')
      }
      if (kind == PIXELS) NAMED[name]?.let { wanted -> picture(wanted, own)?.let { found += it } }
    }
    return found
  }

  /** A picture is a file of DirectX, in four by four pixels with their alpha, and upside down. */
  private fun picture(name: String, own: ByteBuffer): RwImage? {
    if (own.capacity() < DATA) return null
    val height = own.getInt(4 + 12)
    val width = own.getInt(4 + 16)
    if (own.getInt(4 + 84) != DXT3 || width !in 4..512 || height !in 4..512 || own.capacity() < DATA + width * height) return null
    val pixels = RenderWare.dxt(own, DATA, width, height, 0xe)
    val turned = IntArray(pixels.size)
    for (row in 0 until height) pixels.copyInto(turned, (height - 1 - row) * width, row * width, (row + 1) * width)
    return RwImage(name, width, height, turned)
  }

  private const val DATA = 4 + 128
  private const val DXT3 = 0x33545844

  // ---- The maps ----

  private class Triangle(val corners: FloatArray, val top: Float, val colour: Int, val faint: Boolean)

  /** Draws the map of a scene, out of all its [files]. On a floor of a building the others are fainter. */
  fun map(scene: Int, files: List<ByteArray>): RwImage? {
    val view = ScarfaceMap.view(scene) ?: return null
    val triangles = ArrayList<Triangle>()
    files.forEachIndexed { i, file -> triangles(file, view, ScarfaceGauges.isFloor(scene) && i != scene % ScarfaceGauges.FLOORS, triangles) }
    if (triangles.isEmpty()) return null
    // The game lets the higher ones cover the lower ones, and the floor the player is on covers the others.
    triangles.sortWith(compareBy({ !it.faint }, { it.top }))
    val map = FlatMap(ScarfaceGauges.SEA)
    for (it in triangles) map.add(it.corners, if (it.faint) half(it.colour, ScarfaceGauges.SEA) else it.colour)
    return map.picture("map", view.width, view.height, view.pixel, ScarfaceMap.SQUARES)
  }

  /** Takes the triangles out of the strips of a file. Each corner has a place in the world and a colour. */
  private fun triangles(file: ByteArray, view: ScarfaceMap.View, faint: Boolean, into: MutableList<Triangle>) {
    var places: ByteBuffer? = null
    var colours: ByteBuffer? = null
    chunks(file) { kind, own ->
      when (kind) {
        PLACES -> places = own
        COLOURS -> colours = own
        STRIP -> {
          val p = places ?: return@chunks
          val c = colours ?: return@chunks
          val corners = minOf((p.capacity() - 4) / 12, (c.capacity() - 4) / 4)
          for (i in 0 until (own.capacity() - 4) / 4 - 2) {
            val three = IntArray(3) { own.getInt(4 + (i + it) * 4) }
            if (three[0] == three[1] || three[1] == three[2] || three[0] == three[2] || three.any { it !in 0 until corners }) continue
            fun place(corner: Int, axis: Int) = p.getFloat(4 + three[corner] * 12 + axis * 4)
            into += Triangle(
              FloatArray(6) { if (it % 2 == 0) place(it / 2, 0) - view.x else view.z - place(it / 2, 2) },
              max(place(0, 1), max(place(1, 1), place(2, 1))), c.getInt(4 + three[2] * 4) or (255 shl 24), faint,
            )
          }
        }
      }
    }
  }

  private fun half(a: Int, b: Int) = 255 shl 24 or ((a and 0xfefefe shr 1) + (b and 0xfefefe shr 1))

  // ---- The letters ----

  /** How large a letter is in the file, and the room around it in its cell. */
  private const val CELL = 24
  private const val HEIGHT = 28
  private const val MARGIN = 2
  private const val LETTER = 40

  /** The characters that the page writes with, as cells of one size in a row. */
  fun letters(file: ByteArray): RwImage? {
    val characters = ScarfaceGauges.LETTERS.characters
    val across = characters.length * CELL
    val cells = IntArray(across * HEIGHT)
    var font: RwImage? = null // the first of its pictures has all of these
    var found = 0
    chunks(file) { kind, own ->
      if (kind == PIXELS && font == null) font = picture("", own)
      val from = font
      if (kind != LETTERS || from == null) return@chunks
      // Each has the picture it is in, its left and lower and its right and upper edge there, and its code last.
      for (at in 4..own.capacity() - LETTER step LETTER) {
        val cell = characters.indexOf(own.getInt(at + 36).toChar())
        if (cell < 0 || own.getInt(at) != 0) continue
        fun edge(offset: Int, size: Int) = own.getFloat(at + offset).let { if (it in 0f..1f) (it * size).roundToInt() else 0 }
        val left = edge(4, from.width)
        val right = edge(12, from.width)
        val top = from.height - edge(16, from.height)
        if (right - left !in 1..CELL - 2 * MARGIN || from.height - edge(8, from.height) - top != HEIGHT) continue
        for (row in 0 until HEIGHT)
          from.pixels.copyInto(cells, row * across + cell * CELL + MARGIN, (top + row) * from.width + left, (top + row) * from.width + right)
        found++
      }
    }
    return if (found == characters.length) RwImage(ScarfaceGauges.LETTERS.name, across, HEIGHT, cells) else null
  }
}
