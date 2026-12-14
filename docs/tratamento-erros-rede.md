# Erros de rede e reenvio da fila (sync offline)

Especificação do que o app faz quando um envio da fila falha: quanto espera, quando tenta de novo, o que descarta e o que
pede ajuda ao usuário. Vale para o Android e para o iPhone (mesma tabela nos dois). O texto descreve **o que o código faz
hoje** (§1 a §4, lido em `SyncEngine.kt`, `EstadoDeSync.kt` e `NetworkManager.kt`) e **o que falta** (§5 a §7, propostas).
Base: `docs/sync-android.md` §3.1 e §4.4; esta página não substitui, detalha.

## 1. Duas camadas de repetição (não confundir)

| Camada | Onde | Para que serve |
|---|---|---|
| Renovação da sessão | `NetworkManager` (`docs/rede-e-sessao.md`) | Só o 401. Repete o `/auth/refresh` em 1 s e 3 s com o mesmo token. Não mexe na fila. |
| Reenvio da fila | `SyncEngine` | Todo o resto. Cada item da fila (viagem, dia, gasto, comprovante, exclusão) tem o seu próprio relógio. |

O 401 que sobrar depois da renovação **não** entra na fila de reenvio: é sessão (desloga só pelas regras da fase 2a).

## 2. Backoff exponencial com sorteio (como está hoje)

- Cada item guarda `tentativas` e `proximaTentativaEm`. O `sync` só tenta o item se `forcar`, ou `proximaTentativaEm` vazio,
  ou já passou (`deveTentar`).
- Falha (`marcarFalha`): `tentativas += 1`. A espera-base é `60 s × min(2^tentativas, 60)` e o item agenda
  `proximaTentativaEm = agora + min(base × (1 + s), 3600 s)`, com `s` entre 0 e 0,2 (acréscimo de até 20%). O teto de
  3600 s é aplicado depois do sorteio; por isso, da 6ª falha em diante a espera é sempre 3600 s.

| Falha nº | Espera-base | Espera com o sorteio |
|---|---|---|
| 1 | 2 min (120 s) | 120 a 144 s |
| 2 | 4 min | 240 a 288 s |
| 3 | 8 min | 480 a 576 s |
| 4 | 16 min | 960 a 1152 s |
| 5 | 32 min | 1920 a 2304 s |
| 6 em diante | 60 min | 3600 s (teto) |

- Sucesso zera `tentativas` e `proximaTentativaEm`.
- O sorteio vem de uma fonte injetada no `SyncEngine` (`sorteio`, padrão `Random.Default.nextDouble(0.0, 0.2)`), para o
  teste ser exato. Não há limite de tentativas: um item que sempre falha tenta de hora em hora para sempre.
- O "agora" vem do `Clock` injetado (os testes não esperam de verdade).
- Backoff é **por item**, não da fila: um gasto em espera não segura os outros.

## 3. Quando o relógio é ignorado ou reiniciado

`sync(forcar = true)` ignora `proximaTentativaEm` (nunca o freio do 429, §4). Quem força:
- abrir o app com sessão;
- a rede voltar (só a troca de desconectado para conectado);
- a compra da assinatura (e, na P4, o botão "Tentar de novo").

Edição local (`sync` sem forçar) respeita o relógio. Só o caso "mudou durante o envio" volta o item a pendente com
`tentativas = 0` (`docs/sync-android.md` §4.2); o que a edição de um item já em backoff faz com o relógio não foi conferido
no código e deve ser fixado por teste na próxima rodada.

## 4. Tabela de códigos e erros de transporte

| Resposta | O que significa | O que o app faz | Conta `tentativas`? |
|---|---|---|---|
| Sem rede, timeout, conexão caída (`IOException`) | não chegou ao servidor | falha comum: backoff (§2). Sem conexão, o `SyncManager` nem chama a API | sim |
| 2xx | ok | sucesso; relê o item e confere a foto (`docs/sync-android.md` §4.2) | zera |
| 400, 409, 413, 422 | o servidor recusou o **conteúdo** | hoje: falha comum com backoff, para sempre (lacuna, §6 P4) | sim |
| 401 | sessão vencida | renovação da §1; não é falha do item | não |
| 403 `subscription_required` (só no POST de viagem) | sem assinatura | espera na fila, **sem** backoff e sem falha; sobe quando a compra chegar (`forcar`) | não |
| 403 outro | recusado | falha comum | sim |
| 404 com `request_id` | o item ou o pai foi apagado em outro aparelho | descarta no aparelho (decisão de 12/11); no `DELETE` conta como sucesso | não |
| 404 sem `request_id` (`"-"`) | rota inexistente / servidor velho | falha comum; **não** descarta nem conta como apagado | sim |
| 429 por minuto | limite de pedidos | espera fixa de 60 s, sem falha e sem `tentativas`; **freia o `sync` inteiro** (nenhuma chamada depois, nem com `forcar`) | não |
| 429 `daily_ai_limit` | cota diária de leitura por IA | falha comum (não é do sync de gastos) | sim |
| 5xx (500, 502, 503, 504) | servidor com problema | falha comum: backoff (§2) | sim |

