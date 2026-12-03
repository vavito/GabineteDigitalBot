<p align="center">
  <img src="docs/assets/gabinete-digital.png" width="144" alt="Logo do Gabinete Digital" />
</p>

<h1 align="center">Gabinete Digital</h1>

<p align="center">Assistente pessoal para registrar despesas, organizar tarefas e acompanhar compromissos por conversa.</p>

<p align="center">
  <img src="https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring_Boot-4.1.1-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 4.1.1" />
  <img src="https://img.shields.io/badge/PostgreSQL-17-4169E1?style=flat-square&logo=postgresql&logoColor=white" alt="PostgreSQL 17" />
  <img src="https://img.shields.io/badge/Docker-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" />
  <img src="https://img.shields.io/badge/OpenAI-Responses_API-412991?style=flat-square&logo=openai&logoColor=white" alt="OpenAI Responses API" />
  <img src="https://img.shields.io/badge/Google_Sheets-34A853?style=flat-square&logo=googlesheets&logoColor=white" alt="Google Sheets" />
  <img src="https://img.shields.io/badge/Telegram-26A5E4?style=flat-square&logo=telegram&logoColor=white" alt="Telegram" />
</p>

## O que faz

- **Despesas e categorias** — registra gastos em linguagem natural, permite criar categorias e consulta totais por período, categoria ou negócio.
- **Google Sheets** — sincroniza novos lançamentos automaticamente e atualiza o painel financeiro na aba **Resumo**.
- **Tarefas, agenda e lembretes** — acompanha pendências, compromissos e notificações agendadas.
- **Aprovações pelo Telegram** — solicita confirmação para ações como alterar ou excluir uma despesa.

## Exemplos de uso

| Mensagem | O que acontece |
| --- | --- |
| “Gastei R$ 55 com gasolina hoje.” | Registra a despesa e agenda a sincronização com a planilha. |
| “Crie a categoria Pets e registre R$ 80 nela com a descrição Ração.” | Cria a categoria e registra a despesa no mesmo pedido. |
| “Quanto gastei na categoria Veículo em todo o histórico?” | Calcula o total dos lançamentos ativos da categoria no banco. |
| “Mude a categoria da despesa de R$ 80 com ração.” | Identifica o lançamento, esclarece o destino se necessário e pede aprovação antes de aplicar. |

## Painel financeiro

A aba **Resumo** reúne indicadores, gastos por categoria, evolução do período e os últimos lançamentos. Os filtros de período e categoria ajustam a visualização.

<p align="center">
  <a href="docs/assets/painel-financeiro.png">
    <img src="docs/assets/painel-financeiro.png" width="100%" alt="Painel financeiro no Google Sheets com filtros, indicadores, gráficos e lançamentos" />
  </a>
</p>

O painel usa uma única aba. Criar categorias e sincronizar despesas atualiza os dados do **Resumo**. O usuário acompanha o total do período, o ticket médio, a evolução acumulada e o ranking das maiores despesas.

## Arquitetura e fluxo de dados

O backend é um monólito modular em Spring Boot. O PostgreSQL guarda as despesas, o histórico de conversas, as aprovações e a fila de trabalhos. A IA interpreta os pedidos e chama ferramentas do backend para consultar ou executar as operações.

```mermaid
flowchart LR
    Telegram --> Webhook[Webhook]
    Webhook --> Assistant[Assistente e ferramentas]
    Assistant <--> OpenAI[OpenAI Responses API]
    Assistant --> Database[(PostgreSQL)]
    Database --> Worker[Worker de sincronização]
    Worker --> Sheets[Google Sheets · Resumo]
```

No fluxo financeiro, o backend salva o lançamento e agenda a exportação. O worker confere o UUID e os valores na planilha e atualiza o painel após a sincronização. A integração com o Google usa OAuth, e o Flyway versiona as migrações do banco.

## Executar localmente

Use Java 21 e PostgreSQL. O Docker Compose inicia o banco local e o Maven Wrapper já vem no repositório.

No PowerShell, prepare o arquivo de configuração na primeira execução.

```powershell
Copy-Item .env.example .env
```

Ajuste as variáveis do ambiente e inicie o banco e a aplicação.

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

Para rodar os testes e gerar o pacote, use o Maven Wrapper.

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
```

O backend oferece um modo de IA simulada para desenvolvimento. Para usar a OpenAI, configure `AI_PROVIDER=openai` e as credenciais indicadas na documentação de IA. O acesso ao Google Sheets requer a configuração e a autorização OAuth descritas na integração com o Google.

## Documentação

- [Ambiente de desenvolvimento](docs/DEVELOPMENT_ENVIRONMENT.md)
- [Arquitetura](docs/ARCHITECTURE.md) e [API](docs/API.md)
- [Configuração da IA](docs/AI.md) e [integração com o Google](docs/GOOGLE_INTEGRATION.md)
- [Painel financeiro](docs/FINANCIAL_DASHBOARD.md)
