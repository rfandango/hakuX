package com.rfandango.haku_x.data;

import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class FolderImageTest {
    @Test public void seeksAcrossFilePaddingAndDirectoryTable() throws Exception {
        FolderImage.Node root = new FolderImage.Node("", "", 0, true);
        FolderImage.Node xbe = new FolderImage.Node("DEFAULT.XBE", "boot", 4, false);
        root.children.add(xbe);
        FolderImage image = new FolderImage(root);
        FolderImage.Source source = (id, offset, buf, at, count) -> {
            assertEquals("boot", id);
            System.arraycopy("XBEH".getBytes(StandardCharsets.US_ASCII), (int) offset, buf, at, count);
        };
        byte[] vd = new byte[2048];
        assertEquals(2048, image.read(32 * 2048L, vd.length, vd, source));
        ByteBuffer volume = ByteBuffer.wrap(vd).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals("MICROSOFT*XBOX*MEDIA", new String(vd, 0, 20, StandardCharsets.US_ASCII));
        byte[] table = new byte[volume.getInt(24)];
        assertEquals(table.length, image.read(volume.getInt(20) * 2048L, table.length, table, source));
        assertEquals("DEFAULT.XBE", new String(table, 14, table[13], StandardCharsets.US_ASCII));
        long start = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN).getInt(4) * 2048L;
        byte[] data = new byte[2048];
        assertEquals(data.length, image.read(start + 2, data.length, data, source));
        assertEquals('E', data[0]);
        assertEquals('H', data[1]);
        assertEquals(0, data[2]);
        assertEquals(0, data[2045]);
        assertEquals(table[0], data[2046]);
        assertEquals(0, image.read(image.size(), 1, data, source));
    }
}
