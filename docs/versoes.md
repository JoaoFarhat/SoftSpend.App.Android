# Envio por versões (Android e iOS)

Estado: 08/12/2026. **Só documento**: nada aqui muda o app nem cria pipeline. Decisão do usuário em 08/12: a loja **não** é
atualizada a cada PR. O código entra na `main` o tempo todo; uma versão só vai para a loja quando é **fechada**, e o envio é
**disparado à mão** numa pipeline do Azure DevOps. O mesmo processo vale para o iPhone.

Este documento **substitui** o que `docs/lancamento-play-store.md` dizia sobre o envio: a tarefa 10b (workflow
`.github/workflows/lancamento.yml`) e a pergunta Q4 ("manual ou GitHub Actions") passam a ser a pipeline do §5 abaixo. O resto daquele
documento (esquema de `versionCode`, assinatura, R8, ficha, teste interno) continua valendo.

## 1. Ponto de partida (conferido em 08/12)

- O SoftSpend **não tem pipeline nem espelho no Azure DevOps**. Hoje só há GitHub Actions: `.github/workflows/android.yml` (testes e
  APKs, a cada PR e push na `main`) e, no repositório do iPhone/servidor, `ios.yml` e `ios-reteste.yml`.
- Nada gera pacote de loja nem envia. `app/build.gradle.kts` ainda tem `versionCode = 1` e `versionName = "1.0"` fixos (a tarefa 10a cria
  o `version.properties`, ver `lancamento-play-store.md` §3). No iPhone: `MARKETING_VERSION = 1.0` e `CURRENT_PROJECT_VERSION = 1` no
  `SoftexVamo/SoftSpend.xcodeproj/project.pbxproj`.
- O Safeel já fez o mesmo (`Safeel.App.Front.Android/docs/versoes.md` e `azure-pipelines.yml`, só sob pedido). Aqui seguimos o mesmo
  molde, com duas diferenças: o SoftSpend usa o esquema de `versionCode` próprio (§4) e o iPhone mora no repositório do servidor.

## 2. O documento de cada versão

### 2.1 Onde fica

- **Android:** `docs/versoes/<número>.md` neste repositório, por exemplo `docs/versoes/1.0.0.md`.
- **iPhone:** `docs/versoes/ios-<número>.md` no repositório do SoftSpend (`C:/Users/joaof/Documents/GitHub/SoftSpend`), que também tem o
  servidor. O prefixo `ios-` evita confundir com mudanças só do servidor.
- O número tem sempre 3 partes (`MAJOR.MINOR.PATCH`), igual ao `versionName`. Android e iPhone têm documentos separados; o número é o
  mesmo quando a mudança é a mesma nos dois.
- **Existe um único documento aberto por app** (situação "juntando mudanças"). Os já enviados não se editam.

### 2.2 Modelo

Copiar para `docs/versoes/<número>.md` e preencher. É o "Modelo — Documento de versão" aprovado em 08/12; o texto em português simples,
sem nome de arquivo nem sigla, porque quem lê é o dono do produto.

```markdown
# SoftSpend Android — Versão <número>

Situação: juntando mudanças | fechada | enviada à loja em <data>

## O que muda para quem usa
Este texto também serve para as "Novidades" da loja.

- <mudança em uma frase simples>

## Correções

- <o problema que a pessoa via>

## Antes de enviar

- [ ] Servidor: <banco, configuração ou publicação necessária, ou "nada">
- [ ] Testes automáticos verdes na versão fechada
- [ ] Testar no aparelho: <2 a 5 coisas desta versão>
- [ ] Ficha da loja e política de privacidade: <o que mudou, ou "nada">

## Envio

- [ ] Você dispara a pipeline no Azure
- PRs incluídos: <números>

## Ficou para a próxima

- <o que saiu desta versão e por quê>
```

No iPhone, o título é "SoftSpend iPhone" e o item de testes diz "no aparelho (TestFlight)".

### 2.3 Regras de escrita

- **Entra** no documento o que a pessoa vê ou o defeito que ela sentia. PR só interno (teste, limpeza, documento) **não** entra.
- "O que muda" tem no máximo 1 frase por item e serve de texto das "Novidades" da loja (limite do Google Play: 500 caracteres; conferir a
  contagem ao fechar).
