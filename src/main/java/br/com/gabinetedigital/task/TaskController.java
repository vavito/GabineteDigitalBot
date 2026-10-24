package br.com.gabinetedigital.task;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/tasks")
public class TaskController {
    private final TaskService service;
    private final TaskRepository repository;
    public TaskController(TaskService service, TaskRepository repository) {
        this.service=service; this.repository=repository;
    }
    @PostMapping public Task create(@Valid @RequestBody CreateTask request) { return service.create(request); }
    @PatchMapping("/{id}/complete") public Task complete(@PathVariable UUID id) { return service.complete(id); }
    @GetMapping public List<Task> list(@RequestParam(defaultValue="PENDING") TaskStatus status,
        @RequestParam(defaultValue="0") @Min(0) int page) {
        return repository.findByStatus(status,PageRequest.of(page,50,Sort.by("id"))).getContent();
    }
}

