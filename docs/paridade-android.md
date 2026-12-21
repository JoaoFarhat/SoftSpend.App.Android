# Fase 9: paridade com o iPhone (widget "hoje", divisão com amigos, comparar viagens e moeda da viagem)

Especificação da fase 9 do app Android. Referência de comportamento: o iOS
(`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`). Este documento só diz o que **muda** ou **falta decidir** em relação
ao iOS; onde nada é dito, vale o iOS.

Arquivos do iOS lidos: `Compartilhado/PainelHoje.swift`, `Services/PainelHojeApp.swift`, `Services/AcertoViagem.swift`,
`Services/ComparacaoViagens.swift`, `Models/SoftSpendSchema.swift` (V2), `Models/CicloSoftexModel.swift`,
`Models/GastosDiaModel.swift`, `ViewModels/CiclosViewModel.swift` e `SubViews/MainView.swift` (só onde chamam o painel), e os
testes `PainelHojeTests`, `AcertoViagemTests`, `ComparacaoViagensTests` e `MigracaoV2Tests` (nomes dos casos).

**O que a leitura mostrou (e que muda o tamanho desta fase):**

- **O widget do iPhone ainda não existe como tela.** O repositório do iOS só tem o resumo `PainelHoje` (o que o app grava para o
  widget ler) e o lado do app (`PainelHojeApp`). Não há extensão de widget, nem desenho, nem texto: o `AGENTS.md` do iOS diz que
  "o App Group ainda não existe no provisioning". Ou seja, no Android o resumo é paridade, mas **a tela do widget é nova** (os
  textos da §3.4 são propostos aqui e o usuário aprova no PR).
- **`AcertoViagem` e `ComparacaoViagens` são só cálculo no iOS**: nenhuma tela, nenhum ViewModel os usa. O próprio comentário do
  `ComparacaoViagens` diz que é a "base" da tela "Comparar viagens". No Android entra só o cálculo e os testes (§4 e §5); tela
  seria produto novo nos dois apps (pergunta Q2).
- **A moeda da viagem é só o formato do banco no iOS** (`CicloSoftex.moeda`, `GastosDia.moedaOriginal/valorOriginal/cotacao`, V2 do
  SwiftData). Não há tela, nem campo nas requisições, e o servidor ainda não tem os campos (plano `SoftSpend — Outra moeda`,
  tarefas 1 a 5). O Android já tem as 4 colunas no Room desde a fase 3a, **sem nenhum teste** delas (§6).

**Limite desta leitura:** o servidor (`Python/`) não está no disco desta máquina, então não conferi se ele já aceita
`moeda`/`moeda_original`/`valor_original`/`cotacao`. A §6.4 depende disso e diz o que conferir.

---

## 1. Resumo das decisões

| # | Decisão | Por quê |
| --- | --- | --- |
| D1 | O widget do Android usa o **mesmo resumo do iOS** (`PainelHoje`: `versao`, `userId`, `cicloId`, `cidade`, `diaria`, `dias[{data, gasto}]`; o Android ainda grava o `total` opcional da previsão), com as mesmas regras de `situacao`. | Se o iOS fizer o widget, a regra é a mesma nos dois; é o que os 15 testes do iOS travam. |
| D2 | O resumo fica num **arquivo JSON** (`noBackupFilesDir/painel-hoje.json`, escrita atômica), não em `SharedPreferences` nem DataStore. O widget lê esse arquivo e **não abre o Room**. | No iOS o banco fica fora do App Group, então o app grava um resumo. No Android o widget roda no mesmo processo do app, mas abrir o banco (que pode abrir só em memória por falta de espaço, fase 3a) dentro do widget é risco sem ganho. Mesmo padrão da fila "sem viagem" (5e). |
| D3 | O widget é feito com **Jetpack Glance** (`androidx.glance:glance-appwidget`), um widget só, tamanho mínimo 2×1, redimensionável. | É o que a tarefa pede; Glance usa o Compose que o app já usa. |
| D4 | Quem mantém o resumo em dia é **um coletor de `observarViagens()`** no escopo do app, não chamadas espalhadas depois de cada gravação (como o iOS faz). `gravar` só devolve `true` quando o conteúdo mudou, e só então o widget é atualizado. | No iOS são 4 pontos de chamada (`salvarLocal`, `loadCiclos`, `registrar`, `scenePhase`). Aqui um ponto cobre tudo, inclusive o "Registrar gasto" (6b) e a leitura do servidor, e não dá para esquecer um. |
| D5 | **Sair da conta também apaga o resumo** (o iOS só apaga na exclusão da conta). | Sair não pode deixar o valor das viagens da pessoa na tela inicial do celular. Diferença de propósito, para anotar na próxima mudança do iOS (igual à D6 da fase 6). |
| D6 | **Divisão com amigos e comparação de viagens entram só como cálculo** (`AcertoViagem.kt`, `ComparacaoViagens.kt`), com os testes do iOS, **sem tela**. | O iOS também não tem tela. Tela nova nos dois apps é decisão de produto (Q2). |
| D7 | **A moeda da viagem não ganha tela nem envio nesta fase.** O Android só confere (com testes) que as colunas já existentes funcionam e que a leitura do servidor não apaga o que é local. A funcionalidade inteira fica para depois que o servidor e o iOS a fizerem (§6.4). | O plano da moeda (aprovado em 06/12) tem 7 tarefas e começa no servidor. Fazer o Android primeiro criaria um formato que o servidor ainda não conhece. |

