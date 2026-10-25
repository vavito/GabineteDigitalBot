package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.business.BusinessResolution;
import br.com.gabinetedigital.business.BusinessView;
import br.com.gabinetedigital.expense.Expense;
import br.com.gabinetedigital.integration.tasks.GoogleTaskRecord;
import br.com.gabinetedigital.reminder.ReminderRecord;
import br.com.gabinetedigital.task.Priority;
import br.com.gabinetedigital.task.Task;
import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Turns tool outcomes into deterministic, client-facing messages without exposing internal tool names. */
public final class AssistantToolResultFormatter {
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm").withZone(ZONE);
    private static final DateTimeFormatter LOCAL_DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm");
    private static final NumberFormat CURRENCY = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"));

    private AssistantToolResultFormatter() {}

    public static String format(List<ToolRegistry.Result> results) {
        var createdBusiness = results.stream().filter(result -> result.success() && "createBusiness".equals(result.name()))
            .findFirst();
        var registeredExpense = results.stream().filter(result -> result.success() && "registerExpense".equals(result.name()))
            .findFirst();
        var failedExpense = results.stream().filter(result -> !result.success() && "registerExpense".equals(result.name()))
            .findFirst();
        if (createdBusiness.isPresent() && createdBusiness.get().data() instanceof BusinessView business) {
            if (registeredExpense.isPresent() && registeredExpense.get().data() instanceof Expense expense)
                return "✅ Negócio cadastrado: " + clean(business.name(), 120) + "\n\n" + formatExpense(expense);
            if (failedExpense.isPresent())
                return "✅ Negócio cadastrado: " + clean(business.name(), 120)
                    + "\n\nA despesa não foi registrada. Envie novamente o lançamento para eu concluir com esse negócio.";
        }
        var written = results.stream().filter(ToolRegistry.Result::success)
            .filter(result -> "registerExpense".equals(result.name()) || "createTask".equals(result.name())
                || "createReminder".equals(result.name()) || "createFinancialSpreadsheet".equals(result.name())
                || "createBusiness".equals(result.name()))
            .findFirst();
        if (written.isPresent()) return formatWrite(written.get());

        var failed = results.stream().filter(result -> !result.success()).findFirst();
        if (failed.isPresent()) return formatFailure(failed.get());

        if (results.stream().anyMatch(result -> result.data() instanceof java.util.Map<?, ?> data
            && data.containsKey("pendingActionId")))
            return "📨 Enviei uma solicitação para você confirmar no Telegram. Confira os detalhes e escolha Aprovar ou Cancelar.";
        return "✅ Pedido concluído.";
    }

    private static String formatWrite(ToolRegistry.Result result) {
        if ("createFinancialSpreadsheet".equals(result.name()) && result.data() instanceof String url)
            return "✅ Planilha financeira pronta\n\n📊 " + clean(url, 500)
                + "\n\nEla já tem as abas Resumo e Categorias. Você pode consultar e editar a planilha pelo Telegram ou pedir a exportação das despesas registradas no bot.";
        if (result.data() instanceof BusinessView business)
            return "✅ Negócio cadastrado\n\n🏢 " + clean(business.name(), 120) + "\n"
                + "📂 Contexto: " + switch (business.financialContext()) {
                    case PERSONAL -> "pessoal";
                    case OFFICE -> "escritório";
                    case BUSINESS -> "negócio";
                } + "\n\nAgora você pode associar despesas ou tarefas a esse cadastro quando quiser.";
        if (result.data() instanceof GoogleTaskRecord task) {
            StringBuilder message = new StringBuilder("✅ Tarefa criada no Google Tasks\n\n")
                .append("📝 ").append(clean(task.title(), 240));
            message.append("\n📅 Prazo: ").append(task.dueDate() == null
                ? "sem data definida" : DATE.format(task.dueDate()) + " (dia inteiro)");
            return message.toString();
        }
        if (result.data() instanceof ReminderRecord reminder) {
            return "⏰ Lembrete agendado\n\n"
                + "🔔 " + clean(reminder.description(), 240) + "\n"
                + "📅 " + reminder.dueAt().format(LOCAL_DATE_TIME) + " (" + clean(reminder.timeZone(), 100) + ")";
        }
        if (result.data() instanceof Task task) {
            StringBuilder message = new StringBuilder("✅ Tarefa registrada\n\n")
                .append("📝 ").append(clean(task.description, 240)).append('\n')
                .append("⚡ Prioridade: ").append(priority(task.priority));
            message.append("\n📅 Prazo: ").append(task.dueAt == null ? "sem prazo definido" : DATE_TIME.format(task.dueAt));
            if (task.businessId != null) message.append("\n🏢 Associada ao negócio informado.");
            return message.toString();
        }
        if (result.data() instanceof Expense expense) return formatExpense(expense);
        return switch (result.name()) {
            case "completeTask" -> "📨 Enviei a tarefa para confirmação no Telegram. Ela só será concluída depois que você aprovar.";
            case "createCalendarEvent" -> "📨 Enviei o compromisso para confirmação no Telegram. Ele só será criado depois que você aprovar.";
            case "writeFinancialSheet" -> "📨 Enviei a exportação para confirmação no Telegram. Os dados só serão enviados à planilha depois que você aprovar.";
            default -> "✅ Pedido concluído.";
        };
    }

