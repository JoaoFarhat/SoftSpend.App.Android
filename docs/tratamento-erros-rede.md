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
- Falha (`marcarFalha`): `tentativas += 1`. A espera-base é `60 s × 2^tentativas` e o item agenda
  `proximaTentativaEm = agora + min(base × (1 + s), 3600 s)`, com `s` entre 0 e 0,2 (acréscimo de até 20%). O teto de
  3600 s é aplicado depois do sorteio; por isso, da 6ª falha em diante a espera é sempre 3600 s. A conta fica em
  `PoliticaDeReenvio.espera` (`services/PoliticaDeReenvio.kt`, a mesma do iPhone); `EstadoSync.backoff` a chama.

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
  teste ser exato. Não há limite de tentativas para a falha comum: um item que sempre falha tenta de hora em hora para sempre. A única
  exceção é o erro de conteúdo de um gasto (400, 409, 413, 422), que para na 3ª falha (P4, §6).
- O "agora" vem do `Clock` injetado (os testes não esperam de verdade).
- Backoff é **por item**, não da fila: um gasto em espera não segura os outros.

## 3. Quando o relógio é ignorado ou reiniciado

`sync(forcar = true)` ignora `proximaTentativaEm` (nunca os freios do 429 e do servidor fora, §4). Quem força:
- abrir o app com sessão;
- a rede voltar (só a troca de desconectado para conectado);
- a compra da assinatura (e, na P4, o botão "Tentar de novo").

Edição local (`sync` sem forçar) respeita o relógio. Editar um item já em backoff mantém `tentativas` e
`proximaTentativaEm` (a edição só volta a `pending` e limpa o erro); o reenvio espera a hora que já estava marcada. Só o
caso "mudou durante o envio" volta o item a pendente com `tentativas = 0` (`docs/sync-android.md` §4.2).

## 4. Tabela de códigos e erros de transporte

| Resposta | O que significa | O que o app faz | Conta `tentativas`? |
|---|---|---|---|
| Sem rede, timeout, conexão caída (`IOException`) | não chegou ao servidor | falha comum: backoff (§2) e conta no freio de servidor fora abaixo. Sem conexão, o `SyncManager` nem chama a API | sim |
| 2xx | ok | sucesso; relê o item e confere a foto (`docs/sync-android.md` §4.2) | zera |
| 400, 409, 413, 422 | o servidor recusou o **conteúdo** | gasto: falha com backoff nas 2 primeiras e **para** na 3ª (P4, §6); viagem e dia: falha comum, como hoje | sim |
| 401 | sessão vencida | renovação da §1; não é falha do item | não |
| 403 `subscription_required` (só no POST de viagem) | sem assinatura | espera na fila, **sem** backoff e sem falha; sobe quando a compra chegar (`forcar`) | não |
| 403 outro | recusado | falha comum | sim |
| 404 com `request_id` | o item ou o pai foi apagado em outro aparelho | descarta no aparelho (decisão de 12/11); exceção do `PUT` de gasto com `backendId`: vira `failed` com "Não foi possível enviar o gasto. Vamos tentar de novo." e a leitura completa da viagem confirma a ausência; no `DELETE` conta como sucesso | no `PUT` de gasto, sim; nos demais, não |
| 404 sem `request_id` (`"-"`) | rota inexistente / servidor velho | falha comum; **não** descarta nem conta como apagado | sim |
| 429 por minuto | limite de pedidos | espera fixa de 60 s, sem falha e sem `tentativas`; **freia o `sync` inteiro** (nenhuma chamada depois, nem com `forcar`) | não |
| 429 `daily_ai_limit` | cota diária de leitura por IA | falha comum (não é do sync de gastos) | sim |
| 5xx (500, 502, 503, 504) | servidor com problema | falha comum: backoff (§2) e conta no freio de servidor fora abaixo | sim |
| Nota indisponível agora (`NotaIndisponivelAgora`, Keystore ocupado; não é resposta do servidor) | a nota pode estar boa, o cofre não respondeu | espera fixa de 60 s a partir do início do `sync`, `pending`, sem erro na tela; **não** freia a rodada. "Não abre" (`ERRO_NOTA_NAO_ABRE`) continua falha comum | não |

