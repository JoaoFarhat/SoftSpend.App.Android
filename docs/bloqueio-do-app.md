# Bloqueio do app (digital, rosto ou senha do celular)

Decisão do usuário de 08/12: opcional, ligado no Perfil, **só no Android por enquanto**. Molde: o Safeel Android
(`core/security/BiometricGuard.kt`, `features/auth/LockScreenView.kt`, `app/PrivacidadeRecentes.kt`).

## Peças

| Peça | Arquivo | O que faz |
|---|---|---|
| Máquina de estados | `services/EstadoDoBloqueio.kt` | Função pura `transicao(estado, evento, podeTrancar)`: a tabela abaixo, sem Android, relógio nem corrotina. |
| Bloqueio | `services/BloqueioDoApp.kt` | Guarda o estado, traduz `onStart`/`onStop`/pedidos em eventos; relógio (`SystemClock.elapsedRealtime`) e trava do celular injetados. Vive no `SoftSpendApp` (o processo). |
| Preferência | `BloqueioSalvo` (mesmo arquivo) | `bloqueioAtivo` nas SharedPreferences `softspend`, padrão desligado, gravação com `commit`. |
| Pedido ao sistema | `services/Biometria.kt` | `BIOMETRIC_WEAK or DEVICE_CREDENTIAL`, título "SoftSpend", subtítulo "Desbloqueie para ver seus gastos"; só abre com a Activity em `RESUMED`. |
| Cortina | `scenes/BloqueioView.kt` | Na raiz do `setContent`, por cima da navegação, sem tirá-la da composição. |
| Miniatura nos recentes | `app/PrivacidadeRecentes.kt` | Android 13+: `setRecentsScreenshotEnabled(false)`; abaixo: `FLAG_SECURE`. Só com o bloqueio ligado; muda na hora. |
| Linha no Perfil | `PerfilView` / `PerfilViewModel` | "Bloquear o app" com chave e o apoio "Pede a digital, o rosto ou a senha do celular ao abrir o SoftSpend." |

A `MainActivity` virou `FragmentActivity` (o `BiometricPrompt` vive num fragmento) e ganhou o tema `Tema.SoftSpend`
(AppCompat): no Android 8 (API 26 e 27) o pedido de digital é um diálogo do AppCompat, que exige esse tema.
Os `onStart`/`onStop` que alimentam a máquina são os do `ProcessLifecycleOwner`, não os de uma Activity: abrir ou
fechar o formulário do atalho dentro do app não zera nem reinicia a contagem dos 30 s. O pedido automático nasce na
própria cortina (`ConteudoComBloqueio`), então qualquer Activity coberta por ela recebe o mesmo comportamento.

## Regras da máquina de estados

1. Desligado nunca tranca.
2. Partida a frio (primeiro `onStart` do processo) **com sessão** tranca.
3. Volta ao app (`onStart`) **mais de 30 s** depois do `onStop` tranca; 30 s ou menos, não.
4. O `onStop` causado pelo próprio pedido não conta (no Android 8 a 10 a senha do celular abre outra tela):
   durante o pedido ele fica guardado à parte e só some se o pedido **desbloquear**. Se o pedido cancelar (Home
   com o pedido do Perfil aberto, por exemplo), conta como um `onStop` comum e a regra dos 30 s vale.
5. Trancou: a cortina pede sozinha **uma vez**. A entrada que ainda nem está visível (abaixo de `STARTED`) não
   pede nada — o pedido devolve `null` na hora, sem ficar esperando uma tela de fundo; a já visível espera o
   `RESUMED`, porque o prompt do sistema não abre antes. Cancelou: continua trancado e espera o toque em "Desbloquear".
6. Sair da conta e apagar a conta desligam (o `logout` chama `desligar`; o `ApagarDadosLocais` limpa as preferências).
7. O pedido responde "sem bloqueio de tela" (a pessoa tirou o PIN do celular): destranca só desta vez e
   não grava nada — a preferência segue ligada, senão quem pusesse o PIN de volta ficaria sem bloqueio sem
   saber. Enquanto o celular estiver sem trava, `podeTrancar` é falso: nem a partida a frio nem a volta depois
   de 30 s trancam ou pedem. Com o bloqueio de tela de volta, a próxima partida a frio ou volta depois de 30 s
   tranca como antes.
