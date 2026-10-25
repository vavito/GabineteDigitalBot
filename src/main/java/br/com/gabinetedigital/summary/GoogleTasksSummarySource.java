package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.tasks.GoogleTaskRecord;
import br.com.gabinetedigital.integration.tasks.GoogleTasksGateway;
import br.com.gabinetedigital.task.TaskStatus;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Reads pending tasks from Google Tasks instead of mirroring them in the local database. */
@Component
@ConditionalOnProperty(prefix = "app.google.tasks", name = "enabled", havingValue = "true")
public class GoogleTasksSummarySource implements SummarySource {
    private final GoogleTasksGateway tasks;

    public GoogleTasksSummarySource(GoogleTasksGateway tasks) {
        this.tasks = tasks;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.TASKS;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        var result = tasks.listTasks(TaskStatus.PENDING, 100);
        if (result.status() == IntegrationStatus.DISCONNECTED)
            return SummarySourceResult.disconnected(sourceId(), result.message());
        if (result.status() == IntegrationStatus.ERROR)
            return SummarySourceResult.error(sourceId(), result.message());
        List<SummaryItem> items = result.value().stream().map(task -> toItem(task, request)).toList();
        return SummarySourceResult.available(sourceId(), items,
            "Tarefas pendentes consultadas no Google Tasks; máximo de 100 itens.", result.simulated());
    }

    private static SummaryItem toItem(GoogleTaskRecord task, SummaryRequest request) {
        Instant relevantAt = task.dueDate() == null ? null : task.dueDate().atStartOfDay(request.timeZone()).toInstant();
        String detail = task.dueDate() == null ? "Sem prazo definido" : "Prazo: " + task.dueDate();
        if (task.notes() != null && !task.notes().isBlank()) detail += " · " + task.notes();
        return new SummaryItem("google-task:" + task.id(), task.title(), detail, relevantAt);
    }
}
