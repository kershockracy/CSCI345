import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Multi-client TCP server for text messaging and binary file forwarding. */
public class Server {
    private static final int PORT = 6000;
    private static final int TEXT_MESSAGE = 1;
    private static final int SEND_FILE = 2;
    private static final int FILE_RESPONSE = 3;
    private static final int SERVER_MESSAGE = 1;
    private static final int FILE_OFFER = 2;
    private static final int FILE_START = 4;

    private static final ConcurrentHashMap<String, ClientConnection> onlineClients = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<Boolean>> pendingTransfers = new ConcurrentHashMap<>();

    public static void main(String[] args) {
        try (ServerSocket server = new ServerSocket(PORT)) {
            System.out.println("Server running on port " + PORT);
            while (true) {
                Socket client = server.accept();
                System.out.println("Client connected: " + client.getRemoteSocketAddress());
                new Thread(() -> handleClient(client), "client-handler").start();
            }
        } catch (IOException e) {
            System.out.println("Server error: " + e.getMessage());
        }
    }

    private static void handleClient(Socket socket) {
        String username = null;
        ClientConnection connection = null;
        try (Socket client = socket;
             DataInputStream input = new DataInputStream(new BufferedInputStream(client.getInputStream()));
             DataOutputStream output = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()))) {

            String requestedUsername = input.readUTF();
            String password = input.readUTF();
            boolean validUsername = "alice".equals(requestedUsername) || "bob".equals(requestedUsername);
            if (!validUsername || !"1234".equals(password)) {
                synchronized (output) { output.writeUTF("Login failed: Incorrect username or password."); output.flush(); }
                System.out.println("Failed login attempt: " + requestedUsername);
                return;
            }

            username = requestedUsername;
            connection = new ClientConnection(username, output);
            if (onlineClients.putIfAbsent(username, connection) != null) {
                synchronized (output) { output.writeUTF("Username already in use."); output.flush(); }
                return;
            }

            synchronized (output) { output.writeUTF("Welcome " + username + "!"); output.flush(); }
            System.out.println("User connected: " + username);
            broadcast("[SERVER] " + username + " is now online.");

            while (true) {
                int frame = input.readUnsignedByte();
                if (frame == TEXT_MESSAGE) {
                    handleTextMessage(username, input.readUTF(), connection);
                } else if (frame == SEND_FILE) {
                    handleFileTransfer(username, input, connection);
                } else if (frame == FILE_RESPONSE) {
                    String transferId = input.readUTF();
                    boolean accepted = input.readBoolean();
                    CompletableFuture<Boolean> response = pendingTransfers.get(transferId);
                    if (response != null) response.complete(accepted);
                } else {
                    throw new IOException("Unknown client frame: " + frame);
                }
            }
        } catch (EOFException e) {
            // Normal client disconnect.
        } catch (IOException e) {
            System.out.println("Client connection error (" + username + "): " + e.getMessage());
        } finally {
            if (username != null && connection != null) {
                onlineClients.remove(username, connection);
                broadcast("[SERVER] " + username + " is now offline.");
                System.out.println(username + " disconnected.");
            }
        }
    }

    private static void handleTextMessage(String sender, String message, ClientConnection senderConnection) throws IOException {
        if (message.equalsIgnoreCase("users")) {
            sendMessage(senderConnection, "Online users: " + onlineClients.keySet());
            return;
        }
        String[] parts = message.split(":", 2);
        if (parts.length != 2 || parts[0].trim().isEmpty() || parts[1].trim().isEmpty()) {
            sendMessage(senderConnection, "Use: username: message");
            return;
        }
        String recipient = parts[0].trim();
        String text = parts[1].trim();
        ClientConnection receiver = onlineClients.get(recipient);
        if (receiver == null) {
            sendMessage(senderConnection, recipient + " is not online.");
            return;
        }
        try {
            sendMessage(receiver, sender + ": " + text);
            sendMessage(senderConnection, "Sent to " + recipient);
            System.out.println(sender + " to " + recipient + ": " + text);
        } catch (IOException e) {
            onlineClients.remove(recipient, receiver);
            sendMessage(senderConnection, recipient + " disconnected; message was not delivered.");
        }
    }

    private static void handleFileTransfer(String sender, DataInputStream senderInput,
                                           ClientConnection senderConnection) throws IOException {
        String recipient = senderInput.readUTF();
        String fileName = senderInput.readUTF();
        long fileLength = senderInput.readLong();
        String checksum = senderInput.readUTF();
        if (fileLength < 0 || fileLength > 1024L * 1024L * 1024L) {
            sendMessage(senderConnection, "File rejected: invalid size (maximum 1 GB).");
            throw new IOException("Invalid file size");
        }
        if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\")) {
            sendMessage(senderConnection, "File rejected: invalid file name.");
            throw new IOException("Invalid file name");
        }

        if (sender.equals(recipient)) {
            sendMessage(senderConnection, "You cannot send a file to yourself.");
            discardBytes(senderInput, fileLength);
            return;
        }

        ClientConnection receiver = onlineClients.get(recipient);
        if (receiver == null) {
            sendMessage(senderConnection, recipient + " is not online. File was not sent.");
            // Client will only start streaming after it has sent the header;
            // drain the announced payload to preserve protocol alignment.
            discardBytes(senderInput, fileLength);
            return;
        }

        String transferId = UUID.randomUUID().toString();
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        pendingTransfers.put(transferId, decision);
        try {
            sendOffer(receiver, transferId, sender, fileName, fileLength, checksum);
            Boolean accepted;
            try {
                accepted = decision.get(2, TimeUnit.MINUTES);
            } catch (Exception e) {
                accepted = false;
            }
            if (!Boolean.TRUE.equals(accepted)) {
                sendMessage(senderConnection, "" + recipient + " declined the file or did not respond. File was not sent.");
                discardBytes(senderInput, fileLength);
                return;
            }

            MessageDigest digest = sha256Digest();
            synchronized (receiver.output) {
                receiver.output.writeByte(FILE_START);
                receiver.output.writeUTF(transferId);
                receiver.output.writeUTF(sender);
                receiver.output.writeUTF(fileName);
                receiver.output.writeLong(fileLength);
                receiver.output.writeUTF(checksum);
                receiver.output.flush();

                byte[] buffer = new byte[8192];
                long remaining = fileLength;
                while (remaining > 0) {
                    int count = senderInput.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (count == -1) throw new EOFException("Sender disconnected during file transfer");
                    digest.update(buffer, 0, count);
                    receiver.output.write(buffer, 0, count);
                    remaining -= count;
                }
                receiver.output.flush();
            }

            String actualChecksum = toHex(digest.digest());
            if (!actualChecksum.equalsIgnoreCase(checksum)) {
                sendMessage(senderConnection, "File transfer failed: SHA-256 did not match.");
            } else {
                sendMessage(senderConnection, "File successfully delivered to " + recipient + ": " + fileName);
                System.out.println("File transferred: " + sender + " -> " + recipient + " (" + fileName + ")");
            }
        } catch (IOException e) {
            sendMessage(senderConnection, "File transfer failed: recipient disconnected or network error.");
            throw e;
        } finally {
            pendingTransfers.remove(transferId);
        }
    }

    private static void sendOffer(ClientConnection receiver, String id, String sender,
                                  String fileName, long length, String checksum) throws IOException {
        synchronized (receiver.output) {
            receiver.output.writeByte(FILE_OFFER);
            receiver.output.writeUTF(id);
            receiver.output.writeUTF(sender);
            receiver.output.writeUTF(fileName);
            receiver.output.writeLong(length);
            receiver.output.writeUTF(checksum);
            receiver.output.flush();
        }
    }

    private static void sendMessage(ClientConnection client, String message) throws IOException {
        synchronized (client.output) {
            client.output.writeByte(SERVER_MESSAGE);
            client.output.writeUTF(message);
            client.output.flush();
        }
    }

    private static void broadcast(String message) {
        for (ClientConnection client : onlineClients.values()) {
            try { sendMessage(client, message); }
            catch (IOException e) { onlineClients.remove(client.username, client); }
        }
    }

    private static void discardBytes(DataInputStream input, long length) throws IOException {
        byte[] buffer = new byte[8192];
        long remaining = length;
        while (remaining > 0) {
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count == -1) throw new EOFException("Sender disconnected before file was read");
            remaining -= count;
        }
    }

    private static MessageDigest sha256Digest() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IOException("SHA-256 unavailable", e); }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static class ClientConnection {
        final String username;
        final DataOutputStream output;
        ClientConnection(String username, DataOutputStream output) {
            this.username = username;
            this.output = output;
        }
    }
}
