package sk.upjs.kopr.file_copy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import sk.upjs.kopr.file_copy.client.DirectoryReceiveTask;
import sk.upjs.kopr.file_copy.server.ShareServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfSystemProperty(named = "filecopy.networkTest", matches = "true")
class LocalhostIntegrationTest {
    @Test
    @Timeout(value = 45, unit = TimeUnit.SECONDS)
    void tlsCopyAndWrongCode(@TempDir Path temp) throws Exception {
        Path source = Files.createDirectory(temp.resolve("source"));
        Path destination = Files.createDirectory(temp.resolve("destination"));
        Path rejected = Files.createDirectory(temp.resolve("rejected"));
        Files.createDirectories(source.resolve("empty/nested"));
        Files.createFile(source.resolve("empty-file"));
        byte[] content = new byte[250_000];
        new java.util.Random(1).nextBytes(content);
        Files.write(source.resolve("data.bin"), content);
        Files.write(destination.resolve("data.bin"), Arrays.copyOf(content, 10_000));
        try (ShareServer server = new ShareServer(source.toFile(), 0, java.net.InetAddress.getByName("127.0.0.1"))) {
            java.util.concurrent.atomic.AtomicReference<Throwable> serverFailure = new java.util.concurrent.atomic.AtomicReference<>();
            Thread serverThread = new Thread(() -> {
                try { server.run(); }
                catch (Throwable ex) { serverFailure.set(ex); }
            }, "localhost-test-server");
            serverThread.setDaemon(true);
            serverThread.start();
            try {
                String code = server.connectionCode();
                byte[] wrong = Base64.getUrlDecoder().decode(code.substring(4));
                wrong[wrong.length - 1] ^= 1;
                String wrongCode = "FC1-" + Base64.getUrlEncoder().withoutPadding().encodeToString(wrong);
                DirectoryReceiveTask rejectedTask = new DirectoryReceiveTask(rejected.toFile(), "127.0.0.1", server.port(), 2,
                        SecureConnection.parseCode(wrongCode));
                assertThrows(RuntimeException.class, rejectedTask::run);
                try (var files = Files.list(rejected)) { assertEquals(0, files.count()); }
                DirectoryReceiveTask task = new DirectoryReceiveTask(destination.toFile(), "127.0.0.1", server.port(), 2,
                        SecureConnection.parseCode(code));
                task.run();
                assertArrayEquals(content, Files.readAllBytes(destination.resolve("data.bin")));
                assertTrue(Files.isDirectory(destination.resolve("empty/nested")));
                assertEquals(0, Files.size(destination.resolve("empty-file")));
            } finally {
                server.close();
                serverThread.join(5000);
                assertFalse(serverThread.isAlive(), "server did not stop");
                assertNull(serverFailure.get(), "server failed unexpectedly");
            }
        }
    }
}
