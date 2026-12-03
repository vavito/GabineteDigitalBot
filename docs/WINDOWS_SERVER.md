# Servidor Windows

Produção usa Java 21 nativo e PostgreSQL externo. Não depende de Docker Desktop nem de `start-development.ps1`.

1. Preparar `.env.server` ignorado pelo Git, preservando banco e chave de criptografia OAuth da produção. Definir `PORT=8082`, `SERVER_ADDRESS=127.0.0.1`, `PUBLIC_WEBHOOK_ONLY=true`, `SUMMARY_ENABLED=true` e `PROJURIS_HEADLESS=true`. Conferir as demais flags de integrações e notificações.
2. Compilar com `./mvnw.cmd package` após executar os testes em PostgreSQL isolado. O JAR fica em `target/`.
3. Validar sem iniciar consumidores: `./start-windows-server.ps1 -ExpectedBotUsername NOME_DO_BOT -ValidateOnly`.
4. Executar na conta Windows usada no servidor `./install-windows-server-task.ps1 -ExpectedBotUsername NOME_DO_BOT`. A tarefa usa a sessão interativa da mesma conta dos perfis locais, sem senha armazenada. É registrada desabilitada e inicia após o login automático somente quando habilitada no corte.
5. No corte coordenado: parar o Render, encerrar o túnel dev, habilitar e iniciar a tarefa `GabineteDigitalServer`. O supervisor registra o webhook somente após backend e túnel estarem saudáveis. Nenhuma outra instância deve consumir o banco de produção.
6. Validar boot real com entrada automática na área de trabalho, autorização Google, perfil Firefox, fila e entrega às 07h. O ciclo liga/desliga deve ser combinado com o usuário; a BIOS pode exigir ajuste manual para retorno após falta de energia.

Logs em `work/server/`: backend até 200 MB/7 dias, túnel até aproximadamente 10 MB por arquivo mais uma cópia anterior, supervisor até aproximadamente 1 MB mais uma cópia anterior. O supervisor reinicia processos encerrados e repete o registro do webhook após recuperação do túnel. O Agendador recupera o supervisor caso ele falhe.

O callback OAuth precisa corresponder a uma URL autorizada no cliente Google. O túnel pode mudar de endereço; o webhook acompanha automaticamente, mas o callback OAuth exige configuração coerente quando houver nova autorização. Não copiar tokens de produção para o banco dev.

Resumo às 07h em America/Sao_Paulo, com tolerância atual de 6h (até 13h). Avisos comuns toleram 1h e os da Agenda, 3min. Durante o período desligado (00h–06h), não há atendimento; avisos fora dessas janelas serão descartados. A aceitação dessa regra deve ser confirmada com o responsável/cliente.

Estado: tarefa registrada desabilitada para login interativo; recuperação em desenvolvimento e boot real ainda precisam de validação. A tarefa não configura horário de ligar/desligar nem altera a BIOS.

