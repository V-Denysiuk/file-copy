package sk.upjs.kopr.file_copy;

import java.util.List;
public class Manifest {
    public final List<ManifestEntry> entries;

    public Manifest(List<ManifestEntry> entries) {
        this.entries = List.copyOf(entries);
    }
}
