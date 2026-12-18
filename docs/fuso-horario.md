# Fuso horário: de que fuso é o "dia" de uma viagem

Especificação escrita em 08/12/2026, lendo `MainView.swift`, `DiaDoCalendario.swift` e `docs/data-do-dia.md` do iOS e,
no Android, `RelogioDoDia.kt`, `InicioViewModel.kt`, `RepositorioViagens.kt`, `DiaDoCalendario.kt`, `DiaSoftexDTO.kt`,
`ResumoViagem.kt` e `SoftSpendDaos.kt`. **Nenhum código foi alterado nesta etapa.** Onde este texto e o Swift divergirem,
a divergência está marcada (§3) e vai para o usuário; o Devin não decide.

## 1. O defeito, com precisão

Hoje o fuso do celular é lido **uma vez** e guardado:

- `RelogioDoDia(fuso = ZoneId.systemDefault())` guarda o fuso na criação do objeto (singleton do app). `atualizar()` roda no
  `ON_RESUME` e no broadcast `ACTION_TIMEZONE_CHANGED`, mas relê o relógio **com o fuso antigo**. O "hoje" não muda com a
  viagem para outro fuso.
- `InicioViewModel(fuso = ZoneId.systemDefault())` e `RepositorioViagens(fuso = ZoneId.systemDefault())` também guardam o fuso
  na criação. O `RepositorioViagens` vive o tempo do processo.
- Pior, o `RepositorioViagens` grava o dia da viagem como **meia-noite do fuso do momento** (`atStartOfDay(fuso).toInstant()`)
  e lê de volta com o fuso que tem guardado. O instante não diz em que fuso foi gravado. Ao ler num fuso diferente do da
  gravação, o dia pode cair **no dia anterior**:

| Dia gravado | Instante no Room | Lido em | Dia que a tela mostra |
| --- | --- | --- | --- |
| 21/07 em Paris (UTC+2) | 20/07 22:00Z | São Paulo (UTC−3) | **20/07** (errado) |
| 21/07 em São Paulo | 21/07 03:00Z | Paris | 21/07 (certo) |
| 21/07 em São Paulo | 21/07 03:00Z | Honolulu (UTC−10) | **20/07** (errado) |

Regra do deslocamento: gravar a meia-noite de um fuso e ler em outro com offset **menor** (mais a oeste) volta um dia; mais a
leste não muda a data. Por isso o brasileiro que cria a viagem em casa e viaja para a Europa quase não vê o erro, mas quem cria
a viagem já lá (ou volta para casa com a viagem criada lá) vê. Efeitos: o dia certo some do "Início", o gasto de hoje cai em
outro dia, `editarViagem` acha que dias existentes saíram do intervalo e **apaga o dia e os gastos dele** (l.691), e o
`ViagemDoDia.viagemEDia` manda a compra para a viagem errada.

## 2. Como o iOS resolve (e o que ele não resolve)

- **"Hoje":** `MainView.agora` é um `Date` que vira `.now` ao voltar ao primeiro plano (`scenePhase == .active`) e em
  `NSCalendarDayChanged`. Todas as telas e o `CiclosViewModel` calculam o dia com `Calendar.current` **no momento da conta**,
  nunca com um fuso guardado. Resultado: ao voltar ao app depois de trocar de fuso, o "hoje" já é o do fuso novo. O iOS não ouve
  a troca de fuso (`NSSystemTimeZoneDidChange`), então com o app aberto na tela ele só atualiza na virada do dia ou na volta.
- **Dia da viagem:** `DiaSoftex.data` é a meia-noite local (instante). Ao sincronizar, o iOS manda `data_local`
  (`"yyyy-MM-dd"`) e, ao receber, reconstrói `data` como o início daquele dia **no fuso do aparelho** (`docs/data-do-dia.md`).
  Isso conserta dois aparelhos em fusos diferentes depois de uma sincronização, mas **não** o aparelho que troca de fuso sem
  sincronizar: a linha local continua sendo o instante antigo. O iOS tem a mesma falha de leitura do §1, só menos exposta.
