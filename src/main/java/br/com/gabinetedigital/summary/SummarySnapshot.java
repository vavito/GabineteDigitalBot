package br.com.gabinetedigital.summary;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record SummarySnapshot(SummaryRequest request, Instant generatedAt, List<SummarySourceResult> sources) {
    public SummarySnapshot {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(generatedAt, "generatedAt");
        sources = List.copyOf(sources);
    }
}
