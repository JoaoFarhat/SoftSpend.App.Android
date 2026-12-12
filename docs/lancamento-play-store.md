# Fase 10 — Envio para a Play Store

Estado: 08/12/2026. **Só documento**: nada aqui muda o app. Escrito sem a conta do Google Play; os passos que dependem dela
estão marcados **[Você]**. Fontes dos fatos: o código desta main, `docs/comprovante-android.md` §11, `docs/open-finance-e-atalhos-android.md`,
e, no repositório do iPhone/servidor (`C:/Users/joaof/Documents/GitHub/SoftSpend`), `docs/loja.md`, `docs/roteiro-envio.md`,
`docs/legal/politica-de-privacidade.md` e `SoftexVamo/PrivacyInfo.xcprivacy`.

**Regra deste documento:** o formulário "Segurança dos dados" e a política têm de dizer o que o **código faz**. Cada resposta abaixo
cita de onde veio. Se uma fase futura mudar o comportamento (Play Billing, entrar com Google), a tarefa 10a reconfere este quadro.

## 0. O que o app faz com os dados (resumo conferido no código)

| Fato | Onde está |
| --- | --- |
| Conta própria com e-mail e senha; nome, nome de usuário e e-mail ficam no aparelho e no servidor; tokens só no Keystore. | fase 2 (`AuthService`, `CofreDeTokens`) |
| Viagens, dias e gastos (título, valor, categoria, data) ficam no Room e sobem ao servidor (`softspend.com.br`, HTTPS). | `docs/sync-android.md` |
| Foto do comprovante: cifrada (AES-256-GCM, chave `softspend.comprovante` no Keystore) em `noBackupFilesDir`; **sobe ao servidor** como anexo do gasto. | `comprovante-android.md` D1, D2, §6 |
| Leitura **no aparelho** (ML Kit, modelo embutido): a imagem e o texto lidos **não saem do aparelho por causa dessa leitura**. | D3, §5.2 |
| Leitura **no servidor** (`POST /gastos/extrair`), que repassa ao Claude (Anthropic): **só com o "sim"** do consentimento "Leitura automática". Recusou = só a leitura local. | §5.3, §5.4 |
| Importar fatura (PDF, OFX, CSV): o arquivo vai ao servidor e, com o aviso aceito, ao Claude (Anthropic); a senha do PDF nunca em log. | §9 |
| Câmera: permissão `CAMERA` opcional (`uses-feature required="false"`); galeria pelo seletor do sistema, **sem** permissão de armazenamento. | D5 |
| Notificação local do aviso de diária (`POST_NOTIFICATIONS`, fase 6a); widget com valores (fase 9c). Nada disso sai do aparelho. | `open-finance-e-atalhos-android.md` D2, `paridade-android.md` §3 |
| Sem anúncios, sem rastreamento, sem SDK de análise ou de falhas (nenhum Firebase/Crashlytics/Analytics em `libs.versions.toml`). | `app/build.gradle.kts` |
| `allowBackup="false"` e regras de extração vazias: nada vai para o backup do Google. | `AndroidManifest.xml` |
| Apagar a conta dentro do app (Perfil → Apagar conta): `DELETE /auth/conta` e depois apaga banco, notas, fila e preferências locais. | fase 2c, `sair-e-apagar-conta.md` |

Permissões finais esperadas no manifesto mesclado: `INTERNET`, `ACCESS_NETWORK_STATE`, `CAMERA` (opcional), `POST_NOTIFICATIONS`.
Nenhuma permissão restrita pela Play (nada de `READ_MEDIA_*`, SMS, localização, contatos, `QUERY_ALL_PACKAGES`).

## 1. Formulário "Segurança dos dados" (Play Console → Conteúdo do app)

### 1.1 Perguntas gerais

| Pergunta | Resposta | Por quê |
| --- | --- | --- |
| O app coleta ou compartilha dados de usuário obrigatórios? | **Sim** | conta, gastos e comprovantes vão ao servidor |
| Todos os dados são criptografados em trânsito? | **Sim** | só HTTPS (`BASE_URL` = `https://softspend.com.br`) |
| Os usuários podem pedir a exclusão dos dados? | **Sim** | no app (Perfil → Apagar conta) **e** por e-mail (§1.4) |
| Segue a política "Famílias"? | Não | público 18+ (Termos) |
| Validação independente de segurança (MASA)? | Não | |

