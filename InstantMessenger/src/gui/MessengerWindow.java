package gui;

import static gui.Tw.tw;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import gui.ChatConnection.FileOffer;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

public class MessengerWindow {

    private enum Kind { TEXT, NOTICE, FILE_SENT, FILE_OFFER }

    private record ChatLine(Kind kind, String from, String text, LocalTime time, FileOffer offer, long size, Path path) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a");
    private static final Duration POLL_INTERVAL = Duration.seconds(3);
    private static final Duration OFFER_TIMEOUT = Duration.minutes(2);
    private static final String PAPERCLIP = "M18.375 12.739 L10.682 20.432 A4.5 4.5 0 0 1 4.318 14.068 "
            + "L15.258 3.128 A3 3 0 1 1 19.5 7.372 L8.552 18.32 "
            + "M14.26 8.369 L6.45 16.179 A1.5 1.5 0 0 0 8.562 18.301 L16.372 10.491";
    private static final String DOCUMENT = "M6 2 H14 L20 8 V22 H6 Z M14 2 V8 H20";

    private final ChatConnection connection;
    private final String me;

    private final Set<String> contacts = new TreeSet<>();
    private final Set<String> online = new HashSet<>();
    private final Map<String, List<ChatLine>> history = new HashMap<>();
    private final Map<String, Integer> unread = new HashMap<>();
    private final Map<String, String> offerStatus = new HashMap<>();
    private final Map<String, Path> receivedFiles = new HashMap<>();
    private final Map<ChatLine, Node> previews = new IdentityHashMap<>();
    private String selected;
    private boolean connected = true;
    private Stage stage;

    private final VBox contactList = new VBox(4);
    private final Region meDot = dot(true);
    private final Label meStatus = tw(new Label("Online"), "text-xs text-slate-400");
    private final Region chatDot = dot(false);
    private final Label chatTitle = tw(new Label(), "text-lg font-semibold text-gray-900");
    private final Label chatStatus = tw(new Label(), "text-xs text-gray-500");
    private final VBox messages = tw(new VBox(10), "p-6");
    private final ScrollPane messageScroll = tw(new ScrollPane(messages), "clear-scroll");
    private final TextField input = tw(new TextField(), "input");
    private final Button attachButton = tw(new Button(), "btn-icon");
    private final Button sendButton = tw(new Button("Send"), "btn");
    private final Label banner = tw(new Label("Disconnected from server."), "banner-error");
    private final Timeline poll;

    public MessengerWindow(ChatConnection connection) {
        this.connection = connection;
        this.me = connection.getUsername();
        this.poll = new Timeline(new KeyFrame(POLL_INTERVAL, e -> connection.requestUsers()));
        poll.setCycleCount(Animation.INDEFINITE);
    }

    public void show(Stage stage) {
        this.stage = stage;
        BorderPane root = new BorderPane(buildChatPane());
        root.setLeft(buildSidebar());

        Scene scene = new Scene(root, 960, 640);
        scene.getStylesheets().add(getClass().getResource("tailwind.css").toExternalForm());

        stage.setTitle("Messenger - " + me);
        stage.setScene(scene);
        stage.setOnHidden(e -> {
            poll.stop();
            connection.close();
            MediaPreview.stopAll();
        });
        stage.show();

        refreshContacts();
        refreshChatHeader();
        showConversation();

        connection.listen(new ChatConnection.Listener() {
            @Override
            public void onMessage(String message) {
                Platform.runLater(() -> handle(ServerMessage.parse(message)));
            }

            @Override
            public void onFileOffer(FileOffer offer) {
                Platform.runLater(() -> receiveOffer(offer));
            }

            @Override
            public void onFileReceived(FileOffer offer, Path savedTo, boolean verified) {
                Platform.runLater(() -> fileReceived(offer, savedTo, verified));
            }

            @Override
            public void onClosed() {
                Platform.runLater(MessengerWindow.this::onDisconnected);
            }
        });
        connection.requestUsers();
        poll.play();
    }

    private Node buildSidebar() {
        Label brand = tw(new Label("Messenger"), "text-xl font-bold text-white");
        Label name = tw(new Label(me), "text-sm font-semibold text-slate-300");
        HBox meRow = new HBox(8, meDot, name, meStatus);
        meRow.setAlignment(Pos.CENTER_LEFT);
        VBox header = tw(new VBox(6, brand, meRow), "p-4 border-b-slate");

        Label heading = tw(new Label("CONTACTS"), "text-xs font-semibold text-slate-400");
        VBox.setMargin(heading, new Insets(14, 16, 4, 16));

        contactList.setPadding(new Insets(4, 8, 8, 8));
        ScrollPane contactScroll = tw(new ScrollPane(contactList), "clear-scroll");
        contactScroll.setFitToWidth(true);
        contactScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        VBox sidebar = tw(new VBox(header, heading, contactScroll), "bg-slate-900");
        sidebar.setPrefWidth(250);
        VBox.setVgrow(contactScroll, Priority.ALWAYS);
        return sidebar;
    }

