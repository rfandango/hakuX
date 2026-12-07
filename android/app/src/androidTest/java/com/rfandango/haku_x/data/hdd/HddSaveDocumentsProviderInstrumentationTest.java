package com.rfandango.haku_x.data.hdd;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.test.InstrumentationTestCase;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;

@SuppressWarnings("deprecation")
public class HddSaveDocumentsProviderInstrumentationTest extends InstrumentationTestCase {
  private File root;

  private Context context() {
    return getInstrumentation().getTargetContext();
  }

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    root = HddSaveTree.INSTANCE.root(context());
    deleteTree(root);
    assertTrue(root.mkdirs());
    new File(context().getFilesDir(), "native/save-provider.pid").delete();
  }

  @Override
  protected void tearDown() throws Exception {
    deleteTree(root);
    super.tearDown();
  }

  public void testContentResolverCanListReadWriteRenameAndDeleteSaves() throws Exception {
    ContentResolver resolver = context().getContentResolver();
    String authority = context().getPackageName() + ".saves";
    Uri tree = DocumentsContract.buildTreeDocumentUri(authority, HddSaveTree.ROOT_ID);
    Uri rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, HddSaveTree.ROOT_ID);

    Uri title = DocumentsContract.createDocument(
      resolver, rootUri, DocumentsContract.Document.MIME_TYPE_DIR, "4D530064");
    assertNotNull(title);
    Uri save = DocumentsContract.createDocument(
      resolver, title, "application/octet-stream", "save.bin");
    assertNotNull(save);

    try (OutputStream output = resolver.openOutputStream(save, "wt")) {
      assertNotNull(output);
      output.write("progress".getBytes());
    }
    try (InputStream input = resolver.openInputStream(save)) {
      assertNotNull(input);
      assertEquals("progress", readText(new InputStreamReader(input)));
    }

    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
      tree, DocumentsContract.getTreeDocumentId(tree));
    try (Cursor cursor = resolver.query(children, null, null, null, null)) {
      assertNotNull(cursor);
      assertTrue(cursor.moveToFirst());
      assertEquals("4d530064", cursor.getString(
        cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)));
    }

    Uri renamed = DocumentsContract.renameDocument(resolver, save, "slot.bin");
    assertNotNull(renamed);
    assertEquals("slot.bin", new File(DocumentsContract.getDocumentId(renamed)).getName());
    assertEquals("progress", readText(
      new java.io.FileReader(new File(root, "4d530064/slot.bin"))));

    assertTrue(DocumentsContract.deleteDocument(resolver, title));
    assertFalse(new File(root, "4d530064").exists());
  }

  private static void deleteTree(File file) {
    if (file == null || !file.exists()) return;
    File[] children = file.listFiles();
    if (children != null) for (File child : children) deleteTree(child);
    file.delete();
  }

  private static String readText(Reader reader) throws Exception {
    StringBuilder text = new StringBuilder();
    char[] buffer = new char[4096];
    try (Reader input = reader) {
      int count;
      while ((count = input.read(buffer)) >= 0) text.append(buffer, 0, count);
    }
    return text.toString();
  }
}