### 1.2 Tipos de dados (marcar só estes; todos: **coletado = sim, compartilhado = não**, **obrigatório** salvo onde está dito)

Finalidade de todos: **"Funcionalidade do app"** (e "Gerenciamento de conta" onde está dito). Nenhum para publicidade, marketing ou análise.

| Categoria da Play | Tipo | Finalidade | Opcional? | Origem no código |
| --- | --- | --- | --- | --- |
| Informações pessoais | Nome | Funcionalidade, Gerenciamento de conta | Obrigatório | cadastro (`RegisterView`) |
| Informações pessoais | Endereço de e-mail | Funcionalidade, Gerenciamento de conta | Obrigatório | cadastro e login |
| Informações pessoais | IDs de usuário (id da conta e nome de usuário) | Funcionalidade, Gerenciamento de conta | Obrigatório | `User` |
| Informações financeiras | Outras informações financeiras (valores dos gastos e das compras da fatura) | Funcionalidade | Obrigatório | gastos; fatura |
| Fotos e vídeos | Fotos (foto do comprovante) | Funcionalidade | **Opcional** (dá para lançar sem foto) | §6 do `comprovante-android.md` |
| Arquivos e documentos | Arquivos e documentos (fatura PDF/OFX/CSV) | Funcionalidade | **Opcional** | §9 |
| Atividade no app | Outro conteúdo gerado pelo usuário (viagens, títulos de gasto, categorias, texto lido do comprovante) | Funcionalidade | Obrigatório | gastos e viagens |

**Não marcar (o app não coleta):** localização, contatos, mensagens/SMS, áudio, calendário, saúde, histórico de navegação, pesquisas
no app, apps instalados, ID de publicidade, dados de pagamento (número de cartão), informações de cartão.

**Pendente da fase 8 (Play Billing):** quando a assinatura existir, acrescentar "Informações financeiras → Histórico de compras"
(o servidor guarda o token da compra; é o que o iOS já declara como `PurchaseHistory`). Sem a fase 8 na versão enviada, não marcar.

### 1.3 Pontos que pedem decisão ou conferência no dia de preencher

- **Anthropic é "compartilhar"?** Recomendação: **não marcar compartilhamento**. A Play exclui o repasse a um *prestador de serviço que
  processa em nome do desenvolvedor* e o envio iniciado pela pessoa com consentimento; o servidor chama o Claude (Anthropic) só com o "sim" e só
  para ler o gasto (política §3 do iOS: serviço pago, sem treino). O risco do contrário é uma revisão mais rígida; o risco de marcar
  sem precisar é só texto a mais. **Pergunta Q1 para você** (§8). Seja qual for a escolha, a política (§2) cita a Anthropic como
  destinatária.
- **ML Kit coleta diagnóstico?** A página de divulgação do ML Kit (`developers.google.com/ml-kit/android-data-disclosure`, última
  modificação 14/05/2025 na busca de 08/12) diz que os SDKs do ML Kit coletam informações do dispositivo e métricas de desempenho
  para diagnóstico e análise, sem repassar a terceiros. **Recomendação:** marcar "Informações do app e desempenho → Diagnóstico",
  coletado, não compartilhado, finalidade "Análise". A tarefa 10a abre a página no dia, confere a linha de `text-recognition` 16.0.1
  e anota a data no PR. (A leitura da imagem em si continua no aparelho.)
- **Declaração de "recursos financeiros"** (Conteúdo do app): o SoftSpend só registra gastos; não empresta, não move dinheiro, não é
  banco nem carteira. Escolher a opção de "nenhum recurso financeiro" (ou a de controle de despesas, se a lista tiver). Conferir o
  texto da lista no dia.
- **Anúncios:** "Não contém anúncios". **ID de publicidade:** "Não usa". **Público-alvo:** 18+ (como nos Termos). **Classificação
  de conteúdo:** responder "não" a tudo; resultado esperado "Livre" ou equivalente.

### 1.4 Exclusão de dados (a Play exige uma página na web)

