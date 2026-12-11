# Exclusão de conta: nada fica no aparelho

Exigência das lojas: depois que a conta sai do servidor, o aparelho não pode
guardar os dados dela (viagens, gastos, notas, fila "sem viagem", cofre,
preferências, resumo do widget). O desenho vale igual para Android e iOS.

## O problema (revisão de 11/12)

- A limpeza local rodava uma vez, depois do `DELETE /auth/conta`; falhou
  (banco ocupado pelo sync, nota travada), ia só para o log e o app saía do
  mesmo jeito. Ninguém mais apagava.
- Se o DELETE era aplicado e a resposta se perdia, o app continuava logado; o
  pedido seguinte dava 401, o refresh era recusado e o logout comum não
  apagava nada.

## O desenho

1. **Marcador antes do DELETE.** `AuthService.deleteAccount` grava
   "apagar dados de `<userId>` pendente" (não confirmado) antes de chamar o
   servidor. Não gravou: o DELETE nem sai e a tela mostra o erro genérico.
2. **Resposta do servidor:**
   - 2xx: o marcador vira **confirmado**, a sessão sai (sem revogar) e a
     limpeza roda;
   - 4xx com corpo (o servidor disse que não apagou): o marcador sai e a
     sessão continua;
   - rede, timeout ou 5xx (o proxy pode dar 502/504 com a cascata rodando):
     não se sabe — o marcador fica, **não confirmado**, e a sessão continua.
3. **Limpeza idempotente, retomada até concluir.**
   `concluirExclusoesPendentes` roda a cada abertura do app (`onStart` do
   processo) e a cada saída de sessão. Para cada pendência:
   - conta ainda logada e não confirmada: espera (a conta pode existir);
   - conta ainda logada e confirmada (o processo morreu entre o DELETE e a
     saída): sai da sessão e apaga tudo;
   - ninguém logado: apaga tudo (`ApagarDadosLocais.apagar`);
   - outra conta logada: apaga só o que é da conta excluída (linhas do
     banco, notas, fila e quarentenas), sem tocar no cofre e nas
     preferências da conta nova (`somenteDaConta = true`).
4. **"Conta não existe" pelo refresh.** O servidor responde o mesmo
   `401 "Refresh token invalido ou expirado"` para conta apagada e para token
   vencido, então o app não distingue pela resposta. O sinal é o marcador:
   refresh recusado → `NetworkManager` chama o logout → com pendência, a
   saída dispara a limpeza.
5. **O marcador só sai quando tudo saiu.** `ApagarDadosLocais` lança se
   qualquer parte falhou (banco, preferências que não gravaram, segredo que
   ficou no cofre, notas, fila, quarentenas, resumo do widget); aí o
   marcador fica para a próxima vez.

## Onde mora o marcador

- Android: `noBackupFilesDir/exclusao-de-conta-pendente`
  (`ExclusoesPendentesNoArquivo`), uma linha `<userId>\t<1|0>` por conta,
  gravação atômica. Fora das SharedPreferences, que a própria limpeza apaga,
  e fora do backup. Sem pendência, o arquivo não existe.
- iOS: mesmo conteúdo num arquivo em Application Support com
  `isExcludedFromBackup` (não no `UserDefaults`, que a limpeza zera).

## Regra assumida (decisão do usuário, 11/12)

Com o marcador não confirmado (resposta perdida), se a pessoa sair da conta
manualmente, a limpeza roda mesmo que o DELETE não tenha chegado ao
servidor. Ela pediu para excluir a conta e as lojas exigem que nada fique no
aparelho: **os gastos ainda não enviados ao servidor se perdem.**

## Melhoria futura (não agora)

O servidor poderia responder ao `/auth/refresh` com um erro próprio para
"conta não existe", diferente de "login vencido". Hoje o marcador local já
resolve o caso nos dois apps; com o erro próprio, a limpeza ficaria precisa
mesmo sem marcador. Decisão de 11/12: fica para depois.

## Testes (Android)

- `AuthServiceTest`: marcador antes do DELETE; sem marcador o DELETE não sai;
  4xx tira o marcador; falha na limpeza deixa o pendente e a próxima
  abertura conclui; resposta perdida + logout do 401 apaga tudo; confirmada
  com o processo morto conclui na abertura; outra conta logada.
- `ExclusaoDeContaTest` (Robolectric, servidor de mentira e limpeza de
  verdade): resposta perdida do DELETE seguida de 401 apaga banco, notas,
  fila, cofre e preferências; banco ocupado deixa o pendente e a reabertura
  conclui; retomada com outra conta logada.
- `ExclusoesPendentesNoArquivoTest` e `ApagarDadosLocaisTest`.
