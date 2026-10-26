> Fluxo atual: tarefas, compromissos e lembretes são atividades do Google Agenda e do banco. `CALENDAR_ACTIVITIES_ENABLED=true` habilita esse fluxo. Escolher só registrar desliga os alertas Google/Telegram; as ferramentas locais antigas e Google Tasks ficam desligados. Ver [Agenda unificada](UNIFIED_CALENDAR_ACTIVITIES.md). As seções sobre lembretes locais abaixo documentam a compatibilidade e migração.

# Lembretes e resumo no Telegram — S4.6

O produtor de notificações consulta lembretes vencidos e resumos já compostos, em lotes de até 20 de cada tipo. Um segundo agendador consulta o Google Calendar a cada minuto perto do marco de 30 minutos antes de eventos com horário. Para cada origem, grava uma única linha em `telegram_scheduled_notifications` e, se ainda estiver na janela permitida, uma entrega em `deliveries`. As duas gravações participam da mesma transação. O sender Telegram existente envia a mensagem e registra o recibo do provedor.

O texto é formatado pelo backend, sem uma nova chamada à LLM. O resumo usa o snapshot persistido: tarefas do Google Tasks, eventos da Agenda, despesas e lembretes aparecem conforme as fontes conectadas. Os eventos do Calendar são lidos direto do Google; o banco guarda apenas o recibo do aviso para evitar duplicação. Eventos de dia inteiro não recebem alerta de 30 minutos. Se o serviço ficar indisponível além da janela de atraso, o alerta pode ser perdido.

## Ativação

As notificações ficam desligadas por padrão. O produtor automático exige todas estas opções:

```properties
TELEGRAM_ENABLED=true
TELEGRAM_SEND_ENABLED=true
TELEGRAM_NOTIFICATIONS_ENABLED=true
REMINDER_TOOLS_ENABLED=true
```

Também exige token, segredo e usuário autorizado válidos. `REMINDER_TOOLS_ENABLED` publica a ferramenta de linguagem natural; RLS já está ativo no Supabase. Mantenha a flag desligada até a validação operacional das janelas aprovadas e das decisões restantes de D7. O destinatário vem exclusivamente de `TELEGRAM_ALLOWED_USER_ID`. O gateway recusa entregas destinadas a outro usuário, inclusive entregas antigas depois de uma mudança de configuração.

`SUMMARY_ENABLED=true` mantém a composição de novos snapshots às 07h de São Paulo. `TELEGRAM_WORKER_ENABLED` controla o processamento de mensagens recebidas; não é necessário para consultar agendamentos já existentes. O webhook HTTPS é necessário para receber mensagens e callbacks, enquanto o envio proativo usa o Bot API.

Ao registrar ou atualizar o webhook, inclua `allowed_updates: ["message", "callback_query"]`, preserve o segredo configurado e use `drop_pending_updates=false`. Receber apenas `message` faz o bot responder às mensagens, mas impede o processamento dos botões Aprovar/Cancelar. Confira o valor efetivo com `getWebhookInfo`.

Desligar `TELEGRAM_NOTIFICATIONS_ENABLED` interrompe a criação de novas entregas agendadas. Entregas que já estão na fila podem continuar sendo enviadas se o sender estiver ligado; para pausar todos os envios Telegram, desligue `TELEGRAM_SEND_ENABLED`.

## Atrasos — política aprovada em 24/10/2026

O cliente aprovou as janelas abaixo (D7). As flags de envio continuam desligadas até a validação operacional e as decisões pendentes de D7/D8:

| Variável | Valor inicial | Regra |
| --- | --- | --- |
| `TELEGRAM_REMINDER_MAX_LATENESS` | `PT1H` | Recuperar o lembrete até uma hora após o horário agendado |
| `TELEGRAM_SUMMARY_MAX_LATENESS` | `PT6H` | Recuperar o resumo entre 07h e antes de 13h da respectiva data local |
| `TELEGRAM_CALENDAR_REMINDER_MAX_LATENESS` | `PT3M` | Enviar o aviso de 30 minutos até três minutos após o marco, ou seja, no máximo 27 minutos antes do evento |
| `TELEGRAM_CALENDAR_REMINDER_POLL_DELAY_MS` | `60000` | Intervalo de consulta da Agenda para eventos próximos do marco de 30 minutos |