---

## 2. Ordem e dependências

```
9a (cálculo: acerto e comparação)   ── independente, pode ir já
9d (testes da moeda no Room)        ── independente, pode ir já
9b (resumo do widget + gatilhos)    ── depois do PR #29 (6a) e da tarefa "Apagar conta sem deixar gasto no aparelho" na main
9c (widget Glance)                  ── depois da 9b
9e (moeda da viagem, funcionalidade)── BLOQUEADA: servidor e iOS primeiro (§6.4)
```

A 9b mexe em `ApagarDadosLocais.kt` e no `logout` do `AuthService.kt`, os mesmos pontos da 6a e da tarefa "Apagar conta sem
deixar gasto no aparelho"; por isso espera as duas, para não haver conflito.

---

## 3. Widget "quanto posso gastar hoje" (9b e 9c)

### 3.1 O resumo (`models/PainelHoje.kt`, espelho de `Compartilhado/PainelHoje.swift`)

```kotlin
data class DiaPainel(val data: LocalDate, val gasto: BigDecimal)

sealed interface SituacaoHoje {
    data object SemViagem : SituacaoHoje
    data class Antes(val diasFaltando: Int) : SituacaoHoje
    data class Durante(
        val livre: BigDecimal,
        val gasto: BigDecimal,
        val dia: Int,
        val de: Int,
        val saldoPrevisto: BigDecimal? = null,
    ) : SituacaoHoje
    data object Encerrada : SituacaoHoje
}

data class PainelHoje(
    val versao: Int = 1,
    val userId: String,
    val cicloId: UUID,
    val cidade: String,
    val diaria: BigDecimal,
    val total: BigDecimal? = null,
    val dias: List<DiaPainel>,
    val proxima: ViagemDoPainel? = null,
)
```

**A próxima viagem no resumo (a virada com o app fechado):** o painel também grava a **próxima viagem** (`proxima`, os mesmos
campos da atual, sem o `userId`) quando ela passa do fim da escolhida e começa até 2 dias depois desse fim — sobreposta também
vale. Sem isso o widget mostrava "Encerrada" (da viagem que acabou) depois da meia-noite até o app abrir de novo, porque o
alarme da virada só recalcula a situação dentro da viagem gravada. Ao recalcular, o widget escolhe a viagem que contém o dia
novo (`viagemDoDia`); antes do início das duas, a que está mais perto de começar; depois do fim das duas, a próxima (que é a
última a encerrar, como o `cicloDoInicio`). O campo entra na versão 1 mesmo: arquivo antigo lê sem ele (`proxima = null`) e o
`ignoreUnknownKeys` já protege o app velho que ler um arquivo novo. A escolha da próxima é o `cicloIdProximoDoPainel` sobre os
mesmos intervalos do `cicloIdDoInicio`, e o atualizador passou a observar as duas viagens juntas
(`observarViagensDoPainel`): um lançamento fora das duas não regrava o resumo.

- `situacao(agora: Instant, fuso: ZoneId = ZoneId.systemDefault()): SituacaoHoje` com a regra exata do iOS: ordena os dias; sem dia
  = `SemViagem`; hoje antes do primeiro = `Antes(dias de calendário)`; depois do último = `Encerrada`; dia achado =
  `Durante(diaria - gasto, gasto, posição, total)` (`livre` **negativo** quando passa da diária); buraco no meio = `Durante` com
  gasto 0 e posição = quantos dias vêm antes de hoje + 1. Hoje vem de `DiaDoCalendario.texto`/`LocalDate` no fuso recebido (nunca
  `Instant` comparado direto). Com `total` gravado, `Durante` também leva `saldoPrevisto`, calculado pela mesma
  `previsaoDoFim` do Início; arquivo antigo, sem `total`, segue na versão 1 e só não mostra a previsão.
- **JSON** com os mesmos nomes de campo do iOS (`versao`, `userId`, `cicloId`, `cidade`, `diaria`, `dias`, `data` em
  `"yyyy-MM-dd"`, `gasto`) mais o `total` opcional do Android. Os decimais vão como **texto** (`"180.50"`), nunca `Double` (o iOS
  grava número JSON; como o arquivo é só local e nunca troca entre os dois apps, a diferença não importa, mas `Double` está
  proibido). Versão diferente de 1 ou JSON ilegível = `ler` devolve `null` (o app regrava no próximo ciclo), nunca lança.
- `ler(arquivo)`, `gravar(painel, arquivo): Boolean` (`true` só se o valor lido de volta é diferente, comparando por `compareTo` nos
  decimais, não pelos bytes) e `apagar(arquivo): Boolean` (`true` se havia algo).
- `PainelHojeApp.montar(viagens: List<Viagem>, userId: String, hoje: LocalDate, fuso)`: usa `cicloDoInicio` e `ResumoViagem` que já
  existem; `userId` vazio devolve `null`; `cidade = viagem.titulo`; `total = resumo.total`; `dias` = os dias vivos da viagem do
  início. A lista que chega
  já vem sem viagem, dia e gasto apagados (`RepositorioViagens`, `paraViagem()`); o teste "apagados não contam" prova isso com o
  repositório, não só com a função.
