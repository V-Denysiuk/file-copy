package sk.upjs.kopr.file_copy.client;

import sk.upjs.kopr.file_copy.Manifest;
import sk.upjs.kopr.file_copy.ManifestEntry;
import sk.upjs.kopr.file_copy.TransferProtocol;
import sk.upjs.kopr.file_copy.SecureConnection;

import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Objects;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public class DirectoryReceiveTask implements Runnable {

    public enum FileState { CHECKING, RECEIVING, VERIFYING, COMPLETE, FAILED, CANCELLED }

    public static final class FileConflictException extends IOException {
        private final String file;
        public FileConflictException(String file, String reason) { super(reason + ": " + file); this.file = file; }
        public String file() { return file; }
    }

    public interface Listener {
        void onProgress(String file, long completed, long total);
        default void onOverallProgress(long completedBytes, long totalBytes, int verifiedFiles, int totalFiles) {}
        default void onFiles(java.util.List<String> files) {}
        default void onFileMetadata(java.util.List<ManifestEntry> files) {}
        default void onFileState(String file, FileState state) {}
    }

    private Listener listener = (file, completed, total) -> {};

    public void setListener(Listener listener) {
        this.listener = Objects.requireNonNull(listener);
    }

    private final File destDir;
    private final String host;
    private final int port;
    private final int parallelSockets;
    private final SecureConnection.ClientAccess access;
    private final ActiveConnections connections = new ActiveConnections();
    private final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile Thread runner;

    public DirectoryReceiveTask(File destDir, String host, int port, int parallelSockets, SecureConnection.ClientAccess access) {
        this.destDir = Objects.requireNonNull(destDir);
        this.access = Objects.requireNonNull(access);
        this.host = host;
        this.port = port;
        this.parallelSockets = Math.max(1, parallelSockets);
    }

    public boolean isCancelled() { return cancelled.get(); }

    public void cancel() {
        cancelled.set(true);
        Thread running = runner;
        if (running != null) running.interrupt();
        connections.closeAll();
    }

    @Override
    public void run() {
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("Transfer can only run once");
        runner = Thread.currentThread();
        try {
            connections.ensureRunning();
            Manifest received = fetchManifest();
            Manifest manifest = new Manifest(received.entries.stream()
                    .filter(entry -> entry == null || entry.directory || entry.relativePath == null
                            || !(entry.relativePath.equals(".DS_Store") || entry.relativePath.endsWith("/.DS_Store")))
                    .toList());
            connections.ensureRunning();

            Path destination = destDir.toPath().toRealPath();
            if (!Files.isDirectory(destination)) throw new IOException("Destination is not a directory");
            java.util.List<ManifestEntry> pending = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            long totalBytes = 0;
            int totalFiles = 0;
            for (ManifestEntry entry : manifest.entries) {
                connections.ensureRunning();
                if (entry == null || entry.relativePath == null || entry.size < 0 || !seen.add(entry.relativePath))
                    throw new IOException("Invalid or duplicate manifest entry");
                if (!entry.directory) {
                    totalBytes = Math.addExact(totalBytes, entry.size);
                    totalFiles = Math.addExact(totalFiles, 1);
                }
            }
            java.util.List<String> fileNames = manifest.entries.stream()
                    .filter(entry -> !entry.directory).map(entry -> entry.relativePath)
                    .collect(Collectors.toUnmodifiableList());
            listener.onFiles(fileNames);
            listener.onFileMetadata(manifest.entries.stream().filter(entry -> !entry.directory).toList());
            TransferProgress overall = new TransferProgress(totalBytes, totalFiles);
            overall.report();
            for (ManifestEntry entry : manifest.entries) {
                try {
                    connections.ensureRunning();
                    Path target = resolveTarget(destination, entry.relativePath, entry.directory);
                    if (!entry.directory) {
                        validateExistingFile(entry, target);
                        pending.add(entry);
                    }
                } catch (IOException | RuntimeException ex) {
                    if (!entry.directory) listener.onFileState(entry.relativePath, cancelled.get() ? FileState.CANCELLED : FileState.FAILED);
                    throw ex;
                }
            }
            if (pending.isEmpty()) return;
            BlockingQueue<ManifestEntry> queue = new LinkedBlockingQueue<>(pending);
            int workerCount = Math.min(parallelSockets, pending.size());
            ExecutorService pool = Executors.newFixedThreadPool(workerCount, runnable -> {
                Thread thread = new Thread(runnable, "file-copy-receiver");
                thread.setDaemon(true);
                return thread;
            });
            CompletionService<Void> completed = new ExecutorCompletionService<>(pool);
            try {
                for (int i = 0; i < workerCount; i++) {
                    completed.submit(() -> { new Worker(queue, destination, overall, connections).run(); return null; });
                }
                pool.shutdown();
                for (int i = 0; i < workerCount; i++) completed.take().get();
            } finally {
                connections.closeAll();
                pool.shutdownNow();
                connections.awaitClosed();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (cancelled.get()) throw new CancellationException("Transfer cancelled");
            throw new RuntimeException("Directory copy interrupted", e);
        } catch (Exception e) {
            if (cancelled.get()) throw new CancellationException("Transfer cancelled");
            throw new RuntimeException("Directory copy failed", e);
        } finally {
            connections.closeAll();
            connections.awaitClosed();
            runner = null;
        }
    }

    private final class TransferProgress {
        private final long totalBytes;
        private final int totalFiles;
        private final java.util.Map<String, Long> bytesByFile = new java.util.HashMap<>();
        private final Set<String> verified = new HashSet<>();
        private long completedBytes;

        TransferProgress(long totalBytes, int totalFiles) {
            this.totalBytes = totalBytes;
            this.totalFiles = totalFiles;
        }

        synchronized void report() {
            listener.onOverallProgress(completedBytes, totalBytes, verified.size(), totalFiles);
        }

        synchronized void update(ManifestEntry entry, long bytes, boolean complete) {
            long previous = bytesByFile.getOrDefault(entry.relativePath, 0L);
            if (bytes < previous || bytes > entry.size) throw new IllegalStateException("Invalid transfer progress");
            completedBytes = Math.addExact(completedBytes, bytes - previous);
            bytesByFile.put(entry.relativePath, bytes);
            if (complete) verified.add(entry.relativePath);
            report();
        }
    }

    private void validateExistingFile(ManifestEntry entry, Path target) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            throw new FileConflictException(entry.relativePath, "Destination is not a regular file");
        if (Files.size(target) > entry.size)
            throw new FileConflictException(entry.relativePath, "Existing file is larger than source");
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private record PrefixDigests(MessageDigest full, String prefix) { }

    private PrefixDigests existingDigests(Path file, long length) throws IOException {
        MessageDigest full = digest();
        MessageDigest prefix = digest();
        if (length > 0) {
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                long left = length;
                while (left > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer interrupted");
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (count < 0) throw new EOFException("Existing file changed while checking it");
                    full.update(buffer, 0, count);
                    prefix.update(buffer, 0, count);
                    left -= count;
                }
            }
        }
        return new PrefixDigests(full, HexFormat.of().formatHex(prefix.digest()));
    }

    private static final class ActiveConnections {
        private final Set<Socket> sockets = new HashSet<>();
        private boolean stopped;

        synchronized boolean register(Socket socket) {
            if (stopped) return false;
            sockets.add(socket);
            return true;
        }

        synchronized void remove(Socket socket) {
            sockets.remove(socket);
            notifyAll();
        }

        synchronized void ensureRunning() throws IOException {
            if (stopped || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Transfer interrupted");
        }

        void closeAll() {
            java.util.List<Socket> closing;
            synchronized (this) {
                stopped = true;
                closing = new ArrayList<>(sockets);
            }
            for (Socket socket : closing) try { socket.close(); } catch (IOException ignored) { }
        }

        void awaitClosed() {
            boolean interrupted = false;
            synchronized (this) {
                while (!sockets.isEmpty()) {
                    try { wait(); }
                    catch (InterruptedException ex) { interrupted = true; }
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private Path resolveTarget(Path root, String relative, boolean directory) throws IOException {
        String[] parts = relative.split("/", -1);
        Path current = root;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0 || part.indexOf(':') >= 0)
                throw new IOException("Invalid path in manifest: " + relative);
            try { current = current.resolve(part); }
            catch (java.nio.file.InvalidPathException e) { throw new IOException("Invalid path in manifest", e); }
            boolean needsDirectory = directory || i < parts.length - 1;
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current)) throw new IOException("Symbolic link in destination: " + relative);
                if (needsDirectory && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Destination folder conflicts with a file: " + relative);
            } else if (needsDirectory) {
                Files.createDirectory(current);
            }
        }
        return current;
    }

    protected Socket connect() throws IOException {
        return access.connect(host, port, socket -> {
            if (!connections.register(socket)) throw new CancellationException("Transfer cancelled");
        }, connections::remove);
    }

    private Manifest fetchManifest() throws IOException {
        try (Socket socket = connect()) {
            if (!connections.register(socket)) throw new CancellationException("Transfer cancelled");
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
                return TransferProtocol.readManifest(in);
            } finally {
                connections.remove(socket);
            }
        }
    }

    private final class Worker implements Runnable {
        private final BlockingQueue<ManifestEntry> queue;
        private final Path destination;
        private final TransferProgress overall;
        private final ActiveConnections connections;

        Worker(BlockingQueue<ManifestEntry> queue, Path destination, TransferProgress overall, ActiveConnections connections) {
            this.queue = queue;
            this.destination = destination;
            this.overall = overall;
            this.connections = connections;
        }

        @Override public void run() {
            try (Socket socket = connect()) {
                if (!connections.register(socket)) throw new InterruptedIOException("Transfer interrupted");
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                     DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
                    TransferProtocol.readManifest(in);
                    ManifestEntry entry;
                    while ((entry = queue.poll()) != null) {
                        connections.ensureRunning();
                        listener.onFileState(entry.relativePath, FileState.CHECKING);
                        try {
                            receiveFile(entry, out, in);
                        } catch (IOException | RuntimeException ex) {
                            listener.onFileState(entry.relativePath, cancelled.get() ? FileState.CANCELLED : FileState.FAILED);
                            throw ex;
                        }
                    }
                } finally {
                    connections.remove(socket);
                }
            } catch (IOException e) {
                throw new RuntimeException("Connection interrupted", e);
            }
        }

        private void receiveFile(ManifestEntry entry, DataOutputStream out, DataInputStream in) throws IOException {
            Path target = resolveTarget(destination, entry.relativePath, false);
            validateExistingFile(entry, target);
            long existing = Files.exists(target, LinkOption.NOFOLLOW_LINKS) ? Files.size(target) : 0L;
            PrefixDigests hashes = existingDigests(target, existing);
            connections.ensureRunning();
            out.writeUTF(entry.relativePath);
            out.writeLong(existing);
            out.writeLong(entry.size);
            out.writeLong(entry.lastModified);
            out.writeUTF(hashes.prefix());
            out.flush();
            if (!in.readBoolean()) {
                String reason = in.readUTF();
                if (TransferProtocol.EXISTING_FILE_CONFLICT.equals(reason)) throw new FileConflictException(entry.relativePath, reason);
                throw new IOException(reason + ": " + entry.relativePath);
            }
            overall.update(entry, existing, false);
            long remaining = entry.size - existing;
            if (remaining > 0) listener.onFileState(entry.relativePath, FileState.RECEIVING);
            int lastReportedPct = -1;
            byte[] buffer = new byte[8192];
            try (RandomAccessFile file = new RandomAccessFile(target.toFile(), "rw")) {
                if (file.length() != existing) throw new IOException("Destination changed while checking: " + entry.relativePath);
                file.seek(existing);
                while (remaining > 0) {
                    connections.ensureRunning();
                    int count = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (count < 0) throw new EOFException("Unexpected EOF while receiving " + entry.relativePath);
                    connections.ensureRunning();
                    file.write(buffer, 0, count);
                    hashes.full().update(buffer, 0, count);
                    remaining -= count;
                    long bytes = entry.size - remaining;
                    int percent = (int) (bytes * 100.0 / entry.size);
                    if (percent != lastReportedPct) {
                        lastReportedPct = percent;
                        listener.onProgress(entry.relativePath, bytes, entry.size);
                        overall.update(entry, bytes, false);
                    }
                }
            }
            listener.onFileState(entry.relativePath, FileState.VERIFYING);
            boolean unchanged = in.readBoolean();
            String remoteHash = in.readUTF();
            if (!unchanged || !remoteHash.equals(HexFormat.of().formatHex(hashes.full().digest())))
                throw new IOException("File changed or verification failed: " + entry.relativePath);
            if (entry.size > 0) listener.onProgress(entry.relativePath, entry.size, entry.size);
            overall.update(entry, entry.size, true);
            listener.onFileState(entry.relativePath, FileState.COMPLETE);
        }
    }
}