As janelas aceitam duração ISO 8601 positiva de até sete dias. O instante exato do vencimento já é considerado expirado. A validade é baseada no horário original, inclusive em uma tentativa posterior, e não se renova após reinício. Fora da janela, o aviso é descartado; o resumo não é transferido para o dia seguinte.

Se o backend voltar fora da janela, registra `SKIPPED`, sem criar entrega. Se uma entrega vencer enquanto aguarda na fila, o dispatcher a encerra como `FAILED` antes de reservar o envio. Um envio já iniciado pode ter chegado ao provedor e não pode ser recolhido.

Falhas seguras antes do envio usam a política existente de até três tentativas, com reagendamento pelo sender. Falha incerta ou reserva expirada durante envio entra em `UNKNOWN` e exige reconciliação; não há reenvio automático. Um snapshot inválido gera um registro `FAILED` para investigação sem bloquear lembretes válidos do mesmo lote.

Não há repetição de alertas por falta de leitura, confirmação de ciência, escalonamento a terceiros ou lembretes recorrentes. `SENT` confirma o envio aceito pelo provedor, sem comprovar leitura. A política para esses comportamentos ainda precisa ser validada antes de ampliar os alertas (D7/S3.6).

## Cancelamento e estados

O endpoint local de cancelamento do lembrete também encerra sua entrega se ela ainda estiver `PENDING`. Quando o envio já iniciou, foi confirmado ou ficou incerto, o cancelamento retorna conflito e não afirma ter recolhido a mensagem.

O estado `SCHEDULED` de `reminders` continua significando que o lembrete não foi cancelado. Consulte a notificação e sua entrega para saber se foi enviado. No registro da notificação:

- `QUEUED`: existe uma entrega vinculada; acompanhar o status em `deliveries`.
- `SKIPPED`: a janela já havia vencido antes da criação da entrega.
- `FAILED`: o snapshot não pôde ser usado; investigar `skip_reason`.

O código da ferramenta `createReminder` aceita pedidos pontuais em linguagem natural, incluindo horários relativos como “daqui a 2 minutos”, e só é disponibilizado ao usuário Telegram autorizado. No Render ela permanece desligada até a proteção RLS do Supabase e a validação da política D7. Google Tasks continua sendo separado: seus prazos guardam somente a data.

## Acompanhamento pelo Beekeeper

```sql
SET TIME ZONE 'America/Sao_Paulo';

SELECT n.source_type, n.source_id, n.status AS notification_status,
       n.due_at, n.expires_at, n.skip_reason,
       d.status AS delivery_status, d.attempt_count,
       d.provider_message_id, d.last_error
FROM telegram_scheduled_notifications n
LEFT JOIN deliveries d ON d.id = n.delivery_id
ORDER BY n.created_at DESC
LIMIT 50;
```

## Verificação

A suíte padrão usa H2 e transporte simulado. Os testes desta funcionalidade também podem executar em um PostgreSQL **descartável**, definindo `NOTIFICATION_TEST_DB_URL`, `NOTIFICATION_TEST_DB_DRIVER=org.postgresql.Driver`, `NOTIFICATION_TEST_DB_USERNAME` e `NOTIFICATION_TEST_DB_PASSWORD`, e executando:

```powershell
.\mvnw.cmd -Dtest=TelegramScheduledNotificationTests test
```

Os testes apagam seus dados entre cenários; essas variáveis devem apontar exclusivamente para um banco descartável. A validação da S4.6 executou os oito cenários no PostgreSQL 17 isolado, incluindo 24 chamadas concorrentes. O container temporário foi removido. A V14 foi aplicada no banco local sem ligar o bot, o túnel, o envio ou a IA real. A validação no Telegram real continua pendente de ativação controlada e confirmação das regras com o cliente.
