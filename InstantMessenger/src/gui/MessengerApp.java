package gui;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;

public class MessengerApp extends Application {

    private static final String HOST = "localhost";
    private static final int PORT = 6000;

    @Override
    public void start(Stage stage) {
        LoginView login = new LoginView(HOST, PORT, connection -> new MessengerWindow(connection).show(stage));
        Scene scene = new Scene(login.build(), 960, 640);
        scene.getStylesheets().add(getClass().getResource("tailwind.css").toExternalForm());

        stage.setTitle("Messenger - Sign in");
        stage.setMinWidth(720);
        stage.setMinHeight(480);
        stage.setScene(scene);
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
