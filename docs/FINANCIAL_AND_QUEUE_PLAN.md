# Plano financeiro e de processamento agendado

## Objetivo

Permitir que o usuário registre e consulte movimentações financeiras por linguagem natural, peça a gravação dos dados na planilha e receba balanços com métricas gerais. Usar a fila persistente existente para executar sincronizações e mensagens agendadas sem perder trabalhos após reinícios.

## Ponto de partida no código

- O domínio atual registra e lista **despesas** no PostgreSQL, separadas por negócio.
- Não há planilha financeira de negócios existente para integrar. O app criará uma planilha própria na conta Google autorizada do cliente: `Resumo`, `Categorias` e uma aba dinâmica por categoria.
- A planilha pessoal `Controle_Financeiro_LG.xlsx` é separada e ainda precisa ser mapeada antes de entrar nos balanços.
- A fila `background_jobs`, os workers, o agendamento diário de `summary` às 07h (`America/Sao_Paulo`) e o pipeline de notificações/entregas do Telegram já têm uma base implementada. A ativação automática no Render e as políticas finais de atraso/ciência ainda dependem de validação.
- O cálculo financeiro deve ser determinístico no backend. A LLM interpreta o pedido e ajuda a coletar campos faltantes; não calcula saldos nem grava diretamente em SQL.

## Proposta para a primeira entrega

1. **Livro financeiro do app:** PostgreSQL será a fonte canônica das novas movimentações de negócios, com identificadores estáveis e histórico de origem. Isso permite consultar saldos sem depender de uma chamada à planilha.
2. **Planilha de negócios:** após consentimento para `drive.file`, o usuário pode pedir a criação do arquivo vazio, sem botão de aprovação no Telegram; a ferramenta cria o arquivo uma única vez e devolve o link existente em pedidos posteriores. Manter abas `Resumo`, `Categorias` e uma por categoria usada. A aba `Categorias` guarda o nome e a aba correspondente. Cada aba de categoria terá o mesmo cabeçalho e um ID estável do lançamento para reconhecer repetições.
3. **Finanças pessoais:** manter a planilha pessoal separada. Só importar ou combinar dados depois de mapear abas, colunas e fórmulas com o cliente.
4. **Separação:** negócios/contextos (pessoal, escritório e cada empresa, imóvel ou projeto) são cadastros no banco do app; categoria classifica o tipo de gasto. Associar uma despesa a um negócio é opcional: quando não houver associação, manter `business_id` nulo e exibir “Sem negócio”, sem inventar contexto. Se o usuário pedir, o bot pode cadastrar explicitamente um negócio com contexto PERSONAL, OFFICE ou BUSINESS.
5. **Registro:** aceitar texto, áudio e dados extraídos de comprovantes. Pedir esclarecimento quando valor, data, negócio ou natureza não puderem ser determinados com segurança. Uma operação repetida do Telegram não pode criar dois lançamentos.
6. **Planilha sob pedido:** criar o arquivo vazio após pedido explícito, sem confirmação adicional no Telegram. Para exportar despesas, exigir comando explícito e aprovação no botão do Telegram. A ferramenta envia somente os IDs exatos das despesas selecionadas; não altera nem apaga linhas.

## Fatia implementada localmente

- O primeiro corte cobre somente despesas em BRL que já estão no PostgreSQL. O PostgreSQL continua sendo a fonte canônica; a planilha pode ser criada vazia sob pedido ou criada no primeiro envio aprovado.
- O vínculo da despesa a um negócio é opcional. O usuário pode pedir associação a um cadastro existente ou registrar sem associação; o resumo e a planilha mostram “Sem negócio”. O bot também pode criar cadastros de negócio/contexto quando solicitado explicitamente.
- O livro Google tem as abas `Resumo` e `Categorias`; cada categoria exportada ganha sua própria aba na navegação inferior. Categorias são descobertas dos lançamentos existentes, sem impor uma lista fixa antes de o cliente confirmar as categorias oficiais.
- `Resumo` exibe total, quantidade e média das despesas que já foram exportadas para o período, além de agrupamentos por negócio e categoria. Na planilha, o período é o mês atual até a data da exportação; na consulta conversacional, o usuário pode pedir outro período. O conteúdo informa que não inclui receitas, saldo bancário, dívidas nem a planilha pessoal.
- A criação vazia é uma operação idempotente sob pedido explícito e retorna o mesmo link nos pedidos seguintes. A exportação pede aprovação explícita por botão no Telegram e usa a fila persistente já existente. O UUID do lançamento é gravado na planilha e conferido antes de anexar novamente para evitar duplicação em retentativas.
- O usuário também pode consultar as abas e intervalos da planilha e pedir pelo Telegram alterações comuns: criar/renomear/excluir abas, gravar células e fórmulas locais, limpar intervalos e aplicar formatos de cabeçalho, negrito, moeda BRL, data ou número. Cada alteração exige aprovação pelo botão do Telegram. A consulta é limitada a 200 células por leitura; células longas são abreviadas. O acesso se limita ao arquivo criado pelo app; as abas estruturais não podem ser renomeadas/excluídas, e `Categorias` não pode ser editada.
- As métricas são somadas no backend; a LLM interpreta a solicitação e apresenta os resultados. Elas representam apenas o que foi lançado no app e não podem ser chamadas de balanço patrimonial ou saldo disponível.
- A criação vazia foi implementada localmente e o Blueprint ativa `GOOGLE_SHEETS_ENABLED=true`; o serviço Render só receberá o novo comportamento após publicar essas mudanças. O cliente informou que já habilitou as APIs e autorizou os escopos pedidos. Validar a criação e depois uma exportação controlada após a publicação.

