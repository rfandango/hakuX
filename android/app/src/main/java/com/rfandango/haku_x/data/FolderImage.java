package com.rfandango.haku_x.data;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

/** A seekable XDVDFS image. Only the descriptor and directory tables live in memory. */
final class FolderImage {
    static final int SECTOR = 2048;
    private final TreeMap<Long, Node> extents = new TreeMap<>();
    private long size;

    static final class Node {
        final String name;
        final String id;
        final List<Node> children;
        long size;
        long start;
        byte[] table;

        Node(String name, String id, long size, boolean directory) {
            this.name = name;
            this.id = id;
            this.size = size;
            children = directory ? new ArrayList<>() : null;
        }
    }

    interface Source {
        void read(String id, long offset, byte[] out, int at, int count) throws IOException;
    }

    FolderImage(Node root) throws IOException {
        Node header = new Node("", null, 33 * SECTOR, false);
        header.table = new byte[(int) header.size];
        place(header);
        layout(root);
        byte[] magic = "MICROSOFT*XBOX*MEDIA".getBytes(StandardCharsets.US_ASCII);
        ByteBuffer vd = buffer(header.table);
        vd.position(32 * SECTOR);
        vd.put(magic).putInt((int) (root.start / SECTOR)).putInt((int) root.size);
        vd.position(33 * SECTOR - magic.length);
        vd.put(magic);
    }

    long size() { return size; }

    private static ByteBuffer buffer(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void place(Node node) throws IOException {
        if (node.size < 0 || node.size > 0xffffffffL) throw new IOException("Invalid size: " + node.name);
        node.start = size;
        if (node.size > 0) {
            extents.put(size, node);
            size += (node.size + SECTOR - 1) / SECTOR * SECTOR;
            if (size / SECTOR >= 0xf0000000L) throw new IOException("Folder image too large");
        }
    }

    // Assign the children first so the directory entries can point to their final sectors.
    private void layout(Node dir) throws IOException {
        dir.children.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        String previous = null;
        int capacity = 0;
        for (Node child : dir.children) {
            if (child.name.isEmpty() || child.name.equalsIgnoreCase(previous))
                throw new IOException("Empty or duplicate Xbox name in " + dir.name);
            previous = child.name;
            if (child.children == null) place(child);
            else layout(child);
            int nameBytes = child.name.getBytes(StandardCharsets.UTF_8).length;
            if (nameBytes > 255) throw new IOException("Xbox filename too long: " + child.name);
            capacity += (14 + nameBytes + 3) & ~3;
            if (capacity > 0x40000) throw new IOException("Too many directory entries in " + dir.name);
        }
        // Sector-end padding depends on the tree's write order. Allow one extra sector
        // per group of entries, then keep just the sectors the table used.
        int maxTable = Math.min(0x40000, Math.max(SECTOR, (capacity * 2 + SECTOR - 1) / SECTOR * SECTOR));
        byte[] bytes = new byte[maxTable];
        Arrays.fill(bytes, (byte) 0xff);
        ByteBuffer table = buffer(bytes);
        writeTree(dir.children, 0, dir.children.size(), table);
        int used = Math.max(SECTOR, (table.position() + SECTOR - 1) / SECTOR * SECTOR);
        dir.table = Arrays.copyOf(bytes, used);
        dir.size = used;
        place(dir);
    }

    private int writeTree(List<Node> nodes, int lo, int hi, ByteBuffer table) throws IOException {
        if (lo == hi) return 0;
        int mid = lo + (hi - lo) / 2;
        Node node = nodes.get(mid);
        byte[] name = node.name.getBytes(StandardCharsets.UTF_8);
        int length = (14 + name.length + 3) & ~3;
        int pos = table.position();
        if (pos % SECTOR + length > SECTOR) pos += SECTOR - pos % SECTOR;
        if (pos + length > table.capacity()) throw new IOException("Xbox directory exceeds 256 KiB");
        table.position(pos + 4);
        table.putInt((int) (node.start / SECTOR)).putInt((int) node.size);
        table.put((byte) (node.children == null ? 0x20 : 0x10)).put((byte) name.length).put(name);
        table.position(pos + length);
        table.putShort(pos, (short) writeTree(nodes, lo, mid, table));
        table.putShort(pos + 2, (short) writeTree(nodes, mid + 1, hi, table));
        return pos / 4;
    }

    int read(long offset, int count, byte[] out, Source source) throws IOException {
        if (offset < 0 || count < 0 || count > out.length) throw new IOException("Invalid disc read");
        if (offset >= size) return 0;
        int total = (int) Math.min(count, size - offset);
        int at = 0;
        while (at < total) {
            Node node = extents.floorEntry(offset).getValue();
            long within = offset - node.start;
            int n;
            if (within < node.size) {
                n = (int) Math.min(total - at, node.size - within);
                if (node.table != null) System.arraycopy(node.table, (int) within, out, at, n);
                else source.read(node.id, within, out, at, n);
            } else {
                n = Math.min(total - at, SECTOR - (int) (offset % SECTOR));
                Arrays.fill(out, at, at + n, (byte) 0);
            }
            at += n;
            offset += n;
        }
        return total;
    }
}
