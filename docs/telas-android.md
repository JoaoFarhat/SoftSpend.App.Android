# Fase 4: telas (Início, Viagens, Nova viagem, Fechar viagem, Lançar, Detalhe, Todos os gastos e Perfil)

Especificação escrita em 07/12/2026, lendo as `Scenes/` e os `ViewModels/` do app iOS na `main` do SoftSpend
(`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`). A referência de comportamento e de texto é o iOS: onde este
documento e o Swift divergirem, vale o Swift, e a divergência vira pergunta ao Claude no PR, não decisão do Devin.

Fontes: `Scenes/InicioView`, `ViagensView` (inclui `DetalheViagemView`), `NewCicloView`, `FecharViagemView`,
`ConfirmarGastoView` (`LancarGastoView` + `ConfirmarGastoView`), `DetalheGastoView`, `TodosGastosView`, `PerfilView`;
`SubViews/MainView`, `Rota`, `MenuAvatar`; `ViewModels/CiclosViewModel`, `FormularioViagem`; `Services/LancamentoGasto`,
`EncurtarViagem`, `LimiteTexto`; `Tema/ResumoViagem`, `Tema`; `Componentes/` (`CartaoPassagem`, `BarrasPorDia`, `LinhaGasto`,
`AlertaPendencia`, `EstadoEnvio`, `ValorMonetario`). Os testes do iOS citados estão em `SoftexVamo/SoftSpendTests/`.

Depende de `docs/sync-android.md` (fase 3): as telas só **leem e escrevem pelo `RepositorioViagens`** e pelo `SyncManager`.
Nenhuma tela chama a API de viagens, dias ou gastos direto, e nenhuma escreve no Room.

## 1. Escopo da fase 4

Entra: as 8 telas do título, mais a barra de abas, o menu da conta, a faixa "N alterações aguardando envio", o diálogo de
erro, a tela "Detalhe da viagem" (`DetalheViagemView` do iOS, aberta ao tocar numa viagem) e o tema claro/escuro/automático.

Fica para as fases seguintes (o iOS já tem; no Android o gancho fica **pronto e escondido**, sem botão morto na tela):

| Peça do iOS | Fase | O que a fase 4 faz no lugar |
|---|---|---|
| "Fotografar comprovante", câmera, consentimento e leitura do comprovante (`LancarGastoView` com `comFoto`, `CameraComprovanteView`, `ConsentimentoLeituraView`) | 5 | O rodapé do Início mostra só **"Lançar sem foto"**, como botão principal. A fase 5 volta a pôr os dois botões do iOS. |
| "Adicionar comprovante", foto, "Ampliar", PDF anexado, "Descartar nota" (no Detalhe do gasto e no Lançar) | 5 | O Detalhe mostra a linha "Comprovante" só como leitura (`anexado` / sem foto, sem o botão "Adicionar comprovante"). |
| Importar fatura (menu da viagem), "compras do Apple Pay esperando uma viagem" (aviso do Início) | 5 | O item e o aviso não aparecem. |
| Cartões do Apple Pay, "Apple Pay (atalho)", "Leitura automática", "Avisos de diária" (Perfil) | 5 e 6 | As linhas não aparecem. O Perfil da fase 4 tem **Conta, Preferências (só Tema), Sobre, Sair e Excluir conta**. |
| Linha "Assinatura" (Perfil), faixa de assinatura, bloqueio da "Nova viagem" e do exportar por assinatura | 8 | Sem faixa e sem bloqueio. Um `403 subscription_required` no exportar mostra o diálogo de erro (§6.4). |
| Widget "quanto posso gastar hoje" (`PainelHojeApp`) e aviso de diária | 6 e 9 | Nada. |

Nada disso é decisão de produto nova: o plano já os põe nas fases 5, 6, 8 e 9, e o app só vai à loja na fase 10.

## 2. Navegação

### 2.1 Estrutura

Igual ao `MainView` do iOS: **3 abas** (Início, Viagens, Gastos), **uma pilha por aba** (trocar de aba não perde onde a pessoa
estava), tocar de novo na aba aberta volta à raiz dela. O avatar do Início abre o menu da conta (Perfil e ajustes, Sair).

Compose: `NavigationBar` do Material 3 embaixo (celular e tablet, como o iOS) e **um `NavHost` aninhado por aba**
(`navigation(route = "aba_inicio", startDestination = ...)`), com `saveState` e `restoreState` ao trocar de aba. As rotas já
existentes da fase 2 (`entrar`, `cadastro`, `redefinir`, `inicio`, `perfil`) continuam com o mesmo nome; `inicio` passa a ser a
raiz da aba Início, e o `PerfilView` provisório da 2c é **substituído** pelo de verdade (§7.8), sem mudar a rota `perfil`.

| Rota | Tela | Argumentos | Aba |
|---|---|---|---|
| `inicio` | Início | — | Início (raiz) |
| `viagens` | Viagens | — | Viagens (raiz) |
| `gastos` | Todos os gastos da viagem do início (raiz da aba, título grande) | — | Gastos (raiz) |
| `nova_viagem` | Nova viagem | — | a da aba atual |
| `editar_viagem/{cicloId}` | Editar viagem (a mesma tela) | `cicloId` (UUID local) | a da aba atual |
| `viagem/{cicloId}` | Detalhe da viagem | `cicloId` | a da aba atual |
| `todos_gastos?filtro={filtro}&cicloId={cicloId}` | Todos os gastos (aberta de outra tela) | `filtro` = `todos`, `sem_comprovante` ou `categoria:<NOME>`; `cicloId` opcional (sem ele, a viagem do início) | a da aba atual |
| `gasto/{gastoId}` | Detalhe do gasto | `gastoId` (UUID local) | a da aba atual |
| `lancar/{cicloId}` e `lancar/{cicloId}/{gastoId}` | Lançar gasto / editar gasto | `cicloId`, `gastoId` opcional | a da aba atual |
| `fechar_viagem/{cicloId}` | Fechar viagem | `cicloId` | a da aba atual |
| `perfil` | Perfil e ajustes | — | a da aba atual |
| `comparar_viagens` | Comparar viagens (fase 11b, §7.9) | — | a da aba atual |

Regras:
- **Os argumentos são só ids locais** (UUID em texto). Nunca `backendId`: viagem recém-criada ainda não tem.
- A rota `viagens` aberta de dentro de outra aba (iOS: `abrirRota(.viagens)`) **troca de aba**, não empilha de novo.
- `nova_viagem`, `editar_viagem` e `lancar` são os "fullScreenCover" do iOS: **escondem a barra de abas** e têm "Cancelar"
  (nome e posição como no iOS, ver §7.3 e §7.5); o botão Voltar do sistema faz o mesmo que "Cancelar", sem pedir confirmação
  (o iOS também não pede).
- Os formulários (Nova viagem e Lançar) guardam o que foi digitado em `SavedStateHandle`/`rememberSaveable`: girar a tela ou o
  Android matar o processo não pode apagar o que a pessoa digitou. O comprovante (fase 5) **não** vai para o estado salvo
  (é dado financeiro; fica só em memória).
- Sessão: a regra da fase 2 vale por cima de tudo. Quando a sessão cai, `NavegacaoApp` limpa a pilha e vai para `entrar`
  (`popUpTo(0)`), e **os ViewModels das telas morrem junto** (escopo = a entrada da pilha). Nenhum `Flow` de tela pode continuar
  vivo mostrando dados da conta anterior.
- Tablet e telefone deitado: o conteúdo usa `larguraLegivel()` (já existe, da fase 1), como o `.larguraLegivel()` do iOS.

### 2.2 "Hoje"

O iOS atualiza o "hoje" (`MainView.agora`) ao voltar para o primeiro plano e na virada do dia (`NSCalendarDayChanged`).
No Android: um `RelogioDoDia` (singleton de aplicação, com `Clock` injetável) expõe `StateFlow<LocalDate>` e atualiza em
`ON_RESUME` da atividade e nos broadcasts `ACTION_DATE_CHANGED`, `ACTION_TIME_CHANGED` e `ACTION_TIMEZONE_CHANGED`. **Todos os
ViewModels recebem o "hoje" desse fluxo**, nunca chamam `LocalDate.now()` sozinhos (senão não dá para testar e a virada do dia
não atualiza a tela).

Datas de viagem e de dia são **datas de calendário, sem hora**, no fuso do aparelho (`docs/data-do-dia.md` do iOS e o
`DiaDoCalendario` da 3a). A camada de tela trabalha com `LocalDate`; a conversão de e para o que o Room guarda é a da 3a e
**não se repete em nenhuma tela**. O dia da semana e o mês saem sempre em português, independente do idioma do celular
(`Locale("pt", "BR")`), como o iOS faz.