- `PainelHojeApp.atualizar(viagens, userId, ...)`: monta; se der `null` apaga, senão grava; devolve se mudou. **Quem chama o widget
  é o coletor da D4**, não esta função (assim ela é testável sem Glance).

Arquivo e escrita: `noBackupFilesDir/painel-hoje.json`, escrita em arquivo temporário + `renameTo`, com um `ReentrantLock` no
processo (o app grava, o widget lê). Tamanho máximo lido: 256 KB (acima disso = ilegível). Sem texto de gasto nem título de compra
no arquivo: **só valores por dia**.

### 3.2 Quando o resumo é regravado (D4)

Um `PainelHojeAtualizador` criado no `ContainerDoApp`: coleta `repositorio.observarViagens()` do usuário logado, com `debounce` de
300 ms, e a cada emissão chama `PainelHojeApp.atualizar`; se mudou, chama `SoftSpendHojeWidget().updateAll(contexto)`. Sem usuário
logado ele para e apaga o arquivo. O mesmo `observarViagens()` já emite depois de editar, lançar, sincronizar e ler do servidor.

Também chama `atualizar` com a data de hoje quando o app volta ao primeiro plano (`ON_START`), porque a viagem do início muda sozinha
com a virada do dia.

**Como ficou na 9b:** o "hoje" vem do `RelogioDoDia` (o mesmo das telas), que já relê o relógio no `onResume` da `MainActivity` e nos
broadcasts de data/hora/fuso; o atualizador combina esse `hoje` com as viagens, então a volta ao primeiro plano e a virada do dia
regravam o resumo sem um observador de ciclo de vida a mais. O atualizador liga uma vez só, no `prepararSync` (quando o repositório
fica pronto). Cada gravação confere, dentro da trava do arquivo, que o usuário logado ainda é o dono do resumo, e o `logout` apaga o
arquivo depois de tirar o usuário da sessão: um resumo montado antes de sair não é gravado por cima da limpeza.

### 3.3 Limpeza

- `ApagarDadosLocais.apagar` apaga `painel-hoje.json` (e chama `updateAll`, para o widget voltar a "Sem viagem" na hora). Falha em
  apagar o arquivo sobe no fim, como o banco (regra da tarefa "Apagar conta sem deixar gasto no aparelho").
- `AuthService.logout` (D5) chama `PainelHoje.apagar` + `updateAll`, **antes** de revogar a sessão no servidor, junto das outras
  limpezas locais.

### 3.4 O widget (9c)

`widget/SoftSpendHojeWidget.kt` (`GlanceAppWidget`) e `SoftSpendHojeReceiver.kt` (`GlanceAppWidgetReceiver`), declarado no
manifesto com `android:exported="true"` (o Android exige para o receptor de widget) e **só** o filtro `APPWIDGET_UPDATE`, mais os
de data/fuso abaixo. Arquivo `res/xml/widget_hoje_info.xml`: `minWidth`/`minHeight` para 2×1, `resizeMode="horizontal|vertical"`,
`updatePeriodMillis="1800000"` (o mínimo, 30 min), descrição "Quanto posso gastar hoje" e `widgetCategory="home_screen"`.

- **Virada do dia:** `provideGlance` calcula `situacao(agora)` **na hora de desenhar**, com o arquivo já gravado (como o iOS, que
  recalcula na linha do tempo sem regravar). O receptor também escuta `ACTION_DATE_CHANGED`, `ACTION_TIME_CHANGED` e
  `ACTION_TIMEZONE_CHANGED` e chama `updateAll`. **O Devin confere no emulador** se o Android entrega essas ações a um receptor
  declarado no manifesto na API 26 e na mais recente; se não entregar, vale só o `updatePeriodMillis` (o widget vira o dia com até
  30 min de atraso) e o PR diz isso. Sem `WorkManager`, sem alarme exato e sem permissão nova.
- **Toque** no widget abre a `MainActivity` (rota do Início). Nada de botão de ação no widget nesta fase.
- **Cores:** `coresSoftSpend` convertidas para `ColorProvider` claro/escuro (os mesmos nomes dos colorsets); nenhuma `Color(0xFF...)`
  solta. Valor negativo (passou da diária) usa a mesma cor de "estourou" que as barras do Início.
