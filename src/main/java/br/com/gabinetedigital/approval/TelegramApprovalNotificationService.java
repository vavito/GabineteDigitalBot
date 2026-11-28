package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.expense.Expense;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.telegram.TelegramApprovalCallbackData;
import java.time.ZoneId;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Creates a durable Telegram message whose buttons identify one immutable pending action. */
@Service
public class TelegramApprovalNotificationService {
    private static final ZoneId TIME_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter EXPIRY_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
        .withZone(TIME_ZONE);

    private final DeliveryService deliveries;
    private final ObjectMapper mapper;
    private final ExpenseRepository expenses;

    public TelegramApprovalNotificationService(DeliveryService deliveries,
                                               ObjectMapper mapper, ExpenseRepository expenses) {
        this.deliveries = deliveries;
        this.mapper = mapper;
        this.expenses = expenses;
    }

    public UUID enqueue(PendingAction action, long chatId) {
        if (action == null || action.userId() != chatId || chatId <= 0
            || action.status() != PendingActionStatus.PENDING)
            throw new IllegalArgumentException("Proposta Telegram invalida.");
        String content = switch (action.actionName()) {
            case "completeTask" -> taskApprovalText(action);
            case "createCalendarEvent" -> calendarApprovalText(action);
            case "writeFinancialSheet" -> financialSheetText(action);
            case "editFinancialSpreadsheet" -> spreadsheetEditText(action);
            case "updateExpense", "deleteExpense" -> expenseMutationText(action);
            default -> throw new IllegalArgumentException("Operacao sem mensagem de aprovacao Telegram.");
        };
        List<Map<String, String>> buttons = List.of(
            Map.of("text", "✅ Aprovar", "callback_data", TelegramApprovalCallbackData.encode(action.id(), true)),
            Map.of("text", "Cancelar", "callback_data", TelegramApprovalCallbackData.encode(action.id(), false))
        );
        String markup = mapper.writeValueAsString(Map.of("inline_keyboard", List.of(buttons)));
        var delivery = deliveries.create(new DeliverySubmission("telegram:approval:" + action.id(), "TELEGRAM",
            Long.toString(chatId), content, null, 3, markup));
        return delivery.id();
    }

    private String taskApprovalText(PendingAction action) {
        String description = safeText(taskParameters(action.parametersJson()).taskTitle(), 1200);
        return "Solicitação de aprovação\n\nConcluir tarefa:\n“" + description + "”\n\n"
            + "A tarefa só será concluída se você tocar em Aprovar. A solicitação expira em "
            + EXPIRY_FORMAT.format(action.expiresAt()) + " (horário de São Paulo).";
    }

