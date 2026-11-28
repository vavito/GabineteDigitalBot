# Alteração de horário de atividade pessoal

Mediante pedido explícito, o bot resolve a atividade existente com listActivities e executa rescheduleActivity. Preserva o ID do evento, a duração quando o fim não é informado e a antecedência dos avisos. A atualização refletida na base cancela entregas Telegram pendentes do horário antigo.

Somente atividades ativas com horário, sem convidados ou recorrência. Requer início futuro e aviso preservado ainda no futuro. Não altera uma tarefa nativa Google Tasks. Atividades de dia inteiro e eventos com convidados/recorrência devem ser editados na Agenda.

A API faz PATCH somente de início/fim, com ETag/If-Match e sendUpdates=none. Conflitos e respostas incertas são informados sem afirmar sucesso. Se o Calendar aceitar a mudança mas houver falha local, o sincronizador periódico reconcilia o espelho; não há promessa de atomicidade entre API e PostgreSQL.

Avisos Calendar são relativos ao início, em minutos inteiros: evento às 10h e aviso às 09:14 equivale a 46 minutos. A API suporta 0–40320min; a validação atual do bot e a base aceitam 0–10080min. Horário posterior ao início, fração de minuto ou antecedência fora da faixa devem ser explicados, sem arredondamento silencioso. Permissões de notificação no aparelho também influenciam a exibição.
