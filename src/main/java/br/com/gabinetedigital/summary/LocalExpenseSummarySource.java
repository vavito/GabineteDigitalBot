package br.com.gabinetedigital.summary;

import java.sql.Date;
import java.time.LocalTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads expenses already stored by the application for the requested local date. */
@Component
public class LocalExpenseSummarySource implements SummarySource {
    private final JdbcTemplate jdbc;

    public LocalExpenseSummarySource(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.EXPENSES;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        List<SummaryItem> items = jdbc.query("""
            select e.id, e.description, e.amount, e.currency, e.category, e.payer, b.name as business_name
            from expenses e join businesses b on b.id = e.business_id
            where e.deleted_at is null and e.occurred_on = ?
            order by e.id
            limit 100
            """, (rs, row) -> {
            String detail = rs.getString("currency") + " " + rs.getBigDecimal("amount").toPlainString()
                + " · " + rs.getString("category") + " · " + rs.getString("business_name")
                + " · pago por " + rs.getString("payer");
            return new SummaryItem(rs.getObject("id").toString(), rs.getString("description"), detail,
                request.date().atTime(LocalTime.NOON).atZone(request.timeZone()).toInstant());
        }, Date.valueOf(request.date()));
        return SummarySourceResult.available(sourceId(), items, "Despesas do dia consultadas no app; máximo de 100 itens.", false);
    }
}
