package br.com.gabinetedigital.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Converts Telegram voice OGG/Opus to an OpenAI-supported MP3 in temporary files. */
final class OggAudioConverter {
    private static final Duration CONVERSION_TIMEOUT = Duration.ofSeconds(90);

    byte[] toMp3(byte[] ogg) {
        Path input = null;
        Path output = null;
        try {
            input = Files.createTempFile("gabinete-audio-", ".ogg");
            output = Files.createTempFile("gabinete-audio-", ".mp3");
            Files.write(input, ogg);
            Process process = new ProcessBuilder("ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-i", input.toString(), "-map", "0:a:0", "-vn", "-t", "600", "-ac", "1", "-ar", "16000",
                "-b:a", "64k", "-f", "mp3", output.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(CONVERSION_TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new AudioTranscriptionException("A conversão do áudio excedeu o limite de tempo.");
            }
            if (process.exitValue() != 0 || Files.size(output) == 0 || Files.size(output) > 25L * 1024 * 1024)
                throw new AudioTranscriptionException("O áudio OGG não pôde ser convertido para transcrição.");
            return Files.readAllBytes(output);
        } catch (AudioTranscriptionException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new AudioTranscriptionException("Não foi possível preparar o áudio OGG para transcrição.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AudioTranscriptionException("A conversão do áudio foi interrompida.");
        } finally {
            delete(input);
            delete(output);
        }
    }

    private static void delete(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); } catch (IOException ignored) { /* Temporary cleanup is best effort. */ }
    }
}
