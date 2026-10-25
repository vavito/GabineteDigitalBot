package br.com.gabinetedigital.integration.tasks;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.task.TaskStatus;
import java.time.LocalDate;
import java.util.List;

public interface GoogleTasksGateway {
    IntegrationResult<List<GoogleTaskRecord>> listTasks(TaskStatus status, int limit);
    IntegrationResult<GoogleTaskRecord> getTask(String taskId);
    IntegrationResult<GoogleTaskRecord> createTask(String title, String notes, LocalDate dueDate);
    IntegrationResult<GoogleTaskRecord> completeTask(String taskId);
}
