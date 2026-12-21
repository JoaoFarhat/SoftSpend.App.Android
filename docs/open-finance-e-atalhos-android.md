# Fase 6: aviso de diária, atalho "Registrar gasto" e Open Finance

Especificação da fase 6 do app Android. Referência de comportamento: o iOS
(`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`) e `docs/cartao-sem-open-finance.md` do SoftSpend. Este documento só
diz o que **muda** ou **falta decidir** em relação ao iOS; onde nada é dito, vale o iOS.

Arquivos do iOS lidos: `Scenes/OpenFinanceView.swift`, `ViewModels/OpenFinanceViewModel.swift`, `Models/DTOs/OpenFinanceDTO.swift`,
`Services/AvisoDiaria.swift`, `Intents/RegistrarGastoIntent.swift`, `Intents/SoftSpendAtalhos.swift`, `Services/RegistroApplePay.swift`,
`Services/ComprasAguardandoViagem.swift`, `Services/CartoesApplePay.swift`, `Services/ApagarDadosLocais.swift`, `Scenes/PerfilView.swift`,
`SubViews/MenuAvatar.swift`, e os testes `AvisoDiariaTests`, `RegistroApplePayTests` e `UsuarioSalvoTests` (nomes dos casos).

**Limite desta leitura:** o servidor (`Python/`) **não está** no disco desta máquina (só o app iOS e os `docs/`). As rotas do
Pluggy abaixo foram tiradas do cliente (`Network/NetworkManager.swift`, linhas 1043 a 1120) e do `cartao-sem-open-finance.md`; o
Devin confere no servidor antes de usar (§2.4).

---

## 1. Resumo das decisões

| # | Decisão | Por quê |
| --- | --- | --- |
| D1 | **O Open Finance (Pluggy) não entra no Android agora**: sem tela, sem tabela no Room, sem rota. Só fica o que já existe (o selo `OpenFinanceMatchStatus` e os dois campos de vínculo do gasto). | No iOS ele está **desligado de propósito** (decisão do usuário em 12/11: não pagar o piso dos agregadores; `OPEN_FINANCE_ENABLED=false`). O `MenuAvatar` nem tem o item "Cartão corporativo". O Android segue o iOS. §2 diz o que seria preciso para ligar. |
| D2 | **"Lembrete diário" é o `AvisoDiaria` do iOS: uma notificação local na hora em que se salva um gasto de hoje**, e não um lembrete num horário fixo. | É o que o iOS faz (80% da diária, e ao passar dela). Nada agendado: **sem WorkManager nem alarme**. A única permissão nova é `POST_NOTIFICATIONS`. Um lembrete num horário fixo seria produto novo (pergunta Q2). |
| D3 | **O atalho vira um formulário rápido de 2 campos (valor e estabelecimento)**, aberto por um atalho no ícone do app e por um bloco nas Configurações rápidas. | O Android não entrega a compra sozinho (não há o gatilho de Carteira do Atalhos, e ler a notificação do banco está fora, decidido em 06/12). O gesto do usuário substitui a automação. |
| D4 | O registro usa **as mesmas regras do `RegistroApplePay.registrar`** (viagem aberta de hoje, duplicata de 60 s, fila "sem viagem" da 5e) e **não** tem o filtro por cartão. | Sem automação não chega nome de cartão; "Cartões do Apple Pay" e `CartoesApplePay` não têm o que listar. O campo `cartao` da fila fica sempre `null`. |
| D5 | **A tela do formulário rápido é uma `Activity` própria, não exportada**, que ignora qualquer dado do `Intent`. | Um gasto não pode ser criado por outro app do celular (§4.6). |
| D6 | O formulário rápido **dispara o aviso de diária** depois de gravar (o iOS v1 não dispara pelo atalho, §1.8 do `cartao-sem-open-finance.md`; aqui o formulário roda dentro do app, então não há motivo para calar). | Diferença de propósito, anotada aqui para a próxima mudança no iOS. |

---

## 2. Open Finance (só especificado, não construído)

### 2.1 O que o iOS tem (e que o Android **não** copia agora)

