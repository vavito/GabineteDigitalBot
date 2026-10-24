package br.com.gabinetedigital.telegram;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.zip.ZipInputStream;
import org.springframework.stereotype.Component;

@Component
public class TelegramAttachmentValidator {
    public ValidatedAttachment validate(TelegramAttachmentRecord attachment, byte[] bytes, long maxBytes) {
        if (attachment == null || bytes == null || bytes.length == 0 || bytes.length > maxBytes)
            throw new TelegramAttachmentException("Arquivo ausente ou acima do limite permitido.", true);
        String extension = extension(attachment.originalFileName());
        String declared = attachment.declaredMimeType() == null ? "" : attachment.declaredMimeType().toLowerCase(Locale.ROOT);
        return switch (attachment.kind()) {
            case PHOTO -> image(bytes);
            case DOCUMENT -> document(bytes, extension, declared);
            case AUDIO -> audio(bytes, extension, declared, false);
            case VOICE -> audio(bytes, extension, declared, true);
        };
    }

    private static ValidatedAttachment image(byte[] bytes) {
        if (starts(bytes, new int[]{0xFF, 0xD8, 0xFF})) return new ValidatedAttachment("jpg", "image/jpeg");
        if (starts(bytes, new int[]{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}))
            return new ValidatedAttachment("png", "image/png");
        throw new TelegramAttachmentException("A foto não está em um formato aceito.", true);
    }

    private static ValidatedAttachment document(byte[] bytes, String extension, String declared) {
        if (starts(bytes, new int[]{0xFF, 0xD8, 0xFF})
            && (extension.equals("jpg") || extension.equals("jpeg") || declared.equals("image/jpeg")))
            return new ValidatedAttachment("jpg", "image/jpeg");
        if (starts(bytes, new int[]{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A})
            && (extension.equals("png") || declared.equals("image/png")))
            return new ValidatedAttachment("png", "image/png");
        if (starts(bytes, new int[]{0x25, 0x50, 0x44, 0x46, 0x2D})
            && (extension.equals("pdf") || declared.equals("application/pdf")))
            return new ValidatedAttachment("pdf", "application/pdf");
        if (starts(bytes, new int[]{0x50, 0x4B, 0x03, 0x04})
            && (extension.equals("docx") || declared.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
            && hasWordDocument(bytes))
            return new ValidatedAttachment("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        throw new TelegramAttachmentException("O documento não é PDF ou DOCX válido.", true);
    }

    private static ValidatedAttachment audio(byte[] bytes, String extension, String declared, boolean voice) {
        if (starts(bytes, new int[]{0x4F, 0x67, 0x67, 0x53}) && (voice || extension.equals("ogg")
            || declared.equals("audio/ogg") || declared.equals("application/ogg")))
            return new ValidatedAttachment("ogg", "audio/ogg");
        if (!voice && (extension.equals("mp3") || declared.equals("audio/mpeg"))
            && (starts(bytes, new int[]{0x49, 0x44, 0x33}) || (bytes.length > 1 && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xE0) == 0xE0)))
            return new ValidatedAttachment("mp3", "audio/mpeg");
        if (!voice && (extension.equals("m4a") || declared.equals("audio/mp4") || declared.equals("audio/x-m4a"))
            && bytes.length > 11 && bytes[4] == 'f' && bytes[5] == 't' && bytes[6] == 'y' && bytes[7] == 'p')
            return new ValidatedAttachment("m4a", "audio/mp4");
        throw new TelegramAttachmentException("O áudio não está em um formato aceito.", true);
    }

    private static boolean hasWordDocument(byte[] bytes) {
        boolean contentTypes = false;
        boolean documentXml = false;
        long expanded = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            var entry = zip.getNextEntry();
            byte[] buffer = new byte[8192];
            while (entry != null) {
                if (entry.getName().equals("[Content_Types].xml")) contentTypes = true;
                if (entry.getName().equals("word/document.xml")) documentXml = true;
                int read;
                while ((read = zip.read(buffer)) >= 0) {
                    expanded += read;
                    if (expanded > 50L * 1024 * 1024) return false;
                }
                if (contentTypes && documentXml) return true;
                entry = zip.getNextEntry();
            }
        } catch (IOException invalidZip) {
            return false;
        }
        return contentTypes && documentXml;
    }

    private static String extension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean starts(byte[] bytes, int[] signature) {
        if (bytes.length < signature.length) return false;
        for (int index = 0; index < signature.length; index++)
            if ((bytes[index] & 0xFF) != signature[index]) return false;
        return true;
    }
}