**Freio por falhas em série (P3):** dentro de um mesmo `sync`, o motor conta as falhas seguidas de transporte
(`IOException`, inclusive timeout) ou 5xx **em itens diferentes** (`PoliticaDeReenvio.ContadorDeServidorFora`). O mesmo
item falhando de novo (o POST de recuperação do id e o `DELETE` dele, ou a passada forçada seguinte) não soma. Sucesso de
qualquer item zera a conta; 4xx e os demais erros não contam nem zeram; um lote de dias que falha inteiro conta 1. Na 3ª seguida a rodada é interrompida como no 429: os itens já tentados
que falharam ficam com o backoff normal e os ainda não tentados ficam como estavam, sem `tentativas` nem
`proximaTentativaEm` novos. O próximo gatilho (rede voltar, abrir o app, edição) começa outra rodada.

Regras que valem sempre:
- Nenhum cenário chama `PUT /ciclos/{id}/dias/lote` (só o POST).
- O `client_id` é o mesmo em todo reenvio (é o que evita gasto duplicado quando a resposta se perdeu).
- Erro do pedido inteiro (lote de dias) falha o lote todo; resposta sem o `client_id` de um dia falha só esse dia.
- Troca de conta no meio do envio: o resultado não é gravado e o 404 não descarta (`docs/sync-android.md` §4.7).
- Nada de texto de gasto, token ou resposta do servidor em log; `syncError` guarda só a frase curta mostrada na tela.

## 5. Lacunas conhecidas (o código de hoje)

1. **Erro de conteúdo repete para sempre** (400, 409, 413, 422; decidido em 24/12, vira a P4 do §6): a cada hora o app manda de novo um pedido que o servidor
   vai recusar do mesmo jeito, e o usuário nunca é avisado de que aquele gasto não vai subir.
2. **`Retry-After` ignorado**: o 429 espera sempre 60 s e o 503 segue o backoff próprio. Não é lacuna de verdade: o
   servidor de hoje não manda o cabeçalho (ver P2).

## 6. Propostas (viram tarefas [Devin], uma por item; nenhuma muda o contrato com o servidor)

A P1 (jitter) e a **P3 — freio por falhas em série** já estão implementadas: a espera é `base × (1 + sorteio de 0 a 0,2)`,
com o teto de 3600 s depois do sorteio (§2), e o freio é o do §4. As demais:

- **P2 — `Retry-After`: FICA DE FORA (decidido em 14/12, conferido no `SoftSpend.App.Backend`).** O servidor não manda
  o cabeçalho em nenhum caso:
  - 429 por minuto (slowapi): `limiter.py` cria `Limiter(key_func=...)` sem `headers_enabled`, então o
    `_inject_headers` do handler (`middlewares.py`) não escreve `Retry-After` (só o teste liga a opção na mão).
  - 429 `daily_ai_limit`: `HTTPException` sem cabeçalho (e nem é do sync de gastos).
  - 503 (`main.py`, `auth_controller.py`, `assinatura_controller.py`...): `HTTPException`/`JSONResponse` sem cabeçalho.
  - Também não há `Retry-After` no app iOS. Os 60 s do 429 já são a janela inteira do limite por minuto.
  - Se o servidor um dia passar a mandar (ligar `headers_enabled` e/ou pôr o cabeçalho nos 503), o desenho é:
    - `network/`: `APIError.ServerError` ganha `retryAfterSeg: Long? = null` (último parâmetro, com padrão, para não
      quebrar os pontos que o constroem); `NetworkManager.executarComCorpo` (no `throw ServerError`) lê
      `resposta.header("Retry-After")?.trim()?.toLongOrNull()` (só segundos; data HTTP ou negativo vira `null`).
    - `services/`: `EstadoDeSync` usa `max(valor, 60 s)` no 429 e `max(valor, backoff)` no 503, teto de 3600 s; sem
      cabeçalho fica como hoje. O `SyncEngine` só repassa `erro.retryAfterSeg`.
    - iOS: o mesmo (`APIError.serverError` ganha o campo no `NetworkManager.swift`, e o cálculo da espera do sync).
    - Sem mudar o contrato: o cliente só lê um cabeçalho que o servidor já pode mandar.
