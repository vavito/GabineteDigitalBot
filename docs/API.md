# API local de desenvolvimento

Base: `http://127.0.0.1:8080`. Sem autenticação nesta etapa, restrita ao loopback. Não publicar os endpoints antes de implementar proteção de acesso.

## Endpoints

| Método | Caminho | Função |
| --- | --- | --- |
| POST | `/api/businesses` | Cadastrar negócio ou contexto financeiro |
| GET | `/api/businesses?page=0` | Listar até 50 registros por página |
| POST | `/api/businesses/{id}/aliases` | Adicionar apelido ao negocio, sem duplicar equivalentes |
| GET | `/api/businesses/resolve?reference=Angelina` | Resolver nome, apelido ou UUID; contexto financeiro opcional |
| POST | `/api/expenses` | Registrar despesa em BRL |
| GET | `/api/expenses?businessId=UUID&page=0` | Consultar despesas de um negócio |
| POST | `/api/tasks` | Criar tarefa |
| GET | `/api/tasks?status=PENDING&page=0` | Consultar tarefas por status |
| PATCH | `/api/tasks/{id}/complete` | Concluir tarefa |
| POST | `/api/reminders` | Criar lembrete persistente, com fuso padrão `America/Sao_Paulo` |
| GET | `/api/reminders?status=SCHEDULED&page=0` | Consultar lembretes por estado, em páginas de até 50 |
| GET | `/api/reminders/{id}` | Consultar um lembrete |
| PATCH | `/api/reminders/{id}/cancel` | Cancelar um lembrete agendado |
| GET | `/actuator/health` | Saúde da aplicação |
| POST | `/api/assistant/messages` | Processar texto com o adaptador de IA configurado |
| GET | `/api/assistant/usage` | Consultar tokens, custos estimados e chamadas do mês UTC |
| POST | `/api/telegram/webhook` | Receber atualização Telegram; requer ativação e segredo configurados |

O endpoint do assistente tem contrato e tratamento de resultados próprios, descritos em [AI.md](AI.md). O modo padrão é simulado e não interpreta linguagem natural.

O webhook valida `X-Telegram-Bot-Api-Secret-Token`, aceita texto privado e botões de aprovação somente do `TELEGRAM_ALLOWED_USER_ID` e persiste a atualização antes de confirmar recebimento. Ele continua desabilitado por padrão. O processamento assíncrono e as respostas reais usam, respectivamente, `TELEGRAM_WORKER_ENABLED` e `TELEGRAM_SEND_ENABLED`; todas as três flags (`TELEGRAM_ENABLED`, worker e send) precisam ser ativadas para o ciclo real. Com `PUBLIC_WEBHOOK_ONLY=true`, somente `POST /api/telegram/webhook` e `GET /actuator/health` ficam acessíveis; a rota de saúde retorna apenas o status e serve para o health check do Render. O webhook também exige o segredo configurado. Use HTTPS público; não exponha a API normal sem autenticação.

O corpo aceita `requestId`, `text` e `conversationId` opcional. Omitir `conversationId` inicia uma conversa; reutilizar o ID retornado continua aquela conversa. Cada nova mensagem tem um novo `requestId`; um reenvio da mesma mensagem preserva os dois IDs. Uma conversa com pedido ativo rejeita outro pedido com HTTP 409, antes de chamar a IA.

POSTs retornam 200 tanto na criação quanto na repetição válida. `requestId` é um UUID gerado pelo chamador e torna-se o ID do recurso. Reenvie o mesmo identificador e os mesmos dados ao repetir um pedido. Reutilizá-lo com dados diferentes retorna 409. Conflitos concorrentes podem retornar 409; após isso, uma repetição com os mesmos dados recupera o registro. Concluir tarefa novamente mantém seu estado concluído.

Erros usam Problem Details: 400 para entradas inválidas, 404 para referências inexistentes e 409 para conflitos. Datas financeiras usam `YYYY-MM-DD`; vencimentos usam instantes ISO 8601 com offset, por exemplo `2026-10-24T07:00:00-03:00`.

## Exemplos no PowerShell