- Tela "Cartão corporativo" (`OpenFinanceView`): resumo, lista de cartões com faturas, "Todas as transações", detalhe da fatura,
  e por transação os botões "Confirmar", "Remover" e "Remover vínculo" do match com um gasto.
- Fica atrás de `GET /api/features` → `{"open_finance": true}`. **Sem resposta = desligado.** O servidor responde falso
  (`OPEN_FINANCE_ENABLED=false`).
- A conexão com o banco (o "linkar o cartão no Pluggy") **não é feita pelo app**: o `OpenFinanceViewModel` só lista as conexões
  que já existem (`GET /api/open-finance/connections`) e manda sincronizar. O texto da tela diz "depois de linkar o cartão no
  Pluggy". Ou seja, mesmo ligado, o Android não precisaria do widget do Pluggy.

### 2.2 O que **já existe** no Android

`models/OpenFinanceModels.kt` (`OpenFinanceMatchStatus`: PENDENTE, AUTO_MATCHED, REVIEW, CONFIRMED) e os campos de vínculo do
gasto (`openFinanceStatusRaw` e o vínculo), usados pelo selo "Na fatura" da fatura importada (fase 5d). **Nada disso muda.**

### 2.3 Se o usuário quiser ligar (Q1), o trabalho seria

- **Banco v2 do Room** (migração, `app/schemas/2.json`, teste de migração): tabelas `cartao_open_finance`, `fatura_cartao`,
  `transacao_cartao` (espelho de `Models/OpenFinanceModels.swift`), todas com `userId`, e `apagarDadosLocais` apagando as três
  (o iOS já apaga). Por isso é um trabalho **de risco**, não um "só uma tela".
- Cliente (`network/OpenFinanceApi.kt`) com as rotas e DTOs da §2.4 (`LocalDate`, `BigDecimal`, nunca `Double`).
- `OpenFinanceViewModel` e as telas (3 telas do `OpenFinanceView.swift`), item "Cartão corporativo" no menu da conta **só quando**
  `/api/features` devolve `open_finance = true`.
- Nada de leitura do banco do usuário, de senha do banco, nem de token do Pluggy no app.

### 2.4 Rotas que o iOS usa (para o Devin conferir no servidor se um dia ligar)

Todas atrás de `OPEN_FINANCE_ENABLED`; a de sincronizar usa o cliente de upload (timeout longo).

| Método e rota | Resposta |
| --- | --- |
| `GET /api/features` | `{open_finance: Bool}` (sem corpo ou erro = desligado) |
| `GET /api/open-finance/connections` | lista de conexões (`item_id`, `institution_name`, `status`, `last_sync_at`...) |
| `POST /api/open-finance/items/{item_id}/sync` | `{cartoes, faturas, transacoes, conciliacoes}` |
| `GET /api/open-finance/cards` | cartões |
| `GET /api/open-finance/cards/{id}/bills` e `/transactions` | faturas e transações do cartão |
| `GET /api/open-finance/bills/{id}` | fatura com `transacoes` |
| `GET /api/open-finance/matches` | vínculos gasto ↔ transação |
| `POST /api/open-finance/matches/{id}/confirm` e `DELETE .../matches/{id}` | confirmar e remover vínculo |

---

## 3. Aviso de diária (tarefa 6a)

### 3.1 Regra (porta de `AvisoDiaria.swift`)

`services/AvisoDiaria.kt`, lógica pura (sem Android) e a parte de notificação separada:

- `AvisoDiaria.avaliar(gastoHoje, diaria, jaAvisados, cicloId, hoje): List<AvisoDiaria>`:
  - `diaria <= 0` não avisa;
  - **80%**: `gastoHoje × 10 >= diaria × 8` e a chave `80-<cicloId>-<yyyy-MM-dd>` não está em `jaAvisados`;
  - **passou**: `gastoHoje > diaria` e a chave `passou-<cicloId>-<yyyy-MM-dd>` não está em `jaAvisados`;
  - passar da diária conta também como ter chegado a 80% (as duas chaves são gravadas).