## 3. O que as telas pedem ao `RepositorioViagens` e ao `SyncManager`

O §6 de `docs/sync-android.md` define o que o repositório **faz**, mas não os nomes. Esta é a **forma que as telas
precisam**; se a 3d já criou com outro nome, usa-se o da 3d e o que faltar entra na tarefa 4a (§10). Tudo `suspend` ou `Flow`,
fora da thread principal, sempre filtrado pelo usuário logado.

**Leitura (fluxos que a tela observa; o Room é a fonte, a tela nunca mantém cópia):**

| Pedido | Devolve | iOS |
|---|---|---|
| `observarViagens()` | `Flow<List<Viagem>>`: viagens vivas, `criadoEm` decrescente, cada uma com `dias` vivos e, em cada dia, `gastos` vivos | `allCiclos` |
| `observarViagem(cicloId)` | `Flow<Viagem?>` (`null` = apagada) | `ciclo(id:)` |
| `observarViagemDoInicio(hoje)` | `Flow<Viagem?>`: a viagem do início — escolhida só pelos intervalos (`cicloIdDoInicio`, sem gastos) e observada sozinha | `cicloInicio` |
| `observarGasto(gastoId)` | `Flow<GastoComViagem?>` (gasto vivo + o dia e a viagem dele; `null` = apagado) | `@Query` do `DetalheGastoView` |
| `estadoDaLeitura` | `StateFlow<carregando, temMaisPaginas>` | `isLoading`, `hasMorePages` |

`Viagem`, `Dia` e `Gasto` são **modelos de domínio imutáveis** (`data class`), não as entidades do Room. O `Gasto` traz o que a
tela precisa para o estado de envio (§6.2): `syncStatus`, `syncError`, `comprovanteAnexado` (já descontada a remoção pendente,
`temComprovanteValido` do iOS) e o `syncError` da viagem dele (marcador "assinatura necessária"). Valores em `BigDecimal`.

**Comandos:**

| Pedido | O que faz | iOS |
|---|---|---|
| `atualizar()` | lê o servidor desde a primeira página (§6 do sync); só roda se ainda não leu nesta sessão | `fetchCiclosResumo` |
| `carregarMaisViagens()` | próxima página com `antes_de` | `loadMoreCiclos` |
| `abrirViagem(cicloId)` | lê os dias e gastos da viagem no servidor (sem trocar a "viagem do início") | `abrirViagem` |
| `criarViagem(destino, ida, volta, total)` | §6 do sync, escritas locais | `createNewCiclo` |
| `editarViagem(cicloId, destino, ida, volta, total)` | idem; marca os dias que saem | `editCiclo` |
| `apagarViagem(cicloId)` | idem (T7: sem `backendId` e nunca enviada sai na hora) | `deleteCiclo` |
| `criarGasto(diaId, titulo, valor, categoria)` | atualiza saldo do dia e total da viagem na mesma transação | `createNewGasto` |
| `editarGasto(gastoId, diaId, titulo, valor, categoria)` | idem, inclusive trocar de dia | `editGasto` |
| `apagarGasto(gastoId)` | idem | `deleteGasto` |

Todo comando de escrita:
- **lança `ErroSemEspaco`** quando o celular está sem espaço e sem internet (`garantirGravavel` do iOS). A frase, do iOS com
  "iPhone" trocado por "celular": **"Sem espaço no celular e sem internet: o gasto se perderia ao fechar o app. Libere espaço
  ou conecte à internet."** (é o `localizedDescription` do erro; a tela mostra como está);
- corta o título em 100 caracteres no modelo (`LimiteTexto.titulo`: apara as pontas e corta; o campo de texto só corta,
  `cortarTitulo`, para não engolir o espaço entre palavras);
- pede um `sync` sem forçar ao `SyncManager` **depois** de gravar, sem esperar (`pedirEnvio`).

**`SyncManager`** (fase 3c): `isSyncing`, `pendentesRestantes` (as duas `StateFlow`) e `sync(forcar)`. A tela usa:
`pendentesRestantes` para a faixa (§6.1) e `sync(forcar = true)` para puxar para atualizar.

**Alterações não enviadas de uma viagem** (`alteracoesNaoEnviadas` do iOS): `contarAlteracoesDaViagem(cicloId): Int` no
repositório = dias e gastos da viagem com `syncStatus != synced` **ou** `deletadoEm != null` (inclusive os já apagados cujo
`DELETE` ainda não subiu); a edição da própria viagem **não** conta. Só o Fechar viagem usa (§7.4).

## 4. Um ViewModel por tela

`androidx.lifecycle.ViewModel` + `viewModelScope`, com `SavedStateHandle` onde há formulário. Nada de Hilt/Koin: uma fábrica
manual (`ViewModelProvider.Factory`) que pega o `repositorio`, o `syncManager`, o `relogio` e o `authService` de um
`ContainerDoApp` criado em `SoftSpendApp` (como o `AuthService` já é singleton de aplicação). Cada ViewModel expõe **um**
`StateFlow<EstadoDaTela>` (um `data class` imutável) e funções de ação; a tela só desenha o estado e chama as ações. Sem
`Context`, sem `Composable` e sem `android.*` dentro do ViewModel (para rodar como teste de unidade no PC).

| Tela | ViewModel | Arquivo da tela (`scenes/`) | Estado principal |
|---|---|---|---|
| Início | `InicioViewModel` | `InicioView.kt` | viagem do início, `ResumoViagem`, gastos de hoje, `diaTocado`, carregando, `erro` |
| Viagens | `ViagensViewModel` | `ViagensView.kt` | agora, próximas, anteriores, carregando, `erro` |
| Detalhe da viagem | `DetalheViagemViewModel` | `ViagensView.kt` (`DetalheViagemView`) | viagem, confirmação de excluir, `erro`; a lista é a de `TodosGastosViewModel` |
| Nova/Editar viagem | `NovaViagemViewModel` | `NewCicloView.kt` | `FormularioViagem`, `erroSalvar`, salvando, confirmar encurtar (`gastosEmRisco`) |
| Fechar viagem | `FecharViagemViewModel` | `FecharViagemView.kt` | resumo, checklist, formato, exportando, arquivo pronto, pendências |
| Lançar / editar gasto | `LancarGastoViewModel` | `ConfirmarGastoView.kt` | `RascunhoGasto`, `aviso`, salvando, faixa da diária |
| Detalhe do gasto | `DetalheGastoViewModel` | `DetalheGastoView.kt` | gasto, confirmar apagar, apagando, `erro` |
| Todos os gastos | `TodosGastosViewModel` | `TodosGastosView.kt` | filtro, busca, seções, contagem "sem foto" |
| Perfil e ajustes | `PerfilViewModel` | `PerfilView.kt` | nome, e-mail, tema, confirmar exclusão, carregando, `erro` |
| Abas (raiz) | `AbasViewModel` | `app/Navegacao.kt` | `hoje`, `pendentesRestantes`, usuário do menu |

O `AuthService` continua dono da sessão (entrar, sair, apagar conta): o `PerfilViewModel` só repassa `logout()` e
`deleteAccount()` e lê `estado`. **Nenhum ViewModel guarda `Throwable`**: o estado leva a frase já pronta (§6.3).

### 4.1 Lógica pura (sem Android, a mais testada)

Portada do iOS para funções e classes Kotlin puras em `models/` e `services/`, com **os mesmos nomes de teste** do Swift; a linha da previsão é a exceção nova, primeiro no Android:

| Kotlin | iOS (arquivo) | Testes |
|---|---|---|
| `ResumoViagem`, `DiaResumo`, `EstadoViagem`, `intervaloViagem`, `intervaloDoPeriodo`, `cicloDoInicio`, `cicloIdDoInicio`, `IntervaloDeViagem`, `comecouAntes` | `Tema/ResumoViagem.swift` | `ResumoViagemTests` (todos) |
| `ValoresViagem` (`diaria`, `total`; arredonda a 2 casas, `HALF_UP`), `codigoCidade`, `nomeCidade` | `ResumoViagem.swift`, `CartaoPassagem.swift` | `ResumoViagemTests` (`valores`, `codigos`) |
| `gruposViagens` | `ViagensView.swift` | `FormularioViagemTests` (`separaAgoraProximasEAnteriores`, `intervaloSemDiasUsaOPeriodo`) |
| `FormularioViagem`, `lerValorDigitado` | `ViewModels/FormularioViagem.swift` | `FormularioViagemTests` (todos, menos os dois `criarViagem...` que são do repositório) |
| `EncurtarViagem.gastosForaDoPeriodo` | `Services/EncurtarViagem.swift` | `EncurtarViagemTests` (todos) |
| `secoesTodosGastos`, `FiltroGastos`, `contagemSemComprovante` | `TodosGastosView.swift` | casos novos em §9 |
| `EstadoEnvio.de(...)`, `textoAlteracoesAguardando`, `textoGastosSemFoto` | `Componentes/EstadoEnvio.swift`, `AlertaPendencia.swift` | `EstadoEnvioTests` (todos) |
| `fraseFechamento`, `nomeArquivoExportacao` | `FecharViagemView.swift`, `CiclosViewModel.swift` | `NomeArquivoExportacaoTests` (os 5 puros) |
| `sobraDepois`, `LimiteTexto`, `LimiteValor` | `LancamentoGasto.swift`, `LimiteTexto.swift` | `LimiteTituloTests`, `LancamentoGastoTests` (a parte sem foto) |
| `formatarBRLCurto`, `formatarValorSemSimbolo`, `diaPorExtenso`, `diaDaSemana`, `periodoPorExtenso`, `dataCurta`, `horaCurta` | `ValorMonetario.swift`, `BarrasPorDia.swift`, `CartaoPassagem.swift`, `LinhaGasto.swift`, `AvisoDiaria.swift` | `FormatacaoTests` |
| `previsaoDoFim`, `frasePrevisao`, `ResumoViagem.saldoPrevisto` | — (regra nova, primeiro no Android) | `PrevisaoViagemTest` |

Regras que um erro aqui quebra sem barulho:
- **Dinheiro é `BigDecimal` do começo ao fim**, nunca `Double` (nem para a barra: a proporção da barra é a única conta em
  `Double`, só para desenhar, como no `DiaResumo.proporcao` do iOS). Compare com `compareTo`, nunca com `equals`.
- `formatarBRL` já existe (`tema/Tema.kt`); `formatarBRLCurto` ("R$ 450" inteiro, "R$ 147,70" com centavos) e
  `formatarValorSemSimbolo` ("104,60") entram aqui. Espaço normal depois de "R$" (o iOS troca o espaço sem quebra por um comum;
  o `NumberFormat` do Java usa `U+00A0`, trocar igual).
- Um dia vale pela **data do dia** (`dia.data`), não pelo horário em que o gasto foi criado (`gastoAs2350ContaNoDia`).
- `ResumoViagem.semComprovante` conta a remoção pendente como "sem comprovante" (`remocaoPendenteDoComprovanteContaComoSemComprovante`).
- `previsaoDoFim` só vale durante a viagem, a partir do 2º dia e com total maior que zero. Os dias são contínuos do primeiro
  ao último e um dia ausente vale zero. A média é a soma dos dias antes de hoje dividida pela quantidade deles; hoje e cada
  dia que falta entram pelo maior entre essa média e o que já está lançado neles. O saldo previsto é total menos essa
  previsão, arredondado para o real inteiro (`HALF_UP`). `frasePrevisao` tem só: "No ritmo atual, você termina com
  {BRLCurto} sobrando.", "No ritmo atual, você passa {BRLCurto} do total." e "No ritmo atual, você gasta o total certinho."
- Gasto, dia ou viagem com `deletadoEm` **não existem** para nenhuma tela nem para nenhuma conta (`deletadoNaoContaEmNada`).

## 5. Tema, cores, tamanhos e componentes

- Cores só por `coresTema` (e `Categoria` ganha a cor `cat-*` do iOS no `Tema.kt`: `cat-alimentacao`, `cat-transporte`,
  `cat-lazer`, `cat-compras`, `cat-outros`, mesmos valores claro/escuro dos colorsets de `Assets.xcassets/Tema`). Nenhum
  `Color(0xFF...)` solto (regra do `AGENTS.md`). Espaços e raios só por `Espaco` e `Raio`.
- `PreferenciaTema` (`Automático`, `Claro`, `Escuro`) já existe no `Tema.kt`; a fase 4 **liga** a preferência (chave
  `temaApp`) à raiz: `SoftSpendTema(escuro = ...)` lê do DataStore/preferências que a 2b já usa, e a mudança vale na hora, no app
  inteiro.
- Componentes novos em `componentes/`, com o nome do Swift: `CartaoPassagem`, `BarrasPorDia`, `LinhaGasto`,
  `LinhaGastoCompacta` (privada de Todos os gastos no iOS), `AlertaPendencia`, `IconeEstadoEnvio`, `IconeCategoria`,
  `ValorMonetario`, `AvatarIniciais`, `CampoFormulario`, `FluxoQuebrado` (`FlowRow`), `BotaoPrincipalCarregando`,
  `DialogoDeErro`. `Botoes.kt`, `LarguraLegivel.kt` e `SimboloBilhete.kt` já existem (fases 1 e 2).
- Fonte "larga" (`Tipografia.larga`) só no valor de destaque e nos códigos da passagem, como no iOS.

## 6. Estados e textos que valem para todas as telas

### 6.1 "N alterações aguardando envio"

Faixa fina **sobre a barra de abas**, aparece quando `SyncManager.pendentesRestantes > 0` e a barra está visível:
ícone de nuvem cortada (`CloudOff`, sem descrição) + o texto de `textoAlteracoesAguardando(n)`:

- 1 → **"1 alteração aguardando envio"**
- n → **"N alterações aguardando envio"**

Letra pequena (`caption`), cor `textoFraco`, fundo `superficie`, centralizada, altura mínima 28 dp que **cresce** com a fonte
grande (nunca altura fixa). É um único elemento de acessibilidade com o texto inteiro; mudança de valor é anunciada com
`liveRegion = Polite` (o TalkBack lê "3 alterações aguardando envio" sem tirar o foco). Ao tocar não faz nada (o iOS também
não). O envio acontece sozinho; "puxar para atualizar" no Início força.

### 6.2 Estado de envio de cada gasto (`EstadoEnvio`)

Igual ao iOS, derivado de `syncStatus` e `syncError` (sem mutar nada):

| Estado | Quando | Ícone | Frase do TalkBack (`rotuloAcessivel`) | Texto na linha "Envio" do Detalhe |
|---|---|---|---|---|
| `Enviado` | `synced` | nenhum | nenhuma | "Enviado" |
| `Aguardando` | `pending` ou `syncing` | nuvem cortada | "Aguardando envio" | "Aguardando envio" |
| `Falhou(texto)` | `failed` | triângulo | "Falha ao enviar" | "Falha ao enviar" + o `syncError` embaixo, em letra pequena |
| `ApagadoEmOutroAparelho` | `syncError` = texto fixo de 404 do `SyncEngine` | triângulo | o próprio texto | "Apagado em outro aparelho" + o texto embaixo |
| `AguardandoAssinatura` | gasto não `synced` e a viagem dele com `syncError` = "assinatura necessária" | cadeado | "Assinatura necessária" | "Assinatura necessária" + o texto embaixo |

Precedência (a do `EstadoEnvio.de`): "apagado em outro aparelho" > "aguardando assinatura" > pelo `syncStatus`. Falha sem texto
mostra "Não foi possível enviar". Ícone em `textoFraco`, menos `Falhou` e `ApagadoEmOutroAparelho` em `alertaTexto`.
O estado **nunca depende só de cor ou de ícone**: a linha do gasto leva o texto no rótulo de acessibilidade (§8).

### 6.3 Erros

Duas formas, as mesmas do iOS:
1. **Diálogo de erro** (`ErrorManager` do iOS) para o que falha sem formulário aberto (carregar, apagar, exportar): `AlertDialog`
   com título **"Erro"**, a mensagem do `APIError` (os textos já existem da fase 2a) e, se o erro trouxe `request_id`, uma linha
   pequena **"ID: <request_id>"**; botão **"OK"**. Fica no componente `DialogoDeErro`. Um por vez; o ViewModel guarda
   `erro: MensagemDeErro?` (`titulo`, `mensagem`, `requestId`) e a tela chama `erroLido()` ao fechar.
2. **Aviso dentro do formulário** (Nova viagem, Lançar, Detalhe do gasto): o formulário continua aberto e o texto aparece em
   vermelho/alerta **perto do botão** (`estouro` na Nova viagem, `alertaTexto` no Lançar); o diálogo da raiz **não** aparece
   por cima de formulário (no iOS ele não aparece sobre `fullScreenCover`, e seria um aviso em dobro).

