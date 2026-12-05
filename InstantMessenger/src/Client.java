import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Scanner;

/**
 * Console client for the Instant Messenger.
 *
 * Commands:
 *   users                         - list online users
 *   bob: Hello                    - send a text message to bob
 *   /send bob C:\\files\\test.pdf - offer a file to bob
 *   quit                          - disconnect
 *
 * File transfers are binary-safe and verified with SHA-256.
 */
public class Client {
    private static final String SERVER_ADDRESS = "localhost";
    private static final int PORT = 6000;

    // Frames sent from client to server.
    private static final int TEXT_MESSAGE = 1;
    private static final int SEND_FILE = 2;
    private static final int FILE_RESPONSE = 3;

    // Frames received from server.
    private static final int SERVER_MESSAGE = 1;
    private static final int FILE_OFFER = 2;
    private static final int FILE_START = 4;

    private static final Object OUTPUT_LOCK = new Object();
    private static final Object KEYBOARD_LOCK = new Object();
    private static DataOutputStream output;
    private static final Scanner keyboard = new Scanner(System.in);

    public static void main(String[] args) {
        String serverAddress = args.length > 0 ? args[0] : SERVER_ADDRESS;

        try (Socket socket = new Socket(serverAddress, PORT);
             DataInputStream input = new DataInputStream(
                     new BufferedInputStream(socket.getInputStream()));
             DataOutputStream socketOutput = new DataOutputStream(
                     new BufferedOutputStream(socket.getOutputStream()))) {

            output = socketOutput;
            System.out.println("Connected to server!");

            String username = prompt("Enter username: ").trim();
            sendLoginText(username);
            String password = prompt("Enter password: ");
            sendLoginText(password);

            String loginResult = input.readUTF();
            System.out.println(loginResult);
            if (!loginResult.equals("Welcome " + username + "!")) {
                return;
            }

            Thread receiver = new Thread(() -> listenForServer(input), "server-listener");
            receiver.setDaemon(true);
            receiver.start();

            System.out.println("Commands: users | username: message | /send username file-path | quit");
            while (true) {
                String line = prompt("> ");
                if (line.equalsIgnoreCase("quit")) {
                    break;
                }
                if (line.equalsIgnoreCase("users")) {
                    sendText("users");
                } else if (line.startsWith("/send ")) {
                    handleSendCommand(line);
                } else if (!line.trim().isEmpty()) {
                    sendText(line);
                }
            }
        } catch (EOFException e) {
            System.out.println("Server closed the connection.");
        } catch (IOException e) {
            System.out.println("Connection failed: " + e.getMessage());
        }
    }

    private static void sendLoginText(String value) throws IOException {
        synchronized (OUTPUT_LOCK) {
            output.writeUTF(value);
            output.flush();
        }
    }

    private static String prompt(String message) {
        synchronized (KEYBOARD_LOCK) {
            System.out.print(message);
            return keyboard.nextLine();
        }
    }

    private static void sendText(String message) throws IOException {
        synchronized (OUTPUT_LOCK) {
            output.writeByte(TEXT_MESSAGE);
            output.writeUTF(message);
            output.flush();
        }
    }

    private static void handleSendCommand(String command) {
        // Keep the remainder as the path so paths containing spaces work.
        String remainder = command.substring("/send ".length()).trim();
        int separator = remainder.indexOf(' ');
        if (separator < 1 || separator == remainder.length() - 1) {
            System.out.println("Usage: /send username full-file-path");
            return;
        }

        String recipient = remainder.substring(0, separator).trim();
        Path file = Paths.get(remainder.substring(separator + 1).trim()).toAbsolutePath();
        if (!Files.exists(file) || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            System.out.println("File does not exist or cannot be read: " + file);
            return;
        }

        try {
            sendFile(recipient, file);
            System.out.println("File offer sent to " + recipient + ": " + file.getFileName());
        } catch (IOException e) {
            System.out.println("Could not send file: " + e.getMessage());
        }
    }

