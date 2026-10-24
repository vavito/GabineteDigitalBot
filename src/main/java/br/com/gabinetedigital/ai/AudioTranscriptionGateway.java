package br.com.gabinetedigital.ai;

public interface AudioTranscriptionGateway {
    String transcribe(byte[] audio, String extension, String mimeType);
}