    private Node buildChatPane() {
        HBox chatHeader = tw(new HBox(10, chatDot, new VBox(chatTitle, chatStatus)), "bg-white border-b p-4");
        chatHeader.setAlignment(Pos.CENTER_LEFT);

        messageScroll.setFitToWidth(true);
        messageScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        messages.heightProperty().addListener((obs, oldH, newH) -> messageScroll.setVvalue(1.0));

        attachButton.setGraphic(icon(PAPERCLIP, "icon"));
        attachButton.setTooltip(new Tooltip("Send a file"));
        attachButton.setOnAction(e -> chooseFileToSend());
        attachButton.disableProperty().bind(input.disabledProperty());

        input.setOnAction(e -> sendMessage());
        sendButton.setOnAction(e -> sendMessage());
        sendButton.disableProperty().bind(input.disabledProperty());
        HBox composer = tw(new HBox(8, attachButton, input, sendButton), "bg-white border-t p-3");
        composer.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(input, Priority.ALWAYS);

        banner.setMaxWidth(Double.MAX_VALUE);
        banner.setVisible(false);
        banner.setManaged(false);

        VBox chatPane = new VBox(banner, chatHeader, messageScroll, composer);
        VBox.setVgrow(messageScroll, Priority.ALWAYS);
        return chatPane;
    }

    private void handle(ServerMessage msg) {
        switch (msg.type()) {
            case USERS -> {
                online.clear();
                online.addAll(msg.users());
                online.remove(me);
                contacts.addAll(online);
            }
            case ONLINE -> {
                if (!msg.sender().equals(me)) {
                    online.add(msg.sender());
                    contacts.add(msg.sender());
                }
            }
            case OFFLINE -> online.remove(msg.sender());
            case CHAT -> {
                contacts.add(msg.sender());
                online.add(msg.sender());
                addLine(msg.sender(), new ChatLine(Kind.TEXT, msg.sender(), msg.text(), LocalTime.now(), null, 0, null));
            }
            case SENT -> {
                return;
            }
            case SYSTEM -> {
                String target = conversationFor(msg.text());
                if (target != null) {
                    addLine(target, notice(msg.text()));
                }
                return;
            }
        }
        refreshContacts();
        refreshChatHeader();
    }

    private String conversationFor(String text) {
        for (String contact : contacts) {
            if (Pattern.compile("\\b" + Pattern.quote(contact) + "\\b").matcher(text).find()) {
                return contact;
            }
        }
        return selected;
    }

    private void sendMessage() {
        String text = input.getText().trim();
        if (text.isEmpty() || selected == null || input.isDisabled()) {
            return;
        }
        connection.send(selected, text);
        addLine(selected, new ChatLine(Kind.TEXT, me, text, LocalTime.now(), null, 0, null));
        input.clear();
    }

