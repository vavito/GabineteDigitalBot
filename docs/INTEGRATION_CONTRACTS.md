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

## Planilhas financeiras conhecidas pelo briefing

- **Despesas dos negócios:** bot Telegram existente → Google Apps Script → planilha `Controle_Financeiro.xlsx`.
- **Finanças pessoais:** `Controle_Financeiro_LG.xlsx`, com abas de transações, resumo mensal, honorários por caso, recebíveis de imóveis, patrimônio líquido e dívidas.
- **Contas citadas:** XP, Mercado Pago e Santander.
- **Separação necessária:** pessoa física, escritório e cada negócio. Honorários, recebíveis de imóveis, rateios com sócia e despesas pessoais podem se misturar.

`SpreadsheetGateway.readRange(SpreadsheetRangeQuery)` lê um intervalo A1 por ID de planilha e retorna valores de célula tipados. Acesso por ID permite distinguir arquivos de mesmo nome. Os nomes das abas e colunas, fórmulas, IDs, categorias, IDs de negócio e regras de rateio ainda precisam ser inspecionados. Portanto, esta interface é somente de leitura: não altera o fluxo atual do bot/Apps Script e não faz gravações duplicadas.

Os simuladores de cada gateway aceitam fixtures fornecidas pelo código de desenvolvimento e devolvem `simulated=true`. Nunca use dados reais do cliente como fixture versionada.

## Próximos passos

1. Com acesso autorizado, inspecionar as duas planilhas e o fluxo atual do Apps Script; registrar IDs e mapeamentos sem copiar credenciais para o repositório.
2. Definir em S6.3 a fonte responsável por cada conjunto financeiro, reconciliação e prevenção de duplicidade antes de habilitar escrita.
3. Configurar OAuth Google em S6.4 com escopos mínimos de leitura para Agenda/Gmail/Sheets.
4. Implementar os adaptadores reais, conectá-los ao `summary` e refinar a seleção de e-mails com o cliente.

## Limites desta entrega

As implementações reais não estão presentes nesta tarefa. Agenda, Gmail e planilhas continuam `DISCONNECTED` no resumo; não há OAuth, acesso a dados do cliente, escrita financeira, envio de e-mail ou sincronização.