- Chave: a data é **gregoriana, no fuso do aparelho**, `yyyy-MM-dd` (`DateTimeFormatter` com `Locale.ROOT`), e vai **no fim** da chave
  (a poda ordena pelos 10 últimos caracteres). A chave inclui o `cicloId`: duas viagens sobrepostas no mesmo dia avisam as duas.
- Textos (iguais ao iOS):
  - 80%: título "Você usou 80% da diária de hoje", corpo "Ainda dá para gastar {BRL do que falta} em {cidade}." (cidade = `nomeCidade(titulo)`).
  - Passou: título "Passou {BRL} da diária", corpo "{diaDaSemana}, {dd/MM}. Os próximos dias continuam com {formatarBRLCurto(diaria)}.".
  - Os formatadores já existem (`formatarBRL`, `formatarBRLCurto`, `diaDaSemana`, `dataCurta`, `nomeCidade`).
- **Chegou direto acima da diária** (as duas avaliações): só vai a notificação "passou"; a chave dos 80% é gravada mesmo assim.
- **Preferência** "Avisos de diária": `SharedPreferences("avisos")`, chave `avisosDiariaAtivos` (ausente = ligada).
  Chaves já enviadas: `avisosDiariaEnviados` (`StringSet`), guardando só as **120 mais recentes** (ordem pela data do fim da chave).
  A gravação usa `apply()` num ponto só, com a escrita do conjunto **inteiro** (nunca `getStringSet` mutável: a API manda copiar).
- `AvisosDeDiaria.verificar(viagem, hoje)`: só roda com a preferência ligada e com a viagem em `EstadoViagem.Durante`; calcula
  `ResumoViagem(viagem, hoje)`, avalia, **grava as chaves antes de notificar** (a espera pela permissão não abre espaço para
  aviso dobrado) e chama o `NotificadorDeAvisos`.
  - Permissão negada ou notificações desligadas pela pessoa: a chave fica gravada; o aviso não sai de novo.
  - As duas saídas "ainda não perguntado" **não** marcam o aviso como dado: Android 13+ com a permissão nunca pedida e sem
    poder pedir (o registro rápido), ou `pedir()` devolvendo `null` por não haver tela. Nesses dois casos
    `GuardaAvisos.esquecer(chaves)` tira só as chaves gravadas por essa verificação, e o próximo gasto volta a tentar avisar.

### 3.2 Quando dispara

Depois de **salvar ou editar um gasto de hoje** (iOS: `ConfirmarGastoView`, só quando a data do dia do gasto é hoje): no
`LancarGastoViewModel` (e no editar do Detalhe), com a viagem relida do `Repositorio` **depois** da gravação. Também depois
do registro rápido (D6). Não dispara ao sincronizar, ao abrir o app, ao lançar da fila "sem viagem" nem ao importar fatura (o iOS também não).

### 3.3 Notificação no Android

- **Permissão `POST_NOTIFICATIONS`** declarada no manifesto (nova; o teste de manifesto da 5b hoje só aceita `INTERNET`,
  `ACCESS_NETWORK_STATE` e `CAMERA` e **tem de ser ampliado** para aceitar esta).
- **Android 13 (API 33) em diante: pedido em tempo de execução, e só a partir de uma `Activity`** (`ActivityResultContracts.RequestPermission`
  no `MainActivity`, nunca do repositório ou do serviço). Quando pedir: **na primeira vez que um aviso está para sair** (o iOS
  também pede só no primeiro aviso, em `agendar`), não ao abrir o app. A tela que salvou o gasto pede e, se permitiu, o aviso sai na hora.
  - Guardar `avisosDiariaPermissaoPedida` (`Boolean`): **pede uma vez só**. Negou: não insiste e não mostra erro; os avisos não saem.
  - No Android 12 e abaixo não há pedido: só confere `NotificationManagerCompat.areNotificationsEnabled()`.
  - Nunca pedir no registro rápido (D6): lá só notifica se a permissão já foi dada, para o formulário não virar uma pergunta no meio de uma compra.
