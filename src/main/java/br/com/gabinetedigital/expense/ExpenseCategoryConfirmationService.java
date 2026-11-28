package br.com.gabinetedigital.expense;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ExpenseCategoryConfirmationService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final ExpenseCategoryService categories;
    private final ExpenseService expenses;

    public ExpenseCategoryConfirmationService(JdbcTemplate jdbc, ObjectMapper mapper,
            ExpenseCategoryService categories, ExpenseService expenses) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.categories = categories;
        this.expenses = expenses;
    }

    public record Decision(Expense expense) {}
    private record Pending(String payload, UUID confirmationId) {}

    @Transactional
    public void propose(UUID conversationId, long userId, CreateExpense expense) {
        jdbc.update("""
            merge into expense_category_confirmations target
            using (values (?, ?, ?, cast(? as timestamp with time zone))) as draft(conversation_id, user_id, expense_json, expires_at)
            on target.conversation_id=draft.conversation_id
            when matched then update set user_id=draft.user_id, expense_json=draft.expense_json,
                expires_at=draft.expires_at, confirmation_id=null
            when not matched then insert (conversation_id,user_id,expense_json,expires_at)
                values (draft.conversation_id,draft.user_id,draft.expense_json,draft.expires_at)
            """, conversationId, userId, mapper.writeValueAsString(expense), Timestamp.from(Instant.now().plusSeconds(900)));
    }

    @Transactional
    public Optional<Decision> respond(UUID conversationId, long userId, UUID requestId, String message) {
        String answer = ExpenseCategoryService.normalize(message).replaceFirst("[.!]+$", "").strip();
        var pending = jdbc.query("""
            select expense_json, confirmation_id from expense_category_confirmations
            where conversation_id=? and user_id=? and expires_at > current_timestamp for update
            """, (rs, row) -> new Pending(rs.getString(1), rs.getObject(2, UUID.class)), conversationId, userId);
        if (pending.isEmpty()) return Optional.empty();
        Pending draft = pending.getFirst();
        if (draft.confirmationId() != null && !requestId.equals(draft.confirmationId())) return Optional.empty();
        if (!"sim".equals(answer)) {
            jdbc.update("delete from expense_category_confirmations where conversation_id=?", conversationId);
            return "nao".equals(answer) ? Optional.of(new Decision(null)) : Optional.empty();
        }
        CreateExpense input = mapper.readValue(draft.payload(), CreateExpense.class);
        var category = categories.createOrResolve(input.category()).category();
        Expense expense = expenses.create(new CreateExpense(input.requestId(), input.businessId(), input.amount(),
            input.currency(), input.occurredOn(), category.id().toString(), input.description(), input.payer()));
        jdbc.update("update expense_category_confirmations set confirmation_id=? where conversation_id=?", requestId, conversationId);
        return Optional.of(new Decision(expense));
    }

    @Scheduled(fixedDelay = 3600000)
    public void purgeExpired() {
        jdbc.update("delete from expense_category_confirmations where expires_at <= current_timestamp");
    }
}
