package gui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.function.Consumer;

public class ChatConnection {

    private final Socket socket;
    private final BufferedReader input;
    private final PrintWriter output;
    private final String username;

    private ChatConnection(Socket socket, BufferedReader input, PrintWriter output, String username) {
        this.socket = socket;
        this.input = input;
        this.output = output;
        this.username = username;
    }

    public static ChatConnection login(String host, int port, String username, String password)
            throws IOException {
        username = username.trim();
        Socket socket = new Socket(host, port);
        try {
            BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            PrintWriter output = new PrintWriter(socket.getOutputStream(), true);

            output.println(username);
            output.println(password);

            String result = input.readLine();
            if (!("Welcome " + username + "!").equals(result)) {
                throw new IOException(result == null ? "Connection closed." : result);
            }
            return new ChatConnection(socket, input, output, username);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    public void listen(Consumer<String> onLine, Runnable onClosed) {
        Thread reader = new Thread(() -> {
            try {
                String line;
                while ((line = input.readLine()) != null) {
                    onLine.accept(line);
                }
            } catch (IOException ignored) {
            }
            onClosed.run();
        });
        reader.setDaemon(true);
        reader.start();
    }

    public void send(String recipient, String text) {
        output.println(recipient + ": " + text);
    }

    public void requestUsers() {
        output.println("users");
    }

    public String getUsername() {
        return username;
    }

    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }
}
