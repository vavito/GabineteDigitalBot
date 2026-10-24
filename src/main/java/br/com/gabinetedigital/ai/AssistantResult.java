package br.com.gabinetedigital.ai;
import java.util.List;
import java.util.UUID;
import java.math.BigDecimal;
public record AssistantResult(UUID requestId, UUID conversationId, String provider, String model, String status,
                              String text, List<ToolRegistry.Result> toolResults,
                              LlmGateway.Usage usage,BigDecimal estimatedCostUsd,long durationMs) {
    public AssistantResult(UUID requestId,UUID conversationId,String provider,String model,String status,
                           String text,List<ToolRegistry.Result> toolResults,LlmGateway.Usage usage) {
        this(requestId,conversationId,provider,model,status,text,toolResults,usage,null,0);
    }
}