- **Canal** `avisos_diaria`, nome "Avisos de diária", importância padrão (`IMPORTANCE_DEFAULT`), criado no `SoftSpendApp.onCreate`
  (sem canal, no Android 8 a notificação não aparece). Na API 26 o canal existe; `minSdk` é 26, então não há caminho sem canal.
- **Conteúdo:** ícone pequeno do app, título e corpo da §3.1; `setAutoCancel(true)`; toque abre o `MainActivity` (`PendingIntent`
  `FLAG_IMMUTABLE`). **Tela travada:** `VISIBILITY_PRIVATE` com versão pública "Aviso de diária" (o valor gasto é dado
  financeiro e não deve aparecer na tela bloqueada; o iOS usa a regra do aparelho, aqui é mais estrito de propósito).
- **Identificador** da notificação: o hash da chave (a mesma chave não duplica na bandeja).
- Perfil: a linha "Avisos de diária" (interruptor, na seção Preferências, ao lado de "Leitura automática") com a nota
  "Os avisos saem quando você salva um gasto de hoje." Ligada mas com as notificações desligadas no Android, mostra
  "As notificações estão desligadas nas configurações do Android." e o botão **"Abrir configurações"** (`Settings.ACTION_APP_NOTIFICATION_SETTINGS`).
- **Sair e apagar conta:** `NotificationManagerCompat.cancelAll()` (valores de gasto não ficam na bandeja de quem saiu; o iOS não
  faz, aqui é um cuidado a mais) e **apagar conta** também limpa `avisosDiariaEnviados` e `avisosDiariaPermissaoPedida`
  (a preferência `avisosDiariaAtivos` fica, como a de tema).

### 3.3.1 Notificações do app (lista)

| Canal | Nome | Quando sai | Tela travada | Agendamento |
|---|---|---|---|---|
| `avisos_diaria` | Avisos de diária | ao salvar um gasto de hoje (80% e passou da diária) | "Aviso de diária" | nenhum: sai na hora |
| `lembrete_fim_do_dia` | Lembrete de fim do dia | às 20h, se o dia da viagem `Durante` ficou sem gasto | "Você não lançou nada hoje" (sem a cidade) | **um** alarme inexato |

O lembrete de fim do dia (`services/LembreteFimDoDiaApp.kt`, regra em `LembreteFimDoDia.planejar`):

- **Um alarme só**, inexato: `AlarmManager.set` com `RTC` (sem `_WAKEUP`), como a virada do widget. `PendingIntent` imutável e
  explícito, `requestCode` próprio, para o `LembreteFimDoDiaReceiver` (`exported="false"`). **Nenhuma permissão nova**:
  nada de `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM`, serviço em primeiro plano, WorkManager ou `RECEIVE_BOOT_COMPLETED` (ManifestTest).
  O receiver também escuta `TIMEZONE_CHANGED` e `TIME_SET` no manifesto — as duas são transmissões do sistema, que chegam mesmo
  ao receiver não exportado — para replanejar o alarme quando a hora civil muda.
- **Replanejar** num ponto só: o `PainelHojeAtualizador` (gravar, sincronizar, trocar de conta, virar o dia), mais a abertura do app,
  a chave do Perfil e a troca de fuso/hora (com o app fechado, pelo receiver do manifesto; com o app aberto, também pelo aviso do
  `RelogioDoDia` — trocar de fuso sem virar a data não emite no `hoje`). Lê do repositório do usuário logado (a viagem do início).
  Chave desligada, sem usuário ou sem permissão: só cancela. Banco ilegível (erro na leitura) ou sem espaço (banco só em memória):
  não mexe em nada.
- **Disparo:** o receiver relê o banco e refaz a conta no fuso de agora. Se as 20h de hoje nesse fuso ainda não chegaram (o alarme
  tinha sido agendado num fuso mais a leste), reagenda para elas e não notifica. Passadas as 20h locais, só notifica se ainda há
  usuário, a viagem segue `Durante`, o dia continua sem gasto (vale o gasto lido na sincronização) e ainda é o mesmo dia local;
  depois agenda o próximo. Atrasado depois da meia-noite: não notifica.
