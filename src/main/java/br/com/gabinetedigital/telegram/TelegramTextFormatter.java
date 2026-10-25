package br.com.gabinetedigital.telegram;

/** Converts the small Markdown subset commonly emitted by the model to readable Telegram plain text. */
public final class TelegramTextFormatter {
    private TelegramTextFormatter() {}

    public static String plainText(String content) {
        if (content == null) return "";
        String text = content.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replaceAll("(?m)^\\s{0,3}#{1,6}\\s+", "");
        text = text.replaceAll("(?m)^\\s*[-+*]\\s+", "• ");
        text = text.replaceAll("(?<!\\!)\\[([^\\]]+)]\\((https?://[^)]+)\\)", "$1 — $2");
        text = text.replaceAll("(?i)</?(b|strong|i|em|u|s|del|code|pre)>|<br\\s*/?>", "");
        text = text.replace("**", "").replace("__", "").replace("~~", "").replace("`", "");
        text = text.replaceAll("(?<!\\w)\\*([^*\\n]+)\\*(?!\\w)", "$1");
        text = text.replaceAll("(?m)^\\s*[-_]{3,}\\s*$", "");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.strip();
    }
}
