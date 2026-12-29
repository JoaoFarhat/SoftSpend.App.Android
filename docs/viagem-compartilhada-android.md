# Viagem compartilhada no Android: dados, rede e sync (sem tela)

Referência do servidor: `docs/viagem-compartilhada.md` (regra 8) do `SoftSpend.App.Backend`, depois da troca de
`participantes` para `membros`. As telas (convidar, entrar com código, lista de membros, "quem lançou" na linha do
gasto, os avisos abaixo) ficam para a próxima tarefa.

## 1. O que o servidor manda

- `CicloResponse.papel`: `"dono"` ou `"convidado"`, de quem pediu. Ausente, nulo ou outro texto = `"dono"`
  (`PapelNaViagem.normalizar`).
- `CicloResponse.membros`: `[{id, username, papel, entrou_em}]`, dono primeiro. `null` = o servidor não carregou a
  lista (nunca "sem membros"); o app mantém a que já tinha. O app também lê o nome antigo `participantes`
  (`@JsonNames`), para funcionar com o servidor antes e depois da troca. Item ilegível sai da lista sem derrubar a
  viagem (`MembrosDaAPI`).
- `GastosDiaResponse.lancado_por`: id da conta que lançou; `null` = gasto antigo ou de conta apagada (vale como do dono).
- `GET /usuario/ciclos/resumo` só manda as viagens em que a conta é convidada com `compartilhadas=true`: o app sempre
  manda (`NetworkManager.getCiclosResumo`). O cursor `antes_de` e a limpeza de viagem que sumiu do resumo não mudaram.

## 2. Banco (versão 6)

`MigracaoViagemCompartilhada` (5 → 6; a 4 → 5 é a de quem pagou), só colunas novas:

| Tabela | Coluna | Tipo | Padrão |
|---|---|---|---|
| `ciclo` | `papel` | TEXT NOT NULL | `'dono'` |
| `ciclo` | `membros` | TEXT NOT NULL (JSON) | `'[]'` |
| `gasto` | `lancadoPor` | TEXT | — |

Nada pendente se perde; nada enviado volta a pendente (`MigracaoTest.bancoV5AbreNaV6SemPerderNada`). Os três campos
são só leitura: nunca sobem, e toda leitura do servidor regrava `papel` e `membros` (mesmo com alteração local).

## 3. Rotas novas (`ViagemCompartilhadaAPI`, `ConvitesDaViagem`)

| Chamada | Rota |
|---|---|
| `gerarConvite` | `POST /ciclos/{id}/convites` → `{codigo, expira_em}` |
| `cancelarConvites` | `DELETE /ciclos/{id}/convites` |
| `aceitarConvite` | `POST /convites/aceitar {codigo}` → a viagem com dias e gastos (gravada no aparelho) |
| `getParticipantes` | `GET /ciclos/{id}/participantes` |
| `removerParticipante` | `DELETE /ciclos/{id}/participantes/{user_id}` (só id no formato UUID entra no endereço) |
| `getCiclo` | `GET /ciclos/{id}` (releitura da viagem e conferência do 404) |

O código do convite nunca vai para o log (`toString` mascarado; só vai no corpo).

## 4. O que o convidado não manda

O `SyncEngine` nunca envia `PUT`/`DELETE` da viagem, `POST .../dias/lote` nem `DELETE /dias/{id}` quando
`papel == convidado`. Se uma alteração dessas estiver no banco (a tela não deixa; o `RepositorioViagens.editarViagem`
e o `apagarViagem` recusam com `SemPermissaoNaViagem`), o motor a **desfaz** sem requisição: a viagem volta a
`synced`, o dia novo sai, o dia apagado volta com os gastos que saíram junto (e o valor volta ao total), e no fim do
sync a viagem é relida do servidor. Gastos e notas o convidado manda normalmente.

## 5. 403 e 404

- `ClasseDoErro.SemPermissao` (`PoliticaDeReenvio`): todo 403 que não é `subscription_required`. Numa viagem de
  **convidado**: sem falha e sem backoff; a alteração é desfeita (gasto novo sai, edição e exclusão voltam ao que
  estava) e a viagem é relida; a tela mostra uma vez "Só quem criou a viagem pode fazer isso.". Na viagem do dono, o
  mesmo 403 segue como falha comum (backoff), como antes.
