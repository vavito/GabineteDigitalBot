# Agenda unificada e avisos opcionais

## Comportamento

Todas as novas tarefas, compromissos e lembretes pessoais passam por `scheduleActivity`, com destino no Google Agenda e espelho no banco (`scheduled_activities`). O usuário autorizou criação automática de itens pessoais claros; convidados, exclusões e alterações de outros eventos não foram liberados. Google Tasks e criação de lembretes locais separados ficam desabilitados. A categoria TASK/EVENT/REMINDER é interna.

- “Comprar tinta amanhã, não precisa me lembrar”: atividade de dia inteiro, sem aviso em ambos os canais.
- “Comprar tinta amanhã”: perguntar o horário do aviso oferecendo “só registrar, sem aviso”. A intenção fica guardada; uma resposta curta de recusa do aviso completa o registro anterior sem exigir horário.
- “Só registrar” sem nenhuma data conhecida: perguntar a data, sem criar item provisório.
- Atividade com horário e sem aviso: preservar o horário, sem herdar notificações padrão.
- Consulta amanhã 15h, aviso 30 minutos antes: evento às 15h, alertas Google e Telegram às 14h30.
- Beber água daqui a um minuto: um evento nesse horário, alerta nativo popup de 0 minutos e um único aviso Telegram.

Google: `reminders.useDefault=false` em todos os itens novos; `overrides=[]` se não há aviso, ou um popup com a antecedência escolhida. Itens são privados. Tarefas/lembretes usam duração padrão de 5 minutos e disponibilidade transparente; compromissos usam 30 minutos quando a duração não é informada. O cliente não precisa escolher os tipos internos nem abrir os aplicativos para receber notificações habilitadas no aparelho.

## Persistência e execução

V26 cria o registro unificado e acrescenta `notifications_enabled` às preferências de aviso. Identidade determinística por pedido e parâmetros normalizados impede duplicação em repetição do mesmo processamento. O espelho é gravado antes da chamada Google. O estado PENDING é verdadeiro até confirmação da criação e dos avisos pelo provedor; o worker repete a sincronização usando o mesmo ID após falha/incerteza. O bot não confirma sucesso antes de ACTIVE.

Consultas de sincronização rodam em lotes de até 20; itens com aviso são conferidos por minuto e itens sem aviso, a cada 15 minutos. Cancelamentos, horários e overrides explícitos consultados no Google atualizam o espelho e cancelam entregas ainda não iniciadas. Envios já iniciados/concluídos não podem ser retirados. O poller Telegram consulta janelas atuais do Calendar a cada 5 segundos, respeita `notifications_enabled=false` e mantém uma identidade própria de entrega por evento/horário/antecedência para os eventos geridos pelo app. A fila conserva recibos e impede reenvio da mesma ocorrência.

A antecedência pode ir até 7 dias. Configurações Google que voltam a usar defaults gerais não substituem automaticamente a escolha explícita guardada no app, pois os defaults podem variar por calendário. Instâncias de recorrências criadas/recriadas fora do bot podem precisar de novo pedido. Novas atividades com aviso precisam de horário; atividades de dia inteiro criadas pelo bot não têm alertas.

## Migração

Lembretes locais futuros com mais de um minuto de margem são migrados com identidade estável e o registro antigo é cancelado após confirmação no Calendar. Lembretes já em andamento continuam no caminho anterior até terminar. Tarefas antigas com data tornam-se atividades de dia inteiro sem inventar horário de aviso; sem data, ficam NEEDS_DATE no banco e podem ser encontradas por `listActivities` e completadas por `activityId`. Os registros originais do Google Tasks são preservados; a leitura antiga é usada somente para essa importação e não como fonte ativa do bot. Eventos futuros previamente criados pelo bot são adotados no mesmo ID Google quando seu aviso ainda está no futuro, recebendo o alerta nativo correspondente. Importações repetidas não criam cópias.

## Operação e testes

- `CALENDAR_ACTIVITIES_ENABLED=true`
- `GOOGLE_TASKS_ENABLED=false`
- `REMINDER_TOOLS_ENABLED=false` (fluxo local antigo)
- `TELEGRAM_NOTIFICATIONS_ENABLED=true`, `TELEGRAM_SEND_ENABLED=true`
- `TELEGRAM_CALENDAR_REMINDER_POLL_DELAY_MS=5000`
- Pool de agendamentos com quatro threads para que sincronização/migração não bloqueiem o processamento dos avisos.

A migração usa Flyway e RLS forçado com política para a role privada do backend. Credenciais Google existentes são reutilizadas; nenhum escopo novo é necessário.

`CalendarActivityFlowTests` valida gravação, opt-out, idempotência, respostas incertas, recusa de aviso sem horário, mudança/cancelamento, importações e desativação das ferramentas antigas. `CalendarNativeReminderGatewayTests` verifica o JSON real das requisições HTTP Google, inclusive overrides vazios. `UnifiedActivityLanguageTests` avalia sete conversas com Sol 6.1 low e dados isolados, sem escrever na conta do cliente ou enviar mensagens reais.

```powershell
.\mvnw.cmd '-Dtest=UnifiedActivityLanguageTests' '-Dcalendar.activity.live=true' test
```
