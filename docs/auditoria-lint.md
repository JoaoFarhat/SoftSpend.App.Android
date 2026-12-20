# Auditoria do lint e dos testes

Data: 20/12/2026. Base auditada: `origin/main` em `beb0cbc` ("Lembrete de fim de dia segue a regra do iPhone (#166)"). A correção encontrada pela auditoria entrou em `dcd03b0` antes deste documento.

## Resumo

- `./gradlew testDebugUnitTest` passou no estado final: **150 classes, 1.834 testes, 0 falhas, 0 erros, 0 testes pulados**.
- `./gradlew lintDebug` passou. O relatório inicial teve **52 ocorrências em 37 pontos**: 51 `Warning` e 1 `Hint`; **nenhum `Error` ou `Fatal`**. Por categoria: 45 Correctness, 6 Productivity e 1 Performance; **nenhum de Security nem de Accessibility**.
- A única correção foi `AppBundleLocaleChanges`, o único aviso de Correctness com caso real. Depois dela, o relatório final ficou com **51 ocorrências** (50 `Warning`, 1 `Hint`), ainda sem Security/Accessibility e sem erro.
- Validação extra da correção de empacotamento: `./gradlew bundleRelease` também passou.

## 1. Avisos do lint

A lista abaixo vem do `app/build/reports/lint-results-debug.xml` gerado na primeira execução, antes da correção. Ocorrências com o mesmo `id`, arquivo e linha foram agrupadas; **"vezes"** é o número de ocorrências gravadas pelo lint naquele ponto (por isso a soma é 52). Os caminhos são relativos ao repositório.

