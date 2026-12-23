package sk.upjs.kopr.file_copy.server;

import sk.upjs.kopr.file_copy.Manifest;
import sk.upjs.kopr.file_copy.ManifestEntry;
import sk.upjs.kopr.file_copy.TransferProtocol;

import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.util.List;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;

public class DirectorySendTask implements Runnable {

    private final File root;
    private final Socket socket;

    public DirectorySendTask(File root, Socket socket) {
        this.root = root;
        this.socket = socket;
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @Override
    public void run() {
        try (Socket client = socket;
             DataOutputStream oos = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()));
             DataInputStream ois = new DataInputStream(new BufferedInputStream(client.getInputStream()))) {
            client.setSoTimeout(60000);

            java.nio.file.Path rootPath = root.toPath().toRealPath();
            List<ManifestEntry> files = new java.util.ArrayList<>();
            long totalPathChars = 0;
            try (var paths = Files.walk(rootPath)) {
                var iterator = paths.iterator();
                while (iterator.hasNext()) {
                    java.nio.file.Path path = iterator.next();
                    if (path.equals(rootPath) || Files.isSymbolicLink(path)) continue;
                    var attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile() && !attrs.isDirectory()) continue;
                    if (attrs.isRegularFile() && path.getFileName().toString().equals(".DS_Store")) continue;
                    if (!path.toRealPath().startsWith(rootPath)) throw new IOException("File outside shared folder");
                    String relative = java.util.stream.StreamSupport.stream(rootPath.relativize(path).spliterator(), false)
                            .map(java.nio.file.Path::toString).collect(Collectors.joining("/"));
                    totalPathChars += relative.length();
                    if (files.size() >= TransferProtocol.MAX_ENTRIES || totalPathChars > TransferProtocol.MAX_TOTAL_PATH_CHARS)
                        throw new IOException("Shared folder contains too many entries or paths");
                    files.add(new ManifestEntry(relative, attrs.isDirectory() ? 0 : attrs.size(),
                            attrs.lastModifiedTime().toMillis(), attrs.isDirectory()));
                }
            }
            TransferProtocol.writeManifest(oos, new Manifest(files));

            byte[] buf = new byte[8192];
            while (true) {
                String relPath;
                try {
                    relPath = ois.readUTF();
                } catch (EOFException eof) {
                    break;
                }
                long offset = ois.readLong();
                long expectedSize = ois.readLong();
                long expectedModified = ois.readLong();
                String expectedPrefix = ois.readUTF();
                java.nio.file.Path requestedPath;
                try {
                    requestedPath = rootPath.resolve(relPath).toRealPath();
                } catch (IOException | java.nio.file.InvalidPathException ex) {
                    oos.writeBoolean(false); oos.writeUTF("Source file is unavailable"); oos.flush(); continue;
                }
                if (!requestedPath.startsWith(rootPath) || !Files.isRegularFile(requestedPath)) {
                    oos.writeBoolean(false); oos.writeUTF("Invalid source file"); oos.flush(); continue;
                }
                File requested = requestedPath.toFile();
                if (offset < 0 || expectedSize < 0 || offset > expectedSize ||
                        requested.length() != expectedSize || requested.lastModified() != expectedModified) {
                    oos.writeBoolean(false); oos.writeUTF("Source file changed"); oos.flush(); continue;
                }
                try (RandomAccessFile raf = new RandomAccessFile(requested, "r")) {
                    MessageDigest fullDigest = digest();
                    MessageDigest prefixDigest = digest();
                    long left = offset;
                    while (left > 0) {
                        int r = raf.read(buf, 0, (int) Math.min(buf.length, left));
                        if (r < 0) throw new EOFException("Source changed while checking prefix");
                        fullDigest.update(buf, 0, r);
                        prefixDigest.update(buf, 0, r);
                        left -= r;
                    }
                    if (!HexFormat.of().formatHex(prefixDigest.digest()).equals(expectedPrefix)) {
                        oos.writeBoolean(false); oos.writeUTF(TransferProtocol.EXISTING_FILE_CONFLICT); oos.flush(); continue;
                    }
                    oos.writeBoolean(true);
                    long remaining = expectedSize - offset;
                    while (remaining > 0) {
                        int r = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (r < 0) throw new EOFException("Source changed during transfer");
                        oos.write(buf, 0, r);
                        fullDigest.update(buf, 0, r);
                        remaining -= r;
                    }
                    boolean unchanged = requested.length() == expectedSize && requested.lastModified() == expectedModified;
                    oos.writeBoolean(unchanged);
                    oos.writeUTF(HexFormat.of().formatHex(fullDigest.digest()));
                    oos.flush();
                }
            }
        } catch (EOFException ignored) {
        } catch (Exception e) {
            System.out.println("Client disconnected/error: " + e.getMessage());
        }
    }
}
