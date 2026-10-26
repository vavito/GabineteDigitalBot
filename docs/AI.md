# Camada de IA

OpenAI foi escolhida como primeiro provedor. A aplicação usa a Responses API por um adaptador HTTP isolado em `LlmGateway`. Não foi adicionado treinamento de modelo nem dependência de um framework de agentes.

## Modos

- `AI_PROVIDER=simulated`: padrão. Sem rede ou créditos de IA; usa comandos determinísticos, não interpretação de linguagem natural. As ferramentas executam operações reais no banco configurado, por isso use dados de desenvolvimento.
- `AI_PROVIDER=openai`: chamadas reais e cobradas. Exige `OPENAI_API_KEY`, disponível apenas no ambiente do processo. Não há fallback silencioso para simulação. A inicialização falha se a chave não estiver configurada.

Modelo padrão: `gpt-6.1-sol`. Esforço padrão: `low` (leve), por escolha do usuário em 25/10/2026. Essa configuração também é usada na análise de imagens e PDFs. A transcrição de áudio mantém seu modelo específico.

## Configuração

O Spring carrega `.env` da pasta de execucao usando importacao opcional como Java Properties; use valores sem aspas. `.env.example` e a referencia versionada. A chave real fica apenas no `.env` local e nao deve ser compartilhada nem registrada em logs. Sem `.env`, o provedor continua simulado por padrao. Variaveis do terminal ou IDE prevalecem sobre o arquivo. No Render, modelo, esforço e tarifas estão declarados como configurações públicas no Blueprint, seguindo o arquivo exportado em 25/10/2026. Credenciais e valores específicos de cada serviço usam `sync: false`; mudanças nas configurações públicas devem acompanhar o `render.yaml`.

| Variável | Padrão | Função |
| --- | --- | --- |
| `AI_PROVIDER` | `simulated` | Escolha explícita do adaptador |
| `OPENAI_MODEL` | `gpt-6.1-sol` | Modelo enviado à API |
| `OPENAI_REASONING_EFFORT` | `low` | Esforço leve solicitado pelo usuário |
| `OPENAI_API_KEY` | Vazio | Credencial obrigatória no modo real |
| `AI_MAX_CALLS` | `10` | Máximo de chamadas por pedido |
| `AI_MAX_OUTPUT_TOKENS` | `32768` | Teto de saída por chamada, incluindo raciocínio; não é consumo obrigatório |
| `AI_MAX_TOTAL_TOKENS` | `120000` | Teto de tokens conhecidos por pedido; também limita a saída da próxima chamada |
| `AI_TIMEOUT_SECONDS` | `120` | Timeout de conexão e de cada requisição HTTP |
| `AI_MONTHLY_BUDGET_USD` | `0.00` | Teto mensal local em USD; zero deixa o bloqueio desativado |
| `AI_INPUT_USD_PER_MILLION_TOKENS` | `2.00` | Tarifa padrão de entrada usada no custo estimado |
| `AI_OUTPUT_USD_PER_MILLION_TOKENS` | `10.00` | Tarifa padrão de saída usada no custo estimado |
| `AUDIO_TRANSCRIPTION_ENABLED` | `false` | Ativa transcrição e interpretação de áudio no fluxo Telegram |
| `OPENAI_TRANSCRIPTION_MODEL` | `gpt-transcribe` | Modelo para transcrição de arquivos de áudio |
| `OPENAI_TRANSCRIPTION_TIMEOUT_SECONDS` | `120` | Timeout da chamada de transcrição |
| `CONVERSATION_HISTORY_TURNS` | `8` | Maximo de turnos anteriores completos enviados a IA |
| `CONVERSATION_HISTORY_MAX_CHARACTERS` | `24000` | Limite de caracteres do historico anterior, sem contar o pedido atual e as instrucoes |
| `CONVERSATION_TOOL_CONTEXT_MAX_CHARACTERS` | `6000` | Limite da representacao historica dos resultados de ferramentas |