- `TrimLambda` — Hint/Correctness — `app/src/main/java/br/com/softspend/app/services/GastoEmMoeda.kt:58` — **1 vez** — The lambda argument (`{ it.isWhitespace() }`) is unnecessary. **Fica**, porque é só uma Hint de forma do `trim`; não há comportamento errado e a tarefa proíbe mexer por estilo.
- `AppBundleLocaleChanges` — Warning/Correctness — `app/src/main/java/br/com/softspend/app/scenes/NewCicloView.kt:551` — **1 vez** — Found dynamic locale changes, but did not find corresponding Play Core library calls for downloading languages and splitting by language is not disabled in the `bundle` configuration. **Corrigido.** Caso real: o calendário de Ida/Volta deve ficar em português mesmo quando o celular está em outro idioma (`docs/telas-android.md` §2 e §11). Sem desligar a separação por idioma, o App Bundle podia instalar o app sem os recursos em português das bibliotecas. Correção em `app/build.gradle.kts`; teste `PacoteDaLojaTest`.
- `AndroidGradlePluginVersion` — Warning/Correctness — `gradle/libs.versions.toml:2` — **1 vez** — com.android.application 8.11.0 → 9.5.3. (There is also a newer version of 8.11.𝑥 available, if upgrading to 9.5.3 is difficult: 8.11.2). **Fica**, porque só informa que existe uma versão nova da ferramenta de build; não aponta um defeito concreto do app. Trocar o AGP fica fora deste recorte.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:4` — **1 vez** — androidx.compose:compose-bom 2025.06.00 → 2026.12.00. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:5` — **1 vez** — androidx.activity:activity-compose 1.10.1 → 1.13.1. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:6` — **3 vezes** — androidx.lifecycle:lifecycle-process 2.9.1 → 2.11.1; androidx.lifecycle:lifecycle-runtime-compose 2.9.1 → 2.11.1; androidx.lifecycle:lifecycle-viewmodel-compose 2.9.1 → 2.11.1. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:7` — **1 vez** — androidx.navigation:navigation-compose 2.9.0 → 2.10.2. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:12` — **1 vez** — androidx.datastore:datastore-preferences 1.1.7 → 1.3.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:13` — **1 vez** — androidx.core:core-ktx 1.16.0 → 1.20.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:21` — **1 vez** — androidx.biometric:biometric 1.1.0 → 1.4.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:22` — **1 vez** — androidx.fragment:fragment 1.8.5 → 1.9.2. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:26` — **5 vezes** — androidx.room 2.7.2 → 2.8.5; androidx.room:room-compiler 2.7.2 → 2.8.5; androidx.room:room-ktx 2.7.2 → 2.8.5; androidx.room:room-runtime 2.7.2 → 2.8.5; androidx.room:room-testing 2.7.2 → 2.8.5. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:30` — **1 vez** — androidx.exifinterface:exifinterface 1.3.7 → 1.4.2. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:32` — **4 vezes** — androidx.camera:camera-camera2 1.4.2 → 1.7.0; androidx.camera:camera-core 1.4.2 → 1.7.0; androidx.camera:camera-lifecycle 1.4.2 → 1.7.0; androidx.camera:camera-view 1.4.2 → 1.7.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `GradleDependency` — Warning/Correctness — `gradle/libs.versions.toml:38` — **2 vezes** — androidx.work:work-runtime 2.10.1 → 2.12.0; androidx.work:work-runtime-ktx 2.10.1 → 2.12.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão de biblioteca `GradleDependency`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:3` — **3 vezes** — org.jetbrains.kotlin.android 2.1.20 → 2.5.0; org.jetbrains.kotlin.plugin.compose 2.1.20 → 2.5.0; org.jetbrains.kotlin.plugin.serialization 2.1.20 → 2.5.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:8` — **2 vezes** — org.jetbrains.kotlinx:kotlinx-coroutines-android 1.10.2 → 1.11.0; org.jetbrains.kotlinx:kotlinx-coroutines-test 1.10.2 → 1.11.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:9` — **1 vez** — org.jetbrains.kotlinx:kotlinx-serialization-json 1.8.1 → 1.13.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:10` — **2 vezes** — com.squareup.okhttp3:mockwebserver 4.12.0 → 5.5.1; com.squareup.okhttp3:okhttp 4.12.0 → 5.5.1. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:11` — **1 vez** — org.bouncycastle:bcprov-jdk18on 1.81 → 1.87. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:18` — **1 vez** — com.microsoft.signalr:signalr 9.0.6 → 11.0.1. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:19` — **1 vez** — com.google.code.gson:gson 2.11.0 → 2.15.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:20` — **2 vezes** — io.coil-kt.coil3:coil-compose 3.3.0 → 3.7.0; io.coil-kt.coil3:coil-network-okhttp 3.3.0 → 3.7.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:23` — **1 vez** — org.robolectric:robolectric 4.17 → 4.18.1. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `NewerVersionAvailable` — Warning/Correctness — `gradle/libs.versions.toml:24` — **1 vez** — com.google.zxing:core 3.5.4 → 3.6.0. **Fica (só listado)**, porque a tarefa manda não mexer em avisos de versão `NewerVersionAvailable`.
- `ComposableNaming` — Warning/Correctness — `app/src/main/java/br/com/softspend/app/app/ArranqueAlternativo.kt:19` — **1 vez** — Composable functions that return Unit should start with an uppercase letter. **Fica**, porque é convenção de nome de função `@Composable`; não há comportamento errado, e renomear seria só estilo.
- `ComposableNaming` — Warning/Correctness — `app/src/debug/java/br/com/softspend/app/debug/ModoDemo.kt:124` — **1 vez** — Composable functions that return Unit should start with an uppercase letter. **Fica**, porque é convenção de nome de função `@Composable`; não há comportamento errado, e renomear seria só estilo.
- `ModifierParameter` — Warning/Correctness — `app/src/main/java/br/com/softspend/app/scenes/DetalheGastoView.kt:386` — **1 vez** — Modifier parameter should be named modifier. **Fica**, porque é convenção de nome de parâmetro `Modifier` em função `@Composable`; não há comportamento errado, e renomear seria só estilo.
- `ModifierParameter` — Warning/Correctness — `app/src/main/java/br/com/softspend/app/scenes/DetalheGastoView.kt:402` — **1 vez** — Modifier parameter should be named modifier. **Fica**, porque é convenção de nome de parâmetro `Modifier` em função `@Composable`; não há comportamento errado, e renomear seria só estilo.
- `ModifierParameter` — Warning/Correctness — `app/src/main/java/br/com/softspend/app/scenes/NewCicloView.kt:492` — **1 vez** — Modifier parameter should be named modifier. **Fica**, porque é convenção de nome de parâmetro `Modifier` em função `@Composable`; não há comportamento errado, e renomear seria só estilo.
- `ObsoleteSdkInt` — Warning/Performance — `app/src/main/res/mipmap-anydpi-v26:—` — **1 vez** — This folder configuration (`v26`) is unnecessary; `minSdkVersion` is 26. Merge all the resources in this folder into `mipmap-anydpi`. **Fica**, porque é limpeza opcional de recurso redundante (`minSdkVersion` já é 26), categoria Performance, sem defeito real apontado.
- `UseKtx` — Warning/Productivity — `app/src/main/java/br/com/softspend/app/services/ComprovanteOCRLocal.kt:66` — **1 vez** — Use the KTX extension function `Bitmap.scale` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.
- `UseKtx` — Warning/Productivity — `app/src/main/java/br/com/softspend/app/viewmodels/LancarGastoViewModel.kt:871` — **1 vez** — Use the KTX extension function `Bitmap.scale` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.
- `UseKtx` — Warning/Productivity — `app/src/debug/java/br/com/softspend/app/debug/ModoDemo.kt:402` — **1 vez** — Use the KTX function `createBitmap` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.
- `UseKtx` — Warning/Productivity — `app/src/main/java/br/com/softspend/app/services/MoedaNaTela.kt:90` — **1 vez** — Use the KTX extension function `SharedPreferences.edit` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.
- `UseKtx` — Warning/Productivity — `app/src/main/java/br/com/softspend/app/services/NotaFiscal.kt:81` — **1 vez** — Use the KTX extension function `Bitmap.scale` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.
- `UseKtx` — Warning/Productivity — `app/src/main/java/br/com/softspend/app/services/NotaFiscal.kt:120` — **1 vez** — Use the KTX extension function `Bitmap.scale` instead? **Fica**, porque é sugestão de conveniência KTX/estilo Kotlin (`Productivity`); o código atual é válido e o aviso não aponta um caso real.

