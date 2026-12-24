# Fase 3: banco no aparelho (Room) e sync

Especificação escrita em 07/12/2026, lendo o app iOS na `main` do SoftSpend
(`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`). A referência de comportamento é o iOS: onde este texto e
o Swift divergirem, vale o Swift, e a divergência vira pergunta ao Claude, não decisão do Devin.

Fontes: `Services/SyncManager.swift` (`SyncManager` + `SyncActor`), `Models/SoftSpendSchema.swift`,
`Models/BancoLocal.swift`, `Models/CicloSoftexModel.swift`, `Network/SyncAPI.swift`, `ViewModels/CiclosViewModel.swift`
(só a parte de refresh), `docs/revisao-sync-offline-ios.md` (riscos R1 a R9, tarefas T0 a T9) e
`docs/migracao-banco-local-ios.md`. Os testes do iOS citados estão em `SoftexVamo/SoftSpendTests/`.

**A regra de ouro:** o Android grava e apaga exatamente como o iPhone. O mesmo gasto não pode duplicar nem sumir
quando as duas contas sincronizam. O servidor não muda.

## 1. Escopo da fase 3

Entra:
- o banco Room com viagens, dias e gastos (e os campos do comprovante e do Open Finance, ver §2.4);
- o motor de envio (`SyncEngine`), o `SyncManager` (gatilhos), a leitura do servidor (refresh) e a limpeza de mortos;
- o ponto único `apagarDadosLocais(userId)` passa a apagar o banco (a fase 2c deixou preferências e cofre);
- a falha de abertura do banco (quarentena e falta de espaço).

Não entra (cada um tem fase própria):
- telas (fase 4): a fase 3 só tem classes e testes; a tela inicial continua a da fase 1/2;
- o envio do comprovante em si (`syncComprovantes`) e a cifra `ComprovanteCrypto` (fase 5): a fase 3 cria as colunas e
  deixa o ponto de encaixe `EnvioDeComprovante` (§4.6);
- tabelas de cartão, fatura e transação do Open Finance (fase 6);
- a viagem em outra moeda: as colunas existem desde já (§2.2), mas as telas e as regras de cotação são da fase 9.

## 2. Tabelas do Room

Banco `softspend.db`, versão **1**, com o formato do SwiftData V2 (já com `moeda`). `exportSchema = true` e a pasta
`app/schemas/` vai no Git. **Proibido** `fallbackToDestructiveMigration`: toda mudança futura tem `Migration` escrita e
testada (a regra do iOS, `docs/migracao-banco-local-ios.md` §5, vale igual).

### 2.1 Tipos e conversores

| iOS | Room | Observação |
|---|---|---|
| `UUID` | `TEXT` (UUID minúsculo) | chave primária local, gerada no aparelho |
| `Decimal` | `TEXT` (`BigDecimal.toPlainString()`) | nunca `Double`/`REAL`. **Compare com `compareTo`, nunca com `equals`** (`1.0` e `1.00` são iguais no iOS e diferentes no `equals` do `BigDecimal`) |
| `Date` | `INTEGER` (milissegundos UTC) | |
| `Categoria` | `TEXT` com o `rawValue`: `ALIMENTACAO`, `TRANSPORTE`, `LAZER`, `COMPRAS`, `OUTROS` | enum Kotlin com `valorServidor`; valor desconhecido não pode derrubar a leitura |
| `SyncStatus` | `TEXT`: `pending`, `syncing`, `synced`, `failed` | coluna `syncStatusRaw`, mesmo nome do iOS; `syncing` existe no enum mas o iOS não grava |
| `Bool` | `INTEGER` 0/1 | |
| `Data` (comprovante cifrado) | `BLOB` | No Android, o ponteiro do arquivo cifrado (comprovante-android.md D1) |

Todo `data class` com `ByteArray` precisa de `equals` próprio (`contentEquals`): o `equals` padrão compara a referência.

### 2.2 `ciclo` (viagem, iOS `CicloSoftex`)

| Coluna | Tipo | Observação |
|---|---|---|
| `id` | TEXT PK | UUID local |
| `clientId` | TEXT, índice **não único** | UUID em texto; vai no corpo do POST (`client_id`) e é a chave de idempotência no servidor. Não único de propósito: o iOS também não impõe, e a absorção de duplicatas (§6) precisa conseguir gravar e depois fundir |
| `backendId` | INTEGER NULL | id do servidor |
| `userId` | TEXT | dono; todo acesso filtra por ele; índice |
| `valorTotal`, `gastoTotal`, `diaria` | TEXT | decimais (`valor_total`, `gasto_total` no JSON) |
| `periodo`, `titulo` | TEXT | `periodo` é o texto do iOS (ex.: `"10/03 - 17/03"`) |
| `moeda` | TEXT, padrão `'BRL'` | vai no POST/PUT da viagem; resposta sem o campo vira `'BRL'` (14/12, docs/paridade-android.md §6.4) |
| `syncStatusRaw` | TEXT, padrão `'pending'` | |
| `syncError` | TEXT NULL | |
| `tentativas` | INTEGER, padrão 0 | |
| `proximaTentativaEm` | INTEGER NULL | |
| `criadoEm`, `atualizadoEm` | INTEGER | |
| `deletadoEm` | INTEGER NULL | exclusão suave: apagar é marcar |

### 2.3 `dia` (iOS `DiaSoftex`)

`id` TEXT PK; `cicloId` TEXT NOT NULL, **chave estrangeira para `ciclo.id` com `ON DELETE CASCADE`** e índice;
`clientId`; `backendId`; `data` TEXT (o dia como data de calendário pura, `"yyyy-MM-dd"`, sem fuso — desde a
versão 3 do banco; na 2 era a meia-noite UTC em INTEGER; ver `docs/fuso-horario.md`, `docs/data-do-dia.md` do iOS e
`DiaDoCalendario`); `saldo` TEXT; mais as 7 colunas de sync iguais às da viagem
(`syncStatusRaw`, `syncError`, `tentativas`, `proximaTentativaEm`, `criadoEm`, `atualizadoEm`, `deletadoEm`).

No iOS `dia.ciclo` é opcional (e já deu bug: o SwiftData zerava o vínculo, ver T1). No Room o vínculo é obrigatório:
não existe dia sem viagem. Os filtros "dia de viagem apagada" viram `JOIN` em vez de filtro em memória, com o mesmo resultado.

### 2.4 `gasto` (iOS `GastosDia`)

`id` TEXT PK; `diaId` TEXT NOT NULL, FK para `dia.id` com `ON DELETE CASCADE` e índice; `clientId`; `backendId`;
`valor` TEXT; `titulo`; `categoria`; as 7 colunas de sync; e mais:

