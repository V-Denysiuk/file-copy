package sk.upjs.kopr.file_copy.client;

import java.io.*;
import java.net.Socket;
import java.nio.file.*;
import java.util.Arrays;
import java.util.Comparator;
import sk.upjs.kopr.file_copy.server.DirectorySendTask;
public class TransferSelfTest {
    private static final class LocalSocket extends Socket {
        final InputStream input;
        final OutputStream output;
        LocalSocket(InputStream input, OutputStream output) { this.input = input; this.output = output; }
        @Override public InputStream getInputStream() { return input; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public synchronized void close() throws IOException { try { output.close(); } finally { input.close(); } }
    }

    private static sk.upjs.kopr.file_copy.SecureConnection.ClientAccess dummyAccess() throws IOException {
        return sk.upjs.kopr.file_copy.SecureConnection.parseCode("FC1-" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]));
    }

    private static DirectoryReceiveTask receiver(Path src, Path dst) throws IOException {
        return new DirectoryReceiveTask(dst.toFile(), "in-memory", 1, 2, dummyAccess()) {
            @Override protected Socket connect() throws IOException {
                PipedInputStream clientIn = new PipedInputStream(65536);
                PipedInputStream serverIn = new PipedInputStream(65536);
                Socket client = new LocalSocket(clientIn, new PipedOutputStream(serverIn));
                Socket server = new LocalSocket(serverIn, new PipedOutputStream(clientIn));
                Thread t = new Thread(new DirectorySendTask(src.toFile(), server));
                t.setDaemon(true);
                t.start();
                return client;
            }
        };
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("file-copy-test-");
        try {
            Path src = Files.createDirectory(temp.resolve("source"));
            Path dst = Files.createDirectory(temp.resolve("destination"));
            Files.createDirectories(src.resolve("empty/nested"));
            Files.write(src.resolve("empty-file"), new byte[0]);
            Files.createDirectories(src.resolve("docs"));
            byte[] expected = new byte[250000];
            new java.util.Random(1).nextBytes(expected);
            Files.write(src.resolve("docs/data.bin"), expected);
            Files.write(src.resolve(".DS_Store"), new byte[]{1, 2});
            Files.write(src.resolve("docs/.DS_Store"), new byte[]{3, 4});
            Files.write(dst.resolve(".DS_Store"), new byte[]{9});
            Files.createDirectories(dst.resolve("docs"));
            Files.write(dst.resolve("docs/.DS_Store"), new byte[]{8});
            Files.write(dst.resolve("docs/data.bin"), Arrays.copyOf(expected, 10000));
            long[] progress = {-1, -1, -1, -1};
            java.util.Map<String, DirectoryReceiveTask.FileState> states = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.List<String> listed = new java.util.concurrent.CopyOnWriteArrayList<>();
            java.util.Map<String, Long> sizes = new java.util.concurrent.ConcurrentHashMap<>();
            DirectoryReceiveTask initial = receiver(src, dst);
            initial.setListener(new DirectoryReceiveTask.Listener() {
                @Override public void onProgress(String file, long completed, long total) { }
                @Override public void onFiles(java.util.List<String> files) { listed.addAll(files); }
                @Override public void onFileMetadata(java.util.List<sk.upjs.kopr.file_copy.ManifestEntry> files) {
                    for (var entry : files) sizes.put(entry.relativePath, entry.size);
                }
                @Override public void onFileState(String file, DirectoryReceiveTask.FileState state) { states.put(file, state); }
                @Override public synchronized void onOverallProgress(long completed, long total, int verified, int count) {
                    check(completed >= progress[0] && verified >= progress[2], "progress must not go backwards");
                    check(completed <= total && verified <= count, "progress must not exceed totals");
                    progress[0] = completed; progress[1] = total; progress[2] = verified; progress[3] = count;
                }
            });
            initial.run();
            check(progress[0] == expected.length && progress[1] == expected.length && progress[2] == 2 && progress[3] == 2, "overall progress after resume");
            check(listed.size() == 2 && listed.contains("empty-file") && listed.contains("docs/data.bin"), "file list excludes directories");
            check(sizes.size() == 2 && sizes.get("empty-file") == 0L && sizes.get("docs/data.bin") == expected.length, "file size metadata");
            check(states.get("empty-file") == DirectoryReceiveTask.FileState.COMPLETE && states.get("docs/data.bin") == DirectoryReceiveTask.FileState.COMPLETE, "file states after transfer");
            check(Arrays.equals(new byte[]{9}, Files.readAllBytes(dst.resolve(".DS_Store"))), "root Finder metadata remains untouched");
            check(Arrays.equals(new byte[]{8}, Files.readAllBytes(dst.resolve("docs/.DS_Store"))), "nested Finder metadata remains untouched");
            check(Files.isDirectory(dst.resolve("empty/nested")), "empty directories");
            check(Files.isRegularFile(dst.resolve("empty-file")) && Files.size(dst.resolve("empty-file")) == 0, "empty file");
            check(Arrays.equals(expected, Files.readAllBytes(dst.resolve("docs/data.bin"))), "resumed file bytes");
            receiver(src, dst).run();
            byte[] conflict = new byte[expected.length];
            Files.write(dst.resolve("docs/data.bin"), conflict);
            boolean failed = false;
            try { receiver(src, dst).run(); } catch (RuntimeException e) { failed = true; }
            check(failed, "same-size conflict must fail");
            check(Arrays.equals(conflict, Files.readAllBytes(dst.resolve("docs/data.bin"))), "conflict must remain untouched");
            byte[] wrongPrefix = Arrays.copyOf(expected, 10000);
            wrongPrefix[3] ^= 1;
            Files.write(dst.resolve("docs/data.bin"), wrongPrefix);
            failed = false;
            try { receiver(src, dst).run(); } catch (RuntimeException e) { failed = true; }
            check(failed, "different partial file must fail");
            check(Arrays.equals(wrongPrefix, Files.readAllBytes(dst.resolve("docs/data.bin"))), "partial conflict must remain untouched");
            Files.write(dst.resolve("empty-file"), new byte[]{1});
            failed = false;
            try { receiver(src, dst).run(); } catch (RuntimeException e) { failed = true; }
            check(failed, "nonempty file conflicts with empty source");
            Path attackDst = Files.createDirectory(temp.resolve("untrusted-destination"));
            DirectoryReceiveTask untrusted = new DirectoryReceiveTask(attackDst.toFile(), "in-memory", 1, 1, dummyAccess()) {
                @Override protected Socket connect() throws IOException {
                    PipedInputStream clientIn = new PipedInputStream(65536);
                    PipedInputStream serverIn = new PipedInputStream(65536);
                    Socket client = new LocalSocket(clientIn, new PipedOutputStream(serverIn));
                    Socket server = new LocalSocket(serverIn, new PipedOutputStream(clientIn));
                    Thread thread = new Thread(() -> {
                        try (Socket s = server; DataOutputStream out = new DataOutputStream(s.getOutputStream())) {
                            sk.upjs.kopr.file_copy.TransferProtocol.writeManifest(out,
                                    new sk.upjs.kopr.file_copy.Manifest(java.util.List.of(
                                            new sk.upjs.kopr.file_copy.ManifestEntry("../outside", 0, 0))));
                        } catch (IOException e) { throw new RuntimeException(e); }
                    });
                    thread.setDaemon(true);
                    thread.start();
                    return client;
                }
            };
            failed = false;
            try { untrusted.run(); } catch (RuntimeException e) { failed = true; }
            check(failed && !Files.exists(temp.resolve("outside")), "invalid destination path must fail");
            Path multiSrc = Files.createDirectory(temp.resolve("multi-source"));
            Path multiDst = Files.createDirectory(temp.resolve("multi-destination"));
            for (int i = 0; i < 5; i++) Files.write(multiSrc.resolve("file-" + i), new byte[100000 + i]);
            java.util.Map<String, DirectoryReceiveTask.FileState> multiple = new java.util.concurrent.ConcurrentHashMap<>();
            DirectoryReceiveTask multi = receiver(multiSrc, multiDst);
            multi.setListener(new DirectoryReceiveTask.Listener() {
                @Override public void onProgress(String file, long completed, long total) { }
                @Override public void onFileState(String file, DirectoryReceiveTask.FileState state) { multiple.put(file, state); }
            });
            multi.run();
            check(multiple.size() == 5 && multiple.values().stream().allMatch(s -> s == DirectoryReceiveTask.FileState.COMPLETE), "concurrent file states");
            for (int i = 0; i < 5; i++) check(Files.mismatch(multiSrc.resolve("file-" + i), multiDst.resolve("file-" + i)) == -1, "concurrent file content");
            Files.write(multiDst.resolve("file-0"), new byte[100000]);
            Files.write(multiSrc.resolve("file-0"), new byte[]{1, 2, 3});
            multiple.clear();
            DirectoryReceiveTask conflicting = receiver(multiSrc, multiDst);
            conflicting.setListener(new DirectoryReceiveTask.Listener() {
                @Override public void onProgress(String file, long completed, long total) { }
                @Override public void onFileState(String file, DirectoryReceiveTask.FileState state) { multiple.put(file, state); }
            });
            boolean conflictFailed = false;
            try { conflicting.run(); } catch (RuntimeException e) { conflictFailed = true; }
            check(conflictFailed, "conflict still fails");
            check(multiple.get("file-0") == DirectoryReceiveTask.FileState.FAILED, "conflict file is marked failed");
            System.out.println("PASS: file list, states, concurrent files, overall progress, resume, conflicts and invalid paths");
        } finally {
            try (var files = Files.walk(temp)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
}
