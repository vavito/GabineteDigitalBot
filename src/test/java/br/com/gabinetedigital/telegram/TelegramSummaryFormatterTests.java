package br.com.gabinetedigital.telegram;

import br.com.gabinetedigital.summary.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class TelegramSummaryFormatterTests {
    @Test void dailySummaryCombinesSourcesAndKeepsButtonsForVisibleItems() {
        var legal = java.util.stream.IntStream.rangeClosed(1, 16)
            .mapToObj(id -> new SummaryItem(Integer.toString(id), "Intimação", "Fatal: 24/10/2026", null))
            .toList();
        var calendar = List.of(new SummaryItem("calendar:1", "Consulta", "15:00–16:00", null,
            "https://www.google.com/calendar/event?eid=abc"));
        var snapshot = new SummarySnapshot(new SummaryRequest(LocalDate.of(2026, 10, 24),
            ZoneId.of("America/Sao_Paulo")), Instant.now(), List.of(
                SummarySourceResult.available(SummarySourceId.GOOGLE_CALENDAR, calendar, "", false),
                SummarySourceResult.available(SummarySourceId.LEGAL_DEADLINES, legal, "", false)));
        var mapper = new tools.jackson.databind.ObjectMapper();
        var pages = new TelegramSummaryFormatter().pages(snapshot, mapper);

        assertThat(pages).hasSize(1);
        var page = pages.getFirst();
        assertThat(page.content()).contains("Google Agenda", "Consulta", "Projuris", "Intimação", "Mais ");
        assertThat(page.markup()).contains("https://www.google.com/calendar/event?eid=abc", "projuris:desc:1")
            .doesNotContain("projuris:desc:16");
    }

    @Test void longSourceCannotHideOtherSourceAvailabilityAndTruncationIsExplicit() {
        var items = new ArrayList<SummaryItem>();
        for (int i = 0; i < 100; i++)
            items.add(new SummaryItem("item-" + i, "😀".repeat(200), "Detalhes ".repeat(100), null));
        var snapshot = new SummarySnapshot(new SummaryRequest(LocalDate.of(2026, 10, 24), ZoneId.of("America/Sao_Paulo")),
            Instant.now(), List.of(
                SummarySourceResult.available(SummarySourceId.TASKS, items, "Consulta limitada a 100 itens.", true),
                SummarySourceResult.disconnected(SummarySourceId.GMAIL, "Nao conectado."),
                SummarySourceResult.error(SummarySourceId.GOOGLE_CALENDAR, "Erro privado nao divulgado.")));
        String text = new TelegramSummaryFormatter().format(snapshot);
        assertThat(text).contains("24/10/2026", "Gmail: não conectada", "Google Agenda: falha", "[SIMULADO]", "Resumo reduzido");
        assertThat(text).doesNotContain("Erro privado nao divulgado");
        assertThat(text.codePointCount(0, text.length())).isLessThan(3900);
    }
}
