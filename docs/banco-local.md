# Fase 3a: banco no aparelho (Room)

Implementa o §2 de `docs/sync-android.md`. Referência: `Models/SoftSpendSchema.swift` e `Models/BancoLocal.swift` do iOS.

## Antes do PR

- Em 07/12 a `main` ainda só tinha o commit inicial: nem a 2c nem o PR #2 tinham entrado. Por isso esta branch carrega
  a fase 1 até a 2c e o `docs/sync-android.md` do PR #2 (mesmo conteúdo, sem conflito). Refazer em cima da `main`
  depois desses merges, para o PR mostrar só a 3a; sem isso, não abrir o PR.
- O Gradle não pôde rodar no ambiente das duas tentativas (o comando pedia aprovação manual). Falta rodar
  `./gradlew testDebugUnitTest assembleDebug lintDebug` e commitar o `1.json` que o build gera. Se a KSP
  `2.1.20-2.0.1` não resolver, usar `2.1.20-1.0.32`.
- O `1.json` não foi escrito à mão de propósito: o `identityHash` dele é calculado pelo Room, e um hash errado
  faria o banco dos aparelhos cair na quarentena.

## Onde está

- `models/SoftSpendSchema.kt`: `SoftSpendDatabase` (versão 6 desde 22/12, `exportSchema = true`), `Conversores` e `MIGRACOES` (1 → 2 e 2 → 3, ver `docs/fuso-horario.md` §5; 3 → 4 cria o índice de `gasto.criadoEm`; 4 → 5, quem pagou: `gasto.pagoPor` TEXT anulável e `gasto.pagoPorMexido` INTEGER padrão 0, só `ALTER TABLE ... ADD COLUMN`; 5 → 6, viagem compartilhada, ver `docs/viagem-compartilhada-android.md` §2, também só colunas novas). A mesma ordem do iOS (V5 = quem pagou, V6 = viagem compartilhada).
- Quem pagou (só Android, contrato em `docs/quem-pagou.md` do servidor): `models/QuemPagou.kt` (enum com o texto cru e os
  rótulos do relatório, e a `MarcaQuemPagou` da criação/edição), `services/ReembolsoDaViagem.kt` (soma local do
  "a reembolsar"; o `a_reembolsar` do servidor não é guardado). O `PUT` só leva a chave `pago_por` com `pagoPorMexido`
  (sem a chave o servidor mantém a marca, inclusive a de outro aparelho); o envio bem-sucedido sem mudança no meio
  desliga o `pagoPorMexido`. Marca desconhecida do servidor fica crua na coluna, é lida como "não informado" e nunca é reenviada.
- `models/CicloSoftexModel.kt`, `DiaSoftexModel.kt`, `GastosDiaModel.kt`: tabelas `ciclo`, `dia` e `gasto`.
- `models/CategoriaEnum.kt`, `SyncStatusEnum.kt`, `OpenFinanceModels.kt`: os enums com o `rawValue` do iOS.
- `models/SoftSpendDaos.kt`: `CicloDao`, `DiaDao`, `GastoDao` (tudo `suspend` e filtrado por `userId`).
- `models/BancoLocal.kt`: abertura única, falta de espaço (em memória) e quarentena com poda.
- `services/ApagarDadosLocais.kt`: agora também apaga as viagens do `userId` (a cascata leva dias e gastos).
- Schema exportado: `app/schemas/br.com.softspend.app.models.SoftSpendDatabase/1.json`. O §2 exige só a pasta
  `app/schemas/` no Git; a subpasta com o nome da classe é onde o Room sempre grava (e onde o `MigracaoTest` lê).
  O arquivo é gerado pelo build (`compileDebugKotlin`) e precisa ser commitado depois do primeiro build.

## Escolhas de implementação

- Enums: as colunas guardam o texto cru (`syncStatusRaw`, `categoria`, `openFinanceStatusRaw`) e a entidade lê sem quebrar
  (desconhecido vira `pending`, `OUTROS` e `PENDENTE`). Regravar a linha não perde o texto desconhecido.