    private String calendarApprovalText(PendingAction action) {
        try {
            var parameters = mapper.readTree(action.parametersJson());
            String title = safeText(parameters.path("title").asString("(sem título)"), 200);
            String description = parameters.path("description").isNull() ? ""
                : safeText(parameters.path("description").asString(""), 500);
            String dateTime;
            String allDayDate = parameters.path("allDayDate").isNull() ? null : parameters.path("allDayDate").asString("");
            if (allDayDate != null) {
                dateTime = "Dia inteiro: " + LocalDate.parse(allDayDate).format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            } else {
                ZoneId zone = ZoneId.of(parameters.path("timeZone").asString(TIME_ZONE.getId()));
                OffsetDateTime start = OffsetDateTime.parse(parameters.path("startsAt").asString());
                OffsetDateTime end = OffsetDateTime.parse(parameters.path("endsAt").asString());
                DateTimeFormatter timeFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
                dateTime = start.atZoneSameInstant(zone).format(timeFormat) + "–"
                    + end.atZoneSameInstant(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
                    + " (" + zone.getId() + ")";
            }
            return "Solicitação de aprovação\n\nCriar evento na Google Agenda:\n“" + title + "”\n"
                + dateTime + (description.isBlank() ? "" : "\n" + description)
                + (parameters.path("reminderMinutesBefore").isNumber()
                    ? "\n🔔 Aviso no Telegram: "+parameters.path("reminderMinutesBefore").asInt()+" minutos antes." : "") + "\n\n"
                + "O evento só será criado se você tocar em Aprovar. A solicitação expira em "
                + EXPIRY_FORMAT.format(action.expiresAt()) + " (horário de São Paulo).";
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parâmetros de evento da proposta inválidos.");
        }
    }

    private String financialSheetText(PendingAction action) {
        try {
            JsonNode parameters = mapper.readTree(action.parametersJson());
            JsonNode ids = parameters.path("expenseIds");
            if (!ids.isArray() || ids.isEmpty() || ids.size() > 20)
                throw new IllegalArgumentException("Lista de despesas inválida.");
            List<UUID> expenseIds = new ArrayList<>();
            for (JsonNode id : ids) expenseIds.add(UUID.fromString(id.asString()));
            List<Expense> rows = expenses.findAllById(expenseIds);
            if (rows.size() != expenseIds.size())
                throw new IllegalStateException("As despesas da proposta não estão disponíveis.");
            NumberFormat currency = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"));
            StringBuilder text = new StringBuilder("Solicitação de aprovação\n\nExportar para a planilha Google:");
            for (Expense expense : rows) {
                text.append("\n• ").append(expense.occurredOn.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")))
                    .append(" · ").append(currency.format(expense.amount))
                    .append(" · ").append(safeText(expense.category, 60))
                    .append(" · ").append(safeText(expense.description, 100));
            }
            text.append("\n\nA planilha será criada na conta Google conectada se ainda não existir. "
                + "Cada categoria terá uma aba. A exportação só acontece ao tocar em Aprovar. A solicitação expira em ")
                .append(EXPIRY_FORMAT.format(action.expiresAt())).append(" (horário de São Paulo).");
            return text.toString();
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parâmetros da proposta de exportação inválidos.");
        }
    }

    private String spreadsheetEditText(PendingAction action) {
        try {
            JsonNode parameters = mapper.readTree(action.parametersJson());
            String operation = parameters.path("operation").asString("");
            String tab = safeText(parameters.path("tab").asString(""), 100);
            String title = safeText(parameters.path("title").asString(""), 100);
            String range = safeText(parameters.path("range").asString(""), 40);
            String heading;
            String detail = "";
            switch (operation) {
                case "create_tab" -> {
                    heading = "Criar a aba “" + title + "”";
                    JsonNode headers = parameters.path("headers");
                    if (headers.isArray() && !headers.isEmpty()) {
                        List<String> cleanHeaders = new ArrayList<>();
                        for (int index = 0; index < Math.min(12, headers.size()); index++)
                            cleanHeaders.add(safeText(headers.get(index).asString(""), 60));
                        detail = "\nCabeçalhos: " + String.join(" · ", cleanHeaders)
                            + (headers.size() > cleanHeaders.size() ? " · …" : "");
                    }
                    detail += cellPreview(parameters.path("cells"));
                }
                case "write_cells" -> {
                    heading = "Editar células na aba “" + tab + "”";
                    detail = cellPreview(parameters.path("cells"));
                }
                case "clear_range" -> heading = "Limpar " + range + " da aba “" + tab + "”";
                case "rename_tab" -> heading = "Renomear a aba “" + tab + "” para “" + title + "”";
                case "delete_tab" -> heading = "Excluir a aba “" + tab + "” e todo o seu conteúdo";
                case "format_range" -> heading = "Aplicar “" + safeText(parameters.path("format").asString(""), 40)
                    + "” em " + range + " da aba “" + tab + "”";
                default -> throw new IllegalArgumentException("Operação de planilha inválida.");
            }
            return "Solicitação de aprovação\n\n" + heading + detail + "\n\n"
                + "Antes de aplicar, vou conferir se a aba e o conteúdo continuam como estão agora. Se houver mudança, esta proposta será cancelada para evitar sobrescrever dados.\n"
                + "A planilha só será alterada se você tocar em Aprovar. A solicitação expira em "
                + EXPIRY_FORMAT.format(action.expiresAt()) + " (horário de São Paulo).";
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parâmetros da edição de planilha inválidos.");
        }
    }

    private String expenseMutationText(PendingAction action) {
        try {
            var mutation=mapper.readValue(action.parametersJson(),br.com.gabinetedigital.expense.ExpenseMutationService.MutationApproval.class);
            var before=mutation.before();
            NumberFormat currency=NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"));
            String title="Despesa · "+DATE.format(before.occurredOn());
            String beforeLine=currency.format(before.amount())+" · "+safeText(before.category(),80)+" · "+safeText(before.description(),180)
                +" · "+safeText(before.businessName(),100);
            if("DELETE".equals(mutation.kind()))return "Solicitação de aprovação\n\nExcluir despesa:\n"+title+"\n"+beforeLine
                +"\n\nEla sairá das consultas e métricas, mantendo o registro de auditoria. Se já estiver na planilha, a remoção também será sincronizada após a aprovação. A proposta expira em "
                +EXPIRY_FORMAT.format(action.expiresAt())+" (horário de São Paulo).";
            var after=mutation.after();
            String afterLine=currency.format(after.amount())+" · "+safeText(after.category(),80)+" · "+safeText(after.description(),180)
                +" · "+safeText(after.businessName(),100)+" · "+DATE.format(after.occurredOn());
            return "Solicitação de aprovação\n\nAtualizar despesa:\n"+title+"\nAntes: "+beforeLine+"\nDepois: "+afterLine
                +"\n\nA alteração será salva no app e, se a despesa já foi exportada, enviada à planilha após a aprovação. A proposta expira em "
                +EXPIRY_FORMAT.format(action.expiresAt())+" (horário de São Paulo).";
        } catch(RuntimeException failure){throw new IllegalStateException("Parâmetros da alteração de despesa inválidos.");}
    }

    private static String cellPreview(JsonNode cells) {
        if (!cells.isArray() || cells.isEmpty()) return "";
        StringBuilder detail = new StringBuilder("\nCélulas:");
        int shown = Math.min(8, cells.size());
        for (int index = 0; index < shown; index++) {
            JsonNode cell = cells.get(index);
            String address = safeText(cell.path("cell").asString("?"), 10);
            String formula = cell.path("formula").isNull() ? null : cell.path("formula").asString(null);
            String value = cell.path("value").isNull() ? null : cell.path("value").asString(null);
            detail.append("\n• ").append(address).append(" = ")
                .append(safeText(formula == null ? value : formula, 90));
        }
        if (cells.size() > shown) detail.append("\n• e mais ").append(cells.size() - shown).append(" célula(s)");
        return detail.toString();
    }

    private ApprovalService.TaskParameters taskParameters(String parametersJson) {
        try {
            ApprovalService.TaskParameters parameters = mapper.readValue(parametersJson, ApprovalService.TaskParameters.class);
            if (parameters.taskId() == null || parameters.taskTitle() == null)
                throw new IllegalArgumentException("Dados incompletos.");
            return parameters;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Parametros da aprovacao invalidos.");
        }
    }

    private static String safeText(String text, int maxLength) {
        if (text == null || text.isBlank()) return "(sem descrição)";
        var clean = text.codePoints().filter(codePoint -> !Character.isISOControl(codePoint))
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString().strip();
        if (clean.length() <= maxLength) return clean;
        return clean.substring(0, maxLength - 1) + "…";
    }
}