- **Bloqueio do app ligado:** o título sai "Você não lançou nada hoje", sem a cidade (como o aviso de diária esconde o valor). A chave é lida
  no disparo, não ao agendar.
- **Reiniciar o celular apaga o alarme**: ele volta quando o app abre (aceito; sem receiver de boot).
- **Permissão:** a mesma marca `avisosDiariaPermissaoPedida` (o app pergunta uma vez só). Pede ao ligar a chave e depois de salvar um
  gasto numa viagem `Durante`; nunca na abertura. Negada: nenhum alarme.
- **Sair, sair por login ilegível e excluir a conta:** cancelam o alarme e as notificações do lembrete (só as do canal dele).
- Perfil: chave "Lembrete de fim do dia", ligada de início (`lembreteFimDoDiaAtivo`, nas preferências `avisos`), com o apoio
  "Avisa às 20h se o dia da viagem ficou sem gasto". Apagar a conta mantém a escolha, como a dos avisos.

### 3.4 Testes da 6a

Porta dos 14 casos de `AvisoDiariaTests` (nomes equivalentes), em testes de unidade:
80% avisa o que falta; abaixo de 80% não avisa; 80% já avisado no dia não repete; chave de outro dia não bloqueia; aviso de outra
viagem no mesmo dia não bloqueia; passou avisa o valor e os 80% ainda não avisados; passou com 80% já avisado; passou já avisado
não repete; diária zero não avisa; formato das chaves; textos; preferência ligada por padrão e chaves guardadas; `registrar` guarda
só as 120 mais recentes; `diaDaSemana` em português. E, novos:

- `verificar` não faz nada com a preferência desligada, nem com a viagem fora de `Durante`;
- **a chave é gravada mesmo com a permissão negada** (e nada é notificado);
- chegou direto acima da diária: só a notificação "passou" (as duas chaves gravadas);
- depois de salvar um gasto de **ontem** não avisa; de hoje avisa (teste do `LancarGastoViewModel` com o `NotificadorDeAvisos` falso);
- permissão: pede **uma vez só** (`PermissaoDeNotificacao` falsa); negou e salvou de novo: não pede; API 32: não pede;
- `apagarDadosLocais`/sair cancelam as notificações e limpam as chaves (conforme §3.3);
- manifesto tem `POST_NOTIFICATIONS` e nenhuma outra permissão além das já aceitas;
- teste instrumentado (emulador, API 33+): a notificação aparece com o canal certo e o toque abre o app.

---

## 4. Atalho "Registrar gasto" (tarefa 6b)

### 4.1 O que a pessoa vê

1. **Segura o ícone do SoftSpend** na tela inicial e escolhe **"Registrar gasto"** (atalho do ícone); ou
2. toca no bloco **"Registrar gasto"** nas **Configurações rápidas** (a pessoa o adiciona pelo lápis do painel; o app não consegue
   colocá-lo sozinho, mas pode **sugerir** com `StatusBarManager.requestAddTileService` no Android 13 em diante, ao ligar nas Preferências);
3. abre uma tela curta, **sobre o que estava aberto**, com **Valor** (teclado numérico) e **Estabelecimento** (opcional) e o botão **"Registrar"**;
4. a resposta é uma mensagem na própria tela (mesmos textos do iOS, §4.4) e um botão **"Fechar"**; ela fecha sozinha em ~3 s quando deu certo.

Sem sessão: "Abra o SoftSpend e entre na sua conta." + botão "Abrir o SoftSpend". O formulário **nunca pede senha**
e funciona **sem internet** (grava só no aparelho; o sync sobe depois, como qualquer gasto).

### 4.2 Peças