- Uma mudança que depende do servidor aparece em "Antes de enviar → Servidor", não só em "O que muda".
- Cada PR incluído tem o número em "PRs incluídos", para o fechamento conferir contra o `git log`.

## 3. Como a versão é fechada

1. **Juntando mudanças** (situação inicial). Quando um PR muda algo visível ou corrige um defeito, a linha dele entra no documento
   aberto e o número do PR entra em "PRs incluídos". Quem faz: a Vixyt/o Claude na revisão do PR, **num PR curto só do documento**
   logo depois do merge. O Devin não edita o documento (evita conflito entre PRs paralelos).
2. **Decidir fechar.** O usuário diz "fecha a versão X". O Claude confere o documento contra os PRs da `main` desde a tag anterior
   (`git log android-v<anterior>..main`) e escreve o que sobrar em "Ficou para a próxima". Mudança já na `main` mas que **não** deve
   ir nesta versão (por exemplo, depende de servidor não publicado) é retirada com `git revert` antes do fechamento ou fica atrás de
   chave desligada; a `main` é o que vai para a loja.
3. **PR de fechamento** (Devin). Só mexe em:
   - Android: `version.properties` (`MAJOR`, `MINOR`, `PATCH`, `REBUILD`; o `versionCode` é calculado, ver `lancamento-play-store.md` §3).
   - iPhone: `MARKETING_VERSION` e `CURRENT_PROJECT_VERSION` nos três lugares do `project.pbxproj`.
   - O documento: a situação passa para "fechada".
   Depois do merge, a `main` recebe a tag `android-v<número>` (ou `ios-v<número>`), feita pela Vixyt.
4. **Antes de enviar.** O usuário e o Claude marcam a lista do documento: servidor pronto, testes verdes na versão fechada (pipeline
   do §5 sem `enviar`), teste no aparelho, ficha da loja e política de privacidade.
5. **Envio.** O usuário dispara a pipeline (§5) com `enviar` marcado e o número da versão. Depois do envio, o documento muda para
   "enviada à loja em <data>", o Claude registra a linha versão → commit → data → `versionCode` na nota do projeto, e o próximo
   documento abre.
6. **Reenvio do mesmo número** (empacotamento errado, envio recusado): só sobe `REBUILD` (Android) ou o número de build (iPhone); o
   `versionName` e o documento não mudam. A loja recusa número de build repetido.
7. **Correção urgente** depois do envio é versão nova (por exemplo 1.0.1), com documento próprio. Nunca se edita versão enviada.

## 4. Regras que a pipeline e o fechamento seguem

- O número de build **só sobe**, nunca repete, mesmo de envio recusado.
- O que vai para a loja é **sempre o commit da tag** da versão fechada, nunca a ponta da `main` do momento.
- Nenhum segredo no repositório: chave de envio, senha e chave de API só nas variáveis secretas e nos arquivos seguros do Azure.
  Nada disso aparece em log (usar variável secreta, não `echo`).
- A pipeline **nunca** publica em produção: o Android vai para o **teste interno** do Google Play e o iPhone para o **TestFlight**. Passar
  para produção (20% e depois 100%, ver `lancamento-play-store.md` §7) é sempre decisão do usuário no console da loja.

## 5. A pipeline no Azure DevOps

### 5.1 Pré-requisitos (nada disso existe ainda)

- **[Você]** Um projeto no Azure DevOps para o SoftSpend e um repositório espelho de cada repositório do GitHub (Android e SoftSpend).
  Como no Safeel: a `main` do GitHub é copiada para o Azure depois de cada merge (a Vixyt copia); o GitHub segue sendo onde se faz PR.
- **[Você]** Criar a pipeline de cada repositório ("New pipeline" apontando para o `azure-pipelines.yml` da raiz) e dar permissão ao
  "Build Service" de ler o repositório e de criar tags.
- **[Você]** Guardar os segredos na "Library"/"Secure files" do Azure (§5.4), nunca no chat ou no Git.
- A pipeline só roda **à mão** ("Run pipeline"): `trigger: none` e `pr: none`. Motivo (igual ao Safeel): os minutos grátis do Azure
  não aguentam rodar a cada PR; os testes de cada PR continuam no GitHub Actions e no PC do Devin.

### 5.2 Android (`azure-pipelines.yml` na raiz do repositório Android)

