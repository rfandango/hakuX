// SPDX-FileCopyrightText: 2026 ARMSX2 Contributors
// SPDX-License-Identifier: GPL-3.0+
//
// From ARMSX2 (pcsx2/GamePanels/NeedForSpeed.cpp, github.com/ARMSX2/ARMSX2, 2b4df4a).

package com.rfandango.haku_x.companion

/** The two ways in which the Need for Speed games pack what they load. */
internal object RoadPacking {
  /** What is before the packed bytes: the way, a version, the size of what comes out, and that of the packed bytes. */
  const val HEAD = 16
  private const val COPIES = 0x5a4c444a
  private const val CODES = 0x46465548

  /** Null when it is something else, or damaged. */
  fun unpack(from: ByteArray): ByteArray? {
    if (from.size < HEAD) return null
    val size = word(from, 8)
    if (size !in 1..(1 shl 24)) return null
    return when (word(from, 0)) {
      COPIES -> copies(from, size)
      CODES -> Codes(from, size).unpack()
      else -> null
    }
  }

  fun word(b: ByteArray, at: Int) =
    (b[at].toInt() and 255) or (b[at + 1].toInt() and 255 shl 8) or (b[at + 2].toInt() and 255 shl 16) or (b[at + 3].toInt() shl 24)

  /** Bytes, and copies of what came before. A flag says which of the two is next, and another one how a copy is written. */
  private fun copies(from: ByteArray, size: Int): ByteArray? {
    val to = ByteArray(size)
    var done = 0
    var at = HEAD
    var copies = 1
    var longer = 1
    fun next() = if (at < from.size) from[at++].toInt() and 255 else 0
    while (done < size) {
      if (at >= from.size) return null
      if (copies == 1) copies = next() or 0x100
      if (longer == 1) longer = next() or 0x100
      if (copies and 1 != 0) {
        val a = next()
        val b = next()
        val long = longer and 1 != 0
        val count = (if (long) a shr 4 shl 8 or b else a and 31) + 3
        val back = if (long) (a and 15) + 1 else (a shr 5 shl 8 or b) + 17
        if (back > done || done + count > size) return null
        for (i in 0 until count) {
          to[done] = to[done - back]
          done++
        }
        longer = longer shr 1
      } else {
        to[done++] = next().toByte()
      }
      copies = copies shr 1
    }
    return to
  }

  /** Huffman's codes for bytes. One of them stands for a run of the last byte, for one that has no code, or for the end. */
  private class Codes(private val from: ByteArray, private val size: Int) {
    private var bit = HEAD * 8

    private fun bits(count: Int): Int {
      var value = 0
      repeat(count) {
        val byte = if (bit / 8 < from.size) from[bit / 8].toInt() else 0
        value = value shl 1 or (byte shr 7 - bit % 8 and 1)
        bit++
      }
      return value
    }

    private fun number(): Int {
      var length = 2
      while (length < 20 && bits(1) == 0) length++
      return bits(length) + (1 shl length) - 4
    }

    fun unpack(): ByteArray? {
      if (bits(16) != 0x30fb || bits(24) != size) return null
      val other = bits(8)

      // How many codes there are of each length, until none is left over.
      val counts = ArrayList<Int>()
      var used = 0
      var all = 0
      do {
        if (counts.size == 16) return null
        counts += number()
        used = used * 2 + counts.last()
        all += counts.last()
        if (used > 1 shl counts.size || all > 256) return null
      } while (used != 1 shl counts.size)

      // The bytes in the order of their codes, each as how many of those not yet named it is behind the last one.
      val named = BooleanArray(256)
      val bytes = IntArray(256)
      var last = 255
      for (i in 0 until all) {
        var skip = number() + 1
        if (skip > 256 - i) return null
        while (skip > 0) {
          last = last + 1 and 255
          if (!named[last]) skip--
        }
        named[last] = true
        bytes[i] = last
      }

      val to = ByteArray(size)
      var done = 0
      while (bit / 8 < from.size) {
        var code = 0
        var first = 0
        var index = 0
        var length = 0
        while (length < counts.size) {
          code = code shl 1 or bits(1)
          if (code - first < counts[length]) break
          index += counts[length]
          first = first + counts[length] shl 1
          length++
        }
        if (length == counts.size) return null
        var byte = bytes[index + code - first]
        if (byte == other) {
          val run = number()
          if (run > 0) {
            if (done == 0 || run > size - done) return null
            to.fill(to[done - 1], done, done + run)
            done += run
            continue
          }
          if (bits(1) != 0) return if (done == size) to else null
          byte = bits(8)
        }
        if (done == size) return null
        to[done++] = byte.toByte()
      }
      return null
    }
  }
}