- **O Android já copia o `data_local`** (`DiaDoCalendario`, `DiaSoftexDTO`), mas ainda lê o dia local com um fuso guardado.

## 3. A regra (decisão; revista em 11/12, igual nos dois apps)

Esta seção é a fonte. A revisão de 11/12 trocou a solução da §4 (dia como "meia-noite UTC" num `Instant`) pela correta: o dia
**não é instante em lugar nenhum**. O iOS segue a mesma regra (tarefa própria no repositório do iOS, mesmos vetores da §6).

1. **O dia de uma viagem é uma data de calendário pura** — `LocalDate` no Android, `"yyyy-MM-dd"` no fio e no banco. "21/07"
   é 21/07 em qualquer lugar do mundo. A pessoa digita as datas da viagem; elas nunca se mexem porque o celular mudou de fuso.
   Vale no domínio (`Dia.data`), na entidade (`DiaSoftex.data: LocalDate`) e na gravação (coluna `dia.data` TEXT
   `"yyyy-MM-dd"`, desde a versão 3 do banco). O texto de tamanho fixo mantém `ORDER BY dia.data` e `MIN/MAX(dia.data)` na
   ordem do calendário.
2. **O fuso só aparece para converter um instante de verdade** (a hora de um gasto, o `criadoEm` de uma viagem, o `recebidaEm`
   de uma compra da fila, o "agora" do relógio) na data em que ele caiu: `DiaDoCalendario.diaDoInstante(instante, fuso)`.
   **O fuso é sempre passado por quem chama; nenhum parâmetro tem fuso como valor padrão** (nem `ZoneId.systemDefault()`, nem
   `LocalDate.now()`).
3. **O fuso de quem chama é o do celular no instante da conta**: `fusoDoCelular()` (`services/RelogioDoDia.kt`), o único lugar
   do app que lê `ZoneId.systemDefault()`. O `RelogioDoDia` recebe essa função e a lê a cada conta (`fusoAgora()`); os
   ViewModels usam a do relógio. O fuso nunca é guardado em campo. Igual ao iOS (`Calendar.current` lido na hora).
4. **Fio (servidor e iPhone):** o app manda `data_local` = `"yyyy-MM-dd"` do dia e `data` = `…T00:00:00Z` da mesma data
   (`DiaDoCalendario.instanteNoFio`). O servidor novo usa `data_local`; o antigo, que só lê `data`, lê 00:00Z como o mesmo dia.
5. **Dia que chega sem `data_local`** (servidor antigo): `DiaDoCalendario.diaDeCalendario` sobre o instante (heurística de
   `docs/data-do-dia.md` §4 do iOS): hora UTC ≥ 11 → dia UTC + 1; senão, o dia UTC. Serve para a meia-noite de qualquer fuso.
6. **Sync:** a data que volta do servidor é comparada como data de calendário; servidor antigo que devolve outra meia-noite do
   mesmo dia não marca o dia como alterado nem faz reenviar.

O fuso que ainda aparece em assinatura (sempre obrigatório): `horaCurta` e `comoLocalDate` (hora/data de um instante),
`PainelHoje.situacao` e `RegistroRapido.registrar` (o "hoje" de um instante), e `intervaloViagem`/`cicloDoInicio`/
`gruposViagens`/`ViagemDoDia.viagemEDia`/`PainelHojeApp` (só para escolher o ano do `periodo` "dd/MM - dd/MM" de viagem
sem dias, a partir do `criadoEm`). `ResumoViagem` e `ComparacaoViagens.comparar` não recebem mais fuso.

Nessa escolha, o `criadoEm` é lido no fuso e viram candidatos os anos dele menos 1, igual e mais 1. Para cada ano,
monta-se a ida (data inválida pula o ano) e a volta (se vier antes da ida, no ano seguinte); fica o ano cuja ida está
mais perto do dia do `criadoEm` e, no empate, o mais novo.

