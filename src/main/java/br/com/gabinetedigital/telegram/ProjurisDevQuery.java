package br.com.gabinetedigital.telegram;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import tools.jackson.databind.ObjectMapper;

public record ProjurisDevQuery(String filter, String deadline, int page, int pageSize, String taskId, boolean summary) {
    private static final Semaphore PROFILE_ACCESS = new Semaphore(1);
    public ProjurisDevQuery(String filter, String deadline, int page, int pageSize) {
        this(filter, deadline, page, pageSize, null, false);
    }

    static final Pattern DESCRIPTION_CALLBACK = Pattern.compile("projuris:desc:([0-9]{1,18})");
    private static final Pattern DESCRIPTION_COMMAND = Pattern.compile("/projuris descricao ([0-9]{1,18})");
    private static final Pattern FULL_TEXT_LINK = Pattern.compile("(?i)\\bInteiro Teor\\s*:\\s*(https?://[^\\s<>]+)");

    private static final Pattern DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern PAGE = Pattern.compile("\\bpagina\\s+([0-9]{1,9})\\b");
    private static final Pattern DETAILED = Pattern.compile("\\bdetalhad[oa]s?\\b");
    private static final Pattern SIZE = Pattern.compile("\\b([0-9]{1,9})\\s+(?:(?:tarefas|resultados)\\s+)?por\\s+pagina\\b");

    static Optional<ProjurisDevQuery> fromMessage(String message) {
        String text = Normalizer.normalize(message.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "");
        if (!text.matches("^/projuris(?:@devgabinetedigitalbot)?(?:\\s.*)?$")) return Optional.empty();
        var detail = DESCRIPTION_COMMAND.matcher(text);
        if (detail.matches()) return Optional.of(new ProjurisDevQuery("todas", null, 1, 10, detail.group(1), false));
        var date = DATE.matcher(text);
        String deadline = date.find() ? date.group() : text.contains("hoje") && text.contains("prazo") ? "hoje" : null;
        String filter = text.contains("atrasad") ? "atrasadas" : text.contains("futur") ? "futuras"
            : text.contains("hoje") && deadline == null ? "hoje" : "todas";
        var page = PAGE.matcher(text);
        var size = SIZE.matcher(text);
        return Optional.of(new ProjurisDevQuery(filter, deadline,
            page.find() ? Integer.parseInt(page.group(1)) : 1,
            size.find() ? Integer.parseInt(size.group(1)) : 5, null, !DETAILED.matcher(text).find()));
    }

    public String run(ObjectMapper mapper) {
        return run(mapper, false);
    }

    public String run(ObjectMapper mapper, boolean detail) {
        return run(mapper, detail, false);
    }

    public String run(ObjectMapper mapper, boolean detail, boolean countOnly) {
        return run(mapper, detail, countOnly, null, false);
    }

    public String run(ObjectMapper mapper, boolean detail, boolean countOnly, String client, boolean plannedDate) {
        return run(mapper, detail, countOnly, client, plannedDate, false);
    }

    public static tools.jackson.databind.JsonNode readDaily(ObjectMapper mapper, LocalDate date) {
        var query = new ProjurisDevQuery("todas", date.toString(), 1, 15);
        String output = query.run(mapper, false, false, null, false, true);
        if (!output.startsWith("{")) throw new IllegalStateException("Consulta diária ao Projuris indisponível.");
        var tasks = mapper.readTree(output).path("tarefas");
        if (!tasks.isArray()) throw new IllegalStateException("Lista do Projuris inválida.");
        return tasks;
    }

