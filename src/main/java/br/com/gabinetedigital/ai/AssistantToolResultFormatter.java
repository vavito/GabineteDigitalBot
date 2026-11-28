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
import java.util.Set;

/** Turns tool outcomes into deterministic, client-facing messages without exposing internal tool names. */
public final class AssistantToolResultFormatter {
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm").withZone(ZONE);
    private static final DateTimeFormatter LOCAL_DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm");
    private static final NumberFormat CURRENCY = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR"));

    private AssistantToolResultFormatter() {}

    public static String format(List<ToolRegistry.Result> results) {
        var messages=new java.util.ArrayList<String>();
        for(var result:results.stream().distinct().toList()) {
            if("rememberIntent".equals(result.name())) continue;
            if("listProjurisTasks".equals(result.name())) {
                if (result.success() || results.stream().noneMatch(r -> r.name().equals(result.name()) && r.success()))
                    messages.add(result.message());
                continue;
            }
            if (result.data() instanceof ToolRegistry.CategoryConfirmation confirmation) {
                messages.add(confirmation.question());
                continue;
            }
            if (result.data() instanceof br.com.gabinetedigital.expense.ExpenseCategoryService.Creation creation) {
                messages.add(creation.created() ? "✅ Categoria criada: " + clean(creation.category().name(), 80) + "."
                    : "A categoria " + clean(creation.category().name(), 80) + " já está ativa e pode ser usada.");
                continue;
            }
            if(!result.success()) { messages.add(formatFailure(result)); continue; }
            if(result.data() instanceof java.util.Map<?,?> data && data.containsKey("pendingActionId")) {
                String label=switch(result.name()) {
                    case "createCalendarEvent" -> "Compromisso";
                    case "completeTask" -> "Conclusão de tarefa";
                    case "writeFinancialSheet" -> "Exportação de despesas";
                    case "editFinancialSpreadsheet" -> "Alteração da planilha";
                    case "updateExpense" -> "Alteração de despesa";
                    case "deleteExpense" -> "Exclusão de despesa";
                    default -> "Ação";
                };
                messages.add("📨 "+label+" aguardando sua aprovação no Telegram.");
            } else if(java.util.Set.of("registerExpense","createBusiness","createTask","createReminder","createFinancialSpreadsheet","scheduleActivity","updateActivityNotice","rescheduleActivity")
                    .contains(result.name())) messages.add(formatWrite(result));
        }
        return messages.isEmpty() ? "✅ Pedido concluído." : String.join("\n\n",messages);
    }

    private static String formatWrite(ToolRegistry.Result result) {
        if ("updateActivityNotice".equals(result.name())
            && result.data() instanceof br.com.gabinetedigital.activity.ScheduledActivity activity) {
            var time = DATE_TIME.withZone(java.time.ZoneId.of(activity.timeZone())).format(activity.noticeAt());
            return "🔔 Aviso atualizado na Agenda e no Telegram\n\n" + activity.title() + "\n" + time;
        }
        if(result.data() instanceof br.com.gabinetedigital.activity.ScheduledActivity a) {
            var zone=ZoneId.of(a.timeZone());
            String when=a.startsAt()==null ? DATE.format(a.date())+" (dia inteiro)"
                : LOCAL_DATE_TIME.format(a.startsAt().atZone(zone));
            return ("rescheduleActivity".equals(result.name()) ? "✅ Horário atualizado no Google Agenda" : "✅ Atividade registrada no Google Agenda")+"\n\n📌 "+clean(a.title(),200)+"\n📅 "+when
                +(a.notifyEnabled() ? "\n🔔 Avisos no Telegram e no Google Agenda em "+LOCAL_DATE_TIME.format(a.noticeAt().atZone(zone))+"."
                    : "\n🔕 Sem avisos no Telegram e no Google Agenda.");
        }
        if ("createFinancialSpreadsheet".equals(result.name()) && result.data() instanceof String url)
            return "✅ Planilha financeira pronta\n\n📊 " + clean(url, 500)
                + "\n\nUse a aba Resumo para acompanhar os lançamentos. Registre e altere as despesas pelo bot.";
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
            + "👤 Pagador: " + clean(expense.payer, 120)
            + (expense.sheetExportQueued ? "\n⏳ Sincronização com a planilha pendente." : "");
    }

    private static String formatFailure(ToolRegistry.Result result) {
        if ("createExpenseCategory".equals(result.name())) return clean(result.message(), 800);
        if(Set.of("registerExpense","updateExpense").contains(result.name()) && result.data() instanceof ToolRegistry.CategoryProblem)
            return "Não registrei a despesa. "+clean(result.message(),800);
        if ("scheduleActivity".equals(result.name()) && result.message() != null && result.message().contains("10080"))
            return result.message();
        if("scheduleActivity".equals(result.name())) {
            if(result.data() instanceof br.com.gabinetedigital.activity.ScheduledActivity a && a.status().equals("PENDING"))
                return "⏳ Recebi a atividade “"+clean(a.title(),200)+"”, mas ainda não consegui confirmar o registro no Google Agenda. Vou tentar sincronizar novamente; não precisa repetir o pedido.";
            return "Não consegui registrar essa atividade. Confira a data e, se quiser aviso, o horário. Você também pode escolher só registrar, sem aviso.";
        }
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
            case "updateExpense" -> "Não consegui preparar a alteração. Confira a despesa consultada e os campos que deseja mudar.";
            case "deleteExpense" -> "Não consegui preparar a exclusão. Consulte novamente as despesas e confirme o UUID do registro exato.";
            case "createBusiness" -> "Não consegui cadastrar o negócio. Confira se o nome já existe e se o contexto é pessoal, escritório ou negócio.";
            case "createTask" -> "Não consegui registrar a tarefa. Confira os dados informados e tente novamente.";
            case "createReminder" -> "Não consegui agendar esse lembrete. Confira a data e o horário e tente novamente.";
            case "completeTask" -> "Não consegui preparar a conclusão da tarefa. Confira se ela ainda está pendente.";
            case "listBusinesses", "resolveBusiness" -> "Não consegui consultar os negócios agora. Tente novamente em instantes.";
            case "listTasks" -> "Não consegui consultar suas tarefas agora. Tente novamente em instantes.";
            case "listExpenses", "getExpenseMetrics" -> "Não consegui consultar as despesas agora. Tente novamente em instantes.";
            case "listExpenseCategories" -> "Não consegui consultar as categorias agora. Tente novamente em instantes.";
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