## 4. Tarefa de 08/12 (feita; histórico)

> Substituída pela §3 revista e pelas §5–§6 em 11/12: o `FusoDoDia`, o `instanteDoDia`/`dataDoInstante` e a coluna em
> INTEGER não existem mais. O texto abaixo fica só como registro do que a versão 2 do banco fez.

**Fuso horário: dia da viagem em UTC e "hoje" sem fuso guardado.** Depois do merge do PR #36 e do #45 (já na main); não depende
de outras fases. Arquivos: `services/RelogioDoDia.kt`, `services/DiaDoCalendario.kt`, `services/RepositorioViagens.kt`,
`models/DiaSoftexDTO.kt`, `models/ResumoViagem.kt`, `models/SoftSpendSchema.kt`, `viewmodels/InicioViewModel.kt`,
`app/SoftSpendApp.kt`, `app/ContainerDoApp.kt`.

### 4.1 O que mudar

1. **`RelogioDoDia`:** trocar `fuso: ZoneId` por `fuso: () -> ZoneId = { ZoneId.systemDefault() }`, chamado em cada
   `atualizar()` e na criação (o `Clock` entra só como fonte de instante: `relogio.instant()`). No receiver de
   `ACTION_TIMEZONE_CHANGED`, antes de `atualizar()`, chamar `java.util.TimeZone.setDefault(null)` para o `ZoneId.systemDefault()`
   do processo não devolver o fuso em cache. Conferir no emulador (§4.3) se isso é mesmo necessário e deixar um comentário com o
   resultado.
2. **`InicioViewModel`:** o parâmetro `fuso` vira `() -> ZoneId` lido em `abrirFila()` e em qualquer outro uso. Idem em qualquer
   outro ViewModel ou `View` que receba `fuso: ZoneId` (`ComprasSemViagemView`, `ComparacaoViagens`): receber a função ou ler
   `ZoneId.systemDefault()` na hora; nunca guardar em campo.
3. **Constante `FusoDoDia`** (em `DiaDoCalendario.kt`): `val FusoDoDia: ZoneId = ZoneOffset.UTC`, com comentário apontando para
   este documento. `DiaDoCalendario.texto(...)` e `inicioDoDia(...)` passam a usar `FusoDoDia` como padrão (o parâmetro `fuso`
   continua, para os testes). Acrescentar `fun diaDeCalendario(instante: Instant): LocalDate` com a heurística da §3, item 5.
4. **`RepositorioViagens`:** remover o parâmetro `fuso`; todo `atZone(fuso).toLocalDate()` e `atStartOfDay(fuso).toInstant()`
   **de dia** (l.270, 286, 671, 691, 700, 703) usa `FusoDoDia`. `dataNoAparelho(fuso)` (l.555, 567) vira `dataDoDia()` do
   `DiaSoftexDTO`: `dataLocal` presente → `inicioDoDia(dataLocal, FusoDoDia)`; ausente → `diaDeCalendario(data).atStartOfDay(UTC)`.
   O `intervaloDoPeriodo(ciclo.periodo, ciclo.criadoEm, fuso)` (l.272) lê o ano de um instante real: usar
   `ZoneId.systemDefault()` na hora, não um campo.
5. **`DiaDoCalendario.texto(data)`** no envio (`DiaLoteRequest.de`): usa `FusoDoDia`, então `data_local` é a data do dia e `data` é
   `…T00:00:00Z`.
6. **`ResumoViagem`, `intervaloViagem`, `cicloDoInicio`, `gruposViagens`, `ViagemDoDia.viagemEDia`:** o `fuso` que lê dia (instante
   de `Dia.data`) passa a ser `FusoDoDia`; o que lê `criadoEm` (ano do `periodo`) fica com `ZoneId.systemDefault()` na hora.
   Conferir cada uso (`grep "fuso\|ZoneId"` em `app/src/main`: dezenas de ocorrências) e anotar no PR qual é qual.