`ErroSemEspaco` tem a frase própria (§3). `CancellationException` **nunca** vira mensagem (relança), como a 2a e o
`AuthService` já fazem. Sem internet **não é erro** nas telas de leitura: mostra o que há no aparelho (o repositório já lê do
Room primeiro); só "Fechar viagem → Gerar e compartilhar" precisa de internet (§7.4). A única exceção é abrir uma viagem que
**não tem nenhum dia no aparelho** e cuja leitura falhou (ou não há rede): sem aviso a tela ficaria vazia, então
`abrirViagem` sobe `ErroLeituraDaViagem` com a frase de rede de sempre ("Sem conexão com o servidor. Confira a internet e
tente de novo.") e a tela mostra o diálogo.

### 6.4 Vazio

Cada lista tem o vazio com **o texto do iOS**, nunca uma tela em branco:

| Onde | Texto |
|---|---|
| Início, sem viagem | título "Nenhuma viagem agora" + "Crie a viagem antes de sair para acompanhar quanto ainda dá para gastar a cada dia." + botão "Nova viagem" |
| Início, hoje sem gastos | "Nenhum gasto hoje" |
| Viagens, sem nenhuma | "Nenhuma viagem ainda" + botão "Nova viagem" |
| Todos os gastos, sem gastos ou filtro sem resultado | "Nenhum gasto aqui" |
| Todos os gastos, busca sem resultado | "Nenhum gasto encontrado" |
| Fechar viagem, sem gastos | "Nenhum gasto lançado" |
| Detalhe do gasto, gasto apagado ou inexistente | "Gasto não encontrado" |
| Perfil, nome ou e-mail vazio | "—" (nome vazio no cabeçalho: "Usuário") |

### 6.5 Carregando

Só o Início tem indicador de página inteira (`CircularProgressIndicator` centralizado), e **só** enquanto carrega **e** não há
nenhuma viagem no aparelho (`isLoading && allCiclos.isEmpty`). Com dados locais a tela já aparece e a leitura do servidor
acontece por baixo, sem girar (offline-first, como o iOS). Botões que salvam mostram o indicador dentro do botão e ficam
desligados enquanto `salvando` (o segundo toque nunca cria dois gastos: `iniciarSalvamento()` do iOS, síncrono, antes da
corrotina).

## 7. As telas

Os textos entre aspas são **os do iOS, caractere por caractere** (incluindo os acentos, os pontos e as maiúsculas). A única
troca permitida é a regra do app inteiro: "iPhone" → "celular", "App Store" → "Play Store", "Safari" → "navegador". Cor, ordem e
hierarquia seguem o Swift; o que muda por ser Android está dito em cada tela.

### 7.1 Início (`InicioView`)

Topo: logo `SimboloBilhete` + "SoftSpend" (cabeçalho de acessibilidade) e o avatar. O avatar (`AvatarIniciais`, duas primeiras
letras do nome em maiúsculas, "?" se vazio) abre um `DropdownMenu` com o cabeçalho (nome, ou "Usuário"; e-mail se houver) e os
itens **"Perfil e ajustes"** (abre `perfil`) e **"Sair"** (em `estouro`; chama `authService.logout()`). Rótulo do avatar:
"Menu da conta" (aberto: "Fechar menu da conta").

Conteúdo por estado (`ResumoViagem.estado` da viagem do início):
- **Sem viagem** (ou sem dias): vazio da §6.4; rodapé "Nova viagem" (principal).
- **Carregando sem dados**: §6.5.
- **Antes** (`antes(diasFaltando)`): passagem; seção "Antes de viajar" com as duas dicas ("Fotografe todo comprovante na hora,
  mesmo os pequenos." e "Táxi e aplicativo: peça o recibo por e-mail."); rodapé "Editar viagem" (secundário, abre `editar_viagem`).
- **Durante**: passagem; aviso "N gastos sem foto" + "Adicionar" (§7.1.2); seção "Hoje" com o link "Todos os gastos" (abre
  `todos_gastos?filtro=todos`); lista de hoje (`LinhaGasto`) ou "Nenhum gasto hoje"; rodapé "Lançar sem foto" (fase 4; na fase 5
  volta "Fotografar comprovante" ao lado).
- **Encerrada**: passagem; aviso de sem foto; rodapé "Fechar viagem" (principal, abre `fechar_viagem/{id}`).

**Puxar para atualizar** (`PullToRefreshBox`): `SyncManager.sync(forcar = true)`; o indicador some quando `isSyncing` volta a
`false`. Sem internet não mostra erro (o `SyncManager` só publica a contagem local).

**Dias da viagem do Início** (o `loadCiclos` do iOS, PR #343): ao abrir o Início e no puxar, a lista de viagens
(`atualizar`) e os dias e gastos da viagem do Início já guardada no aparelho (`abrirViagem`) são lidos ao mesmo tempo —
assim o gasto lançado ou apagado em outro aparelho chega sem abrir a viagem. Falha dos dias não abre diálogo (vai ao
log só com o tipo do erro); a da lista continua avisando. O `abrirViagem` confere, dentro de cada transação, que a
viagem segue no aparelho e não foi apagada: se a lista a tirou no meio, sai sem gravar.

#### 7.1.1 A passagem (`CartaoPassagem`)

Cartão `superficie`, raio 20 (`Raio.passagem`), com os dois recortes laterais e o picote (desenho, `Canvas`). Sem origem
(o app ainda não guarda origem, como o `origem = nil` do iOS): lado único "Para {cidade}" + o código de 3 letras do destino.
- Linha do período à direita: durante "{dia}º de {de} dias"; antes: vazio; depois: "1 dia" ou "N dias".
- **Durante**: "Ainda dá para gastar hoje" + valor em destaque; se passou da diária, no lugar: "Passou {valor} hoje" em `estouro`
  (uma linha só, encolhe em vez de quebrar). Abaixo: "Você gastou {BRL} dos {BRLCurto} de hoje" e as barras por dia.
  Com `saldoPrevisto != null`, a frase de `frasePrevisao` fica abaixo das barras, em 13 sp; na falta ela usa `estouro`,
  nas outras `textoFraco`.
- **Antes**: "Começa" (ou "Começa em") e "amanhã" ou "{n} dias" em destaque; "{total} para {N dias}, {diária} por dia".
- **Encerrada**: "Viagem encerrada" e "Você gastou {BRL} dos {BRLCurto}".

Barras por dia (`BarrasPorDia`): uma por dia da viagem, altura = gasto/diária (teto 125%), hoje em `marca`, dia que passou em
`estouro`, futuro tracejado. Tocar numa barra mostra, por 4 segundos, o total daquele dia numa linha abaixo da passagem
("{21 de julho}: ainda não chegou" / "{dia}: gastou {BRL}" / "{dia}: gastou {BRL}, passou {BRLCurto}"); tocar na mesma barra
esconde. Rótulo de acessibilidade da barra: `textoAcessivelBarra` ("Hoje, 21 de julho, gastou R$ 40").

#### 7.1.2 Pendência "sem foto"

`AlertaPendencia`: faixa `alertaFundo` com **"N gastos sem foto"** (1 → "1 gasto sem foto") e **"Adicionar"** à direita;
some com 0. Toque abre `todos_gastos?filtro=sem_comprovante`. Dica de acessibilidade: "Adicionar as fotos".

#### 7.1.3 Apagar gasto da lista de hoje

Pressão longa na linha abre o menu **"Apagar gasto"** (destrutivo), como o `contextMenu` do iOS. Igual ao iOS: **apaga sem pedir
confirmação** (a confirmação só existe no Detalhe do gasto). No Android a ação também é uma `customAction` de acessibilidade
(§8), porque o TalkBack não faz pressão longa fácil. Falha → diálogo de erro (§6.3.1).

### 7.2 Viagens (`ViagensView`)

Título grande "Viagens" e, na barra, o botão de texto **"Comparar"** (rótulo "Comparar viagens", sempre visível, abre
`comparar_viagens` depois do `acesso.exigirAcesso()`, §7.9) e o botão "+" com rótulo **"Nova viagem"**. Três seções, cada uma
só se tiver itens:
- **"Agora"**: cartão com contorno `marca` (a viagem do início): "{COD}" (código de 3 letras) + estado à direita ("dia 4/6",
  "amanhã", "em N dias", "encerrada"), "{Cidade}, {20 a 25 de julho}", barra de progresso (gasto/total) e "{gasto} de {total}".
  Rótulo de acessibilidade: "{Cidade, período}, dia 4 de 6. Gastou {gasto} de {total}".
- **"Próximas"** (da mais perto para a mais longe): linhas com o **total** da viagem. Rótulo: "{Cidade, período}, total de {valor}".
- **"Anteriores"** (da mais recente para a mais antiga; sem datas, no fim): linhas com o que foi **gasto** e o botão **"PDF"**
  (abre `fechar_viagem/{id}`; rótulo "PDF de {Cidade}"). Ao chegar à última linha, `carregarMaisViagens()`. Rótulo: "{Cidade,
  período}, gastou {valor}".
- Vazio: §6.4. Tocar numa viagem faz `abrirViagem(id)` e abre `viagem/{id}`; **não troca** a viagem do Início.
- Pressão longa numa viagem: menu "Abrir viagem" e "Fechar viagem e PDF" (e `customAction` equivalentes).

### 7.3 Nova viagem e Editar viagem (`NewCicloView` + `FormularioViagem`)

Tela cheia sem a barra de abas. Barra do topo: **"Cancelar"** à esquerda (com seta) e o título "Nova viagem" / "Editar viagem"
no meio (cabeçalho de acessibilidade). Campos, nesta ordem:
1. **"Destino"**, dica "Cidade, UF", capitaliza palavras, sem autocorreção, ação "próximo" vai ao Total; corta em 100 caracteres.
2. **"Ida"** e **"Volta"**, lado a lado, mostrando `dd/MM`; tocar abre o `DatePicker` do Material 3 (um calendário por vez),
   em português; a janela é hoje ± 4 anos, **estendida até a data original** ao editar viagem antiga (`intervaloIda`,
   `intervaloVolta`); mudar a ida para depois da volta empurra a volta.
3. Texto dos dias: "1 dia", "{n} dias, contando ida e volta" ou, se a volta é antes da ida, **"A volta precisa ser no dia da ida
   ou depois"** em `estouro`.
4. **"Total da viagem"** com "R$", teclado decimal, valor em destaque (negrito grande); rótulo "Total da viagem, em reais".
5. A linha **"um calcula o outro"** (rótulo de acessibilidade "Total e diária ligados: um calcula o outro").
6. **"Diária"** com "R$", teclado decimal; rótulo "Diária, em reais".
- O erro de validação (`FormularioViagem.erro`) aparece embaixo, em `estouro`, ao tocar no botão: "Informe o destino" / "A volta
  precisa ser no dia da ida ou depois" / "Informe o total ou a diária" / `LimiteValor.mensagem` ("O valor máximo é R$
  99.999.999,99") / "Escolha datas até 4 anos antes ou depois de hoje" / "A diária ficaria abaixo de R$ 0,01. Aumente o total ou
  encurte a viagem". Mudar qualquer campo limpa o erro.
- Botão **"Criar viagem"** (editar: **"Salvar alterações"**), fixo embaixo, `imePadding()`; com `salvando` fica desligado com o
  indicador dentro. Ao sair de um campo de valor, reformata ("2.700,00").
- Regra de ouro dos campos ligados (`FormularioViagem`): o campo que a pessoa digitou por último **fica**, o outro acompanha;
  mudar as datas mantém o último campo digitado e recalcula o outro; o campo em edição nunca é reescrito.

**Editar** — duas travas do iOS, com os mesmos textos:
- Viagem ainda sem `backendId` (criada sem internet, ou parada em "Assinatura necessária"): **edita normal** (23/12; a
  gêmea do iOS tira a mesma trava, "A viagem ainda está sincronizando"). A viagem fica pendente e sobe num
  `POST` só, já com os campos novos; se um `POST` anterior chegou ao servidor e a resposta se perdeu, a resposta
  deduplicada pelo `client_id` não bate com o pedido e o motor manda o `PUT` na passada seguinte.
- Viagem com `backendId` e sem dias locais: pede `abrirViagem(id)` ao abrir a tela; se ainda não chegaram:
  **"Os dias da viagem ainda estão carregando. Tente de novo em instantes."**
- **Encurtar** com gastos fora das novas datas (`EncurtarViagem.gastosForaDoPeriodo`): diálogo **"Encurtar a viagem?"**, texto
  "1 gasto de dia fora das novas datas será excluído." ou "{n} gastos de dias fora das novas datas serão excluídos.", botões
  **"Salvar e excluir"** (destrutivo) e **"Cancelar"**. Sem gastos em risco não pergunta.

Falha ao salvar: `ErroSemEspaco` mostra a frase dele; qualquer outra: **"Não foi possível criar a viagem. Tente novamente."**
(editar: **"Não foi possível salvar a viagem. Tente novamente."**); o formulário fica aberto. Sucesso: zera o estado e volta.
`criarViagem` abre a viagem do início como no carregamento: criar uma viagem no período de outra **não tira a que está em
andamento do lugar** (`criarViagemNoPeriodoDeOutraMantemAAtiva`).

### 7.4 Fechar viagem (`FecharViagemView`)

Título "Fechar viagem" (barra). De cima para baixo:
- **Cartão-resumo**: "{Cidade}, {20 a 25 de julho}" (ou "Viagem"); "Gasto" com o valor grande à esquerda e "de" com o total à
  direita (rótulo: "Gasto {BRL} de {BRLCurto}"); e `fraseFechamento`: "Sobrou {BRLCurto}." / "Passou {BRLCurto} do total." /
  "Gastou o total certinho." + "Nenhum dia passou da diária." / "Um dia passou da diária." / "{n} dias passaram da diária."
- **"Antes de gerar"** (cabeçalho): checklist. Sem gastos: "Nenhum gasto lançado". Com gastos: "1 gasto com comprovante" /
  "{n} gastos com comprovante" (check, `ok`) e, se faltar, "{n} sem foto" (exclamação, `alertaTexto`) com o botão **"Resolver"**
  (rótulo "Resolver gastos sem foto"; abre `todos_gastos?filtro=sem_comprovante&cicloId={id}`).
- **"Formato"** (cabeçalho): duas opções, **"PDF" / "com as fotos"** e **"CSV" / "planilha"**; a escolhida tem contorno `marca`
  e `selected = true` na acessibilidade (grupo `selectableGroup`, cada uma um `RadioButton` semântico). Padrão: PDF.
- Rodapé: botão **"Gerar e compartilhar"** (com o indicador dentro enquanto gera; desligado se a viagem sumiu) e, se há sem
  foto, a nota **"Dá para gerar mesmo com pendências; elas aparecem marcadas."**

**Gerar** (`FecharViagemViewModel.exportar`): é o `exportarCiclo` do iOS, com a mesma ordem.
1. Se a viagem tem alterações não enviadas (ou ainda não tem `backendId`) e não se aceitou pendências: `sync(forcar = true)`,
   esperando **no máximo 20 s** e **sem cancelar** o envio (`EsperaComTeto`; o teto é injetável nos testes).
2. Sem `backendId` depois disso: erro "A viagem ainda não foi enviada. Conecte-se à internet e tente de novo." (a mensagem do iOS, `statusCode 400`).
3. Se ainda sobram alterações e não se aceitou: **não exporta** e pergunta: diálogo com o título **"1 alteração ainda não foi
   enviada e fica fora do relatório"** (ou **"{n} alterações ainda não foram enviadas e ficam fora do relatório"**), botões
   **"Gerar assim mesmo"** e **"Cancelar"**. "Gerar assim mesmo" exporta direto, sem novo sync.
4. `GET /ciclos/{backendId}/export?formato=pdf|csv&comprovantes=imagem` (rota nova no cliente de **upload** da 2a, 90 s de
   leitura; `comprovantes` fixo em `imagem` como o iOS). Sem internet (`UnknownHostException`/`IOException` de conexão): diálogo
   **"Sem conexão"** com **"Você precisa estar online para exportar o relatório."**. `403 subscription_required` (fase 8 troca
   por abrir os planos): na fase 4 é o diálogo de erro comum, com a mensagem do `APIError`. Outros: diálogo de erro comum.
5. Grava no `cacheDir/relatorios/` (não em `files/`) com o `nomeArquivoExportacao` (só letra, número, "-" e "_"; o resto
   vira "-"; repetições e pontas somem; corta em 60; "viagem" se não sobra nada: `relatorio_<nome>.pdf|csv`) e abre a **folha de
   compartilhar** (`Intent.ACTION_SEND` por `FileProvider`, com `FLAG_GRANT_READ_URI_PERMISSION`; `authorities` =
   `${applicationId}.arquivos`; só `cache-path/relatorios/`). **Sem permissão nova no manifesto** (o teste da 1 continua: só
   `INTERNET`). O arquivo do relatório contém dado financeiro: apagar os de `relatorios/` ao abrir o app e ao sair da conta
   (entra no `apagarDadosLocais`).
6. Sair da tela no meio da geração **cancela** a corrotina e solta o estado (`onDisappear` do iOS); a corrotina cancelada não
   escreve mais no estado.

### 7.5 Lançar gasto e Editar gasto (`LancarGastoView` + `ConfirmarGastoView`)

Fase 4 = só o caminho **sem foto**: abre direto na etapa "confirmar" (é o `comFoto: false` do iOS). Tela cheia sem a barra de
abas. Voltar: **"Cancelar"** com seta (editando também "Cancelar"; na fase 5, com foto, "Refazer foto").
- Cabeçalho: miniatura da câmera (só a caixa vazia na fase 4; a fase 5 liga), o status e o **valor** grande com "R$" (teclado
  decimal, rótulo "Valor em reais", encolhe até 60%). Status: **"Novo gasto"** / **"Editar gasto"** (as variantes de leitura e
  comprovante são da fase 5).
- Aviso do teto de valor (`LimiteValor.mensagem`) e `aviso` do salvamento, em `alertaTexto`, acima da Descrição.
- **"Descrição"** (dica "Ex.: almoço, táxi"; corta em 100; ação "concluído").
- **"Data"**: menu com os dias da viagem como "Quarta, 23/07" (sem "-feira"); o escolhido tem check; rótulo "Data, 23 de julho".
  Sem dia escolhido: "Escolher". Padrão: o dia de hoje, senão o primeiro dia da viagem (`diaDeHoje`); **um dia por data**
  (`diasValidos`: com duplicata antiga fica o que já tem `backendId` ou mais gastos).
- **"Categoria"** (cabeçalho): `FlowRow` de chips, um por `Categoria`: "Alimentação", "Transporte", "Lazer", "Compras",
  "Outros" (ícones `fork.knife` → `Restaurant`, `car` → `DirectionsCar`, `gamecontroller` → `SportsEsports`, `bag` →
  `ShoppingBag`, `ellipsis` → `MoreHoriz`); o escolhido na cor da categoria, `selected = true`. Padrão: Alimentação.
- **"Quem pagou"**: menu depois da Categoria com **"Não informado"** (padrão), **"Do próprio bolso"**, **"Cartão da empresa"**
  e **"Adiantamento"** (a escolhida tem check; rótulo "Quem pagou, {opção}"); embaixo, "Só o que você pagou do próprio bolso
  entra no total a reembolsar." Ao editar, abre na marca gravada.
- **Faixa da diária**, só durante a viagem e só se o dia é o de hoje: "Hoje ainda sobra **{BRL}** depois deste" (`ok`/`okFundo`)
  ou "Passa **{BRL}** da diária" (`alertaTexto`/`alertaFundo`). Na edição, o valor antigo já está no total de hoje: desconta
  `valorOriginal` se o dia original também era hoje (`sobraDepois`).
- Botão fixo **"Salvar gasto"** (editando: **"Salvar alterações"**), desligado (opacidade 0,45) até `podeSalvar` = descrição não
  vazia + valor > 0 + valor ≤ teto + dia escolhido + não salvando.
- Salvar: `iniciarSalvamento()` (síncrono) → `criarGasto`/`editarGasto` → fecha. Falha: `ErroSemEspaco` mostra a frase dele no
  `aviso`; `GastoApagado` mostra **"Este gasto foi apagado. A edição não foi salva."**; outra: **"Não foi possível salvar o
  gasto. Tente novamente."**; o formulário fica aberto com o que foi digitado.
- O que o usuário digita nunca é sobrescrito (`marcarEditado` do iOS) — na fase 5, a leitura do comprovante respeita isso.
- O valor aceita "43,10", "43.10", "R$ 1.183" (`lerValorDigitado`); inválido vale 0 (e o botão fica desligado).

### 7.6 Detalhe do gasto (`DetalheGastoView`)

Título curto na barra e o botão **"Editar"** (abre `lancar/{cicloId}/{gastoId}`). Corpo, de cima para baixo:
- (Fase 5: foto grande.) Na fase 4 não há bloco de foto; começa pelo nome.
- Nome do gasto (cabeçalho) e o valor em destaque (`ValorMonetario`, rótulo com o BRL completo).
- Com marca de "Quem pagou", embaixo do valor (depois de "Lançado por …" quando houver): **"Pago: {rótulo}"** (por exemplo,
  "Pago: Do próprio bolso"); sem marca, nenhuma linha.
- Lista de 4 linhas (cada uma um único elemento de acessibilidade, "rótulo valor"): **"Data"** ("23/07, 13:42": `dataCurta` +
  `horaCurta` do `criadoEm`), **"Categoria"**, **"Comprovante"** ("anexado" com check em `ok`; sem foto: "sem foto" em
  `textoFraco` na fase 4; a fase 5 põe o botão "Adicionar comprovante"), **"Envio"** (§6.2, com o texto de detalhe embaixo).
- Botão **"Lançar de novo"** (`marcaTexto`, altura mínima 48 dp) acima de "Apagar gasto", também em gasto de outra
  moeda. Ao tocar: se a viagem do gasto tem o dia de hoje, o destino é ela; senão o destino é o
  `ViagemDoDia.viagemEDia(hoje, viagens, fuso)`. Sem destino, o diálogo **"Não deu certo"** mostra **"Crie a viagem desta
  data para lançar"** e nada navega. Com destino, abre uma vez
  `lancar/{cicloId}?comFoto=false&copiarDe={gastoId}`: o rascunho copia descrição, valor e categoria; em outra moeda
  copia a moeda e o valor original e pede a cotação do dia (`RascunhoGasto.copiando`), sem comprovante, sem virar
  edição e sem marcar campos como digitados. O dia é o de hoje (sem cair no primeiro dia) e salvar chama `criarGasto`
  sem mexer no gasto de origem.
- Botão **"Apagar gasto"** (destrutivo, em `estouro`, altura mínima 48 dp), desligado enquanto apaga. Pede confirmação:
  título **"Apagar este gasto?"**, mensagem "{título}, {BRL}. O gasto sai da viagem.", botões **"Apagar gasto"** e **"Cancelar"**.
  Sucesso: volta. Falha: diálogo **"Não deu certo"** com **"Não foi possível apagar o gasto. Tente novamente."** e **"OK"**
  (o iOS usa o alerta próprio da tela aqui, não o do `ErrorManager`).
- Gasto apagado ou inexistente (inclusive apagado no sync enquanto a tela estava aberta): "Gasto não encontrado", centralizado.

### 7.7 Todos os gastos (`TodosGastosView`) e Detalhe da viagem (`DetalheViagemView`)

Título "Gastos" (grande na aba Gastos; pequeno quando aberta de outra tela); a viagem vai no subtítulo "{Cidade} · {20 a 25 de
julho}" (no Android, uma segunda linha da barra). A aba Gastos mostra a viagem do início; `todos_gastos` com `cicloId`, a
daquela viagem.
- **Busca**: campo "Buscar gasto ou local" (lupa; "x" "Limpar busca" quando há texto; ação "buscar"), por título, ignorando
  maiúsculas e acentos (`localizedStandardContains`), sem espaços nas pontas.
- **Filtros** (chips em linha rolável): **"Todos"**, **"Sem foto (N)"** (alerta; tocar de novo volta a "Todos") e o menu
  **"Categoria"** ("Todas as categorias" + as 5; escolhida, o chip mostra o nome dela; rótulo "Filtrar por categoria" /
  "Categoria, {nome}"). Chip escolhido: texto `fundo` sobre `texto` (invertido), `selected = true`.
- **Seções por dia**, do mais recente ao mais antigo, só dias com gasto que passe nos filtros: cabeçalho "{Terça}, {23}" à esquerda
  e à direita "{gasto do dia inteiro} de {diária}" (+ "+{passou}" em `estouro` se passou). Total do cabeçalho = **todos** os
  gastos do dia, não só os filtrados (`SecaoGastosDia.total`). Rótulo do cabeçalho: "Terça, 23: R$ 80,00 de R$ 450, passou R$
  38" (cabeçalho de acessibilidade). Dentro, do gasto mais recente ao mais antigo, `LinhaGastoCompacta`: ícone da categoria, título
  (1 linha), ponto de alerta se falta foto, `IconeEstadoEnvio`, valor sem "R$". Rótulo: "{título}, {categoria}, {BRL}{, falta a
  foto}{, aguardando envio ...}". Toque abre `gasto/{id}`.
