# Sequência de implementação

As tarefas executáveis, seus estados e as dependências de acesso estão no [quadro Kanban](KANBAN.md). Este documento mantém a visão geral da sequência de entrega.

O desenvolvimento começa pelo núcleo independente das contas do cliente. Cada etapa deve produzir um fluxo verificável antes de ampliar as integrações.

## 1  Base e serviços de domínio

- Criar o projeto Spring Boot e definir versões, ferramenta de build e pacote raiz.
- Configurar PostgreSQL, migrações, perfis de ambiente e configuração por variáveis externas.
- Implementar negócios, despesas e tarefas com uma API de teste local.
- Usar dados fictícios e separar contextos financeiros.

Critério de conclusão: cadastrar e consultar despesas por negócio; criar e concluir tarefas; rejeitar campos inválidos e evitar duplicidade no reprocessamento.

## 2  Primeiro fluxo com LLM

- Introduzir `LlmGateway`, instruções versionadas e ferramentas de despesas e tarefas.
- Controlar histórico relevante, esclarecimentos e argumentos estruturados.
- Registrar tokens, modelo, esforço, duração e custo estimado por chamada; aplicar teto mensal configurável.
- Criar avaliação inicial com exemplos anonimizados e resultados esperados.

Critério de conclusão: interpretar um pedido de despesa por texto, esclarecer informações faltantes, gravar pelo serviço de domínio e confirmar com base no resultado real.

## 3  Trabalhos e resumo diário

- Implementar fila persistente no banco e recuperação de trabalhos.
- Persistir lembretes e entregas com tentativas e deduplicação.
- Implementar `summary` às 07h em `America/Sao_Paulo`.
- Compor o resumo com dados locais e adaptadores simulados identificados no ambiente de teste.

Critério de conclusão: reiniciar a aplicação sem perder agendamentos e verificar composição, horário e prevenção de duplicidades.

## 4  Telegram e aprovações

- Conectar um bot de desenvolvimento, sem depender do bot financeiro existente.
- Restringir usuário, validar recepção e deduplicar atualizações.
- Enviar respostas, lembretes e resumos.
- Implementar confirmação vinculada aos parâmetros de uma ação concreta.

Critério de conclusão: registrar uma despesa via Telegram e impedir execução de uma ação protegida sem confirmação válida.

## 5  Áudio e arquivos

- Transcrever áudios.
- Implementar `document-extraction` para fotos, comprovantes e documentos.
- Oferecer extração, identificação de pendências, resumos e rascunhos ou análises para revisão humana.
- Processar documentos extensos em segundo plano, com limites explícitos.

Critério de conclusão: extrair dados de exemplos de teste, pedir conferência quando houver ambiguidade e não apresentar análise parcial como cobertura integral do arquivo.

## 6  Integrações reais e piloto

- Inspecionar bot, Apps Script e planilhas existentes antes de alterar seu fluxo.
- Definir fontes principais dos dados e estratégia de sincronização.
- Conectar planilhas, Google Agenda e Gmail com as permissões necessárias.
- Refinar critérios de relevância de e-mails com o cliente.
- Medir precisão, tempo e custo real por fluxo, incluindo todas as chamadas e raciocínio faturável.

Critério de conclusão: resumo real das 07h com origem dos dados identificável; indisponibilidades explícitas; operações financeiras sem duplicação; confirmações respeitadas.

## Adiado

- Integração com Google Drive.
- Integração com Projuris e captura automática de prazos.
- Fine-tuning, múltiplos agentes, microserviços e infraestrutura adicional sem necessidade demonstrada.

O responsável pela validação dos prazos jurídicos ainda precisa ser identificado. Isso não bloqueia as etapas de organização, despesas, tarefas e lembretes.