8. Duas entradas trancam juntas (`MainActivity` e `RegistrarGastoActivity` são tarefas separadas) e as duas cortinas
   podem pedir ao mesmo tempo. O pedido de quem não está em primeiro plano não pode travar o botão da outra:
   o toque em "Desbloquear" descarta um pedido de outra entrada que ainda não abriu (a espera do `RESUMED`) e roda
   o seu; o pedido automático nunca passa por cima de outro; prompt já aberto não é descartado (dois prompts não se
   empilham); e a resposta tardia de um pedido descartado é ignorada — não tranca de novo nem limpa o pedido que o
   substituiu. Em todos os fins de um pedido (resposta, cancelamento da corrotina, `null`) o estado `pedindo` limpa.

## Tabela de estados e transições (fonte do iOS)

Esta tabela é a máquina inteira: `transicao` em `services/EstadoDoBloqueio.kt` tem um ramo por linha e
`EstadoDoBloqueioTest` um teste por linha (o nome do teste começa com o código). O iOS repete a mesma tabela,
trocando `onStart`/`onStop` do processo pelas fases da cena (`scenePhase` ativo / em segundo plano).

### Estados

| Estado | Cortina | Quando |
|---|---|---|
| `Livre` | aberta | App na frente, destrancado (ou sem prazo correndo). |
| `Contando(paradoEm)` | aberta | App fora desde `paradoEm`. `Contando(null)` é o estado inicial: o processo nunca esteve na frente (partida a frio = fora desde sempre). |
| `Trancado(pedirSozinho)` | fechada | `pedirSozinho`: o próximo `onResume` pede uma vez, sem toque. |
| `Pedindo(id, origem, paradoDuranteOPedido)` | fechada se `origem = Trancado` | Um pedido ao sistema aberto. `origem` (`Livre` ou `Trancado`) é para onde volta se não desbloquear. `paradoDuranteOPedido` = o `onStop` do meio do pedido: `(desde, voltou)`, onde `voltou` diz se o `onStart` já chegou depois dele. `id` separa o pedido vigente de um descartado. |

`podeTrancar` = "Bloquear o app" ligado, há sessão **e** o celular tem bloqueio de tela; só é consultado quando o prazo já mandaria trancar.
"Passou do prazo" = `paradoEm` nulo (partida a frio) ou `agora − paradoEm > 30 s` (30 s cravados não trancam).

### Eventos

- `Comecou(agora)`: `onStart` do processo.
- `Parou(agora)`: `onStop` do processo.
- `PedidoComecou(id, peloToque, podeDescartarOAtual)`: um pedido quer abrir. `peloToque` = botão "Desbloquear"
  (o automático da cortina e os do Perfil não são); `podeDescartarOAtual` = o pedido aberto é de outra entrada e o
  prompt dele ainda não abriu (espera o `RESUMED`).
- `PedidoTerminou(id, fim, agora)`: `fim` é `Desbloqueou`, `SemTrava` ou um "não desbloqueou" — `Cancelou` (a
  pessoa ou o sistema fechou), `NaoAbriu` (sem tela em `RESUMED` ou descartado), `Falhou` (exceção do
  `BiometricPrompt`; vai ao log, só o tipo) e `Interrompido` (a corrotina de quem pediu morreu).
- `Desligou`: sair da conta, apagar a conta, desligar no Perfil.

### Transições