- **Acessibilidade:** `contentDescription` do widget inteiro com a frase completa ("Posso gastar R$ 84,00 hoje, em Cuiabá. Dia 2
  de 3."), valores formatados pela mesma função de moeda do app, fonte do sistema (sem tamanho fixo em `dp`, só `sp`).

**Textos (propostos; o iOS não tem o desenho. Quem usa aprova no PR):**

| Situação | Linha pequena (cidade) | Linha grande | Linha de baixo |
| --- | --- | --- | --- |
| `Durante`, `livre ≥ 0` | `Cuiabá` (`nomeCidade`) | `R$ 84,00` | `Posso gastar hoje · dia 2 de 3` |
| `Durante`, `livre < 0` | `Cuiabá` | `R$ 20,00` | `Passou da diária hoje · dia 2 de 3` |
| `Antes` | `Cuiabá` | `Em 3 dias` (`Amanhã` se 1) | `Sua viagem começa em breve` |
| `Encerrada` | `Cuiabá` | `Viagem encerrada` | `Toque para ver o resumo` |
| `SemViagem` (ou arquivo ilegível) | `SoftSpend` | `Sem viagem` | `Toque para criar uma viagem` |

`Durante` mostra também o gasto de hoje, menor: `Gasto hoje R$ 96,00`. Com saldo previsto, uma linha curta mais abaixo:
`Fim da viagem: sobra R$ 210`, `Fim da viagem: passa R$ 90` ou `Fim da viagem: total certinho`. Singular/plural: "1 dia", "N dias".

**Como ficou na 9c:**

- `androidx.glance:glance-appwidget` **1.2.0** (a estável mais nova em 07/12; pede `kotlin-stdlib` 2.0.21 e Compose runtime 1.7.8,
  abaixo do que o app já usa). O Glance traz o WorkManager 2.7.1 (compilado contra o Room 2.2); o app fixa `work-runtime` e
  `work-runtime-ktx` em **2.10.1**, que convivem com o Room 2.7 do app.
- No código do Glance (androidx-main), o `SessionManager` enfileira o `SessionWorker` como trabalho comum
  (`OneTimeWorkRequest`, sem `setExpedited`), e o `SessionWorker` é um `CoroutineWorker` sem `setForeground`, sem
  `getForegroundInfo` e sem trava de energia. Foi isso que permitiu tirar as permissões abaixo; o emulador ainda confirma.
- O WorkManager pede `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` e `FOREGROUND_SERVICE`; as três saem no manifesto do app
  (`tools:node="remove"`), junto do `SystemForegroundService`. O Glance só agenda trabalho comum (JobScheduler), sem serviço em
  primeiro plano. O `ManifestTest` trava as permissões e diz que, fora a `MainActivity` e o receptor do widget, todo componente
  exportado (os do Glance e do WorkManager) tem uma permissão do sistema na frente.
- Uma sessão do Glance ainda aberta só recompõe no `update`, sem chamar o `provideGlance` de novo. Por isso o widget lê o arquivo e
  o relógio dentro da composição, a cada sinal do `SinalDoWidget` (resumo regravado, ações de data/hora/fuso e o
  `APPWIDGET_UPDATE` dos 30 min).
- `DATE_CHANGED` não está na lista de exceções das transmissões implícitas da API 26+ (o `TIME_SET` e o `TIMEZONE_CHANGED`
  estão); o filtro fica no manifesto e a conferência no emulador diz se chega. Se não chegar, a virada à meia-noite espera o
  `updatePeriodMillis` (até 30 min).
- `textosDoWidget(situacao, cidade, formatar)` em `widget/TextosDoWidget.kt`; a frase do leitor de tela acrescenta "Gasto hoje
  R$ 96,00." à da tabela, e no valor negativo diz "Passei R$ 20,00 da diária hoje, em Cuiabá.". Quando há previsão, a frase curta
  também entra na leitura. O 2×1 esconde a linha do gasto de hoje (aparece a partir de 100 dp de altura) e a da previsão só é
  desenhada a partir de 120 dp de altura e 160 dp de largura; se a estimativa da largura da frase já com a escala da fonte não
  couber, a linha some em vez de sair cortada (a leitura do leitor de tela continua inteira). No tamanho padrão nada muda.
- O toque abre o app como o ícone do launcher (se já estiver aberto, volta para a tela onde estava, sem empilhar outra).
- Com o bloqueio do app ligado, o widget não mostra cidade, dia nem valores: todo o conteúdo vira "Abra o app
  para ver" até a chave ser desligada (`docs/bloqueio-do-app.md`). No tamanho padrão a frase pode ocupar duas linhas,
  para não sair cortada.

**Privacidade (para o usuário saber):** o widget mostra **valores** (quanto sobra e quanto gastou hoje) na tela inicial. Não mostra
título de compra, estabelecimento nem lista de gastos. Em celulares com widget na tela de bloqueio (Android 16 em tablets e alguns
fabricantes) o valor aparece sem desbloquear; o iOS tem o mesmo risco e a mesma escolha. Pergunta Q3.

---

## 4. Divisão com amigos (`services/AcertoViagem.kt`, 9a)

Espelho de `Services/AcertoViagem.swift`, **sem tela, sem banco, sem rede**. `object AcertoViagem` com:

- `class GastoDividido(valor: BigDecimal, pagoPor: String, partes: Map<String, BigDecimal>)`,
  `class Transferencia(de: String, para: String, valor: BigDecimal)`, e `ErroAcerto.PartesNaoSomamValor` (exceção).
- `dividirIgual(valor, ids): Map<String, BigDecimal>`: tira repetidos (primeiro vale), `ids` vazio = mapa vazio; converte para
  **centavos inteiros** (`Long`, `valor.movePointRight(2).setScale(0, RoundingMode.HALF_UP)`, que arredonda o meio centavo para
  longe de zero como o `.plain` do iOS); `base = total / n` e `resto = total - base * n` com divisão de inteiros (trunca para zero,
  como no Swift, então o resto tem o sinal do total); o resto vai de 1 em 1 centavo (com o sinal do resto) para os primeiros **na
  ordem recebida**; cada parte vira `BigDecimal(centavos).movePointLeft(2)` (escala 2). Usar `LinkedHashMap` para guardar a ordem.
- `saldos(gastos): Map<String, BigDecimal>`: `pagoPor` soma `valor`, cada parte subtrai; **lança** `PartesNaoSomamValor` quando a soma
  das partes não é igual ao `valor` (comparar com `compareTo`, nunca `equals`: `90` e `90.00` são iguais aqui).
- `acerto(saldos): List<Transferencia>`: devedores (saldo < 0) e credores (saldo > 0), cada lista ordenada por **maior valor, depois
  id menor**; a cada passo o primeiro devedor paga ao primeiro credor `min(dívida, crédito)`; avança quem zerou (`compareTo(ZERO) == 0`).
  Determinístico, no máximo n−1 transferências, ninguém paga a si mesmo.

Cuidados de Kotlin: **nunca `Double`**; `BigDecimal.equals` considera a escala (`1.0` ≠ `1.00`), então toda comparação de dinheiro é
`compareTo`, e nos testes uma função `assertDinheiro(esperado, atual)` (ou comparar `stripTrailingZeros()`), senão os testes do iOS
(que escrevem `["A": 5, "B": 5]`) falham por escala. A ordem por id usa `String.compareTo`; o Swift usa ordem Unicode, igual para
os ids dos testes (ASCII).

Testes (`AcertoViagemTest.kt`, **os mesmos 12 do `AcertoViagemTests.swift`**, com nomes equivalentes):
`cemReaisEntreTres`, `umCentavoEntreDois`, `restoVaiParaOsPrimeirosNaOrdemRecebida`, `idsVaziosOuRepetidos`,
`valorNegativoDivideEFecha`, `saldoEhOPagoMenosAParte`, `saldosDeVariosGastosSomamZero`, `partesQueNaoSomamOValorLancamErro`,
`acertoDaViagemDeTres`, `acertoDeQuatroPessoas`, `acertoDaMesmaListaEmQualquerOrdemDoMapa` (com `LinkedHashMap` em duas ordens
diferentes), `acertoSemDividaDevolveVazio`. Com os números dos testes do iOS (33,34 / 33,33 / 33,33; A +60, B −30, C −30;
ana 19,75, bia 1,75, caio −8,25, duda −13,25; transferências 13,25 / 6,50 / 1,75).

---

## 5. Comparar viagens (`services/ComparacaoViagens.kt`, 9a)

Espelho de `Services/ComparacaoViagens.swift`, também **sem tela**:

- `data class ViagemComparada(cicloId: UUID, titulo: String, dias: Int, gastoTotal: BigDecimal, mediaPorDia: BigDecimal,
  porCategoria: Map<Categoria, BigDecimal>, diasAcimaDaDiaria: Int, fim: LocalDate)`.
- `comparar(viagens: List<Viagem>, hoje: LocalDate, fuso): List<ViagemComparada>`: para cada viagem monta um `ResumoViagem`; entra
  só se `estado == Encerrada` e se há ao menos um gasto vivo (`porCategoria` não vazio); `dias` = `resumo.dias.size` (dia sem gasto
  conta); `gastoTotal` = `resumo.gastoTotal`; `mediaPorDia` = `ValoresViagem.diaria(gastoTotal, dias)` (2 casas, `HALF_UP`);
  `diasAcimaDaDiaria` = `resumo.diasEstourados`; `fim` = último dia. Ordena do `fim` mais recente para o mais antigo e **pega no
  máximo 10**. A soma de `porCategoria` tem que ser igual a `gastoTotal`.
- `sugestaoDiaria(viagens): BigDecimal?`: pega as **5 primeiras** da lista, ordena as médias, mediana (par: média dos dois do meio),
  **arredonda para cima ao múltiplo de R$ 5** (`divide(5)`, `setScale(0, RoundingMode.CEILING)`, `× 5`; as médias nunca são
  negativas); `null` com menos de 2 viagens.
- Diferença com o iOS: lá o filtro `deletadoEm == nil` está na função; aqui a lista já chega **só com o que está vivo**
  (`observarViagens()`), então o filtro é do repositório. Os testes de "apagado não conta" rodam, por isso, **com Room em memória
  e o `RepositorioViagens`** (viagem apagada, dia apagado, gasto apagado), não só com a função.

Testes (`ComparacaoViagensTest.kt`, **os 11 do `ComparacaoViagensTests.swift`**): `entraSoAEncerradaComGastoVivo`,
`ordemDoFimMaisRecenteParaAMaisAntiga`, `gastoApagadoNaoEntraNoTotalNemNaCategoria`, `mediaDividePorTodosOsDiasMesmoComDiaSemGasto`,
`mediaArredondaEm2Casas` (33,33), `somaDasCategoriasDaOGastoTotal`, `diasAcimaDaDiariaBateComOResumoViagem`, `limitaEm10Viagens`,
`sugestaoComMedias150172210Da175`, `sugestaoComUmaViagemOuNenhumaDaNil`, `sugestaoUsaSoAs5MaisRecentes` (mediana 160, não 165).

---

## 6. Moeda da viagem (9d agora; 9e depois)

### 6.1 O que existe

No iOS (`SoftSpendSchemaV2`, `MigracaoV2Tests`): `CicloSoftex.moeda` (padrão `"BRL"`) e, no gasto, `moedaOriginal`, `valorOriginal` e
`cotacao` (todos opcionais). Nenhum deles vai nas requisições (`CicloCreateRequest`, `GastoCreateRequest`). No Android o Room
já nasce com esse formato (`ciclo.moeda` com `DEFAULT 'BRL'`; `gasto.moedaOriginal`, `valorOriginal`, `cotacao` em TEXT), mas o
domínio (`Viagem`, `Gasto`) **não** os expõe e **nenhum teste** os cobre.

### 6.2 Por que o `MigracaoV2Tests` não vira "migração" aqui

O Android nasceu já com o formato V2, então não existe banco "V1" para migrar (a primeira migração real será a 1→2 do Room, quando
houver mudança). O que o `MigracaoV2Tests` protege, e que **vale para o Android**, vira estes testes (em `MoedaDoBancoTest.kt`, Room
em memória, mais um caso no `MigracaoTest` que já existe):

1. `instalacaoNovaTemMoedaBRL`: viagem criada sem informar moeda volta com `moeda == "BRL"`.
2. `gastoSemMoedaTemOsTresCamposNulos`: gasto comum volta com `moedaOriginal`, `valorOriginal` e `cotacao` nulos.
3. `gastoEmOutraMoedaVoltaIgual`: grava `"EUR"`, `7` e `6.0529` e lê de volta **sem perder casa** (`BigDecimal`, TEXT com
   `toPlainString()`; `6.0529` volta `6.0529`).
4. `esquemaExportadoTemAsQuatroColunas`: o `app/schemas/.../1.json` tem as 4 colunas, com o padrão `'BRL'` (guarda contra tirar uma
   por engano; o iOS faz isso com o teste de fidelidade do V1 congelado).
5. `leituraDoServidorNaoApagaAMoedaLocal`: com `FakeSyncApi`, um gasto e uma viagem com os campos de moeda preenchidos e sincronizados
   (`synced`) recebem a leitura completa do servidor (`RepositorioViagens.atualizar(forcar = true)`) **e continuam com os campos de
   moeda**. É o risco real: o servidor ainda não conhece esses campos, e uma leitura que recria a linha os zeraria. Se esse teste
   **falhar**, o Devin corrige o `RepositorioViagens` (preservar os campos locais ao atualizar a linha) e diz no PR.
6. `exclusaoEmCascataLevaAMoeda`: apagar a viagem apaga os gastos com moeda (nada fica órfão); e `apagarDadosLocais` do usuário
   também leva esses gastos.

### 6.3 Regras do plano da moeda que o Android já deve respeitar hoje

- O **atalho "Registrar gasto"** (6b) recusa moeda estrangeira (`moedaEstrangeira`), como o `RegistroApplePay`; a spec da fase 6 já
  manda. Conferir que o teste existe quando a 6b entrar.
- Nenhum total, diária, aviso ou widget soma valor em outra moeda: o `valor` do gasto é sempre em reais (decisão 1 do plano).

### 6.4 O que fica para a 9e (bloqueada) e o que o Android tem de ter pronto

Só começa depois de: servidor com as tarefas 1 e 3 do plano (campos novos e `GET /cotacao/{moeda}`) e iOS com as 4 e 5 (envio e
telas). Aí o Claude escreve a especificação do Android com o que o iOS realmente fizer. Já se sabe que vai precisar de:

- Domínio: `Viagem.moeda` e `Gasto` com os 3 campos; DTOs com `moeda_original`, `valor_original`, `cotacao` (texto decimal, nunca
  `Double`) e `moeda` na viagem.
- **Armadilha do `explicitNulls`**: o `Json` de `network/DatasDaAPI.kt` está com `explicitNulls = false`, ou seja, campo nulo **não vai
  na requisição**. O plano manda que "`PUT` sem as chaves mantém o que está gravado; com `null` explícito limpa". Para limpar a
  moeda de um gasto, o Android precisa mandar `null` de verdade (`JsonNull`) só nesses 3 campos, com um teste de corpo da
  requisição. Esquecer isto faz o app **nunca** conseguir remover a moeda de um gasto.
- Telas: moeda da viagem (Nova/Editar viagem), lançar em outra moeda, linha do gasto "R$ 77,63 / € 12,50 a 6,21", cotação sugerida
  (PTAX) e relatório; regras 1 a 5 do plano.
- Pergunta do `docs/sync-android.md` §2.4 item 2 ("se o servidor já tiver esses campos…"): **resposta desta fase:** o Android continua
  **não enviando** nada de moeda até a 9e; confirmar no servidor quando ele estiver disponível.

**Feito em 14/12 (sem tela, gêmea do PR #304 do iPhone):** envio e leitura dos campos.

- Pedidos: o gasto manda `moeda_original`, `valor_original` e `cotacao` no POST e no PUT, **sempre** as três chaves
  (`null` explícito no gasto em reais, pelo `ComChavesNulas` de `network/DecimalDaAPI.kt`); a viagem manda `moeda` (padrão "BRL",
  com `@EncodeDefault`).
- Resposta: os três campos do gasto são lidos como opcionais e tolerantes (`DecimalOuNuloDaAPI`, `TextoOuNuloDaAPI`): ausente,
  nulo ou ilegível vira `null` sem derrubar a lista; `moeda` ausente da viagem vira "BRL".
- A "foto" do envio (`FotoGasto`, `FotoCiclo`) inclui os campos: trocar a cotação ou a moeda durante o envio deixa o item pendente.
- Leitura do servidor só troca os campos de item sem alteração local (como o resto do item).
- Repositório: `criarGasto` recebe os três (padrão `null`), `editarGasto` recebe `MoedaDoGasto` (`Manter`, o padrão; `Reais`;
  `Definir`), `criarViagem` recebe `moeda` (padrão "BRL") e `editarViagem` recebe `moeda` (`null` mantém).
- Testes: `MoedaSyncTest` (os casos do `MoedaSyncTests` do iOS) e os corpos reais em `SyncApiNetworkManagerTest`.
- Falta a parte de tela e cotação (o resto da 9e).

**Feito em 15/12 (telas e cotação, gêmea do `RascunhoGasto`/`MoedaNaTela` do iPhone):**

- Rede: `network/CotacaoApi.kt` (`GET /cotacao/{moeda}`, só código de 3 letras maiúsculas no caminho); o `NetworkManager`
  implementa e o `AuthService` expõe em `apiDeCotacao`.
- Textos: `services/MoedaNaTela.kt` (leitura da cotação digitada com até 6 casas, "6,21", "€ 12,50 a 6,21", aviso "sem IOF") e a
  `GuardaDeCotacoes` (última cotação usada por moeda, em `SharedPreferences` "moeda", apagada junto com as outras ao sair).
- Viagem: campo "Moeda da viagem" (padrão Real) ao criar e editar; só escolhe a moeda que vem marcada ao lançar.
- Lançar/editar: seletor de moeda no lugar do "R$"; linha "Cotação 6,21 · = R$ 77,63" com o apoio do iPhone. A sugestão chega uma vez
  ao abrir e a cada troca de moeda; falha usa a última cotação ou deixa o campo vazio, sem erro. Cotação digitada não é trocada
  pela sugestão atrasada. Salvar desligado sem cotação. Editar abre com a cotação guardada e não busca; edição só do título mantém
  o valor em reais guardado (o servidor aceita 1 centavo de diferença). Trocar para Real salva `MoedaDoGasto.Reais` (limpa os três).
- Diária, faixa "Hoje ainda sobra" e teto de valor usam sempre o valor em reais.
- Linha do gasto e detalhe: "R$ 77,63" e, menor, "€ 12,50 a 6,21" (também na frase do TalkBack da linha).
- Diferença consciente do iPhone: no Real, o TalkBack do valor diz "Valor em reais" (o iPhone diz "Valor em real"); nas outras
  moedas é igual ("Valor em euro").
- Testes: `LancarEmMoedaViewModelTest` (com a `CotacaoApi` falsa), `MoedaNaTelaTest`, `MoedaDaViagemViewModelTest` e
  `ConfirmarGastoMoedaViewTest`.
- Fica de fora (não pedido): o relatório continua o do servidor; o "Lançar de novo" (ainda não feito) terá de copiar a moeda.

**Feito em 18/12 (dia da PTAX no formulário, gêmea da tarefa do iPhone):**

- A sugestão guarda o dia lido do `AAAA-MM-DD` da resposta como `LocalDate` (sem passar pelo fuso do aparelho); dia ausente,
  fora do formato ou impossível não invalida a cotação.
- O apoio da linha diz "PTAX de DD/MM, sem IOF; ajuste se quiser." (sem o dia: "PTAX, sem IOF; ajuste se quiser."), com o texto
  montado pela função pura `MoedaNaTela.textoAvisoPtax` e lido igual no TalkBack. Enquanto busca: "Buscando a cotação do dia.".
- Digitar a cotação tira a marca PTAX; a sugestão atrasada continua sem trocar o digitado. Falhas (404 de moeda sem PTAX, 503,
  429, outro erro e sem internet) seguem sem mensagem de erro: usam a última cotação ou deixam o campo vazio e o Salvar espera
  a cotação, com uma busca por moeda.

---

## 7. Testes: tabela iOS → Android

| iOS | Android | Casos |
| --- | --- | --- |
| `PainelHojeTests` | `PainelHojeTest` | 15 (§7.1) |
| `AcertoViagemTests` | `AcertoViagemTest` | 12 (§4) |
| `ComparacaoViagensTests` | `ComparacaoViagensTest` | 11 (§5) |
| `MigracaoV2Tests` | `MoedaDoBancoTest` (+ `MigracaoTest`) | 6 (§6.2), em lugar dos 5 do iOS, que testam a migração V1→V2 que o Android não tem |

### 7.1 `PainelHojeTest` (os 15 do iOS, nomes equivalentes)

`duranteComLivreEGastoDoDia` (viagem de 3 dias, diária 180, R$ 96 hoje: `Durante(84, 96, 2, 3)`; `versao == 1`; cidade e dias
`2026-07-10..12`), `apagadosNaoContam`, `diaApagadoEncolheAViagem`, `livreNegativoQuandoPassaDaDiaria` (−20), `depoisDaMeiaNoite...`
(23:59 do dia 11 = `Durante(84, 96, 2, 3)`; 00:01 do dia 12 = `Durante(180, 0, 3, 3)`), `antesDoPrimeiroDia` (1 e 2 dias),
`depoisDoUltimoDiaEncerrada`, `semViagemEDeOutroUsuario` (lista vazia, viagem de outro `userId` e resumo sem dias = `SemViagem`),
`userIdVazioNaoGrava`, `gravarDevolveTrueSoNaMudanca`, `lerDevolveOResumoGravado`, `atualizarDevolveTrueNaMudanca`,
`atualizarMesmoResumoDevolveFalse`, `apagarDadosLocaisLimpaOArquivo`, `jsonVoltaIgual` (com `180.5` e `12.5`).
Fuso fixo `America/Sao_Paulo` nos testes (não o do CI).

### 7.2 Testes novos do Android (não existem no iOS)

- `PainelHojeAtualizadorTest` (Room em memória, `FakeSyncApi`): lançar um gasto regrava o resumo com o novo gasto do dia; duas
  emissões iguais gravam uma vez só; trocar de conta apaga o resumo; leitura do servidor que traz a viagem mais recente troca a
  `cicloId` do resumo.
- `sairApagaOResumo` (no teste do `AuthService`) e `apagarContaApagaOResumo` (no `ApagarDadosLocaisTest`), e falha ao apagar o
  arquivo sobe no fim.
- `PainelHojeArquivoTest`: arquivo corrompido, arquivo de versão 2 e arquivo acima de 256 KB devolvem `null` sem lançar; gravação
  não deixa `.tmp` para trás.
- `TextoDoWidgetTest`: uma função pura `textosDoWidget(situacao, formatador)` (§3.4) com as 5 situações, singular e plural e valor
  negativo. O Glance em si não ganha teste de unidade (ele não renderiza no JVM).
- Manifesto: o teste de manifesto da 5b/6a continua valendo (só `INTERNET`, `ACCESS_NETWORK_STATE`, `CAMERA` e `POST_NOTIFICATIONS`)
  e ganha: o receptor do widget é o **único** componente novo exportado, só com os filtros da §3.4.

---

## 8. Divisão em tarefas [Devin]

**9a (paralela) — cálculo de divisão e de comparação.** Criar `services/AcertoViagem.kt` e `services/ComparacaoViagens.kt` da §4 e
§5, com os 12 + 11 testes. Sem tela, sem banco, sem dependência nova. Pronto quando: `./gradlew testDebugUnitTest assembleDebug
lintDebug` passa; os 23 testes existem com os números do iOS; nenhum `Double` nos dois arquivos (conferir com `grep`); o PR lista os
casos do iOS que ficaram de fora, se algum.

**9d (paralela) — testes da moeda no Room.** `MoedaDoBancoTest` com os 6 casos da §6.2. Nenhum código de produção muda, **exceto**
se o caso 5 falhar (aí a correção mínima no `RepositorioViagens`, dita no PR). Pronto quando: `./gradlew testDebugUnitTest
assembleDebug lintDebug` passa.

**9b (complexa) — resumo do widget e gatilhos, depois do PR #29 (6a) e da tarefa "Apagar conta sem deixar gasto no aparelho" na
main.** §3.1 a §3.3: `models/PainelHoje.kt`, `services/PainelHojeApp.kt`, `PainelHojeAtualizador` ligado no `ContainerDoApp`,
limpeza em `ApagarDadosLocais` e `AuthService.logout`, e os testes das §7.1 e §7.2 (menos o do texto do widget). Sem Glance ainda
(o atualizador chama uma interface `AvisadorDoWidget` com implementação vazia). Motivo: um erro aqui deixa o valor das viagens na
tela inicial depois de sair, ou grava o resumo de uma conta em outra. Pronto quando: `./gradlew testDebugUnitTest assembleDebug
lintDebug` passa, com os 15 testes do iOS e os da §7.2.

**9c (complexa) — widget Glance, depois da 9b.** §3.4: dependência `androidx.glance:glance-appwidget` no catálogo (versão estável
mais nova que compile com Kotlin 2.1.20 e Compose BOM 2025.06; dizer no PR qual), `widget/SoftSpendHojeWidget.kt`, o receptor, o XML
do widget, `textosDoWidget` com os textos da §3.4, o `AvisadorDoWidget` real (`updateAll`) e o manifesto. Pronto quando:
`./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug` passa (o **release com R8** precisa compilar e o widget abrir no
APK release, como na tarefa da versão da loja); o PR traz o resultado de: (1) adicionar o widget na tela inicial de um emulador,
(2) lançar um gasto e ver o valor mudar, (3) tocar e abrir o app, (4) sair da conta e ver "Sem viagem", (5) virar o dia (mudar a
data do emulador) e ver o dia seguinte com gasto 0, (6) fonte grande e modo escuro, (7) o resultado da conferência das ações de
data da §3.4. Aviso: o PR **não** cria o desenho do widget do iOS; qualquer divergência de texto com o iPhone fica para o usuário
decidir.

**9e — moeda da viagem.** Envio e leitura feitos em 14/12, sem tela (fim da §6.4); as telas e a cotação continuam por fazer.

---

## 9. Perguntas para o usuário

- **Q1 (não trava a 9a, 9b nem 9d):** o widget do Android sai **antes** do iPhone ter o dele? Minha recomendação: sim; o resumo é o
  mesmo e, quando o iOS fizer o widget, ele lê a mesma regra. Se preferir esperar o iOS, só a 9c fica parada.
- **Q2:** "Dividir com amigos" e "Comparar viagens" ganham **tela** (nos dois apps)? Hoje só existe o cálculo. Minha recomendação:
  não agora; depois do lançamento, e primeiro no iPhone, para o Android copiar.
- **Q3:** aprovar os textos do widget da §3.4 e a regra de mostrar valores na tela inicial (sem opção de esconder). Minha
  recomendação: aprovar como está.
- **Q4 (do plano da moeda, não desta fase):** quando o servidor e o iPhone fizerem a moeda, o Android entra junto na mesma versão?
  Minha recomendação: sim, na 9e, para as duas lojas lançarem a moeda juntas.
