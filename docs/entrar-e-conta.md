# Entrar, criar conta e redefinir senha (fase 2b)

Espelho de `SoftexVamo/Services/AuthService.swift` e das `Scenes/LoginView.swift`,
`RegisterView.swift` e `RedefinirSenhaView.swift` do repositório SoftSpend. As regras
de entrada e de cofre são as do iOS (`docs/keychain-login.md` de lá). Aqui só o que
muda no Android.

## Arquivos

- `services/AuthService.kt`: a sessão num `StateFlow` (`EstadoAutenticacao`: usuário
  atual, autenticado, carregando, mensagem de erro e a marca "e-mail já cadastrado").
  As costuras de teste do iOS (as `var` de teste) viraram parâmetros do construtor;
  `doAparelho(contexto)` monta `NetworkManager` + `CofreDeTokensNoCofre` +
  `UsuarioSalvo` (SharedPreferences `usuario`, chave `user_data` — id, nome,
  username e e-mail, **sem tokens**).
- `services/RegraSenha.kt`: 8 a 128 caracteres, maiúscula, minúscula, número e
  especial (`ESPECIAIS` idênticos ao servidor). `componentes/RequisitosSenha.kt`
  marca cada requisito no cadastro e na senha nova.
- `services/UsuarioSalvo.kt`: a persistência do `user_data` (SharedPreferences no
  lugar do `UserDefaults`). `GuardaUsuarioSalvo` é injetada nos testes.
- `network/RedefinicaoSenhaAPI.kt`: as duas rotas `POST /auth/senha/esqueci` e
  `POST /auth/senha/redefinir`; o `NetworkManager` implementa.
- `viewmodels/RedefinirSenhaViewModel.kt`: e-mail → código + senha nova, com a
  contagem de recusas por e-mail (5 → bloqueio de 24 h, como o servidor).
- `scenes/LoginView.kt`, `RegisterView.kt`, `RedefinirSenhaView.kt`: mesmos textos,
  campos e ordem do iOS, em Compose.
- `app/Navegacao.kt`: rotas `entrar`, `cadastro`, `redefinir` e `inicio`. O
  `startDestination` já nasce certo (sessão salva → `inicio`) e o
  `LaunchedEffect(autenticado)` leva para `inicio`/`entrar` quando a sessão muda —
  inclusive quando a rede derruba a sessão (refresh recusado → `logout` local), que
  volta para "entrar" com a mensagem que o `AuthService` deixou.
- `app/SoftSpendApp.kt`: o grafo de serviços (o `SoftexVamoApp` do iOS): `authService`
  preguiçoso. `MainActivity` chama `NavegacaoApp(authService)`.

## Regras (as mesmas do iOS)

- **Abertura direta**: com access token no cofre **e** `user_data` salvo, entra
  direto (só lê, nunca apaga).
- **Fail-closed na entrada** (§1.2): login e cadastro gravam o par de tokens
  (refresh antes do access) **antes** de marcar como logado. O cofre recusou: não
  entra, apaga o que gravou, revoga a sessão nova no servidor em segundo plano e
  mostra a frase do iOS com "celular" no lugar de "iPhone".
- **Erros de entrada** (`mensagemDeErroDeEntrada`): `APIError` devolve a frase do
  servidor; `UnknownHostException`/`SocketException`/`SocketTimeoutException` viram
  "Sem conexão com o servidor. Confira a internet e tente de novo."; o resto cai na
  frase genérica.
- **E-mail já cadastrado** (`409 email_in_use` → `APIError.emailJaCadastrado`):
  "Já existe uma conta com este e-mail." + os botões "Entrar com este e-mail"
  (volta ao login com o e-mail preenchido e a senha limpa, via `savedStateHandle`)
  e "Esqueci minha senha".
- **`username` do cadastro**: sai do e-mail (`usernameDoEmail`): parte antes do "@"
  sem acento, em minúsculas, só `[a-z0-9._]` (ou "usuario" se vazia, cortada em 43)
  + "_" + 6 hex do SHA-256 do e-mail — sempre entre 3 e 50 e único, como o servidor exige.

## Diferenças do iOS

- O estado é um `StateFlow` único (em vez de `@Published` soltos); as telas coletam
  com `collectAsState()`. `limparErro()` continua desligando a marca de e-mail já
  cadastrado (o `didSet` de lá).
- A navegação usa `NavHost` de rotas em vez de `fullScreenCover`/sheet; "voltar" do
  aparelho funciona de graça.
- Os campos levam `contentDescription` com o rótulo (TalkBack) e `KeyboardType`
  de e-mail/senha/número.

## Testes

- `services/AuthServiceTest.kt`: login entra (refresh antes do access), cofre
  recusado no login e no cadastro (não entra, apaga, revoga, frase própria), sem
  rede, e-mail já cadastrado liga/desliga a marca, abertura direta, logout
  (descarta, apaga, revoga) e `mensagemDeErroDeEntrada` — os casos de
  `FalhaDoKeychainLoginTests.swift` §4.7 e `MensagemErroEntradaTests.swift`.
- `services/RegraSenhaTest.kt`: os casos do `regraSenhaIgualAoServidor` do iOS.
- `viewmodels/RedefinirSenhaViewModelTest.kt`: porte de `RedefinirSenhaTests.swift`
  com `network/FakeRedefinicaoSenhaAPI.kt` (a `FakeRedefinicaoSenhaAPI` de lá).
- `scenes/CadastroTest.kt`: porte de `CadastroTests.swift` (`usernameDoEmail`).
- `app/NavegacaoAppTest.kt`: teste de UI (Robolectric + Compose test): sem sessão
  abre em "entrar"; preencher e-mail e senha chega à tela inicial com o servidor
  falso; com sessão salva abre direto em "inicio".