| Código | Estado | Evento | Condição | Próximo estado |
|---|---|---|---|---|
| C1 | `Contando(null)` | `Comecou` | `podeTrancar` | `Trancado(true)` |
| C2 | `Contando(null)` | `Comecou` | não `podeTrancar` | `Livre` |
| C3 | `Contando(p)` | `Comecou` | passou do prazo e `podeTrancar` | `Trancado(true)` |
| C4 | `Contando(p)` | `Comecou` | até 30 s | `Livre` |
| C5 | `Contando(p)` | `Comecou` | passou do prazo, não `podeTrancar` | `Livre` |
| C6 | `Livre` | `Comecou` | — | `Livre` |
| C7 | `Trancado(x)` | `Comecou` | — | `Trancado(x)` |
| C8 | `Pedindo(…, parada = nada)` | `Comecou` | — | igual |
| C9 | `Pedindo(…, parada = (d, _))` | `Comecou` | — | `Pedindo(…, (d, voltou = sim))` (quem decide é o fim do pedido) |
| P1 | `Livre` | `Parou(t)` | — | `Contando(t)` |
| P2 | `Contando(p)` | `Parou` | — | `Contando(p)` (vale a primeira saída) |
| P3 | `Trancado(x)` | `Parou` | — | `Trancado(x)` |
| P4 | `Pedindo(…, nada)` | `Parou(t)` | — | `Pedindo(…, (t, não))` |
| P5 | `Pedindo(…, (d, não))` | `Parou` | — | igual (vale a primeira saída) |
| P6 | `Pedindo(…, (d, sim))` | `Parou(t)` | — | `Pedindo(…, (t, não))` |
| Q1 | `Livre` | `PedidoComecou(id)` | — | `Pedindo(id, Livre, nada)` |
| Q2 | `Contando(p)` | `PedidoComecou(id)` | — (só em teste: o prompt precisa da tela) | `Pedindo(id, Livre, (p, não))` |
| Q3 | `Trancado(x)` | `PedidoComecou(id)` | — | `Pedindo(id, Trancado, nada)` |
| Q4 | `Pedindo(id0, o, parada)` | `PedidoComecou(id)` | `peloToque` e `podeDescartarOAtual` | `Pedindo(id, o, parada)`; o pedido `id0` é descartado |
| Q5 | `Pedindo(…)` | `PedidoComecou` | qualquer outro caso | igual (o novo pedido devolve "nada" sem abrir) |
| T1 | qualquer um que não seja `Pedindo(id)` | `PedidoTerminou(id)` | — | igual (resposta tardia de pedido descartado é ignorada) |
| T2 | `Pedindo(id, …)` | `PedidoTerminou(id, Desbloqueou)` | — | `Livre` (o `onStop` do meio some: senha do Android 8 a 10) |
| T3 | `Pedindo(id, …)` | `PedidoTerminou(id, SemTrava)` | — | `Livre` (só desta vez; a preferência não muda) |
| T4 | `Pedindo(id, Trancado, _)` | `PedidoTerminou(id, não desbloqueou)` | — | `Trancado(false)` (espera o toque) |
| T5 | `Pedindo(id, Livre, nada)` | `PedidoTerminou(id, não desbloqueou)` | — | `Livre` |
| T6 | `Pedindo(id, Livre, (d, não))` | `PedidoTerminou(id, não desbloqueou)` | — | `Contando(d)` (o `onStart` decide) |
| T7 | `Pedindo(id, Livre, (d, sim))` | `PedidoTerminou(id, não desbloqueou, agora)` | passou do prazo e `podeTrancar` | `Trancado(true)` |
| T8 | `Pedindo(id, Livre, (d, sim))` | `PedidoTerminou(id, não desbloqueou)` | qualquer outro caso | `Livre` |
| D1 | `Trancado(x)` | `Desligou` | — | `Livre` |
| D2 | `Pedindo(id, Trancado, parada)` | `Desligou` | — | `Pedindo(id, Livre, parada)` |
| D3 | `Livre` ou `Contando(p)` | `Desligou` | — | igual (desligado, o próximo `onStart` não tranca) |

Fora da tabela, no `BloqueioDoApp`: "Desbloquear" (toque ou automático) com a cortina aberta não pede nada; os
pedidos do Perfil (ligar e desligar) pedem sempre. Erro do pedido nunca sobe para a tela e não se confunde com o
cancelamento: vira `Falhou` e uma linha no log (`pedido de desbloqueio falhou (<tipo da exceção>)`, sem mensagem).
O cancelamento da corrotina continua subindo, depois de virar `Interrompido`.

## Cortina

- Camada opaca na própria janela (cobre já no primeiro quadro) e um `Dialog` de tela cheia composto por último.
- O conteúdo de baixo fica com `clearAndSetSemantics {}`: o TalkBack não lê gasto nenhum.
- `LocalBloqueado` acompanha esse conteúdo. `AlertDialog`, `DropdownMenu`, `ModalBottomSheet` e `DatePickerDialog`
  só se compõem destrancados (`QuandoDestrancado`): nenhum abre por cima da cortina nem fica numa janela legível
  por baixo dela. O estado continua fora da janela: flags e rascunhos na tela, rolagem das folhas e, nos
  `DatePickerDialog`, um `SaveableStateHolder` guarda o `rememberSaveable` interno (inclusive a digitação manual
  do vencimento). O que estava aberto volta ao destrancar, e um erro que chega trancado espera o desbloqueio.