O limite total de tokens agora também restringe o `max_output_tokens` da próxima chamada com base no consumo já conhecido. A entrada da chamada ainda só é informada pelo provedor ao terminar; por isso, uma chamada isolada pode ultrapassar o total configurado. O número de chamadas e cada timeout são limitados; com os padrões atuais, o tempo de espera de rede fica limitado a quatro chamadas de até 120 segundos cada.

O modelo registra uma linha por chamada em `llm_call_metrics`, com provedor, modelo, esforço, tokens informados pela API, duração e custo estimado. O endpoint local `GET /api/assistant/usage` mostra o acumulado do mês UTC, o valor reservado e até 50 chamadas recentes, sem texto do usuário nem argumentos das ferramentas. A resposta de cada mensagem também inclui `estimatedCostUsd` e `durationMs`.

Para `gpt-6.1-sol`, os valores padrão são US$ 2,00 por milhão de tokens de entrada e US$ 10,00 por milhão de tokens de saída. O custo é calculado com base em tokens concluídos, cobrando entrada pela tarifa sem cache como estimativa conservadora; tokens de raciocínio já estão incluídos na saída. A tarifa vigente deve ser conferida na [página oficial do modelo GPT-6.1 Sol](https://developers.openai.com/api/docs/models/gpt-6.1-sol) e atualizada no `.env` se o modelo ou a modalidade de processamento mudar.

Quando `AUDIO_TRANSCRIPTION_ENABLED=true`, áudios no Telegram usam a mesma `OPENAI_API_KEY` e o endpoint oficial de transcrição com `gpt-transcribe`; a chamada seguinte ao assistente usa o modelo e o esforço configurados em `OPENAI_MODEL` e `OPENAI_REASONING_EFFORT`, mesmo que o fluxo de texto continue simulado. A tabela oficial lista `gpt-transcribe` a US$ 0,0045 por minuto de áudio. Essa cobrança por duração ainda não aparece no relatório de custo por tokens; inclua-a no acompanhamento e confira a [página oficial de preços](https://developers.openai.com/api/docs/pricing) antes de ativar. Um teste real no Telegram confirmou transcrição e resposta; a flag voltou a ficar desligada no Render.

Quando `DOCUMENT_EXTRACTION_ENABLED=true`, qualquer imagem JPEG/PNG segue à Responses API com `store=false` e saída JSON Schema. O modelo `OPENAI_MODEL` recebe a imagem e o pedido/legenda; retorna resumo visual curto, resposta preliminar ao pedido, fatos relevantes e incertezas. A chamada é registrada em `llm_call_metrics`, incluindo os tokens de imagem reportados como entrada. O relatório estima custo pela tarifa local de entrada/saída, que precisa acompanhar o modelo configurado. A extração não persiste OCR integral e encaminha somente os dados curtos ao assistente. Uma escrita só ocorre se o pedido a justificar e os campos obrigatórios estiverem claros. Ver [política de anexos](ATTACHMENTS.md), [guia de visão](https://developers.openai.com/api/docs/guides/images-vision) e [preços](https://developers.openai.com/api/docs/pricing). A flag fica desligada no Render fora dos testes controlados.

O assistente responde no Telegram com texto simples formatado para leitura em celular. O envio converte o subconjunto comum de Markdown em texto sem asteriscos literais, e resultados de escrita usam confirmações determinísticas com os dados salvos, sem expor nomes de ferramentas ou detalhes internos do banco.

Para ativar o teto local, defina `AI_MONTHLY_BUDGET_USD` no `.env`. Antes de cada chamada, a aplicação reserva uma estimativa baseada em duas vezes o tamanho em caracteres da entrada serializada e no máximo de tokens de saída permitido; após uma resposta concluída, troca a reserva pelo valor calculado dos tokens reportados. Se houver falha sem informação de uso, a reserva permanece contabilizada até o mês UTC seguinte, para não liberar espaço como se a cobrança fosse zero. Esse controle é uma proteção estimada: uma chamada pode ultrapassar a reserva e falhas podem ter uso não reportado. Configure também um limite de gastos no provedor para uma proteção independente.

`usage.outputTokens` já inclui os tokens de raciocínio reportados. `reasoningTokens` é um subconjunto informativo e não deve ser somado novamente. Falhas, timeouts e respostas incompletas podem não informar tokens faturados; nesses casos, a métrica mantém o custo como desconhecido e conserva a reserva usada para o limite local.

## Endpoint local

`POST /api/assistant/messages`

```json
{
  "requestId": "e7422939-241b-453c-a190-4247c58c523e",
  "text": "negocios"
}
```

`requestId` deve ser gerado pelo chamador e mantido nos reenvios. `text` é obrigatório e limitado a 8 mil caracteres. A resposta informa provedor, modelo, status, texto, resultados estruturados das ferramentas, tokens conhecidos, custo estimado em USD e duração total em milissegundos.

O endpoint `GET /api/assistant/usage` informa o uso do mês UTC, teto configurado, gasto estimado, reservas e chamadas recentes. O acesso ainda é apenas local, como o restante da API.

A resposta tambem informa `conversationId`. Na primeira mensagem, omita esse campo; a aplicacao cria uma conversa com ID igual ao primeiro `requestId`. Nas seguintes, envie o `conversationId` retornado e um `requestId` novo. Clientes antigos que nao enviam `conversationId` continuam funcionando, mas iniciam uma conversa independente a cada pedido novo.

Um `conversationId` inexistente retorna 404. Um pedido nao pode ser movido para outra conversa por reenvio: isso retorna 409. So uma mensagem pode ser processada por vez em cada conversa; outra mensagem simultanea recebe 409 sem chamar a IA. Conversas distintas podem ser processadas separadamente.

- `COMPLETED`: processamento encerrado. Verifique `toolResults[].success`; encerramento não implica sucesso de todas as ferramentas.
- `LIMITED`: limite atingido. Alguma operação anterior pode ter sido salva; consulte `toolResults`.
- `FAILED`: falha de processamento, com HTTP 502. Resultados anteriores também podem ter sido salvos.
- HTTP 409: ID reutilizado com outra mensagem, pedido ainda em processamento ou conflito concorrente.

O resultado final é persistido por pedido. Reenviar o mesmo ID e texto devolve o resultado salvo, inclusive de falha, sem nova chamada à IA. Se o processo cair antes de finalizar, o pedido permanece `RUNNING` e requer conferência manual; retomada automática será feita com a fila da S3. Não gere outro ID para contornar isso sem conferir as operações já realizadas.

Uma interrupcao antes da finalizacao tambem deixa a conversa ocupada para impedir sobreposicao de operacoes. A liberacao automatica segura depende da S3; nao ha expiracao que possa liberar uma gravacao ainda em andamento.

## Continuar uma conversa

Exemplo com OpenAI ativada, no PowerShell:

```powershell
$baseUrl = 'http://127.0.0.1:8080'
$firstBody = @{
    requestId = [guid]::NewGuid().ToString()
    text = 'Crie uma tarefa para conferir os recibos.'
} | ConvertTo-Json
$first = Invoke-RestMethod "$baseUrl/api/assistant/messages" -Method Post `
    -ContentType 'application/json; charset=utf-8' `
    -Body ([System.Text.Encoding]::UTF8.GetBytes($firstBody)) -TimeoutSec 520
$first.text

# Se o assistente perguntar a prioridade, responda na mesma conversa:
$secondBody = @{
    requestId = [guid]::NewGuid().ToString()
    conversationId = $first.conversationId
    text = 'Alta'
} | ConvertTo-Json
$second = Invoke-RestMethod "$baseUrl/api/assistant/messages" -Method Post `
    -ContentType 'application/json; charset=utf-8' `
    -Body ([System.Text.Encoding]::UTF8.GetBytes($secondBody)) -TimeoutSec 520
$second | ConvertTo-Json -Depth 10
```

A LLM recebe a pergunta anterior e a resposta, podendo combinar os dados e executar a ferramenta. Campos obrigatorios continuam sendo validados no backend. Para um novo assunto sem esse historico, omita `conversationId`. Isso nao apaga a conversa anterior.

## Persistencia e janela de contexto

`conversations` controla ordem e pedido ativo. `conversation_messages` guarda as mensagens de usuario, respostas efetivamente apresentadas e uma representacao limitada dos resultados das ferramentas. O pedido e seu resultado completo continuam em `assistant_requests`.

A janela usa os ultimos turnos completos que caibam em ambos os limites de quantidade e caracteres. Nao corta uma mensagem, um par usuario/resposta ou um JSON no meio, e nao inclui mensagens de outra conversa. A mensagem atual e adicionada separadamente. Quando ha omissao, a instrucao enviada ao modelo informa que parte do historico ficou de fora e orienta a pedir os dados novamente.

Resultados extensos das ferramentas podem ser omitidos do contexto, com indicacao explicita; IDs de registros salvos sao preservados quando couberem. Valores e consultas antigos nao substituem a fonte atual. Raciocinio bruto ou criptografado do provedor nao e persistido no historico; dentro de uma unica mensagem, o loop de ferramentas continua preservando os itens necessarios.

Os limites reduzem o que e enviado a IA, nao apagam o que esta no banco. Retencao e exclusao de dados continuam pendentes de politica. Reiniciar a aplicacao nao apaga as mensagens. Pedidos anteriores a esta migracao preservam seus resultados em conversas individuais, sem inventar o texto de usuario que nao havia sido armazenado.

Separacao por UUID e uma regra de contexto, nao autorizacao de acesso. A API permanece local; autenticacao e vinculacao ao usuario Telegram serao implementadas antes de exposicao publica.

## Teste no modo simulado

Com o PostgreSQL e o backend em execução, use os exemplos em `API.md` para criar um negócio fictício. Depois envie:

```powershell
$baseUrl = 'http://127.0.0.1:8080'
$body = @{
    requestId = [guid]::NewGuid().ToString()
    text = 'negocios'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/assistant/messages" -Method Post -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes($body))

$body = @{
    requestId = [guid]::NewGuid().ToString()
    text = 'tarefa {"businessId":null,"description":"Conferir comprovante","priority":"HIGH","dueDate":null,"notes":null}'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/assistant/messages" -Method Post -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes($body))
```

Comandos disponíveis:

- `negocios`: lista até 50 negócios.
- `resolver REFERENCIA`: resolve nome, apelido cadastrado ou UUID, sem presumir contexto financeiro.
- `tarefas`: lista até 50 tarefas pendentes.
- `despesas UUID`: lista até 50 despesas de um negócio.
- `tarefa {JSON}`: exige `businessId`, `description`, `priority`, `dueDate` e `notes`; negócio, data e notas podem ser `null`. O prazo no Google Tasks é só uma data, sem horário.
- `despesa {JSON}`: exige `businessId`, `amount`, `currency`, `occurredOn`, `category`, `description` e `payer`.
- `complemento {JSON}`: na mesma conversa, mescla os campos com o ultimo pedido estruturado ainda nao salvo. Exemplo: primeiro `tarefa {"businessId":null,"description":"Conferir recibos","priority":"HIGH","dueDate":null,"notes":null}`. O simulador nao interpreta a palavra `Alta` em linguagem natural.

Exemplo de texto para despesa (substitua o UUID pelo negócio cadastrado):

```text
despesa {"businessId":"00000000-0000-0000-0000-000000000001","amount":850.00,"currency":"BRL","occurredOn":"2026-10-23","category":"Material","description":"Cimento","payer":"Titular"}
```

O simulador não adivinha dados a partir de linguagem natural. A criação/listagem de tarefas pelo assistente exige `GOOGLE_TASKS_ENABLED=true`, API habilitada e consentimento OAuth para Google Tasks. Com essa integração desligada, as ferramentas não são publicadas. O prazo externo é somente data; lembrete para horário exato ainda é um recurso separado.

## Erro 400 com acentos no Windows PowerShell

O Windows PowerShell pode enviar uma string em outra codificacao quando o charset nao e especificado. JSON deve ser enviado em UTF-8. Use `-ContentType 'application/json; charset=utf-8'` e converta o corpo com `[System.Text.Encoding]::UTF8.GetBytes($body)`, como nos exemplos acima. Um teste local com pedido sem `requestId` confirmou que bytes Latin1 falham na leitura do JSON; UTF-8 passa pela leitura e chega a validacao dos campos, sem executar IA.

## Erro 502 causado por saldo de API

O endpoint retorna 502 quando o provedor falha. Em 23/10/2026, uma consulta real retornou HTTP 429 com `credit_balance_exhausted`: a conta nao tinha creditos de API. Adicione creditos no painel de faturamento antes de repetir. Um 429 por `rate_limit_exceeded` e diferente: representa limite temporario de requisicoes ou tokens.

Use um novo `requestId` depois de resolver a causa, pois pedidos finalizados com falha tambem sao armazenados e retornam o resultado anterior. Nao reutilize IDs diferentes indiscriminadamente quando uma falha tiver operacoes salvas; confira `toolResults` antes. Nesta falha de saldo, nenhuma ferramenta foi executada.

## Ferramentas e controles

Instruções e schemas versionados ficam em `src/main/resources/ai/`. O catálogo completo de ferramentas está em `tools-v1.json`. A publicação depende das flags, do usuário autorizado e do tipo da ação. Inclui tarefas, lembretes, agenda, Gmail, financeiro e `rememberIntent`.

`resolveBusiness` recebe `reference` e `financialContext` (nulo se nao informado). O banco devolve correspondencia exata normalizada por nome, apelido ou UUID, com estado `RESOLVED`, `AMBIGUOUS` ou `NOT_FOUND`. Os apelidos precisam ser cadastrados explicitamente pela API local, conforme `API.md`; nao sao inventados pelo modelo.

Uma resolucao falha ou ambigua impede a associação ao negócio não resolvido durante o restante daquela mensagem, mesmo se o modelo fizer outra consulta unica ou tentar escolher um candidato. O usuario deve responder em uma nova mensagem da mesma conversa. Se o provedor retornar um lote misto de ferramentas, as resolucoes sao executadas antes das escritas para aplicar esse bloqueio. Essa regra complementa as validacoes do dominio e as instrucoes para nao adivinhar referencias.

O backend mantém a lista permitida, rejeita campos extras ou ausentes, aplica Bean Validation e atribui IDs de gravação estáveis. `action-policies-v1.json` declara autonomia no backend e não é enviado ao provedor. As ferramentas publicadas são verificadas contra o catálogo no startup; somente consultas (`READ_ONLY`) e operações locais previamente autorizadas (`AUTOMATIC`) podem ser expostas para execução direta. Há até oito ações diferentes por mensagem, com deduplicação por ferramenta e argumentos canônicos. Tentativas idênticas reaproveitam o resultado; ações diferentes recebem IDs diferentes. A confirmação textual de gravações e falhas vem do resultado do backend, não da redação gerada pelo modelo. Os serviços de domínio continuam responsáveis pelas gravações.

Conclusões de tarefas, criações de eventos na Agenda e exportações financeiras exigem aprovação e só são executadas pelo callback autenticado do Telegram. O backend persiste propostas com usuário, pedido de origem, ação, parâmetros JSON canônicos, hash SHA-256 e validade configurável (15 minutos por padrão). Repetições com o mesmo ID e conteúdo são idempotentes; trocar dados ou usuário no mesmo ID é rejeitado. Exclusões, alterações de tarefas, cancelamentos de lembretes, envios a terceiros e protocolos jurídicos não têm ferramenta publicada. Não basta o modelo solicitar uma operação para torná-la autorizada.

O adaptador envia `store=false`, schemas estritos e `parallel_tool_calls=false`. O loop preserva itens de saída e raciocínio opaco entre chamadas; não guarda nem exibe raciocínio bruto. Não faz retries automáticos e não retorna corpos de erro do provedor ou credenciais ao cliente. `store=false` não é garantia de ausência de retenção operacional pelo provedor; a política aplicável deve ser avaliada antes de dados reais.

## Limites desta entrega

- Ha memoria persistente com janela limitada; informacoes antigas podem sair do contexto. Nao ha memoria semantica ilimitada, resumo automatico do historico ou perfil permanente de preferencias nesta etapa.
- Ha resolucao por nomes e apelidos cadastrados, mas nao correspondencia aproximada nem cadastro autonomo de aliases por IA. Nao ha persistencia de preferencias de escolha entre negocios ambiguos.
- Respostas com status incompleto não executam ferramentas; ainda podem gerar cobrança no provedor.
- Consultas retornam no máximo 50 registros; não devem ser interpretadas como totais financeiros completos.
- HTTP ainda é local, sem autenticação, e não deve ser exposto antes de S4.7.
- O contrato foi testado com servidor HTTP local e chamadas reais OpenAI/Luna foram concluídas com dados fictícios em banco isolado. Isso não substitui avaliação de todos os fluxos nem garante acesso futuro a outros modelos.

## Corpus de avaliação

O corpus inicial de mensagens fictícias está em `src/test/resources/evaluation/assistant-text-cases.json`. Ele abrange pedidos completos, consultas, ambiguidades, dados faltantes, falhas, reenvios, ações não autorizadas e instruções maliciosas em dados. A estrutura é verificada sem chamadas pagas; a rodada opcional com modelo real é protegida por H2 e documentada em [`EVALUATION.md`](EVALUATION.md). Os testes determinísticos de backend não medem a capacidade semântica da LLM.

## Referências oficiais

- [Function calling](https://developers.openai.com/api/docs/guides/function-calling)
- [Modelos de raciocínio](https://developers.openai.com/api/docs/guides/reasoning)
- [Responses API](https://developers.openai.com/api/reference/responses/overview)

## Continuidade e pedidos naturais — 26/10/2026

O modelo continua Sol 6.1 com esforço low. O backend informa a lista efetiva de ferramentas em cada chamada. Pedidos coloquiais podem autorizar ações; detalhes secundários usam padrões definidos (prioridade MEDIUM e duração de evento de 30 minutos). Valores financeiros, destinatários e referências ambíguas continuam exigindo esclarecimento. Um lembrete não exige duração nem evento no Google Agenda.

`rememberIntent` guarda objetivo, fatos operacionais, campos pendentes e estado WAITING/DONE/CANCELLED por conversa, por até 24 horas. A limpeza ocorre a cada hora. Não guarda raciocínio, transcrições ou conteúdo bruto de anexos/e-mails. Ao recuperar o estado, o backend acrescenta os estados reais das aprovações originadas naquele pedido; estados concluídos não autorizam repetição. Essa memória complementa a janela de oito trocas/24 mil caracteres, sem prometer memória ilimitada.

Pedidos compostos permitem até oito ações diferentes e dez chamadas à LLM, dentro do teto total de tokens. As operações possuem identidade canônica por pedido/ferramenta/argumentos. O resultado agrega gravações, falhas e propostas pendentes. Cada aprovação gera um cartão próprio; operações independentes podem prosseguir após uma falha. Reenvios idênticos do mesmo pedido não repetem gravações. Dois pedidos diferentes do usuário continuam sendo solicitações diferentes.

`createCalendarEvent.reminderMinutesBefore` aceita 0–10080 minutos para eventos com horário. A preferência só é persistida após aprovação e o poller consulta o horário atual no Calendar para calcular o aviso. Sem preferência, continua usando 30 minutos. `createReminder` agenda um aviso avulso diretamente, incluindo “daqui a um minuto”. Sua ferramenta só é publicada quando criação e entrega estão habilitadas conjuntamente.

## Agenda unificada e escolha sem aviso

Com `CALENDAR_ACTIVITIES_ENABLED=true`, o assistente recebe `instructions-calendar-activities-v1.txt` e as ferramentas `scheduleActivity`/`listActivities`. As ferramentas antigas de Tasks, lembrete local e criação de evento com aprovação são retiradas da lista. Criação pessoal no Calendar agora é automática por autorização do usuário; aprovações de planilhas e operações destrutivas mantêm suas regras. Detalhes em `UNIFIED_CALENDAR_ACTIVITIES.md`. Pedidos de só registrar usam `notifyEnabled=false`, não um horário fictício.
