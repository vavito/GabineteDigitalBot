package br.com.gabinetedigital.integration.tasks;

import br.com.gabinetedigital.task.TaskStatus;
import java.time.LocalDate;

/** Google Tasks item; dueDate is a date only because the API discards the time component. */
public record GoogleTaskRecord(String id, String title, String notes, TaskStatus status, LocalDate dueDate) {
    public GoogleTaskRecord {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("ID Google Tasks obrigatorio.");
        if (title == null || title.isBlank()) throw new IllegalArgumentException("Titulo da tarefa obrigatorio.");
        if (status == null) throw new IllegalArgumentException("Status da tarefa obrigatorio.");
    }
}