### Dados mínimos a fechar antes de codificar o esquema

- Natureza: despesa, receita e, se necessário, transferência/rateio.
- Valor, moeda, data da movimentação, descrição, categoria, conta e contraparte.
- Contexto dono do lançamento: pessoa física, escritório ou negócio; negócio/caso/imóvel quando aplicável.
- Vínculo com comprovante e identificador de origem para deduplicação.
- Para rateio com sócia: regra e vínculo entre as partes, evitando contar o mesmo dinheiro duas vezes no consolidado.

### Balanço inicial

Com os registros disponíveis, oferecer totais de receitas, despesas e saldo líquido por período, contexto/negócio, categoria e conta. Comparações entre períodos podem vir em seguida. Honorários por caso, recebíveis de imóveis, dívidas, patrimônio líquido e valores futuros só entram quando suas regras e dados forem mapeados; não devem ser inferidos como saldo disponível. Transferências e rateios precisam de tratamento explícito para não duplicar entradas/saídas.

Toda métrica deve mostrar o período e o escopo usados e distinguir resultado completo de resultado parcial. Se a planilha pessoal ou outra fonte estiver indisponível, informar isso em vez de somar dados incompletos como se fossem o total geral.

## Fluxo da fila e dos envios

Usar o pipeline atual, sem criar uma segunda fila:

1. **Agendador:** identifica que um resumo ou tarefa recorrente venceu e cria/encontra um trabalho com chave única por origem e período. O resumo diário às 07h já tem esse fluxo implementado.
2. **PostgreSQL:** persiste o trabalho e seu horário de execução. Reservas com lease permitem recuperação após reinício; tentativas são limitadas.
3. **Worker por tipo:** consulta fontes e executa cálculos ou sincronização. Uma falha na planilha não deve apagar o lançamento canônico nem impedir outros trabalhos.
4. **Entrega Telegram:** cria uma entrega idempotente para o usuário autorizado; o sender registra o resultado do Bot API.
5. **Observabilidade:** acompanhar quantidade pendente, trabalho mais antigo, tentativas, falhas e entregas `UNKNOWN`, que exigem reconciliação em vez de reenvio cego.

Tipos de trabalho previstos:

- `FINANCE.SHEET_SYNC`: publicar no Google Sheets lançamentos selecionados pelo usuário; o worker foi implementado localmente e confere UUID antes de acrescentar linha.
- `FINANCE.REPORT`: montar sob demanda um balanço de período e enviar o resultado solicitado.
- `SUMMARY.DAILY`: compor o resumo diário existente às 07h; incluir métricas financeiras apenas quando fontes e política estiverem definidas.
- `REMINDER.DELIVERY`: manter o fluxo de lembretes já existente.

O pedido atual confirma o resumo diário às 07h. Outros relatórios recorrentes (por exemplo, semanal ou mensal) ficam sob demanda até o cliente definir frequência e conteúdo. O horário usa `America/Sao_Paulo`. Agendador apenas enfileira; processamento e chamada ao Telegram ocorrem nos workers. A exportação de despesas passa pela fila persistente existente e usa o UUID como chave para não duplicar linha quando houver retentativa. Repetições seguras podem ser tentadas conforme limite e validade configurados; uma falha incerta de envio externo não é reenviada automaticamente.

## Etapas no Kanban

1. **Completar as regras financeiras** (S6.2): mapear contas, receitas, rateios, categorias oficiais e planilha pessoal. A primeira fatia só inclui despesas existentes no app.
2. **Ampliar livro e consultas** (S6.5): incorporar tipos de movimentação e contextos adicionais depois de validar suas regras. Hoje há métricas determinísticas só para despesas em BRL.
3. **Validar o gerenciamento do Sheets** (S6.9): publicar, testar criação vazia, criação de abas com fórmulas, leitura de intervalos, edição tipada, formatação, limpeza/exclusão com aprovação, exportação de despesas e reprocessamento com o cliente.
4. **Adicionar balanços à agenda e à fila** (S6.10): criar relatório assíncrono, chaves únicas por período, entregas e política de falha/atraso. A exportação da planilha já usa a fila.
5. **Consolidar e pilotar** (S6.8/S7): validar dados com exemplos do cliente, revisar o resumo e acompanhar custos e falhas antes de ativar envio recorrente.

