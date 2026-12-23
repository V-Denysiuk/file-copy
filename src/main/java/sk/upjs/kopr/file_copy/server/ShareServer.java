package sk.upjs.kopr.file_copy.server;

import sk.upjs.kopr.file_copy.SecureConnection;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.Socket;
import java.net.InetAddress;
import java.util.Set;
import java.util.concurrent.*;

public final class ShareServer implements Closeable {
    private final SSLServerSocket server;
    private final File folder;
    private final SecureConnection.ServerIdentity identity;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 40, 60, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "file-copy-client");
                thread.setDaemon(true);
                return thread;
            });
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public ShareServer(File folder, int port) throws IOException {
        this(folder, port, null);
    }

    public ShareServer(File folder, int port, InetAddress bindAddress) throws IOException {
        if (!folder.isDirectory() || !folder.canRead()) throw new IOException("Folder is unavailable or unreadable");
        this.folder = folder;
        this.identity = SecureConnection.createServerIdentity();
        this.server = (SSLServerSocket) identity.context().getServerSocketFactory().createServerSocket(port, 50, bindAddress);
        this.server.setEnabledProtocols(new String[]{"TLSv1.3"});
    }

    public String connectionCode() { return identity.connectionCode(); }

    public int port() { return server.getLocalPort(); }

    public void run() throws IOException {
        try {
            while (!closed) {
                SSLSocket socket = (SSLSocket) server.accept();
                synchronized (this) {
                    if (closed) { socket.close(); break; }
                    clients.add(socket);
                    try { workers.execute(() -> serve(socket)); }
                    catch (RejectedExecutionException ex) { clients.remove(socket); socket.close(); }
                }
            }
        } catch (IOException e) {
            if (!closed) throw e;
        } finally { close(); }
    }

    private void serve(SSLSocket socket) {
        try (socket) {
            if (SecureConnection.authenticate(socket, identity)) new DirectorySendTask(folder, socket).run();
        } catch (IOException ignored) {
        } finally { clients.remove(socket); }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { server.close(); } catch (IOException ignored) { }
        for (Socket socket : clients) try { socket.close(); } catch (IOException ignored) { }
        workers.shutdownNow();
    }
}