```powershell
$baseUrl = 'http://127.0.0.1:8080'
$businessId = [guid]::NewGuid().ToString()
$businessBody = @{
    requestId = $businessId
    name = 'Obra demonstracao'
    financialContext = 'BUSINESS'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/businesses" -Method Post -ContentType 'application/json' -Body $businessBody

$expenseBody = @{
    requestId = [guid]::NewGuid().ToString()
    businessId = $businessId
    amount = 850.00
    currency = 'BRL'
    occurredOn = '2026-10-23'
    category = 'Material'
    description = 'Compra de cimento ficticia'
    payer = 'Titular'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/expenses" -Method Post -ContentType 'application/json' -Body $expenseBody
Invoke-RestMethod "$baseUrl/api/expenses?businessId=$businessId"

$taskId = [guid]::NewGuid().ToString()
$taskBody = @{
    requestId = $taskId
    businessId = $businessId
    description = 'Conferir comprovante'
    priority = 'HIGH'
    dueAt = '2026-10-24T07:00:00-03:00'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/tasks" -Method Post -ContentType 'application/json' -Body $taskBody
Invoke-RestMethod "$baseUrl/api/tasks/$taskId/complete" -Method Patch

$reminderId = [guid]::NewGuid().ToString()
$reminderBody = @{
    requestId = $reminderId
    description = 'Conferir agenda'
    dueAt = '2026-10-25T07:30:00'
    timeZone = 'America/Sao_Paulo'
} | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/reminders" -Method Post -ContentType 'application/json' -Body $reminderBody
Invoke-RestMethod "$baseUrl/api/reminders?status=SCHEDULED"
```

Contextos: `PERSONAL`, `OFFICE`, `BUSINESS`. Prioridades: `LOW`, `MEDIUM`, `HIGH`. Status: `PENDING`, `COMPLETED`. `businessId` e `dueAt` são opcionais nas tarefas. Ainda não há correção de despesas, exclusão ou rateios automáticos.

Lembretes são únicos e recebem `requestId`, `description`, `dueAt` como horário local ISO (`YYYY-MM-DDTHH:mm:ss`) e `timeZone` opcional, que usa `REMINDER_TIME_ZONE` quando omitido. O fuso padrão é `America/Sao_Paulo`. Horários locais inexistentes durante a mudança de horário de verão são recusados; em uma hora ambígua, usa-se a primeira ocorrência. Reenviar o mesmo `requestId` e os mesmos dados devolve o lembrete existente. `GET` lista somente `SCHEDULED` por padrão; pode-se selecionar `CANCELLED`. A entrega automática no Telegram foi implementada com ativação separada por `TELEGRAM_NOTIFICATIONS_ENABLED`, desligada por padrão. O cancelamento encerra a entrega ainda pendente; se o envio já iniciou, foi confirmado ou ficou incerto, retorna 409. O estado de envio é consultado nas tabelas de notificações/entregas; `SCHEDULED` indica que o lembrete não foi cancelado. Detalhes em [TELEGRAM_NOTIFICATIONS.md](TELEGRAM_NOTIFICATIONS.md). Lembretes recorrentes e criação por ferramenta da LLM continuam pendentes.

## Nomes alternativos de negocios

Depois de cadastrar o negocio, adicione um apelido explicitamente. Nomes e apelidos sao resolvidos ignorando acentos, caixa, pontuacao e espacos repetidos, preservando a grafia original para exibicao. Nao existe busca aproximada ou por substring.

```powershell
$aliasBody = @{ alias = 'Angelina' } | ConvertTo-Json
Invoke-RestMethod "$baseUrl/api/businesses/$businessId/aliases" -Method Post `
    -ContentType 'application/json; charset=utf-8' `
    -Body ([System.Text.Encoding]::UTF8.GetBytes($aliasBody))

$reference = [uri]::EscapeDataString('angelina')
Invoke-RestMethod "$baseUrl/api/businesses/resolve?reference=$reference" |
    ConvertTo-Json -Depth 8
```

A resposta tem `status`, `candidates` e `truncated`:

- `RESOLVED`: exatamente um negocio corresponde a referencia e ao contexto informado.
- `AMBIGUOUS`: mais de um negocio corresponde. O assistente precisa perguntar qual; nao pode escolher o primeiro.
- `NOT_FOUND`: nenhuma correspondencia exata cadastrada. Peça outro nome ou cadastre o apelido pela API local.

Para filtrar apenas quando o contexto for conhecido, acrescente `&financialContext=OFFICE`, `PERSONAL` ou `BUSINESS`. Um UUID explicito tambem pode ser usado como referencia. O contexto nao deve ser presumido da palavra generica negocio.

O mesmo apelido pode pertencer a negocios diferentes, inclusive no mesmo contexto financeiro. Um nome completo igual ao apelido de outro negocio tambem e ambiguo. Se contexto e nome nao distinguirem os candidatos, use o identificador explicito. Nomes e apelidos do mesmo negocio nao geram candidatos duplicados.

As respostas de negocios usam DTOs com `id`, `name`, `financialContext` e `aliases`; nao expoem versao JPA ou nome normalizado. Cada negocio permite ate 20 apelidos de ate 120 caracteres. Repetir um apelido equivalente devolve o estado atual, mesmo no limite, sem duplicar. Ainda nao ha exclusao ou renomeacao de apelidos nem ferramenta LLM para cadastra-los autonomamente.

A resolucao pesquisa no banco, sem depender dos primeiros 50 negocios de uma listagem. Exibe no maximo 50 candidatos e sinaliza `truncated=true` quando ha mais; isso nunca transforma uma busca ambigua em resolvida.