7. **Migração do Room 1 → 2** (`SoftSpendSchema.MIGRACOES`, hoje vazio; nunca `fallbackToDestructiveMigration`): para cada linha
   de `dia`, `data = diaDeCalendario(data).atStartOfDay(UTC).toEpochMilli()`. É a mesma heurística (a coluna guarda meia-noite
   local de qualquer fuso), idempotente (00:00Z fica como está) e não precisa saber o fuso antigo. Subir `VERSAO` para 2,
   exportar o esquema (`app/schemas`) e atualizar `docs/sync-android.md` e o comentário de `DiaSoftex.data`.
8. **Dias já enviados:** a próxima sincronização manda `data_local` igual ao de antes (a data não mudou) e `data` novo. Conferir
   no `SyncEngine` se algum lugar compara `data` com o valor do servidor para decidir "alterado" (se sim, comparar por
   `data_local`); o objetivo é a migração **não** marcar todos os dias como pendentes.

### 4.2 Testes (JUnit, sem emulador, com `TimeZone.setDefault` restaurado em `@After`)

Nomes sugeridos; os dias de exemplo usam as datas de 20 a 23/07/2026. Fusos: `America/Sao_Paulo`, `Europe/Paris`,
`Pacific/Auckland`, `Pacific/Honolulu`.

`RelogioDoDiaTest`:
- Relógio fixo em 21/07 01:30Z: com o fuso em São Paulo `hoje` é 20/07; troca o fuso para Paris e `atualizar()` → 21/07; volta
  para São Paulo e `atualizar()` → 20/07 (o defeito: antes ficava 20/07 nos dois).
- O fuso é lido a cada `atualizar()` (um `fuso` que conta quantas vezes foi chamado).
- Troca de fuso que não muda a data (São Paulo → Honolulu, 12:00Z) não emite valor repetido.

`DiaDoFusoTest` (o dia não depende do fuso do celular):
- `criarViagem(ida = 21/07, volta = 23/07)` com o fuso padrão em cada um dos 4 fusos grava os mesmos 3 instantes
  (`2026-07-21T00:00:00Z`, `…22…`, `…23…`) e `observarViagem().dias` devolve `[21, 22, 23]` em **todos** os fusos, também quando
  o fuso muda **depois** de gravar (grava em Paris, lê em São Paulo e em Honolulu).
- `editarViagem` com as mesmas datas depois de trocar o fuso: nenhum dia é marcado como apagado, nenhum gasto é apagado, nenhum
  dia novo é inserido (a falha de hoje: o dia é apagado com os gastos).
- `editarViagem` encurtando (21–22 em vez de 21–23) depois de trocar o fuso apaga só o dia 23.
- `ResumoViagem`/`cicloDoInicio`/`gruposViagens` da viagem 21–23 com `hoje = 22/07` dão o mesmo resultado nos 4 fusos
  (situação "acontecendo", dia 2 de 3).
- `diaDeCalendario`: `00:00Z` → mesmo dia; `03:00Z` (São Paulo) → mesmo dia; `10:00Z` → mesmo dia; `11:00Z` → dia seguinte;
  `22:00Z` (Paris) → dia seguinte; `18:30Z` (Índia) → dia seguinte.

`DiaDoCalendarioTest` (atualizar os existentes):
- `texto` e `inicioDoDia` com o padrão `FusoDoDia` dão o mesmo resultado com o fuso padrão em qualquer um dos 4 fusos.
- Mantêm-se os testes de data inválida (`2026-13-40` → `null`).

`DiaSoftexDTOTest` / `SyncEngine*Test`:
- Resposta com `data_local = "2026-07-21"` e `data = 2026-07-20T22:00:00Z` (viagem criada no iPhone em Paris) → `dataDoDia()` =
  `2026-07-21T00:00:00Z`, igual com o fuso do celular em qualquer um dos 4.
- Resposta **sem** `data_local` e `data = 2026-07-20T22:00:00Z` → 21/07; com `03:00Z` → mesmo dia; com `00:00Z` → mesmo dia.
- `DiaLoteRequest.de` manda `data_local` = a data e `data` = `…T00:00:00Z`, em qualquer fuso.
- Depois da migração, um dia sem alteração não vira `PENDING` (item 8 da §4.1).