    private static String formatExpense(Expense expense) {
        return "✅ Despesa registrada\n\n"
            + "💰 Valor: " + CURRENCY.format(expense.amount) + "\n"
            + "🏷️ Categoria: " + clean(expense.category, 80) + "\n"
            + (expense.businessId == null ? "🏢 Negócio: sem associação\n" : "🏢 Negócio: associado\n")
            + "📅 Data: " + DATE.format(expense.occurredOn) + "\n"
            + "📝 Descrição: " + clean(expense.description, 240) + "\n"
            + "👤 Pagador: " + clean(expense.payer, 120);
    }

    private static String formatFailure(ToolRegistry.Result result) {
        if ("createBusiness".equals(result.name()) && result.data() instanceof BusinessResolution resolution) {
            if (resolution.status() == BusinessResolution.Status.RESOLVED)
                return "Esse negócio já está cadastrado: " + clean(resolution.candidates().getFirst().name(), 120) + ".";
            if (resolution.status() == BusinessResolution.Status.AMBIGUOUS)
                return "Encontrei mais de um negócio compatível: "
                    + resolution.candidates().stream().map(candidate -> clean(candidate.name(), 120) + " ("
                        + switch (candidate.financialContext()) {
                            case PERSONAL -> "pessoal";
                            case OFFICE -> "escritório";
                            case BUSINESS -> "negócio";
                        } + ")").collect(java.util.stream.Collectors.joining(", "))
                    + ". Qual deles você quer usar?";
        }
        if (result.data() instanceof BusinessResolution resolution)
            return switch (resolution.status()) {
                case RESOLVED -> "Encontrei o negócio informado.";
                case NOT_FOUND -> "Não encontrei esse negócio. Informe o nome cadastrado ou outro apelido.";
                case AMBIGUOUS -> "Encontrei mais de um negócio compatível: "
                    + resolution.candidates().stream().map(candidate -> candidate.name() + " ("
                        + switch (candidate.financialContext()) {
                            case PERSONAL -> "pessoal";
                            case OFFICE -> "escritório";
                            case BUSINESS -> "negócio";
                        } + ")").collect(java.util.stream.Collectors.joining(", "))
                    + ". Qual deles você quer usar?";
            };
        return switch (result.name()) {
            case "registerExpense" -> "Não consegui registrar a despesa. Confirme o valor, a data, a categoria, quem pagou e, se quiser associar a um negócio, o nome cadastrado.";
            case "createBusiness" -> "Não consegui cadastrar o negócio. Confira se o nome já existe e se o contexto é pessoal, escritório ou negócio.";
            case "createTask" -> "Não consegui registrar a tarefa. Confira os dados informados e tente novamente.";
            case "createReminder" -> "Não consegui agendar esse lembrete. Confira a data e o horário e tente novamente.";
            case "completeTask" -> "Não consegui preparar a conclusão da tarefa. Confira se ela ainda está pendente.";
            case "listBusinesses", "resolveBusiness" -> "Não consegui consultar os negócios agora. Tente novamente em instantes.";
            case "listTasks" -> "Não consegui consultar suas tarefas agora. Tente novamente em instantes.";
            case "listExpenses", "getExpenseMetrics" -> "Não consegui consultar as despesas agora. Tente novamente em instantes.";
            case "getCalendarEvents", "createCalendarEvent" -> "Não consegui acessar sua Google Agenda agora. Confira a conexão e tente novamente.";
            case "searchRecentEmails" -> "Não consegui consultar seus e-mails agora. Confira a conexão e tente novamente.";
            case "writeFinancialSheet" -> "Não consegui preparar a exportação para a planilha. Confira a conexão Google e tente novamente.";
            case "readFinancialSpreadsheet" -> "Não consegui consultar a planilha financeira. Confira se ela já foi criada e se a conta Google continua conectada.";
            case "editFinancialSpreadsheet" -> "Não consegui preparar a alteração da planilha. Confira a aba, o intervalo e os dados do pedido.";
            case "createFinancialSpreadsheet" -> "Não consegui criar a planilha agora. Confira a conexão Google, a permissão drive.file e se a Google Sheets API está habilitada.";
            default -> "Não consegui concluir esse pedido. Confira as informações e tente novamente.";
        };
    }

    private static String priority(Priority priority) {
        if (priority == null) return "não definida";
        return switch (priority) {
            case HIGH -> "alta";
            case MEDIUM -> "média";
            case LOW -> "baixa";
        };
    }

    private static String clean(String value, int limit) {
        if (value == null || value.isBlank()) return "(sem descrição)";
        String cleaned = value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").replaceAll("\\s+", " ").strip();
        if (cleaned.length() <= limit) return cleaned;
        return cleaned.substring(0, limit - 1) + "…";
    }
}