- 404 da API (com `request_id`, a regra do `NaoEncontrado`) num dia, gasto ou viagem de **convidado**: o motor
  confere com `GET /ciclos/{id}`. 404 de novo = a conta não participa mais: a viagem sai do aparelho com dias e
  gastos, e a tela mostra uma vez "Você não participa mais desta viagem." mais a contagem dos gastos que não tinham
  subido ("1 gasto que ainda não tinha sido enviado foi descartado." / "N gastos que ainda não tinham sido enviados
  foram descartados."). 2xx = só o item sumiu (o outro participante o apagou): regra de sempre. Outro erro = o item
  espera (backoff, ou 60 s no 429).
  - **Divergência do enunciado, de propósito:** o enunciado pede tirar a viagem no primeiro 404. Sem a conferência,
    um gasto apagado pelo dono faria a viagem inteira sair do aparelho da convidada, com a frase errada e perdendo
    os gastos dela que ainda não subiram (e a viagem voltaria na próxima leitura).
  - Na leitura (`relerViagem`/`abrirViagem`) o 404 é da própria viagem (`GET /ciclos/{id}` ou `/dias`), então não
    precisa de conferência.
- O mesmo 404 numa viagem do dono não muda nada.

Os avisos ficam em `AvisosDaViagem` (memória, no `ContainerDoApp.avisosDaViagem`): o motor e o repositório
publicam, a tela lê `pendentes` e chama `mostrado` depois de mostrar. Aviso igual não entra duas vezes.

## 6. Releitura da viagem aberta

`Repositorio.relerViagem` = `GET /ciclos/{id}` (título, valores, papel, membros) + `abrirViagem` (dias e gastos).
O Detalhe da viagem relê ao abrir e a cada volta do app ao primeiro plano (`PrimeiroPlano`, ligado no `onStart` do
`ProcessLifecycleOwner`), a mesma regra do iPhone. Sem push nesta versão.

## 7. Testes

- `ViagemCompartilhadaSyncTest`: leitura com `papel`/`membros`/`lancadoPor`; resposta sem `papel` = dono; nada do
  dono sai do convidado; 403 desfaz sem backoff; 404 de convidado tira a viagem com a frase e a contagem; 404 do
  dono não muda; 404 com a conta ainda na viagem segue a regra de sempre.
- `ViagemCompartilhadaDTOTest`, `ViagemCompartilhadaAPITest` (`compartilhadas=true`, rotas, código fora do log),
  `MigracaoTest` (5 → 6 e 4 → 6), `PoliticaDeReenvioTest` (o "403 outro" agora é `SemPermissao`).

## 8. Telas: convidar e entrar com código

- **Convidar** (`scenes/ConvidarView.kt`, `ConvidarViewModel`, rota `convidar/{cicloId}`): botão "Convidar" na
  barra do Detalhe da viagem, só com `papel == dono` e a viagem já no servidor (`backendId`; o convite é gerado pelo
  id de lá). Ao abrir não gera código sozinho: mostra o aviso "Gerar um novo código cancela o anterior." e o
  botão "Gerar código", porque gerar cancela o código anterior ainda não usado. Com o código na tela: grande,
  com "Copiar" (marcado como sensível na área de transferência), "Compartilhar" (`Intent.ACTION_SEND`: "Entre
  na minha viagem no SoftSpend com o código CODIGO. Vale por 7 dias."), "Gerar novo código" (com o mesmo aviso)
  e "Cancelar convite" (apaga os códigos em aberto e volta).
- O código só vive no `StateFlow` do ViewModel: nada no Room, `SharedPreferences`, `SavedStateHandle` ou log
  (`toString` do estado mascarado). Fechou a tela, sumiu; para mostrar de novo, gera outro.
- **Entrar com código** (`scenes/EntrarComCodigoView.kt`, `EntrarComCodigoViewModel`, rota `entrar_com_codigo`):
  "Entrar com código" em Viagens. O campo tira espaços (e o hífen, que o servidor também ignora), passa para
  maiúsculas e para em 8 caracteres; "Entrar" só com 8 letras ou números. Entrou: a viagem é gravada com dias e
  gastos (`ConvitesDaViagem.aceitarConvite`) e abre no lugar da tela. Quem já participa ou é o dono recebe a
  viagem (200) e ela abre sem erro, sem duplicar.
- Frases (`FrasesDoConvite`): 400 `invalid_invite_code` → "Código inválido, vencido ou já usado."; 409 `trip_full`
  → "Esta viagem já tem 5 convidados."; 429 → "Muitas tentativas. Tente de novo em instantes." (a do Redefinir
  senha); sem internet (`IOException`) → "Sem conexão. Tente de novo quando voltar." (sem fila); o resto, o
  `paraErro` de sempre.
- 403 `subscription_required` (gerar ou entrar): vai para o `AcessoAssinatura.tratarErroDeAcesso`, o mesmo ponto
  que a leitura por IA e a fatura usam. Enquanto o app não tem a tela de planos (`AcessoSemPlanos`), a tela mostra
  o aviso provisório "Viagem compartilhada faz parte da assinatura." (`FrasesDoConvite.AVISO_ASSINATURA`, constante
  única). O iPhone não tem frase para esse caso: abre os planos direto. Quando a tela de planos chegar, o aviso sai.
- "Convidar" só aparece depois que a viagem foi enviada (sem fila nem envio automático para isso).

## 9. Telas: participantes, sair e "lançado por"

- **Quem está na viagem** (Detalhe da viagem, antes da busca; `QuemEstaNaViagem` em `ViagensView.kt`): com
  convidado, dono primeiro e depois os convidados pela data de entrada (`membrosEmOrdem`); cada linha mostra o nome
  de usuário e "Dono"/"Convidado". O e-mail nunca chega ao aparelho (`MembroResponse.ler` só lê `id`, `username`,
  `papel`, `entrou_em`). O servidor devolve só o dono inclusive numa viagem nunca compartilhada; por isso a
  explicação "Só você está nesta viagem." aparece só quando a remoção do último convidado aconteceu nesta sessão da
  tela. Nesse caso a lista mantém o dono e mostra a frase, em vez de sumir ou ficar sem explicação.
- **Dono:** "Remover" em cada convidado → "Remover NOME da viagem?" / "Os gastos que a pessoa lançou ficam nela." →
  `DELETE .../participantes/{id}` e releitura da viagem (`ConvitesDaViagem.removerParticipante`). Nunca vê "Sair".
- **Convidado:** o menu perde "Editar viagem" e "Excluir viagem" (e, com eles, criar e apagar dias); o Início perde
  o "Editar viagem" de antes da ida. Ganha "Sair da viagem" (na lista e no menu) → "Sair da viagem?" / "Você deixa
  de ver esta viagem. Os gastos que você lançou ficam nela." → `DELETE .../participantes/{meu id}` e a viagem sai do
  aparelho (`RepositorioViagens.tirarViagemDoAparelho`), sem o aviso "Você não participa mais desta viagem.". Lista,
  Início e widget leem o mesmo banco: somem juntos. 404 no `DELETE` = já tinha saído, conta como saída.
  - Com alteração da viagem ainda não enviada, "Sair" não sai (sair agora perderia esses gastos: o servidor não
    aceita mais nada de quem saiu, e a frase promete que os gastos ficam). O diálogo "Ainda não dá para sair":
    - só aguardando envio: "Alguns gastos desta viagem ainda não foram enviados. Saia quando o envio terminar." e "OK";
    - com gasto cujo envio não anda sozinho (falhou, sem assinatura, apagado em outro aparelho): "Um gasto desta
      viagem não conseguiu ser enviado. Abra o gasto para corrigir ou apagar e saia depois." com "Abrir gasto"
      (vai ao detalhe dele) e "Agora não". Assim o convidado nunca fica preso na viagem.
    - O `FAILED` continua contando como pendente: o app não separa falha definitiva de falha passageira (os dois
      ficam em `FAILED` com nova tentativa), e não contar faria uma falha de rede perder o gasto ao sair.
- **Sem internet** (`MonitorDeRede.conectado`, passado pelo `ContainerDoApp.redeConectada`): "Remover" e "Sair"
  aparecem desligados, com "Precisa de conexão." embaixo; ligam sozinhos quando a rede volta.
- **Detalhe do gasto** (`textoLancadoPor`): "Lançado por ana" (nome de usuário de `membros`), "Lançado por você"
  (`lancadoPor` igual ao id da conta logada, ou gasto ainda não enviado, que só pode ter sido lançado neste
  aparelho) ou nada (gasto antigo sem `lancado_por`, conta que já saiu da lista, viagem só do dono).
- **Cartão da lista de viagens** (`rotuloCompartilhada`): "Compartilhada · N pessoas" (N = membros), também no
  TalkBack. Quando só o dono resta, o cartão volta a não mostrar "Compartilhada".
- `a_reembolsar` e "quem pagou" seguiam a tarefa de 22/12 quando esta tarefa entrou. Desde 29/12, o "A reembolsar"
  da tela soma só os gastos lançados pela conta logada (`ReembolsoDaViagem.ehMeu`); o resto do "quem pagou" não mudou.
- Testes: `ParticipantesDaViagemViewModelTest` (ordem, dono, convidado, offline, viagem só do dono),
  `DetalheViagemCompartilhadaViewTest` (a tela em Compose), `ViagemCompartilhadaTelasTest` (ordem, e-mail,
  rótulo do cartão, "Lançado por" nos três casos), `SairDaViagemTest` (banco de verdade: some sem aviso; 404 conta
  como saída) e os casos novos de `DetalheGastoViewModelTest`.
- Testes: `ConviteViewModelTest` (rotas do convite falsas, banco em memória de verdade).
