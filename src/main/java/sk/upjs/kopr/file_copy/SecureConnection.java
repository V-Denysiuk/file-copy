package sk.upjs.kopr.file_copy;

import javax.net.ssl.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
public final class SecureConnection {
    private static final String PREFIX = "FC1-";
    private static final int PART_LENGTH = 32;
    private static final SecureRandom RANDOM = new SecureRandom();
    private SecureConnection() { }

    public static final class ServerIdentity {
        private final SSLContext context;
        private final byte[] token;
        private final String connectionCode;
        private ServerIdentity(SSLContext context, byte[] token, String connectionCode) {
            this.context = context; this.token = token; this.connectionCode = connectionCode;
        }
        public SSLContext context() { return context; }
        public String connectionCode() { return connectionCode; }
        public boolean accepts(byte[] candidate) { return MessageDigest.isEqual(token, candidate); }
    }

    public static final class ClientAccess {
        private final SSLContext context;
        private final byte[] token;
        private ClientAccess(SSLContext context, byte[] token) { this.context = context; this.token = token; }
        public SSLSocket connect(String host, int port) throws IOException {
            return connect(host, port, socket -> { }, socket -> { });
        }
        public SSLSocket connect(String host, int port, java.util.function.Consumer<Socket> onOpen,
                                 java.util.function.Consumer<Socket> onClose) throws IOException {
            Socket raw = new Socket();
            try {
                onOpen.accept(raw);
                raw.connect(new InetSocketAddress(host, port), 10000);
                return wrap(raw, host, port);
            } catch (IOException | RuntimeException e) {
                try { raw.close(); } catch (IOException ignored) { }
                throw e;
            } finally {
                onClose.accept(raw);
            }
        }
        SSLSocket wrap(Socket raw, String host, int port) throws IOException {
            try {
                SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(raw, host, port, true);
                socket.setEnabledProtocols(new String[]{"TLSv1.3"});
                socket.setSoTimeout(60000);
                socket.startHandshake();
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                DataInputStream in = new DataInputStream(socket.getInputStream());
                out.write(token); out.flush();
                if (!in.readBoolean()) throw new IOException("Connection code was rejected");
                return socket;
            } catch (IOException | RuntimeException e) {
                try { raw.close(); } catch (IOException ignored) { }
                throw e;
            }
        }
    }

    public static boolean authenticate(SSLSocket socket, ServerIdentity identity) throws IOException {
        socket.setSoTimeout(60000);
        socket.startHandshake();
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        byte[] token = new byte[PART_LENGTH];
        in.readFully(token);
        boolean accepted = identity.accepts(token);
        out.writeBoolean(accepted);
        out.flush();
        return accepted;
    }

    public static ClientAccess parseCode(String code) throws IOException {
        if (code == null || !code.trim().startsWith(PREFIX)) throw new IOException("Invalid connection code");
        final byte[] data;
        try { data = Base64.getUrlDecoder().decode(code.trim().substring(PREFIX.length())); }
        catch (IllegalArgumentException ex) { throw new IOException("Invalid connection code", ex); }
        if (data.length != 2 * PART_LENGTH) throw new IOException("Invalid connection code");
        byte[] pin = Arrays.copyOfRange(data, 0, PART_LENGTH);
        byte[] token = Arrays.copyOfRange(data, PART_LENGTH, data.length);
        X509TrustManager trust = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Client certificate authentication is not supported");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Server certificate missing");
                chain[0].checkValidity();
                try {
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(pin, actual)) throw new CertificateException("Server certificate does not match the connection code");
                } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
        };
        try {
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[]{trust}, RANDOM);
            return new ClientAccess(context, token);
        } catch (GeneralSecurityException ex) { throw new IOException("Could not initialize TLS", ex); }
    }

    public static ServerIdentity createServerIdentity() throws IOException {
        byte[] passwordBytes = new byte[32]; RANDOM.nextBytes(passwordBytes);
        char[] password = Base64.getUrlEncoder().withoutPadding().encodeToString(passwordBytes).toCharArray();
        byte[] token = new byte[PART_LENGTH]; RANDOM.nextBytes(token);
        Path directory = Files.createTempDirectory("file-copy-identity-");
        Path store = directory.resolve("identity.p12");
        try {
            String suffix = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win") ? ".exe" : "";
            Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool" + suffix);
            ProcessBuilder builder = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "file-copy",
                    "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
                    "-validity", "2", "-dname", "CN=File Copy", "-storetype", "PKCS12",
                    "-keystore", store.toString(), "-storepass:env", "FILE_COPY_KEYSTORE_PASSWORD",
                    "-keypass:env", "FILE_COPY_KEYSTORE_PASSWORD", "-noprompt");
            builder.environment().put("FILE_COPY_KEYSTORE_PASSWORD", new String(password));
            builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            Process process = builder.start();
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new IOException("Certificate generation timed out");
                }
                if (process.exitValue() != 0) throw new IOException("Could not generate a temporary certificate with keytool");
            } catch (InterruptedException ex) {
                process.destroyForcibly(); Thread.currentThread().interrupt();
                throw new IOException("Certificate generation was interrupted", ex);
            }
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            try (InputStream input = Files.newInputStream(store)) { keyStore.load(input, password); }
            X509Certificate certificate = (X509Certificate) keyStore.getCertificate("file-copy");
            if (certificate == null) throw new IOException("Temporary certificate is missing");
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            byte[] combined = new byte[2 * PART_LENGTH];
            System.arraycopy(fingerprint, 0, combined, 0, PART_LENGTH);
            System.arraycopy(token, 0, combined, PART_LENGTH, PART_LENGTH);
            KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keyStore, password);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(managers.getKeyManagers(), null, RANDOM);
            return new ServerIdentity(context, token, PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(combined));
        } catch (GeneralSecurityException ex) { throw new IOException("Could not create secure sharing identity", ex); }
        finally {
            Arrays.fill(password, '\0');
            Arrays.fill(passwordBytes, (byte) 0);
            Files.deleteIfExists(store);
            Files.deleteIfExists(directory);
        }
    }
}
