package br.com.gabinetedigital.summary;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads pending tasks already stored by the application. */
@Component
@ConditionalOnProperty(prefix = "app.local.tasks", name = "enabled", havingValue = "true")
public class LocalTaskSummarySource implements SummarySource {
    private final JdbcTemplate jdbc;

    public LocalTaskSummarySource(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.TASKS;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        List<SummaryItem> items = jdbc.query("""
            select t.id, t.description, t.priority, t.due_at, b.name as business_name
            from tasks t left join businesses b on b.id = t.business_id
            where t.status = 'PENDING'
            order by t.due_at nulls last, t.id
            limit 100
            """, (rs, row) -> {
            Timestamp dueAt = rs.getTimestamp("due_at");
            String businessName = rs.getString("business_name");
            String detail = "Prioridade " + rs.getString("priority")
                + (businessName == null ? " · sem negócio" : " · " + businessName);
            return new SummaryItem(rs.getObject("id").toString(), rs.getString("description"), detail,
                dueAt == null ? null : dueAt.toInstant());
        });
        return SummarySourceResult.available(sourceId(), items, "Tarefas pendentes consultadas no app; máximo de 100 itens.", false);
    }
}