Regras que valem sempre:
- Nenhum cenário chama `PUT /ciclos/{id}/dias/lote` (só o POST).
- O `client_id` é o mesmo em todo reenvio (é o que evita gasto duplicado quando a resposta se perdeu).
- Erro do pedido inteiro (lote de dias) falha o lote todo; resposta sem o `client_id` de um dia falha só esse dia.
- Troca de conta no meio do envio: o resultado não é gravado e o 404 não descarta (`docs/sync-android.md` §4.7).
- Nada de texto de gasto, token ou resposta do servidor em log; `syncError` guarda só a frase curta mostrada na tela.

## 5. Lacunas conhecidas (o código de hoje)

1. **Erro de conteúdo repete para sempre** (400, 409, 413, 422): a cada hora o app manda de novo um pedido que o servidor
   vai recusar do mesmo jeito, e o usuário nunca é avisado de que aquele gasto não vai subir.
2. **`Retry-After` ignorado**: o 429 espera sempre 60 s e o 503 segue o backoff próprio, mesmo se o servidor mandar o tempo.
3. **Servidor fora do ar não freia a rodada**: com 5xx ou timeout em série, uma rodada com 100 itens faz 100 pedidos
   que vão falhar (bateria e dados), só o 429 interrompe a rodada.

## 6. Propostas (viram tarefas [Devin], uma por item; nenhuma muda o contrato com o servidor)

A P1 (jitter) já vale no código: a espera é `base × (1 + sorteio de 0 a 0,2)`, com o teto de 3600 s depois do sorteio
(§2). As propostas restantes:

- **P2 — `Retry-After`:** se o 429 ou o 503 trouxer o cabeçalho (segundos), usar `max(valor, 60 s)` no 429 e
  `max(valor, backoff)` no 503, com teto de 3600 s. Sem cabeçalho ou ilegível, fica como hoje.
- **P3 — freio por falhas em série:** 3 falhas seguidas de transporte ou 5xx **no mesmo `sync`** (de itens diferentes)
  interrompem a rodada, como o 429 faz: os itens que não foram tentados ficam como estavam, sem `tentativas`. O próximo
  gatilho (rede voltar, abrir o app, edição) começa outra rodada.
- **P4 — erro de conteúdo para e pede ajuda (decisão de produto, depende do usuário):** 400, 409, 413 e 422 viram falha
  que **para** depois de 3 tentativas: o item fica `failed` sem `proximaTentativaEm`, e a tela mostra "Não foi possível
  enviar este gasto" com as ações **Tentar de novo** (zera `tentativas`) e **Apagar** (só o item). Enquanto isso não for
  decidido, vale o comportamento de hoje (repete de hora em hora).

Ordem sugerida: P3 e P2 (independentes entre si e baratas), P4 depois da resposta do usuário.

## 7. Casos de teste (iguais nos dois apps, com `FakeSyncApi` e `Clock` falso)

1. Com sorteio fixo em 0, 1ª falha de rede: `proximaTentativaEm = agora + 120 s`; 2ª: +240 s; 6ª e as seguintes: +3600 s.
2. Item em backoff e `sync(forcar = false)` antes da hora: a API não é chamada.
3. O mesmo com `forcar = true`: o item é tentado.
4. Sucesso depois de falhas: `tentativas = 0` e `proximaTentativaEm = null`.
5. 429 por minuto: item `pending`, +60 s, `tentativas` não muda, nenhuma chamada depois dele na rodada, nem com `forcar`.
6. 429 `daily_ai_limit`: falha comum com backoff, não freia a rodada.
7. 403 `subscription_required` no POST de viagem: espera sem backoff, dias e gastos dela esperam; depois do `sync(forcar = true)` sobe tudo.
8. 404 com `request_id`: descarta o item sem outra requisição; 404 sem `request_id`: falha com backoff e não descarta.
9. 500, 503 e `IOException`: falha com backoff; um item em backoff não segura os outros da fila.
10. Item editado durante o envio: volta a `pending`, `tentativas = 0`, sem backoff; editar um item já em backoff: fixar o comportamento atual.
11. Reenvio depois de resposta perdida usa o mesmo `client_id` e não duplica o gasto.
12. Troca de conta no meio da falha: nada é gravado para o usuário novo; o 404 da troca não descarta.
13. (P1) com sorteio fixo em 0 e em 0,2, a espera fica em `base` e `base × 1,2`, nunca acima de 3600 s.
14. (P3) 3 falhas de rede seguidas de itens diferentes interrompem a rodada; o 4º item não recebe chamada nem `tentativas`.
(P2 e P4 ganham os seus casos quando virarem tarefa.)

## 8. Para o Android (a próxima rodada de sync offline)

- Nada muda em `network/`: o cliente já separa 401, 404 com e sem `request_id`, 429 por minuto e `daily_ai_limit`.
- As mudanças ficam em `services/EstadoDeSync.kt` (cálculo da espera, P1 e P2) e `services/SyncEngine.kt` (freio, P3, e
  parada, P4). Quem escrever os testes do §7 reaproveita os de `docs/sync-android.md` §8.4 a §8.6.
- Sem WorkManager nesta rodada (decisão de 08/12: o envio com o app fechado fica para depois do lançamento).
