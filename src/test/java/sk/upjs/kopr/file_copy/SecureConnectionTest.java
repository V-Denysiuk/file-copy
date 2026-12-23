package sk.upjs.kopr.file_copy;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import sk.upjs.kopr.file_copy.client.DirectoryReceiveTask;
import sk.upjs.kopr.file_copy.server.DirectorySendTask;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.*;
import java.util.Base64;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class SecureConnectionTest {
    private static SecureConnection.ServerIdentity identity;
    @BeforeAll static void identity() throws Exception { identity = SecureConnection.createServerIdentity(); }

    private static final class WireSocket extends Socket {
        final InputStream in; final OutputStream out;
        private boolean closed;
        WireSocket(InputStream in, OutputStream out) { this.in = in; this.out = out; }
        @Override public boolean isConnected() { return true; }
        @Override public boolean isClosed() { return closed; }
        @Override public InputStream getInputStream() { return in; }
        @Override public OutputStream getOutputStream() { return out; }
        @Override public InetAddress getInetAddress() { return InetAddress.getLoopbackAddress(); }
        @Override public InetAddress getLocalAddress() { return InetAddress.getLoopbackAddress(); }
        @Override public int getPort() { return 443; }
        @Override public int getLocalPort() { return 443; }
        @Override public synchronized void setSoTimeout(int timeout) { }
        @Override public synchronized int getSoTimeout() { return 0; }
        @Override public synchronized void close() throws IOException { closed = true; try { out.close(); } finally { in.close(); } }
    }

    private void handshake(String code, boolean accepted, String errorText) throws Exception {
        PipedInputStream clientIn = new PipedInputStream(65536);
        PipedInputStream serverIn = new PipedInputStream(65536);
        Socket clientRaw = new WireSocket(clientIn, new PipedOutputStream(serverIn));
        Socket serverRaw = new WireSocket(serverIn, new PipedOutputStream(clientIn));
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        Future<Boolean> server = executor.submit(() -> {
            try (SSLSocket socket = (SSLSocket) identity.context().getSocketFactory().createSocket(serverRaw, "localhost", 443, true)) {
                socket.setUseClientMode(false);
                socket.setEnabledProtocols(new String[]{"TLSv1.3"});
                boolean ok = SecureConnection.authenticate(socket, identity);
                if (ok) { socket.getOutputStream().write(42); socket.getOutputStream().flush(); }
                return ok;
            }
        });
        try {
            if (accepted) {
                try (SSLSocket client = SecureConnection.parseCode(code).wrap(clientRaw, "localhost", 443)) {
                    assertEquals("TLSv1.3", client.getSession().getProtocol());
                    assertEquals(42, client.getInputStream().read());
                }
                assertTrue(server.get(10, TimeUnit.SECONDS));
            } else {
                IOException error = assertThrows(IOException.class, () -> SecureConnection.parseCode(code).wrap(clientRaw, "localhost", 443));
                Throwable cause = error;
                boolean found = false;
                while (cause != null) {
                    if (cause.getMessage() != null && cause.getMessage().contains(errorText)) found = true;
                    cause = cause.getCause();
                }
                assertTrue(found, "Expected rejection reason: " + errorText);
                try { assertFalse(server.get(10, TimeUnit.SECONDS)); } catch (ExecutionException expected) { }
            }
        } finally {
            try { clientRaw.close(); } catch (IOException ignored) { }
            try { serverRaw.close(); } catch (IOException ignored) { }
            executor.shutdownNow();
        }
    }

    private String changedCode(int index) {
        byte[] bytes = Base64.getUrlDecoder().decode(identity.connectionCode().substring(4));
        bytes[index] ^= 1;
        return "FC1-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Test void transfersFolderThroughAuthenticatedTls(@TempDir Path temp) throws Exception {
        Path source = Files.createDirectory(temp.resolve("source"));
        Path destination = Files.createDirectory(temp.resolve("destination"));
        byte[] content = new byte[250000];
        new java.util.Random(1).nextBytes(content);
        Files.write(source.resolve("data.bin"), content);
        SecureConnection.ClientAccess access = SecureConnection.parseCode(identity.connectionCode());
        DirectoryReceiveTask task = new DirectoryReceiveTask(destination.toFile(), "in-memory", 1, 2, access) {
            @Override protected Socket connect() throws IOException {
                PipedInputStream clientIn = new PipedInputStream(65536);
                PipedInputStream serverIn = new PipedInputStream(65536);
                Socket clientRaw = new WireSocket(clientIn, new PipedOutputStream(serverIn));
                Socket serverRaw = new WireSocket(serverIn, new PipedOutputStream(clientIn));
                Thread server = new Thread(() -> {
                    try (SSLSocket socket = (SSLSocket) identity.context().getSocketFactory().createSocket(serverRaw, "localhost", 443, true)) {
                        socket.setUseClientMode(false);
                        socket.setEnabledProtocols(new String[]{"TLSv1.3"});
                        if (SecureConnection.authenticate(socket, identity)) new DirectorySendTask(source.toFile(), socket).run();
                    } catch (IOException e) { throw new RuntimeException(e); }
                });
                server.setDaemon(true);
                server.start();
                return access.wrap(clientRaw, "localhost", 443);
            }
        };
        task.run();
        assertArrayEquals(content, Files.readAllBytes(destination.resolve("data.bin")));
    }

    @Test void validCodeAuthenticatesAndEncrypts() throws Exception { handshake(identity.connectionCode(), true, ""); }
    @Test void wrongAccessTokenIsRejected() throws Exception { handshake(changedCode(63), false, "Connection code was rejected"); }
    @Test void wrongCertificatePinIsRejected() throws Exception { handshake(changedCode(0), false, "Server certificate does not match"); }
    @Test void invalidCodesAreRejected() {
        assertThrows(IOException.class, () -> SecureConnection.parseCode(""));
        assertThrows(IOException.class, () -> SecureConnection.parseCode("FC1-short"));
    }
}