`InicioViewModelTest`:
- Compra recebida em 21/07 01:30Z: com o fuso lido na hora em São Paulo o destino é o dia 20; muda a função para Paris e a mesma
  compra vai para o dia 21 (`abrirFila`).

`MigracaoTest` (instrumentado, `MigrationTestHelper`, esquemas em `app/schemas`):
- Versão 1 com 3 dias (`03:00Z` São Paulo, `22:00Z` Paris, `00:00Z`) → versão 2 com `00:00Z` de 21/07, 21/07 e 21/07 de cada um
  conforme o dia; gastos e viagens intactos; rodar a migração duas vezes (abrir a v2 de novo) não muda nada.

### 4.3 Conferência no emulador (o Devin local roda; a Vixyt não tem Gradle nem emulador)

1. Abrir o app com uma viagem 21–23/07 e o relógio do emulador em 21/07 23:30 em São Paulo; trocar o fuso para Paris
   (Configurações → Data e hora) **com o app aberto**: o "Início" passa a mostrar o dia 22 sem sair da tela (depende do broadcast e do
   `TimeZone.setDefault(null)` do item 1 da §4.1).
2. Com o fuso em Paris, criar uma viagem 25–27/07; trocar para São Paulo e para Honolulu: continua 25–27, o "Início" e "Todos os
   gastos" mostram os mesmos dias e nenhum gasto some.
3. Registrar no PR o resultado (ou a captura) das duas conferências.

### 4.4 Pronto quando

`./gradlew testDebugUnitTest assembleDebug lintDebug` passa; os testes da §4.2 existem com esses nomes (ou equivalentes
mapeados no PR); `connectedDebugAndroidTest` passa o `MigracaoTest`; `grep -rn "ZoneId.systemDefault()" app/src/main` só aparece
em parâmetro padrão de função de teste, em `RelogioDoDia` (padrão da lambda) e no ano do `periodo`; nenhuma tela muda de texto.

### 4.5 Cuidados

- Não trocar `Clock`/`fuso` por `LocalDate.now()` solto (a regra da §2.2 de `docs/telas-android.md` continua).
- O widget (9c) e o `PainelHoje` (9b) também leem o "hoje" e `dia.data`: usar o mesmo `RelogioDoDia` e o `FusoDoDia`, nunca um
  fuso próprio. Conferir no PR que o `PainelHoje` gravado antes e depois da troca de fuso traz as mesmas datas dos dias.
- Segurança: nenhum dado novo sai do aparelho; a migração só reescreve o instante dos dias. Nenhum log com data de gasto.

## 5. Migração dos dados gravados (Room 2 → 3)

`MigracaoDiaEmTexto` (`models/SoftSpendSchema.kt`), sem mudar o dia que a pessoa vê:

- Cada `dia.data` (INTEGER, milissegundos) vira `DiaDoCalendario.texto(diaDeCalendario(instante))`. Na versão 2 o valor é a
  meia-noite UTC, que dá o próprio dia; uma meia-noite local que tenha sobrado (03:00Z de São Paulo, 22:00Z de Paris) também cai
  no dia certo.
- O SQLite não troca o tipo de coluna: a tabela `dia` é refeita (cria `dia_novo`, copia, apaga `dia`, renomeia, recria os 3
  índices), o roteiro das migrações automáticas do Room. Nenhuma outra coluna muda: dia enviado não volta a pendente.
- Apagar `dia` com as chaves estrangeiras ligadas levaria os gastos pela cascata. O Room só as liga depois das migrações; a
  migração confere isso antes de começar (se estiverem ligadas, recusa e o banco vai inteiro para a quarentena) e roda
  `PRAGMA foreign_key_check` no fim.
