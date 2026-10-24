package br.com.gabinetedigital.ai;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Minimal Responses API adapter. No automatic retries, SDK dependency or credential logging. */
public final class OpenAiLlmGateway implements LlmGateway {
    private final HttpClient client;
    private final URI endpoint;
    private final AiProperties properties;
    private final ObjectMapper mapper;

    public OpenAiLlmGateway(HttpClient client, URI endpoint, AiProperties properties, ObjectMapper mapper) {
        this.client=client; this.endpoint=endpoint; this.properties=properties; this.mapper=mapper;
    }
    @Override public String provider() { return "openai"; }
    @Override public String model() { return properties.model(); }

    @Override
    @SuppressWarnings("unchecked")
    public Reply respond(String instructions, List<Map<String,Object>> input, List<Map<String,Object>> tools) {
        return respond(instructions,input,tools,properties.maxOutputTokens());
    }

    @Override
    @SuppressWarnings("unchecked")
    public Reply respond(String instructions, List<Map<String,Object>> input, List<Map<String,Object>> tools,
                         int maxOutputTokens) {
        var payload = new LinkedHashMap<String,Object>();
        payload.put("model", model());
        payload.put("instructions", instructions);
        payload.put("input", input);
        payload.put("tools", tools);
        payload.put("parallel_tool_calls", false);
        payload.put("store", false);
        // Preserve encrypted reasoning items when manually replaying a stateless tool loop.
        payload.put("include", List.of("reasoning.encrypted_content"));
        payload.put("reasoning", Map.of("effort", properties.effort()));
        payload.put("max_output_tokens", maxOutputTokens);
        try {
            var request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(properties.timeoutSeconds()))
                .header("Authorization", "Bearer " + properties.apiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload))).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw providerFailure(response.statusCode(),response.body());
            var root = mapper.readTree(response.body());
            if (!"completed".equals(root.path("status").asString()))
                throw new LlmUnavailableException("A OpenAI nao concluiu a resposta. Nenhuma ferramenta desta resposta foi executada.");
            if (!root.path("output").isArray()) throw new LlmUnavailableException("Resposta invalida da OpenAI.");
            var items = new ArrayList<Map<String,Object>>();
            var calls = new ArrayList<ToolCall>();
            var text = new StringBuilder();
            for (var item : root.path("output")) {
                items.add(mapper.convertValue(item, Map.class));
                if ("function_call".equals(item.path("type").asString())) {
                    if (!item.path("call_id").isString() || !item.path("name").isString()
                        || !item.path("arguments").isString()) throw new LlmUnavailableException("Chamada de ferramenta invalida.");
                    calls.add(new ToolCall(item.path("call_id").asString(), item.path("name").asString(), item.path("arguments").asString()));
                }
                if ("message".equals(item.path("type").asString())) {
                    for (var content : item.path("content")) {
                        if ("output_text".equals(content.path("type").asString())) text.append(content.path("text").asString());
                        if ("refusal".equals(content.path("type").asString())) text.append("Nao posso atender a este pedido.");
                    }
                }
            }
            var usage = root.path("usage");
            return new Reply(items, calls, text.toString(), new Usage(
                usage.path("input_tokens").asLong(0), usage.path("output_tokens").asLong(0),
                usage.path("output_tokens_details").path("reasoning_tokens").asLong(0)));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new LlmUnavailableException("Chamada a OpenAI interrompida.");
        } catch (LlmUnavailableException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new LlmUnavailableException("Falha de comunicacao ou resposta invalida da OpenAI.");
        }
    }
    private LlmUnavailableException providerFailure(int status,String body) {
        String code="";
        try { code=mapper.readTree(body).path("error").path("code").asString(""); }
        catch (RuntimeException ignored) { /* Never expose a raw provider body. */ }
        var message=switch(code) {
            case "credit_balance_exhausted" -> "OpenAI sem creditos de API. Adicione creditos no painel de faturamento da OpenAI.";
            case "insufficient_quota" -> "Cota de API OpenAI indisponivel. Confira saldo e limites de faturamento.";
            case "project_spend_limit_exceeded", "organization_usage_limit_exceeded" ->
                "Limite de gastos ou uso da OpenAI atingido. Confira os limites do projeto e da organizacao.";
            case "rate_limit_exceeded" -> "Limite temporario de requisicoes ou tokens da OpenAI atingido. Aguarde antes de tentar novamente.";
            default -> "OpenAI indisponivel ou configuracao recusada (HTTP " + status + ").";
        };
        return new LlmUnavailableException(message);
    }
}
