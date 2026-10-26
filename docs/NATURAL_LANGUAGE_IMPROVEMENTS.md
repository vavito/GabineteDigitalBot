# Interpretação natural e continuidade

Implementação de 26/10/2026, motivada pelo teste do cliente sobre lavar o carro às 14h e receber aviso 15 minutos antes.

1. Lembretes: ativação conjunta de criação/entrega, avisos avulsos com horário relativo e antecedência própria para eventos aprovados. O Calendar continua sendo a fonte dos horários; alterações/cancelamentos externos são considerados na próxima consulta. Preferências são do evento específico; recriar ou mudar a instância de uma recorrência pode exigir novo pedido.
2. Interpretação: seleção por objetivo, pedidos coloquiais, prioridade normal e duração padrão de evento. Perguntas ficam para dados essenciais/ambíguos. O fluxo avulso não exige duração. O modelo continua Sol 6.1 low.
3. Continuidade: estado operacional temporário por conversa, recuperado mesmo sem histórico recente, com campos pendentes, fatos e estados reais de aprovação. Retenção de 24h e limpeza horária. Conteúdo bruto de anexos/transcrições não é guardado nessa memória.
4. Execução: até oito ações diferentes, dez chamadas dentro do teto de tokens, identidade canônica por pedido e resultado de todas as etapas. Aprovações continuam obrigatórias e cada proposta recebe cartão próprio. Falhas parciais são relatadas e ações idênticas do mesmo pedido são deduplicadas.
5. Avaliação: testes determinísticos com banco isolado e seis cenários com a OpenAI real. Nenhum envio externo ou criação nas contas do cliente durante a avaliação. Procedimento em EVALUATION.md.

## Uso

- “Não deixa eu esquecer de beber água daqui a um minuto.”
- “Agenda que eu tenho que lavar o carro amanhã às 14h, me avisa 15 minutos antes.”
- “Me lembra de ligar pro Robson daqui a dois minutos e de conferir os recibos daqui a três.”
- “Crie no Google Agenda uma reunião amanhã às 14h, duração padrão, e me avise 15 minutos antes.” (exige aprovação)

As notificações dependem do backend ativo, do envio Telegram e do processamento da fila. O poller de lembretes roda a cada 5 segundos; o de eventos, a cada minuto. Resumo diário e limites financeiros continuam configurações separadas.