Apps com conta precisam de um **link público** que explique como pedir a exclusão, mesmo sem abrir o app. Usar
`https://softspend.com.br/privacidade#excluir-conta` (âncora nova na política, §2.7) com: passo a passo no app, e o pedido por
`privacidade@softspend.com.br` para quem já desinstalou; prazo de 30 dias (igual ao iOS); o que é guardado por lei (registros
fiscais, 5 anos). A âncora é parte da tarefa [Devin] 10c.

## 2. Política de privacidade (página única para iPhone e Android)

Hoje existe `docs/legal/politica-de-privacidade.md` no repositório do iPhone/servidor (publicada em `/privacidade`; o app já abre
essa URL em `LinksLegais.privacidade`). **Não criar uma segunda política**: ajustar a atual para cobrir as duas lojas. O texto abaixo
diz o que muda; a tarefa 10c leva isso ao repositório do SoftSpend.

### 2.1 Linhas novas ou trocadas na tabela "Quais dados coletamos" (§2 da política)

| Dado | Para que serve | De onde vem |
| --- | --- | --- |
| Foto de comprovante | Guardar a nota no gasto. Fica cifrada no seu celular e uma cópia vai ao servidor. Com o seu "sim" na Leitura automática, é lida por IA (Claude (Anthropic)) | Você fotografa com a **câmera do app** ou escolhe na galeria |
| Texto lido da foto no próprio celular | Sugerir valor, local e categoria sem internet. **Fica no celular**; não é enviado por causa dessa leitura | Leitura no aparelho (Google ML Kit, modelo embutido) |
| Compra registrada pelo atalho "Registrar gasto" (valor, estabelecimento) | Lançar o gasto na viagem, se você ativou o atalho | O atalho do Android, por ação sua |
| Identificadores da compra no Google Play | Saber se a assinatura está ativa | Google Play, na compra (só quando a assinatura chegar ao Android) |

Tirar do Android o que é só da Apple ("Apple Pay", "Identificadores da compra na Apple") **sem apagar do iOS**: a tabela passa a ter
uma coluna "iPhone / Android" ou frases "no iPhone … / no Android …".

### 2.2 Câmera e comprovante (novo §2.1 "Câmera, fotos e comprovantes")

Texto proposto, para colar:

> **Câmera.** O app pede acesso à câmera só quando você toca em "Fotografar comprovante". Sem a permissão, tudo continua
> funcionando: você escolhe uma foto na galeria ou lança o gasto à mão. O app não grava vídeo, não usa o microfone e não lê a sua galeria
> inteira: só o arquivo que você escolher.
>
> **Onde a foto fica.** A foto do comprovante é cifrada no seu celular com uma chave que fica no cofre do Android (Keystore) e não sai
> do aparelho. Ela não vai para o backup do Google. Uma cópia cifrada em trânsito (HTTPS) é guardada no servidor, junto do gasto, para
> você ver o comprovante em outro aparelho. Apagar o gasto ou a conta apaga a foto.
>
> **Leitura por IA.** A leitura é feita em duas etapas. Primeiro, **no seu celular**, o app lê o texto da foto (Google ML Kit, sem
> enviar a imagem). Depois, **só se você aceitou a "Leitura automática"**, o servidor envia a foto à Anthropic (Claude) para preencher o
> gasto. Você pode recusar, ou desligar depois em Perfil → Leitura automática, e continuar lançando à mão.

### 2.3 Quem recebe os dados (§3)