- Comprovante: o BLOB é um `ComprovanteCifrado` com `equals` pelo conteúdo; o `data class` do gasto compara certo e o
  `toString` não despeja os bytes.
- Datas padrão das entidades em milissegundos (`agoraNoBanco()`): o que volta do banco é igual ao que foi gravado.
- `ciclo` tem o índice `(userId, syncStatusRaw)`; ele já cobre o filtro só por `userId`, por isso não há um índice separado.
- Escrita dos DAOs confere o dono dentro da transação e devolve `false` sem gravar se a linha ou o pai é de outra conta.
- `BancoLocal` usa uma fábrica do SQLite que **não apaga** o arquivo corrompido (o padrão do Android apaga e cria um vazio);
  o arquivo vai inteiro para a quarentena. Junto com `-wal` e `-shm`, um `-journal` que sobrar também vai.
- A recusa de escrita com o banco só em memória fica nas portas de gravação: o `ErroSemEspaco` do
  `RepositorioViagens` e o `ErroCompraSemViagem.SemEspaco` do `ViagemDoDia`.

## Teste de migração (§9.3)

**Ainda não verificado:** o `MigracaoTest` foi escrito para rodar com **Robolectric** no `testDebugUnitTest`, mas
nenhum teste rodou até agora (o Gradle não pôde ser executado no ambiente desta tarefa). Só afirmar no PR depois de rodar.

Como funciona: monta o banco só com o SQL do JSON exportado em `app/schemas/` e abre com o `BancoLocal`. O Room confere
o `identityHash` e, depois de uma migração, valida as tabelas. Não usa o `MigrationTestHelper` (que lê o schema dos
assets, caminho incerto no Robolectric). Se não rodar no Robolectric, a alternativa é movê-lo para `androidTest`.

## Conferência do §2 (feita lendo o código, sem build)

- `ciclo`, `dia` e `gasto`: todas as colunas, tipos, padrões e nulos das tabelas do §2.2 a §2.4 estão nas entidades.
- Chaves estrangeiras `dia.cicloId → ciclo.id` e `gasto.diaId → dia.id`, as duas com `ON DELETE CASCADE`.
- Índices do §2.6: `ciclo(userId, syncStatusRaw)`, `ciclo(clientId)`, `dia(cicloId)`, `dia(clientId)`, `gasto(diaId)`,
  `gasto(clientId)`, `gasto(criadoEm)` e `backendId` nas três; nenhum único.
- Falta conferir contra o `1.json` gerado (o `SoftSpendSchemaTest` checa tipos, chaves e índices no banco aberto).

## Divergências entre o Swift e o documento (perguntas para o Claude)

1. **Poda das pastas de backup:** o `BancoLocal.swift` não poda nada; a poda nas 5 mais novas existe no iOS só para os
   `.corrompido-*` das listas JSON (`QuarentenaArquivo.swift`). O Android segue o documento e a tarefa (poda nas 5).
2. **Fuso do carimbo:** o `BancoLocal.swift` usa um `DateFormatter` sem fuso (o do aparelho); o documento pede UTC (como o
   `QuarentenaArquivo.swift`). O Android usa UTC, senão a poda pela ordem do nome apagaria a pasta errada.
3. **Categoria desconhecida:** no iOS a coluna é o enum `Categoria` e um valor novo não lê; o Android lê como `OUTROS`
   e guarda o texto original.
4. **`-journal` na quarentena:** o iOS e o documento movem só `.db`, `-wal` e `-shm`. O Android move também um
   `-journal` que sobrar (modo sem WAL): deixado para trás, ele seria aplicado ao banco novo.

## Limites conhecidos (iguais ao iOS)

- Sem espaço no celular o banco abre só em memória; um `apagarDadosLocais` nessa hora apaga só a cópia em memória e
  o arquivo de verdade continua com os dados daquela conta. O iOS tem o mesmo comportamento.
