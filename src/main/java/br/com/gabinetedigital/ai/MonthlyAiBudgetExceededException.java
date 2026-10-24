package br.com.gabinetedigital.ai;

public class MonthlyAiBudgetExceededException extends LlmUnavailableException {
    public MonthlyAiBudgetExceededException() {
        super("Orcamento mensal estimado da IA atingido. Nenhuma nova chamada foi iniciada.");
    }
}
