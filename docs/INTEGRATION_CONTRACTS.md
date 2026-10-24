# Contratos das integrações

Esta etapa define as portas Java para Google Agenda, Gmail e planilhas. As implementações reais e a autorização Google ficam para etapas posteriores, quando a conta do cliente e os recursos escolhidos forem autorizados. Nenhum acesso externo é iniciado por estes contratos.

## Resultado comum

`IntegrationResult<T>` distingue:

- `AVAILABLE` com dados ou lista vazia: consulta concluída, inclusive quando não há itens.
- `DISCONNECTED`: falta autorização ou a fonte ainda não está configurada.
- `ERROR`: a fonte estava configurada, mas a consulta falhou.

Resultados não disponíveis não podem conter dados. O campo `simulated` identifica explicitamente dados fictícios. Os gateways simulados são classes comuns, não beans Spring: não substituem uma implementação real nem entram por acidente no resumo de produção.

## Agenda

`CalendarGateway.listEvents(CalendarQuery)` recebe uma janela semiaberta de instantes, o fuso usado para interpretar eventos de dia inteiro e, opcionalmente, IDs dos calendários autorizados. Sem IDs explícitos, a implementação consulta o calendário padrão autorizado. `CalendarEvent` mantém horário como instantes e evento de dia inteiro como datas locais; o formato evita deslocar eventos ao cruzar fusos. O contrato é somente leitura.

## Gmail

`GmailGateway.listRecentMessages(GmailQuery)` limita a consulta a uma janela e a no máximo 100 mensagens. O resultado contém ID da mensagem e conversa, remetente, assunto, data de recebimento e trecho limitado a 1.000 caracteres. Não inclui corpo completo, anexos nem operações de envio/alteração. Os critérios para identificar e-mails relevantes ainda serão ajustados com exemplos do cliente; o contrato não presume que toda mensagem recebida seja relevante.

## Escopo financeiro corrigido pelo cliente

- **Despesas dos negócios:** o briefing descreveu um fluxo Telegram → Google Apps Script → `Controle_Financeiro.xlsx`, mas o cliente esclareceu em 24/10/2026 que o bot e a planilha ainda não existem; ele espera que sejam construídos neste projeto.
- **Finanças pessoais:** `Controle_Financeiro_LG.xlsx`, com abas de transações, resumo mensal, honorários por caso, recebíveis de imóveis, patrimônio líquido e dívidas.
- **Contas citadas:** XP, Mercado Pago e Santander.
- **Separação necessária:** pessoa física, escritório e cada negócio. Honorários, recebíveis de imóveis, rateios com sócia e despesas pessoais podem se misturar.

`SpreadsheetGateway.readRange(SpreadsheetRangeQuery)` lê um intervalo A1 por ID de planilha e retorna valores de célula tipados. Acesso por ID permite distinguir arquivos de mesmo nome. Os nomes das abas e colunas, fórmulas, IDs, categorias, IDs de negócio e regras de rateio ainda precisam ser definidos. O bot financeiro de negócios e sua planilha serão uma nova implementação; não há fluxo atual de Apps Script a preservar nem consultar. Esta interface permanece somente de leitura até aprovação explícita das regras de escrita.

Os simuladores de cada gateway aceitam fixtures fornecidas pelo código de desenvolvimento e devolvem `simulated=true`. Nunca use dados reais do cliente como fixture versionada.

## Próximos passos

1. Definir e construir o fluxo financeiro de negócios; solicitar a planilha pessoal existente e acesso autorizado apenas se ela for integrar a primeira entrega.
2. Definir em S6.3 a fonte responsável por cada conjunto financeiro, reconciliação e prevenção de duplicidade antes de habilitar escrita.
3. Configurar OAuth Google em S6.4 com escopos mínimos de leitura para Agenda/Gmail/Sheets.
4. Implementar os adaptadores reais, conectá-los ao `summary` e refinar a seleção de e-mails com o cliente.

## Limites desta entrega

As implementações reais não estão presentes nesta tarefa. Agenda, Gmail e planilhas continuam `DISCONNECTED` no resumo; não há OAuth, acesso a dados do cliente, escrita financeira, envio de e-mail ou sincronização.
