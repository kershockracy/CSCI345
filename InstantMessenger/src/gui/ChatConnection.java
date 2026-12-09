package gui;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class ChatConnection {

    private static final int TEXT_MESSAGE = 1;
    private static final int SEND_FILE = 2;
    private static final int FILE_RESPONSE = 3;

    private static final int SERVER_MESSAGE = 1;
    private static final int FILE_OFFER = 2;
    private static final int FILE_START = 4;

    public static final long MAX_FILE_SIZE = 1024L * 1024L * 1024L;

    public record FileOffer(String id, String sender, String fileName, long length, String checksum) {
    }

    public interface Listener {
        void onMessage(String message);

        void onFileOffer(FileOffer offer);

        void onFileReceived(FileOffer offer, Path savedTo, boolean verified);

        void onClosed();
    }

    private final Socket socket;
    private final DataInputStream input;
    private final DataOutputStream output;
    private final String username;
    private final Map<String, Path> pendingDownloads = new ConcurrentHashMap<>();
    private final AtomicInteger uploadsInProgress = new AtomicInteger();
    // Writes run in the background so a pending file can't freeze the UI.
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chat-writer");
        t.setDaemon(true);
        return t;
    });

    private ChatConnection(Socket socket, DataInputStream input, DataOutputStream output, String username) {
        this.socket = socket;
        this.input = input;
        this.output = output;
        this.username = username;
    }

    public static ChatConnection login(String host, int port, String username, String password)
            throws IOException {
        username = username.trim();
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 5000);
            DataInputStream input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

            output.writeUTF(username);
            output.writeUTF(password);
            output.flush();

            String result;
            try {
                result = input.readUTF();
            } catch (EOFException e) {
                throw new IOException("The server closed the connection.");
            }
            if (!("Welcome " + username + "!").equals(result)) {
                throw new IOException(result);
            }
            return new ChatConnection(socket, input, output, username);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    public void listen(Listener listener) {
        Thread reader = new Thread(() -> {
            try {
                while (true) {
                    int frame = input.readUnsignedByte();
                    if (frame == SERVER_MESSAGE) {
                        listener.onMessage(input.readUTF());
                    } else if (frame == FILE_OFFER) {
                        listener.onFileOffer(readOffer());
                    } else if (frame == FILE_START) {
                        FileOffer offer = readOffer();
                        Path target = pendingDownloads.remove(offer.id());
                        boolean verified = receiveFile(offer, target);
                        listener.onFileReceived(offer, target, verified);
                    } else {
                        throw new IOException("Unknown server frame: " + frame);
                    }
                }
            } catch (IOException ignored) {
            }
            writer.shutdownNow();
            listener.onClosed();
        }, "chat-reader");
        reader.setDaemon(true);
        reader.start();
    }

    public void send(String recipient, String text) {
        write(() -> {
            output.writeByte(TEXT_MESSAGE);
            output.writeUTF(recipient + ": " + text);
        });
    }

    public void requestUsers() {
        if (uploadsInProgress.get() > 0) {
            return;
        }
        write(() -> {
            output.writeByte(TEXT_MESSAGE);
            output.writeUTF("users");
        });
    }

    public void sendFile(String recipient, Path file, Consumer<IOException> onError) {
        uploadsInProgress.incrementAndGet();
        submit(() -> {
            try {
                String checksum = sha256(file);
                output.writeByte(SEND_FILE);
                output.writeUTF(recipient);
                output.writeUTF(file.getFileName().toString());
                output.writeLong(Files.size(file));
                output.writeUTF(checksum);
                try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                    in.transferTo(output);
                }
                output.flush();
            } catch (IOException e) {
                onError.accept(e);
            } finally {
                uploadsInProgress.decrementAndGet();
            }
        }, () -> {
            uploadsInProgress.decrementAndGet();
            onError.accept(new IOException("Not connected to the server."));
        });
    }

    public void accept(FileOffer offer, Path saveTo) {
        pendingDownloads.put(offer.id(), saveTo);
        respond(offer, true);
    }

    public void decline(FileOffer offer) {
        respond(offer, false);
    }

    public String getUsername() {
        return username;
    }

    public void close() {
        writer.shutdownNow();
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private void respond(FileOffer offer, boolean accepted) {
        write(() -> {
            output.writeByte(FILE_RESPONSE);
            output.writeUTF(offer.id());
            output.writeBoolean(accepted);
        });
    }

    private interface Write {
        void run() throws IOException;
    }

    private void write(Write action) {
        submit(() -> {
            try {
                action.run();
                output.flush();
            } catch (IOException ignored) {
            }
        }, () -> {
        });
    }

    private void submit(Runnable task, Runnable onRejected) {
        try {
            writer.execute(task);
        } catch (RejectedExecutionException e) {
            onRejected.run();
        }
    }

    private FileOffer readOffer() throws IOException {
        return new FileOffer(input.readUTF(), input.readUTF(), input.readUTF(), input.readLong(), input.readUTF());
    }

    private boolean receiveFile(FileOffer offer, Path target) throws IOException {
        OutputStream out = null;
        if (target != null) {
            try {
                Path parent = target.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                out = new BufferedOutputStream(Files.newOutputStream(target));
            } catch (IOException e) {
                out = null;
            }
        }

        MessageDigest digest = newDigest();
        byte[] buffer = new byte[8192];
        long remaining = offer.length();
        boolean writeFailed = false;
        while (remaining > 0) {
            int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count == -1) {
                closeQuietly(out);
                throw new EOFException("Connection ended during file transfer");
            }
            digest.update(buffer, 0, count);
            if (out != null && !writeFailed) {
                try {
                    out.write(buffer, 0, count);
                } catch (IOException e) {
                    writeFailed = true;
                }
            }
            remaining -= count;
        }
        if (out == null) {
            return false;
        }
        try {
            out.close();
        } catch (IOException e) {
            writeFailed = true;
        }
        boolean verified = !writeFailed && toHex(digest.digest()).equalsIgnoreCase(offer.checksum());
        if (!verified) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
            }
        }
        return verified;
    }

    private static void closeQuietly(OutputStream out) {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return toHex(digest.digest());
    }

    private static MessageDigest newDigest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            result.append(String.format("%02x", b & 0xff));
        }
        return result.toString();
    }
}
