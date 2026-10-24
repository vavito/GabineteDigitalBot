package br.com.gabinetedigital.ai;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Loads action permissions separately from the provider's function schemas. */
@Component
public class ActionPolicyCatalog {
    private record PolicyFile(List<ActionPolicy> actions) {}

    private final Map<String, ActionPolicy> policies;

    public ActionPolicyCatalog(ObjectMapper mapper) throws Exception {
        var resource = new ClassPathResource("ai/action-policies-v1.json");
        var root = mapper.readValue(resource.getContentAsString(StandardCharsets.UTF_8), PolicyFile.class);
        if (root.actions() == null || root.actions().isEmpty())
            throw new IllegalStateException("O catalogo de politicas de acoes esta vazio.");

        var loaded = new LinkedHashMap<String, ActionPolicy>();
        for (var policy : root.actions()) {
            if (policy.name() == null || policy.name().isBlank() || policy.autonomy() == null
                || policy.rationale() == null || policy.rationale().isBlank())
                throw new IllegalStateException("Politica de acao incompleta.");
            if (loaded.putIfAbsent(policy.name(), policy) != null)
                throw new IllegalStateException("Nome de acao duplicado no catalogo de politicas.");
        }
        policies = Collections.unmodifiableMap(loaded);
    }

    public Optional<ActionPolicy> find(String name) {
        return Optional.ofNullable(policies.get(name));
    }

    public ActionPolicy require(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("Acao sem politica declarada."));
    }

    public Collection<ActionPolicy> all() {
        return policies.values();
    }

    /** Ensures every provider schema has an available backend policy. */
    public void validateToolNames(Set<String> toolNames) {
        for (String toolName : toolNames) {
            var policy = require(toolName);
            if (!policy.available())
                throw new IllegalStateException("Ferramenta publicada sem disponibilidade na politica.");
        }
        for (var policy : policies.values()) {
            if (policy.available() && !toolNames.contains(policy.name()))
                throw new IllegalStateException("Politica indica ferramenta disponivel sem schema correspondente.");
        }
    }
}
