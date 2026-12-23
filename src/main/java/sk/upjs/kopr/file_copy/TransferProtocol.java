package sk.upjs.kopr.file_copy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
public final class TransferProtocol {
    public static final String EXISTING_FILE_CONFLICT = "Existing file does not match the source";
    private static final int MAGIC = 0x46435059;
    private static final int VERSION = 1;
    public static final int MAX_ENTRIES = 100_000;
    private static final int MAX_PATH_LENGTH = 4_096;
    public static final long MAX_TOTAL_PATH_CHARS = 16_000_000L;

    private TransferProtocol() { }

    public static void writeManifest(DataOutputStream out, Manifest manifest) throws IOException {
        if (manifest == null || manifest.entries == null || manifest.entries.size() > MAX_ENTRIES)
            throw new IOException("Invalid manifest size");
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(manifest.entries.size());
        long totalPathChars = 0;
        for (ManifestEntry entry : manifest.entries) {
            if (entry == null || entry.relativePath == null || entry.relativePath.isEmpty()
                    || entry.relativePath.length() > MAX_PATH_LENGTH || entry.size < 0)
                throw new IOException("Invalid manifest entry");
            totalPathChars += entry.relativePath.length();
            if (totalPathChars > MAX_TOTAL_PATH_CHARS) throw new IOException("Manifest paths too large");
            out.writeUTF(entry.relativePath);
            out.writeBoolean(entry.directory);
            out.writeLong(entry.size);
            out.writeLong(entry.lastModified);
        }
        out.flush();
    }

    public static Manifest readManifest(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC || in.readInt() != VERSION)
            throw new IOException("Incompatible protocol version. Update File Copy on both computers.");
        int count = in.readInt();
        if (count < 0 || count > MAX_ENTRIES) throw new IOException("Invalid manifest size");
        List<ManifestEntry> entries = new ArrayList<>(count);
        long totalPathChars = 0;
        for (int i = 0; i < count; i++) {
            String path = in.readUTF();
            boolean directory = in.readBoolean();
            long size = in.readLong();
            long modified = in.readLong();
            totalPathChars += path.length();
            if (path.isEmpty() || path.length() > MAX_PATH_LENGTH || totalPathChars > MAX_TOTAL_PATH_CHARS || size < 0)
                throw new IOException("Invalid manifest entry");
            entries.add(new ManifestEntry(path, size, modified, directory));
        }
        return new Manifest(entries);
    }
}
