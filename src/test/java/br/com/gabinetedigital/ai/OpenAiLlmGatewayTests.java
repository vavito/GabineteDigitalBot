package br.com.gabinetedigital.ai;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class OpenAiLlmGatewayTests {
    final JsonMapper mapper=JsonMapper.builder().build();
    @Test void sendsResponsesContractAndParsesToolsAndUsage() throws Exception {
        var captured=new AtomicReference<String>(); var auth=new AtomicReference<String>();
        var server=server(200,"""
            {"status":"completed","output":[
             {"type":"reasoning","id":"r1","encrypted_content":"opaque"},
             {"type":"function_call","call_id":"c1","name":"listBusinesses","arguments":"{}"}],
             "usage":{"input_tokens":100,"output_tokens":60,"output_tokens_details":{"reasoning_tokens":40}}}
            """,captured,auth);
        try {
            var gateway=gateway(server);
            var result=gateway.respond("instrucoes",List.of(Map.of("role","user","content","negocios")),List.of());
            var request=mapper.readTree(captured.get());
            assertThat(auth.get()).isEqualTo("Bearer fake-test-key");
            assertThat(request.path("model").asString()).isEqualTo("gpt-6-luna");
            assertThat(request.path("store").asBoolean()).isFalse();
            assertThat(request.path("parallel_tool_calls").asBoolean()).isFalse();
            assertThat(request.path("reasoning").path("effort").asString()).isEqualTo("xhigh");
            assertThat(request.path("max_output_tokens").asInt()).isEqualTo(32768);
            assertThat(result.calls()).containsExactly(new LlmGateway.ToolCall("c1","listBusinesses","{}"));
            assertThat(result.output()).hasSize(2);
            assertThat(result.usage()).isEqualTo(new LlmGateway.Usage(100,60,40));
        } finally { server.stop(0); }
    }
    @Test void parsesFinalText() throws Exception {
        var server=server(200,"""
            {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Qual negocio?"}]}],"usage":{}}
            """,new AtomicReference<>(),new AtomicReference<>());
        try { assertThat(gateway(server).respond("",List.of(),List.of()).text()).isEqualTo("Qual negocio?"); }
        finally { server.stop(0); }
    }
    @Test void doesNotLeakProviderErrorBodyOrRetry() throws Exception {
        var server=server(401,"fake-test-key confidential-provider-error",new AtomicReference<>(),new AtomicReference<>());
        try {
            assertThatThrownBy(()->gateway(server).respond("",List.of(),List.of()))
                .isInstanceOf(LlmUnavailableException.class).hasMessageContaining("401")
                .hasMessageNotContaining("fake-test-key").hasMessageNotContaining("confidential");
        } finally { server.stop(0); }
    }
    @Test void incompleteResponseCannotExecuteItsTool() throws Exception {
        var server=server(200,"""
            {"status":"incomplete","output":[{"type":"function_call","call_id":"x","name":"registerExpense","arguments":"{}"}]}
            """,new AtomicReference<>(),new AtomicReference<>());
        try {
            assertThatThrownBy(()->gateway(server).respond("",List.of(),List.of()))
                .isInstanceOf(LlmUnavailableException.class).hasMessageContaining("nao concluiu");
        } finally { server.stop(0); }
    }
    @Test void explainsExhaustedCreditsWithoutExposingProviderMessage() throws Exception {
        var server=server(429,"""
            {"error":{"code":"credit_balance_exhausted","type":"insufficient_quota","message":"confidential-provider-error fake-test-key"}}
            """,new AtomicReference<>(),new AtomicReference<>());
        try {
            assertThatThrownBy(()->gateway(server).respond("",List.of(),List.of()))
                .isInstanceOf(LlmUnavailableException.class).hasMessageContaining("sem creditos de API")
                .hasMessageNotContaining("confidential").hasMessageNotContaining("fake-test-key");
        } finally { server.stop(0); }
    }
    @Test void failsClosedWhenRealProviderHasNoKey() {
        var properties=new AiProperties("openai","gpt-6-luna","low","",4,2048,30000,30);
        assertThatThrownBy(()->new AiConfiguration().llmGateway(properties,mapper))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("OPENAI_API_KEY");
    }
    OpenAiLlmGateway gateway(HttpServer server) {
        return new OpenAiLlmGateway(HttpClient.newHttpClient(),URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v1/responses"),
            new AiProperties("openai","gpt-6-luna","xhigh","fake-test-key",4,32768,120000,120),mapper);
    }
    HttpServer server(int status,String body,AtomicReference<String> captured,AtomicReference<String> auth) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/responses",exchange->{
            captured.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            var bytes=body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(status,bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start(); return server;
    }
}
