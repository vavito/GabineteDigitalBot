# Contratos das integrações

## Resultado comum

`IntegrationResult<T>` distingue:

- `AVAILABLE` com dados ou lista vazia: consulta concluída, inclusive quando não há itens.
- `DISCONNECTED`: falta autorização ou a fonte ainda não está configurada.
- `ERROR`: a fonte estava configurada, mas a consulta falhou.

Resultados não disponíveis não podem conter dados. O campo `simulated` identifica explicitamente dados fictícios. Os gateways simulados são classes comuns, não beans Spring: não substituem uma implementação real nem entram por acidente no resumo de produção.

## Google Agenda

`GoogleCalendarApiGateway` lê eventos do calendário padrão por uma janela semiaberta de instantes e converte eventos de dia inteiro preservando datas locais. A leitura percorre páginas, até 500 eventos por calendário. A ferramenta de IA permite consultas de até 31 dias.

Criação de eventos também está implementada. A IA cria uma proposta de ação; o evento só é inserido após o usuário autorizado aprovar no Telegram. O identificador remoto é determinístico para permitir uma repetição segura. Atualização e exclusão de eventos não estão habilitadas.

O OAuth usa `calendar.events.owned`, necessário para ler e criar eventos nos calendários que pertencem à conta. A permissão Google também permite alterar e excluir eventos, mas o backend não oferece essas operações. Não é solicitado acesso aos outros calendários compartilhados.

## Gmail

`GoogleGmailApiGateway` pesquisa mensagens da caixa de entrada por período, no máximo 25 por chamada. Retorna remetente, assunto, data e trecho curto; não expõe corpo completo, anexos, envio nem alteração de mensagens. A ferramenta de IA limita o intervalo a sete dias e 20 e-mails. O filtro inicial omite categorias Promoções, Social e Fóruns; a relevância será refinada com exemplos do cliente.

Para obter o trecho curto, a chamada `messages.get` pede somente `id`, `threadId`, `internalDate`, `snippet` e cabeçalhos selecionados por uma máscara de campos. Corpo, partes MIME e anexos não são baixados para o objeto usado pelo assistente.

O resumo diário consulta os eventos do dia e mensagens recebidas nas últimas 24 horas. Ele permanece desligado no Render até a política de retenção D8 e o uso de dados Google serem confirmados. O resumo atual não usa LLM, mas persiste um snapshot com trechos de e-mail e pode entregá-los pelo Telegram. Mensagens consultadas em conversa podem aparecer no histórico persistido e seus trechos podem ser enviados à OpenAI para responder ao pedido do cliente. Isso precisa estar explicado ao cliente e ele deve concordar antes de usar essas funções.

`gmail.readonly` é escopo restrito. O Google lista resumos de e-mail com IA como caso de uso de produtividade permitido. A documentação Google diz que apps que acessam dados restritos por servidor de terceiros precisam de avaliação anual de segurança; o Google também lista uso pessoal com poucos usuários como exceção de verificação, então a aplicabilidade exata ao piloto deste cliente precisa ser confirmada antes de uso contínuo. O modo Testing expira autorizações após sete dias para estes escopos. Confira o guia [Google OAuth/Gmail](GOOGLE_INTEGRATION.md) antes de ativar acesso persistente.

## Escopo financeiro corrigido pelo cliente

- **Despesas dos negócios:** o briefing descreveu um fluxo Telegram → Google Apps Script → `Controle_Financeiro.xlsx`, mas o cliente esclareceu em 24/10/2026 que o bot e a planilha ainda não existem; ele espera que sejam construídos neste projeto.
- **Finanças pessoais:** `Controle_Financeiro_LG.xlsx`, com abas de transações, resumo mensal, honorários por caso, recebíveis de imóveis, patrimônio líquido e dívidas.
- **Contas citadas:** XP, Mercado Pago e Santander.
- **Separação necessária:** pessoa física, escritório e cada negócio. Honorários, recebíveis de imóveis, rateios com sócia e despesas pessoais podem se misturar.

`SpreadsheetGateway.readRange(SpreadsheetRangeQuery)` lê um intervalo A1 por ID de planilha e retorna valores de célula tipados. Acesso por ID permite distinguir arquivos de mesmo nome. Os nomes das abas e colunas, fórmulas, IDs, categorias, IDs de negócio e regras de rateio ainda precisam ser definidos. O bot financeiro de negócios e sua planilha serão uma nova implementação; não há fluxo atual de Apps Script a preservar nem consultar. Esta interface permanece somente de leitura até aprovação explícita das regras de escrita.

Os simuladores de cada gateway aceitam fixtures fornecidas pelo código de desenvolvimento e devolvem `simulated=true`. Nunca use dados reais do cliente como fixture versionada.

## Estado e próximos passos

- OAuth, persistência criptografada dos tokens, leitura de Gmail/Agenda, criação aprovada de eventos e inclusão dessas fontes no resumo estão implementados localmente.
- Falta criar as credenciais OAuth no Google Cloud, configurá-las como segredos no Render e obter o consentimento do cliente. Veja `GOOGLE_INTEGRATION.md`.
- Depois do OAuth, validar conexão, consultas e criação aprovada de um evento com a conta do cliente antes de habilitar resumo agendado.
- O fluxo financeiro de negócios/planilha Apps Script será definido em S6.2 e construído depois destas integrações Google. A planilha pessoal continua sendo uma fonte separada e requer compartilhamento autorizado ou amostra anonimizada.
- S6.3 precisa definir fonte financeira principal, reconciliação e prevenção de duplicidade antes de qualquer escrita.
