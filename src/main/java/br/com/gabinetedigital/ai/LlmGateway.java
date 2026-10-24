package br.com.gabinetedigital.ai;

import java.util.List;
import java.util.Map;

/** Provider boundary. Input and output items preserve tool and reasoning continuations. */
public interface LlmGateway {
    Reply respond(String instructions, List<Map<String, Object>> input,
                  List<Map<String, Object>> tools);
    default Reply respond(String instructions, List<Map<String, Object>> input,
                          List<Map<String, Object>> tools, int maxOutputTokens) {
        return respond(instructions,input,tools);
    }

    record ToolCall(String callId, String name, String arguments) {}
    record Usage(long inputTokens, long outputTokens, long reasoningTokens) {}
    record Reply(List<Map<String, Object>> output, List<ToolCall> calls,
                 String text, Usage usage) {}
    String provider();
    String model();
}
