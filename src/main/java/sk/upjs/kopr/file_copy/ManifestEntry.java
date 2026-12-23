package sk.upjs.kopr.file_copy;
public class ManifestEntry {
    public final boolean directory;
    public final String relativePath;
    public final long size;
    public final long lastModified;

    public ManifestEntry(String relativePath, long size, long lastModified) {
        this(relativePath, size, lastModified, false);
    }

    public ManifestEntry(String relativePath, long size, long lastModified, boolean directory) {
        this.directory = directory;
        this.relativePath = relativePath;
        this.size = size;
        this.lastModified = lastModified;
    }
}