- Banco da versão 1 passa pela 1 → 2 (`MigracaoDiaEmUtc`) e depois pela 2 → 3.
- Esquema exportado: `app/schemas/.../3.json` (o build regrava o `identityHash`).

## 6. Vetores de teste comuns aos dois apps

Os mesmos casos, com os mesmos números, no Android (`DiaDoCalendarioTest`, `DiaDoFusoTest`, `DiaSoftexDTOTest`,
`MigracaoTest`) e no iOS (`DiaDoCalendarioTests` e a migração do SwiftData):

| Caso | Entrada | Dia esperado |
| --- | --- | --- |
| Gasto às 23h30 em São Paulo | `2026-07-22T02:30:00Z`, fuso `America/Sao_Paulo` | 2026-07-21 |
| Gasto às 23h30 em Lisboa | `2026-07-21T22:30:00Z`, fuso `Europe/Lisbon` | 2026-07-21 |
| Gasto às 23h30 em Tóquio | `2026-07-21T14:30:00Z`, fuso `Asia/Tokyo` | 2026-07-21 |
| Mesmo instante, fusos diferentes | `2026-07-21T22:30:00Z` em SP / Lisboa / Tóquio | 21 / 21 / 22 |
| Viagem que cruza fuso | viagem 21–23/07 criada em SP; gasto `2026-07-22T14:30:00Z` com o celular em Tóquio | dia 22; dias seguem 21–23 |
| Dia no fio | dia 2026-07-21, celular em qualquer fuso | `data_local` `"2026-07-21"`, `data` `2026-07-21T00:00:00Z` |
| Resposta sem `data_local` | `2026-07-20T22:00:00Z` / `2026-07-21T03:00:00Z` / `2026-07-21T00:00:00Z` | 2026-07-21 nos três |
| Migração preserva o dia | dias gravados como `03:00Z` (SP), `22:00Z` de 20/07 (Paris), `00:00Z` | 2026-07-21 nos três; gasto e status intactos |

O JSON do iPhone e o de `app/src/test/resources` são cópias desta tabela: mudou aqui, muda nos dois.

## 7. Perguntas para o usuário

Nenhuma bloqueia a tarefa.

## 8. Conferência lado a lado com o iPhone (16/12)