- **P4 — erro de conteúdo para e pede ajuda (DECIDIDO em 24/12: sim, nos dois apps).** O desenho:
  - **Quem para:** só o **gasto** (POST e PUT do gasto e o envio do comprovante dele). Viagem e dia seguem como hoje
    (falha comum); o usuário não pediu mais que isso.
  - **Quando:** erro `400`, `409`, `413` ou `422` do servidor (`APIError.ServerError`). Na falha nº 3 do mesmo gasto o
    item fica `failed`, `tentativas = 3`, `proximaTentativaEm = null` e `syncError = ERRO_PAROU_DE_ENVIAR`
    ("Não foi possível enviar este gasto"). As falhas 1 e 2 são falha comum (backoff do §2). Rede, 5xx, 403, 404, 429
    e `daily_ai_limit` **nunca** param o gasto, mesmo na 10ª.
  - **Sem coluna nova:** o marcador é o `syncError` (como `ERRO_GASTO_NAO_ENCONTRADO`), então não há migração do banco.
    `EstadoSync.parou` = `failed` com esse `syncError`. Como `proximaTentativaEm = null` quer dizer "tentar já", o motor
    **filtra os gastos parados** em `syncGastos`, `syncComprovantes` e nas exclusões, inclusive com `forcar = true`
    (abrir o app, rede voltar e compra não os reativam).
  - **Tentar de novo** (`RepositorioViagens.tentarDeNovoGasto`): `pending`, sem erro, `tentativas = 0`, sem prazo, e
    pede `sync(forcar = true)`. **Apagar** usa o `apagarGasto` de hoje (com o diálogo de confirmação da tela): sem
    `backendId` sai do banco e desconta do total; com `backendId` marca a exclusão (`pending`, `tentativas = 0`) e o
    DELETE sobe. **Editar** um gasto parado também zera `tentativas` e o prazo (o conteúdo mudou, vale tentar);
    **trocar ou remover a nota** de um parado faz o mesmo (sem erro, `tentativas = 0`, sem prazo).
  - **Tela:** `EstadoEnvio.ParouDeEnviar` (símbolo de alerta, rótulo "Não foi possível enviar este gasto", sem
    detalhe) no detalhe do gasto (`scenes/DetalheGastoView.kt`, linha "Envio"), com os botões "Tentar de novo" e
    "Apagar". Nenhuma outra frase nova; a lista usa o mesmo símbolo (`IconeEstadoEnvio`).
  - **Gastos que já tinham 3 ou mais falhas antes da versão:** no próximo erro de conteúdo param na hora (a conta é
    `tentativas >= 3`). Aceito.

Ordem: P1 e P3 já feitas; P4 decidida (tarefa [Devin] na nota do projeto); P2 fora.

**P4 no Android (24/12):** `PoliticaDeReenvio.ehErroDeConteudo`, `EstadoSync.parou` / `falha(erroDeConteudo)`,
`SyncEngine.ERRO_PAROU_DE_ENVIAR`, `RepositorioViagens.tentarDeNovoGasto`, `EstadoEnvio.ParouDeEnviar` e os botões do
detalhe. Detalhes do Android:
- Gasto **editado durante o pedido recusado** não para (falha comum): o conteúdo novo ainda não foi tentado.
- **Apagar** um parado sem `backendId` tira a linha do banco (e a nota cifrada) na hora, sem o POST de recuperação do T7:
  o servidor recusou o POST, então o gasto não existe lá.
