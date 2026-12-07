package gui;

import java.util.Arrays;
import java.util.List;

public record ServerMessage(Type type, String sender, String text, List<String> users) {

    public enum Type { CHAT, USERS, SENT, SYSTEM }

    private static final String USERS_PREFIX = "Online users: [";

    public static ServerMessage parse(String line) {
        if (line.startsWith(USERS_PREFIX) && line.endsWith("]")) {
            String inner = line.substring(USERS_PREFIX.length(), line.length() - 1).trim();
            List<String> users = inner.isEmpty()
                    ? List.of()
                    : Arrays.stream(inner.split(",")).map(String::trim).toList();
            return new ServerMessage(Type.USERS, null, null, users);
        }
        if (line.startsWith("Sent to ")) {
            return new ServerMessage(Type.SENT, null, line.substring(8), List.of());
        }
        // Server usage hint, not a chat.
        int colon = line.indexOf(": ");
        if (colon > 0 && !line.startsWith("Use: ")) {
            return new ServerMessage(Type.CHAT, line.substring(0, colon), line.substring(colon + 2), List.of());
        }
        return new ServerMessage(Type.SYSTEM, null, line, List.of());
    }
}
