package sk.upjs.kopr.file_copy;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TransferProtocolTest {
    private byte[] manifestBytes(Manifest manifest) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TransferProtocol.writeManifest(new DataOutputStream(bytes), manifest);
        return bytes.toByteArray();
    }

    @Test void manifestRoundTrip() throws Exception {
        Manifest source = new Manifest(List.of(new ManifestEntry("folder", 0, 4, true),
                new ManifestEntry("folder/файл.txt", 123, 42, false)));
        Manifest result = TransferProtocol.readManifest(new DataInputStream(new ByteArrayInputStream(manifestBytes(source))));
        assertEquals(2, result.entries.size());
        assertTrue(result.entries.get(0).directory);
        assertEquals("folder/файл.txt", result.entries.get(1).relativePath);
        assertEquals(123, result.entries.get(1).size);
        assertEquals(42, result.entries.get(1).lastModified);
    }

    @Test void incompatibleHeaderIsRejected() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) { out.writeObject("not a manifest"); }
        IOException error = assertThrows(IOException.class, () -> TransferProtocol.readManifest(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))));
        assertTrue(error.getMessage().contains("Incompatible protocol version"));
    }

    @Test void oversizedEntryCountIsRejected() throws Exception {
        byte[] bytes = manifestBytes(new Manifest(List.of()));
        bytes[8] = 0; bytes[9] = 1; bytes[10] = (byte) 0x86; bytes[11] = (byte) 0xa1;
        assertThrows(IOException.class, () -> TransferProtocol.readManifest(new DataInputStream(new ByteArrayInputStream(bytes))));
    }

    @Test void truncatedManifestIsRejected() throws Exception {
        byte[] bytes = manifestBytes(new Manifest(List.of(new ManifestEntry("file", 1, 0))));
        assertThrows(IOException.class, () -> TransferProtocol.readManifest(new DataInputStream(
                new ByteArrayInputStream(bytes, 0, bytes.length - 1))));
    }
}
