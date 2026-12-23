package sk.upjs.kopr.file_copy.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sk.upjs.kopr.file_copy.Manifest;
import sk.upjs.kopr.file_copy.ManifestEntry;
import sk.upjs.kopr.file_copy.SecureConnection;
import sk.upjs.kopr.file_copy.TransferProtocol;
import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class TransferBehaviorTest {
    private static final class PipeSocket extends Socket {
        final InputStream input;
        final OutputStream output;
        PipeSocket(InputStream input, OutputStream output) { this.input = input; this.output = output; }
        @Override public InputStream getInputStream() { return input; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public synchronized void close() throws IOException {
            try { output.close(); } finally { input.close(); }
        }
    }

    @FunctionalInterface interface Reply { void handle(DataInputStream in, DataOutputStream out) throws Exception; }

    private static DirectoryReceiveTask receiver(Path destination, Manifest manifest, Reply reply) throws IOException {
        String code = "FC1-" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]);
        return new DirectoryReceiveTask(destination.toFile(), "in-memory", 1, 2, SecureConnection.parseCode(code)) {
            @Override protected Socket connect() throws IOException {
                PipedInputStream clientIn = new PipedInputStream(65536);
                PipedInputStream serverIn = new PipedInputStream(65536);
                Socket client = new PipeSocket(clientIn, new PipedOutputStream(serverIn));
                Socket server = new PipeSocket(serverIn, new PipedOutputStream(clientIn));
                Thread thread = new Thread(() -> {
                    try (server; DataOutputStream out = new DataOutputStream(server.getOutputStream());
                         DataInputStream in = new DataInputStream(server.getInputStream())) {
                        TransferProtocol.writeManifest(out, manifest);
                        reply.handle(in, out);
                    } catch (Exception ignored) { }
                });
                thread.setDaemon(true);
                thread.start();
                return client;
            }
        };
    }

    private static String readRequest(DataInputStream in) throws IOException {
        String name = in.readUTF();
        in.readLong(); in.readLong(); in.readLong(); in.readUTF();
        return name;
    }

    @Test void emptyFileMustBeCheckedBeforeCreation(@TempDir Path temp) throws Exception {
        Manifest manifest = new Manifest(List.of(new ManifestEntry("empty.txt", 0, 1)));
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> {
            readRequest(in);
            out.writeBoolean(false); out.writeUTF("Source file changed"); out.flush();
        });
        assertThrows(RuntimeException.class, task::run);
        assertFalse(Files.exists(temp.resolve("empty.txt")));
    }

    @Test void failedWorkerClosesOtherConnections(@TempDir Path temp) throws Exception {
        Manifest manifest = new Manifest(List.of(new ManifestEntry("a", 1, 1), new ManifestEntry("b", 1, 1)));
        CountDownLatch requests = new CountDownLatch(2);
        CountDownLatch blockedPeerClosed = new CountDownLatch(1);
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> {
            String file = readRequest(in);
            requests.countDown();
            if (!requests.await(4, TimeUnit.SECONDS)) throw new IOException("workers did not start");
            if (file.equals("a")) {
                out.writeBoolean(false); out.writeUTF("Test failure"); out.flush();
            } else {
                try { while (in.read() != -1) { } }
                finally { blockedPeerClosed.countDown(); }
            }
        });
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertThrows(RuntimeException.class, task::run));
        assertTrue(blockedPeerClosed.await(3, TimeUnit.SECONDS), "other connection should be closed");
        assertFalse(Files.exists(temp.resolve("a")));
        assertFalse(Files.exists(temp.resolve("b")));
    }
    @Test void cancellingBeforeStartDoesNotCreateFiles(@TempDir Path temp) throws Exception {
        Manifest manifest = new Manifest(List.of(new ManifestEntry("file", 1, 1)));
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> { });
        task.cancel();
        assertThrows(java.util.concurrent.CancellationException.class, task::run);
        assertFalse(Files.exists(temp.resolve("file")));
    }

    @Test void cancellingDuringReceiveClosesConnectionAndKeepsPartialFile(@TempDir Path temp) throws Exception {
        Manifest manifest = new Manifest(List.of(new ManifestEntry("file", 100, 1)));
        CountDownLatch transferred = new CountDownLatch(1);
        CountDownLatch peerClosed = new CountDownLatch(1);
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> {
            readRequest(in);
            out.writeBoolean(true); out.write(new byte[]{1, 2, 3}); out.flush();
            try { while (in.read() != -1) { } }
            finally { peerClosed.countDown(); }
        });
        task.setListener((file, completed, total) -> { if (completed > 0) transferred.countDown(); });
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(task);
            assertTrue(transferred.await(4, TimeUnit.SECONDS), "transfer did not start");
            task.cancel();
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertInstanceOf(java.util.concurrent.CancellationException.class, error.getCause());
            assertTrue(peerClosed.await(3, TimeUnit.SECONDS), "connection did not close");
            assertEquals(3, Files.size(temp.resolve("file")));
        } finally { executor.shutdownNow(); }
    }

    @Test void cancellingWhileWaitingForManifestClosesConnection(@TempDir Path temp) throws Exception {
        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch peerClosed = new CountDownLatch(1);
        String code = "FC1-" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]);
        DirectoryReceiveTask task = new DirectoryReceiveTask(temp.toFile(), "in-memory", 1, 1, SecureConnection.parseCode(code)) {
            @Override protected Socket connect() throws IOException {
                PipedInputStream clientIn = new PipedInputStream(65536);
                PipedInputStream serverIn = new PipedInputStream(65536);
                Socket client = new PipeSocket(clientIn, new PipedOutputStream(serverIn));
                Socket server = new PipeSocket(serverIn, new PipedOutputStream(clientIn));
                Thread peer = new Thread(() -> {
                    try (server) { while (server.getInputStream().read() != -1) { } }
                    catch (IOException ignored) { }
                    finally { peerClosed.countDown(); }
                });
                peer.setDaemon(true); peer.start();
                connected.countDown();
                return client;
            }
        };
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(task);
            assertTrue(connected.await(4, TimeUnit.SECONDS));
            task.cancel();
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertInstanceOf(java.util.concurrent.CancellationException.class, error.getCause());
            assertTrue(peerClosed.await(3, TimeUnit.SECONDS));
        } finally { executor.shutdownNow(); }
    }

    @Test void fileConflictIdentifiesExistingFileAndDoesNotOverwriteIt(@TempDir Path temp) throws Exception {
        Files.write(temp.resolve("report.txt"), new byte[]{9, 8});
        Manifest manifest = new Manifest(List.of(new ManifestEntry("report.txt", 4, 1)));
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> {
            readRequest(in);
            out.writeBoolean(false); out.writeUTF(TransferProtocol.EXISTING_FILE_CONFLICT); out.flush();
        });
        RuntimeException error = assertThrows(RuntimeException.class, task::run);
        Throwable current = error;
        while (current != null && !(current instanceof DirectoryReceiveTask.FileConflictException)) current = current.getCause();
        var conflict = assertInstanceOf(DirectoryReceiveTask.FileConflictException.class, current);
        assertEquals("report.txt", conflict.file());
        assertArrayEquals(new byte[]{9, 8}, Files.readAllBytes(temp.resolve("report.txt")));
    }

    @Test void oversizedExistingFileIsReported(@TempDir Path temp) throws Exception {
        Files.write(temp.resolve("large.txt"), new byte[]{1, 2, 3});
        Manifest manifest = new Manifest(List.of(new ManifestEntry("large.txt", 1, 1)));
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> { });
        RuntimeException error = assertThrows(RuntimeException.class, task::run);
        var conflict = assertInstanceOf(DirectoryReceiveTask.FileConflictException.class, error.getCause());
        assertEquals("large.txt", conflict.file());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(temp.resolve("large.txt")));
    }

    @Test void legacySenderFinderMetadataIsIgnored(@TempDir Path temp) throws Exception {
        Files.write(temp.resolve(".DS_Store"), new byte[]{9});
        Manifest manifest = new Manifest(List.of(new ManifestEntry(".DS_Store", 0, 1)));
        DirectoryReceiveTask task = receiver(temp, manifest, (in, out) -> { });
        task.run();
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(temp.resolve(".DS_Store")));
    }

}