- Vazio: §6.4.
- **Detalhe da viagem** (`viagem/{cicloId}`) = esta mesma lista (com o `cicloId`) + o menu **"Ações da viagem"** (⋮): **"Lançar
  gasto"** (abre `lancar/{cicloId}`), **"Fechar viagem e PDF"**, **"Editar viagem"** e **"Excluir viagem"** (destrutivo; o
  "Importar fatura do cartão" entra na fase 5). Excluir pede: título **"Excluir {Cidade}?"** (ou "Excluir viagem?"), mensagem **"A
  viagem e todos os gastos dela serão apagados."**, botões **"Excluir viagem"** e **"Cancelar"**; sucesso volta; falha: diálogo
  de erro. Ao abrir, `abrirViagem(id)` (sem trocar a do Início).
- No topo do **Detalhe da viagem**, quando algum gasto vivo lançado pela pessoa logada tem marca de "Quem pagou":
  **"A reembolsar: R$ …"**, acima de "Quem está na viagem" quando as duas aparecem; soma só os gastos "Do próprio bolso"
  que ela lançou, em reais (sem nenhum deles, aparece "R$ 0,00") e é só informativo — não entra no saldo, na diária nem
  no teto. Na viagem compartilhada, gasto lançado por outra pessoa não soma nem faz a linha aparecer.