- Comprovante: `comprovanteUrl` TEXT NULL, `comprovanteDataCriptografado` BLOB NULL, `comprovanteParaRemover` INTEGER padrão 0,
  `comprovanteMime` TEXT padrão `'image/jpeg'`. A coluna guarda o ponteiro do arquivo cifrado (comprovante-android.md D1):
  16 bytes de um UUID por anexo; a nota cifrada (AES-GCM do Keystore) fica em `noBackupFilesDir/comprovantes/<userId>/`, nunca em texto puro.
- Open Finance (vêm na resposta do servidor e são copiados por `copiarOpenFinance`): `openFinanceStatusRaw` padrão `'PENDENTE'`
  (valores `PENDENTE`, `AUTO_MATCHED`, `REVIEW`, `CONFIRMED`), `openFinanceMatchBackendId`, `openFinanceTransactionBackendId`,
  `openFinanceProviderTransactionId`, `openFinanceTransactionDescription`, `openFinanceTransactionAmount`,
  `openFinanceTransactionDate`, `openFinanceMatchScore`, `openFinanceMatchConfirmed` (padrão 0).
- Moeda (V2 do iOS): `moedaOriginal` TEXT NULL, `valorOriginal` TEXT NULL, `cotacao` TEXT NULL. Vão no POST/PUT do gasto
  (sempre as três chaves, `null` no gasto em reais) e voltam na leitura (14/12, docs/paridade-android.md §6.4).

### 2.5 `usuario`

Não vira tabela: a fase 2b guarda id, nome, username e e-mail em preferências. O `UserModel` do iOS não é lido por
nenhum caminho do sync. Se a 2b já guardou de outro jeito, não duplicar.

### 2.6 Índices e consultas

- `ciclo(userId, syncStatusRaw)`, `ciclo(clientId)`; `dia(cicloId)`, `dia(clientId)`; `gasto(diaId)`, `gasto(clientId)`,
  `gasto(criadoEm)` (a janela do registro rápido); `backendId` indexado nas três.
- Os DAOs são `suspend` e fora da thread principal. Nenhuma consulta aceita "todos os usuários" fora de `apagarDadosLocais`.
- **Escrita da resposta do servidor** e **escrita de uma edição do usuário** acontecem sempre dentro de `withTransaction`
  (Room), lendo a linha de novo pelo `id` dentro da transação (é o "contexto novo" do iOS, ver §4.2).

### 2.7 Abertura, falta de espaço e quarentena (`BancoLocal`)

Iguais ao iOS (`BancoLocal.swift`, testes `FaltaDeEspacoBancoTests`, `QuarentenaArquivoTests`):

- Abre uma vez só (singleton) e erro de abertura nunca apaga dado.
- Falta de espaço (`SQLiteFullException`, `SQLiteDiskIOException` com `SQLITE_FULL`, ou `ENOSPC` na cadeia de `cause`):
  nenhum arquivo é tocado, o banco abre **só em memória**, e o app mostra "Sem espaço no celular; libere espaço e abra de
  novo". Em memória nada é gravado nem tirado da fila. Ao liberar espaço e reabrir, o banco de verdade volta intacto.
- Erro passageiro, **só no Android** e só com o `softspend.db` existindo (`SQLiteDatabaseLockedException`,
  `SQLiteAccessPermException`, `SQLiteCantOpenDatabaseException`, ou `ErrnoException` com `EACCES`, `EPERM` ou `EAGAIN` na
  cadeia de `cause`; a falta de espaço vence): como na falta de espaço, nada é movido e o banco abre só em memória
  (`Abertura.aberturaPassageira`), com as mesmas recusas de gravação e a frase "Não foi possível abrir seus dados agora.
  Feche e abra o app de novo.". As `SharedPreferences` `banco_local` guardam `aberturas_passageiras_seguidas` e
  `ultima_abertura_passageira_ms`: soma a cada abertura assim, mas uma a menos de **30 s** da última contada é o mesmo
  episódio (app + atalho/widget abrindo juntos) e não soma nem move o horário; zera numa abertura boa; na **3ª** seguida
  o banco vai para a quarentena como abaixo.
- Qualquer outro erro (migração impossível, corrupção): move `softspend.db`, `-wal` e `-shm` para
  `filesDir/softspend-backup-<yyyyMMdd-HHmmss em UTC>/` (nunca apaga), cria banco novo e registra o caminho. Se o nome da pasta
  já existe, acrescenta 8 caracteres do UUID. Se mesmo assim não abrir, falha com erro claro (como o `fatalError`).
- Poda: ficam as **5** pastas de backup mais novas (o iOS faz o mesmo em `QuarentenaArquivoTests`).
- O que já estava sincronizado volta do servidor; o que estava pendente fica só no backup (como no iOS).

## 3. Contrato com o servidor (o que o `SyncApi` chama)

Interface `SyncApi` em `network/` (o `SyncAPI.swift`), implementada pelo cliente da fase 2a. Os testes usam uma `FakeSyncApi`.
Todas as chamadas são `suspend` e lançam `APIError` (casos da fase 2a).

| Chamada | Rota | Corpo |
|---|---|---|
| `postCiclo` | `POST /ciclos` | `client_id`, `titulo`, `valor_total`, `diaria`, `periodo` |
| `putCiclo(id)` | `PUT /ciclos/{id}` | `titulo`, `valor_total`, `diaria`, `periodo` |
| `deleteCiclo(id)` | `DELETE /ciclos/{id}` | — |
| `postDiasLote(cicloId, dias)` | `POST /ciclos/{cicloId}/dias/lote` | lista de `{client_id, data, data_local}` (`data_local` = `"yyyy-MM-dd"`; `data` = `…T00:00:00Z` do mesmo dia) |
| `deleteDia(id)` | `DELETE /dias/{id}` | — |
| `postGasto` | `POST /dias/{dia_id}/gastos` | `client_id`, `titulo`, `valor`, `categoria`, `dia_id` |
| `putGasto(id)` | `PUT /gastos/{id}` | `titulo`, `valor`, `categoria`, `dia_id` |
| `deleteGasto(id)` | `DELETE /gastos/{id}` | — |
| `uploadComprovante(id)` | `POST /gastos/{id}/comprovante` (multipart, cliente de upload) | campo `imagem` (fase 5) |
| `deleteComprovante(id)` | `DELETE /gastos/{id}/comprovante` | (fase 5) |
| leitura | `GET` de resumo de viagens (paginado, com `antes_de`), viagem por id e dias | ver §6 |

Regras que o Android **não pode** quebrar:
- **Nunca chamar** `PUT /ciclos/{id}/dias/lote` (o PUT em lote apaga no servidor o que o aparelho não conhece: R3/T3). Só o POST.
- O `client_id` é o `clientId` local e deve ser o mesmo em reenvios.
- `titulo` é cortado em 100 caracteres **só no corpo** (`LimiteTexto.titulo`); o banco e a "foto" guardam o título inteiro.
- Datas e decimais lidos como no cliente da 2a (três formatos de data); decimais do JSON como `BigDecimal`, nunca `Double`.

