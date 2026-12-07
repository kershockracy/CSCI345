package gui;

import java.io.IOException;
import java.util.Optional;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;

public class MessengerApp extends Application {

    private static final String HOST = "localhost";
    private static final int PORT = 6000;

    @Override
    public void start(Stage stage) {
        while (true) {
            Optional<String[]> credentials = askForLogin();
            if (credentials.isEmpty()) {
                Platform.exit();
                return;
            }
            try {
                ChatConnection connection = ChatConnection.login(
                        HOST, PORT, credentials.get()[0], credentials.get()[1]);
                new MessengerWindow(connection).show(stage);
                return;
            } catch (IOException e) {
                new Alert(Alert.AlertType.ERROR, e.getMessage()).showAndWait();
            }
        }
    }

    // Temporary until the login screen is done.
    private Optional<String[]> askForLogin() {
        TextField username = new TextField();
        PasswordField password = new PasswordField();
        username.setPromptText("Username");
        password.setPromptText("Password");

        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.addColumn(0, username, password);

        Dialog<String[]> dialog = new Dialog<>();
        dialog.setTitle("Sign in");
        dialog.setHeaderText("Sign in to Messenger");
        dialog.getDialogPane().setContent(form);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResultConverter(b -> b == ButtonType.OK
                ? new String[] { username.getText(), password.getText() }
                : null);
        Platform.runLater(username::requestFocus);
        return dialog.showAndWait();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
