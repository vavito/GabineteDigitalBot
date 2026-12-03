package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.summary.*;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Component;

/** Deterministic formatting: source failures remain visible and no LLM call is needed for delivery. */
@Component
public class TelegramSummaryFormatter {
    public String format(SummarySnapshot snapshot) {
        var text = new StringBuilder("Resumo diário — ")
            .append(snapshot.request().date().format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
            .append("\nFuso: ").append(snapshot.request().timeZone().getId()).append("\n\nFontes:\n");
        for (var source : snapshot.sources()) {
            text.append("• ").append(label(source.source())).append(": ").append(switch (source.status()) {
                case AVAILABLE -> source.items().isEmpty() ? "sem itens" : source.items().size() + " item(ns)";
                case DISCONNECTED -> "não conectada";
                case ERROR -> "falha na consulta";
            });
            if (source.simulated()) text.append(" [SIMULADO]");
            text.append("\n");
        }
        var time = DateTimeFormatter.ofPattern("dd/MM HH:mm").withZone(snapshot.request().timeZone());
        for (var source : snapshot.sources()) {
            if (source.status() != SummarySourceStatus.AVAILABLE) continue;
            String heading = "\n" + label(source.source()) + ": " + clean(source.message(), 120) + "\n";
            if (text.length() + heading.length() > 3300) return reduced(text);
            text.append(heading);
            for (var item : source.items()) {
                String line = "• " + clean(item.title(), 160) + "\n  " + clean(item.detail(), 220)
                    + (item.relevantAt() == null ? "" : " — " + time.format(item.relevantAt())) + "\n";
                if (text.length() + line.length() > 3300) return reduced(text);
                text.append(line);
            }
        }
        return text.toString();
    }

    record Page(String content, String markup) {}

    java.util.List<Page> pages(SummarySnapshot snapshot, tools.jackson.databind.ObjectMapper mapper) {
        String date = snapshot.request().date().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        var text = new StringBuilder("Resumo diário · ").append(date);
        var keyboard = mapper.createObjectNode();
        var buttons = keyboard.putArray("inline_keyboard");
        int sectionBudget = 3500 / Math.max(1, snapshot.sources().size());
        for (var source : snapshot.sources()) {
            boolean legal = source.source() == SummarySourceId.LEGAL_DEADLINES;
            boolean tasks = source.source() == SummarySourceId.TASKS;
            String category = switch (source.source()) {
                case LEGAL_DEADLINES -> "⚖️ Projuris";
                case TASKS -> "☑️ Google Agenda · Tarefas";
                default -> "🗓 Google Agenda · Eventos";
            };
            var section = new StringBuilder(category);
            if (source.status() != SummarySourceStatus.AVAILABLE) {
                section.append(source.status() == SummarySourceStatus.DISCONNECTED
                    ? "\nConexão indisponível." : "\nNão consegui consultar esta fonte.");
            } else if (source.items().isEmpty()) {
                section.append("\nNenhum item para hoje.");
            } else {
                int total = source.items().size();
                section.append(" · ").append(total).append(total == 1 ? " item" : " itens");
                if (source.simulated()) section.append(" [SIMULADO]");
                if (source.message().startsWith("Agenda indisponível"))
                    section.append("\n").append(clean(source.message(), 120));
                int shown = 0;
                for (var item : source.items()) {
                    var entry = new StringBuilder("\n\n").append(shown + 1).append(". ")
                        .append(clean(item.title(), 80));
                    if (legal) {
                        entry.append(" · #").append(item.id());
                        appendLegalFields(entry, clean(item.detail(), 300));
                    } else if (tasks) {
                        for (String field : item.detail().split(" \\| ", 2))
                            entry.append("\n").append(clean(field, 150));
                    } else {
                        entry.append("\nHorário: ").append(clean(item.detail(), 80));
                    }
                    if (shown == 15 || section.length() + entry.length() > sectionBudget - 80) break;
                    section.append(entry);
                    shown++;
                    if (legal && item.id().matches("[0-9]{1,18}")) {
                        buttons.addArray().addObject().put("text", "Ver descrição #" + item.id())
                            .put("callback_data", "projuris:desc:" + item.id());
                    } else if (!tasks && !legal && item.link() != null && item.link().matches(
                        "https://(?:www\\.google\\.com/calendar/|calendar\\.google\\.com/)[^\\s]+")) {
                        buttons.addArray().addObject().put("text", "Abrir evento · " + shown)
                            .put("url", item.link());
                    }
                }
                if (shown < total) section.append("\n\nMais ").append(total - shown)
                    .append(" item(ns) na fonte.");
            }
            text.append("\n\n").append(section);
        }
        return java.util.List.of(new Page(text.toString(), buttons.isEmpty() ? null : keyboard.toString()));
    }

    private static void appendLegalFields(StringBuilder text, String detail) {
        for (String field : detail.split(" \\| ")) {
            String value = field.strip();
            if (value.startsWith("Status:") || value.startsWith("Prevista:") || value.startsWith("Fatal:")
                || value.startsWith("Cliente:") || value.startsWith("Processo:"))
                text.append("\n").append(value);
        }
    }

    private String reduced(StringBuilder text) {
        return text.append("\n[Resumo reduzido: existem informações adicionais nas fontes.]").toString();
    }

    static String clean(String value, int maxLength) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        if (clean.length() <= maxLength) return clean;
        int end = maxLength - 1;
        if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;
        return clean.substring(0, end) + "…";
    }

    private String label(SummarySourceId source) {
        return switch (source) {
            case TASKS -> "Tarefas";
            case REMINDERS -> "Lembretes";
            case EXPENSES -> "Despesas";
            case BUSINESS_FINANCES -> "Finanças dos negócios";
            case PERSONAL_FINANCES -> "Finanças pessoais";
            case GOOGLE_CALENDAR -> "Google Agenda";
            case GMAIL -> "Gmail";
            case LEGAL_DEADLINES -> "Prazos jurídicos";
        };
    }
}