## Decisões que podem bloquear a implementação financeira

- Lista oficial de negócios e nomes alternativos, categorias e contas de cada contexto.
- Se receitas de honorários, imóveis e recebíveis entram já no primeiro MVP ou numa etapa seguinte.
- Como registrar rateios e transferências sem duplicar o balanço.
- Layout/compartilhamento da planilha pessoal e confirmação da proposta de PostgreSQL como fonte canônica dos novos dados de negócios, com Google Sheets como espelho sob pedido.
- O escopo OAuth `drive.file` e a Sheets API precisam permanecer habilitados para criar e exportar a planilha. O cliente informou que já autorizou os itens da instrução Google.
- Quais métricas entram no resumo das 07h. O cliente aprovou as janelas de atraso D7: resumo até antes das 13h no mesmo dia, lembrete pontual até 1h atrasado e aviso do Calendar até 3min após o marco de 30min.
- Implantar e validar a retenção aprovada de sete dias para trechos de e-mail e conteúdo derivado; definir retenção de dados financeiros/conversas e confirmar a transparência do uso Google antes de ligar rotinas automáticas que incluam esses dados. Backups podem reter cópias por até 30 dias.

Drive e Projuris continuam fora deste primeiro escopo financeiro.


## Diagnóstico de fórmulas e apresentação (25/10/2026)

`readFinancialSpreadsheet/read_range` consulta a grade da Sheets API, limitada a 200 células, e retorna localidade/fuso, valores exibidos e diagnósticos por endereço A1: fórmula original, valor calculado, tipo/mensagem de erro e formato numérico. Strings longas recebem sinalização de truncamento; uma fórmula truncada não deve ser reconstruída pelo modelo. Fórmulas são limitadas a 2.000 caracteres na leitura, valores a 500 e mensagens de erro a 1.000. O acesso continua limitado à planilha do próprio app, com o escopo `drive.file` existente.

O agente usa a localidade e fórmulas válidas vizinhas para diagnosticar sintaxe, sem substituir vírgulas do SQL de `QUERY`. O validador ignora literais entre aspas ao verificar funções, mas continua bloqueando funções externas e referências a outras abas/arquivos. Uma criação ou edição de fórmulas aprovada é conferida após a gravação; erros ou indisponibilidade da conferência são informados sem fingir que a escrita não ocorreu. Os dados existentes não são corrigidos automaticamente pelo deploy: o cliente solicita e aprova no Telegram.

Novas abas recebem fonte legível, quebra de texto, cabeçalho, bordas e largura de colunas. Gravações tipadas DATE também recebem `dd/MM/yyyy`, evitando exibir números seriais. `format_range` oferece TABLE (bloco tabular com cabeçalho), REPORT (rótulo largo e valores alinhados), AUTO_FIT (largura e altura automáticas), WRAP, INTEGER e PERCENT, além dos formatos anteriores. A aplicação não presume que contagens sejam dinheiro: o agente escolhe DATE/CURRENCY_BRL/INTEGER/PERCENT conforme os rótulos. Ajustes de largura afetam as colunas inteiras, e de altura as linhas inteiras. Cada operação mantém a aprovação existente; uma mensagem admite uma proposta de escrita.

Referências: [leitura de grade](https://developers.google.com/workspace/sheets/api/reference/rest/v4/spreadsheets/get), [dados e erros de células](https://developers.google.com/workspace/sheets/api/reference/rest/v4/spreadsheets/cells), [formatação e dimensões](https://developers.google.com/workspace/sheets/api/reference/rest/v4/spreadsheets/request).

Validação: dez testes HTTP simulados cobrem leitura de fórmulas/erros/localidade, coordenadas esparsas, truncamento, limites de leitura, QUERY com rótulos, bloqueios de referências externas, formatação sem escrita de conteúdo, datas e conferência após gravação. Os testes de integração existentes de assistente/aprovação/notificações não inicializam no H2 por incompatibilidade anterior da migração V15 (índice parcial PostgreSQL); não são considerados aprovados. O construtor desatualizado de um teste de notificações foi alinhado à assinatura atual para permitir a compilação dos testes. Nenhuma migração de produção foi alterada nesta entrega.

Publicação: `ab64617` (diagnóstico, estilos e conferência) e `0d9c66f` (roteamento de aprovações) ficaram live no Render; health UP. O worker agora procura a proposta em todos os resultados, sem parar em uma consulta anterior. Seis testes isolados do worker cobrem leitura antes de editar/excluir aba, resultados sem proposta ou inválidos, Agenda antes de criar evento, consulta de tarefas antes de concluir e despesas antes de exportar; junto aos dez testes de Sheets, 16 passaram. A recuperação do último pedido real reaproveitou o resultado já armazenado e gerou uma única mensagem de aprovação, com envio confirmado. O pedido mais antigo permaneceu sem entrega; nenhum deles foi aprovado ou executado durante a recuperação.