### Correção feita e efeito visível

`bundle.language.enableSplit = false` foi ligado em `app/build.gradle.kts`. Isso não muda nada em celular já configurado em português. Em celular configurado em outro idioma, a correção preserva o comportamento especificado: o calendário de Ida/Volta continua em português também quando o app é instalado pelo App Bundle da Play. É um defeito específico do empacotamento Android; **não gera tarefa gêmea no iPhone**. A contrapartida é abrir mão da separação de recursos por idioma no App Bundle, conforme a própria orientação do lint para troca de idioma em tempo de execução.

Nenhuma outra correção foi feita: não houve `Error`/`Fatal`; não houve aviso de Security/Accessibility; os demais avisos de Correctness eram versões de biblioteca/ferramenta ou convenção de nome, e os avisos de Productivity/Performance eram sugestões de estilo ou limpeza.

## 2. Arquivos de `app/src/main/java` sem citação em testes

Foram comparados **165 arquivos Kotlin de produção** com **170 arquivos Kotlin de teste** (`app/src/test` + `app/src/androidTest`). Como a pergunta fala em citação **pelo nome da classe**, o critério literal foi: procurar, como identificador exato no texto dos testes, o nome base do arquivo e os tipos de topo declarados nele (`class`, `interface`, `object`, `typealias`). Comentários e strings contam nesse critério literal. Os caminhos da lista omitem o prefixo comum `app/src/main/java/br/com/softspend/app/`. Funções e propriedades auxiliares com nomes diferentes do arquivo não contam; por isso a lista é uma triagem estática, não cobertura de código.

### Lista literal: 25 arquivos

