package br.com.gabinetedigital.integration.tasks;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.IntegrationStatus;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleIntegrationException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import br.com.gabinetedigital.task.TaskStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Google Tasks API adapter. The app uses the client's default task list and never deletes tasks. */
@Component
public class GoogleTasksApiGateway implements GoogleTasksGateway {
    private static final String TASKS_API = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 5;
    private final GoogleOAuthService oauth;
    private final RestClient client;

    public GoogleTasksApiGateway(GoogleOAuthService oauth, RestClient.Builder builder) {
        this.oauth = oauth;
        this.client = builder.build();
    }

    @Override
    public IntegrationResult<List<GoogleTaskRecord>> listTasks(TaskStatus status, int limit) {
        if (status == null || limit < 1 || limit > PAGE_SIZE * MAX_PAGES)
            return IntegrationResult.error("Consulta de tarefas inválida.");
        try {
            String token = oauth.accessToken(GoogleOAuthService.TASKS_SCOPE);
            List<GoogleTaskRecord> tasks = new ArrayList<>();
            String pageToken = null;
            int pages = 0;
            do {
                var builder = UriComponentsBuilder.fromUriString(TASKS_API)
                    .queryParam("maxResults", PAGE_SIZE)
                    .queryParam("showCompleted", true)
                    .queryParam("showHidden", true);
                if (pageToken != null) builder.queryParam("pageToken", "{pageToken}");
                JsonNode response = pageToken == null
                    ? client.get().uri(builder.encode().build().toUri())
                        .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class)
                    : client.get().uri(builder.encode().buildAndExpand(pageToken).toUri())
                        .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
                if (response == null || !response.path("items").isArray()) break;
                for (JsonNode item : response.path("items")) {
                    GoogleTaskRecord task = parse(item);
                    if (task.status() == status) tasks.add(task);
                    if (tasks.size() >= limit) break;
                }
                pageToken = tasks.size() >= limit ? null : response.path("nextPageToken").asString(null);
                pages++;
            } while (pageToken != null && pages < MAX_PAGES);
            return IntegrationResult.available(List.copyOf(tasks), "Tarefas consultadas no Google Tasks.", false);
        } catch (RuntimeException failure) {
            return unavailable(failure, "consultar");
        }
    }

    @Override
    public IntegrationResult<GoogleTaskRecord> getTask(String taskId) {
        if (!validId(taskId)) return IntegrationResult.error("Identificador de tarefa inválido.");
        try {
            JsonNode task = client.get().uri(taskUri(taskId))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(GoogleOAuthService.TASKS_SCOPE)))
                .retrieve().body(JsonNode.class);
            return task == null ? IntegrationResult.error("O Google Tasks não retornou a tarefa.")
                : IntegrationResult.available(parse(task), "Tarefa consultada no Google Tasks.", false);
        } catch (RuntimeException failure) {
            return unavailable(failure, "consultar");
        }
    }

    @Override
    public IntegrationResult<GoogleTaskRecord> createTask(String title, String notes, LocalDate dueDate) {
        if (title == null || title.isBlank() || title.length() > 500 || (notes != null && notes.length() > 8192))
            return IntegrationResult.error("Dados da tarefa inválidos.");
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("title", title.strip());
            if (notes != null && !notes.isBlank()) body.put("notes", notes.strip());
            if (dueDate != null) body.put("due", dueDate.atStartOfDay(ZoneOffset.UTC).toInstant().toString());
            JsonNode created = client.post().uri(TASKS_API)
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(GoogleOAuthService.TASKS_SCOPE)))
                .body(body).retrieve().body(JsonNode.class);
            return created == null ? IntegrationResult.error("O Google Tasks não confirmou a criação da tarefa.")
                : IntegrationResult.available(parse(created), "Tarefa criada no Google Tasks.", false);
        } catch (RuntimeException failure) {
            return unavailable(failure, "criar");
        }
    }

    @Override
    public IntegrationResult<GoogleTaskRecord> completeTask(String taskId) {
        if (!validId(taskId)) return IntegrationResult.error("Identificador de tarefa inválido.");
        try {
            Map<String, Object> body = Map.of("status", "completed", "completed", Instant.now().toString());
            JsonNode updated = client.patch().uri(taskUri(taskId))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(GoogleOAuthService.TASKS_SCOPE)))
                .body(body).retrieve().body(JsonNode.class);
            return updated == null ? IntegrationResult.error("O Google Tasks não confirmou a conclusão.")
                : IntegrationResult.available(parse(updated), "Tarefa concluída no Google Tasks.", false);
        } catch (RuntimeException failure) {
            return unavailable(failure, "concluir");
        }
    }

    private java.net.URI taskUri(String taskId) {
        return UriComponentsBuilder.fromUriString(TASKS_API + "/{taskId}")
            .encode().buildAndExpand(taskId).toUri();
    }

    private static GoogleTaskRecord parse(JsonNode item) {
        String id = item.path("id").asString("");
        String title = item.path("title").asString("");
        String notes = item.path("notes").asString(null);
        TaskStatus status = "completed".equalsIgnoreCase(item.path("status").asString("needsAction"))
            ? TaskStatus.COMPLETED : TaskStatus.PENDING;
        String due = item.path("due").asString(null);
        LocalDate dueDate = due == null || due.length() < 10 ? null : LocalDate.parse(due.substring(0, 10));
        return new GoogleTaskRecord(id, title.isBlank() ? "(sem título)" : title, notes, status, dueDate);
    }

    private static boolean validId(String taskId) {
        return taskId != null && !taskId.isBlank() && taskId.length() <= 200;
    }

    private <T> IntegrationResult<T> unavailable(RuntimeException failure, String operation) {
        if (failure instanceof GoogleOAuthNotConfiguredException || failure instanceof GoogleAuthorizationRequiredException)
            return IntegrationResult.disconnected("Conecte novamente a conta Google para " + operation + " tarefas.");
        if (failure instanceof GoogleScopeRequiredException)
            return IntegrationResult.disconnected("Reconecte a conta Google e autorize a permissão do Google Tasks.");
        if (failure instanceof RestClientResponseException response && response.getStatusCode().value() == 401) {
            oauth.markAuthorizationRequired();
            return IntegrationResult.disconnected("A autorização Google expirou; conecte novamente a conta.");
        }
        if (failure instanceof RestClientResponseException response && response.getStatusCode().value() == 404)
            return IntegrationResult.error("A tarefa não existe mais no Google Tasks.");
        if (failure instanceof RestClientResponseException response && response.getStatusCode().value() == 403)
            return IntegrationResult.error("O acesso ao Google Tasks foi negado. Confira se a API está habilitada e se a autorização foi renovada.");
        if (failure instanceof GoogleIntegrationException)
            return IntegrationResult.disconnected("Conecte novamente a conta Google para " + operation + " tarefas.");
        return IntegrationResult.error("Falha ao " + operation + " tarefas no Google Tasks.");
    }
}