- Regra para diálogo novo: todo `rememberSaveable` criado **dentro** da janela (campo de texto, aba, rolagem
  interna) precisa ficar sob um `SaveableStateProvider` cujo `rememberSaveableStateHolder` vive fora do
  `QuandoDestrancado`. Cada `Dialog` tem o próprio `LocalSaveableStateRegistry`, então o estado de lá dentro não
  se salva sozinho quando a janela desmonta no trancamento — sem o provider, o próximo diálogo com campo de texto
  repete o defeito que a digitação manual do `DatePicker` tinha. O padrão está em `CampoVencimento`
  (ImportarFaturaView) e `SeletorDeData` (NewCicloView); o teste `textoDigitadoDentroDoDialogoVoltaAoDestrancar`
  cobre o mecanismo.
- Textos (regra 4): título "SoftSpend bloqueado", botão "Desbloquear" e "Sair da conta".
- "Sair da conta" (regra 5) chama o `logout()`, que desliga o bloqueio e leva ao "Entrar": quem perdeu o acesso
  ao desbloqueio não fica preso fora do app.
- "Voltar" manda o app para o fundo (`moveTaskToBack`); não destranca.

## Entradas fora da tela principal

- O formulário rápido do atalho (`RegistrarGastoActivity`) é envolvido pela mesma cortina, sem sair da composição:
  trancado, nem o rascunho nem os valores entram na árvore de acessibilidade; destrancado, volta como estava.
  Ele passa o próprio pedido biométrico na hora (`desbloquear(pedidorNaHora)`), porque não é a `MainActivity` —
  e também vira `FragmentActivity` por causa do `BiometricPrompt`.
- O widget "hoje", com a chave ligada, troca todo o conteúdo da viagem por "Abra o app para ver" — sem
  cidade, dia, valor livre nem gasto do dia. A frase pode ocupar duas linhas na linha grande, para caber no
  tamanho padrão sem reticências. Ele lê a mesma preferência `bloqueioAtivo` a cada composição, e o
  app redesenha os widgets quando a chave muda no Perfil.
- O "Compartilhar" entra pela `ReceberNotaActivity`, que só mostra "Abrindo o comprovante…", guarda a nota na
  memória (`NotaRecebida`) e abre o app pelo ícone. Ela não mostra gasto, então não tem cortina nem pedido próprio.
  Quem mostra a nota é a navegação da `MainActivity`, por baixo do `ConteudoComBloqueio`: a nota só é tomada com o
  app na frente e destrancado. Trancado, ela espera (não é descartada) e o "Confirmar gasto" ou a pergunta de
  descarte só aparecem depois do desbloqueio. Detalhes em `docs/comprovante-android.md`, "Receber pelo Compartilhar".

## Notificações com o bloqueio ligado

A notificação de diária não mostra valor em reais nem cidade; o texto depende do aviso:

- Chegou a 80%: título "Você usou 80% da diária de hoje", corpo "Abra o SoftSpend para ver quanto ainda dá para gastar."
- Passou da diária: título "Você passou da diária de hoje", corpo "Abra o SoftSpend para ver os detalhes."

Na versão pública mostrada com a tela do celular bloqueada, o título continua "Aviso de diária".

## Perfil

- Regra 1: ligar e desligar pedem antes a digital, o rosto ou a senha; cancelou, fica como estava.
  Se o pedido responder "sem bloqueio de tela", nada é gravado; com o celular já sem trava, desligar acontece
  direto, sem pedido.
- Regra 2: celular sem bloqueio de tela (relido ao voltar das configurações). Com a chave desligada, ela fica
  apagada e o apoio vira "Ligue o bloqueio de tela do celular para usar esta opção." Com a chave ligada, ela
  continua ligada e habilitada, o apoio vira "O celular está sem bloqueio de tela: o SoftSpend abre sem pedir
  até você ligar de novo." e desligar não pede nada.

## Keystore

Nenhuma chave muda: `setUserAuthenticationRequired(false)` continua. O bloqueio é só da tela.

## Teste no aparelho (vai no PR)

1. Emulador recente com digital cadastrada: ligar no Perfil (pede a digital), sair do app por mais de 30 s,
   voltar (cortina + pedido); cancelar (fica trancado); "Desbloquear" (abre); 29 s fora não tranca; recentes sem
   miniatura; "voltar" na cortina manda para o fundo; diálogo "Excluir conta" aberto some ao trancar e volta ao
   destrancar; "Sair da conta" na cortina leva ao "Entrar" com a chave desligada; desligar no Perfil pede a digital.
