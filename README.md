# File Copy

A JavaFX desktop application for copying folders between computers over a network. Multiple files can be transferred concurrently, and partial files can be resumed after their existing content is verified against the source.

## Project background

This university project was developed from a starter implementation provided by the instructor. The initial code included a Java socket server, single-file transfer requests, file metadata handling and a basic transfer test.

Subsequent development extended the project with folder transfers, a JavaFX desktop interface, encrypted connections, transfer progress and cancellation, additional tests, and packaged desktop applications.

## Requirements

- JDK 21 or later with the `keytool` utility (tested with JDK 23)
- Maven 3.9
- Internet access for the first download of Maven dependencies

## Run

From the project directory:

```bash
mvn javafx:run
```

## Windows application

The Windows x64 application is built by the **Build Windows app** GitHub Actions workflow. After a successful run, the **FileCopy-Windows-x64** artifact can be downloaded from the workflow run. Extract the archive and run `FileCopy.exe` from the extracted folder. The entire folder is required; Java and Maven do not need to be installed separately. The application is not code-signed.

## Transfer a folder

1. In **Share**, select a source folder and start sharing. A temporary certificate and connection code are generated for the session.
2. Provide the sharing computer's IP address, port and connection code to the receiving computer. The code must be transmitted through a private, trusted channel.
3. In **Receive**, enter the address, port and connection code, select a destination folder and start the transfer.
4. Stop sharing after the transfer. A new connection code is generated when sharing is started again.

The connection uses TLS 1.3. The server certificate is checked against the fingerprint in the connection code. Anyone with the code can access the shared folder while sharing is active; a substituted code can be used to impersonate the sender.

For a test on one computer, enter `localhost` as the server address and use separate source and destination folders. For transfers between computers, network reachability and firewall settings must permit the connection.

A transfer can be stopped with **Cancel transfer**. Partial files remain in the destination and can be resumed if their existing content still matches the source. When an existing file conflicts with the source, it can be moved or renamed, or another destination can be selected. Other files may already have been copied.

This version uses a protocol that is incompatible with earlier versions. Both computers must use a compatible version. Symbolic links, special filesystem objects and macOS Finder metadata files named `.DS_Store` are not copied. The receiving side rejects path components containing a colon or backslash.

## Tests

```bash
mvn test
```

The automated tests use in-memory streams and temporary folders to check authentication, certificate mismatches, transfers, empty files and folders, resume, cancellation, conflicts, progress, file states and invalid paths. They do not replace testing actual network connections between different operating systems.

The additional loopback integration test opens a real TCP port on the local computer:

```bash
mvn -Dfilecopy.networkTest=true -Dtest=LocalhostIntegrationTest test
```
