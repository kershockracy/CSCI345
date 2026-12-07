package gui;

import javafx.scene.Node;

final class Tw {

    private Tw() {
    }

    static <T extends Node> T tw(T node, String classes) {
        node.getStyleClass().addAll(classes.trim().split("\\s+"));
        return node;
    }
}