Classificação de erros (usada em todo o sync):

| Erro | Significa | Tratamento |
|---|---|---|
| 429 de limite por minuto (que **não** é `daily_ai_limit`) | esperar 60 s | "espera sem falha" (§4.4) e freia o `sync` inteiro |
| 403 `subscription_required` | viagem nova sem assinatura | só no POST de viagem: fica na fila sem falha (§4.4) |
| 404 **com `request_id` no corpo** | o item ou o pai foi apagado em outro aparelho | descarta no aparelho (§4.5); exceção do `putGasto` de gasto com `backendId`: vira `failed` com `ERRO_GASTO_NAO_ENCONTRADO`, e a leitura completa da viagem confirma a ausência |
| 404 **sem `request_id`** (`"-"`) | rota inexistente, servidor velho | falha comum com backoff; **não** descarta e **não** conta como apagado |
| qualquer outro | falha | `marcarFalha` com backoff |

## 4. O motor de envio (`SyncEngine`, iOS `SyncActor`)

Uma classe com `Mutex` (ou `limitedParallelism(1)`): só um `sync` por vez. Recebe no construtor: `SyncApi`, os DAOs,
um `Clock` (para os testes), o `EnvioDeComprovante` (§4.6) e `usuarioAtual: suspend () -> String?` (o `AuthService` da 2b).

### 4.1 Passadas

```
sync(agora, userId, forcar):
  descartarAntigosApagadosEmOutroAparelho(userId)
  zera: aguardandoAssinatura (conjunto de ids), limiteAtingido, usuarioTrocou; userIdDoSync = userId
  repete até 5 vezes ("passadas"):
    mudouDuranteEnvio = false
    antes = contarPendentes()
    syncCiclos → syncDias → syncGastos → syncComprovantes → syncDeletions      (nesta ordem)
    depois = contarPendentes()
    se limiteAtingido ou usuarioTrocou: para
    se mudouDuranteEnvio: outra passada
    se depois == 0 ou depois >= antes: para
  devolve depois
```

A ordem importa: viagem antes de dia (o dia precisa do `backendId` da viagem), dia antes de gasto, e as exclusões por último
(filhos antes dos pais: gastos, depois dias, depois viagens). Item cujo pai ainda não tem `backendId` espera a passada seguinte.

O iOS tem também `tokenIndisponivelNesteSync` (iPhone trancado, `.chaveIndisponivel`). **Não existe no Android**
(já decidido na 2a): não portar essa trava.

### 4.2 Mudança durante o envio (T2, o mais importante)

Para cada envio, em três passos:
1. lê o item e monta o pedido; tira uma **foto** dos campos que vão ao servidor;
2. faz a chamada de rede (`await`);
3. **numa transação nova**, relê o item pelo `id` (UUID local), grava **sempre** o que o servidor devolveu (`backendId`,
   `comprovanteUrl`, campos do Open Finance) e só marca `synced` se a releitura é igual à foto. Se mudou, marca "mudou durante o
   envio" (`pending`, `tentativas = 0`, sem backoff, sem erro) e liga `mudouDuranteEnvio` (o que pede outra passada).
   Se o item não existe mais, descarta a resposta e registra.

Fotos (comparar decimais com `compareTo`, bytes com `contentEquals`):

| Foto | Campos |
|---|---|
| `FotoCiclo` | `titulo`, `valorTotal`, `diaria`, `periodo`, `deletadoEm` |
| `FotoDia` | `data`, `cicloId`, `deletadoEm` |
| `FotoGasto` | `titulo`, `valor`, `categoria`, `diaId`, `deletadoEm`, `comprovanteDataCriptografado`, `comprovanteParaRemover` |

### 4.3 Regras por etapa

**`syncCiclos`** (itens `syncStatus != synced`, `deletadoEm == null`, `userId` igual, ordenados por `criadoEm`, só os que `deveTentar`):
- com `backendId` → `putCiclo`. Resposta: se a foto bate, grava `titulo`, `valorTotal`, `periodo`, `diaria` do servidor e marca sucesso;
  senão "mudou durante o envio". **O `gastoTotal` do servidor só é aceito se nenhum dia ou gasto da viagem tem alteração local**
  (`receberGastoTotalDoServidor`: `syncStatus != synced` ou `deletadoEm != null`); senão o total local, que já conta, fica.
- sem `backendId` → `postCiclo`. Grava o `backendId`. **Não copia o `gastoTotal` da resposta** (o servidor ainda não tem os
  gastos; copiar o 0 apagaria do total os gastos feitos sem internet). Foto igual → sucesso, senão "mudou durante o envio".
- A edição da viagem **não** envia a lista de dias (T3). Dia novo sobe pelo `syncDias`; dia removido, pelo `syncDeletions`.
- Viagem já bloqueada por 403 neste `sync` (conjunto `aguardandoAssinatura`) não é tentada de novo.

**`syncDias`** (`deletadoEm == null`, viagem do usuário e não apagada, `deveTentar`):
- agrupa por viagem (só as que têm `backendId`) e envia **um `POST .../dias/lote` por viagem, em partes de 60** (`maxDiasPorLote = 60`).
- cada dia da resposta casa pelo **`client_id`**, nunca pela posição. Dia que não voltou: falha **só dele** ("Falha ao sincronizar dia"),
  os outros seguem. Erro do pedido inteiro: falha o lote todo; 404: descarta os dias do lote (§4.5).
- ao aplicar a resposta: grava `backendId`; troca `data` pela do servidor **só se `data` local ainda é a da foto**; o `saldo` do
  servidor só entra se o dia **não tinha** `backendId` antes e o usuário não mexeu no saldo durante o envio; a foto é tirada
  **antes** de aplicar a resposta (aplicar a data antes marcaria "mudou" num dia que ninguém tocou e o lote subiria duas vezes).
  Sucesso só se a foto bate e o saldo não mudou.

**`syncGastos`** (`deletadoEm == null`, dia e viagem vivos, `deveTentar`; gasto cujo dia ainda não tem `backendId` espera):
- com `backendId` → `putGasto`; sem → `postGasto` (resposta sem `id` é falha).
- 404 com `request_id`: no `postGasto` descarta (§4.5); no `putGasto` de gasto com `backendId` vira `failed` com
  `ERRO_GASTO_NAO_ENCONTRADO` ("Não foi possível enviar o gasto. Vamos tentar de novo."). O 404 pode ser do dia de destino ou do
  próprio gasto; a leitura completa da viagem é a confirmação (§8.12).
- resposta: grava sempre `backendId`, `comprovanteUrl` e copia o Open Finance; depois `concluirGasto`: se mudou → "mudou durante o
  envio"; senão, se **não** há comprovante a mexer (`comprovanteParaRemover` ou bytes cifrados), sucesso; se há, deixa para o
  `syncComprovantes`.

