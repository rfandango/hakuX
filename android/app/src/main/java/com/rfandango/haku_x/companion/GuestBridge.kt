package com.rfandango.haku_x.companion

/** The running title's identity and memory (native/app/companion.c). */
internal object GuestBridge {
  /** The title ID in the upper half and the time its executable was built in the lower one; 0 while none runs. */
  @JvmStatic
  external fun nativeTitle(): Long

  /** Copies the 4 KiB page of the title's memory at va; false where nothing is mapped. */
  @JvmStatic
  external fun nativeReadPage(va: Int, into: ByteArray): Boolean
}
