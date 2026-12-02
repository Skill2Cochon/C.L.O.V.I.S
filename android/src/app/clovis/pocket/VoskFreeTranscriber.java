package app.clovis.pocket;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;

/**
 * Dictée libre par Vosk (comportement d'origine) : un reconnaisseur par dictée, sur le modèle partagé de
 * {@link CommandTranscriber} (qui en reste propriétaire). Ne dépend que de {@code org.vosk.*}.
 */
final class VoskFreeTranscriber implements FreeTranscriber {
    private static final String KEY_TEXT = "\"text\"";

    private final Model model;
    private Recognizer recognizer;
    private final StringBuilder text = new StringBuilder();

    VoskFreeTranscriber(Model model) {
        this.model = model;
    }

    @Override
    public void start() throws IOException {
        abort();
        text.setLength(0);
        recognizer = new Recognizer(model, CommandTranscriber.SAMPLE_RATE);
    }

    @Override
    public void feed(short[] chunk) {
        if (recognizer != null && recognizer.acceptWaveForm(chunk, chunk.length)) {
            append(CommandTranscriber.extractField(recognizer.getResult(), KEY_TEXT));
        }
    }

    @Override
    public String finish() {
        if (recognizer != null) {
            append(CommandTranscriber.extractField(recognizer.getFinalResult(), KEY_TEXT));
        }
        abort();
        return text.toString();
    }

    @Override
    public void abort() {
        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }
    }

    @Override
    public String tailText() {
        return CommandTranscriber.tailOf(recognizer, text);
    }

    @Override
    public String engineName() {
        return "vosk";
    }

    private void append(String piece) {
        if (piece.isEmpty()) {
            return;
        }
        if (text.length() > 0) {
            text.append(' ');
        }
        text.append(piece);
    }
}