**`syncComprovantes`**: fase 5 (ver §4.6).

**`syncDeletions`** (itens com `deletadoEm != null` e `syncStatus != synced`):
1. gastos (dia e viagem não apagados): `deleteGasto`; 404 com `request_id` conta como sucesso;
2. dias (viagem não apagada): `deleteDia`;
3. viagens: `deleteCiclo`;
4. **encerramento da cascata**: dia apagado cuja viagem já está `synced` e apagada conclui sem `DELETE` próprio; depois o mesmo
   para gastos cujo dia ou viagem concluiu. (O servidor apaga em cascata; sem isso, encurtar uma viagem com 100 gastos faria
   mais de 100 pedidos e bateria no 429.) Se o `DELETE` do pai falhou, os filhos ficam e saem junto na próxima vez.

Filho de pai apagado (`deletadoEm != null`) **não é enviado e não conta como pendente** (T8): vale para `syncDias`, `syncGastos`,
`syncComprovantes`, `contarPendentes` e para as exclusões do próprio filho.

### 4.4 Esperas, falhas e backoff

- `deveTentar(item)`: `forcar` ou `proximaTentativaEm == null` ou `proximaTentativaEm <= agora`.
- **Falha** (`marcarFalha`): `tentativas += 1`, `proximaTentativaEm = agora + 60 s × min(2^tentativas, 60)`
  (1ª falha: 120 s; 2ª: 240 s; teto: 3600 s), `syncStatus = failed`, `syncError` com a mensagem. O iOS usa `Date()` aqui e
  `agora` nos outros pontos; no Android usar o `Clock` injetado nos dois (os testes precisam).
- A mensagem nunca é o texto cru da exceção: erro de transporte (`IOException`) vira "Sem conexão com o servidor. O app
  tenta de novo sozinho."; `APIError` com `message` não vazia mantém a própria mensagem; qualquer outro erro vira
  "Não foi possível enviar. O app tenta de novo sozinho." As duas frases são constantes da `PoliticaDeReenvio`,
  iguais às do iPhone.
- **Sucesso** (`marcarSucesso`): `tentativas = 0`, `proximaTentativaEm = null`, `synced`, `syncError = null`.
- **Mudou durante o envio**: como o sucesso, mas `pending`, e liga `mudouDuranteEnvio`.
- **Espera por limite** (429 por minuto): `pending`, `proximaTentativaEm = agora + 60 s`, `syncError = null`, **sem** `tentativas`;
  liga `limiteAtingido`: as etapas seguintes e as passadas restantes não chamam a API (vale também com `forcar`).
  O 429 `daily_ai_limit` e qualquer `NSError` com código 429 que não seja desse tipo seguem como falha comum.
- **Espera por assinatura** (403 `subscription_required` no `postCiclo`): `pending`, `proximaTentativaEm = null`,
  `syncError = "Assinatura necessária para enviar esta viagem"`, **sem** `mudouDuranteEnvio`; a viagem entra no conjunto
  `aguardandoAssinatura` (um POST por viagem por `sync`); dias e gastos dela esperam (só sobem com o `backendId`). Depois da
  compra, `sync(forcar = true)` sobe tudo na mesma chamada. Esse 403 **não** renova token nem desloga.
- Texto fixo `erroApagadoEmOutroAparelho = "O dia ou a viagem foi apagado em outro aparelho"` e `erroNotaNaoAbre = "Nota não abre com a chave atual"`
  são identificadores; guardar como constantes com os mesmos textos (a tela da fase 4 usa).

### 4.5 Apagado em outro aparelho (decisão do usuário, 12/11: descartar)

404 (com `request_id`) no `putCiclo`, no `postDiasLote` ou no `postGasto`: o item é **apagado do aparelho**, sem outra requisição
e sem mover para outro dia. Na viagem, a cascata leva os dias e os gastos (não há total a acertar). No dia ou no gasto, isso
desconta do `gastoTotal` da viagem: o valor do gasto (só se o gasto **não** tinha `deletadoEm`, que já saiu do total), ou a soma
dos gastos vivos do dia (os já apagados já tinham saído). No `putGasto` o 404 sozinho **não**
descarta: ele pode ser do dia de destino, com o gasto ainda vivo no dia antigo. O gasto fica `failed` com o marcador
`ERRO_GASTO_NAO_ENCONTRADO`; quando a leitura completa da viagem não o traz em nenhum dia, ele sai do aparelho com o mesmo
desconto — desde que na transação ainda esteja `failed` com o mesmo marcador. Se vier na lista, nunca sai. No início de todo `sync`,
`descartarAntigosApagadosEmOutroAparelho` descarta (gastos primeiro, salvando, depois dias) o que ficou marcado com o texto antigo.

### 4.6 Sem `backendId` e apagado (T7)

Item apagado no aparelho **sem `backendId`**: o POST pode ter sido processado com a resposta perdida. Regra única
`podeTerSidoCriadoNoServidor`: `tentativas > 0` **ou** `syncStatus == failed` **ou** `syncError != null`, **exceto** quando o erro é
o de "apagado em outro aparelho" ou o de "assinatura necessária" (nesses o servidor sabidamente não tem o item).
- Não pode ter sido criado: conclui só no aparelho, **sem requisição**.
- Pode: repete o POST idempotente com o **mesmo `client_id`** (gasto: `postGasto` com o `dia_id` real; dia: `postDiasLote` com 1 dia;
  viagem: `postCiclo`) só para descobrir o `backendId`, e então manda o `DELETE`. Resultado do POST: encontrado (id) / não existe
  (404 ou 403 de assinatura) / espera por limite / falhou (backoff) / usuário trocou.
- O pedido é montado pela mesma função do envio normal (`pedidoDeCriacao` da viagem e do gasto), para os dois serem idênticos e
  o `client_id` deduplicar sempre. No dia, o id vem do item da resposta com o `client_id` do dia, nunca da posição (com o id de
  outro dia, o `DELETE` apagaria o dia errado); resposta sem esse `client_id` é "falhou", sem gravar id.
- Limite conhecido, igual ao iOS: apagar **enquanto** o primeiro POST está no ar (`tentativas == 0`) apaga só local e pode deixar o item no servidor.

### 4.7 Troca de conta no meio do envio

`mesmoUsuario()` é chamado **antes** de cada chamada à API e **depois** de cada `await` dela (com sucesso ou erro): se o usuário
logado deixou de ser o `userIdDoSync`, liga `usuarioTrocou`, o engine sai **sem marcar nada** (nem falha, nem sucesso, nem
descarte; vale também para um 404 que chegou depois da troca) e as passadas restantes não rodam. O item sobe quando o dono
entrar de novo. O pedido que já estava em voo não tem volta. Todos os filtros usam `userId` (R: nunca enviar dados de uma conta com o login de outra).

