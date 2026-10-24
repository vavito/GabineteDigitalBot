package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.gmail.GmailGateway;
import br.com.gabinetedigital.integration.gmail.GmailQuery;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class GmailSummarySource implements SummarySource {
    private static final int MAX_DAILY_EMAILS = 20;
    private static final int MAX_SNIPPET_CHARACTERS = 350;
    private final GmailGateway gmail;
    private final Clock clock;

    @Autowired
    public GmailSummarySource(GmailGateway gmail) {
        this(gmail, Clock.systemUTC());
    }

    GmailSummarySource(GmailGateway gmail, Clock clock) {
        this.gmail = gmail;
        this.clock = clock;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.GMAIL;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        Instant before = clock.instant();
        var result = gmail.listRecentMessages(new GmailQuery(before.minus(Duration.ofHours(24)), before, MAX_DAILY_EMAILS));
        if (result.status() == IntegrationStatus.DISCONNECTED)
            return SummarySourceResult.disconnected(sourceId(), result.message());
        if (result.status() == IntegrationStatus.ERROR)
            return SummarySourceResult.error(sourceId(), result.message());
        List<SummaryItem> items = result.value().stream().map(message -> {
            String snippet = message.snippet().length() > MAX_SNIPPET_CHARACTERS
                ? message.snippet().substring(0, MAX_SNIPPET_CHARACTERS) : message.snippet();
            String detail = message.sender() + (snippet.isBlank() ? "" : " — " + snippet);
            return new SummaryItem("gmail:" + message.id(), message.subject(), detail, message.receivedAt());
        }).toList();
        return SummarySourceResult.available(sourceId(), items, result.message(), result.simulated());
    }
}
