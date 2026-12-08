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

## 3. A regra (decisão)

1. **O dia de uma viagem é uma data de calendário (`LocalDate`), sem fuso.** "21/07" é 21/07 em qualquer lugar do mundo. A
   pessoa digita as datas da viagem; elas nunca se mexem porque o celular mudou de fuso.
2. **O "hoje" é a data no fuso do celular no instante da conta** (a viagem acompanha a pessoa: se ela está em Paris, "hoje" é o
   dia de Paris). Igual ao iOS (`Calendar.current` lido na hora). O fuso nunca é guardado em campo `val`; é lido a cada uso.
3. **Como o Room guarda o dia:** a coluna `dia.data` continua `Instant` (sem mudar o esquema nem as consultas
   `MIN/MAX(dia.data)` e `ORDER BY dia.data`), mas passa a ser **a meia-noite UTC da data** (`LocalDate.atStartOfDay(UTC)`),
   lida de volta com `atZone(UTC).toLocalDate()`. O fuso do dia é uma constante, `ZoneOffset.UTC`, e não depende mais do
   celular. A ordem dos dias e os `MIN/MAX` continuam certos (a ordem por data é a mesma).
4. **Fio (servidor e iPhone):** o Android manda `data_local` = a data (igual à que já manda) e `data` = `…T00:00:00Z`. O
   servidor novo usa `data_local`; o servidor/app antigo que só lê `data` lê `00:00Z` como o mesmo dia (a regra da §4 de
   `docs/data-do-dia.md` já trata 00:00Z como mesmo dia), então o dia sai certo até para quem não atualizou. O iPhone reconstrói
   o início do dia no fuso dele a partir do `data_local`.
5. **Dia que chega sem `data_local`** (servidor antigo): usar a heurística de `docs/data-do-dia.md` §4 sobre o instante: hora UTC
   ≥ 11 → dia UTC + 1; senão, o dia UTC. Serve para meia-noite de qualquer fuso e é inofensiva para 00:00Z.
6. **Instantes de verdade** (hora do gasto, `criadoEm`, `recebidaEm` da fila "sem viagem") continuam instantes. A data de uma
   compra da fila é lida no fuso do celular **no momento de lançar** (`comoLocalDate(fusoAgora)`), não num fuso guardado.

**Divergência do iOS (vai para o usuário, não bloqueia):** o iPhone guarda o dia como meia-noite local e tem a falha do §1.
O fio é compatível (os dois mandam `data_local`), então os dois apps concordam sobre o dia depois de sincronizar. Quem quiser a
mesma garantia no iPhone precisa de tarefa própria no repositório do iOS: não faz parte desta.

## 4. Tarefa para o Devin (uma PR)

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

## 5. Perguntas para o usuário

Nenhuma bloqueia a tarefa. Uma recomendação: abrir tarefa no repositório do iOS para a mesma garantia (§3, divergência do iOS),
quando o iPhone tiver usuários que viajam entre fusos.