### 4.8 Comprovante (fase 5, mas o encaixe nasce aqui)

Interface `EnvioDeComprovante` com uma implementação vazia ("nada a enviar") na fase 3, para o engine já ter o passo
`syncComprovantes` na ordem certa. A fase 5 implementa com `ComprovanteCrypto` e leva consigo, **do iOS**, estas regras:
ramo 1 nota que abre → upload; ramo 2 remoção pendente → `DELETE` (não precisa da chave, vem antes dos ramos de "não abre");
ramo 3 bytes que a chave atual não abre → `erroNotaNaoAbre` + backoff, bytes ficam (tela oferece "Descartar nota");
só limpa o comprovante local se ele ainda é o que foi enviado (anexo novo durante o upload fica para a próxima passada).
Sem o ramo "chave indisponível" (iPhone trancado não existe no Android).

### 4.9 `contarPendentes(userId)`

`viagens (synced != , deletadoEm == null, userId) + dias + gastos`, onde dia e gasto só contam se a viagem (e, no gasto, o dia)
do mesmo `userId` **não** têm `deletadoEm`. Alimenta a faixa "N alterações aguardando envio". Não chama a rede.

### 4.10 Divergências propositais do iOS (decididas na revisão da 3b, 07/12)

1. **POST de viagem sem `id` na resposta:** falha comum com backoff (a frase genérica de envio no `syncError`), igual ao
   gasto. O iOS grava `synced` com `backendId` nulo, e os dias da viagem nunca sobem, sem aviso.
2. **Gasto com nota guardada:** enquanto a nota não sobe (fase 5), o gasto fica `pending`, sem erro e sem backoff, e é
   enviado no máximo uma vez por `sync` (as passadas seguintes não repetem o PUT). Vale também para o gasto que estava `failed`:
   quando o envio dele dá certo, volta a `pending` com 0 tentativas.
3. **Troca de conta no meio das exclusões:** o motor relê `usuarioAtual` antes do encerramento da cascata e, se mudou,
   sai sem escrever. O iOS encerra mesmo assim; aqui a cascata é refeita no próximo sync da conta certa.

## 5. `SyncManager` (gatilhos e fila de pedidos)

Singleton de aplicação com `StateFlow<Boolean> isSyncing` e `StateFlow<Int> pendentesRestantes`. Recebe `estaConectado: () -> Boolean`
(testes) e o `AuthService`.

- `sync(forcar = false)`:
  1. sem engine configurado: registra e sai;
  2. **se já está rodando** (T9): guarda `pedidoPendente = true` e `forcarPendente |= forcar` e sai; quem está rodando repete no fim;
  3. sem conexão: não roda etapa nem chama a API; publica `pendentesRestantes = contagem local` (0 se não há usuário);
  4. sem usuário logado: sai;
  5. laço `repeat while pedidoPendente`: a cada volta usa o usuário logado **agora**; sem ninguém logado zera os pedidos e para
     (pedidos guardados de uma conta não rodam com o login de outra); o `forcar` da volta seguinte vem do que foi pedido
     **durante esta** volta (OU), nunca lido no início; depois da volta, se o logado mudou, recalcula os pendentes do logado agora.
- **Gatilhos** (os mesmos do iOS): `configure` ao abrir o app com banco pronto e conexão (`forcar = true`); a rede **voltar**
  (transição desconectado → conectado, via `ConnectivityManager.NetworkCallback`; `forcar = true`); puxar para atualizar (`forcar = true`,
  fase 4); e depois de cada edição local (sem forçar, para respeitar o backoff).
- Sync em segundo plano com o app fechado (WorkManager) **não entra**: o iOS também só sincroniza com o app aberto. Ver pergunta 1 do §9.
- `limparDadosMortos(agora)` (ao abrir o app): apaga do banco viagens, dias e gastos com `deletadoEm` mais velho que **7 dias** e
  `syncStatus == synced`. Item apagado e **não enviado** nunca é limpo, por mais velho que seja. Viagem apagada leva dias e gastos
  (cascata); dia apagado leva os gastos dele.

## 6. Leitura do servidor (o "refresh") e reconciliação

Fica em `RepositorioViagens` (o `CiclosViewModel` do iOS, só a parte de dados; a tela é da fase 4). É onde moram os riscos R1, R5
e R6, e é por isso que a fase 3 não termina sem ela.

- `salvarOuAtualizarCiclo/Dia/Gasto(resposta)`: casa o registro local por `backendId` e, se não achar, por **`clientId`** (gasto
  também, desde T6; prefere o registro vivo). Se o registro local **tem alteração local**
  (`syncStatus != synced` **ou** `deletadoEm != null`, `temAlteracaoLocal`): **não copia campo nenhum e não muda o status**; só
  preenche o que falta (`backendId`, `clientId`) para o casamento; item com exclusão pendente nunca revive. Se está `synced`, é atualizado.
- Dia apagado antes de receber o `backendId` também é achado por `clientId` (não volta como dia novo).
- Dedup (T6): `absorverDuplicatasDeGasto` (mesmo `backendId`, registros locais diferentes): fica o que tem comprovante local
  ainda não enviado; senão o de `criadoEm` menor; a edição pendente e a exclusão pendente vencem; a nota é herdada conforme os
  testes de `GastoDuplicadoTests`. Chamado ao carregar os dias, nos dois ramos de `salvarOuAtualizarDia`.
- Exclusões que vieram do servidor (T5), **só com a lista completa** (nunca em página parcial, falha, cancelamento ou offline):
  - gasto local `synced`, com `backendId`, sem `deletadoEm`, que não veio em **nenhum** dia da lista, sai do aparelho (gasto movido de dia fica);
  - dia ausente sai **só se todos os gastos dele também saem**;
  - viagem `synced` com `backendId` ausente da lista completa sai, **mas não** se ela ou algum dia/gasto dela tem alteração local;
  - nunca remove `pending`/`failed` nem com `deletadoEm`;
  - a lista de viagens é lida **acumulando as páginas desde a primeira**, e a página seguinte pede `antes_de` = menor `backendId` da
    anterior com `skip = 0` (ciclo apagado entre duas páginas não desloca a lista). Só apaga na última página (menor que o `limit`) e
    só se nenhuma foi pulada; falha, cancelamento ou offline invalidam a leitura; viagem sincronizada durante a leitura fica.
- `gastoTotal` da viagem segue `receberGastoTotalDoServidor` (§4.3).
- `abrirViagem` com falha na leitura dos dias **não apaga nada**; com dias locais o erro é engolido (offline-first); sem
  **nenhum** dia local (a tela ficaria vazia e muda), sobe `ErroLeituraDaViagem` — a frase de rede das telas. Sem rede vale o mesmo.