- O parado **segue contando** em "N alterações aguardando envio", no total da viagem, na diária e no widget. No
  "Fechar viagem" ele aparece como pendência (dá para exportar aceitando), e o "sair da viagem" mostra o "Abrir gasto".
- A nota que voltou 413 é contada a partir do envio do gasto (o PUT bem-sucedido zera `tentativas`); depois de
  reiniciar o app, o gasto é reenviado uma vez e a contagem da nota recomeça (o "aguardando nota" é só em memória).

## 7. Casos de teste (iguais nos dois apps, com `FakeSyncApi` e `Clock` falso)

1. Com sorteio fixo em 0, 1ª falha de rede: `proximaTentativaEm = agora + 120 s`; 2ª: +240 s; 6ª e as seguintes: +3600 s.
2. Item em backoff e `sync(forcar = false)` antes da hora: a API não é chamada.
3. O mesmo com `forcar = true`: o item é tentado.
4. Sucesso depois de falhas: `tentativas = 0` e `proximaTentativaEm = null`.
5. 429 por minuto: item `pending`, +60 s, `tentativas` não muda, nenhuma chamada depois dele na rodada, nem com `forcar`.
6. 429 `daily_ai_limit`: falha comum com backoff, não freia a rodada.
7. 403 `subscription_required` no POST de viagem: espera sem backoff, dias e gastos dela esperam; depois do `sync(forcar = true)` sobe tudo.
8. 404 com `request_id`: descarta o item sem outra requisição, menos no `PUT` de gasto, que primeiro confirma com GET (ausente descarta; presente ou confirmação falha vira falha com backoff); 404 sem `request_id`: falha com backoff e não descarta.
9. 500, 503 e `IOException`: falha com backoff; um item em backoff não segura os outros da fila.
10. Item editado durante o envio: volta a `pending`, `tentativas = 0`, sem backoff; editar um item já em backoff mantém `tentativas` e `proximaTentativaEm`.
11. Reenvio depois de resposta perdida usa o mesmo `client_id` e não duplica o gasto.
12. Troca de conta no meio da falha: nada é gravado para o usuário novo; o 404 da troca não descarta.
13. (P1) com sorteio fixo em 0 e em 0,2, a espera fica em `base` e `base × 1,2`, nunca acima de 3600 s.
14. (P3) 3 falhas de rede seguidas de itens diferentes interrompem a rodada; o 4º item não recebe chamada nem `tentativas`.
15. (P4) 422 no POST do gasto: falhas 1 e 2 são `failed` com backoff; a 3ª deixa `failed`, `syncError = ERRO_PAROU_DE_ENVIAR`,
    `tentativas = 3`, `proximaTentativaEm = null`. Igual para 400, 409, 413 e para o `PUT`; 413 no comprovante para o gasto.
16. (P4) 500, 503, `IOException`, 403, 404 sem `request_id` e 429 `daily_ai_limit` repetidos 10 vezes nunca param o gasto.
17. (P4) Gasto parado: `sync(forcar = false)` e `sync(forcar = true)` não chamam a API para ele; os outros gastos da fila sobem.
18. (P4) Tentar de novo: `pending`, `tentativas = 0`, sem erro e sem prazo; o `sync(forcar = true)` chama a API e, com sucesso, vira `synced`.
19. (P4) Editar um gasto parado: `pending` com `tentativas = 0`, sobe na rodada seguinte.
20. (P4) Apagar um gasto parado: sem `backendId` sai do banco e do total sem chamada; com `backendId` o `DELETE` sobe.
21. (P4) Falha, falha, sucesso, falha, falha: não para (o sucesso zera `tentativas`).
22. (P4) Troca de conta durante a 3ª falha: nada é gravado para o usuário novo.
23. (P4, tela, Robolectric) O detalhe do gasto parado mostra "Não foi possível enviar este gasto" e os dois botões, inteiros com `fontScale = 2f`; cada botão chama a ação certa; "Apagar" pede a confirmação de hoje.
(P2 está fora.)

## 8. Para o Android (a próxima rodada de sync offline)

