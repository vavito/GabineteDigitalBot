package br.com.gabinetedigital.summary;

import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Collects every expected source independently so one failure does not hide other source states. */
@Service
public class SummarySourcesService {
    private final Map<SummarySourceId, SummarySource> sources;
    private final Clock clock = Clock.systemUTC();

    public SummarySourcesService(List<SummarySource> configuredSources) {
        EnumMap<SummarySourceId, SummarySource> byId = new EnumMap<>(SummarySourceId.class);
        for (SummarySource source : configuredSources) {
            Objects.requireNonNull(source, "source");
            SummarySource previous = byId.putIfAbsent(source.sourceId(), source);
            if (previous != null) throw new IllegalStateException("Mais de um adaptador para " + source.sourceId() + ".");
        }
        this.sources = Map.copyOf(byId);
    }

    public SummarySnapshot collect(SummaryRequest request) {
        Objects.requireNonNull(request, "request");
        List<SummarySourceResult> results = java.util.Arrays.stream(SummarySourceId.values())
            .map(sourceId -> collectOne(sourceId, request)).toList();
        return new SummarySnapshot(request, clock.instant(), results);
    }

    public SummarySnapshot collectDaily(SummaryRequest request) {
        var results = List.of(collectOne(SummarySourceId.GOOGLE_CALENDAR, request),
            collectOne(SummarySourceId.TASKS, request),
            collectOne(SummarySourceId.LEGAL_DEADLINES, request));
        return new SummarySnapshot(request, clock.instant(), results);
    }

    private SummarySourceResult collectOne(SummarySourceId sourceId, SummaryRequest request) {
        SummarySource source = sources.get(sourceId);
        if (source == null) return SummarySourceResult.disconnected(sourceId, "Fonte ainda nao conectada.");
        try {
            SummarySourceResult result = source.read(request);
            if (result == null || result.source() != sourceId)
                return SummarySourceResult.error(sourceId, "Adaptador retornou um resultado invalido.");
            if (result.status() == SummarySourceStatus.ERROR)
                return SummarySourceResult.error(sourceId, "Falha ao consultar esta fonte.");
            return result;
        } catch (RuntimeException failure) {
            return SummarySourceResult.error(sourceId, "Falha ao consultar esta fonte.");
        }
    }
}