- `atualizar` sem `forcar` confere `hasLoadedOnce` de novo **dentro** da trava: duas chamadas juntas leem uma vez só.
- Offline o `carregarMaisViagens` não perde o cursor: `temMaisPaginas` fica como estava e a página é pedida quando a rede volta.

Também fazem parte do repositório as escritas locais do usuário (criar/editar/apagar viagem, dia e gasto), com as regras que o
sync assume: toda edição põe `pending`, limpa `syncError`/`proximaTentativaEm` e atualiza `atualizadoEm`; apagar viagem **não**
marca os filhos (o servidor apaga em cascata); encurtar o período marca `deletadoEm` nos dias que saem; apagar viagem sem
`backendId` e **nunca** enviada sai na hora do aparelho (T7); sem espaço e sem internet a escrita é recusada (`SemEspacoSemInternetTests`).

## 7. Divisão em tarefas [Devin]

Cada uma é um PR; nenhuma é paralela (todas dependem da anterior na `main`). Todas terminam com
`./gradlew testDebugUnitTest assembleDebug lintDebug`.

1. **3a, banco Room** (complexa: o schema é difícil de corrigir depois): §2 inteiro, conversores, DAOs, `BancoLocal` com falta de
   espaço e quarentena, `app/schemas/1.json` no Git, `apagarDadosLocais(userId)` passando a apagar o banco. Testes: §8.1 e §8.2.
2. **3b, motor de envio** (complexa): `SyncApi` + `FakeSyncApi` (resposta que espera um `CompletableDeferred`, falha sob comando,
   `Clock` e `usuarioAtual` falsos), `SyncEngine` completo **sem** o ramo do comprovante (§4.8), exceto a interface. Testes: §8.3 a §8.8.
3. **3c, gatilhos e limpeza** (simples): `SyncManager`, `NetworkCallback`, `limparDadosMortos`, faixa de pendentes como `StateFlow`. Testes: §8.9, §8.10.
4. **3d, leitura do servidor e escritas locais** (complexa): §6. Testes: §8.11 a §8.13.

A 3a só precisa da 2c na `main`; as seguintes, da anterior.

## 8. Casos de teste (iguais aos do iOS)

Testes de unidade com Room em memória (Robolectric, o que a fase 2 já usar; confirmar), `FakeSyncApi` e `Clock`/`usuarioAtual`
falsos. Os nomes entre parênteses são os `@Test` do iOS de onde o caso vem (em `SoftSpendTests/`): nomear o teste Kotlin de
forma equivalente. **Cada caso abaixo é obrigatório**; o Devin pode acrescentar, não cortar.

### 8.1 Banco e migração (`MigracaoV2Tests`, `FaltaDeEspacoBancoTests`, `QuarentenaArquivoTests`)
- banco novo abre na versão atual (3); a versão 1 migra para a 2 passando `dia.data` para a meia-noite UTC e a 2 para a 3
  passando `dia.data` para o texto `"yyyy-MM-dd"`, sem mudar o dia que a pessoa vê (`bancoV1AbreNaVersaoAtualComODiaCerto`,
  `migracaoDoDiaEmUtcEIdempotente`, `bancoV2AbreNaV3ComODiaEmTexto`, `migracaoDoDiaEmTextoRecusaComChavesEstrangeirasLigadas`
  e o `MigracaoTest` instrumentado); entidades têm os nomes de tabela esperados; exclusão em cascata: apagar `ciclo` apaga dias e gastos;
- decimais fazem ida e volta sem perder casas (`0.1 + 0.2` fica `0.3`, `1.10` volta `1.10`), datas em UTC;
- mudança futura: teste de `Migration` de exemplo com o schema exportado (o mesmo padrão do `bancoV1AbreNoV2SemPerderPendentes`);
- erro de abertura por espaço (`SQLiteFullException`, `ENOSPC` direto e via `cause`) → em memória, arquivos intocados (`arquivoSemEspaco`, `sqliteCheio`, `enospc`, `espacoEmErroSubjacente`);
- outro erro → arquivos movidos para a quarentena (`bancoIncompativelMoveParaQuarentena`, `erroQualquerMoveParaQuarentena`);
- em memória: as portas de gravação recusam antes de perder dado (`ErroSemEspaco` no `RepositorioViagens`,
  `ErroCompraSemViagem.SemEspaco` no `ViagemDoDia`);
- quarentena: mesmo carimbo gera dois nomes (`mesmoCarimboGeraDoisNomesDiferentes`), poda fica nas 5 mais novas (`podaMantemSoOsCincoMaisNovos`, `podaSemExcessoNaoApagaNada`), carimbo em UTC (`carimboEhUtcIndependenteDoFusoDoAparelho`), carimbos crescentes ordenam pelo nome (`carimbosDeDatasCrescentesOrdenamPeloNome`).

### 8.2 Apagar dados locais (`ApagarDadosLocaisTests`)
- `apagarDadosLocais(userId)` apaga viagens, dias e gastos **só** do usuário e não toca os de outro `userId`;
- com o banco aberto só em memória (`semEspacoNoDisco`), apaga `softspend.db`, `-wal` e `-shm` sem tocar outros arquivos (`bancoSoEmMemoriaApagaOsArquivosDoBancoNoDisco`);
- apaga também as quarentenas — `filesDir/softspend-backup-*` e `noBackupFilesDir/compras-aguardando-viagem.json.corrompido-*`
  (misturam usuários; `apagaAQuarentenaDoBancoEOsCorrompidosDaFila`) — e a falha das notas, da fila ou dessas cópias sobe no
  fim, como a do banco (`falhaDasNotasChegaAoFim`, `falhaDaFilaChegaAoFim`).

### 8.3 Cascata e passadas (`SyncActorTests`)
- viagem, dia e gasto sobem em cascata numa chamada (`cicloDiaEGastoSobemEmCascata`);
- falha na viagem segura os filhos (`falhaNoCicloSeguraOsFilhos`);
- resposta atrasada segura o `sync` até liberar (`respostaAtrasadaSeguraOSyncAteLiberar`);
- sem mudança não há passada extra (`semMudancaNaoHaPassadaExtra`).