- Nada muda em `network/` (com o P2 de fora): o cliente já separa 401, 404 com e sem `request_id`, 429 por minuto e
  `daily_ai_limit`. Só mudaria se o P2 voltar (ver §6).
- As mudanças ficam em `services/EstadoDeSync.kt` (cálculo da espera, P1) e `services/SyncEngine.kt` (freio, P3, e
  parada, P4). Quem escrever os testes do §7 reaproveita os de `docs/sync-android.md` §8.4 a §8.6.
- Sem WorkManager nesta rodada (decisão de 08/12: o envio com o app fechado fica para depois do lançamento).

## 9. Conferência lado a lado com o iPhone (16/12)

Lido: `EstadoDeSync.kt` e `SyncEngine.kt` daqui; `PoliticaDeReenvio.swift`, `SyncActor.swift`, `PoliticaDeReenvioTests.swift` e
`docs/sync-em-partes.md` do iPhone. **Nenhum código foi alterado.** O iPhone diz (§3 do `sync-em-partes.md`) que diferença
entre as duas tabelas é defeito de um dos lados; abaixo, o que bate e o que não bate.

### 9.1 O que bate (conferido nas contas, não só no texto)

| Regra | iPhone | Android | Igual? |
|---|---|---|---|
| Espera depois da falha nº n | `60 × 2^n × (1 + s)`, teto 3600 s depois do sorteio | `60 × min(2^n, 60) × (1 + s)`, teto 3600 s depois do sorteio | sim, para todo n ≥ 0 (120, 240, 480, 960, 1920 e 3600 s da 6ª em diante; com s = 0,2 a 5ª dá 2304 s e a 6ª, 3600 s) |
| Sorteio `s` | `Double.random(in: 0...0.2)` injetado no `SyncActor` | `Random.nextDouble(0.0, 0.2)` injetado no `SyncEngine` | sim |
| Falha comum | `failed`, `tentativas + 1`, espera contada do relógio na hora da falha | idem (`agoraDoRelogio()`) | sim |
| 429 por minuto (com ou sem `request_id`) | `pending`, +60 s a partir do início do `sync`, sem tentativa, sem mensagem; para o `sync` | idem | sim |
| 429 `daily_ai_limit` | falha comum, não para | idem | sim |
| 403 `subscription_required` | `pending`, sem prazo, com `erroAssinaturaNecessaria`, sem tentativa | idem | sim |
| 404 com `request_id` / sem `request_id` | descarta (no `PUT` de gasto com `backendId`, falha com o marcador de não encontrado; no DELETE conta como feito) / falha comum | idem | sim |
| Sucesso e "mudou durante o envio" | `tentativas = 0`, sem prazo; `synced` / `pending` | idem | sim |
| `deveTentar` | `forcar`, ou sem prazo, ou prazo `<= agora` | idem | sim |
| `podeTerSidoCriadoNoServidor` | as mesmas duas exceções | idem | sim |
| O que conta para o freio | `URLError` ou 5xx; 4xx não conta nem zera; sucesso zera | `IOException` ou 5xx; idem | sim |
| Tamanho do freio | 3 falhas | 3 falhas | sim |

Depois desta conferência, o 404 do `PUT` de gasto passou a virar falha com o marcador "Não foi possível enviar o gasto. Vamos tentar de novo.":
a leitura completa da viagem é a confirmação de que o servidor apagou o gasto (ver §4 e `docs/sync-android.md` §8.12). A regra é
combinada para os dois apps e já está implementada nos dois.

### 9.2 O que não bate

1. **Freio de servidor fora: o iPhone conta por item, o Android conta por pedido.** No iPhone a sequência é de itens
   **diferentes** (`ContadorDeServidorFora` + `AlvoDoEnvio`): o mesmo item falhando de novo não soma, e o lote de dias é um
   alvo só. Aqui `Rodada.chamar` soma a cada chamada que falha, sem olhar de qual item veio. Caso real: gasto sem
   `backendId` cujo POST de recuperação (`SyncEngine.kt`, ~l.847) e o `DELETE` seguinte (~l.741) falham de rede conta 2 de
   uma vez; numa passada com `forcar`, o mesmo item que falhou de novo soma de novo. Resultado: o Android pode parar a rodada
   com 2 itens, onde o iPhone espera 3. **Defeito do Android** (a regra do §4 já diz "itens diferentes"; o texto vale, o
   código não). Vira tarefa (T1 abaixo).