    private String run(ObjectMapper mapper, boolean detail, boolean countOnly, String client, boolean plannedDate,
                       boolean daily) {
        String clientKey = normalizeName(client == null ? "" : client);
        if (client != null && clientKey.isEmpty()) return "Informe um nome de cliente para buscar.";
        if (detail && (taskId == null || !taskId.matches("[0-9]{1,18}")))
            return "Informe o ID numérico da tarefa do Projuris.";
        if (!List.of("todas", "hoje", "atrasadas", "futuras").contains(filter)) return "Filtro do Projuris inválido.";
        if (!countOnly && (pageSize < 5 || pageSize > 15)) return "Escolha de 5 a 15 tarefas por página. O padrão é 5.";
        if (!countOnly && page < 1) return "A primeira página é a página 1.";
        if (deadline != null && !deadline.equals("hoje")) {
            try { LocalDate.parse(deadline); }
            catch (java.time.format.DateTimeParseException invalid) { return "Informe uma data válida no formato AAAA-MM-DD."; }
        }
        String installedPython = System.getenv("PROJURIS_PYTHON");
        boolean packaged = installedPython != null && !installedPython.isBlank();
        boolean hasEnvFile = !packaged && Files.isRegularFile(Path.of(".env.projuris"));
        List<String> command = new ArrayList<>();
        if (packaged) {
            command.add(installedPython);
        } else {
            command.addAll(List.of("uv", "run", "--project", "tools/projuris", "--locked"));
            if (hasEnvFile) command.addAll(List.of("--env-file", ".env.projuris"));
            command.add("python");
        }
        command.addAll(List.of("tools/projuris/session.py", "--filter", filter));
        if (deadline != null) command.addAll(List.of("--deadline", deadline));
        if (taskId != null) command.addAll(List.of("--task-id", taskId));
        if (plannedDate) command.addAll(List.of("--date-field", "prevista"));
        if (detail) command.add("--detail");
        if (daily) command.add("--daily");
        if (!PROFILE_ACCESS.tryAcquire())
            return "Já existe uma consulta ao Projuris em andamento. Tente novamente em instantes.";
        Path output = null;
        Process worker = null;
        try {
            Files.createDirectories(Path.of("work", "projuris"));
            output = Files.createTempFile(Path.of("work", "projuris"), "query-", ".log");
            var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
            if (!packaged) {
                builder.environment().remove("PROJURIS_LOGIN");
                builder.environment().remove("PROJURIS_PASSWORD");
                if (!daily) builder.environment().put("PROJURIS_HEADLESS", "false");
                builder.environment().put("PROJURIS_REQUIRE_SESSION", Boolean.toString(!hasEnvFile));
            }
            builder.environment().put("PROJURIS_LOGIN_TIMEOUT_MS", "25000");
            builder.environment().put("PYTHONIOENCODING", "utf-8");
            worker = builder.start();
            if (!worker.waitFor(100, TimeUnit.SECONDS)) return "A consulta ao Projuris excedeu o tempo limite.";
            if (worker.exitValue() == 3)
                return "🔐 O Projuris pediu login e não consegui renovar a sessão. Confira as credenciais ou conclua a autenticação no Firefox local.";
            if (worker.exitValue() != 0) return "Não consegui consultar o Projuris. Confira a sessão do Firefox local.";
            try (var lines = Files.lines(output)) {
                var data = lines.filter(line -> line.startsWith("{")).findFirst();
                if (data.isEmpty()) return "O Projuris não retornou um resultado legível.";
                if (daily) return data.get();
                var result = mapper.readTree(data.get());
                var tasks = result.path("tarefas");
                if (!tasks.isArray()) return "O Projuris não retornou uma lista de tarefas.";
                if (taskId != null) {
                    if (tasks.isEmpty()) return "Não encontrei essa tarefa no painel pessoal do Projuris.";
                    if (detail) {
                        var details = tasks.get(0).path("detalhes");
                        String panel = details.path("painel").asString("");
                        if (panel.isBlank()) return "Não consegui ler o painel de detalhes da tarefa.";
                        return "📋 Projuris · Detalhes da tarefa #" + taskId + "\n"
                            + "Cliente: " + field(tasks.get(0), "cliente", 100) + "\n"
                            + "Processo: " + field(tasks.get(0), "vinculo", 100) + "\n\n" + panel
                            + "\n\nEstado das seções: " + details.path("secoes")
                            + (details.path("truncado").asBoolean() ? "\nLeitura parcial: limite de texto atingido." : "");
                    }
                    String description = tasks.get(0).path("descricao").asString("Não informada.");
                    var fullText = FULL_TEXT_LINK.matcher(description);
                    String link = fullText.find() ? fullText.group(1) : null;
                    return "📄 Projuris · Descrição da tarefa #" + taskId + "\n\n"
                        + FULL_TEXT_LINK.matcher(description).replaceAll("").strip()
                        + (link == null ? "" : "\n\nInteiro teor\n" + link);
                }
                String dateLabel = deadline == null ? "" : (plannedDate ? " · data prevista " : " · data fatal ")
                    + LocalDate.parse(result.path("data_fatal").asString())
                        .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));
                if (!clientKey.isEmpty()) {
                    var matches = new ArrayList<tools.jackson.databind.JsonNode>();
                    for (var task : tasks) {
                        String name = " " + normalizeName(task.path("cliente").asString("")) + " ";
                        if (name.contains(" " + clientKey + " ")) matches.add(task);
                    }
                    var reply = new StringBuilder("📋 Projuris").append(dateLabel).append("\n");
                    int total = matches.size();
                    if (total == 0) return reply.append("Não encontrei tarefas para ").append(client.strip()).append('.').toString();
                    reply.append(countOnly ? "" : "Sim. ").append(total)
                        .append(total == 1 ? " tarefa para " : " tarefas para ").append(client.strip()).append('.');
                    if (!countOnly) {
                        int pages = (total - 1) / pageSize + 1;
                        if (page > pages) return reply.append("\nEscolha uma página entre 1 e ").append(pages).toString();
                        int start = (page - 1) * pageSize;
                        int end = Math.min(start + pageSize, total);
                        for (var task : matches.subList(start, end)) {
                            reply.append("\n\n");
                            if (isHearing(task)) reply.append("⚖ AUDIÊNCIA · ");
                            reply.append(field(task, "tipo", 100)).append(" · #").append(field(task, "id", 24))
                                .append("\nCliente: ").append(field(task, "cliente", 100))
                                .append("\nProcesso: ").append(field(task, "vinculo", 100));
                            if (!summary) reply.append("\nData prevista: ").append(field(task, "prevista", 40))
                                .append("\nData fatal: ").append(field(task, "fatal", 40));
                        }
                        if (pages > 1) reply.append("\n\nPágina ").append(page).append('/').append(pages).append('.');
                        if (page < pages) reply.append(" Peça a próxima página para continuar.");
                    }
                    return reply.toString();
                }
                if (countOnly) {
                    String scope = deadline != null ? (plannedDate ? "previstas para " : "com prazo fatal em ")
                        + LocalDate.parse(result.path("data_fatal").asString())
                            .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                        : switch (filter) {
                            case "hoje" -> "pendentes para hoje";
                            case "atrasadas" -> "atrasadas";
                            case "futuras" -> "futuras";
                            default -> "no painel pessoal";
                        };
                    return "📋 Projuris · " + tasks.size() + (tasks.size() == 1 ? " tarefa " : " tarefas ") + scope + ".";
                }
                var reply = new StringBuilder("📋 Projuris · Painel pessoal · ").append(filter);
                if (deadline != null) reply.append(dateLabel);
                reply.append("\n").append(tasks.size()).append(" resultado(s) em ")
                    .append(result.path("tarefas_lidas").asInt()).append(" tarefas carregadas.");
                var ordered = new ArrayList<tools.jackson.databind.JsonNode>();
                tasks.forEach(ordered::add);
                if (summary) {
                    ordered.sort(java.util.Comparator.comparing(task -> !isHearing(task)));
                    long hearings = ordered.stream().filter(ProjurisDevQuery::isHearing).count();
                    reply.append("\nResumo · audiências identificadas: ").append(hearings);
                }
                int total = ordered.size();
                if (total == 0) return reply.toString();
                int pages = (total - 1) / pageSize + 1;
                if (page > pages) return reply.append("\nEscolha uma página entre 1 e ").append(pages).toString();
                int start = (page - 1) * pageSize;
                int end = start + Math.min(pageSize, total - start);
                reply.append("\nPágina ").append(page).append('/').append(pages)
                    .append(" · tarefas ").append(start + 1).append(" a ").append(end).append('.');
                for (int index = start; index < end; index++) {
                    var task = ordered.get(index);
                    if (summary) {
                        reply.append("\n\n").append(index + 1).append(". ");
                        if (isHearing(task)) reply.append("⚖ AUDIÊNCIA · ");
                        reply.append(field(task, "tipo", 100)).append(" · #").append(field(task, "id", 24))
                            .append("\nCliente: ").append(field(task, "cliente", 100))
                            .append("\nProcesso: ").append(field(task, "vinculo", 100));
                        continue;
                    }
                    reply.append("\n\n").append(index + 1).append(". ").append(field(task, "tipo", 100))
                        .append(" · #").append(field(task, "id", 24))
                        .append("\nStatus: ").append(field(task, "situacao", 40).toUpperCase(Locale.ROOT))
                        .append("\nCliente: ").append(field(task, "cliente", 100))
                        .append("\nResponsáveis: ").append(field(task, "responsaveis", 130))
                        .append("\nData prevista: ").append(field(task, "prevista", 40))
                        .append("\nData fatal: ").append(field(task, "fatal", 40))
                        .append("\nProcesso: ").append(field(task, "vinculo", 100))
                        .append("\n\nDescrição: ").append(preview(task.path("descricao").asString("")));
                }
                if (page < pages && plannedDate && deadline != null) {
                    reply.append("\n\nPeça a próxima página para continuar esta consulta.");
                } else if (page < pages) {
                    reply.append("\n\nPróxima página\n/projuris ").append(filter);
                    reply.append(summary ? " resumo" : " detalhado");
                    if (deadline != null) reply.append(" prazo ").append(result.path("data_fatal").asString());
                    reply.append(" página ").append(page + 1).append(' ').append(pageSize).append(" por página");
                }
                return reply.toString();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "A consulta ao Projuris foi interrompida.";
        } catch (IOException | RuntimeException failure) {
            return "Não consegui iniciar ou ler a consulta local do Projuris.";
        } finally {
            if (worker != null && worker.isAlive()) {
                worker.descendants().forEach(ProcessHandle::destroyForcibly);
                worker.destroyForcibly();
            }
            if (output != null) {
                try { Files.deleteIfExists(output); }
                catch (IOException ignored) { /* Temporary output stays in the ignored work directory. */ }
            }
            PROFILE_ACCESS.release();
        }
    }
    private static String normalizeName(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFD).toLowerCase(Locale.ROOT)
            .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static boolean isHearing(tools.jackson.databind.JsonNode task) {
        String type = Normalizer.normalize(task.path("tipo").asString(""), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return Pattern.compile("\\baudiencias?\\b").matcher(type).find();
    }

    private static String preview(String description) {
        String text = FULL_TEXT_LINK.matcher(description).replaceAll("")
            .replaceFirst("(?i)Inteiro Teor.*$", "").replaceAll("\\s+", " ").strip();
        if (text.isBlank()) return "Não informada";
        if (text.length() <= 180) return text;
        String prefix = text.substring(0, 180);
        int sentence = Math.max(prefix.lastIndexOf(". "), Math.max(prefix.lastIndexOf("! "), prefix.lastIndexOf("? ")));
        if (sentence >= 45) return prefix.substring(0, sentence + 1);
        int word = prefix.lastIndexOf(' ');
        return (word > 0 ? prefix.substring(0, word) : prefix) + "…";
    }

    private static String field(tools.jackson.databind.JsonNode task, String name, int max) {
        String value = task.path(name).asString("").replaceAll("\\s+", " ").strip();
        if (value.isEmpty()) return "Não informado";
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