| Peça | Arquivo | Observação |
| --- | --- | --- |
| Formulário | `scenes/RegistrarGastoActivity.kt` (Compose, `ComponentActivity`) | `exported="false"`, `taskAffinity=""`, `excludeFromRecents="true"`, `windowSoftInputMode=adjustResize`. Tema sem barra, igual ao do app |
| ViewModel | `viewmodels/RegistrarGastoViewModel.kt` | campos, estado "gravando" (trava de toque duplo), resultado |
| Regra | `services/RegistroRapido.kt` | porta de `RegistroApplePay.registrar` (§4.3) |
| Valor | `services/ValorDaCompra.kt` | porta de `ValorDaCompra.interpretar` do iOS (aceita "12,34", "1.234,56", "12.34", "R$ 12,34"; recusa zero, vazio e acima de R$ 100.000) |
| Atalho do ícone | `res/xml/atalhos.xml` + `<meta-data android:name="android.app.shortcuts">` no `MainActivity` | atalho estático, rótulo "Registrar gasto", intent para `RegistrarGastoActivity` |
| Bloco | `app/RegistrarGastoTile.kt` (`TileService`) | §4.5 |
| Linha no Perfil | `scenes/PerfilView.kt` | "Atalho Registrar gasto" abre uma tela de ajuda curta (`ComoUsarAtalhoView`, no lugar de `ComoLigarApplePayView`) |

**O que sai do iOS (D4):** a seção "Cartões do Apple Pay" do Perfil, `CartoesApplePay`, o filtro por cartão, o resultado
`ignoradoCartaoDesligado`, a checagem de moeda estrangeira (o campo só aceita número em reais) e o campo `cartao`.

### 4.3 Regra do registro (`RegistroRapido.registrar`)

Recebe o usuário (`UsuarioSalvo`, **não** o `AuthService` nem o token), a fila, o `Repositorio` (ou as viagens do banco), o relógio,
`semEspaco` e o `agora`. Resultado:

```kotlin
sealed interface ResultadoRegistro {
    data class Gravado(val titulo: String, val valor: BigDecimal, val viagem: String, val dia: LocalDate) : ResultadoRegistro
    data class GuardadoSemViagem(val titulo: String, val valor: BigDecimal) : ResultadoRegistro
    data object Duplicado : ResultadoRegistro
    data class Recusado(val motivo: MotivoRecusa) : ResultadoRegistro   // SemUsuario, ValorInvalido, SemEspaco
}
```

Ordem das checagens:

1. **Sem espaço** (`semEspacoNoDisco`): recusa **antes de gravar e antes de tocar a fila**: "Sem espaço no celular; libere espaço e lance no app."
2. **Sem usuário** salvo (`UsuarioSalvo.ler()` nulo ou id vazio): `SemUsuario`.
3. **Valor**: `ValorDaCompra.interpretar`; nulo = `ValorInvalido`.
4. **Título**: `TituloDoGasto.formatar(estabelecimento)` (a 5e já criou: espaços, maiúsculas, vazio vira "Compra no cartão", 60 caracteres). **Categoria**:
   `InterpretadorComprovante.inferirCategoria([estabelecimento]) ?: OUTROS` (já existe).
5. **Duplicata** (janela deslizante de **60 s**): existe gasto vivo do usuário **ou item da fila** com o mesmo valor e o mesmo título
   (sem acento, sem maiúsculas, sem espaços repetidos) e `criadoEm`/`recebidaEm` há menos de 60 s. `Duplicado`, nada grava.
   Gasto apagado (`deletadoEm`) e gasto de outro usuário **não contam**. Se a fila existe mas não lê, a conferência lança e o registro
   falha antes de gravar (a tela diz "Não consegui gravar a compra. Lance no app.") — nunca deixa a mesma compra entrar repetida.
   Efeito aceito, como no iOS: dois cafés iguais em menos de 1 minuto viram um.
6. **Onde grava**: `ViagemDoDia.viagemEDia(hoje, viagens)` (a 5e já criou): viagem do usuário, viva, cujo intervalo contém hoje (em
   sobreposição, a que começou primeiro) e o dia vivo de hoje. Achou: `Repositorio.criarGasto(diaId, título, valor, categoria, criadoEm = agora)`
   (soma no total da viagem, `pending`, pede sync) → `Gravado`.
7. **Não achou** viagem aberta ou dia de hoje: `ComprasAguardandoViagem.adicionar(...)` com `cartao = null` → `GuardadoSemViagem`.
   Se `adicionar` **lançar** (gravação do arquivo falhou): a tela diz "Não consegui gravar a compra. Lance no app." (nunca "guardado").
