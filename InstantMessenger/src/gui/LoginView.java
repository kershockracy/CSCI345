package gui;

import static gui.Tw.tw;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

public class LoginView {

    private final String host;
    private final int port;
    private final Consumer<ChatConnection> onLogin;

    private final TextField username = tw(new TextField(), "input input-dark");
    private final PasswordField password = tw(new PasswordField(), "input input-dark");
    private final Label error = tw(new Label(), "error-box");
    private final Button signIn = tw(new Button("Sign in"), "btn btn-dark btn-full");

    public LoginView(String host, int port, Consumer<ChatConnection> onLogin) {
        this.host = host;
        this.port = port;
        this.onLogin = onLogin;
    }

    public Parent build() {
        Label title = tw(new Label("Welcome back"), "text-2xl font-bold text-gray-900");
        Label subtitle = tw(new Label("Sign in to Messenger"), "text-sm text-gray-500");

        username.setPromptText("alice");
        password.setPromptText("Password");
        username.setOnAction(e -> password.requestFocus());
        password.setOnAction(e -> submit());
        signIn.setOnAction(e -> submit());
        signIn.setMaxWidth(Double.MAX_VALUE);

        error.setWrapText(true);
        error.setMaxWidth(Double.MAX_VALUE);
        showError(null);

        Label server = tw(new Label("Server " + host + ":" + port), "text-xs text-gray-400");

        VBox card = tw(new VBox(
                tw(new VBox(4, title, subtitle), "pb-2"),
                field("Username", username),
                field("Password", password),
                error,
                signIn,
                server), "card");
        card.setSpacing(16);
        card.setMaxWidth(380);
        card.setMaxHeight(VBox.USE_PREF_SIZE);
        server.setMaxWidth(Double.MAX_VALUE);
        server.setAlignment(Pos.CENTER);

        StackPane root = tw(new StackPane(card), "bg-auth");
        Platform.runLater(username::requestFocus);
        return root;
    }

    private VBox field(String label, TextField input) {
        return new VBox(6, tw(new Label(label), "text-sm font-semibold text-gray-700"), input);
    }

    private void submit() {
        String user = username.getText().trim();
        String pass = password.getText();
        if (user.isEmpty() || pass.isEmpty()) {
            showError("Enter your username and password.");
            return;
        }
        setBusy(true);
        showError(null);

        Thread connect = new Thread(() -> {
            try {
                ChatConnection connection = ChatConnection.login(host, port, user, pass);
                Platform.runLater(() -> onLogin.accept(connection));
            } catch (IOException e) {
                Platform.runLater(() -> {
                    setBusy(false);
                    showError(describe(e));
                    password.clear();
                    password.requestFocus();
                });
            }
        }, "login");
        connect.setDaemon(true);
        connect.start();
    }

    private String describe(IOException e) {
        if (e instanceof ConnectException || e instanceof SocketTimeoutException) {
            return "Can't reach the server at " + host + ":" + port + ". Is it running?";
        }
        return e.getMessage();
    }

    private void setBusy(boolean busy) {
        username.setDisable(busy);
        password.setDisable(busy);
        signIn.setDisable(busy);
        signIn.setText(busy ? "Signing in..." : "Sign in");
    }

    private void showError(String message) {
        error.setText(message == null ? "" : message);
        error.setVisible(message != null);
        error.setManaged(message != null);
    }
}