2. Emulador sem bloqueio de tela: desligada, a chave não liga e o apoio explica; ligada, ela continua ligada,
   o app abre sem pedido e desligar não pede nada.
3. Android 8 (API 26 ou 27) com PIN e digital: pedido de digital abre sem travar; "Usar senha" abre a tela do
   sistema e, ao voltar, o app não tranca de novo; recentes em branco (`FLAG_SECURE`).
4. Com a chave ligada: o atalho "Registrar gasto" abre já coberto pela cortina e pelo pedido; depois do desbloqueio
   o formulário volta como estava. O widget mostra só "Abra o app para ver". Desligando a chave no Perfil,
   o formulário volta a abrir direto e o widget volta a mostrar os valores na hora.
5. "Compartilhar" pelo app Arquivos (uma foto e um PDF), com o SoftSpend fechado e aberto: com a chave ligada, a
   cortina e o pedido vêm antes e o "Confirmar gasto" com o comprovante só aparece depois do desbloqueio; cancelar
   deixa trancado e "Desbloquear" ainda entrega a nota. Com a chave desligada, abre direto no "Confirmar gasto".

## Conferido no emulador

Conferência manual em 09/12/2026, nesta branch, sem alterar o código do app. Emuladores com PIN `1234` e uma digital cadastrada: Android 14/API 34 (`emulator-5558`) e Android 8.0/API 26 (`emulator-5556`). Para exercitar a área logada sem bater no servidor, os dois ficaram em modo avião e receberam uma sessão local de teste, uma viagem em andamento e um rascunho não salvo de R$ 12,34 (“Padaria”). Os prints foram capturados do framebuffer do próprio emulador; no API 26 isso foi necessário porque `FLAG_SECURE` zera a captura comum do `adb shell screencap` enquanto o bloqueio está ligado.

Revalidação curta em 12/12/2026, nesta branch, só dos dois pontos do item 7 que haviam falhado no API 34. Mesmo preparo local (Android 14/API 34, agora `emulator-5554`, PIN `1234`, uma digital cadastrada, modo avião e sessão local de teste). O atalho foi aberto pelo menu real do launcher depois de `force-stop`, para ser partida a frio. O print do pedido veio do framebuffer do emulador, porque a janela do `BiometricPrompt` é `SECURE` e não sai na captura comum do `adb shell screencap`; o print do widget é da captura comum. O fluxo do atalho não mudou nesta rodada; o widget passou a permitir que o aviso use duas linhas.

