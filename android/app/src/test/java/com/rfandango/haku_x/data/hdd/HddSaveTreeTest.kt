package com.rfandango.haku_x.data.hdd

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HddSaveTreeTest {
  @Test
  fun mapsOnlyDocumentsBelowUdata() {
    val root = Files.createTempDirectory("udata").toFile()
    try {
      val save = File(root, "4d530064/game/save.bin").apply {
        parentFile!!.mkdirs()
        writeText("save")
      }
      assertEquals("udata", HddSaveTree.id(root, root))
      assertEquals("udata/4d530064/game/save.bin", HddSaveTree.id(root, save))
      assertEquals(save.canonicalFile, HddSaveTree.file(root, "udata/4d530064/game/save.bin").canonicalFile)
      assertThrows(IllegalArgumentException::class.java) {
        HddSaveTree.file(root, "udata/4d530064/../../outside")
      }
      assertThrows(IllegalArgumentException::class.java) {
        HddSaveTree.file(root, "other/4d530064")
      }
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun validatesDocumentNames() {
    assertTrue(HddSaveTree.validChildName("4d530064"))
    assertTrue(HddSaveTree.validChildName("SaveMeta.xbx"))
    assertFalse(HddSaveTree.validChildName(""))
    assertFalse(HddSaveTree.validChildName("."))
    assertFalse(HddSaveTree.validChildName(".."))
    assertFalse(HddSaveTree.validChildName("../save"))
    assertFalse(HddSaveTree.validChildName("a/b"))
    assertFalse(HddSaveTree.validChildName("a\\b"))
    assertTrue(HddSaveTree.validTitleId("4D530064"))
    assertTrue(HddSaveTree.validTitleId("4d530064"))
    assertFalse(HddSaveTree.validTitleId("ms100"))
    assertFalse(HddSaveTree.validTitleId("4D5300640"))
  }
}
