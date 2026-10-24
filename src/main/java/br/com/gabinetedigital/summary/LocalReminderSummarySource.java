package br.com.gabinetedigital.summary;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads scheduled reminders falling within the requested local day. */
@Component
public class LocalReminderSummarySource implements SummarySource {
    private final JdbcTemplate jdbc;

    public LocalReminderSummarySource(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.REMINDERS;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        List<SummaryItem> items = jdbc.query("""
            select id, description, due_at from reminders
            where status = 'SCHEDULED' and due_at >= ? and due_at < ?
            order by due_at, id
            """, (rs, row) -> {
            Timestamp dueAt = rs.getTimestamp("due_at");
            return new SummaryItem(rs.getObject("id").toString(), rs.getString("description"),
                "Lembrete agendado para " + dueAt.toInstant().atZone(request.timeZone()).toLocalDateTime(),
                dueAt.toInstant());
        }, Timestamp.from(request.startsAt()), Timestamp.from(request.endsAt()));
        return SummarySourceResult.available(sourceId(), items, "Lembretes do dia consultados no app.", false);
    }
}
