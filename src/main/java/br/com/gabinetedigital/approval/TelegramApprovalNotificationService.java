package br.com.gabinetedigital.approval;

import br.com.gabinetedigital.delivery.DeliveryService;
import br.com.gabinetedigital.delivery.DeliverySubmission;
import br.com.gabinetedigital.task.TaskRepository;
import br.com.gabinetedigital.telegram.TelegramApprovalCallbackData;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Creates a durable Telegram message whose buttons identify one immutable pending action. */
@Service
public class TelegramApprovalNotificationService {
    private static final ZoneId TIME_ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter EXPIRY_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
        .withZone(TIME_ZONE);

    private final TaskRepository tasks;
    private final DeliveryService deliveries;
    private final ObjectMapper mapper;

    public TelegramApprovalNotificationService(TaskRepository tasks, DeliveryService deliveries, ObjectMapper mapper) {
        this.tasks = tasks;
        this.deliveries = deliveries;
        this.mapper = mapper;
    }

    public UUID enqueue(PendingAction action, long chatId) {
        if (action == null || action.userId() != chatId || chatId <= 0
            || action.status() != PendingActionStatus.PENDING)
            throw new IllegalArgumentException("Proposta Telegram invalida.");
        if (!"completeTask".equals(action.actionName()))
            throw new IllegalArgumentException("Operacao sem mensagem de aprovacao Telegram.");
        UUID taskId = taskId(action.parametersJson());
        var task = tasks.findById(taskId).orElseThrow(() -> new IllegalStateException("Tarefa da proposta nao encontrada."));
        String description = safeText(task.description, 1200);
        String content = "Solicitação de aprovação\n\nConcluir tarefa:\n“" + description + "”\n\n"
            + "A tarefa só será concluída se você tocar em Aprovar. A solicitação expira em "
            + EXPIRY_FORMAT.format(action.expiresAt()) + " (horário de São Paulo).";
        List<Map<String, String>> buttons = List.of(
            Map.of("text", "✅ Aprovar", "callback_data", TelegramApprovalCallbackData.encode(action.id(), true)),
            Map.of("text", "Cancelar", "callback_data", TelegramApprovalCallbackData.encode(action.id(), false))
        );
        String markup = mapper.writeValueAsString(Map.of("inline_keyboard", List.of(buttons)));
        var delivery = deliveries.create(new DeliverySubmission("telegram:approval:" + action.id(), "TELEGRAM",
            Long.toString(chatId), content, null, 3, markup));
        return delivery.id();
    }

    private UUID taskId(String parametersJson) {
        try {
            var parameters = mapper.readTree(parametersJson);
            return UUID.fromString(parameters.path("taskId").asString());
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
