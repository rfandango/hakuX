package com.rfandango.haku_x.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16 MiB of a title's memory for the tests, which are there a second time in the kernel's window from 0x80000000 on. */
internal class FakeGuest {
  val bytes: ByteBuffer = ByteBuffer.allocate(16 shl 20).order(ByteOrder.LITTLE_ENDIAN)
  val memory = GuestMemory { va, into ->
    val at = place(va)
    if (at < 0x10000 || at + into.size > bytes.capacity()) false
    else true.also { bytes.array().copyInto(into, 0, at, at + into.size) }
  }
  private var free = 0xc00000

  private fun place(va: Int) = va and Int.MAX_VALUE

  /** Some memory that nothing else uses. */
  fun room(size: Int): Int = free.also { free += size + 15 and 15.inv() }

  fun int(at: Int, vararg values: Int) = values.forEachIndexed { i, value -> bytes.putInt(place(at) + i * 4, value) }
  fun float(at: Int, vararg values: Float) = values.forEachIndexed { i, value -> bytes.putFloat(place(at) + i * 4, value) }
  fun short(at: Int, vararg values: Int) = values.forEachIndexed { i, value -> bytes.putShort(place(at) + i * 2, value.toShort()) }
  fun byte(at: Int, vararg values: Int) = values.forEachIndexed { i, value -> bytes.put(place(at) + i, value.toByte()) }
  fun text(at: Int, text: String) = byte(at, *text.map { it.code }.toIntArray(), 0)

  fun read(reader: GameReader): GamePanelFrame? {
    memory.begin()
    return GamePanelFrame().takeIf { reader.read(memory, it) }
  }
}

/** One of the values in the frame's list. */
internal operator fun GamePanelFrame.get(at: Int): Int = values[Field.Points.ordinal + at]
