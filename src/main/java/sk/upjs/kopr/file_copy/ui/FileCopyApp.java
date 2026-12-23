package sk.upjs.kopr.file_copy.ui;

import javafx.application.Application;
import javafx.geometry.Pos;
import javafx.scene.text.TextAlignment;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;

import javafx.beans.property.SimpleStringProperty;
import javafx.scene.Group;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;
import sk.upjs.kopr.file_copy.client.DirectoryReceiveTask;
import sk.upjs.kopr.file_copy.SecureConnection;
import sk.upjs.kopr.file_copy.server.ShareServer;
import java.io.File;

public class FileCopyApp extends Application {
    private ShareServer shareServer;
    private Label label(String text, String style) {
        Label label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    @Override public void start(Stage stage) {
        Label brand = label("File Copy", "brand");
        brand.setGraphic(homeIcon());
        brand.setGraphicTextGap(10);
        Button home = navButton("Home", "home", true);
        Button receive = navButton("Receive", "receive", false);
        Button share = navButton("Share", "share", false);
        Button help = navButton("Help", "help", false);
        Label sidebarNote = label("", "sidebar-note");
        SimpleStringProperty selectedMode = new SimpleStringProperty("home");
        SimpleStringProperty receiveStatus = new SimpleStringProperty("Ready to receive");
        SimpleStringProperty shareStatus = new SimpleStringProperty("Not sharing");
        sidebarNote.textProperty().bind(Bindings.createStringBinding(
                () -> selectedMode.get().equals("share") ? shareStatus.get()
                        : selectedMode.get().equals("receive") ? receiveStatus.get()
                        : selectedMode.get().equals("help") ? "Connection help" : "Choose a mode",
                selectedMode, receiveStatus, shareStatus));
        javafx.scene.shape.Circle sidebarDot = new javafx.scene.shape.Circle(3);
        sidebarDot.fillProperty().bind(Bindings.createObjectBinding(() -> {
            if (selectedMode.get().equals("share") && shareStatus.get().equals("Sharing folder")) return Color.web("#75a278");
            if (selectedMode.get().equals("receive") && receiveStatus.get().equals("Receiving")) return Color.web("#6556d7");
            return Color.web("#aaa5ad");
        }, selectedMode, receiveStatus, shareStatus));
        sidebarNote.setGraphic(sidebarDot);
        sidebarNote.setGraphicTextGap(8);
        Label globalShare = label("Sharing active", "sidebar-note");
        globalShare.setGraphic(new javafx.scene.shape.Circle(3, Color.web("#75a278")));
        globalShare.setGraphicTextGap(8);
        globalShare.visibleProperty().bind(shareStatus.isEqualTo("Sharing folder").and(selectedMode.isNotEqualTo("share")));
        globalShare.managedProperty().bind(globalShare.visibleProperty());
        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);
        Separator sidebarDivider = new Separator();
        sidebarDivider.getStyleClass().add("sidebar-divider");
        VBox sidebar = new VBox(4, brand, home, receive, share, spacer, sidebarDivider, help, globalShare, sidebarNote);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(190);
        sidebar.setMinWidth(190);
        sidebar.setMaxWidth(190);

        Label heading = label("Receive folder", "heading");
        Label subtitle = label("From another computer, straight to your folder.", "subtitle");
        TextField host = new TextField(); host.setPromptText("Server address");
        TextField port = new TextField("5002"); port.setPrefColumnCount(5);
        VBox hostField = field("Server address", host);
        HBox connection = new HBox(12, hostField, field("Port", port));
        HBox.setHgrow(hostField, Priority.ALWAYS);
        PasswordField receiveCode = new PasswordField();
        receiveCode.setPromptText("Paste the connection code from Share");
        TextField destination = new TextField(); destination.setPromptText("Choose a destination folder");
        destination.setEditable(false);
        Button browse = new Button("Choose folder");
        browse.getStyleClass().add("secondary-button");
        browse.setOnAction(event -> {
            DirectoryChooser chooser = new DirectoryChooser();
            File selected = chooser.showDialog(stage);
            if (selected != null) destination.setText(selected.getAbsolutePath());
        });
        HBox destinationRow = new HBox(12, destination, browse);
        HBox.setHgrow(destination, Priority.ALWAYS);
        Spinner<Integer> connections = new Spinner<>(1, 32, 4);
        connections.setPrefWidth(100);
        connection.getChildren().add(field("Parallel connections", connections));
        Button start = new Button("Start receiving");
        start.getStyleClass().add("primary-button");
        VBox settings = new VBox(14, label("CONNECTION", "eyebrow"), connection, field("Connection code", receiveCode), field("Save to", destinationRow), start);
        settings.getStyleClass().add("settings");

        Label summaryHost = label("", "summary-value"); summaryHost.textProperty().bind(host.textProperty());
        Label summaryPort = label("", "summary-value"); summaryPort.textProperty().bind(port.textProperty());
        Label summaryDestination = label("", "summary-value"); summaryDestination.textProperty().bind(destination.textProperty());
        summaryDestination.setWrapText(true);
        Label summaryConnections = label("", "summary-value");
        summaryConnections.textProperty().bind(connections.valueProperty().asString());
        HBox summaryTop = new HBox(24, field("Address", summaryHost), field("Port", summaryPort),
                field("Connection code", label("••••••••", "summary-value")), field("Connections", summaryConnections));
        VBox receiveSummary = new VBox(12, label("CONNECTION", "eyebrow"), summaryTop, field("Destination", summaryDestination));
        receiveSummary.getStyleClass().add("settings");
        setShown(receiveSummary, false);

        Label cardTitle = label("Folder transfer", "card-title");
        Label cardText = label("Choose a server and destination to get started.", "card-subtitle");
        cardText.setWrapText(true);
        ProgressBar progress = new ProgressBar(0); progress.setMaxWidth(Double.MAX_VALUE);
        Label fileName = label("No files to show yet", "empty-title");
        fileName.setWrapText(true);
        Label fileStatus = label("The latest active file will appear here.", "empty-hint");
        Label overallStatus = label("Overall progress will appear here.", "card-subtitle");
        overallStatus.setWrapText(true);
        Label overallPercent = label("0%", "overall-percent");
        VBox cardDetails = new VBox(5, cardTitle, cardText);
        cardDetails.setMinWidth(0);
        HBox.setHgrow(cardDetails, Priority.ALWAYS);
        StackPane transferIcon = new StackPane(modeIcon(false));
        transferIcon.getStyleClass().add("transfer-icon");
        HBox cardHeading = new HBox(14, transferIcon, cardDetails, overallPercent);
        cardHeading.setAlignment(Pos.TOP_LEFT);
        Button cancelReceive = new Button("Cancel transfer");
        cancelReceive.getStyleClass().add("secondary-button");
        setShown(cancelReceive, false);
        VBox card = new VBox(12, cardHeading, progress, overallStatus, cancelReceive);
        card.getStyleClass().add("transfer-card");
        TableView<FileRow> fileTable = new TableView<>();
        fileTable.setPlaceholder(new Label("Files will appear here when the transfer starts."));
        fileTable.setPrefHeight(220);
        fileTable.setMinHeight(120);
        TableColumn<FileRow, String> nameColumn = new TableColumn<>("File");
        nameColumn.setCellValueFactory(cell -> cell.getValue().name);
        TableColumn<FileRow, String> sizeColumn = new TableColumn<>("Size");
        sizeColumn.setCellValueFactory(cell -> cell.getValue().size);
        TableColumn<FileRow, String> progressColumn = new TableColumn<>("Progress");
        progressColumn.setCellValueFactory(cell -> cell.getValue().progress);
        TableColumn<FileRow, String> statusColumn = new TableColumn<>("Status");
        statusColumn.setCellValueFactory(cell -> cell.getValue().status);
        fileTable.getColumns().add(nameColumn);
        fileTable.getColumns().add(sizeColumn);
        fileTable.getColumns().add(progressColumn);
        fileTable.getColumns().add(statusColumn);
        nameColumn.prefWidthProperty().bind(fileTable.widthProperty().subtract(4).multiply(0.44));
        sizeColumn.prefWidthProperty().bind(fileTable.widthProperty().subtract(4).multiply(0.14));
        progressColumn.prefWidthProperty().bind(fileTable.widthProperty().subtract(4).multiply(0.20));
        statusColumn.prefWidthProperty().bind(fileTable.widthProperty().subtract(4).multiply(0.22));
        progressColumn.setCellFactory(column -> new ProgressCell());
        statusColumn.setCellFactory(column -> new StatusCell());
        java.util.Map<String, FileRow> fileRows = new java.util.HashMap<>();
        VBox files = new VBox(8, label("Files", "section-title"), fileTable, fileName, fileStatus);
        files.getStyleClass().add("files");
        VBox receiveInfo = infoCard("How receiving works",
                "Enter the sharing computer’s IP address, port and connection code, then choose where to save the files.",
                "Computers can use the same local network or connect across networks when they can reach each other.");
        receiveInfo.getStyleClass().add("info-card");
        Hyperlink receiveHelp = new Hyperlink("How it works");
        receiveHelp.getStyleClass().add("help-link");
        receiveHelp.setOnAction(event -> setShown(receiveInfo, !receiveInfo.isVisible()));
        Region receiveHeaderSpace = new Region();
        HBox.setHgrow(receiveHeaderSpace, Priority.ALWAYS);
        HBox receiveHeader = new HBox(10, new VBox(6, label("FILE TRANSFER", "eyebrow"), heading, subtitle), receiveHeaderSpace, receiveHelp);
        receiveHeader.setAlignment(Pos.TOP_LEFT);
        VBox content = new VBox(16, receiveHeader, receiveInfo, settings, receiveSummary, card, files);
        content.getStyleClass().add("content");
        HBox.setHgrow(content, Priority.ALWAYS);
        start.setOnAction(event -> {
            String address = host.getText().trim();
            int portNumber;
            try {
                portNumber = Integer.parseInt(port.getText().trim());
                if (portNumber < 1 || portNumber > 65535) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                cardText.setText("Enter a valid port between 1 and 65535.");
                return;
            }
            if (address.isEmpty() || destination.getText().isBlank()) {
                cardText.setText("Enter the server address and choose a destination folder.");
                return;
            }
            SecureConnection.ClientAccess access;
            try { access = SecureConnection.parseCode(receiveCode.getText()); }
            catch (java.io.IOException ex) { cardText.setText("Enter a valid connection code from Share."); return; }
            DirectoryReceiveTask task = new DirectoryReceiveTask(new File(destination.getText()), address, portNumber, connections.getValue(), access);
            java.util.concurrent.atomic.AtomicBoolean acceptingUpdates = new java.util.concurrent.atomic.AtomicBoolean(true);
            task.setListener(new DirectoryReceiveTask.Listener() {
                @Override public void onProgress(String file, long completed, long total) {
                    Platform.runLater(() -> {
                        if (!acceptingUpdates.get()) return;
                        fileName.setText(file);
                        int percent = (int) (completed * 100.0 / total);
                        fileStatus.setText(String.format("%d%% of this file", percent));
                        FileRow row = fileRows.get(file);
                        if (row != null) row.progress.set(percent + "%");
                    });
                }
                @Override public void onFiles(java.util.List<String> files) {
                    Platform.runLater(() -> {
                        if (!acceptingUpdates.get()) return;
                        fileRows.clear();
                        fileTable.getItems().clear();
                        for (String file : files) {
                            FileRow row = new FileRow(file);
                            fileRows.put(file, row);
                            fileTable.getItems().add(row);
                        }
                    });
                }
                @Override public void onFileMetadata(java.util.List<sk.upjs.kopr.file_copy.ManifestEntry> files) {
                    Platform.runLater(() -> {
                        if (!acceptingUpdates.get()) return;
                        for (var file : files) {
                            FileRow row = fileRows.get(file.relativePath);
                            if (row != null) row.size.set(formatBytes(file.size));
                        }
                    });
                }
                @Override public void onFileState(String file, DirectoryReceiveTask.FileState state) {
                    Platform.runLater(() -> {
                        if (!acceptingUpdates.get()) return;
                        FileRow row = fileRows.get(file);
                        if (row == null) return;
                        switch (state) {
                            case CHECKING: row.status.set("Checking"); break;
                            case RECEIVING: row.status.set("Receiving"); break;
                            case VERIFYING: row.status.set("Verifying"); break;
                            case COMPLETE: row.status.set("Complete"); row.progress.set("100%"); break;
                            case FAILED: row.status.set("Failed"); break;
                            case CANCELLED: row.status.set("Cancelled"); break;
                        }
                    });
                }
                @Override public void onOverallProgress(long completed, long total, int verified, int count) {
                    Platform.runLater(() -> {
                        if (!acceptingUpdates.get()) return;
                        double fraction = total == 0 ? (verified == count ? 1.0 : 0.0) : (double) completed / total;
                        progress.setProgress(fraction);
                        overallPercent.setText((int) (fraction * 100) + "%");
                        overallStatus.setText(String.format("%d%% received · %s of %s · %d of %d files verified",
                                (int) (fraction * 100), formatBytes(completed), formatBytes(total), verified, count));
                    });
                }
            });
            cancelReceive.setDisable(false);
            setShown(cancelReceive, true);
            cancelReceive.setOnAction(cancelEvent -> {
                cancelReceive.setDisable(true);
                cardText.setText("Cancelling transfer…");
                receiveStatus.set("Cancelling");
                Thread cancellation = new Thread(task::cancel, "file-copy-cancel");
                cancellation.setDaemon(true);
                cancellation.start();
            });
            setShown(settings, false); setShown(receiveSummary, true); setShown(receiveInfo, false);
            start.setDisable(true); host.setDisable(true); port.setDisable(true); receiveCode.setDisable(true); browse.setDisable(true); connections.setDisable(true);
            fileRows.clear(); fileTable.getItems().clear();
            progress.setProgress(0); overallPercent.setText("0%"); overallStatus.setText("Preparing transfer…"); fileName.setText("Waiting for files…"); fileStatus.setText("");
            cardText.setText("Connecting and receiving files…"); receiveStatus.set("Receiving");
            Thread worker = new Thread(() -> {
                try {
                    task.run();
                    Platform.runLater(() -> { acceptingUpdates.set(false); cardText.setText("Transfer finished."); receiveStatus.set("Transfer finished"); });
                } catch (Exception ex) {
                    DirectoryReceiveTask.FileConflictException conflict = null;
                    Throwable cause = ex;
                    while (cause != null) {
                        if (cause instanceof DirectoryReceiveTask.FileConflictException found) conflict = found;
                        if (cause.getCause() == null) break;
                        cause = cause.getCause();
                    }
                    String message = cause == null || cause.getMessage() == null ? "Unknown error" : cause.getMessage();
                    DirectoryReceiveTask.FileConflictException foundConflict = conflict;
                    Platform.runLater(() -> {
                        acceptingUpdates.set(false);
                        if (task.isCancelled()) {
                            cardText.setText("Transfer cancelled. Partial files remain and can be resumed if they still match the source.");
                            receiveStatus.set("Cancelled");
                        } else if (foundConflict != null) {
                            cardText.setText("File conflict: " + foundConflict.file() + ". Move or rename the existing item, or choose another destination. Other files may already have been copied.");
                            receiveStatus.set("File conflict");
                        } else {
                            cardText.setText("Transfer failed: " + message);
                            receiveStatus.set("Transfer failed");
                        }
                        for (FileRow row : fileRows.values()) {
                            String status = row.status.get();
                            if (!status.equals("Complete") && !status.equals("Failed"))
                                row.status.set(task.isCancelled() ? "Cancelled" : "Not completed");
                        }
                    });
                } finally {
                    Platform.runLater(() -> { setShown(cancelReceive, false); cancelReceive.setOnAction(null); setShown(settings, true); setShown(receiveSummary, false); start.setDisable(false); host.setDisable(false); port.setDisable(false); receiveCode.setDisable(false); browse.setDisable(false); connections.setDisable(false); });
                }
            }, "folder-receive");
            worker.setDaemon(true);
            worker.start();
        });
        Label shareTitle = label("Share folder", "heading");
        Label shareSubtitle = label("Make a folder available to another computer.", "subtitle");
        TextField sharedFolder = new TextField();
        sharedFolder.setEditable(false);
        sharedFolder.setPromptText("Choose a folder to share");
        Button chooseShare = new Button("Choose folder");
        chooseShare.getStyleClass().add("secondary-button");
        chooseShare.setOnAction(event -> {
            DirectoryChooser chooser = new DirectoryChooser();
            File selected = chooser.showDialog(stage);
            if (selected != null) sharedFolder.setText(selected.getAbsolutePath());
        });
        HBox shareFolderRow = new HBox(12, sharedFolder, chooseShare);
        HBox.setHgrow(sharedFolder, Priority.ALWAYS);
        TextField sharePort = new TextField("5002");
        sharePort.setMaxWidth(140);
        Button toggleServer = new Button("Start sharing");
        toggleServer.getStyleClass().add("primary-button");
        Label serverTitle = label("Not sharing", "card-title");
        Label serverStatus = label("Choose a folder and start the server.", "card-subtitle");
        serverStatus.setWrapText(true);
        Label accessInfo = label("Send the connection code privately to the intended recipient. Anyone with the code can access this folder while sharing is active.", "empty-hint");
        accessInfo.setWrapText(true);
        VBox shareSettings = new VBox(18, field("Folder to share", shareFolderRow), field("Port", sharePort), toggleServer);
        shareSettings.getStyleClass().add("share-settings");
        PasswordField shareCode = new PasswordField();
        shareCode.setEditable(false);
        Button copyShareCode = new Button("Copy");
        copyShareCode.getStyleClass().add("copy-button");
        copyShareCode.setOnAction(event -> {
            javafx.scene.input.ClipboardContent clipboard = new javafx.scene.input.ClipboardContent();
            clipboard.putString(shareCode.getText());
            if (javafx.scene.input.Clipboard.getSystemClipboard().setContent(clipboard)) copyShareCode.setText("Copied");
        });
        HBox shareCodeRow = new HBox(10, shareCode, copyShareCode);
        HBox.setHgrow(shareCode, Priority.ALWAYS);
        VBox shareCodeBox = field("Connection code", shareCodeRow);
        shareCodeBox.setVisible(false);
        shareCodeBox.setManaged(false);
        Label serverDot = label("●", "status-dot");
        HBox serverHeading = new HBox(10, serverDot, new VBox(4, serverTitle, serverStatus));
        serverHeading.setAlignment(Pos.TOP_LEFT);
        VBox serverCard = new VBox(14, serverHeading, shareCodeBox, new Separator(), accessInfo);
        serverCard.getStyleClass().add("transfer-card");
        VBox shareInfo = infoCard("How sharing works",
                "Choose a folder and start sharing. Send your IP address, port and connection code to the receiving computer.",
                "Send the connection code privately. Stop sharing when the transfer is complete.");
        shareInfo.getStyleClass().add("info-card");
        VBox shareContent = new VBox(16, new VBox(6, label("FILE TRANSFER", "eyebrow"), shareTitle, shareSubtitle), shareInfo, shareSettings, serverCard);
        shareContent.getStyleClass().add("content");
        HBox.setHgrow(shareContent, Priority.ALWAYS);
        Label homeTitle = label("File Copy", "home-heading");
        Label homeDescription = label("Copy folders between computers over a network.", "subtitle");
        homeDescription.setWrapText(true);
        Label homePrompt = label("Choose what you want to do", "home-prompt");
        Button homeShare = homeChoice("Share", "Make a folder available to another computer.", true);
        Button homeReceive = homeChoice("Receive", "Copy a shared folder to this computer.", false);
        homeShare.getStyleClass().add("home-choice");
        homeReceive.getStyleClass().add("home-choice");
        homeShare.setMaxWidth(Double.MAX_VALUE); homeReceive.setMaxWidth(Double.MAX_VALUE);
        HBox choices = new HBox(18, homeShare, homeReceive);
        choices.setAlignment(Pos.CENTER);
        choices.setMaxWidth(540);
        choices.setFillHeight(false);
        homeShare.setMinWidth(0); homeReceive.setMinWidth(0);
        homeShare.prefWidthProperty().bind(choices.widthProperty().subtract(18).divide(2));
        homeReceive.prefWidthProperty().bind(choices.widthProperty().subtract(18).divide(2));
        VBox intro = new VBox(8, homeTitle, homeDescription);
        intro.setAlignment(Pos.CENTER);
        homeDescription.setTextAlignment(TextAlignment.CENTER);
        VBox homeContent = new VBox(20, intro, homePrompt, choices);
        homeContent.setAlignment(Pos.CENTER);
        homeContent.getStyleClass().add("content");
        Label helpTitle = label("Help", "heading");
        Label helpSubtitle = label("Everything you need to connect and transfer folders.", "subtitle");
        helpSubtitle.setWrapText(true);
        Label macTitle = label("macOS", "help-subtitle");
        Label macDescription = label("On the computer sharing the folder, open Terminal and run:", "card-subtitle");
        HBox macCommand = commandRow("ipconfig getifaddr en0");
        Label macNote = label("This shows the address for en0. If your active connection uses another interface or no address appears, check System Settings → Network.", "card-subtitle");
        macDescription.setWrapText(true); macNote.setWrapText(true);
        VBox macBody = new VBox(8, macDescription, macCommand, macNote);
        HBox.setHgrow(macBody, Priority.ALWAYS);
        macTitle.setMinWidth(105);
        HBox macHelp = new HBox(18, macTitle, macBody);

        Label windowsTitle = label("Windows", "help-subtitle");
        Label windowsDescription = label("On the computer sharing the folder, open Command Prompt and run:", "card-subtitle");
        HBox windowsCommand = commandRow("ipconfig");
        Label windowsNote = label("Find the IPv4 Address under the active Wi-Fi or Ethernet adapter. Enter that address in Receive on the other computer.", "card-subtitle");
        windowsDescription.setWrapText(true); windowsNote.setWrapText(true);
        VBox windowsBody = new VBox(8, windowsDescription, windowsCommand, windowsNote);
        HBox.setHgrow(windowsBody, Priority.ALWAYS);
        windowsTitle.setMinWidth(105);
        HBox windowsHelp = new HBox(18, windowsTitle, windowsBody);
        VBox addressHelp = new VBox(18, label("Find your IP address", "card-title"), macHelp, new Separator(), windowsHelp);
        addressHelp.getStyleClass().add("transfer-card");
        VBox localhostHelp = infoCard("Test on one computer",
                "Start Share, copy the connection code, then open Receive and enter localhost in Server address.",
                "Use the same port for both modes and choose different source and destination folders.");
        VBox connectionHelp = infoCard("Connection settings",
                "Enter the sharing computer’s IP address and connection code in Receive. Send the code privately.",
                "Both modes must use the same port; the default is 5002.");
        Label networkHelp = label("Different networks: if a VPN connects the computers, enter the sharing computer’s reachable VPN address in Receive.", "card-subtitle");
        networkHelp.setWrapText(true);
        connectionHelp.getChildren().add(networkHelp);
        VBox parallelHelp = infoCard("Parallel connections",
                "This setting controls the number of simultaneous connections used to receive files. Each connection handles one file at a time.",
                "Choose 1 to receive files one by one, or start with the default of 4. You can choose from 1 to 32 before starting a transfer.");
        Label performanceNote = label("More connections may help with multiple files, but do not always make a transfer faster.", "card-subtitle");
        performanceNote.setWrapText(true);
        parallelHelp.getChildren().add(performanceNote);
        VBox helpContent = new VBox(18, new VBox(6, helpTitle, helpSubtitle), addressHelp, localhostHelp, connectionHelp, parallelHelp);
        helpContent.getStyleClass().add("content");
        ScrollPane helpView = scrollView(helpContent);
        HBox.setHgrow(helpView, Priority.ALWAYS);
        ScrollPane homeView = scrollView(homeContent);
        homeView.setFitToHeight(true);
        ScrollPane receiveView = scrollView(content);
        ScrollPane shareView = scrollView(shareContent);
        HBox.setHgrow(homeView, Priority.ALWAYS);
        HBox.setHgrow(receiveView, Priority.ALWAYS);
        HBox.setHgrow(shareView, Priority.ALWAYS);
        HBox layout = new HBox(sidebar, homeView);
        help.setOnAction(event -> {
            layout.getChildren().set(1, helpView);
            selectedMode.set("help");
            home.getStyleClass().setAll("button", "nav-inactive");
            receive.getStyleClass().setAll("button", "nav-inactive");
            share.getStyleClass().setAll("button", "nav-inactive");
            help.getStyleClass().setAll("button", "nav-active");
        });
        home.setOnAction(event -> {
            layout.getChildren().set(1, homeView);
            selectedMode.set("home");
            help.getStyleClass().setAll("button", "nav-inactive");
            home.getStyleClass().setAll("button", "nav-active");
            receive.getStyleClass().setAll("button", "nav-inactive");
            share.getStyleClass().setAll("button", "nav-inactive");
        });
        homeShare.setOnAction(event -> share.fire());
        homeReceive.setOnAction(event -> receive.fire());
        receive.setOnAction(event -> {
            layout.getChildren().set(1, receiveView);
            selectedMode.set("receive");
            help.getStyleClass().setAll("button", "nav-inactive");
            home.getStyleClass().setAll("button", "nav-inactive");
            receive.getStyleClass().setAll("button", "nav-active");
            share.getStyleClass().setAll("button", "nav-inactive");
        });
        share.setOnAction(event -> {
            layout.getChildren().set(1, shareView);
            selectedMode.set("share");
            help.getStyleClass().setAll("button", "nav-inactive");
            home.getStyleClass().setAll("button", "nav-inactive");
            share.getStyleClass().setAll("button", "nav-active");
            receive.getStyleClass().setAll("button", "nav-inactive");
        });
        java.util.concurrent.atomic.AtomicBoolean shuttingDown = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<ShareServer> pendingServer = new java.util.concurrent.atomic.AtomicReference<>();
        toggleServer.setOnAction(event -> {
            if (shareServer != null) {
                ShareServer previous = shareServer;
                shareServer = null;
                previous.close();
                toggleServer.setText("Start sharing");
                chooseShare.setDisable(false); sharePort.setDisable(false);
                shareCode.clear(); shareCodeBox.setVisible(false); shareCodeBox.setManaged(false);
                copyShareCode.setText("Copy");
                serverTitle.setText("Not sharing"); serverStatus.setText("Server stopped.");
                serverDot.getStyleClass().remove("status-dot-active");
                shareStatus.set("Not sharing");
                return;
            }
            int selectedPort;
            try {
                selectedPort = Integer.parseInt(sharePort.getText().trim());
                if (selectedPort < 1 || selectedPort > 65535) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                serverStatus.setText("Enter a valid port between 1 and 65535."); return;
            }
            if (sharedFolder.getText().isBlank()) { serverStatus.setText("Choose a folder to share."); return; }
            File folder = new File(sharedFolder.getText());
            toggleServer.setDisable(true); chooseShare.setDisable(true); sharePort.setDisable(true);
            serverTitle.setText("Preparing secure connection");
            serverStatus.setText("Generating a temporary certificate…");
            shareStatus.set("Preparing");
            Thread serverThread = new Thread(() -> {
                ShareServer started = null;
                try {
                    started = new ShareServer(folder, selectedPort);
                    pendingServer.set(started);
                    if (shuttingDown.get()) { started.close(); pendingServer.compareAndSet(started, null); return; }
                    ShareServer active = started;
                    Platform.runLater(() -> {
                        if (shuttingDown.get()) { active.close(); pendingServer.compareAndSet(active, null); return; }
                        shareServer = active;
                        pendingServer.compareAndSet(active, null);
                        shareCode.setText(active.connectionCode());
                        shareCodeBox.setVisible(true); shareCodeBox.setManaged(true);
                        copyShareCode.setText("Copy");
                        toggleServer.setText("Stop sharing"); toggleServer.setDisable(false);
                        serverTitle.setText("Sharing folder");
                        if (!serverDot.getStyleClass().contains("status-dot-active")) serverDot.getStyleClass().add("status-dot-active");
                        serverStatus.setText("Server is listening on port " + selectedPort + ". Use this computer’s IP address on the receiving device.");
                        shareStatus.set("Sharing folder");
                    });
                    started.run();
                } catch (Exception ex) {
                    ShareServer failed = started;
                    if (failed != null) pendingServer.compareAndSet(failed, null);
                    if (!shuttingDown.get()) Platform.runLater(() -> {
                        if (failed != null && shareServer != failed) return;
                        shareServer = null; chooseShare.setDisable(false); sharePort.setDisable(false);
                        toggleServer.setText("Start sharing"); toggleServer.setDisable(false);
                        shareCode.clear(); shareCodeBox.setVisible(false); shareCodeBox.setManaged(false);
                        serverTitle.setText("Could not start server"); serverDot.getStyleClass().remove("status-dot-active"); shareStatus.set("Sharing failed");
                        serverStatus.setText(ex.getMessage() == null ? "Server error" : ex.getMessage());
                    });
                }
            }, "folder-share");
            serverThread.setDaemon(true); serverThread.start();
        });
        stage.setOnCloseRequest(event -> {
            shuttingDown.set(true);
            ShareServer pending = pendingServer.getAndSet(null);
            if (pending != null) pending.close();
            if (shareServer != null) shareServer.close();
        });
        Scene scene = new Scene(layout, 1100, 750);
        scene.getStylesheets().add(getClass().getResource("/file-copy.css").toExternalForm());
        stage.setTitle("File Copy"); stage.setMinWidth(850); stage.setMinHeight(650);
        stage.setScene(scene); stage.show();
    }
    private static void setShown(javafx.scene.Node node, boolean shown) {
        node.setVisible(shown);
        node.setManaged(shown);
    }