8. **Depois de gravar** (só no `Gravado`): `AvisoDiaria.verificar` (D6).

### 4.4 Textos (do iOS, sem "Apple Pay" e sem "iPhone")

- Gravado: "Gasto de {BRL} em {título} registrado em {viagem}, dia {n}."
- Sem viagem: "Gasto de {BRL} em {título} guardado: abra o SoftSpend para lançar numa viagem." (o aviso "N compras esperando uma viagem" do Início, da 5e, passa a aparecer.)
- Duplicata: "Essa compra já estava registrada."
- Sem usuário: "Abra o SoftSpend e entre na sua conta."
- Valor inválido: "Não entendi o valor da compra." (no iOS é "...Lance no app."; aqui a pessoa está no formulário e corrige o campo.)
- Falha na gravação: "Não consegui gravar a compra. Lance no app."
- Sem espaço: "Sem espaço no celular; libere espaço e lance no app."

### 4.5 Bloco das Configurações rápidas (`TileService`)

- `<service android:name=".app.RegistrarGastoTile" android:exported="true" android:permission="android.permission.BIND_QUICK_SETTINGS_TILE">`
  com `<intent-filter><action android:name="android.service.quicksettings.action.QS_TILE"/></intent-filter>`, rótulo "Registrar gasto"
  e ícone próprio (vetor monocromático).
- Ao tocar (`onClick`), a ordem é: `unlockAndRun { ... }` (com a tela travada pede o desbloqueio antes; **não** abre o formulário por cima da tela travada), e dentro:
  - **API 34 em diante:** `startActivityAndCollapse(PendingIntent)` (a versão com `Intent` foi **descontinuada e falha** no `targetSdk` 34+; o app é `targetSdk` 36);
  - **API 26 a 33:** `startActivityAndCollapse(Intent)`, com `FLAG_ACTIVITY_NEW_TASK`.
  - **O Devin confere isso na documentação atual do Android antes de escrever** e anota a fonte no PR.
- O bloco fica sempre no estado `STATE_INACTIVE` (é um botão, não um interruptor).
- O `TileService` **não** lê banco, token nem nada do usuário: só abre a `Activity`.

### 4.6 Segurança (o ponto mais importante desta fase)

- A `RegistrarGastoActivity` é `exported="false"`: só o próprio app (o launcher abre atalhos estáticos pela identidade do app, e o bloco usa
  `PendingIntent` do app). **O Devin confere num celular real se o atalho do ícone abre com `exported="false"`.** Se não abrir em algum launcher, a alternativa é
  `exported="true"` **sem** nenhum filtro além do atalho e **ignorando todo extra e todo dado do `Intent`** (a tela só usa o que a pessoa digitou).
- **Nenhum extra do `Intent` vira valor, título, categoria ou gasto.** Teste: abrir a `Activity` com `putExtra("valor", "999")` e
  `putExtra("estabelecimento", "X")` e ver que os campos continuam vazios e **nada é gravado sem o toque em "Registrar"**.
- Nada de gasto em log, em `Toast` nem em notificação de erro; o `FLAG_SECURE` **não** é usado (a tela mostra só o que a pessoa acabou de digitar).
- `taskAffinity=""` e `excludeFromRecents`: o formulário não vira uma tarefa na lista de recentes com o valor visível.
- Sem permissão nova no atalho; a de notificação é da 6a.

### 4.7 Testes da 6b

Porta dos casos de `RegistroApplePayTests` e `UsuarioSalvoTests` **menos** os de cartão (`cartaoNovoEntraNaListaLigado`,
`cartaoDesligado...`, `religarVoltaAGravar`, `chaveDoCartaoEhPorUsuario`, `compraSemNomeDeCartao...`, `desligarNaoApaga...`,
`falhaNaListaDeCartoes...`) e de moeda (`moedaEstrangeira`). Ficam, com nomes equivalentes:

- `gravaNoDiaDeHojeESomaNoTotal`, `naoDuplicaOGastoNoDia`, `categoriaSugerida` (Uber → Transporte, Cinemark → Lazer, desconhecido → Outros),
  `estabelecimentoVazioViraCompraNoCartao`, `tituloCortadoEm60Caracteres`;
- `viagemEncerradaNaoConta`, `viagemFuturaNaoConta`, `viagemApagadaNaoConta`, `viagemDeOutroUsuarioNaoConta`, `sobreposicaoUsaAQueComecouPrimeiro`;
- `semViagemVaiParaFila`, `viagemSemDiaLocalDeHojeVaiParaFila`, `falhaNaGravacaoDaFilaPropagaErro` (a tela mostra "Não consegui gravar");
- duplicata: em 30 s barrada, em 61 s grava, título em outra caixa ou com acento barrada, valor diferente grava, contra item da fila barrada,
  gasto apagado e outro usuário não contam;
- `valorInvalido` (zero, vazio, texto, acima do teto); `semUsuarioRecusaENaoGrava` (com `user_data` salvo e **sem token no cofre**, grava; sem usuário, recusa);
- `semEspacoRecusaAntesDeGravarENaoMexeNaFila`;
- os de `ValorDaCompra` (`R$ 12,34`, `12.34`, `1.234,56`, `1.234`, `12,5`, `-12,34`, `0`, `abc`, acima do teto).

**Novos desta fase:**

- o extra do `Intent` é ignorado e nada grava antes do toque (§4.6);
- **sem viagem, a compra aparece no aviso do Início e na folha "Compras sem viagem"** (teste de tela com a fila real e o `InicioViewModel` da 5e),
  e "Lançar em …" a leva para o dia da compra, tirando-a da fila antes de gravar;
- toque duplo em "Registrar" grava uma vez só;
- `TileService`: `onClick` chama `unlockAndRun` e abre a `Activity` (teste com `TileService` falso) nas APIs 33 e 34 (`@Config(sdk = ...)` do Robolectric);
- o atalho estático do manifesto aponta para a `Activity` certa, com `exported="false"`; o manifesto não ganha outra permissão;
- teste instrumentado no emulador: o atalho do ícone abre o formulário e o gasto aparece no Início.

---

## 5. Divisão em tarefas [Devin]

Ambas começam **da main**, depois da **5d** na main (as duas mexem no manifesto e no Perfil, e o teste de manifesto muda de lista de permissões;
**não rodam em paralelo** entre si). A 6b usa `TituloDoGasto`, `ViagemDoDia` e `ComprasAguardandoViagem` da 5e (já na main).

- **6a, aviso de diária** (§3): `services/AvisoDiaria.kt`, `NotificadorDeAvisos`, `PermissaoDeNotificacao`, canal no `SoftSpendApp`, `POST_NOTIFICATIONS`,
  gancho no `LancarGastoViewModel` e no editar, interruptor e "Abrir configurações" no Perfil, limpeza em sair e apagar conta, e os testes da §3.4.
- **6b, atalho "Registrar gasto"** (§4): `RegistrarGastoActivity`, `RegistroRapido`, `ValorDaCompra`, atalho do ícone, `TileService`, linha e tela de ajuda no Perfil,
  e os testes da §4.7. Só depois da 6a na main.

Fora do escopo desta fase (e do Android v1): Open Finance (D1, pergunta Q1), lembrete num horário fixo (Q2), widget da tela inicial (o iOS tem `PainelHoje`; não está
na lista de telas), ler a notificação do banco (decidido em 06/12), lista de cartões.

## 6. Perguntas para o usuário (não travam a 6a nem a 6b)

- **Q1.** Ligar o Open Finance (Pluggy) no Android? O iOS o deixa desligado por custo (decisão de 12/11). Ligar exige banco v2 do Room, três telas e pagar o
  agregador; recomendo **não** (§2.3).
- **Q2.** O "lembrete diário" que você pediu é o aviso do iOS (sai quando você salva um gasto: 80% e passou da diária) ou um lembrete **num horário fixo** do dia
  ("registre seus gastos de hoje")? Recomendo o do iOS; o horário fixo seria uma tarefa nova (alarme, permissão e opção de horário).
