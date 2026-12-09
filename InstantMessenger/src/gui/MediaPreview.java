package gui;

import static gui.Tw.tw;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaException;
import javafx.scene.media.MediaPlayer;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

final class MediaPreview {

    enum Type { IMAGE, AUDIO, OTHER }

    static final String PHOTO_ICON = "M3 5 H21 V19 H3 Z M3 16 L8 11 L13 16 M12 15 L15 12 L21 18 "
            + "M17 9 A1.5 1.5 0 1 1 14 9 A1.5 1.5 0 1 1 17 9";
    static final String MUSIC_ICON = "M9 18 V5 L21 3 V16 M9 18 A3 3 0 1 1 3 18 A3 3 0 1 1 9 18 "
            + "M21 16 A3 3 0 1 1 15 16 A3 3 0 1 1 21 16";
    private static final String PLAY = "M8 5 V19 L19 12 Z";
    private static final String PAUSE = "M7 5 H10 V19 H7 Z M14 5 H17 V19 H14 Z";
    private static final double IMAGE_WIDTH = 280;

    private static final Set<String> IMAGES = Set.of("png", "jpg", "jpeg", "gif", "bmp");
    private static final Set<String> AUDIO = Set.of("mp3", "wav", "m4a", "aac", "aif", "aiff");
    private static final List<MediaPlayer> players = new ArrayList<>();
    private static MediaPlayer playing;

    private MediaPreview() {
    }

    static Type typeOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String ext = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (IMAGES.contains(ext)) {
            return Type.IMAGE;
        }
        return AUDIO.contains(ext) ? Type.AUDIO : Type.OTHER;
    }

    static Node create(Path file, Window owner) {
        return switch (typeOf(file.getFileName().toString())) {
            case IMAGE -> image(file, owner);
            case AUDIO -> audio(file);
            case OTHER -> null;
        };
    }

    static void stopAll() {
        players.forEach(MediaPlayer::dispose);
        players.clear();
        playing = null;
    }

    private static Node image(Path file, Window owner) {
        Image image = new Image(file.toUri().toString(), true);
        ImageView view = new ImageView(image);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setFitWidth(IMAGE_WIDTH);

        Rectangle clip = new Rectangle();
        clip.setArcWidth(16);
        clip.setArcHeight(16);
        view.layoutBoundsProperty().addListener((obs, old, b) -> {
            clip.setWidth(b.getWidth());
            clip.setHeight(b.getHeight());
        });
        view.setClip(clip);

        StackPane box = new StackPane(view);
        box.setAlignment(Pos.CENTER_LEFT);
        image.progressProperty().addListener((obs, old, p) -> {
            if (p.doubleValue() >= 1 && !image.isError()) {
                view.setFitWidth(Math.min(IMAGE_WIDTH, image.getWidth()));
            }
        });
        image.errorProperty().addListener((obs, old, failed) -> {
            if (failed) {
                box.getChildren().setAll(tw(new Label("Can't show this picture."), "text-xs text-gray-500"));
            }
        });

        view.setCursor(Cursor.HAND);
        view.setOnMouseClicked(e -> showFullSize(image, file, owner));
        return box;
    }

    private static void showFullSize(Image image, Path file, Window owner) {
        Rectangle2D screen = Screen.getPrimary().getVisualBounds();
        ImageView view = new ImageView(image);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setFitWidth(Math.min(image.getWidth(), screen.getWidth() * 0.85));
        view.setFitHeight(Math.min(image.getHeight(), screen.getHeight() * 0.85));

        StackPane root = new StackPane(view);
        root.setStyle("-fx-background-color: #0f172a; -fx-padding: 12;");
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle(file.getFileName().toString());
        Scene scene = new Scene(root);
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                stage.close();
            }
        });
        root.setOnMouseClicked(e -> stage.close());
        stage.setScene(scene);
        stage.show();
    }

    private static Node audio(Path file) {
        MediaPlayer player;
        try {
            player = new MediaPlayer(new Media(file.toUri().toString()));
        } catch (MediaException e) {
            return null;
        }
        players.add(player);

        SVGPath icon = tw(new SVGPath(), "icon-fill");
        icon.setContent(PLAY);
        Button play = tw(new Button(), "play-btn");
        play.setGraphic(icon);

        Slider seek = tw(new Slider(0, 1, 0), "seek");
        Label time = tw(new Label("0:00"), "text-xs text-gray-500");
        Label name = tw(new Label(file.getFileName().toString()), "text-sm font-semibold text-gray-900");
        name.setMaxWidth(200);
        HBox.setHgrow(seek, Priority.ALWAYS);

        player.setOnReady(() -> {
            seek.setMax(Math.max(player.getTotalDuration().toSeconds(), 0.1));
            time.setText(clock(Duration.ZERO) + " / " + clock(player.getTotalDuration()));
        });
        player.currentTimeProperty().addListener((obs, old, now) -> {
            if (!seek.isValueChanging()) {
                seek.setValue(now.toSeconds());
            }
            time.setText(clock(now) + " / " + clock(player.getTotalDuration()));
        });
        seek.valueChangingProperty().addListener((obs, was, changing) -> {
            if (!changing) {
                player.seek(Duration.seconds(seek.getValue()));
            }
        });
        seek.setOnMouseReleased(e -> player.seek(Duration.seconds(seek.getValue())));
        player.statusProperty().addListener((obs, old, status) ->
                icon.setContent(status == MediaPlayer.Status.PLAYING ? PAUSE : PLAY));
        player.setOnEndOfMedia(() -> {
            player.stop();
            player.seek(Duration.ZERO);
        });
        player.setOnError(() -> {
            time.setText("Can't play this file.");
            play.setDisable(true);
        });

        play.setOnAction(e -> {
            if (player.getStatus() == MediaPlayer.Status.PLAYING) {
                player.pause();
                return;
            }
            if (playing != null && playing != player) {
                playing.pause();
            }
            playing = player;
            player.play();
        });

        HBox controls = new HBox(10, seek, time);
        controls.setAlignment(Pos.CENTER_LEFT);
        HBox box = tw(new HBox(12, play, new VBox(4, name, controls)), "media-card");
        box.setAlignment(Pos.CENTER_LEFT);
        box.setPrefWidth(320);
        box.setMaxWidth(320);
        return box;
    }

    private static String clock(Duration d) {
        if (d == null || d.isUnknown() || d.isIndefinite()) {
            return "0:00";
        }
        int seconds = (int) Math.floor(d.toSeconds());
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }
}