Parâmetros, todos com padrão que **não envia nada**:

| Parâmetro | Tipo | Padrão | Para quê |
| --- | --- | --- | --- |
| `versao` | texto | vazio | número da versão a enviar (`1.0.0`); obrigatório se `enviar` estiver marcado |
| `enviar` | caixa | desmarcada | gera o AAB assinado e envia ao teste interno |

Tarefas, na ordem (cada uma falha a pipeline se falhar):

1. **Conferir parâmetros.** Se `enviar` e `versao` vazia: para. Se `enviar`, confere que o commit sendo construído tem a tag
   `android-v<versao>`; sem a tag, para ("feche a versão antes").
2. **Conferir o número.** Lê `version.properties`, monta `MAJOR.MINOR.PATCH` e recusa se for diferente de `versao`. Mostra o `versionCode`
   calculado (não é segredo).
3. **JDK 17** (`JavaToolInstaller@0`, como no Safeel).
4. **Testes e conferência de lint** (`Gradle@3`: `testDebugUnitTest lintDebug assembleDebug`), com o resultado dos testes publicado.
5. **Chave de envio.** Só com `enviar`: baixa o `.jks` do "Secure files" (`DownloadSecureFile@1`) e as senhas das variáveis secretas
   para variáveis de ambiente do passo seguinte, no formato que o PR #38 (assinatura da versão da loja) lê; o arquivo é apagado no
   fim, mesmo se o passo falhar.
6. **Pacote.** Só com `enviar`: `bundleRelease` (AAB assinado). Sem `enviar`: `assembleRelease`, só para conferir que compila.
7. **Conferir o pacote.** `jarsigner -verify` no AAB; conferir que `versionCode` e `versionName` do AAB (via `bundletool dump
   manifest`) batem com o passo 2; conferir que o certificado é o da chave de envio, não o de debug.
8. **Guardar os artefatos.** AAB e `mapping.txt` do R8 (`app/build/outputs/mapping/release/mapping.txt`) como artefato da pipeline
   (retenção máxima do Azure) e, **[Você]**, uma cópia fora do Azure em `releases/<versionCode>/` (sem o mapa, o erro dessa versão nunca
   mais é legível; ver `lancamento-play-store.md` §4).
9. **Enviar ao teste interno.** Só com `enviar`: a tarefa **Google Play Publish** (`GooglePlayRelease@4`, da extensão "Google Play" do
   Visual Studio Marketplace), faixa `internal`, com a conta de serviço da Play (JSON) no "Secure files". A extensão é de terceiro:
   o Devin confere no dia que ela está mantida e que pede só a permissão de "Liberar para teste interno"; se não estiver, a alternativa
   é o script `fastlane supply`/a API `androidpublisher` num passo de shell, com o mesmo JSON.

### 5.3 iPhone (`azure-pipelines.yml` na raiz do repositório do SoftSpend)

Mesmos parâmetros `versao` e `enviar`. O iPhone precisa de um agente **macOS** (`vmImage: 'macOS-latest'`); os minutos de macOS são
os mais caros do Azure, por isso o padrão não roda nada.

1. **Conferir parâmetros e tag** (`ios-v<versao>`), como no Android.
2. **Conferir o número.** Lê `MARKETING_VERSION` do `project.pbxproj` (todos os alvos iguais) e recusa se for diferente de `versao`.
3. **Testes** (`xcodebuild test`, o mesmo destino do `ios.yml`).
4. **Certificado e perfil.** Só com `enviar`: instala o certificado de distribuição e o perfil de provisionamento do "Secure files"
   (`InstallAppleCertificate@2` e `InstallAppleProvisioningProfile@1`); senhas em variáveis secretas; o keychain temporário é
   apagado no fim.
5. **Archive e exportação** (`xcodebuild archive` e `-exportArchive`, método `app-store`), com `CURRENT_PROJECT_VERSION` maior do que o
   último enviado (o usuário confere no App Store Connect antes do fechamento; a loja recusa número repetido).
6. **Enviar ao TestFlight.** Só com `enviar`: `xcrun altool`/`xcrun notarytool`-equivalente do Xcode instalado, ou a tarefa **App Store
   Release** (`AppStoreRelease@1`), com a chave da App Store Connect (arquivo `.p8`, ID da chave e ID do emissor, em variáveis
   secretas). Nunca publica na App Store: depois do TestFlight, a submissão para revisão é feita pelo usuário no App Store Connect.