| Item | Android 14 / API 34 | Android 8 / API 26 |
|---|---|---|
| 1. Ligar “Bloquear o app” no Perfil | **Passou** — o pedido abriu antes de ligar e `bloqueioAtivo=true` foi gravado depois da digital. [pedido](evidencias/bloqueio-do-app/api34/01a-pedido-ao-ligar.png), [Perfil ligado](evidencias/bloqueio-do-app/api34/01b-perfil-com-bloqueio.png) | **Passou** — mesmo resultado; no Android 8 o pedido é o diálogo do AppCompat. [pedido](evidencias/bloqueio-do-app/api26/01a-pedido-ao-ligar.png), [Perfil ligado](evidencias/bloqueio-do-app/api26/01b-perfil-com-bloqueio.png) |
| 2. Dez segundos fora com gasto pela metade | **Passou** — voltou sem pedido nem cortina, com R$ 12,34 e “Padaria” ainda no formulário. [print](evidencias/bloqueio-do-app/api34/02-volta-em-10s.png) | **Passou** — mesmo resultado. [print](evidencias/bloqueio-do-app/api26/02-volta-em-10s.png) |
| 3. Quarenta segundos fora e voltar | **Passou** — pediu desbloqueio na volta e o rascunho continuou depois do desbloqueio. [pedido](evidencias/bloqueio-do-app/api34/03a-pedido-apos-40s.png), [rascunho depois](evidencias/bloqueio-do-app/api34/05-apos-desbloquear-por-pin.png) | **Passou** — mesmo resultado. [pedido](evidencias/bloqueio-do-app/api26/03a-pedido-apos-40s.png), [rascunho depois](evidencias/bloqueio-do-app/api26/05-apos-desbloquear-por-pin.png) |
| 4. Cancelar e tocar em “Desbloquear” | **Passou** — cancelar deixou a cortina; “Desbloquear” abriu o pedido de novo. [cortina](evidencias/bloqueio-do-app/api34/04a-cortina-apos-cancelar.png), [novo pedido](evidencias/bloqueio-do-app/api34/04b-pedido-ao-tocar-desbloquear.png) | **Passou** — mesmo resultado. [cortina](evidencias/bloqueio-do-app/api26/04a-cortina-apos-cancelar.png), [novo pedido](evidencias/bloqueio-do-app/api26/04b-pedido-ao-tocar-desbloquear.png) |
| 5. Desbloquear pelo PIN e não retrancar na volta | **Passou** (conferido também aqui) — “Use PIN” aceitou o PIN do emulador, voltou ao rascunho e não trancou de novo. [depois do PIN](evidencias/bloqueio-do-app/api34/05-apos-desbloquear-por-pin.png) | **Passou** — “USE PASSWORD” abriu a credencial do sistema; o PIN `1234` desbloqueou, o rascunho voltou e a volta da tela de credencial não trancou de novo. [depois do PIN](evidencias/bloqueio-do-app/api26/05-apos-desbloquear-por-pin.png) |
| 6. Miniatura na lista de recentes | **Falhou** — a miniatura do SoftSpend mostra o valor R$ 12,34 e a descrição “Padaria”. [print](evidencias/bloqueio-do-app/api34/06-recentes.png) | **Passou** — o cartão do SoftSpend ficou em branco; o gasto não aparece. O outro cartão no print é da tela de configuração do emulador usada no preparo. [print](evidencias/bloqueio-do-app/api26/06-recentes.png) |
| 7a. Atalho “Registrar gasto” em partida a frio | **Passou na revalidação de 12/12** — com o processo parado (`force-stop`), o atalho do launcher abriu a cortina e o pedido de digital sozinho, sem toque em “Desbloquear”; a digital abriu o formulário. [pedido automático](evidencias/bloqueio-do-app/api34/revalidacao-12-12-atalho-pedido.png), [formulário após a digital](evidencias/bloqueio-do-app/api34/revalidacao-12-12-atalho-formulario.png). Na conferência de 09/12 ele havia falhado: [atalho sem pedido](evidencias/bloqueio-do-app/api34/07a-atalho-com-bloqueio.png), [formulário após desbloquear](evidencias/bloqueio-do-app/api34/07b-formulario-do-atalho.png) | **Passou** — abriu já com o pedido antes do formulário. [pedido do atalho](evidencias/bloqueio-do-app/api26/07a-atalho-com-bloqueio.png), [formulário após desbloquear](evidencias/bloqueio-do-app/api26/07b-formulario-do-atalho.png) |
| 7b. Widget com bloqueio ligado no tamanho padrão | **Passou na revalidação de 12/12** — os valores da viagem ficaram fora do widget e a frase completa apareceu no tamanho padrão 2×1, em duas linhas (“Abra o app” / “para ver”), sem reticências. [widget](evidencias/bloqueio-do-app/api34/revalidacao-12-12-widget-sem-corte.png). Na conferência de 09/12 a frase ficou cortada: [widget](evidencias/bloqueio-do-app/api34/07c-widget-com-bloqueio.png) | **Falhou** — os valores da viagem ficaram fora do widget, mas a frase ficou visualmente cortada (“Abra o Sof…”) no tamanho padrão. [widget](evidencias/bloqueio-do-app/api26/07c-widget-com-bloqueio.png) |
| 8. “Sair da conta” na cortina | **Passou** — abriu a tela “Entrar” e a preferência `bloqueioAtivo` ficou desligada. [cortina](evidencias/bloqueio-do-app/api34/08a-cortina-para-sair.png), [Entrar](evidencias/bloqueio-do-app/api34/08b-tela-entrar.png) | **Passou** — mesmo resultado. [cortina](evidencias/bloqueio-do-app/api26/08a-cortina-para-sair.png), [Entrar](evidencias/bloqueio-do-app/api26/08b-tela-entrar.png) |

Observações das evidências:

- Na conferência de 09/12 o item 7 foi repetido no API 34 em duas voltas completas e, nas duas, o atalho abriu somente a cortina, sem o pedido automático. Na revalidação de 12/12 o mesmo fluxo abriu o pedido sozinho.
- As telas iniciais dos emuladores acumularam mais de uma instância do widget durante a preparação; as repetições são artefato da conferência, não do app. Em todas elas os valores da viagem ficaram fora do widget.
- A falha da miniatura dos recentes (item 6) segue só registrada, conforme combinado; a correção desta rodada foi do corte visual do widget.