    private static String formatBytes(long bytes) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
        return unit == 0 ? bytes + " B" : String.format(java.util.Locale.ROOT, "%.1f %s", value, units[unit]);
    }

    private static final class FileRow {
        final SimpleStringProperty name;
        final SimpleStringProperty size = new SimpleStringProperty("—");
        final SimpleStringProperty progress = new SimpleStringProperty("—");
        final SimpleStringProperty status = new SimpleStringProperty("Queued");
        FileRow(String file) { name = new SimpleStringProperty(file); }
    }

    private static final class ProgressCell extends TableCell<FileRow, String> {
        private final Label value = new Label();
        private final ProgressBar bar = new ProgressBar(0);
        private final HBox box = new HBox(7, value, bar);
        ProgressCell() {
            box.setAlignment(Pos.CENTER_LEFT);
            bar.getStyleClass().add("file-progress");
            bar.setPrefWidth(52);
            bar.setMinWidth(20);
        }
        @Override protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) { setText(null); setGraphic(null); return; }
            value.setText(item);
            boolean percent = item.endsWith("%");
            bar.setVisible(percent);
            bar.setManaged(percent);
            if (percent) {
                try { bar.setProgress(Double.parseDouble(item.substring(0, item.length() - 1)) / 100.0); }
                catch (NumberFormatException ex) { bar.setProgress(0); }
            }
            setText(null);
            setGraphic(box);
        }
    }

    private static final class StatusCell extends TableCell<FileRow, String> {
        private final Label badge = new Label();
        StatusCell() { badge.getStyleClass().add("status-badge"); }
        @Override protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) { setText(null); setGraphic(null); return; }
            badge.setText(item);
            badge.getStyleClass().removeAll("status-complete", "status-failed", "status-active");
            if (item.equals("Complete")) badge.getStyleClass().add("status-complete");
            else if (item.equals("Failed") || item.equals("Not completed")) badge.getStyleClass().add("status-failed");
            else if (item.equals("Receiving") || item.equals("Verifying")) badge.getStyleClass().add("status-active");
            setText(null);
            setGraphic(badge);
        }
    }

    private HBox commandRow(String command) {
        Label codeLabel = label(command, "code-command");
        Button copy = new Button("Copy");
        copy.getStyleClass().add("copy-button");
        copy.setAccessibleText("Copy command: " + command);
        copy.setOnAction(event -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(command);
            if (Clipboard.getSystemClipboard().setContent(content)) {
                copy.setText("Copied");
            }
        });
        HBox row = new HBox(10, codeLabel, copy);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private Button homeChoice(String title, String description, boolean share) {
        Label titleLabel = label(title, "home-choice-title");
        Label descriptionLabel = label(description, "home-choice-description");
        descriptionLabel.setWrapText(true);
        descriptionLabel.setTextAlignment(TextAlignment.CENTER);
        descriptionLabel.setMinHeight(36);
        descriptionLabel.setPrefWidth(215);
        descriptionLabel.setMaxWidth(215);
        descriptionLabel.setAlignment(Pos.CENTER);
        Group icon = modeIcon(share);
        icon.setScaleX(1.15); icon.setScaleY(1.15);
        StackPane iconSlot = new StackPane(icon);
        iconSlot.setMinSize(28, 28);
        iconSlot.setPrefSize(28, 28);
        iconSlot.setMaxSize(28, 28);
        VBox text = new VBox(10, iconSlot, titleLabel, descriptionLabel);
        text.setAlignment(Pos.CENTER);
        Button button = new Button();
        button.setMinHeight(160);
        button.setPrefHeight(160);
        button.setMaxHeight(160);
        button.setGraphic(text);
        button.setAccessibleText(title + ". " + description);
        return button;
    }

    private ScrollPane scrollView(VBox content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("page-scroll");
        return scroll;
    }

    private VBox infoCard(String title, String first, String second) {
        Label heading = label(title, "card-title");
        Label description = label(first, "card-subtitle");
        Label network = label(second, "card-subtitle");
        description.setWrapText(true);
        network.setWrapText(true);
        VBox info = new VBox(10, heading, description, network);
        info.getStyleClass().add("transfer-card");
        return info;
    }

    private Button navButton(String title, String icon, boolean selected) {
        Button button = new Button(title, navigationIcon(icon));
        button.getStyleClass().add(selected ? "nav-active" : "nav-inactive");
        button.setGraphicTextGap(12);
        button.setMaxWidth(Double.MAX_VALUE);
        return button;
    }

    private StackPane navigationIcon(String name) {
        SVGPath path = new SVGPath();
        switch (name) {
            case "home": path.setContent("M3 9 L10 3 L17 9 M5 8 V17 H9 V12 H11 V17 H15 V8"); break;
            case "receive": path.setContent("M10 3 V12 M6.5 9 L10 12.5 L13.5 9 M3.5 14 V16.5 H16.5 V14"); break;
            case "share": path.setContent("M10 13 V3 M6.5 6.5 L10 3 L13.5 6.5 M3.5 14 V16.5 H16.5 V14"); break;
            default: path.setContent("M10 18 A8 8 0 1 1 10 2 A8 8 0 1 1 10 18 M8 7 A2 2 0 1 1 11 8.7 C10 9.2 10 9.8 10 11 M10 14 L10 14.2");
        }
        path.setFill(Color.TRANSPARENT);
        path.setStroke(Color.web("#39354a"));
        path.setStrokeWidth(1.5);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        StackPane slot = new StackPane(path);
        slot.setMinSize(22, 22);
        slot.setPrefSize(22, 22);
        slot.setMaxSize(22, 22);
        return slot;
    }

    private Group homeIcon() {
        SVGPath files = new SVGPath();
        files.setContent("M3 3h10v12H3z M7 15v2h10V7h-4");
        files.setFill(Color.TRANSPARENT);
        files.setStroke(Color.web("#7960da"));
        files.setStrokeWidth(1.7);
        files.setStrokeLineJoin(StrokeLineJoin.ROUND);
        return new Group(files);
    }

    private Group modeIcon(boolean share) {
        SVGPath tray = new SVGPath();
        tray.setContent("M3 15v2.5c0 .8.7 1.5 1.5 1.5h11c.8 0 1.5-.7 1.5-1.5V15");
        SVGPath arrow = new SVGPath();
        arrow.setContent(share ? "M10 15V3 M6.5 6.5 10 3l3.5 3.5" : "M10 3v12 M6.5 11.5 10 15l3.5-3.5");
        for (SVGPath path : new SVGPath[]{tray, arrow}) {
            path.setFill(Color.TRANSPARENT);
            path.setStroke(Color.web("#7960da"));
            path.setStrokeWidth(1.7);
            path.setStrokeLineCap(StrokeLineCap.ROUND);
            path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        }
        return new Group(tray, arrow);
    }

    private VBox field(String name, javafx.scene.Node node) { return new VBox(7, label(name, "field-label"), node); }
    public static void main(String[] args) { launch(args); }
}
