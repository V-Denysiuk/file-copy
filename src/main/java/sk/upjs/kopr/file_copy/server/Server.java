package sk.upjs.kopr.file_copy.server;

import java.io.File;
import java.io.IOException;
public class Server {
    public static final int SERVER_PORT = 5002;

    public static void main(String[] args) throws IOException {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: Server <folder> [port]");
            return;
        }
        int port = SERVER_PORT;
        if (args.length == 2) {
            try {
                port = Integer.parseInt(args[1]);
                if (port < 1 || port > 65535) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                System.err.println("Port must be between 1 and 65535");
                return;
            }
        }
        File folder = new File(args[0]);
        try (ShareServer server = new ShareServer(folder, port)) {
            System.out.println("Sharing directory: " + folder.getAbsolutePath());
            System.out.println("Port: " + port);
            System.out.println("Connection code (keep private): " + server.connectionCode());
            server.run();
        }
    }
}
