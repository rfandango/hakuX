package com.rfandango.haku_x.data.hdd

import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HddSaveDocumentsProviderTest {
  private lateinit var provider: HddSaveDocumentsProvider
  private lateinit var root: File

  @Before
  fun setUp() {
    val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    root = HddSaveTree.root(context)
    root.parentFile!!.mkdirs()
    root.deleteRecursively()
    root.mkdirs()
    provider = HddSaveDocumentsProvider()
    provider.attachInfo(
      context,
      ProviderInfo().apply {
        authority = "${context.packageName}.saves"
        grantUriPermissions = true
        exported = true
        readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
        writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
      },
    )
    File(context.filesDir, "native/save-provider.pid").delete()
    HddSaveAccess.resetProcessChecks()
  }

  @After
  fun tearDown() {
    root.deleteRecursively()
    HddSaveAccess.resetProcessChecks()
  }

  @Test
  fun exposesOnlyUdataDocumentsWithWriteFlags() {
    val title = File(root, "4D530064").apply { mkdirs() }
    File(title, "save.bin").writeText("progress")
    val hidden = File(root, ".staging").apply { writeText("secret") }

    provider.queryRoots(null).use { roots ->
      assertTrue(roots.moveToFirst())
      assertEquals(HddSaveTree.ROOT_ID, roots.getString(roots.getColumnIndexOrThrow(
        DocumentsContract.Root.COLUMN_ROOT_ID)))
    }

    provider.queryChildDocuments(HddSaveTree.ROOT_ID, null, null as String?).use { children ->
      assertTrue(children.moveToFirst())
      assertEquals("4D530064", children.getString(
        children.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)))
      assertFalse(children.moveToNext())
    }

    provider.queryDocument("udata/4D530064/save.bin", null).use { document ->
      assertTrue(document.moveToFirst())
      val flags = document.getInt(document.getColumnIndexOrThrow(
        DocumentsContract.Document.COLUMN_FLAGS))
      assertTrue(flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0)
      assertTrue(flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0)
    }
    assertTrue(hidden.isFile)
  }

  @Test
  fun createsReadsRenamesWritesAndDeletesThroughSafContract() {
    val titleId = provider.createDocument(
      HddSaveTree.ROOT_ID,
      DocumentsContract.Document.MIME_TYPE_DIR,
      "4D530064",
    )
    val saveId = provider.createDocument(titleId, "application/octet-stream", "save.bin")
    provider.openDocument(saveId, "rw", null).use {
      java.io.FileOutputStream(it.fileDescriptor).use { output ->
        output.write("new progress".toByteArray())
      }
    }
    provider.openDocument(saveId, "r", null).use {
      java.io.FileInputStream(it.fileDescriptor).use { input ->
        assertEquals("new progress", input.bufferedReader().readText())
      }
    }

    val renamed = provider.renameDocument(saveId, "slot.bin")
    assertEquals("udata/4d530064/slot.bin", renamed)
    assertEquals("new progress", File(root, "4d530064/slot.bin").readText())

    provider.deleteDocument(titleId)
    assertFalse(File(root, "4d530064").exists())
  }

  @Test
  fun titleDirectoriesAreLowercaseAndCaseInsensitive() {
    val titleId = provider.createDocument(
      HddSaveTree.ROOT_ID,
      DocumentsContract.Document.MIME_TYPE_DIR,
      "4D530064",
    )
    assertEquals("udata/4d530064", titleId)
    assertThrows(FileNotFoundException::class.java) {
      provider.createDocument(
        HddSaveTree.ROOT_ID,
        DocumentsContract.Document.MIME_TYPE_DIR,
        "4d530064",
      )
    }
  }

  @Test
  fun rejectsInvalidTitlesAndPathsAndProtectsRoot() {
    assertThrows(IllegalArgumentException::class.java) {
      provider.createDocument(HddSaveTree.ROOT_ID, DocumentsContract.Document.MIME_TYPE_DIR, "halo")
    }
    assertThrows(IllegalArgumentException::class.java) {
      provider.queryDocument("udata/../../outside", null)
    }
    assertThrows(UnsupportedOperationException::class.java) {
      provider.deleteDocument(HddSaveTree.ROOT_ID)
    }
  }

  @Test
  fun lockFailsClosedAndClearsWhenProcessIsGone() {
    val marker = File(ApplicationProvider.getApplicationContext<android.app.Application>().filesDir,
      "native/save-provider.pid")
    marker.parentFile!!.mkdirs()
    marker.writeText("42")
    val nativeName = "${ApplicationProvider.getApplicationContext<android.app.Application>().packageName}:native"
    HddSaveAccess.overrideProcessChecks(exists = { true }, name = { nativeName })
    assertThrows(FileNotFoundException::class.java) {
      provider.queryDocument(HddSaveTree.ROOT_ID, null)
    }

    HddSaveAccess.overrideProcessChecks(exists = { false }, name = { error("not read") })
    provider.queryDocument(HddSaveTree.ROOT_ID, null).use { document ->
      assertTrue(document.moveToFirst())
    }
    assertFalse(marker.exists())

    marker.writeText("not-a-pid")
    assertThrows(FileNotFoundException::class.java) {
      provider.queryDocument(HddSaveTree.ROOT_ID, null)
    }
  }
}
