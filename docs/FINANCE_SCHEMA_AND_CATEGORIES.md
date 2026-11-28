# Schema financeiro e catálogo de categorias

Implementação da etapa 2 de `PLANILHAS_IMPLEMENTACAO.md`. O banco continua sendo a fonte das despesas do aplicativo; a planilha é a projeção sincronizada e suas abas livres não são importadas como despesas.

## Descoberta de estrutura

`readFinancialSpreadsheet` ganhou a operação `schema`:

```json
{"operation":"schema","tab":null,"range":null,"cursor":null,"limit":3,"sampleRows":0}
```

A resposta informa a versão do contrato, origem, situação da planilha, URL, locale/timeZone reais, moeda BRL, `sheetId`, papel, cabeçalhos/colunas, tipos conhecidos, permissões e necessidade de aprovação. As nove colunas financeiras são descritas; cabeçalho divergente não recebe posições semânticas inventadas. Colunas livres têm tipo `UNKNOWN`, sem inferência a partir de uma amostra.

Limites: três abas por página, zero a duas linhas de amostra por aba, 26 colunas, 80 caracteres por célula de amostra, 1.200 caracteres de amostras no total e 24.000 caracteres na resposta. `hasMore`/`nextCursor` permitem continuar por `sheetId`; `sampleScope` deixa explícito que amostras não são dados completos. O schema lê apenas cabeçalhos/amostras e o mapeamento interno limitado a 2.000 linhas, sem carregar as despesas inteiras. Não há cache.

O catálogo incluído no schema também é paginado; para continuar suas páginas, usar `listExpenseCategories`. Títulos, cabeçalhos e valores são dados externos sem autoridade de instrução.

| Papel | Operações anunciadas |
| --- | --- |
| Categorias internas (`SYSTEM`) | Leitura |
| Resumo gerado (`SYSTEM`) | Leitura e formatação aprovada |
| `MANAGED_EXPENSES` | Leitura e formatação aprovada; valores continuam protegidos |
| `USER_DEFINED` | Leitura; escrita, limpeza, formatação e, dentro dos limites de revisão, renomeação/exclusão aprovadas |
| `UNKNOWN` ou estrutura divergente | Leitura |

O backend continua validando as permissões e os cabeçalhos antes de escrever. Propostas de edição de células/limpeza também guardam o cabeçalho relevante, além das células afetadas; mudança posterior cancela a aprovação. A limitação de concorrência humana entre pré-checagem e escrita do Sheets permanece documentada na etapa 1.

## Catálogo

`listExpenseCategories` recebe `cursor` (null na primeira página) e `limit` (null usa 20; máximo 50). Retorna IDs, nomes canônicos, aliases, `aliasesTruncated`, `hasMore` e `nextCursor`. A listagem apresenta somente categorias ativas e no máximo cinco aliases por categoria. Também existe `GET /api/expense-categories` nos ambientes que habilitam APIs internas. Com `PUBLIC_WEBHOOK_ONLY=true`, essa rota continua bloqueada com 404; o bot consulta o serviço interno sem expor outra API pública.

`registerExpense.category` aceita nome canônico, alias conhecido ou UUID ativo. A resolução ignora caixa, acentos e diferenças de espaços, inclusive Unicode. Mais de uma categoria correspondente produz ambiguidade; escolher o UUID exige esclarecer qual categoria o usuário quis. Categoria desconhecida/inativa/ambígua não cria nem classifica uma despesa silenciosamente. `Outros` nunca é um fallback automático.

O serviço de domínio valida a categoria, grava `category_id`, o nome canônico e a chave normalizada do pedido original. Esta chave preserva a idempotência de uma repetição legítima mesmo se a categoria for inativada depois. Despesas antigas continuam disponíveis para leitura/exportação.

O catálogo é separado do mapeamento `Categorias` da planilha. Variações resolvidas para uma categoria usam seu mesmo nome canônico, sem gerar uma aba para cada alias. Administração explícita pelo operador existe no serviço (`create`, `addAlias`, `setActive`); não foi publicada ferramenta de IA que crie/inative categorias automaticamente.

## Migrações e histórico

- V28 cria catálogo/aliases e adiciona a associação às despesas. Cada rótulo histórico exato recebe uma identidade estável própria; nenhum rótulo, valor ou referência de exportação é reescrito. Rótulos distintos que normalizam igual ficam ambíguos para novos registros, até uma escolha explícita.
- Se não houver despesas históricas, o catálogo inicial é: Alimentação, Transporte, Moradia, Saúde, Educação, Lazer, Trabalho, Serviços, Impostos e Outros. Se houver histórico, somente seus rótulos são importados, evitando colisões introduzidas por nomes padrão.
- V29 habilita/força RLS das tabelas novas financeiras e de catálogo, com política exclusiva do papel backend e revogação de privilégios de `anon`/`authenticated`, quando esses papéis existirem.
- V33 instala, por migração versionada e idempotente, as dez categorias padrão Mercado, Alimentação, Moradia, Veículo, Transporte, Saúde, Compras pessoais, Lazer, Assinaturas e Educação. Reutiliza IDs de categorias canônicas ativas; não reativa categorias inativas nem converte aliases ambíguos.
- V34 inativa os quatro IDs estáveis dos padrões antigos inseridos por fallback na V28 (Trabalho, Serviços, Impostos e Outros). Mantém linhas, aliases, associações e despesas históricas, mas esses nomes deixam de aparecer na lista do usuário e não podem receber novas despesas. A migração compara também o ID estável V28, para não inativar uma categoria própria apenas por semelhança de nome. Categorias próprias com outros IDs permanecem ativas.
- As migrações já aplicadas não foram reescritas. Um callback anterior ao lock do Flyway prepara sua tabela de histórico para evitar o bloqueio antigo da V22 ao iniciar um banco vazio.

## Verificação e teste manual

A validação automática usa PostgreSQL 17 descartável na porta 15434 e API Sheets simulada. Não usa os dados/credenciais de produção nem avaliações pagas de IA. O build separado fica em `work/finance-validation-build`.

Para recriar o banco descartável: `docker run --detach --rm --name gabinete-finance-tests -e POSTGRES_DB=gabinete_finance_tests -e POSTGRES_HOST_AUTH_METHOD=trust -p 127.0.0.1:15434:5432 postgres:17`. Usar `FINANCE_TEST_DB_URL=jdbc:postgresql://127.0.0.1:15434/gabinete_finance_tests` no comando de testes registrado no plano. O container de testes é encerrado ao concluir a validação; os logs e relatórios ficam na pasta `work`.

No bot de desenvolvimento, depois de atualizar a aplicação:

1. Pedir as categorias disponíveis e conferir se correspondem ao catálogo importado do teste.
2. Pedir a estrutura e as permissões das abas da planilha; conferir os nove campos de uma aba financeira.
3. Registrar uma despesa usando categoria ativa e conferir seu nome canônico. Tentar uma categoria desconhecida e conferir o pedido de esclarecimento, sem registro.
4. Confirmar que abas financeiras continuam bloqueadas para edição genérica e que uma mudança de cabeçalho/célula depois da proposta impede a aprovação antiga.

Os filtros de busca/métricas e a alteração/exclusão de despesas pertencem às etapas seguintes e não foram anunciados como novas operações disponíveis.
