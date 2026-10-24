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

    private String reduced(StringBuilder text) {
        return text.append("\n[Resumo reduzido: existem informações adicionais nas fontes.]").toString();
    }

    static String clean(String value, int maxCodePoints) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        int count = clean.codePointCount(0, clean.length());
        return count <= maxCodePoints ? clean : clean.substring(0, clean.offsetByCodePoints(0, maxCodePoints)) + "…";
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
