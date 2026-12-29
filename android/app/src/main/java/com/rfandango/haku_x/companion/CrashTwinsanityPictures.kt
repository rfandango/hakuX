// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// Which pictures there are is ARMSX2's (pcsx2/GamePanels/CrashTwinsanity.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a). Their files and
// their form are the Xbox version's.

package com.rfandango.haku_x.companion

import android.graphics.Bitmap
import com.rfandango.haku_x.data.XboxDisc
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Crash Twinsanity's pictures, out of its files: the icons, the digits, and the titles of the places in a language. */
internal object CrashTwinsanityPictures {
  /** In the order of the game's own numbers for them. */
  val LANGUAGES = listOf("English", "French", "German", "Spanish", "Italian")
  val TITLES = (1..4).map { "Hub0$it" } + (1..13).map { "Level" + "$it".padStart(2, '0') }

  /** Their names on the page and in the file. The heads of those who are played come first. */
  private val ICONS = mapOf(
    "head0" to "1up-crash", "head1" to "1up-cortex", "head2" to "1up-coco", "head3" to "1up-nina", "head4" to "1up-evilcrash",
    "head5" to "1up-mechabandicoot", "nogem" to "gem_greyed", "gem0" to "gem-blue", "gem1" to "gem-clear", "gem2" to "gem-green",
    "gem3" to "gem-purple", "gem4" to "gem-red", "gem5" to "gem-yellow", "wumpa" to "wumpa_icon", "crystal" to "Crystal_Single",
  )
  private const val LARGER = 3

  fun load(disc: XboxDisc): Map<String, Bitmap> {
    val found = HashMap<String, Bitmap>()
    file(disc, "Startup/Icons.psm")?.let(::pictures)?.associateBy { it.name }?.let { icons ->
      for ((name, icon) in ICONS) icons[icon]?.let { found[name] = Smooth.larger(name, it, LARGER).bitmap() }
    }
    file(disc, "Startup/Fonts/Crash_Euro.psf")?.let(::pictures)?.let(::digits)?.let { found[it.name] = it.bitmap() }
    return found
  }

  /** The titles in a language, by its number from 1. */
  fun load(disc: XboxDisc, scene: Int): Map<String, Bitmap> {
    val language = LANGUAGES.getOrNull(scene - 1) ?: return emptyMap()
    val found = HashMap<String, Bitmap>()
    for ((i, title) in TITLES.withIndex()) {
      val picture = file(disc, "Language/Titles/$language/$title.psm")?.let(::pictures)?.firstOrNull() ?: continue
      // Around the picture is a white that hardly covers anything, but enough for a square to be seen.
      val clean = IntArray(picture.pixels.size) { at -> picture.pixels[at].let { if (it ushr 24 < 16) 0 else it } }
      found["title$i"] = Smooth.larger("title$i", RwImage("", picture.width, picture.height, clean), LARGER).bitmap()
    }
    return found
  }

  private fun file(disc: XboxDisc, path: String): ByteBuffer? {
    val file = disc.file(path) ?: return null
    return disc.read(file.start, file.size.toInt())?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
  }

  // Of a picture in a file, from the size of what follows on.
  private const val SIZE = 0
  private const val SIGN = 6
  private const val WIDTH = 8 // as a power of two, like the height after it
  private const val PIXELS = 136
  private const val NAME = 16 // after the pixels, with its length before it
  private const val BLOCK = 132

  /** All pictures in a file, upright. They stand one after the other, with things of different sizes between them. */
  fun pictures(b: ByteBuffer): List<RwImage> {
    val found = ArrayList<RwImage>()
    var at = 8
    while (at + PIXELS < b.capacity()) {
      val picture = picture(b, at)
      if (picture == null) at++
      else {
        found += picture
        at += PIXELS + picture.pixels.size * 4
      }
    }
    return found
  }

  private fun picture(b: ByteBuffer, at: Int): RwImage? {
    if (b.getShort(at + SIGN).toInt() and 0xffff != 0xbbcc) return null
    val across = b.getShort(at + WIDTH).toInt()
    val down = b.getShort(at + WIDTH + 2).toInt()
    if (across !in 2..9 || down !in 2..9) return null
    val w = 1 shl across
    val h = 1 shl down
    val end = at + PIXELS + w * h * 4
    // A picture without smaller ones of itself. The titles have a few bytes more after it.
    val more = b.getInt(at + SIZE) - w * h * 4 - BLOCK
    if (more !in 0..64 || end + more + NAME > b.capacity()) return null
    val name = StringBuilder()
    for (i in end + more + NAME until minOf(end + more + NAME + 32, b.capacity())) {
      val c = b.get(i).toInt()
      if (c <= 0) break
      name.append(c.toChar())
    }
    return RwImage("$name", w, h, IntArray(w * h) { b.getInt(at + PIXELS + ((h - 1 - it / w) * w + it % w) * 4) })
  }

  /** The digits and the percent sign in the pages of the font: the page, the first column, the row, and how wide each is. */
  private val CHARACTERS = listOf(
    intArrayOf(1, 1, 7, 18), intArrayOf(0, 62, 167, 9), intArrayOf(0, 75, 167, 18), intArrayOf(0, 96, 167, 17),
    intArrayOf(0, 0, 207, 19), intArrayOf(0, 20, 207, 20), intArrayOf(0, 41, 207, 17), intArrayOf(0, 61, 207, 17),
    intArrayOf(0, 80, 207, 19), intArrayOf(0, 102, 207, 15), intArrayOf(2, 1, 127, 24),
  )
  const val CELL = 26
  const val HIGH = 32

  /** Each letter in the middle of a cell of its own. */
  private fun digits(pages: List<RwImage>): RwImage? {
    if (pages.size < 3 || pages.any { it.width != 128 || it.height != 256 }) return null
    val wide = CHARACTERS.size * CELL * LARGER
    val sheet = IntArray(wide * HIGH * LARGER)
    for ((i, letter) in CHARACTERS.withIndex()) {
      val (page, left, top, width) = letter
      val cell = IntArray(CELL * HIGH)
      for (y in 0 until HIGH) for (x in 0 until width) {
        cell[y * CELL + (CELL - width) / 2 + x] = pages[page].pixels[(top + y) * 128 + left + x]
      }
      val large = Smooth.larger("", RwImage("", CELL, HIGH, cell), LARGER)
      for ((at, pixel) in large.pixels.withIndex()) {
        if (pixel ushr 24 >= 8) sheet[at / large.width * wide + i * large.width + at % large.width] = pixel
      }
    }
    return RwImage("digits", wide, HIGH * LARGER, sheet)
  }
}