2. **Nota que não abre por falha do cofre: o iPhone espera, o Android falha.** iPhone: chave trancada = `aguardandoDesbloqueio`
   (`pending`, +60 s, sem tentativa, sem mensagem; "nota não abre" levaria a tela a oferecer "Descartar nota" numa nota que
   pode estar boa). Android: `NotaIndisponivelAgora` (Keystore ocupado) vira falha comum: `failed`, conta tentativa, espera
   crescente e a frase "A nota não está disponível agora…" (teste `indisponivelFalhaComBackoffSemErroNotaNaoAbre`). Um soluço
   do Keystore gasta tentativas, e a P4 (parar depois de 3) pararia um gasto que não tem nada de errado. **Decisão (16/12):
   o Android passa a esperar 60 s sem contar tentativa e sem mensagem**, igual ao iPhone, reaproveitando
   `EstadoSync.aguardandoLimite`. "Não abre" de verdade (`ERRO_NOTA_NAO_ABRE`) continua falha com backoff nos dois. Vira
   tarefa (T1 abaixo, mesmo PR por mexer nos mesmos arquivos).
3. **Fronteira de arquivos.** O iPhone (`PoliticaDeReenvio.swift` e `sync-em-partes.md` §2 e §3) cita `PoliticaDeReenvio.kt` e
   `PoliticaDeReenvioTest.kt` no Android, e o `AGENTS.md` daqui pede o mesmo nome do arquivo Swift. Nenhum dos dois existe:
   a regra está espalhada em `EstadoSync.backoff`, `ehLimitePorMinuto`, `ehNaoEncontradoDaApi`,
   `ehFalhaDeTransporteOuServidor` e `Rodada.chamar`, e a tabela de casos do iPhone (classificar, estado do item, espera) não
   existe como teste aqui (só `backoffDobraAteOTeto`, `EstadoDeSyncTest` com 2 casos de sorteio e os testes do motor). Vira
   tarefa (T1).

### 9.3 Diferenças aceitas (sem tarefa)

- **`tokenTrancado` e `aguardandoDesbloqueio` por iPhone trancado:** só existem no iPhone (token `WhenUnlocked`). No Android a
  chave do Keystore não depende da tela destravada (explicado em `network/APIError.kt`); qualquer falha de leitura do cofre já
  é `LoginIlegivel`. O `PoliticaDeReenvio.kt` daqui não ganha `tokenTrancado`.
- **Tipo do erro de transporte:** `URLError` no iPhone, `IOException` aqui. Mesmo papel.

**Situação depois da T1:** os três itens acima foram resolvidos no Android (`services/PoliticaDeReenvio.kt`, freio por
item no `SyncEngine`, nota indisponível esperando 60 s; testes em `PoliticaDeReenvioTest.kt`). As tabelas do §9.1
continuam valendo.

### 9.4 Tarefa gerada (a escrita completa está na nota do projeto)

- **T1 [Devin], só Android:** criar `services/PoliticaDeReenvio.kt` (classificar, espera, `deveTentar`, `ContadorDeServidorFora` com
  `AlvoDoEnvio`), fazer o `SyncEngine` usá-lo (freio por item) e a nota indisponível esperar 60 s sem contar, e escrever
  `PoliticaDeReenvioTest.kt` com as tabelas do `PoliticaDeReenvioTests.swift` linha a linha. Antes da P4 (mexe nos mesmos
  arquivos). **Gêmea no iPhone: nenhuma**, ele já tem tudo; ao concluir a T1, as referências de `sync-em-partes.md` passam
  a ser verdadeiras.
