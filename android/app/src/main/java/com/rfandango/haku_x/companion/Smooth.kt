package com.rfandango.haku_x.companion

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** Makes small pictures larger, or bends them, along smooth curves through their pixels. */
internal object Smooth {
  /** The picture [k] times as large. */
  fun larger(name: String, image: RwImage, k: Int) = picture(name, image, image.width * k, image.height * k) { x, y, at ->
    at[0] = (x + .5f) / k - .5f
    at[1] = (y + .5f) / k - .5f
  }

  /** A picture out of another one: [place] says where in that each of its pixels is. */
  fun picture(name: String, from: RwImage, width: Int, height: Int, place: (Int, Int, FloatArray) -> Unit): RwImage {
    val pixels = IntArray(width * height)
    val at = FloatArray(2)
    for (y in 0 until height) for (x in 0 until width) {
      place(x, y, at)
      pixels[y * width + x] = between(from, at[0], at[1])
    }
    return RwImage(name, width, height, pixels)
  }

  private val byX = ThreadLocal.withInitial { FloatArray(4) }
  private val byY = ThreadLocal.withInitial { FloatArray(4) }

  private fun weights(t: Float, into: FloatArray) {
    into[0] = ((2 - t) * t - 1) * t / 2
    into[1] = ((3 * t - 5) * t * t + 2) / 2
    into[2] = ((4 - 3 * t) * t + 1) * t / 2
    into[3] = (t - 1) * t * t / 2
  }

  /** A place in a picture between its pixels, along smooth curves through them. Beyond its edges there is nothing. */
  private fun between(from: RwImage, x: Float, y: Float): Int {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    if (x0 < -2 || y0 < -2 || x0 > from.width || y0 > from.height) return 0
    val acrossBy = byX.get()!!
    val downBy = byY.get()!!
    weights(x - x0, acrossBy)
    weights(y - y0, downBy)
    var alpha = 0f
    var red = 0f
    var green = 0f
    var blue = 0f
    for (j in 0..3) for (i in 0..3) {
      val column = x0 - 1 + i
      val row = y0 - 1 + j
      if (column !in 0 until from.width || row !in 0 until from.height) continue
      val pixel = from.pixels[row * from.width + column]
      val part = acrossBy[i] * downBy[j] * (pixel ushr 24)
      alpha += part
      red += part * (pixel shr 16 and 0xff)
      green += part * (pixel shr 8 and 0xff)
      blue += part * (pixel and 0xff)
    }
    if (alpha < 1) return 0
    fun colour(sum: Float) = (sum / alpha).roundToInt().coerceIn(0, 255)
    return min(alpha.roundToInt(), 255) shl 24 or (colour(red) shl 16) or (colour(green) shl 8) or colour(blue)
  }
}