7. **Guardar** o `.ipa` e o `.dSYM` como artefato.

Nota: o iPhone já tem a documentação de envio manual em `docs/roteiro-envio.md` e `docs/loja.md` do repositório do SoftSpend; a
pipeline automatiza só os passos de empacotar e enviar ao TestFlight, e esses documentos continuam sendo a lista do que preencher na
App Store Connect.

### 5.4 Segredos que o usuário precisa criar (sem eles a pipeline não envia)

| Segredo | Onde fica no Azure | De onde vem |
| --- | --- | --- |
| Chave de envio `.jks` | Secure file | tarefa do PR #38 / `lancamento-play-store.md` §4 (guardar em 2 lugares) |
| Senhas do `.jks` e alias | Variáveis secretas | quem criou a chave |
| Conta de serviço da Play (JSON) | Secure file | Play Console → Configuração → Acesso à API |
| Certificado de distribuição Apple (`.p12`) e senha | Secure file + variável secreta | conta Apple paga |
| Perfil de provisionamento | Secure file | portal Apple Developer |
| Chave da App Store Connect (`.p8`, ID da chave, ID do emissor) | Secure file + variáveis secretas | App Store Connect → Usuários e acesso |

## 6. Tarefas

**[Devin]** (cada uma vira um PR; as duas pipelines dependem de o usuário ter criado o espelho, §5.1):

- **12a — versão e fechamento no Android.** Depois da 10a (`version.properties`). Script ou tarefa Gradle que imprime o `versionName` e
  o `versionCode` calculados (usada na pipeline) e modelo `docs/versoes/_modelo.md` com o §2.2; abre `docs/versoes/1.0.0.md`
  ("juntando mudanças") com o que já está na `main`. **Pronto quando** os testes passam e o documento lista só mudanças visíveis.
- **12b — `azure-pipelines.yml` do Android.** §5.2, sem o passo 9 e com `enviar` só até o AAB assinado (o envio à Play depende da
  conta). **Pronto quando** uma execução à mão sem `enviar` passa e uma com `enviar` e uma chave descartável gera o AAB e o
  `jarsigner -verify` passa; nenhuma senha aparece no log.
- **12c — passo de envio à Play.** Só depois de a conta da Play e a conta de serviço existirem. §5.2 passo 9.
- **12d — `azure-pipelines.yml` do iPhone** (repositório do SoftSpend). §5.3, sem o passo 6 até a conta Apple e a chave existirem;
  `docs/versoes/ios-1.0.0.md` e `docs/versoes/_modelo.md`. Os arquivos `ios.yml` e `ios-reteste.yml` do GitHub continuam.
- **12e — remover a tarefa 10b antiga.** Atualizar `lancamento-play-store.md` §8 (Q4) e §9 (10b) para apontar para este documento.

**[Você]**:

- **13a.** Criar o projeto e os dois repositórios espelho no Azure DevOps e dar ao "Build Service" leitura e criação de tags (§5.1).
- **13b.** Criar as duas pipelines no Azure apontando para o `azure-pipelines.yml` de cada repositório.
- **13c.** Criar os segredos do §5.4 (os da Play dependem da conta, a 11b de `lancamento-play-store.md`; os da Apple, da conta paga).
- **13d.** Dizer "fecha a versão X" quando quiser enviar; disparar a pipeline com `enviar` e o número.

**[Vixyt/Claude]** (rotina, sem tarefa): copiar a `main` ao espelho depois de cada merge; manter o documento aberto; criar a tag no
fechamento.

Ordem: 12a → 12b → 12c; 12d em paralelo; 13a e 13b antes de rodar qualquer pipeline.

## 7. Perguntas para o usuário

- **Q1.** Android e iPhone andam **juntos no mesmo número** (1.0.0 nos dois) ou cada um no seu ritmo? Recomendação: mesmo número
  quando a mudança é a mesma, ritmos independentes quando não for (como está escrito aqui).
- **Q2.** A pipeline do iPhone usa agente macOS do Azure (minutos pagos depois do grátis) ou um Mac seu? Recomendação: começar no Azure,
  só ao enviar; os testes do iPhone seguem no GitHub Actions.