### 7.8 Perfil e ajustes (`PerfilView`, de verdade)

Substitui o provisório da 2c, **mantendo** o que ele já faz (Sair e Excluir conta, com os mesmos textos e a mesma confirmação) e
corrigindo as três sugestões da revisão da 2c (listadas abaixo). Título "Perfil e ajustes" (barra). Seções:
- Cabeçalho: círculo com as iniciais (80 dp), nome ("Usuário" se vazio) e e-mail.
- **"Conta"**: linhas "Nome", "E-mail" (cada uma com o valor, "—" se vazio, 1 linha, corta no meio) e "Senha" com "••••••••"
  (valor de acessibilidade "oculta").
- **"Preferências"**: "Tema" com menu **"Automático"**, **"Claro"**, **"Escuro"** (rótulo "Tema, Automático"); vale na hora.
- **"Sobre"**: "Termos de Uso", "Política de Privacidade" e "Suporte" (abrem o navegador, `LinksLegais` da 2b) e o texto de apoio
  **"Termos, privacidade e ajuda abrem no navegador."** (o iOS diz "no Safari").
- **"Sair da conta"** (em `estouro`) e **"Excluir conta"** (pequeno, `textoFraco`), como na 2c.

Correções que vêm da revisão da 2c (entram aqui, com teste cada uma): (1) **Excluir conta roda num escopo que sobrevive à
tela** (o `escopo` do `AuthService`), não em `rememberCoroutineScope`: girar a tela ou voltar durante o `DELETE` não cancela a
chamada; (2) **"Sair da conta" fica desligado enquanto `carregando`**; (3) `ApagarDadosLocais` agora também limpa os relatórios
de `cacheDir/relatorios/` (§7.4) e **o `userId` passa a ser usado** (a 3a já faz o banco por `userId`).