    private void chooseFileToSend() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Send a file to " + selected);
        File file = chooser.showOpenDialog(stage);
        if (file != null) {
            sendFile(file.toPath());
        }
    }

    void sendFile(Path file) {
        String to = selected;
        if (to == null || input.isDisabled()) {
            return;
        }
        String name = file.getFileName().toString();
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            addLine(to, notice("Couldn't read " + name + "."));
            return;
        }
        if (size > ChatConnection.MAX_FILE_SIZE) {
            addLine(to, notice(name + " is too large. The limit is 1 GB."));
            return;
        }
        addLine(to, new ChatLine(Kind.FILE_SENT, me, name, LocalTime.now(), null, size, file));
        addLine(to, notice("Waiting for " + to + " to accept " + name + "..."));
        connection.sendFile(to, file, e -> Platform.runLater(
                () -> addLine(to, notice("Couldn't send " + name + ": " + e.getMessage()))));
    }

    private void receiveOffer(FileOffer offer) {
        contacts.add(offer.sender());
        online.add(offer.sender());
        addLine(offer.sender(), new ChatLine(Kind.FILE_OFFER, offer.sender(), offer.fileName(),
                LocalTime.now(), offer, offer.length(), null));
        refreshContacts();
        refreshChatHeader();

        PauseTransition expire = new PauseTransition(OFFER_TIMEOUT);
        expire.setOnFinished(e -> {
            if (!offerStatus.containsKey(offer.id())) {
                setOfferStatus(offer, "Expired");
            }
        });
        expire.play();
    }

    private void chooseWhereToSave(FileOffer offer) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save file from " + offer.sender());
        chooser.setInitialFileName(offer.fileName());
        File downloads = new File(System.getProperty("user.home"), "Downloads");
        if (downloads.isDirectory()) {
            chooser.setInitialDirectory(downloads);
        }
        File target = chooser.showSaveDialog(stage);
        if (target != null) {
            acceptOffer(offer, target.toPath());
        }
    }

    void acceptOffer(FileOffer offer, Path saveTo) {
        if (offerStatus.containsKey(offer.id())) {
            return;
        }
        connection.accept(offer, saveTo);
        setOfferStatus(offer, "Receiving...");
    }

    private void declineOffer(FileOffer offer) {
        connection.decline(offer);
        setOfferStatus(offer, "Declined");
    }

    private void fileReceived(FileOffer offer, Path savedTo, boolean verified) {
        if (verified) {
            receivedFiles.put(offer.id(), savedTo);
            setOfferStatus(offer, "Saved to " + savedTo);
        } else {
            setOfferStatus(offer, savedTo == null ? "Not saved" : "Transfer failed, file was not saved");
        }
    }

    private void setOfferStatus(FileOffer offer, String status) {
        offerStatus.put(offer.id(), status);
        if (offer.sender().equals(selected)) {
            showConversation();
        }
    }

    private void addLine(String contact, ChatLine line) {
        history.computeIfAbsent(contact, k -> new ArrayList<>()).add(line);
        if (contact.equals(selected)) {
            messages.getChildren().add(render(line));
        } else if (line.kind() != Kind.NOTICE) {
            unread.merge(contact, 1, Integer::sum);
            refreshContacts();
        }
    }

    private void select(String contact) {
        selected = contact;
        unread.remove(contact);
        showConversation();
        refreshContacts();
        refreshChatHeader();
        input.requestFocus();
    }

    private void showConversation() {
        messages.getChildren().clear();
        if (selected == null) {
            Label hint = tw(new Label("Pick someone from the list to start chatting."), "text-sm text-gray-400");
            VBox box = new VBox(hint);
            box.setAlignment(Pos.CENTER);
            box.setPadding(new Insets(120, 0, 0, 0));
            messages.getChildren().add(box);
            return;
        }
        for (ChatLine line : history.getOrDefault(selected, List.of())) {
            messages.getChildren().add(render(line));
        }
    }

    private void refreshContacts() {
        contactList.getChildren().clear();
        if (contacts.isEmpty()) {
            Label empty = tw(new Label("No one else is online yet."), "text-sm text-slate-400");
            empty.setPadding(new Insets(8));
            contactList.getChildren().add(empty);
            return;
        }
        contacts.stream()
                .sorted(Comparator.comparing((String c) -> !online.contains(c)).thenComparing(c -> c))
                .forEach(c -> contactList.getChildren().add(contactRow(c)));
    }

    private Node contactRow(String contact) {
        boolean isOnline = online.contains(contact);
        Label name = tw(new Label(contact), "text-sm font-semibold text-white");
        Label status = tw(new Label(isOnline ? "Online" : "Offline"), "text-xs text-slate-400");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox row = tw(new HBox(10, dot(isOnline), new VBox(name, status), spacer), "contact-row");
        row.setAlignment(Pos.CENTER_LEFT);
        int count = unread.getOrDefault(contact, 0);
        if (count > 0) {
            row.getChildren().add(tw(new Label(String.valueOf(count)), "badge"));
        }
        if (contact.equals(selected)) {
            row.getStyleClass().add("active");
        }
        row.setOnMouseClicked(e -> select(contact));
        return row;
    }

    private void refreshChatHeader() {
        boolean isOnline = selected != null && online.contains(selected);
        setDot(chatDot, isOnline);
        chatDot.setVisible(selected != null);

        if (selected == null) {
            chatTitle.setText("No conversation selected");
            chatStatus.setText("");
            input.setPromptText("Select a contact first");
        } else {
            chatTitle.setText(selected);
            chatStatus.setText(isOnline ? "Online" : "Offline");
            input.setPromptText(isOnline ? "Message " + selected : selected + " is offline");
        }
        input.setDisable(!connected || !isOnline);
    }

    private void onDisconnected() {
        connected = false;
        poll.stop();
        online.clear();
        setDot(meDot, false);
        meStatus.setText("Offline");
        banner.setVisible(true);
        banner.setManaged(true);
        refreshContacts();
        refreshChatHeader();
    }

    private Node render(ChatLine line) {
        return switch (line.kind()) {
            case NOTICE -> {
                Label text = tw(new Label(line.text()), "notice");
                text.setWrapText(true);
                text.setMaxWidth(480);
                HBox box = new HBox(text);
                box.setAlignment(Pos.CENTER);
                yield box;
            }
            case TEXT -> {
                boolean mine = me.equals(line.from());
                Label text = tw(new Label(line.text()), mine ? "bubble-out" : "bubble-in");
                text.setWrapText(true);
                text.setMaxWidth(420);
                yield withTime(text, line, mine);
            }
            case FILE_SENT -> {
                Node preview = preview(line, line.path());
                if (preview != null) {
                    Label caption = tw(new Label(line.text() + " · " + formatSize(line.size())),
                            "text-xs text-gray-500");
                    VBox media = new VBox(4, preview, caption);
                    media.setAlignment(Pos.CENTER_RIGHT);
                    yield withTime(media, line, true);
                }
                Label name = tw(new Label(line.text()), "text-sm font-semibold text-white");
                Label size = tw(new Label(formatSize(line.size())), "text-xs text-blue-100");
                HBox bubble = tw(new HBox(10, iconBox(DOCUMENT, "file-icon-out", "icon icon-white"),
                        new VBox(2, name, size)), "bubble-out");
                bubble.setAlignment(Pos.CENTER_LEFT);
                bubble.setMaxWidth(420);
                yield withTime(bubble, line, true);
            }
            case FILE_OFFER -> withTime(offerCard(line), line, false);
        };
    }

    private Node offerCard(ChatLine line) {
        FileOffer offer = line.offer();
        Label title = tw(new Label(offer.fileName()), "text-sm font-semibold text-gray-900");
        Label detail = tw(new Label(formatSize(offer.length()) + " from " + offer.sender()), "text-xs text-gray-500");
        HBox top = new HBox(10, iconBox(typeIcon(offer.fileName()), "file-icon", "icon icon-blue"),
                new VBox(2, title, detail));
        top.setAlignment(Pos.CENTER_LEFT);

        Node bottom;
        String status = offerStatus.get(offer.id());
        if (status == null) {
            Button accept = tw(new Button("Accept"), "btn btn-sm");
            Button decline = tw(new Button("Decline"), "btn btn-sm btn-secondary");
            accept.setOnAction(e -> chooseWhereToSave(offer));
            decline.setOnAction(e -> declineOffer(offer));
            bottom = new HBox(8, accept, decline);
        } else {
            Label label = tw(new Label(status), "text-xs text-gray-500");
            label.setWrapText(true);
            bottom = label;
        }

        VBox card = tw(new VBox(10, top), "offer-card");
        Node preview = preview(line, receivedFiles.get(offer.id()));
        if (preview != null) {
            card.getChildren().add(preview);
        }
        card.getChildren().add(bottom);
        card.setMaxWidth(360);
        return card;
    }

    private Node withTime(Node content, ChatLine line, boolean mine) {
        Label time = tw(new Label(TIME.format(line.time())), "text-xs text-gray-400");
        VBox stack = new VBox(3, content, time);
        stack.setAlignment(mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        HBox row = new HBox(stack);
        row.setAlignment(mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        return row;
    }

    private ChatLine notice(String text) {
        return new ChatLine(Kind.NOTICE, null, text, LocalTime.now(), null, 0, null);
    }

    private Node preview(ChatLine line, Path file) {
        if (file == null) {
            return null;
        }
        Node node = previews.get(line);
        if (node == null) {
            node = MediaPreview.create(file, stage);
            if (node != null) {
                previews.put(line, node);
            }
        }
        return node;
    }

    private static String typeIcon(String fileName) {
        return switch (MediaPreview.typeOf(fileName)) {
            case IMAGE -> MediaPreview.PHOTO_ICON;
            case AUDIO -> MediaPreview.MUSIC_ICON;
            case OTHER -> DOCUMENT;
        };
    }

    private static Node iconBox(String path, String boxClass, String iconClasses) {
        return tw(new StackPane(icon(path, iconClasses)), boxClass);
    }

    private static SVGPath icon(String path, String classes) {
        SVGPath icon = tw(new SVGPath(), classes);
        icon.setContent(path);
        icon.setScaleX(0.85);
        icon.setScaleY(0.85);
        return icon;
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        return mb < 1024 ? String.format("%.1f MB", mb) : String.format("%.2f GB", mb / 1024.0);
    }

    private static Region dot(boolean isOnline) {
        Region dot = new Region();
        setDot(dot, isOnline);
        return dot;
    }

    private static void setDot(Region dot, boolean isOnline) {
        dot.getStyleClass().setAll("dot", isOnline ? "bg-green-500" : "bg-gray-400");
    }
}
