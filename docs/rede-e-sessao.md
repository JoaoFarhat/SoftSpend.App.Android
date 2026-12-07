# Rede e sessão (fase 2a)

Espelho de `SoftexVamo/Network/NetworkManager.swift` do repositório SoftSpend. As regras
da renovação são as do iOS (`docs/refresh-token-janela-tolerancia.md` e
`docs/keychain-login.md` §1 e §2 de lá). Aqui só o que muda no Android.

## Arquivos

- `network/NetworkManager.kt`: os dois clientes OkHttp (comum: 8 s; upload: 90 s por leitura
  e 300 s no total), o `executar` (o `execute` do iOS), a renovação e as rotas `/auth`.
- `network/APIError.kt`, `models/APIErrorResponse.kt`, `models/CampoRecusado.kt`,
  `models/UserDTO.kt`: os mesmos tipos do iOS.
- `network/DatasDaAPI.kt`: o `jsonDaAPI` e o `DataDaAPI` (as três datas do decoder do iOS).
- `network/Cofre.kt` e `network/CofreKeystore.kt`: copiados do Safeel Android (AES-256-GCM com
  chave do Android Keystore, um arquivo por segredo em `noBackupFilesDir/cofre/`).
- `network/CofreDeTokens.kt`: os dois tokens no cofre, um arquivo cada.

## Diferenças em relação ao iOS

- Não há `.indisponivel` nem `APIError.chaveIndisponivel`: a chave do Keystore não depende da
  tela destravada. Falha passageira de leitura (`CofreIndisponivel`, chave ocupada) tenta
  ler uma segunda vez antes de virar `Ilegivel` → `APIError.LoginIlegivel`
  ("Não foi possível ler seu login neste celular. Entre de novo.", trocando "iPhone" por
  "celular" como na fase 2b), com logout local uma vez só.
- `CofreKeystore` (diferença do Safeel): arquivo estragado ou chave apagada é apagado e lança
  `CofreIlegivel` (o Safeel devolvia `null`, que aqui viraria "ninguém logado").
- Vários 401 ao mesmo tempo esperam a mesma renovação em voo (um `Deferred` guardado sob um
  `Mutex`), num escopo próprio: cancelar quem começou não cancela a renovação dos outros.
- Os pedidos que o iOS apara no `init` (`LoginRequest`, `RegisterRequest`,
  `EsqueciSenhaRequest`, `RedefinirSenhaRequest`) têm construtor privado e nascem por `de(...)`.
- Tipos com senha ou token não são `data class` e o `toString` não mostra o segredo. O log
  (`registrar`) leva só método, caminho, status, tempo e a classe do erro.
- `RefreshPendenteTests.swift` do iOS testa o sync (edições pendentes durante o refresh dos
  dados); o Android ainda não tem sync, então esses casos ficam para a fase 3.

## Ainda não ligado

Nenhuma tela usa o `NetworkManager` nesta fase. Quem criar o `AuthService` (fase 2b) monta
`NetworkManager(CofreDeTokensNoCofre.doAparelho(contexto), aoDeslogar, aoDeslogarPorLoginIlegivel)`
e, no logout, chama `apagarTokens()` do cofre junto com `descartarParDeTokensPendente()`.