### 8.4 Mudança durante o envio (`MudancaDuranteEnvioTests`, `DiasEmLoteTests`, `EdicaoCicloSyncTests`)
- editar durante o POST sobe o valor novo (`editarDuranteOPostSobeOValorNovo`); durante o PUT (`editarDuranteOPutSobeOValorNovo`);
- apagar durante o POST apaga no servidor (`apagarDuranteOPostApagaNoServidor`);
- anexar comprovante novo durante o upload sobe o novo (`anexarComprovanteNovoDuranteOUploadSobeONovo`): **vai para a fase 5**;
- editar a viagem durante o PUT sobe o valor novo (`editarCicloDuranteOPutSobeOValorNovo`);
- dez dias sobem num pedido só (`dezDiasSobemNumPedidoSo`); 70 dias, em dois lotes (`setentaDiasSobemEmDoisLotes`); o lote manda a data local de cada dia (`loteEnviaDataLocalDeCadaDia`); dia com hora fora da meia-noite sobe num envio só (`diaComHoraForaDaMeiaNoiteSobeNumEnvioSo`);
- saldo ou dia editado durante o envio fica `pending` (`saldoEditadoDuranteOEnvioFicaPending`, `diaEditadoDuranteOEnvioFicaPending`);
- dia ausente da resposta falha sozinho (`diaAusenteDaRespostaFalhaSozinho`); erro genérico falha o lote inteiro (`erroGenericoFalhaOLoteInteiro`); 404 descarta os dias do lote (`erro404DescartaOsDiasDoLote`);
- editar só o título não chama o lote nem apaga dia ou gasto (`editarSoOTituloNaoApagaDiaNemGasto`); estender o período sobe os dias novos (`estenderPeriodoSobeOsDiasNovos`); reduzir apaga só os removidos, por `DELETE` (`reduzirPeriodoApagaSoOsRemovidosPorDelete`);
- **teste novo (não existe no iOS):** nenhuma chamada de `PUT .../dias/lote` em nenhum cenário (a `FakeSyncApi` nem expõe esse método).

### 8.5 Apagar em cascata e filhos de pai apagado (`ApagarEmCascataTests`, `CicloApagadoSyncTests`)
- dia apagado não manda `DELETE` dos gastos (`diaApagadoNaoMandaDeleteDosGastos`);
- falha no `DELETE` do dia segura os gastos até concluir (`falhaNoDeleteDoDiaSeguraOsGastosAteConcluir`);
- gasto apagado com dia vivo manda `DELETE` próprio (`gastoApagadoComDiaVivoMandaDeleteProprio`);
- viagem apagada manda só o `DELETE` da viagem (`viagemApagadaMandaSoODeleteDaViagem`);
- `DELETE` do dia com 404 da API conclui dia e gastos (`deleteDoDiaCom404DaApiConcluiDiaEGastos`); com 404 **sem** `request_id` falha e segura os gastos (`deleteDoDiaCom404SemRequestIdFalhaESeguraGastos`);
- apagar viagem não sobe filhos pendentes e `contarPendentes == 0` (`apagarCicloNaoSobeFilhosPendentes`); gasto pendente em dia apagado não sobe (`gastoPendenteEmDiaApagadoNaoSobe`).

### 8.6 404, 429 e 403 (`FalhaFinal404Tests`, `LimitePorMinutoTests`, `AssinaturaSyncTests`)
- PUT de viagem com 404 descarta viagem, dias e gastos (`putCiclo404DescartaViagemDiasEGastos`); POST de gasto com 404 descarta o gasto e desconta do total (`postGasto404DescartaGasto`); PUT de gasto com 404 grava o marcador de não encontrado (`putGasto404GravaMarcadorDeNaoEncontrado`), inclusive quando o dia de destino foi apagado (`putParaDiaApagadoNoServidorNaoDescartaOGasto`) ou o próprio gasto sumiu (`putGasto404ComGastoApagadoViraFalhaComMarcador`); editar durante o envio com 404 mantém a última edição (`editarDuranteOEnvio404MantemAUltimaEdicao`); POST de dia com 404 descarta dia e gastos (`postDia404DescartaDiaEGastos`);
- itens antigos com o texto de "apagado em outro aparelho" são descartados no começo do `sync` (`itensAntigosComFalhaFinalSaoDescartados`);
- 500 segue com backoff (`erro500SegueComBackoff`); rota inexistente (404 sem `request_id`) não descarta nem apaga (`putCicloRotaInexistenteNaoDescarta`, `postGastoRotaInexistenteNaoDescarta`, `postDiasLoteRotaInexistenteNaoDescarta`, `deleteGastoRotaInexistenteNaoApaga`);
- 429 por minuto: gasto fica `pending` sem erro (`gastoRecusadoFicaPendingSemErro`); depois de 1 minuto sobe tudo (`depoisDeUmMinutoSobeTudo`); antes de 1 minuto não tenta (`antesDeUmMinutoNaoTentaDeNovo`); freia todas as etapas mesmo com `forcar` (`limiteNaViagemParaTodasAsEtapasMesmoForcado`); `daily_ai_limit`, 429 de outro tipo e 500 continuam falha (`limiteDiarioIAContinuaFalha`, `nsErrorComStatusCode429ContinuaFalha`, `erroQuinhentosContinuaFalha`); o mesmo para edição de viagem, exclusão e recuperação de id (`edicaoDaViagemRecusadaFicaPendingSemErro`, `exclusaoRecusadaFicaPendingSemErro`, `recuperacaoDeIdRecusadaFicaPendingSemErro`); comprovante (`comprovanteRecusadoFicaPendingSemErro`) vai para a fase 5;
- 403 `subscription_required`: viagem nova fica `pending` sem backoff (`viagemNovaCom403FicaPendenteSemBackoff`); dias e gastos dela não sobem (`diasEGastosDaViagemBloqueadaNaoSaoEnviados`); um só `postCiclo` por `sync` (`soUmPostCicloPorSync`); não reenvia nas passadas seguintes (`viagemBloqueadaNaoReenviaNasPassadasSeguintes`); depois da compra tudo sobe na mesma chamada (`depoisDaCompraTudoSobeNaMesmaChamada`); outro 403 vai para falha com backoff (`outro403VaiParaFalhaComBackoff`); não renova token nem desloga (`assinaturaNaoRenovaTokenNemDesloga`); apagar viagem bloqueada não faz requisição (`apagarViagemBloqueadaNaoFazRequisicao`); o marcador tira do "talvez no servidor" (`marcadorTiraDoTalvezNoServidorMesmoComTentativas`); recuperação de id com 403 conta como "não existe" (`recuperacaoDoIdCom403ContaComoNaoExiste`); edição de viagem existente segue normal (`edicaoDeViagemExistenteSegueNormal`); o gasto da viagem bloqueada mostra "assinatura necessária" (`gastoDaViagemBloqueadaMostraAssinaturaNecessaria`).

### 8.7 Apagar sem `backendId` (`ApagarSemBackendIdTests`)
- viagem, gasto e dia com resposta perdida saem do servidor (`viagemComRespostaPerdidaSaiDoServidor`, `gastoComRespostaPerdidaSaiDoServidor`, `diaRemovidoNaEdicaoComRespostaPerdidaSaiDoServidor`);
- recuperação que falha tenta de novo (`recuperacaoQueFalhaTentaDeNovo`);
- viagem e gasto nunca enviados não geram requisição (`viagemNuncaEnviadaNaoGeraRequisicao`, `gastoNuncaEnviadoNaoGeraRequisicao`);
- a regra do "talvez no servidor" (`regraDoTalvezNoServidor`): tabela de verdade de `tentativas`, `failed`, `syncError` e as duas exceções.

