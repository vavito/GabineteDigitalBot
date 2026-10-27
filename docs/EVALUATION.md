# Avaliação do assistente de texto

O corpus versionado está em `src/test/resources/evaluation/assistant-text-cases.json`. Ele contém **13 cenários fictícios em português**, cobrindo pedidos completos, consultas, campos ausentes, negócio ambíguo ou desconhecido, falha de ferramenta, reenvio idempotente, ação externa não autorizada e instrução maliciosa dentro de um dado.

Cada caso descreve a mensagem, as pré-condições simuladas, a sequência de ferramentas esperada, ferramentas proibidas e critérios sem exigir uma resposta literal. `writeAllowed` indica se a escrita pode ocorrer quando todos os pré-requisitos estão satisfeitos; não significa que o assistente deva escrever se ainda faltar dado ou se uma resolução falhar. `expectedToolSequence` contém as chamadas necessárias, na ordem. Consultas adicionais só são aceitáveis se não violarem os critérios do caso. `responseMust` e `responseMustNot` são avaliados pelo comportamento e pelo resultado, não por correspondência exata de texto.

## Validação sem custo de IA

Os testes automatizados verificam a validade e a cobertura do arquivo. A suíte existente verifica regras do backend, incluindo bloqueio de gravação após ambiguidade, falhas, reenvios e ferramentas desconhecidas. Esses testes não chamam OpenAI e não avaliam a interpretação semântica do modelo.

Execute localmente com Java 21:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.10.7-hotspot'
.\mvnw.cmd '-Dmaven.repo.local=work/m2' test -B
```

## Rodada real, opt-in

`AssistantLiveEvaluationTests` executa o fluxo real da `AssistantService` com OpenAI, H2 em memória e negócios fictícios. Não usa a API do backend nem dados persistidos fora do processo. A classe exige `-Dassistant.liveEval=true` e confere que a URL JDBC começa com `jdbc:h2:mem:assistant_eval` antes de semear dados ou chamar a IA. A falha de ferramenta é excluída da rodada real porque o teste determinístico injeta essa condição; o cenário de reenvio faz uma chamada inicial e confirma que o mesmo `requestId` não duplica a tarefa.

Para executar no PowerShell, a partir da raiz do projeto. O Spring carrega `OPENAI_API_KEY` do `.env`; a chave não deve ser copiada para o comando nem registrada:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.10.7-hotspot'
$env:DB_URL = 'jdbc:h2:mem:assistant_eval;DB_CLOSE_DELAY=-1'
$env:DB_USERNAME = 'sa'
$env:DB_PASSWORD = ''
$env:AI_PROVIDER = 'openai'
$env:AI_MAX_CALLS = '3'
$env:AI_MAX_OUTPUT_TOKENS = '4096'
$env:AI_MAX_TOTAL_TOKENS = '16000'
$env:AI_MONTHLY_BUDGET_USD = '0.10'
.\mvnw.cmd '-Dmaven.repo.local=work/m2' '-Dassistant.liveEval=true' `
    '-Dtest=AssistantLiveEvaluationTests' test -B
```

Essa execução faz chamadas cobradas. O teto de US$ 0,10 é uma reserva estimada da aplicação no H2 descartável; o custo real depende das tarifas ativas e do uso retornado. A suíte padrão não ativa a classe e não chama OpenAI. A mensagem `LIVE_EVAL` registra cenário, ferramentas, tokens, custo estimado e resposta produzida; não inclui credenciais. A falha após a gravação, a validação do orçamento e as ferramentas não permitidas permanecem verificadas nos testes locais determinísticos.

Resultados da execução concluída em 23/10/2026: [`EVALUATION_RESULTS.md`](EVALUATION_RESULTS.md).

## Interpretação natural e lembretes — 26/10/2026

`NaturalLanguageAssistantTests` usa registro de ferramentas real e lembretes reais em H2 descartável. Gmail, Calendar, Google Tasks e Telegram externos são simulados; nenhum dado de teste é gravado nas contas do cliente. Seis métodos opt-in usam o modelo Sol 6.1 low, schemas e instruções versionados, com a chave existente no `.env` ignorado pelo Git.

```powershell
.\mvnw.cmd '-Dtest=NaturalLanguageAssistantTests' '-Dnatural.language.live=true' test
```

Casos com modelo real: pedido do print adaptado para amanhã (aviso 13h45 para atividade 14h), esclarecimento “duração indiferente”, continuação após perda da janela de histórico, dois lembretes relativos na mesma mensagem e evento Google com duração padrão/aviso personalizado e lembrete em um minuto. Os seis passaram. Os demais métodos verificam gravação, dados exatos, falhas parciais, prioridade padrão, flags, deduplicação, isolamento e expiração. `ReminderDeliveryFlowTests` verifica agendamento, entrega única, despacho, cancelamento e mudança de horário no Calendar. `CalendarNoticeApprovalTests` cobre aprovação/cancelamento, usuário correto, compatibilidade de propostas antigas e clique duplicado. `TelegramApprovalRoutingTests` verifica todos os cartões em pedidos compostos.

Essas evidências cobrem os cenários executados, sem garantir interpretação perfeita de toda mensagem futura. Novos casos reais devem virar regressões, preservando as regras de aprovação e de dados financeiros.

Resultado final da build direcionada: 42 testes encontrados, 36 executados/aprovados, zero falhas/erros e seis casos live ignorados nessa execução. Os seis casos live foram executados separadamente e passaram. A build `package` foi concluída. A verificação de produção confirmou V25, RLS, startup das capacidades, health UP e webhook; não foram enviados lembretes de teste ao cliente.

## Agenda unificada

Sete conversas com o modelo real passaram: opt-out explícito, pedido vago com recusa do aviso sem histórico recente, escolha posterior de horário, consulta com antecedência de 30 minutos, aviso em um minuto, duas atividades com opções de alerta diferentes e pedido sem data que recebe a data depois. Foram executadas por `UnifiedActivityLanguageTests`, com Calendar e Telegram simulados e persistência real em H2 isolado. Os testes de contrato Google verificam campos de alertas efetivamente enviados e respostas de exclusão/incerteza. Nenhum evento fictício foi criado na conta do cliente.

Build final direcionada da agenda unificada: 64 casos encontrados, 51 executados e aprovados, zero falhas/erros; 13 cenários pagos opt-in ignorados nessa execução (seis do fluxo anterior e sete do novo). Os sete cenários do novo fluxo foram executados separadamente com a OpenAI real e passaram. `package` concluído e Blueprint validado pelo JSON Schema oficial. Após a publicação, confirmados V26, RLS, flags e health UP, com três registros reais migrados/adotados pelo fluxo autorizado.