### 7.9 Comparar viagens (`CompararViagensView`, fase 11b)

Gêmea do `Scenes/CompararViagensView.swift`; regra e textos em `docs/telas-dividir-e-comparar.md` §2. Rota `comparar_viagens`,
empilhada sobre as abas (como `viagem/{cicloId}`), com o `ComparacaoViagensViewModel` (11a) pela fábrica. Só lê o que já está
no aparelho: nada novo na rede e nenhum título ou valor em log. Barra "Comparar viagens" com voltar e quatro estados:
- **Carregando:** `CircularProgressIndicator` no meio.
- **Erro:** a mensagem do ViewModel (`alertaTexto` sobre `alertaFundo`, como o iOS) e o botão "Tentar de novo".
- **Vazio** (menos de 2 viagens comparáveis): "Compare suas viagens" (cabeçalho), "Encerre pelo menos 2 viagens com gastos
  para ver uma ao lado da outra." e o botão principal "Ver viagens", que volta.
- **Pronto:** o aviso das incompletas (se houver); com uma viagem destacada, a linha de porcentagens (lida como "Divisão de
  {tituloCurto}: …"); o gráfico; a tabela.

Gráfico desenhado à mão (`Canvas`, sem biblioteca): 240 dp, uma barra empilhada por viagem na ordem da lista (a mais recente
à esquerda), segmentos com `Categoria.cor`, altura proporcional ao maior total (conta em `BigDecimal`), rótulo `tituloCurto`
com até 2 linhas, 76 dp por viagem no mínimo com rolagem horizontal quando passa da tela. Tocar numa barra destaca a viagem
pelo índice. O gráfico não é lido pelo TalkBack (`clearAndSetSemantics {}`); a tabela lê cada viagem.

Tabela: uma linha por viagem (botão, mínimo 48 dp) com título e total, "N dias" e "Média R$ … por dia", e "N dias acima da
diária" (em `estouro` quando passa de 0). Rótulo = `descricaoAcessivel`, ação "Mostra a divisão por categoria", estado
"selecionada" na destacada; com uma destacada, as outras (barra e linha) ficam a 40% de opacidade. Tocar de novo tira o
destaque. Testes: `CompararViagensViewTest`, o "Comparar" em `ViagensViewTest` e a rota em `NavegacaoAppTest`.

## 8. Acessibilidade (TalkBack e fonte grande)

Vale para toda tela e é parte do "pronto" de cada tarefa.

**TalkBack**
- Todo elemento que o iOS esconde do VoiceOver (`accessibilityHidden`) vira `Modifier.clearAndSetSemantics {}` ou
  `contentDescription = null`: ícones decorativos, o picote da passagem, a lupa da busca, as setinhas.
- Todo elemento que o iOS agrupa (`accessibilityElement(children: .combine/.ignore)` + `accessibilityLabel`) vira **um** nó:
  `Modifier.semantics(mergeDescendants = true) { contentDescription = ... }` com a **frase do iOS** (listadas em §7). Linha de
  gasto = uma frase só ("Almoço, Alimentação, R$ 80,00, falta a foto, aguardando envio").
- Título de seção e de tela: `heading()` (o `isHeader` do iOS). Botão: `Role.Button`; chip/opção escolhida: `selected = true`
  (e `Role.RadioButton` no formato do Fechar viagem); campo: rótulo + `stateDescription` do erro quando há.
- Ações escondidas em gesto têm alternativa: a pressão longa de "Apagar gasto" e do menu das viagens viram
  `customActions` (`CustomAccessibilityAction`), e as barras por dia são botões individuais com `onClickLabel`.
- Mudança de estado importante é **anunciada**: a faixa "N alterações aguardando envio" (`liveRegion = Polite`) e o erro de
  validação dos formulários (`liveRegion = Polite`; o foco vai ao primeiro campo com erro).
- Diálogos: o foco vai para o título ao abrir e volta ao botão que abriu ao fechar (o `AlertDialog` do Material já faz; **não
  trocar por um diálogo próprio**).
- Ordem de leitura = ordem visual (de cima para baixo, esquerda para direita). Nada precisa de dois dedos nem de arrastar.

**Fonte grande** (Configurações → Tamanho da fonte e Tamanho de exibição, até 200% e a mais nova "fonte não linear")
- **Todo texto em `sp`**, nunca em `dp`. Nenhuma altura fixa em linha ou botão: `heightIn(min = ...)`, **nunca `height(...)`**
  (o `PerfilView` provisório da 2c usa `height(50.dp)` nas linhas: corrigir para `heightIn(min = 50.dp)`).
- Alvos de toque ≥ **48 × 48 dp** (o iOS pede 44 pt): o avatar, o "+" de Viagens, "PDF", "Resolver", "Apagar gasto", as barras do dia,
  os chips e as linhas. Onde o desenho é menor, `minimumInteractiveComponentSize()` ou `padding` dentro do `clickable`.
- Tamanhos "escaláveis" do iOS (`@ScaledMetric`) viram `sp`/`dp` multiplicados por `LocalDensity.current.fontScale`: ícone de
  categoria (36), altura das barras do dia (50), valor em destaque (38), miniatura (52). Valores em destaque usam
  `maxLines = 1` + `autoSize` (ou `TextAutoSize` do Compose 1.8) para **encolher até 70% em vez de quebrar** (o
  `minimumScaleFactor` do iOS).
- Com 200%: a passagem, o cartão "Agora" e as linhas **crescem para baixo**, nada é cortado nem sobreposto; o rodapé com dois
  botões (fase 5) passa de `Row` para `Column` quando não cabe; os chips quebram linha (`FlowRow`); a faixa de pendentes cresce.
- Telas rolam sempre (`verticalScroll`/`LazyColumn`); o botão fixo do rodapé não pode cobrir o último campo (`imePadding()` +
  `contentPadding` do tamanho do rodapé).
- Contraste: as cores vêm do `Tema` (mesmos valores do iOS); texto em `textoFraco` sobre `superficie` e `alertaTexto` sobre
  `alertaFundo` já passam de 4,5:1 nos dois modos — **o teste confere** (§9) para não regredir.
- Tema escuro e claro **nunca** só pela cor: o estouro tem o texto "passou", o sem foto tem o texto "falta a foto".

## 9. Casos de teste

Os do iOS citados no §4.1 viram testes Kotlin com o mesmo nome (`diaria450EmSeisDiasDaTotal2700` etc.). Acrescentam-se, por ser
Android e por serem as lacunas do iOS:

**ViewModels** (JUnit + `kotlinx-coroutines-test`, com `FakeRepositorioViagens` em memória e `FakeSyncManager`; sem Robolectric):
1. **Início**: sem viagem → vazio + "Nova viagem"; dentro do período → `durante` com `livreHoje`; antes → `antes`; depois → `encerrada`;
   virar o dia (o `RelogioDoDia` emite) recalcula o estado; gasto lançado entra na lista de hoje; puxar para atualizar chama
   `sync(forcar = true)` e **não** mostra erro sem internet; apagar gasto com falha mostra o erro; **sessão que cai cancela os fluxos**.
2. **Viagens**: separa agora/próximas/anteriores; viagem apagada some; ao chegar ao fim chama `carregarMaisViagens` uma vez só.
3. **Nova viagem**: as travas ("dias ainda estão carregando", encurtar com N gastos; viagem sem `backendId` edita normal); `salvando`
   impede o segundo toque; `ErroSemEspaco` mostra a frase e mantém o formulário; recriar o ViewModel com `SavedStateHandle` restaura
   o que foi digitado.
4. **Fechar viagem**: `fraseFechamento` nos 3 saldos e nos 3 casos de dias; com pendências e sync que resolve exporta **uma vez**;
   sync que não resolve devolve `pendencias(n)` sem exportar; sync travado devolve `pendencias` depois do teto de 20 s (teto
   injetado); "gerar assim mesmo" exporta sem novo sync; sem internet mostra "Sem conexão"; sair da tela cancela a geração e não
   escreve mais no estado. (Mesmos casos de `ExportarComPendenciasTests`, sem o ramo "sem acesso", que é da fase 8.)
5. **Lançar**: `podeSalvar` em cada combinação (descrição vazia, valor 0, valor acima do teto, sem dia); duplo toque cria **um** gasto; a
   faixa "Hoje ainda sobra" e "Passa" (com e sem o desconto do `valorOriginal` na edição); editar trocando de dia; `diasValidos` com
   duplicata antiga; `GastoApagado` ao salvar mostra a frase e não fecha.
6. **Detalhe do gasto**: gasto apagado em outro aparelho durante a tela → "Gasto não encontrado"; apagar com falha → "Não deu certo";
   anexar/remover num gasto apagado mostram a frase do `GastoApagado`.
7. **Todos os gastos**: filtro `sem_comprovante` conta remoção pendente; busca sem acento e sem maiúscula; total do dia é do dia
   inteiro, não só do filtrado; seção sem gasto filtrado some; "Nenhum gasto aqui" × "Nenhum gasto encontrado".
8. **Perfil**: excluir conta sobrevive à destruição do ViewModel (escopo do `AuthService`); "Sair" desligado enquanto `carregando`;
   trocar o tema grava e vale na hora.
9. **Faixa de pendentes**: 0 não mostra; 1 → "1 alteração aguardando envio"; 3 → "3 alterações aguardando envio" (`textoPendentes`).

**Telas Compose** (`createComposeRule` rodando como teste de unidade com Robolectric, como a `CadastroTest` da 2b):
10. Cada tela mostra **os textos do §7** (um teste por tela, afirmando os textos de vazio, de erro e os rótulos principais).
11. **Fonte 200%** (`LocalDensity` com `fontScale = 2f`, e um teste em `@Config(qualifiers = "w320dp")`): nenhuma das 8 telas lança
    exceção, nenhum texto fica com `maxLines` estourado nas linhas, e todos os botões e linhas clicáveis têm `assertHeightIsAtLeast(48.dp)`.
12. **TalkBack/semântica**: os cabeçalhos têm `heading`; a linha de gasto tem **um** nó com a frase completa; os ícones decorativos não
    aparecem na árvore de semântica; o chip escolhido tem `selected`; a faixa de pendentes tem `liveRegion`.
13. **Navegação** (estende `NavegacaoAppTest`): sessão sem login abre "entrar"; com login, `inicio` com a barra de abas; trocar de aba
    preserva a pilha da outra; tocar de novo na aba volta à raiz; "Nova viagem" e "Lançar" escondem a barra; sessão caindo limpa a pilha.
14. **Manifesto**: continua só `INTERNET` e `allowBackup="false"` (o `ManifestTest` da 1; o `FileProvider` não é permissão).
15. **Sem cor solta**: um teste lê os `.kt` de `scenes/` e `componentes/` e falha se achar `Color(0x` fora de `tema/`.

**Gate**: `./gradlew testDebugUnitTest assembleDebug lintDebug` passa em cada PR; o `lintDebug` não pode ter aviso novo de
`HardcodedText`, `SpUsage`, `ContentDescription` ou `TouchTargetSizeCheck`.

## 10. Divisão em tarefas [Devin]

Cada uma é um PR e **depende da anterior na `main`** (nenhuma é paralela: todas mexem em `Navegacao.kt` e no `Tema.kt`). Todas
terminam com `./gradlew testDebugUnitTest assembleDebug lintDebug`. Entram depois da fase 3d na `main`.

1. **4a, base das telas** (complexa: tudo o resto se apoia nela): `ContainerDoApp` e fábrica de ViewModels; `RelogioDoDia`;
   `models/` de domínio (`Viagem`, `Dia`, `Gasto`) e a lógica pura do §4.1 com **todos** os testes do iOS citados; o que faltar
   no `RepositorioViagens` do §3 (`observarViagens`, `observarViagem`, `observarGasto`, `contarAlteracoesDaViagem`,
   `estadoDaLeitura`); `formatarBRLCurto` e companhia; as cores `cat-*`; `DialogoDeErro`; os componentes do §5 sem tela; a barra
   de abas com as 3 pilhas, o menu da conta e a faixa "N alterações aguardando envio" (com telas vazias provisórias nas abas);
   `PreferenciaTema` ligada à raiz. Testes: §4.1 e §9.9, §9.13 (parte da navegação).
2. **4b, Início e Viagens** (simples): `InicioView`, `CartaoPassagem`, `BarrasPorDia`, `LinhaGasto`, `AlertaPendencia`,
   `ViagensView` e os dois ViewModels; puxar para atualizar; apagar gasto da lista. Testes: §9.1, §9.2, §9.10 a §9.12 dessas telas.
3. **4c, Nova viagem e Editar viagem** (complexa: perder gasto ao encurtar): `NewCicloView`, `NovaViagemViewModel`, o seletor de
   datas, o aviso de encurtar e as travas de editar. Testes: §9.3 e os de tela.
4. **4d, Lançar, Detalhe do gasto, Todos os gastos e Detalhe da viagem** (complexa: é onde o gasto nasce e some): `LancarGastoView`,
   `DetalheGastoView`, `TodosGastosView`, `DetalheViagemView` e os quatro ViewModels (sem foto; §1). Testes: §9.5 a §9.7 e os de tela.
5. **4e, Fechar viagem e Perfil de verdade** (complexa: exportar com pendências e arquivo compartilhado): `FecharViagemView`,
   `FecharViagemViewModel`, a rota `GET /ciclos/{id}/export`, o `FileProvider` e a limpeza de `relatorios/`; `PerfilView` de verdade
   com as 3 correções da 2c. Testes: §9.4, §9.8, §9.14, §9.15 e os de tela.

Cada PR diz, na descrição, quais nomes do §3 já existiam na 3d e quais ele criou, e **qualquer divergência com o Swift vira
pergunta** (não decisão).

## 11. Divergências do iOS que são decisão do Android (não repetem o Swift)

| Ponto | iOS | Android | Por quê |
|---|---|---|---|
| Menu da conta | cartão que cobre o Início | `DropdownMenu` ancorado no avatar | padrão do Android; mesmos itens e textos |
| Escolher data | calendário gráfico inline | `DatePicker` do Material 3 em diálogo | padrão do Android; mesma janela e mesmas regras |
| Compartilhar o relatório | `UIActivityViewController` | `ACTION_SEND` por `FileProvider` | padrão do Android; sem permissão nova |
| Gesto de apagar na lista | menu de contexto | pressão longa **e** `customAction` | TalkBack |
| Puxar para atualizar | `refreshable` | `PullToRefreshBox` | padrão do Android |
| Origem "Para {cidade}" | sem origem | igual (sem origem) | o app ainda não guarda origem em nenhum dos dois |
| Textos | "iPhone", "App Store", "Safari" | "celular", "Play Store", "navegador" | regra do app inteiro (2b) |

## 12. Perguntas em aberto (nenhuma bloqueia)

1. **Apagar gasto na lista do Início sem confirmar** (o iOS faz assim): é um toque longo + um item de menu, mas no Android o
   `customAction` do TalkBack apaga com **um** toque. Recomendo manter igual ao iOS agora e, se o usuário quiser, pôr um
   "Desfazer" nos dois apps depois (decisão de produto).
2. Tablet: a barra de abas fica embaixo como no iPad. Se o usuário preferir `NavigationRail` nas telas largas, é uma tarefa
   pequena depois da 4e.
