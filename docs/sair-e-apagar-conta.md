# Sair e apagar conta (fase 2c)

Espelho da parte de conta de `SoftexVamo/Scenes/PerfilView.swift` e do
`deleteAccount`/`logout` de `SoftexVamo/Services/AuthService.swift` (mais o
`Services/ApagarDadosLocais.swift`) do repositório SoftSpend. Motivo: a Play
Store exige apagar a conta pelo app, e sair não pode depender de internet.

## Arquivos

- `scenes/PerfilView.kt`: perfil **provisório** (a de verdade, com assinatura
  e preferências, vem na fase 4) — cabeçalho com iniciais, seção "Conta"
  (nome, e-mail, senha oculta), "Sair da conta" e "Excluir conta", com os
  mesmos textos e a mesma confirmação do iOS. Aberta pela engrenagem da
  `InicioView` (rota `perfil` em `app/Navegacao.kt`).
- `services/ApagarDadosLocais.kt`: o ponto único de limpeza local da conta
  (a `ApagarDadosLocais.swift` de lá). Hoje apaga as SharedPreferences do
  app e todos os segredos do `Cofre`; a fase 3 acrescenta o banco local —
  quem chama não muda. Exceção: com o banco aberto só em memória por falta de
  espaço (`Abertura.semEspacoNoDisco`), apaga os arquivos `softspend.db`,
  `-wal` e `-shm`, senão os dados da conta excluída ficariam no disco.
- `services/AuthService.kt`: `deleteAccount` e as costuras
  `deletarContaNoServidor`/`apagarDadosLocais` (as `var` de teste do iOS).
  `NetworkManager.deleteAccount` (`DELETE /auth/conta` pelo `clienteUpload`)
  já existia da fase 2a.

## Regras (as mesmas do iOS)

- **Sair** (`logout()`): lê o refresh token (par pendente antes do cofre),
  limpa a sessão local na hora — par em memória, cofre e `user_data` — e só
  depois revoga o refresh no servidor em segundo plano, sem esperar. Sem
  refresh legível o servidor nem é chamado. Funciona sem rede.
- **Apagar conta** (`deleteAccount()`): `DELETE /auth/conta` pelo cliente de
  upload (a cascata do servidor demora, os 8 s comuns estourariam). Deu
  certo: `apagarDadosLocais(userId)` (`usuarioAtual?.id`, com o `user_data`
  de fallback) e sai com `logout(revogandoNoServidor = false)` — a conta e
  os refresh tokens já saíram do backend em cascata. Falha na limpeza só sai
  no log. Falhou no servidor: `mensagemDeErro` recebe a frase da API (ou a
  genérica "Não foi possível excluir a conta. Tente novamente."), a tela
  mostra o alerta "Erro ao excluir conta" (o `errorManager` do iOS) e a
  sessão continua.

## Diferenças do iOS

- "App Store" vira "Play Store" na mensagem da confirmação (mesma regra do
  "iPhone"→"celular"); "Gerenciar assinatura" fica de fora — a assinatura é
  da fase 4.
- O alerta de erro é um `AlertDialog` alimentado pelo `mensagemDeErro` (não
  há `ErrorManager`); a confirmação é `AlertDialog` no lugar do
  `confirmationDialog`.
- O iOS apaga por `userId` porque o banco dele guarda várias contas; o
  Android ainda não tem banco e as SharedPreferences/cofre só guardam a
  conta logada, então a limpeza é por arquivo, não por filtro.

## Testes

- `services/AuthServiceTest.kt`: sair limpa cofre e usuário antes da chamada
  ao servidor (e sem refresh legível não chama nada); apagar conta com 500
  não apaga nada local e mostra a mensagem; com 204 apaga tudo e sai sem
  `/auth/logout`; limpeza falhando sai do mesmo jeito; `userId` cai no
  `user_data` sem `usuarioAtual`.
- `services/ApagarDadosLocaisTest.kt` (Robolectric): preferências e cofre
  zerados.
- `scenes/PerfilViewTest.kt` (Robolectric + Compose): nome/e-mail/senha
  oculta, sair desloga na hora, confirmação, exclusão certa e o alerta do 500.
- `scenes/InicioViewTest.kt` e `app/NavegacaoAppTest.kt`: a engrenagem abre
  o perfil.