    /**
     * GUI integration method. Tyler's attachment button can call this after
     * the user chooses a recipient and a file. The client must already be logged in.
     */
    public static void sendFile(String recipient, Path file) throws IOException {
        if (output == null) throw new IOException("Client is not connected or logged in.");
        if (recipient == null || recipient.trim().isEmpty()) throw new IOException("A recipient is required.");
        if (file == null || !Files.exists(file) || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IOException("File does not exist or cannot be read: " + file);
        }

        long length = Files.size(file);
        String checksum = sha256(file);
        String fileName = file.getFileName().toString();
        synchronized (OUTPUT_LOCK) {
            output.writeByte(SEND_FILE);
            output.writeUTF(recipient.trim());
            output.writeUTF(fileName);
            output.writeLong(length);
            output.writeUTF(checksum);
            output.flush();

            // The server asks the recipient to accept before it forwards bytes.
            // The bytes are buffered by TCP until the server is ready to read them.
            try (java.io.InputStream fileInput = new BufferedInputStream(Files.newInputStream(file))) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = fileInput.read(buffer)) != -1) output.write(buffer, 0, count);
                output.flush();
            }
        }
    }

    private static void listenForServer(DataInputStream input) {
        try {
            while (true) {
                int frame = input.readUnsignedByte();
                if (frame == SERVER_MESSAGE) {
                    System.out.println("\n" + input.readUTF());
                } else if (frame == FILE_OFFER) {
                    receiveOffer(input);
                } else if (frame == FILE_START) {
                    receiveFile(input);
                } else {
                    throw new IOException("Unknown server frame: " + frame);
                }
            }
        } catch (IOException e) {
            System.out.println("\nConnection to server lost: " + e.getMessage());
        }
    }

    private static void receiveOffer(DataInputStream input) throws IOException {
        String transferId = input.readUTF();
        String sender = input.readUTF();
        String fileName = input.readUTF();
        long length = input.readLong();
        String checksum = input.readUTF();

        System.out.println("\nIncoming file from " + sender + ": " + fileName
                + " (" + length + " bytes)");
        String answer = prompt("Accept this file? (yes/no): ").trim();
        boolean accepted = answer.equalsIgnoreCase("yes") || answer.equalsIgnoreCase("y");
        sendFileResponse(transferId, accepted);

        if (accepted) {
            String destination = prompt("Save as (press Enter for ./downloads/" + fileName + "): ").trim();
            Path target = destination.isEmpty()
                    ? Paths.get("downloads").resolve(fileName)
                    : Paths.get(destination);
            // The path is held until the FILE_START frame arrives.
            PendingDownload.set(transferId, target, length, checksum);
            System.out.println("Waiting for file data...");
        } else {
            System.out.println("File declined.");
        }
    }

    private static void sendFileResponse(String transferId, boolean accepted) throws IOException {
        synchronized (OUTPUT_LOCK) {
            output.writeByte(FILE_RESPONSE);
            output.writeUTF(transferId);
            output.writeBoolean(accepted);
            output.flush();
        }
    }

    private static void receiveFile(DataInputStream input) throws IOException {
        String transferId = input.readUTF();
        String sender = input.readUTF();
        String fileName = input.readUTF();
        long length = input.readLong();
        String checksum = input.readUTF();

        PendingDownload.Download download = PendingDownload.take(transferId);
        if (download == null) {
            // This should not happen after an accepted offer. Consume the bytes
            // to keep the stream aligned, then report the protocol problem.
            discardBytes(input, length);
            System.out.println("No save location was registered for " + fileName);
            return;
        }

        Path target = download.path;
        if (download.length != length || !download.checksum.equalsIgnoreCase(checksum)) {
            discardBytes(input, length);
            System.out.println("File metadata did not match the accepted offer.");
            return;
        }

        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.OutputStream fileOutput = new BufferedOutputStream(Files.newOutputStream(target))) {
                byte[] buffer = new byte[8192];
                long remaining = length;
                while (remaining > 0) {
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (count == -1) throw new EOFException("Connection ended during file transfer");
                    fileOutput.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    remaining -= count;
                }
            }
            String actualChecksum = toHex(digest.digest());
            if (!actualChecksum.equalsIgnoreCase(checksum)) {
                Files.deleteIfExists(target);
                System.out.println("File verification failed. The incomplete/corrupt file was deleted.");
            } else {
                System.out.println("File received from " + sender + " and verified: " + target.toAbsolutePath());
            }
        } catch (Exception e) {
            // Consume remaining bytes only if file creation failed before reading.
            System.out.println("Could not save received file: " + e.getMessage());
            throw new IOException("Could not complete incoming file", e);
        }
    }

    private static void discardBytes(DataInputStream input, long length) throws IOException {
        byte[] buffer = new byte[8192];
        long remaining = length;
        while (remaining > 0) {
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count == -1) throw new EOFException("Connection ended during file transfer");
            remaining -= count;
        }
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) digest.update(buffer, 0, count);
            }
            return toHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    /** Keeps the selected destination associated with the server's transfer ID. */
    private static class PendingDownload {
        private static final java.util.Map<String, Download> DOWNLOADS = new java.util.concurrent.ConcurrentHashMap<>();
        static void set(String id, Path path, long length, String checksum) {
            DOWNLOADS.put(id, new Download(path, length, checksum));
        }
        static Download take(String id) { return DOWNLOADS.remove(id); }
        private static class Download {
            final Path path; final long length; final String checksum;
            Download(Path path, long length, String checksum) {
                this.path = path; this.length = length; this.checksum = checksum;
            }
        }
    }
}