- `componentes/AlertaPendencia.kt` — nomes procurados: `AlertaPendencia`.
- `componentes/AvatarIniciais.kt` — nomes procurados: `AvatarIniciais`. Observação: a função `iniciaisDoNome` é citada e testada diretamente.
- `componentes/BarrasPorDia.kt` — nomes procurados: `BarrasPorDia`.
- `componentes/Botoes.kt` — nomes procurados: `Botoes`.
- `componentes/CampoAcesso.kt` — nomes procurados: `CampoAcesso`.
- `componentes/CampoFormulario.kt` — nomes procurados: `CampoFormulario`.
- `componentes/FaixaPendentes.kt` — nomes procurados: `FaixaPendentes`.
- `componentes/FalhaDeLeitura.kt` — nomes procurados: `FalhaDeLeitura`.
- `componentes/LarguraLegivel.kt` — nomes procurados: `LarguraLegivel`.
- `componentes/LinhaGasto.kt` — nomes procurados: `LinhaGasto`. Observação: a função `rotuloAcessivelLinhaGasto` é citada e testada diretamente.
- `componentes/LinksLegais.kt` — nomes procurados: `LinksLegais`.
- `componentes/MenuDeMoedas.kt` — nomes procurados: `MenuDeMoedas`.
- `componentes/RequisitosSenha.kt` — nomes procurados: `RequisitosSenha`.
- `componentes/Selo.kt` — nomes procurados: `Selo`, `EstiloSelo`.
- `componentes/SimboloBilhete.kt` — nomes procurados: `SimboloBilhete`.
- `componentes/ValorMonetario.kt` — nomes procurados: `ValorMonetario`.
- `models/APIErrorResponse.kt` — nomes procurados: `APIErrorResponse`.
- `models/PrevisaoViagem.kt` — nomes procurados: `PrevisaoViagem`. Observação: as funções `previsaoDoFim` e `frasePrevisao` são citadas e testadas diretamente.
- `network/APIConfig.kt` — nomes procurados: `APIConfig`.
- `services/Biometria.kt` — nomes procurados: `Biometria`.
- `viewmodels/ErroDeLeitura.kt` — nomes procurados: `ErroDeLeitura`.
- `widget/SoftSpendHojeWidget.kt` — nomes procurados: `SoftSpendHojeWidget`, `SinalDoWidget`, `AvisadorDoGlance`. Observação: as funções `deveMostrarPrevisao` e `deveDesenharPrevisao` são citadas e testadas diretamente.
- `widget/TamanhoDoValor.kt` — nomes procurados: `TamanhoDoValor`. Observação: as funções `tamanhoDoValor` e `previsaoCabe` são citadas e testadas diretamente.
- `widget/TextosDoWidget.kt` — nomes procurados: `TextosDoWidget`. Observação: as funções `textosDoWidget` e auxiliares são citadas e testadas diretamente.
- `widget/ViradaDoDiaDoWidget.kt` — nomes procurados: `ViradaDoDiaDoWidget`. Observação: a função `proximaVirada` é citada e testada diretamente.

### Leitura executável da mesma triagem

Sete arquivos da lista literal têm funções auxiliares citadas em teste (as observações acima), embora o nome da classe/arquivo não apareça. Por outro lado, três arquivos ficaram fora da lista literal só porque o nome aparece em comentário ou string, não em código executável:

- `app/ArranqueAlternativo.kt` — aparece só na string do service loader em `IsolamentoDasCapturasTest`;
- `componentes/BarraDeNavegacao.kt` — aparece só em comentário;
- `componentes/CartaoPassagem.kt` — aparece só em comentário.

Se a auditoria completa quiser a fila mais conservadora — nenhum símbolo público de topo citado em código executável, descontando comentários/strings e incluindo funções auxiliares — ela tem **21 arquivos**: os 18 da lista literal sem observação de função, mais esses três. Essa métrica continua sem medir uso indireto: por exemplo, um componente pode ser desenhado dentro de uma tela testada mesmo sem ser nomeado no teste.

## 3. Duração dos comandos

Tempo de relógio medido no shell, incluindo configuração do Gradle e as tarefas dependentes. O `--console=plain` usado na medição só muda a formatação da saída.

| Comando | Execução | Duração | Saída | Observação |
|---|---:|---:|---:|---|
| `./gradlew testDebugUnitTest` | primeira, na base antes da correção | 246.693 ms (4min 6,7s) | 0 | 82 tarefas executadas; compilação completa e release exigido pelo teste |
| `./gradlew testDebugUnitTest` | final, depois da correção | 101.462 ms (1min 41,5s) | 0 | testes executados; compilação aproveitada em cache |
| `./gradlew lintDebug` | primeira, na base antes da correção | 94.688 ms (1min 34,7s) | 0 | 9 tarefas executadas, 23 em cache |
| `./gradlew lintDebug` | final, depois da correção | 4.481 ms (0min 4,5s) | 0 | relatório e análises já em cache; serviu como confirmação, não como medida de análise completa |

## Resultado dos testes

A suíte final de `testDebugUnitTest` terminou com 1.834 testes em 150 classes, todos verdes. O tempo somado dos XMLs de teste foi 85,498s; o restante do tempo de relógio é configuração/agendamento do Gradle e a avaliação da dependência `assembleRelease`. A compilação ainda emite avisos Kotlin de deprecação e um cast não verificado, mas esses avisos não são ocorrências do Android Lint e não foram alterados porque a tarefa limita correções aos defeitos provados pelo lint.
