package gui;

import java.util.Arrays;
import java.util.List;

public record ServerMessage(Type type, String sender, String text, List<String> users) {

    public enum Type { CHAT, USERS, SENT, ONLINE, OFFLINE, SYSTEM }

    private static final String USERS_PREFIX = "Online users: [";
    private static final String PRESENCE_PREFIX = "[SERVER] ";

    public static ServerMessage parse(String line) {
        if (line.startsWith(USERS_PREFIX) && line.endsWith("]")) {
            String inner = line.substring(USERS_PREFIX.length(), line.length() - 1).trim();
            List<String> users = inner.isEmpty()
                    ? List.of()
                    : Arrays.stream(inner.split(",")).map(String::trim).toList();
            return new ServerMessage(Type.USERS, null, null, users);
        }
        if (line.startsWith(PRESENCE_PREFIX)) {
            String rest = line.substring(PRESENCE_PREFIX.length());
            if (rest.endsWith(" is now online.")) {
                return new ServerMessage(Type.ONLINE, rest.substring(0, rest.indexOf(' ')), null, List.of());
            }
            if (rest.endsWith(" is now offline.")) {
                return new ServerMessage(Type.OFFLINE, rest.substring(0, rest.indexOf(' ')), null, List.of());
            }
        }
        if (line.startsWith("Sent to ")) {
            return new ServerMessage(Type.SENT, null, line.substring(8), List.of());
        }
        // Usernames have no spaces; notices like "File rejected: ..." do.
        int colon = line.indexOf(": ");
        if (colon > 0) {
            String sender = line.substring(0, colon);
            if (!sender.contains(" ") && !sender.equals("Use")) {
                return new ServerMessage(Type.CHAT, sender, line.substring(colon + 2), List.of());
            }
        }
        return new ServerMessage(Type.SYSTEM, null, line, List.of());
    }
}