Acrescentar: **Google Play** (assinatura, quando existir) e **Google ML Kit** ("a leitura do texto no celular pode enviar ao Google
informações técnicas de funcionamento, como modelo do aparelho e desempenho, sem o conteúdo da foto"). Manter Anthropic e AWS.

### 2.4 Segurança (§6)

Trocar "Login guardado no Keychain" por "Login guardado no cofre do aparelho (Keychain no iPhone, Keystore no Android)" e
acrescentar "Fotos de comprovante cifradas no aparelho".

### 2.5 Notificações e widget (novo parágrafo)

> O app pode mostrar avisos de diária (notificação local, criada no próprio celular; você escolhe se permite) e um widget na tela
> inicial com **valores** (quanto sobra e quanto gastou hoje), sem título nem lista de compras. Em celulares que mostram widgets
> na tela de bloqueio, esses valores podem aparecer sem desbloquear.

### 2.6 Direitos e exclusão (§5)

Trocar "Excluir conta" por "Perfil → Apagar conta" (o texto do app) e citar a exclusão pelo e-mail.

### 2.7 Âncora `#excluir-conta` (§1.4 acima)

### 2.8 Campos do Console ligados à política

Console → Conteúdo do app → **Política de Privacidade**: `https://softspend.com.br/privacidade`. Conferir, antes de enviar, que a URL abre
sem login, está em português, e **cita o nome do app e a PURPTECH como responsável** (a Play recusa política que não nomeia o desenvolvedor).

## 3. `versionCode` e `versionName`

Hoje: `versionCode = 1`, `versionName = "1.0"` fixos em `app/build.gradle.kts`.

**Esquema** (um número só, sempre crescente; a Play recusa repetido, inclusive de envio rejeitado):

```
versionCode = MAJOR * 1_000_000 + MINOR * 10_000 + PATCH * 100 + REBUILD
```

| `versionName` | `REBUILD` | `versionCode` |
| --- | --- | --- |
| 1.0.0, 1º envio | 1 | 1000001 |
| 1.0.0, reenvio (mesma versão, correção de empacotamento) | 2 | 1000002 |
| 1.0.1 | 1 | 1000101 |
| 1.1.0 | 1 | 1010001 |
| 2.0.0 | 1 | 2000001 |

- `MINOR` e `PATCH` vão de 0 a 99; `REBUILD` de 1 a 99. O teto da Play é 2.100.000.000: sobram ~2.000 versões maiores.
- **Onde mora:** um arquivo `version.properties` na raiz (`MAJOR`, `MINOR`, `PATCH`, `REBUILD`), lido pelo `app/build.gradle.kts`, que
  calcula `versionCode` e monta `versionName = "MAJOR.MINOR.PATCH"`. Mudar versão = um PR que só mexe nesse arquivo (e no
  que mudou na loja). O CI não inventa número: nada de `GITHUB_RUN_NUMBER`, para o mesmo commit gerar sempre o mesmo `versionCode`.
- **Continuidade com a versão atual:** como `1000001 > 1`, o salto é permitido e nenhum aparelho de teste fica para trás.
- **Teste de unidade** (na 10a): `calcularVersionCode(1,0,0,1) == 1000001`, `(1,0,1,1) > (1,0,0,99)`, rejeita `PATCH > 99` e
  `REBUILD < 1`; e o `versionName` do `BuildConfig` bate com `version.properties` (já usado por `InicioViewTest`).
- **Regra de processo:** todo AAB enviado à Play (inclusive para o teste interno) tem `versionCode` novo; guardar a tabela
  versão → commit → data na nota do projeto.

## 4. Assinatura, pacote e arquivo de mapeamento do R8

- **Formato:** a Play só aceita **AAB** (`./gradlew bundleRelease`), não APK. O APK `assembleRelease` continua para teste no emulador.
- **Play App Signing** (obrigatório para app novo): o Google guarda a chave de **assinatura**; nós guardamos a chave de **envio**. A
  chave de envio é a da tarefa já aprovada ("assinatura da versão da loja", PR #38: `keystore` fora do Git, lido por variáveis de
  ambiente ou `keystore.properties` ignorado pelo Git). Esta fase **não cria** chave nova nem a põe no repositório.
  - **[Você]** guardar o `.jks` e as senhas em **dois lugares** (gerenciador de senhas e um backup offline). Perder a chave de envio
    exige pedir redefinição ao suporte da Play (dias). Nunca vai para o GitHub, para o chat ou para este repositório.
  - O workflow de lançamento (§9, tarefa 10b) recebe o `.jks` em base64 por *secret* do GitHub, só no ambiente `release`
    (revisor: você).
- **Mapeamento do R8 (`mapping.txt`):** o `release` já liga `isMinifyEnabled = true`. Sem o arquivo, os erros do Play Console
  (ANR/crash) saem ofuscados. Regras:
  - No **AAB**, o AGP já embute o `mapping.txt` e a Play o associa sozinha ao `versionCode`: confirmar no Console, em
    Qualidade do app → Android vitals → Desofuscação, que a versão mostra "arquivo de mapeamento enviado". Se não mostrar,
    enviar à mão o arquivo `app/build/outputs/mapping/release/mapping.txt` (Console → o pacote → Arquivos de desofuscação).
  - **Sempre** guardar `mapping.txt` do release como artefato do workflow (90 dias) **e** numa pasta `releases/<versionCode>/` fora do
    Git (a política de retenção do GitHub apaga; sem o mapa, o crash dessa versão nunca mais é legível).
  - **Símbolos nativos:** o ML Kit traz bibliotecas nativas. Em `release`, `ndk { debugSymbolLevel = "SYMBOL_TABLE" }` (ou `FULL`)
    para o AAB levar os símbolos e a Play não avisar "sem símbolos de depuração".
  - Cada regra do `proguard-rules.pro` já tem comentário (fase "versão da loja"); a 10a só confere que `bundleRelease` passa e que o
    AAB abre num aparelho (`bundletool build-apks --connected-device`).
- **Alinhamento de 16 KB** (exigência da Play para apps que miram Android 15 ou mais, hoje com `targetSdk 36`): conferir que o AAB
  final tem as bibliotecas nativas (ML Kit 16.0.1, CameraX/ExifInterface não têm nativas) alinhadas. A 10a roda o
  `check_elf_alignment` do AOSP (ou o aviso do Android Studio "APK Analyzer") no AAB e, se o ML Kit reclamar, sobe a versão da
  dependência num PR separado. **Não presumir que passa.**
- **`targetSdk`:** 36, já atende a regra "novos apps e atualizações devem mirar Android 16 (API 36) até 31/08/2026" (busca em 08/12;
  reconferir na página de requisitos da Play no dia do envio, o prazo muda todo ano).

Workflow conferido em 09/12/2026 com chave descartável (execução verde: https://github.com/JoaoFarhat/SoftSpend.App.Android/actions/runs/48396428585).

## 5. Ícone e capturas de tela

### 5.1 Ícone

- **Hoje é um provisório:** uma cédula branca com círculo roxo (`drawable/ic_launcher_foreground.xml`, fundo `ic_launcher_background`).
  Não é o ícone do iPhone.
- **Decisão de produto (Q2):** usar o **mesmo desenho do ícone do iPhone** (`AppIcon` do projeto iOS), adaptado: o Android corta o
  ícone em círculo/quadrado arredondado, então o desenho precisa caber na **zona segura** (círculo de 66 dp no meio de 108 dp).
  Quem desenha é **[Você]** (ou quem fez o do iPhone); entrega: o desenho em **SVG ou PNG de 1024×1024**, fundo e figura separados.
- **[Devin]** (10d): converter em `ic_launcher_foreground.xml` (vetor), `ic_launcher_background` (cor ou vetor) e **`ic_launcher_monochrome`**
  (camada única de uma cor, para o ícone temático do Android 13+), apontada no `adaptive-icon` com `<monochrome>`. Conferir no emulador
  com o ícone temático ligado e com formas diferentes (círculo, gota, quadrado).
- **Ícone da loja (arquivo à parte):** PNG 32 bits, **512×512**, até 1 MB, sem cantos arredondados nem sombra (a Play aplica). Gerado
  do mesmo desenho; vai para o Console, não para o app.
- **Imagem de destaque (obrigatória):** PNG ou JPEG, **1024×500**, sem transparência. Proposta: fundo da cor `accentColor`, o nome
  "SoftSpend" e a frase "Veja quanto ainda pode gastar hoje". **[Você]** aprova; o Devin pode gerar a versão simples.

### 5.2 Capturas de tela

- **Quantidade e formato (Play):** celular: **mínimo 2, máximo 8**, PNG ou JPEG de 24 bits sem transparência, lado de 320 a 3840 px
  e proporção de no máximo 2:1. Como o plano promete **celular e tablet**, também **tablet de 7"** e **de 10"** (de 1 a 8 cada;
  sem elas a loja ainda aceita, mas o app não aparece bem na aba de tablets). Conferir os números na página "Visualizações" no dia.
- **Origem:** o iPhone tem o modo `-demo` (só `DEBUG`, `Debug/DemoInicio.swift`, viagem de exemplo "Cuiabá", sem login e sem rede).
  O Android **não tem**. A tarefa **[Devin] 10e** cria o mesmo: um `object ModoDemo` só no `debug` (fora do `release`: o código nem
  compila nele, via `src/debug/`), aberto por `adb shell am start -n …debug/.app.MainActivity --es demo durante`, que carrega a
  viagem de exemplo no Room em memória, sem login e sem rede, nos estados do quadro abaixo. Teste: nenhum arquivo de `src/main/`
  referencia `ModoDemo`; o APK release não tem a classe.
- **Sequência** (mesma do iPhone, §7 de `loja.md`, sem Apple Pay):

| # | Estado `demo` | Mostra | Legenda |
| --- | --- | --- | --- |
| 1 | `durante` | Início: quanto ainda pode gastar hoje | Veja quanto ainda pode gastar hoje |
| 2 | `camera` | Câmera do comprovante | Fotografe a nota fiscal |
| 3 | `confirmar` | Gasto preenchido (ex.: "Spoleto", R$ 43,10) | A leitura preenche, você confere |
| 4 | `todos` | Todos os gastos | Todos os gastos num só lugar |
| 5 | `novaviagem` | Nova viagem com diária de R$ 450 | Crie a viagem e a diária |
| 6 | `aviso` | Aviso de 80% / diária ultrapassada | Alerta antes de estourar a diária |
| 7 | `fechar` | Fechar a viagem | Feche e leve a prestação de contas |
| 8 | `widget` | Widget na tela inicial | O saldo do dia sem abrir o app |

- **Cuidados:** modo claro (uma ou duas em escuro, se quiser); sem dados reais (nome e e-mail inventados); barra de status limpa
  (modo demonstração do sistema: `adb shell settings put global sysui_demo_allowed 1` e os comandos `demo`); emulador Pixel 8
  (celular), Pixel Tablet (10") e um tablet de 7" (ou o redimensionável). Sem moldura de aparelho nem texto sobre a imagem na v1
  (a legenda do quadro vai só no texto da loja).

## 6. Ficha da loja (textos prontos)

Fatos de `loja.md` do iPhone, sem o que é só da Apple. **Antes de colar, trocar o bloco "Assinatura" conforme a fase 8**; se a
assinatura não estiver no Android na v1, esse bloco **sai** (e o "criar viagem" não pode dizer que pede assinatura).

| Campo | Valor | Limite |
| --- | --- | --- |
| Nome do app | SoftSpend: gastos de viagem | 30 (tem 27) |
| Descrição curta | Veja quanto ainda pode gastar hoje na viagem. Fotografe a nota e leve a prestação de contas. | 80 (confirmar a contagem no Console; encurtar se passar) |
| Categoria | Finanças | |
| Etiquetas | Finanças pessoais; controle de despesas | |
| E-mail de contato | suporte@softspend.com.br | obrigatório |
| Site | https://softspend.com.br | opcional |
| Países | Brasil | |
| Preço | Grátis (com assinatura no app, se a fase 8 entrar) | |
| Idioma | Português (Brasil) | |

**Descrição completa** (limite 4.000):

> Viajou a trabalho e precisa controlar quanto gastou da diária? O SoftSpend mostra, dia a dia, quanto você ainda pode gastar.
>
> Crie uma viagem com as datas e o valor da diária. O app divide o orçamento pelos dias e avisa quando você chega perto do limite do
> dia ou passa dele. O que sobra de um dia entra no saldo do seguinte.
>
> LANCE O GASTO DO JEITO MAIS RÁPIDO
> • Fotografe o comprovante: a leitura automática preenche valor, local, data e categoria. Você confere antes de salvar.
> • Lance à mão, em poucos toques.
> • Registre compras pelo atalho "Registrar gasto", sem abrir o app.
> • Importe a fatura do cartão (PDF, OFX ou CSV) e veja quais compras já estão lançadas e quais faltam.
>
> TUDO ORGANIZADO PARA A PRESTAÇÃO DE CONTAS
> • Gastos por dia, por categoria e com a foto da nota guardada.
> • Exporte a viagem para enviar ao financeiro.
> • Funciona sem internet: você lança no modo avião e o app sincroniza quando a conexão volta.
> • Widget na tela inicial com o que ainda pode gastar hoje.
>
> SEUS DADOS, SOB SEU CONTROLE
> • A foto da nota fica cifrada no seu celular.
> • A leitura por IA (Claude (Anthropic)) só acontece se você autorizar; você pode recusar e lançar à mão.
> • Sem anúncios e sem rastreamento.
> • Apague a conta quando quiser, no próprio app (Perfil > Apagar conta).
>
> Termos de Uso: https://softspend.com.br/termos
> Política de Privacidade: https://softspend.com.br/privacidade

"Registrar gasto" e "Widget" só entram no texto se as fases 6b e 9c estiverem na versão enviada (conferir no dia).

**Acesso ao app (Console → Conteúdo do app → Acesso ao app):** "Partes do app são restritas". Informar a **conta de demonstração**
(a mesma do iPhone, `criar_conta_demo`, id em `ACESSO_LIBERADO_USUARIOS`) com e-mail e senha. A senha só no Console e no seu
gerenciador de senhas, nunca neste repositório.

## 7. Teste interno e sequência até a produção

1. **[Você]** Conta de desenvolvedor da PURPTECH ativa (D-U-N-S e verificação do Google).
2. **[Você]** Criar o app "SoftSpend" (`br.com.softspend.app`, Português do Brasil, app, grátis); aceitar o **Play App Signing** e
   registrar a **chave de envio** (certificado público, `keytool -export`), que o Devin lista na 10b.
3. **Preencher o que a Play exige antes de qualquer envio:** política de privacidade (§2.8), acesso ao app (§6), anúncios (não),
   classificação de conteúdo, público-alvo (18+), **segurança dos dados (§1)**, recursos financeiros, ficha (§6). O teste interno
   aceita o app incompleto; o envio para produção não.
4. **Teste interno** (Testes → Teste interno): até 100 pessoas por lista de e-mails, **sem revisão** na maioria dos casos, link de
   adesão. Subir o AAB do `1.0.0` (§3). Adicionar você e o Devin/testadores na lista. Conferir na **Pré-lançamento** (relatório
   automático) travas, falhas ao abrir e acessibilidade.
5. **Roteiro do teste interno** (em celular real, instalando **pela Play**, não pelo `adb`): entrar; criar viagem; lançar gasto sem
   internet e vê-lo subir; fotografar comprovante (permissão pedida uma vez); recusar a permissão e usar a galeria; consentimento
   da leitura automática (sim e não); importar fatura; aviso de diária (permissão de notificação); widget; sair; apagar conta; abrir
   a política pelo Perfil. Cada item "ok" ou o problema, colado na tarefa [Você] 10g.
6. **Contas de teste de licença** (Configurações → Testes de licença) só quando a fase 8 existir (compra de teste).
7. **Teste fechado:** a exigência de "12 testadores por 14 dias" vale para **contas pessoais** novas; a conta é de **organização**
   (PURPTECH), então em princípio **não vale**. Conferir no Console na criação; se o Console exigir, o 14 dias entra no calendário.
8. **Produção:** liberação em etapas (começar com **20%**, depois 100%) para frear um defeito de versão. Revisão do Google leva de
   horas a alguns dias na primeira vez.

## 8. Perguntas para você

- **Q1.** O repasse à Anthropic conta como "compartilhar" no formulário? Recomendo **não** (prestador de serviço, com consentimento,
  descrito na política). Se você preferir a linha mais cautelosa, marcar "compartilhado" nos tipos Fotos, Arquivos e Outras
  informações financeiras muda só o formulário, não o app.
- **Q2.** O ícone do Android é o do iPhone? Recomendo que sim. Quem desenha a versão adaptativa?
- **Q3.** A v1 na loja já tem assinatura (fase 8) ou entra grátis e a assinatura vem numa versão seguinte? Muda o formulário
  (histórico de compras), a descrição e a revisão do Google. Hoje a fase 8 espera o servidor.
- **Q4.** O envio à Play fica **manual** (você sobe o AAB) ou automático por GitHub Actions? Recomendo **manual** na v1: o workflow
  só gera o AAB e o `mapping.txt` e você revisa e envia (nenhuma chave da Play dentro do GitHub).

## 9. Divisão em tarefas

**[Devin]** (cada uma vira um PR; nenhuma exige a conta da Play):

- **10a — versão e pacote.** `version.properties` + cálculo do `versionCode` (§3) com teste; `bundleRelease` passa no PC e no
  GitHub (acrescentar ao `android.yml`); `ndk.debugSymbolLevel` (§4); verificar o alinhamento de 16 KB e o manifesto mesclado
  (permissões: `INTERNET`, `ACCESS_NETWORK_STATE`, `CAMERA` opcional, `POST_NOTIFICATIONS`) no AAB; reconferir §1.2 contra o código e
  a data da página do ML Kit; **pronto quando** `./gradlew testDebugUnitTest assembleDebug assembleRelease bundleRelease lintDebug`
  passa e o PR traz o resultado do `bundletool` no emulador.
- **10b — workflow de lançamento.** `.github/workflows/lancamento.yml`, só `workflow_dispatch`, ambiente `release` com aprovação,
  `permissions: contents: read`, JDK 17, decodifica o `.jks` do *secret* para um arquivo temporário apagado no fim, roda
  `bundleRelease`, publica como artefato o AAB e `mapping.txt` (retenção 90 dias); **nunca** imprime senha; **nunca** publica na
  Play. **Pronto quando** uma execução de teste com uma chave descartável gera o AAB assinado e `jarsigner -verify` passa.
- **10c — política e exclusão (repositório do SoftSpend, `docs/legal/` e páginas).** Aplicar §2 à política e à página
  `/privacidade` (com a âncora `#excluir-conta`); **o Devin não altera o texto jurídico sem você aprovar** (a revisão do texto
  é do **[Você]**, 11a). Pronto quando a página abre sem login e traz as seções novas.
- **10d — ícone adaptativo.** §5.1, depois da entrega do desenho pelo **[Você]**: foreground, background, **monochrome**,
  `ic_launcher_round`, e o PNG 512×512 da loja; **pronto quando** o `lintDebug` não acusa ícone e há captura do emulador com o ícone
  temático ligado.
- **10e — modo `-demo` e capturas.** §5.2; entrega as 8 capturas de celular e as de tablet (PNG) numa pasta do PR (não no `app/`),
  sem dados reais.
- **10f — ficha.** Os textos do §6 num `docs/` próprio ou neste arquivo, com a contagem de caracteres conferida (não "tem cerca de").
  Pode ser da mesma PR da 10a.

**[Você]**:

- **11a.** Revisar e aprovar o texto da política (§2) com quem cuida do jurídico; é texto legal, não técnico.
- **11b.** Criar a conta de desenvolvedor da PURPTECH (já na lista de tarefas; verificação do Google leva dias).
- **11c.** Responder Q1 a Q4 (§8).
- **11d.** Entregar o desenho do ícone (§5.1) e aprovar a imagem de destaque.
- **11e.** Guardar a chave de envio (`.jks`) e as senhas em dois lugares; criar o ambiente `release` no GitHub com você como revisor.
- **11f.** Conta de demonstração na produção e as caixas `suporte@` e `privacidade@` (as mesmas do iPhone).
- **11g.** Preencher o Console (§1, §6, §7 passos 2 a 4), subir o AAB no **teste interno**, fazer o roteiro do §7 passo 5 e colar o
  resultado.
- **11h.** Depois do teste interno aprovado: liberar para produção em 20% e depois 100%.

Ordem: 10a → 10b em paralelo com 10c e 10d → 10e depois de 10d → 10f; 11b o quanto antes (leva dias); 11g depois de 10a, 10b, 10e e 11b.

## 10. Registro de fontes externas (conferidas em 08/12/2026)

- Regra do `targetSdk`: https://developer.android.com/google/play/requirements/target-sdk (reconferir no dia).
- Divulgação de dados do ML Kit: https://developers.google.com/ml-kit/android-data-disclosure (reconferir no dia).
- Formulário "Segurança dos dados": https://support.google.com/googleplay/android-developer/answer/11926878 (a busca de 08/12 trouxe a
  página mas não o texto da isenção de "prestador de serviço"; **a 10a lê o texto e anota no PR** antes de a Q1 virar decisão).