### 8.8 Troca de conta (`TrocaDeContaSyncTests`)
- troca durante o POST da viagem: não envia mais nada (`trocaDuranteOPostDaViagemNaoEnviaMaisNada`); quando o dono volta tudo sobe sem duplicar (`quandoODonoVoltaTudoSobeSemDuplicar`);
- logout durante o envio para tudo (`logoutDuranteOEnvioParaTudo`); outra conta já logada não chama a API (`outraContaJaLogadaNaoChamaAAPI`);
- 404 do POST depois da troca não descarta o gasto (`notFoundDepoisDaTrocaNaoDescartaOGasto`); sem troca o POST com 404 descarta (`notFoundSemTrocaDescartaComoHoje`);
- troca durante o `DELETE` não marca sucesso (`trocaDuranteODeleteNaoMarcaSucesso`); sem troca o envio é igual ao de hoje (`semTrocaOEnvioEIgualAoDeHoje`);
- logout no meio não roda a volta guardada do `SyncManager` (`logoutNoMeioNaoRodaAVoltaGuardada`).

### 8.9 `SyncManager` (`SyncManagerPedidoTests`)
- pedido durante o `sync` roda mais uma vez, e o gasto em backoff só sobe na volta lembrada e forçada (`pedidoDuranteOSyncRodaMaisUmaVez`);
- offline publica os pendentes sem chamar a API (`offlinePublicaOsPendentesSemChamarAAPI`); offline sem pendentes e sem usuário publica 0 (`offlineSemPendentesPublicaZero`, `offlineSemUsuarioPublicaZero`);
- online sobe tudo e zera os pendentes (`onlineSobeTudoEZeraOsPendentes`);
- a rede voltar (desconectado → conectado) dispara `sync(forcar = true)`; conectado → conectado não.

### 8.10 Limpeza (`LimparDadosMortosTests`)
- gasto apagado há mais de 7 dias sai; há menos de 7 fica; apagado e **não enviado** fica por mais velho que seja; gasto vivo sincronizado fica; viagem apagada sai com dias e gastos; dia apagado de viagem viva sai com os gastos dele (`gastoApagadoHaMaisDeSeteDiasSai`, `gastoApagadoHaMenosDeSeteDiasFica`, `gastoApagadoNaoEnviadoFicaPorMaisVelhoQueSeja`, `gastoVivoSincronizadoFica`, `viagemApagadaSaiComDiasEGastos`, `diaApagadoNumaViagemVivaSaiComOsGastosDele`).

### 8.11 Refresh e pendentes (`RefreshPendenteTests`, `GastoDuplicadoTests`)
- edição pendente de gasto sobrevive ao refresh e depois sobe (`edicaoDeGastoPendenteSobreviveAoRefreshEDepoisSobe`); o mesmo para viagem; exclusão pendente de gasto, dia e viagem sobrevive e o sync a envia; dia apagado sem `backendId` não revive e recebe o id; viagem pendente sem `backendId` só recebe o id; registro `synced` continua sendo atualizado;
- refresh durante POST em voo não duplica o gasto (`refreshComPostEmVooNaoDuplicaGasto`); duplicata existente é absorvida e sobra um só (`duplicataExistenteEhAbsorvidaESobraUmSo`); duplicata com edição pendente fica a editada; com exclusão pendente fica a apagada; herda a nota da outra (com o mime); com remoção pendente não herda; sem comprovante fica a mais antiga (casos de `GastoDuplicadoTests`; os de nota/comprovante entram na fase 5).

### 8.12 Exclusão no servidor (`ExclusaoNoServidorTests`)
- gasto apagado no servidor some; com alteração local é preservado; gasto `failed` pelo 404 do PUT ausente da lista completa sai e desconta do total (`gastoComFalhaDeNaoEncontradoAusenteSaiEDescontaDoTotal`), presente na lista fica (`gastoComFalhaDeNaoEncontradoQueVeioNaListaFica`), com outro erro fica (`gastoComOutraFalhaAusenteFica`), editado de novo durante a leitura fica (`gastoEditadoDeNovoDuranteALeituraFica`); lista de dias incompleta não apaga; falha na busca não apaga; gasto movido de dia fica; dia apagado no servidor sai com os gastos;
- viagem apagada no servidor some; com alteração local é preservada; lista incompleta não apaga; página sem leitura iniciada não apaga; some depois de várias páginas; a página seguinte usa `antes_de`; viagem sincronizada durante a leitura fica; a próxima página pede o menor id da anterior; offline não chama a rede; conectado chama a página seguinte.

### 8.13 Totais e escrita local (`TotalDaViagemTests`, `SemEspacoSemInternetTests`, `LancamentoGastoTests`, `EncurtarViagemTests`, `CiclosViewModelTests`)
- `gastoTotal` do servidor só entra sem alteração local na viagem; o POST da viagem não zera o total local;
- sem espaço e sem internet recusa criar/editar gasto e viagem; com espaço ou com internet grava (matriz de `SemEspacoSemInternetTests`, menos o anexo de nota, que é da fase 5);
- encurtar a viagem marca os dias que saem; lançar gasto atualiza saldo do dia e total da viagem de forma atômica;
- limite de título de 100 caracteres só no corpo (`LimiteTituloTests`).

## 9. Perguntas em aberto (não bloqueiam o início da 3a)

1. **Enviar com o app fechado (WorkManager)?** O iOS não faz; o Android poderia. Recomendação: não na fase 3 (paridade), e decidir depois se vale (decisão de produto, do usuário).
2. **`moeda`, `moedaOriginal`, `valorOriginal`, `cotacao` não vão nas requisições do iOS hoje** (`CicloCreateRequest` e `GastoCreateRequest` não têm esses campos). O Android guarda as colunas e **não** as envia, igual. Se o servidor já tiver esses campos, é preciso uma tarefa para o iOS e o Android juntos; ver `SoftSpend — Outra moeda (plano)`. Pergunta para o Claude no começo da fase 9, não para a 3. **Resolvida em 14/12:** os quatro campos vão e voltam, como no PR #304 do iOS (docs/paridade-android.md §6.4).
3. **Teste de migração com Robolectric ou instrumentado?** `MigrationTestHelper` pode exigir teste instrumentado, que o job do GitHub (`testDebugUnitTest`) não roda. O Devin escolhe o que rodar no PC e descreve no PR; se só der instrumentado, o teste fica escrito, rodado no PC e anotado no PR.
4. **Divergências do Swift que o Devin achar:** parar, descrever no PR e perguntar; não "consertar" o comportamento do iOS no Android (a regra de ouro do topo).