Lido: `DiaDoCalendarioTest`, `DiaDoFusoTest`, `DiaSoftexDTOTest` e `MigracaoTest` daqui; `DiaDoCalendarioTests`,
`VetoresFusoHorarioTests` (com `Fixtures/FusoHorario/vetores-fuso-horario.json`), `CalendarioGregorianoTests` e
`MigracaoV3Tests` do iPhone (o #295, já na main do iPhone). **Nenhum código foi alterado.**

### 8.1 Cada linha da §6, nos dois lados

| Caso da §6 | iPhone | Android | Igual? |
| --- | --- | --- | --- |
| Gasto às 23h30 em SP, Lisboa, Tóquio; mesmo instante em 3 fusos (6 linhas) | `instanteParaDia` (JSON) e `DiaDoCalendarioTests` | `DiaDoCalendarioTest` | sim, mesmos instantes e dias |
| Viagem que cruza fuso (criada em SP, gasto em Tóquio → dia 22; dias 21–23) | `viagemQueCruzaFuso` | `viagemQueCruzaFusoPoeCadaGastoNoDiaCerto` | sim |
| Dia no fio (`data_local` e `data` `…T00:00:00Z`) | 5 fusos, inclusive o JSON serializado | `loteMandaADataEAMeiaNoiteUtc`, 4 fusos, só o objeto | quase (8.2 itens 1 e 2) |
| Resposta sem `data_local` (3 instantes → 21/07) | `respostaSemDataLocal` | `semDataLocalUsaAHeuristica` | sim |
| `data_local` ilegível cai na regra do instante | sim | `dataLocalIlegivelUsaAHeuristica` | sim |
| Regra do servidor (hora UTC ≥ 11 → dia seguinte) | 6 instantes de 20/07 e 21/07 | 6 instantes (dia 21/07), mesma regra | sim |
| Migração preserva o dia (3 instantes → 21/07) | `migracaoPreservaODia` (regra) e `MigracaoV3Tests` (banco, 3 fusos) | `MigracaoTest` (banco, Robolectric; v1→v3 e v2→v3, idempotência) | sim |
| Editar com as mesmas datas em outro fuso não apaga nada; encurtar apaga só o último dia | sim | `editarComAsMesmasDatas…` e `encurtarDepois…` | sim |
| Resumo/Início/grupos iguais em qualquer fuso | `ResumoViagem` em 5 fusos | `resumoInicioEGruposIguaisEmQualquerFuso`, 4 fusos | sim |

### 8.2 O que não bate

1. **Não há arquivo de vetores compartilhado do lado do Android.** O iPhone lê `vetores-fuso-horario.json` (cópia da tabela
   da §6, com "Mudou lá, muda aqui") e prova a paridade por ele. Aqui a §6 é só texto e cada caso é reescrito à mão nos
   testes: uma linha nova ou mudada na §6 não quebra nenhum teste do Android. **Defeito do Android.** Vira tarefa (T2).
2. **Tóquio e o texto do JSON no fio:** o iPhone confere o `data_local` e o `data` já serializados (`"data":"2026-07-21T00:00:00Z"`)
   com o celular em 5 fusos; o Android confere o objeto em 4 e nenhum teste olha o JSON do corpo. Entra na T2.
3. **Entradas inválidas de texto:** o iPhone rejeita também `""`, `"hoje"`, `"+026-07-21"`, `"2026-02-29"`, `" 2026-07-21"`; o
   Android testa seis outras. O código daqui já rejeita (regex `\d{4}-\d{2}-\d{2}` + `LocalDate.of`), mas falta o teste.
   Entra na T2.
4. **Migração com a meia-noite do próprio aparelho (Samoa, `Pacific/Pago_Pago`, `2026-07-21T11:00:00Z`):** o `DiaCivil.migrado`
   do iPhone olha primeiro o fuso do aparelho e dá 21/07; o `diaDeCalendario` daqui (usado nas migrações 1→2 e 2→3) só tem a
   regra da hora UTC e dá **22/07**. O mesmo vale para os fusos de UTC−11 a UTC−12 e UTC+14. **Diferença aceita, sem tarefa
   (decisão de 16/12):** o app Android ainda não saiu em nenhuma loja (fase 10 pendente), então nenhum aparelho de verdade tem
   um banco v1 ou v2 para migrar; só o desenvolvimento. Se uma versão com banco v1/v2 chegar a alguém antes da v3, reabrir:
   `MigracaoDiaEmUtc`/`MigracaoDiaEmTexto` passam a tentar `diaDoInstante(instante, fusoDoAparelho)` quando for meia-noite
   local nesse fuso. A mesma regra de hora UTC vale para a resposta sem `data_local` nos dois apps, e fica como está.
5. **Calendário do aparelho (budista, japonês, islâmico):** o `CalendarioGregorianoTests` do iPhone não tem par aqui porque não
   se aplica: `java.time` usa o calendário ISO e os textos saem com `Locale.ROOT`/dígitos ASCII (`DiaDoCalendario.texto`,
   `AvisoDiaria.FORMATO_CHAVE`). Fica um teste barato de guarda na T2 (idioma do aparelho em tailandês e árabe não muda
   `texto`/`data`).

### 8.3 Tarefa gerada

- **T2 [Devin], só Android, só testes:** copiar byte a byte `vetores-fuso-horario.json` do iPhone para `app/src/test/resources/`
  e criar `VetoresFusoHorarioTest.kt` que lê o arquivo e confere cada grupo (os mesmos do `VetoresFusoHorarioTests.swift`), mais os
  casos de 8.2 itens 2, 3 e 5. **Gêmea no iPhone: nenhuma**: ele já lê o arquivo; a fonte continua sendo a §6 daqui, e quem mexer
  nela atualiza as duas cópias do JSON no mesmo dia.
