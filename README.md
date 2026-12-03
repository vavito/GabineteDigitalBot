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

## Painel financeiro

A aba **Resumo** reúne indicadores, gastos por categoria, evolução do período e os últimos lançamentos. Os filtros de período e categoria ajustam a visualização.

<p align="center">
  <a href="docs/assets/painel-financeiro.png">
    <img src="docs/assets/painel-financeiro.png" width="100%" alt="Painel financeiro no Google Sheets com filtros, indicadores, gráficos e lançamentos" />
  </a>
</p>

## Executar localmente

Use Java 21 e PostgreSQL. O Docker Compose inicia o banco local e o Maven Wrapper já vem no repositório.

No PowerShell, copie `.env.example` para `.env` na primeira configuração e ajuste as variáveis do ambiente. Depois execute:

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

Para rodar os testes:

```powershell
.\mvnw.cmd test
```

## Documentação

- [Ambiente de desenvolvimento](docs/DEVELOPMENT_ENVIRONMENT.md)
- [Arquitetura](docs/ARCHITECTURE.md) e [API](docs/API.md)
- [Configuração da IA](docs/AI.md) e [integração com o Google](docs/GOOGLE_INTEGRATION.md)
- [Painel financeiro](docs/FINANCIAL_DASHBOARD.md)
