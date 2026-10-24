package br.com.gabinetedigital.summary;

import java.util.List;
import java.util.Objects;

/** An explicit test/demo adapter. It is deliberately not registered as a production Spring bean. */
public final class SimulatedSummarySource implements SummarySource {
    private final SummarySourceResult result;

    private SimulatedSummarySource(SummarySourceResult result) {
        this.result = result;
    }

    public static SimulatedSummarySource withData(SummarySourceId source, List<SummaryItem> items) {
        Objects.requireNonNull(items, "items");
        return new SimulatedSummarySource(SummarySourceResult.available(
            source, items, "Dados ficticios de simulacao; nao correspondem a uma fonte real.", true));
    }

    public static SimulatedSummarySource disconnected(SummarySourceId source, String message) {
        return new SimulatedSummarySource(SummarySourceResult.disconnected(source, message));
    }

    public static SimulatedSummarySource failing(SummarySourceId source) {
        return new SimulatedSummarySource(SummarySourceResult.error(source, "Falha simulada nesta fonte."));
    }

    @Override
    public SummarySourceId sourceId() {
        return result.source();
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        Objects.requireNonNull(request, "request");
        return result;
    }
}
