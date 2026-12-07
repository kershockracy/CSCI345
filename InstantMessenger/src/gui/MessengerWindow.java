package gui;

import static gui.Tw.tw;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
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
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

public class MessengerWindow {

    private record ChatLine(String from, String text, LocalTime time, boolean notice) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a");
    private static final Duration POLL_INTERVAL = Duration.seconds(3);

    private final ChatConnection connection;
    private final String me;

    private final Set<String> contacts = new TreeSet<>();
    private final Set<String> online = new HashSet<>();
    private final Map<String, List<ChatLine>> history = new HashMap<>();
    private final Map<String, Integer> unread = new HashMap<>();
    private String selected;
    private boolean connected = true;

    private final VBox contactList = new VBox(4);
    private final Region meDot = dot(true);
    private final Label meStatus = tw(new Label("Online"), "text-xs text-slate-400");
    private final Region chatDot = dot(false);
    private final Label chatTitle = tw(new Label(), "text-lg font-semibold text-gray-900");
    private final Label chatStatus = tw(new Label(), "text-xs text-gray-500");
    private final VBox messages = tw(new VBox(10), "p-6");
    private final ScrollPane messageScroll = tw(new ScrollPane(messages), "clear-scroll");
    private final TextField input = tw(new TextField(), "input");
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
        BorderPane root = new BorderPane(buildChatPane());
        root.setLeft(buildSidebar());

        Scene scene = new Scene(root, 960, 640);
        scene.getStylesheets().add(getClass().getResource("tailwind.css").toExternalForm());

        stage.setTitle("Messenger - " + me);
        stage.setMinWidth(720);
        stage.setMinHeight(480);
        stage.setScene(scene);
        stage.setOnHidden(e -> {
            poll.stop();
            connection.close();
        });
        stage.show();

        refreshContacts();
        refreshChatHeader();
        showConversation();

        connection.listen(
                line -> Platform.runLater(() -> handle(ServerMessage.parse(line))),
                () -> Platform.runLater(this::onDisconnected));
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

        input.setOnAction(e -> sendMessage());
        sendButton.setOnAction(e -> sendMessage());
        sendButton.disableProperty().bind(input.disabledProperty());
        HBox composer = tw(new HBox(10, input, sendButton), "bg-white border-t p-3");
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
                refreshContacts();
                refreshChatHeader();
            }
            case CHAT -> {
                contacts.add(msg.sender());
                online.add(msg.sender());
                addLine(msg.sender(), new ChatLine(msg.sender(), msg.text(), LocalTime.now(), false));
                refreshContacts();
                refreshChatHeader();
            }
            case SENT -> {
            }
            case SYSTEM -> {
                if (selected != null) {
                    addLine(selected, new ChatLine(null, msg.text(), LocalTime.now(), true));
                }
            }
        }
    }

    private void sendMessage() {
        String text = input.getText().trim();
        if (text.isEmpty() || selected == null || input.isDisabled()) {
            return;
        }
        connection.send(selected, text);
        addLine(selected, new ChatLine(me, text, LocalTime.now(), false));
        input.clear();
    }

    private void addLine(String contact, ChatLine line) {
        history.computeIfAbsent(contact, k -> new ArrayList<>()).add(line);
        if (contact.equals(selected)) {
            messages.getChildren().add(render(line));
        } else if (!line.notice()) {
            unread.merge(contact, 1, Integer::sum);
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
        if (line.notice()) {
            HBox box = new HBox(tw(new Label(line.text()), "notice"));
            box.setAlignment(Pos.CENTER);
            return box;
        }
        boolean mine = me.equals(line.from());
        Label text = tw(new Label(line.text()), mine ? "bubble-out" : "bubble-in");
        text.setWrapText(true);
        text.setMaxWidth(420);
        Label time = tw(new Label(TIME.format(line.time())), "text-xs text-gray-400");

        VBox bubble = new VBox(3, text, time);
        bubble.setAlignment(mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        HBox row = new HBox(bubble);
        row.setAlignment(mine ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        return row;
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
