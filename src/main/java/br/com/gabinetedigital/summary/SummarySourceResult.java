package br.com.gabinetedigital.summary;

import java.util.List;
import java.util.Objects;

/** Preserves source availability separately from an empty result or a source failure. */
public record SummarySourceResult(
    SummarySourceId source,
    SummarySourceStatus status,
    List<SummaryItem> items,
    String message,
    boolean simulated
) {
    public SummarySourceResult {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(status, "status");
        items = List.copyOf(items == null ? List.of() : items);
        if (status != SummarySourceStatus.AVAILABLE && !items.isEmpty())
            throw new IllegalArgumentException("Somente uma fonte disponivel pode fornecer itens.");
        if (message == null || message.isBlank()) message = status == SummarySourceStatus.AVAILABLE
            ? "Consulta concluida." : "Fonte indisponivel.";
    }

    public static SummarySourceResult available(SummarySourceId source, List<SummaryItem> items,
                                                String message, boolean simulated) {
        return new SummarySourceResult(source, SummarySourceStatus.AVAILABLE, items, message, simulated);
    }

    public static SummarySourceResult disconnected(SummarySourceId source, String message) {
        return new SummarySourceResult(source, SummarySourceStatus.DISCONNECTED, List.of(), message, false);
    }

    public static SummarySourceResult error(SummarySourceId source, String message) {
        return new SummarySourceResult(source, SummarySourceStatus.ERROR, List.of(), message, false);
    }
}
