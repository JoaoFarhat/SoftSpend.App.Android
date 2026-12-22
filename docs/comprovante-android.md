# Fase 5: comprovante (câmera, nota cifrada, leitura no aparelho), Importar fatura e Compras sem viagem

Especificação escrita em 07/12/2026, lendo o app iOS na `main` do SoftSpend
(`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`). A referência de comportamento e de texto é o iOS: onde este
documento e o Swift divergirem, vale o Swift, e a divergência vira pergunta ao Claude no PR, não decisão do Devin
(exceto as decisões marcadas **"decidido aqui"** na §2, que existem justamente porque o Android não é o iPhone).

Fontes: `Services/ComprovanteCrypto.swift`, `Services/ComprovanteOCRLocal.swift`, `Services/InterpretadorComprovante.swift`,
`Services/LancamentoGasto.swift` (`Consentimento`, `NotaFiscal`, `LeituraComprovante`, `RascunhoGasto`),
`Scenes/CameraComprovanteView.swift`, `SubViews/CameraPicker.swift` (câmera ao vivo e "Adicionar comprovante"),
`Scenes/ConfirmarGastoView.swift`, `Scenes/DetalheGastoView.swift`, `Scenes/ConsentimentoLeituraView.swift`,
`Scenes/ImportarFaturaView.swift`, `ViewModels/ImportarFaturaViewModel.swift`, `Network/FaturaAPI.swift`,
`Models/DTOs/FaturaDTO.swift`, `Scenes/ComprasSemViagemView.swift`, `Services/ComprasAguardandoViagem.swift`,
`Services/RegistroApplePay.swift` (só `lancar`, `viagemEDia`, `tituloDoGasto`), `Services/SyncManager.swift`
(`syncComprovantes` e `sincronizarComprovante`), `docs/cartao-sem-open-finance.md` §1.5 e §2, e o §4.8 de
`docs/sync-android.md` deste repositório. Os testes do iOS citados estão em `SoftexVamo/SoftSpendTests/`.

Depende de `docs/sync-android.md` (fase 3: `EnvioDeComprovante`, `SyncEngine`, `GastosDia`) e de `docs/telas-android.md`
(fase 4: Início, Lançar, Detalhe do gasto, Detalhe da viagem, Perfil), e das correções pendentes dessas fases na `main`.

**A regra de ouro:** o comprovante é dado financeiro. Nunca sai do aparelho sem cifra (a não ser pelo envio ao servidor
dele, pela conta dele), nunca vai para log, backup ou estado salvo, e um gasto nunca perde ou troca a nota por causa de
um erro passageiro. A leitura por IA e a fatura só andam com o "sim" do consentimento.

## 1. Escopo da fase 5

Entra:
- **Nota cifrada** no aparelho (`ComprovanteCrypto`, mesma cifra do iOS, chave no Keystore) e o envio dela ao servidor
  (`EnvioDeComprovante` de verdade: `POST` e `DELETE /gastos/{id}/comprovante`);
- **câmera** própria (CameraX), "Galeria" (fotos e arquivos), "Sem foto" e o consentimento da leitura automática;
- **leitura no aparelho** (ML Kit) e depois no servidor (`POST /gastos/extrair`), preenchendo o Lançar sem pisar no que a
  pessoa digitou;
- **volta tudo o que a fase 4 escondeu**: o botão "Fotografar comprovante" do Início, a foto no Detalhe do gasto,
  "Adicionar comprovante", "Descartar nota", a linha "Leitura automática" do Perfil e "Importar fatura do cartão";
- **Importar fatura** (PDF, OFX e CSV; conferência em três grupos; "Importar");
- **Compras sem viagem**: a fila local, o aviso no Início e a folha "Lançar em … / Descartar".

Não entra:
- **quem coloca compras na fila "sem viagem"** é a fase 6 (atalho e bloco "Registrar gasto"). Na fase 5 a fila e a folha
  existem e são testadas, mas nenhum código de produção chama `adicionar`: o aviso só aparece quando a fase 6 chegar;
- tela de planos e Play Billing (fase 8): a fase 5 só mostra o aviso de assinatura (§7.3);
- Open Finance, cartões e faturas do Pluggy (fase 6): a fase 5 só toca nos dois campos de vínculo que o gasto já tem;
- comprovante em outra moeda e qualquer coisa de "dividir com amigos" (fase 9).

## 2. Decisões de arquitetura

| # | Decisão (decidido aqui) | Por quê |
|---|---|---|
| D1 | **A nota cifrada vai para um arquivo**, não para o BLOB: `noBackupFilesDir/comprovantes/<userId>/<ponteiro>.enc`. A coluna `comprovanteDataCriptografado` do Room guarda só o **ponteiro** (os 16 bytes de um UUID novo por anexo). Sem migração: o tipo da coluna continua BLOB. | O Android lê cada linha do Room numa janela de 2 MB (`CursorWindow`); uma linha de gasto com uma foto de 3 a 9 MB faz `SQLiteBlobTooBigException` em qualquer `SELECT *` (sync, listas, detalhe). O iOS não tem esse limite. O ponteiro novo a cada anexo mantém a "foto" do sync (§4.2 do `sync-android.md`) funcionando: anexo novo durante o upload = ponteiro diferente. |
| D2 | **Chave própria no Keystore**, alias `softspend.comprovante` (a do cofre de tokens é outra). AES-256-GCM, `setRandomizedEncryptionRequired(true)`, sem exigir autenticação do usuário. | Trocar a chave do cofre não pode deixar as notas ilegíveis, e o contrário. |
| D3 | **ML Kit de texto, modelo embutido** (`com.google.mlkit:text-recognition`, alfabeto latino), e não o `play-services-mlkit-text-recognition`. | Funciona sem internet e sem Google Play Services baixar o modelo (o Vision do iOS também é local). Custo: alguns MB a mais no APK. |
| D4 | **A foto da câmera nunca vira arquivo em texto puro**: `ImageCapture.takePicture(executor, OnImageCapturedCallback)` entrega os bytes em memória. | "Comprovante sem cifra fora do Keystore" é uma das coisas que não podem acontecer (plano da fase). |
| D5 | **Sem permissão de armazenamento**: "Fotos" pelo Photo Picker (`PickVisualMedia`) e "Arquivos" pelo seletor do sistema (`OpenDocument`). Só a permissão `CAMERA` é nova, e a câmera é opcional (`uses-feature required="false"`). | A Play restringe `READ_MEDIA_*`; o seletor do sistema entrega só o que a pessoa escolheu. |
| D6 | **A fila "sem viagem" é um arquivo JSON**, como no iOS, em `noBackupFilesDir/compras-aguardando-viagem.json`, e não uma tabela do Room. | Mesma razão do iOS (lista pequena e passageira; evita migração do banco) e a fase 6 escreve nela de fora da tela. |
| D7 | **A importação da fatura não é cancelada ao sair da tela** (roda num escopo do app, não no do ViewModel); a leitura sim. | Como no iOS: o "Importar" já está gravando de verdade e termina sozinho. |
| D8 | **Textos**: os do iOS, trocando "iPhone" por "celular", "Ajustes" por "Configurações" e tirando "Apple Pay" (a fila vira "Compras sem viagem", §9.5). | O Android não tem Apple Pay nem Ajustes. |
| D9 | **Assinatura**: sem o app de planos (fase 8), `exigirAcesso()` devolve sempre `true` e o `403 subscription_required` vira só o aviso. A costura `AcessoAssinatura` fica pronta para a fase 8 ligar a tela de planos. | O iOS abre a tela de planos por cima; aqui ela ainda não existe. |

A D1 muda uma frase do `docs/sync-android.md` §2.4 ("o BLOB só é gravado cifrado"): a tarefa 5a corrige essa frase no
documento para "a coluna guarda o ponteiro do arquivo cifrado (comprovante-android.md D1)".

## 3. A cifra (`ComprovanteCrypto`)

Pacote `br.com.softspend.app.services` (arquivos `ComprovanteCrypto.kt`, `ArmazemDeChave.kt`).

**Formato (igual ao `combined` do CryptoKit):** `nonce (12 bytes) ‖ texto cifrado ‖ tag (16 bytes)`, AES-256-GCM, sem
dados adicionais (AAD). Mesmo formato do iOS: um teste confere ida e volta contra um vetor gerado com `javax.crypto` puro.
Sem AAD porque a deduplicação (§5.5) copia a nota de um gasto para outro.

```kotlin
class ComprovanteCrypto(private val armazem: ArmazemDeChave) {
    fun criptografar(dados: ByteArray): ByteArray            // lança ErroDeComprovante
    fun descriptografar(cifrado: ByteArray): ResultadoLeitura // nunca lança por "não abre"
}
sealed interface ResultadoLeitura {
    data class Aberta(val bytes: ByteArray) : ResultadoLeitura
    data object NaoAbre : ResultadoLeitura          // tag inválida, arquivo curto, chave sumiu
    data class Indisponivel(val causa: Throwable) : ResultadoLeitura  // Keystore ocupado agora
}
sealed class ErroDeComprovante : Exception()        // FalhaAoProteger (não gravou) e ChaveInutilizavel
```

**A chave** (`ArmazemDeChave`, interface, para o teste usar uma chave de software):
- `buscar(): ResultadoBuscaChave` com `Achou(SecretKey)`, `NaoExiste` e `Indisponivel(causa)`. **Só `NaoExiste` autoriza criar
  uma chave nova** (`containsAlias == false`). Qualquer outra falha de leitura (`KeyStoreException`, `ProviderException`,
  `IOException` ao abrir o Keystore) é `Indisponivel`: criar outra chave deixaria todas as notas já guardadas ilegíveis
  para sempre. Não existe `deleteEntry`, como o iOS não tem `SecItemDelete`.
- `UnrecoverableKeyException` / `KeyPermanentlyInvalidatedException` (chave que existe e não volta) = `ChaveInutilizavel`:
  as notas antigas já se perderam; `criptografar` falha com `FalhaAoProteger` e o app diz que não deu para proteger a
  nota (a pessoa ainda lança o gasto sem foto). Limite conhecido, raro, sem recuperação automática; se aparecer em teste
  real vira tarefa nova.
- `adicionar`/criar é à prova de corrida: duas chamadas juntas (a câmera e o sync) acabam com **uma** chave (`synchronized`
  no armazém, e, se o Keystore já tem o alias, vale o que está lá), como o `errSecDuplicateItem` do iOS.
- Leitura passageira (`Indisponivel`): repete **uma vez** antes de desistir (a mesma regra da correção do `CofreDeTokens`).

**Os três jeitos de a nota não abrir** (o iOS tem dois, mais o `keyNotAvailable`, que aqui não existe):
- `NaoAbre`: arquivo cortado, tag errada, chave sumiu, ou ponteiro sem arquivo. Segue a regra do iOS: não há o que enviar
  nem apagar; o motor marca `erroNotaNaoAbre` com backoff e a tela oferece "Descartar nota" (§8.4).
- `Indisponivel` (Keystore ocupado agora, por exemplo logo após o boot): **não** é "não abre". No envio, a exceção sobe para o
  motor (§6), que espera 60 s sem contar tentativa e sem erro e segue a rodada (desde a T1 de 16/12, igual ao
  `aguardandoDesbloqueio` do iPhone; `docs/tratamento-erros-rede.md` §4); na tela do detalhe, "A nota não está disponível agora. Tente de novo em instantes." **sem**
  o botão "Descartar nota" (descartar uma nota boa por um soluço do Keystore é perda de dado).
- `FalhaAoProteger` na gravação: o gasto **não** é salvo com a nota; a tela avisa e o formulário fica como está
  ("Não foi possível proteger o comprovante neste aparelho. Tente de novo ou lance sem foto.").

**Log:** só a classe da exceção (`e::class.simpleName`), nunca bytes, nomes de arquivo com título, nem tamanho do arquivo.

## 4. A nota no aparelho

### 4.1 Arquivos (`NotasCifradas`, `services/NotasCifradas.kt`)

- Pasta: `context.noBackupFilesDir/comprovantes/<userId>/`. Um arquivo por anexo: `<ponteiro>.enc` (UUID em texto).
  O conteúdo é o `ComprovanteCrypto.criptografar(bytes)`.
- **Gravar:** cifra → escreve `<ponteiro>.enc.tmp` → `fd.sync()` → troca atômica (o mesmo `gravarArquivoAtomico` do cofre).
  Só depois o `RepositorioViagens` grava a linha do gasto com o ponteiro. Se a linha falhar, o arquivo é apagado.
  Disco cheio (`ENOSPC`) vira a recusa de sempre da escrita local ("sem espaço"): nada fica pela metade.
- **Ler:** `ponteiro → arquivo → descriptografar`. Arquivo ausente = `NaoAbre`.
- **Apagar:** só **depois** de a linha do gasto estar gravada sem o ponteiro (remoção, troca de nota, sucesso do upload).
  Falha ao apagar o arquivo só vai para o log; o arquivo órfão é varrido (abaixo).
- **Varredura de órfãos** ao abrir o app (junto com `limparDadosMortos`): apaga arquivo de `comprovantes/<userId>/` cujo
  ponteiro nenhum gasto daquele usuário tem, **e** arquivo `.tmp` mais velho que 1 hora. Nunca apaga o que a linha ainda
  aponta (mesmo que não abra).
  - Decidido na 5a: o `.enc` órfão também só sai com mais de 1 hora (pode ser um anexo cuja linha ainda está sendo
    gravada no momento da varredura).
  - Decidido na 5a: a varredura não roda com o banco só em memória (`semEspacoNoDisco`) nem com banco em quarentena
    no `filesDir` (as linhas de verdade, com os ponteiros, estão no disco ou no backup).
  - Decidido na 5a: na deduplicação, se a cópia do arquivo falhar, o ponteiro passa para o gasto que fica (a doadora
    sai na mesma transação, então ele nunca fica dividido); os arquivos dos que saem ficam para a varredura.
- `apagarDadosLocais(userId)` (fase 2c/3a) passa a apagar também `comprovantes/<userId>/`, as entradas da fila "sem viagem"
  daquele usuário (§10) e a pasta `cacheDir/camera/` (§7.2). A chave do Keystore **não** é apagada (outra conta do
  aparelho pode ter notas; o iOS também não apaga).

### 4.2 Codificação (`NotaFiscal`, `services/NotaFiscal.kt`)

Porta de `NotaFiscal` do iOS, com `Bitmap` no lugar de `UIImage`:
- `tamanhoMaximo = 9 MB` (um passo abaixo dos 10 MB do servidor).
- `codificar(bitmap): ByteArray?`: JPEG com qualidade 95; enquanto passar de 9 MB e a qualidade for maior que 40, desce 15
  por vez (mínimo 40); se ainda passar, reduz a resolução em passos de 0,75 até caber (`null` se a imagem ficar menor que
  16 px). O redimensionamento é o último recurso, igual ao iOS.
- `comprimirParaOCR(bitmap): ByteArray?`: maior lado 1280 px, JPEG 80. É a cópia que vai para `POST /gastos/extrair`.
- `abrir(uri): Arquivo` com `Imagem(bitmap)`, `Pdf(bytes)` e `Erro(frase)`: lê pelo `ContentResolver` (nunca por caminho),
  **até `tamanhoMaximo + 1` bytes** (um arquivo enorme não pode estourar a memória). PDF até 9 MB, senão "O PDF passa do
  tamanho máximo permitido."; imagem que não decodifica, "Arquivo de imagem não reconhecido."; falha de leitura, "Não foi
  possível ler o arquivo escolhido." Tipo pelo `ContentResolver.getType` e, na falta, pelos primeiros bytes (`%PDF`).
  Decidido na 5a: o teto de `tamanhoMaximo + 1` vale para o PDF; a **imagem** é lida até 48 MB + 1 (uma foto de 108 MP
  passa dos 9 MB e seria cortada; a nota guardada sai recodificada abaixo dos 9 MB). Acima disso, "não reconhecido".
- **Decodificar imagem** (galeria, arquivo ou câmera): `BitmapFactory` com `inJustDecodeBounds` + `inSampleSize` para o
  maior lado ficar **≤ 4096 px** (uma foto de 108 MP não pode estourar a memória; é o único corte de resolução fora do
  de 9 MB), depois **aplica a rotação do EXIF** (`androidx.exifinterface`) para o texto ficar de pé. A foto da câmera
  usa o `rotationDegrees` do `ImageInfo`. Ao recodificar em JPEG, o EXIF (inclusive o GPS) **não é copiado**: o arquivo
  guardado e o enviado não levam a localização.
- HEIC/AVIF decodificam só no Android 9 (API 28) ou mais; abaixo disso a frase de "não reconhecido" (aceito).

## 5. A leitura do comprovante

### 5.1 `InterpretadorComprovante` (`services/InterpretadorComprovante.kt`)

Porta literal de `InterpretadorComprovante.swift`, em Kotlin puro (sem Android, para rodar no PC):
- `GastoLocalExtraido(titulo: String?, valor: BigDecimal?, categoria: Categoria?)` com `temAlgoUtil = titulo != null || valor != null`.
- As **mesmas listas** `rotulosDeTotal`, `rotulosProibidos` e `palavrasPorCategoria`, e o **mesmo regex** de valor monetário
  (`(?<![\d.,/])(?:\d{1,3}(?:\.\d{3})+,\d{2}|\d+,\d{2}|\d+\.\d{2})(?!\d|[.,/]\d)`; o lookbehind de largura fixa roda no
  Java). Valor com vírgula: tira os pontos e troca a vírgula; só `> 0`.
- `normalizar`: `Normalizer.NFD`, tira as marcas (`\p{M}`), `lowercase(Locale("pt", "BR"))`. `palavrasDo`: quebra em tudo que
  não é letra ou número. `formatarTitulo`: só mexe se o texto está todo em maiúsculas (cada palavra com a primeira
  maiúscula e o resto minúsculo); título com no máximo 40 caracteres; só as 8 primeiras linhas; "palavra inteira" para o
  ruído (`cnpj`, `cpf`, `cupom`, `fiscal`, `nota`, `extrato`, `rua`, `avenida`, `inscricao`) e por pedaço só `www`, `http`, `av.`.
- **A ordem de `Categoria.entries` do Android tem que ser a de `Categoria.allCases` do iOS** (ALIMENTACAO, TRANSPORTE,
  LAZER, COMPRAS, OUTROS): `inferirCategoria` devolve a primeira que casa. Um teste trava a ordem.
- Os testes de `InterpretadorComprovanteTests.swift` (14) viram testes Kotlin com os mesmos textos de entrada e saída, mais:
  CNPJ não vira valor, "mercado livre" é Compras (não Alimentação), "impostos" não casa "posto".

### 5.2 `ComprovanteOCRLocal` (ML Kit)

`suspend fun extrair(bitmap: Bitmap): GastoLocalExtraido`:
- `TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)` (latino), `InputImage.fromBitmap(bitmap, 0)` (o bitmap
  já está de pé, §4.2); `suspendCancellableCoroutine` em volta de `process`; **fecha o reconhecedor** ao terminar.
- Linhas: `text.textBlocks.flatMap { it.lines }`, ordenadas por `boundingBox.centerY()` crescente (o Vision do iOS ordena
  de cima para baixo; o eixo Y aqui já vem de cima para baixo), cada uma com o `text`. Sem `boundingBox`, a linha vai no fim.
- Para o OCR o bitmap pode ser reduzido a no máximo 3000 px no maior lado (só a cópia lida; a nota guardada não muda).
- Falha do ML Kit ou texto vazio = `GastoLocalExtraido()` (vazio), nunca exceção: a leitura do servidor segue.
- Nenhum texto lido vai para log.

### 5.3 `LeituraComprovante` (`services/LeituraComprovante.kt`)

Porta de `LeituraComprovante.ler`. Sem `Consentimento.leituraAutomatica == true` **não faz nada** (devolve `null`).
Ordem, igual ao iOS:
1. `acesso.exigirAcesso()` (D9: sempre `true` na fase 5; se `false`, devolve `avisoAssinatura`);
2. `NotaFiscal.comprimirParaOCR(bitmap)` (`null` → devolve `null`);
3. **leitura local** (ML Kit): se `temAlgoUtil`, aplica já (`aplicar(titulo, valor, categoria)`); confere cancelamento;
4. **leitura do servidor**: `POST /gastos/extrair` (§6.4); aplica o que voltou (sobrepõe a local, exceto o que a pessoa
   digitou); devolve `null`;
5. erro: `acesso.tratarErroDeAcesso(e)` (403 `subscription_required`) → `avisoAssinatura`; `limiteDiarioIA` →
   `avisoLimiteDiarioIA`; senão, se houve leitura local, "Leitura feita no aparelho. Confira os valores antes de salvar.",
   se não, "Não foi possível ler o comprovante. Preencha os campos."

Frases fixas (as do iOS):
- `avisoAssinatura` = "A leitura por IA faz parte da assinatura. Os campos seguem livres para preencher à mão."
- `avisoLimiteDiarioIA` = "Você chegou ao limite de leituras por IA de hoje. Preencha os campos à mão."

`CancellationException` sempre sobe (nunca vira "Não foi possível ler"); a corrotina cancelada não escreve mais no estado.

**O que a leitura pode preencher** (`aplicar` do `RascunhoGasto`): título (se não vazio e a pessoa não editou, cortado em
`LimiteTexto`), valor (`> 0` e não editado), categoria (se não editada). `camposEditados` já existe no `RascunhoGasto` da
fase 4. A leitura nunca marca campo como editado.

### 5.4 `Consentimento` (`services/Consentimento.kt`)

`SharedPreferences` (as mesmas das outras preferências), chaves iguais às do iOS: `consentimentoLeituraAutomatica`
(`Boolean`, ausente = ainda não perguntado) e `consentimentoAvisoFatura` (`Boolean`, falso se ausente). "Agora não" na
pergunta grava `false`; "Agora não" do aviso da fatura **não grava** (aparece de novo). `apagarDadosLocais` já limpa as
preferências, então excluir a conta zera o consentimento.

### 5.5 Anexar, trocar, remover e herdar a nota (no `RepositorioViagens`)

Mesmas regras do `CiclosViewModel` do iOS (`createNewGasto(comprovante:)`, `anexarComprovante`, `removerComprovante`):
- `criarGasto(..., comprovante: ComprovanteParaGravar?)` e `anexarComprovante(gastoId, bytes, mime)`: **antes** de qualquer
  escrita, a mesma trava "sem espaço e sem internet" das outras escritas; grava o arquivo cifrado (§4.1), depois a linha:
  ponteiro novo, `comprovanteMime`, `comprovanteParaRemover = false`, `syncStatus = pending`, e pede `sync` sem forçar.
  Se havia uma nota anterior ainda não enviada, o arquivo antigo é apagado depois.
- `removerComprovante(gastoId)` ("Remover comprovante" e "Descartar nota"): ponteiro `null`, `comprovanteParaRemover = true`,
  `pending`, apaga o arquivo depois, e pede `sync`. O `DELETE` do servidor com 404 (com `request_id`) conta como removido
  (ramo 2 do §6).
- `GastoApagado`: editar o gasto, anexar ou remover a nota quando o gasto não existe mais ou tem `deletadoEm` lança
  `GastoApagado` antes de gravar (o arquivo novo da nota é apagado como em qualquer erro); editar para um dia com
  `deletadoEm` também lança. A frase é "Este gasto foi apagado. A edição não foi salva." e nunca vira `FalhaComprovante`.
  Apagar o gasto duas vezes segue calado (não é erro).
- `FalhaComprovante`: na **edição**, o gasto é salvo e, se anexar ou remover a nota falhar por outro motivo, lança
  `FalhaComprovante`; a tela mostra "O gasto foi salvo, mas o comprovante não. Tente anexar de novo." Na **criação**, a nota
  falha junto: nenhum gasto é salvo sem a nota que a pessoa anexou (como o iOS).
- **Deduplicação (T6, `GastoDuplicadoTests`):** `absorverDuplicatasDeGasto` herda a nota do registro descartado **copiando o
  arquivo cifrado para um ponteiro novo** (nunca compartilhando o ponteiro: apagar um não pode quebrar o outro), com o
  mime; com remoção pendente não herda; o que tem nota local ainda não enviada fica.

## 6. O envio da nota (`EnvioDeComprovante` de verdade)

Substitui o `NADA_A_ENVIAR` da fase 3 pela classe `EnvioDeComprovanteDoAparelho(api, notas, crypto)` (nome livre). O
motor continua sendo o dono das passadas, do backoff, da troca de conta e do 429; a classe só implementa `sincronizar`.
O `SyncApi` ganha as duas chamadas que a fase 3 deixou de fora (e a `FakeSyncApi` também):

| Método | Rota | Corpo | Resposta |
|---|---|---|---|
| `uploadComprovante(gastoId, bytes, mime)` | `POST /gastos/{id}/comprovante` (cliente de upload) | multipart, campo **`imagem`**, parte `comprovante.jpg` (`image/jpeg`) ou `comprovante.pdf` (`application/pdf`); o servidor confere os bytes, então o `Content-Type` tem que ser o real | `GastosDiaResponse` (usa `comprovanteUrl`) |
| `deleteComprovante(gastoId)` | `DELETE /gastos/{id}/comprovante` | — | `GastosDiaResponse` |

**Ramos (a ordem importa, igual ao `sincronizarComprovante` do iOS, sem o ramo da chave indisponível):**
1. **a nota abre** (`Aberta`): `mesmoUsuario()` → `uploadComprovante` → `mesmoUsuario()` → numa transação nova relê o gasto:
   grava `comprovanteUrl` da resposta; **só se o ponteiro atual é o da foto** limpa o ponteiro (e apaga o arquivo depois) e
   `comprovanteParaRemover = false`; `concluirGasto(atual, mudou = foto != atual)`. Anexo novo durante o upload fica para a
   próxima passada.
2. **remoção pendente** (`comprovanteParaRemover`): `deleteComprovante`; 404 com `request_id` conta como removido (404 sem
   `request_id` é falha comum); relê: `comprovanteUrl = null`, `comprovanteParaRemover = false`, `concluirGasto`. Não precisa da
   chave, e vem **antes** dos ramos de "não abre".
3. **`NaoAbre`**: se a foto mudou, "mudou durante o envio"; senão `marcarFalha` com `SyncEngine.ERRO_NOTA_NAO_ABRE`
   ("Nota não abre com a chave atual"); os bytes ficam e a tela oferece "Descartar nota".
4. **`Indisponivel`**: lança a causa: o motor marca falha comum com backoff (o Android não tem "aguardando desbloqueio").
   Os bytes ficam.

Regras que continuam valendo (já no motor da 3b): só gastos com `backendId`; gasto de dia ou viagem apagada não sobe nem
conta como pendente; 429 por minuto vira espera sem falha (`comprovanteRecusadoFicaPendingSemErro`); troca de conta sai sem
marcar nada. E a correção do §4.10 item 2 (gasto `failed` com nota guardada termina `pending`, 0 tentativas, sem backoff) já
está nas correções do motor de envio: esta tarefa só depende dela. Com o passo real ligado, o §4.10 item 2 deixa de ser
"espera a fase 5": o gasto com nota sobe a nota na mesma passada.

## 7. Câmera, galeria e permissões

### 7.1 Dependências e manifest

- `androidx.camera:camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view` (mesma versão estável, no
  `libs.versions.toml`); `com.google.mlkit:text-recognition`; `androidx.exifinterface:exifinterface`. **Nada de Coil**: a foto
  do servidor (§8.4) carrega pelo cliente OkHttp comum, com cache **só em memória** (nota fiscal não vai para cache de disco).
- `AndroidManifest.xml`: `<uses-permission android:name="android.permission.CAMERA" />`; `<uses-feature
  android:name="android.hardware.camera" android:required="false" />` e o mesmo para `android.hardware.camera.autofocus`
  (celular sem câmera e Chromebook ainda instalam; a "Galeria" e o "Sem foto" continuam). **Nenhuma** permissão de
  armazenamento, mídia, microfone ou localização. O teste de manifesto da fase 1 passa a esperar exatamente
  `INTERNET`, `ACCESS_NETWORK_STATE` e `CAMERA`.
- `res/xml/arquivos_compartilhados.xml` (já existe): acrescentar `<cache-path name="camera" path="camera/" />` só para a
  câmera do sistema (§7.4).

### 7.2 Tela da câmera (`CameraComprovanteView`, rota interna do fluxo Lançar, §8.2)

Estados (`EstadoDaCamera`): `Preparando`, `Pronta`, `Indisponivel`, `SemPermissao`.
- **Permissão:** pede `CAMERA` ao entrar (depois do consentimento), com o contrato `RequestPermission`. Negou: `SemPermissao`.
  O aviso traz **sempre** o botão "Abrir Configurações" (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS` do pacote),
  como o "Abrir Ajustes" do iOS (decidido na 5b, §8.6). Voltar das Configurações com a câmera liberada liga a câmera
  sem sair da tela.
- **Sessão:** `ProcessCameraProvider` ligado ao ciclo de vida da tela (`bindToLifecycle`), caso de uso `Preview` + `ImageCapture`,
  câmera traseira (`DEFAULT_BACK_CAMERA`). Sem câmera traseira (`hasCamera == false`) = `Indisponivel`. `ImageCapture` com
  `CAPTURE_MODE_MAXIMIZE_QUALITY` e `ResolutionSelector` limitado a cerca de 12 MP (4000×3000, `FALLBACK_RULE_CLOSEST_LOWER`);
  `targetRotation` acompanha a rotação da tela. O flash usa `flashMode` `FLASH_MODE_ON`/`OFF` do `ImageCapture`; o botão só
  aparece se `camera.cameraInfo.hasFlashUnit()`.
- **Foto:** `takePicture(executor, OnImageCapturedCallback)`: lê o JPEG dos `planes[0]`, decodifica com a rotação do
  `ImageInfo` (§4.2), fecha o `ImageProxy` **sempre** (também no erro). Limite de 10 s: passou, desiste com `falhouFoto`
  ("Não foi possível tirar a foto. Tente de novo ou use a galeria."). Dois toques seguidos não geram duas fotos
  (`fotografando`).
- **Layout** (igual ao iOS): fundo preto sempre (nos dois temas), topo com **✕** ("Fechar"), título "Comprovante" e flash
  ("Ligar flash"/"Desligar flash"); moldura de proporção 0,66 com a prévia; texto "Enquadre o comprovante inteiro"; embaixo
  **"Galeria"** (menu com "Fotos" e "Arquivos"), o obturador redondo ("Tirar foto") e **"Sem foto"**. Em tablet ou celular
  deitado, a moldura fica à esquerda e os controles à direita (`Row`).
- Avisos (texto do iOS, trocando "iPhone"/"Ajustes"): `Indisponivel` = "Câmera indisponível neste aparelho. Escolha uma foto
  na galeria ou lance sem foto."; `SemPermissao` = "O SoftSpend não tem acesso à câmera. Libere em Configurações ou escolha
  uma foto na galeria."; `Preparando` = indicador de progresso.
- Sair da tela solta a câmera (`unbindAll`) e fecha o que estiver em voo: o executor dos callbacks nunca recusa tarefa
  (encerrado, roda o callback na hora, e o `ImageProxy` fecha), e um `takePicture` que lança vira "foto falhou". Não usar `FLAG_SECURE` (o iOS também não
  esconde a prévia na lista de apps recentes: paridade).

### 7.3 Galeria

- **"Fotos"**: `ActivityResultContracts.PickVisualMedia(ImageOnly)`. **"Arquivos"**: `OpenDocument(arrayOf("image/*", "application/pdf"))`.
  Cancelar volta à câmera sem fazer nada. O resultado é um `Uri`: `NotaFiscal.abrir` (§4.2); PDF não passa pela leitura
  (como no iOS).
- Resultado da tela (`ResultadoComprovante`): `Foto(bitmap)`, `Arquivo(uri)` ou `SemFoto`, como o iOS.

### 7.4 Câmera do sistema (reserva)

Aparece só no aviso `Indisponivel` quando o aparelho tem câmera (`PackageManager.hasSystemFeature(FEATURE_CAMERA_ANY)`) mas
a sessão não abriu: botão "Usar a câmera do sistema" com o contrato `TakePicture` e um `Uri` do `FileProvider` em
`cacheDir/camera/`. **É a única exceção ao D4**: o app do sistema grava o JPEG em texto puro nesse arquivo. Regras: o arquivo
é lido, cifrado e **apagado no `finally`**, `cacheDir/camera/` é esvaziada ao abrir o app e ao excluir a conta, e o arquivo
nunca é exibido nem compartilhado. Sem `<queries>` no manifest (o `TakePicture` não precisa resolver a intent antes).

### 7.5 "Adicionar comprovante" (Lançar novo, Detalhe do gasto)

Diálogo "Adicionar comprovante" com **"Tirar foto"** (câmera do sistema, §7.4, ou, se não houver câmera, abre as fotos),
**"Escolher das fotos"**, **"Escolher arquivo"** e **"Cancelar"**, como o `escolherComprovante` do iOS. Diálogo "Comprovante"
(quando já há nota): **"Trocar comprovante"**, **"Remover comprovante"** (destrutivo) e **"Cancelar"**.

## 8. Telas

Todas leem e escrevem pelo `RepositorioViagens` e pelo `SyncManager`; nenhuma chama a API de viagens, dias ou gastos direto.
Componentes, tema e acessibilidade seguem o `docs/telas-android.md` (§5 e §8 de lá). Os textos entre aspas são literais.

### 8.1 Consentimento (`ConsentimentoLeituraView`)

Tela cheia (e folha dentro do Confirmar quando a foto vem do "Adicionar comprovante"): ícone, título **"Ler o comprovante ou a
fatura para você?"**, corpo **"A foto ou o arquivo vai para o Claude (Anthropic), uma IA que lê os dados."**, depois **"Da fatura, só fica o que
você confirmar."** e **"Dá para mudar em Perfil e ajustes."**
Botões **"Permitir leitura"** (grava `true`) e **"Agora não, preencho eu"** (grava `false`). Aparece **uma vez** (enquanto a
preferência não existe) e nunca no caminho "Lançar sem foto".

### 8.2 Lançar com foto (`lancar/{cicloId}?comFoto=true`)

Passa a ter as três etapas do `LancarGastoView`: `CONSENTIMENTO` → `CAMERA` → `CONFIRMAR` (o "+" do Início e "Lançar sem
foto" continuam abrindo direto no `CONFIRMAR`). Etapa inicial: sem foto, `CONFIRMAR`; com foto e consentimento nunca
perguntado, `CONSENTIMENTO`; senão `CAMERA`. A etapa da câmera esconde a barra de abas como o resto do Lançar e fica **sempre
escura**; as outras voltam ao tema do app.
- Resultado da câmera: `Foto` → `rascunho.receberImagem(ler = true)`; `Arquivo` → `receberArquivo(ler = true)` (PDF não lê);
  `SemFoto` → `removerComprovante`; e vai para `CONFIRMAR`. "Refazer foto" (volta da etapa `CONFIRMAR` com foto) cancela a
  leitura e volta à `CAMERA`. O ✕ da câmera volta ao `CONFIRMAR` se já há foto, título ou valor; senão fecha o Lançar.
- A **foto, o PDF e o texto lido ficam só em memória** (no ViewModel, **fora** do estado salvo do formulário, §5 do
  `telas-android.md`): matar o processo devolve o formulário sem a nota (a pessoa anexa de novo).

### 8.3 Confirmar gasto (o que muda na fase 5)

- **Miniatura** 52 dp × 68 dp à esquerda do valor: a foto, "doc" para PDF, a foto do servidor (§8.4) na edição, ou o ícone de
  câmera vazio (toque: "Adicionar comprovante" ou, com nota, "Trocar/Remover"). Rótulo: "Comprovante anexado. Trocar ou
  remover" / "Adicionar comprovante".
- **Status** (acima do valor): "Lendo o comprovante com IA" (com indicador; o aviso de para onde a foto vai fica
  em **toda** leitura), "Lido do comprovante. Confira." (depois de a leitura preencher algo), "Editar gasto", "Comprovante
  anexado" ou "Novo gasto", nessa ordem. Anunciado ao TalkBack como região ao vivo (educada).
- **Anexar pelo Confirmar:** gasto novo (pelo "+") **lê** a foto anexada (consentimento perguntado antes, em folha, se ainda
  não houve); **edição não lê** (a leitura trocaria o que já foi salvo). "Sem foto" ali não faz nada.
- **Salvar:** como na fase 4, mais a nota (§5.5). `FalhaAoProteger`, `GastoApagado` e `FalhaComprovante` mostram as frases
  da §3 e §5.5 no `aviso`, com o formulário aberto.
- A leitura é uma corrotina do ViewModel: **cancelada** ao salvar, ao "Refazer foto" e ao sair. A leitura do servidor que
  chega depois de a pessoa editar o campo não o sobrescreve (`camposEditados`).

### 8.4 Detalhe do gasto (`DetalheGastoView`)

Volta o bloco da foto, **no topo**, antes do nome (o `telas-android.md` §7.6 já deixou o gancho):
- **Nota que abre:** foto 230 dp de altura (alinhada pelo topo, onde ficam loja, data e total) com o selo **"Ampliar"**;
  toque abre a foto em tela cheia com zoom por pinça e duplo toque (`FotoAmpliadaView`), rótulo "Foto do comprovante. Ampliar".
  PDF: caixa "PDF anexado" (rótulo "Comprovante em PDF"), sem visualizador (paridade).
- **Sem nota local, com `comprovanteUrl`** (enviada de outro aparelho ou depois do upload): carrega a imagem da URL pelo cliente
  OkHttp comum, **sem** cabeçalho de autorização (o iOS abre a URL com `AsyncImage`, que também não manda token; se o servidor
  exigir token, parar e perguntar no PR), cache só em memória, indicador enquanto carrega, ícone de "doc com imagem" se falhar.
  O download tem teto de 15 MB (acima dos 9 MB que a nota aceita): `Content-Length` maior recusa sem ler o corpo;
  sem `Content-Length`, a leitura em pedaços desiste ao passar do teto. A URL nunca vai para log.
- **Sem comprovante:** caixa tracejada "Adicionar comprovante" (câmera, 140 dp), e a linha "Comprovante" da lista ganha o botão
  **"Adicionar comprovante"** (no lugar do "sem foto" da fase 4).
- **Nota que não abre** (`NaoAbre`): no lugar da foto, "A nota não abre neste aparelho" e **"Descartar nota"** (destrutivo);
  confirmação **"Descartar a nota?"** com **"A nota guardada não abre neste aparelho e sai do gasto. Não tem desfazer."**;
  linha "Comprovante" mostra "não abre" em `estouro`. **`Indisponivel`** mostra "A nota não está disponível agora. Tente de
  novo em instantes." **sem** "Descartar".
- Falha ao anexar, remover ou descartar: diálogo "Não deu certo" com "Este gasto foi apagado. A edição não foi salva."
  quando o gasto já foi apagado; senão "Não foi possível remover o comprovante. Tente novamente." (remover), "Não foi
  possível descartar a nota. Tente novamente." (descartar) ou a frase do arquivo/de anexar ("Não foi possível ler o arquivo
  escolhido.", "Não foi possível anexar o comprovante. Tente novamente." etc.).
- Anexar pelo Detalhe **não lê** por IA (é o `anexar` do iOS: só codifica e guarda). "Editar" abre `lancar/{cicloId}/{gastoId}`.

### 8.5 Início, Perfil, Todos os gastos

- **Início:** o rodapé volta aos dois botões do iOS na viagem em andamento: **"Fotografar comprovante"** (principal, abre
  `lancar/{cicloId}?comFoto=true`) e **"Lançar sem foto"** (secundário, com "+"). No celular estreito os dois cabem lado a
  lado; com fonte grande passam para coluna (já previsto na §8 do `telas-android.md`).
- **Início, aviso da fila "sem viagem":** §10.
- **Perfil:** volta a linha **"Leitura automática (comprovante e fatura)"** (interruptor; ligado = `true`; desligar grava
  `false`) na seção Preferências, ao lado de "Avisos de diária" (que é da fase 6).
- **Todos os gastos / Fechar viagem:** nada muda; o filtro "Sem foto" e a contagem já contam a remoção pendente (fase 4).

### 8.6 Decidido na 5b

- **"Abrir Configurações" aparece sempre no `SemPermissao`** (como o "Abrir Ajustes" do iOS), e não só quando o sistema
  não pergunta mais: no Android 11+ a primeira recusa ainda deixa o sistema perguntar, e o item 1 do roteiro ficaria sem o
  atalho. Ao voltar das Configurações com a câmera liberada, a câmera liga sem sair da tela.
- **"Tirar foto" do "Adicionar comprovante" pede a permissão `CAMERA` antes** de abrir a câmera do sistema: com `CAMERA`
  no manifesto, o Android recusa o `ACTION_IMAGE_CAPTURE` sem ela. Negou (ou não há app de câmera): abre as Fotos.
- **A foto vira JPEG só ao salvar** (`NotaFiscal.codificar`, fora da thread principal, junto com a cifra e o arquivo);
  até lá o ViewModel guarda o bitmap e uma miniatura de até 320 px. Nada disso vai para o `SavedStateHandle`; a etapa
  (consentimento, câmera, confirmar) vai, para o processo morto voltar à mesma etapa sem a nota.
- **Miniatura na edição:** mostra a nota guardada no aparelho (aberta e decodificada fora da thread principal); a nota que
  só existe no servidor mostra o ícone de foto até a 5c (a foto do servidor é do §8.4).
- **Voltar do sistema:** na câmera é o ✕; no confirmar com foto é "Refazer foto"; no consentimento fecha o Lançar sem
  gravar resposta; no confirmar sem foto continua fechando, como na fase 4.
- **Início:** os dois botões passam para coluna também em tela com menos de 340 dp de largura ("Fotografar comprovante"
  não cabe ao lado do "+" num celular de 320 dp).

## 9. Importar fatura (`importar_fatura/{cicloId}`)

Tela cheia (sem a barra de abas), aberta pelo item **"Importar fatura do cartão"** do menu "Ações da viagem" do Detalhe da
viagem (o `telas-android.md` §7.7 deixou o lugar). Título "Importar fatura" na barra, botão "Fechar" à esquerda.

### 9.1 DTOs e API (`network/FaturaApi.kt`, `models/FaturaDTO.kt`)

Interface `FaturaApi` (o `NetworkManager` implementa; uma `FakeFaturaApi` para os testes), igual à do iOS:
`lerFatura(arquivo, nomeArquivo, tipo, senha, cicloId)`, `gravarFatura(lida)`, `conciliarFatura(faturaId)`,
`confirmarMatchFatura(matchId)`, `removerMatchFatura(matchId)`.

| Chamada | Rota | Observações |
|---|---|---|
| `lerFatura` | `POST /api/faturas/ler` (cliente de upload, 300 s no total) | multipart: `arquivo` + texto `senha` (só se houver) + `ciclo_id` (só se houver). Mime: PDF `application/pdf`, OFX `application/octet-stream`, CSV `text/csv`. Só leitura: o servidor não grava nada |
| `gravarFatura` | `POST /api/faturas` (cliente de upload) | corpo JSON = a `FaturaLida` já sem as compras tiradas; devolve `CreditCardBillDetailResponse` |
| `conciliarFatura` | `POST /api/faturas/{id}/conciliar` | |
| `confirmarMatchFatura` | `POST /api/faturas/matches/{id}/confirm` | devolve `ExpenseTransactionMatchResponse` |
| `removerMatchFatura` | `DELETE /api/faturas/matches/{id}` | idem |

DTOs: `FaturaLida`, `CompraLida`, `MatchPreviaFatura`, `TipoCompraFatura` (`COMPRA`/`ESTORNO`/`ENCARGO`, rótulos "Compra",
"Estorno", "Encargo"), `CreditCardBillDetailResponse`, `CreditCardTransactionResponse`, `ExpenseTransactionMatchResponse`, com
os mesmos nomes de campo do JSON (`final_cartao`, `total_fatura`, `soma_confere`, `dentro_da_viagem`, `dia_id`,
`valor_original`, `parcela_atual`, `parcela_total`, `open_finance_match`…). **As datas da fatura (`data`, `fechamento`,
`vencimento`) são dia inteiro "2026-07-21", sem hora nem fuso: `LocalDate` com serializador próprio** (o decoder
de datas ISO da fase 2a não serve para elas). Valores em `BigDecimal` (nunca `Double`). Campo desconhecido é ignorado; enum
desconhecido não derruba a leitura (`tipo` cai em `COMPRA`, `categoria` em `OUTROS`, como no iOS). Os modelos de
`transacoes` mínimos: só o que a tela usa (`id`, `open_finance_match`); os demais campos ficam como o iOS decodifica.

### 9.2 Arquivo (`ArquivoFatura`)

Porta de `ArquivoFatura`: tipo pela **extensão do nome** (`OpenableColumns.DISPLAY_NAME`): `pdf` (até 10 MB), `ofx` e `csv`
(até 2 MB); vazio = "O arquivo está vazio."; extensão outra = "Formato não reconhecido. Envie a fatura em PDF, OFX ou CSV.";
grande = "O arquivo passa do tamanho máximo (N MB)."; falha de leitura = "Não foi possível ler o arquivo escolhido." Lê **até o
limite + 1 byte** do `ContentResolver` (sem estourar memória). O seletor é o `OpenDocument` com os tipos
`application/pdf`, `text/csv`, `text/comma-separated-values`, `text/plain`, `application/x-ofx`, `application/octet-stream`
(OFX não tem tipo oficial; a validação de verdade é a extensão, e o conteúdo quem confere é o servidor).

### 9.3 `ImportarFaturaViewModel`

Porta de `ImportarFaturaViewModel.swift`, com o mesmo `Etapa`: `Escolhendo`, `Consentindo(Pergunta | AvisoFatura)`, `Lendo`,
`PedindoSenha`, `Conferindo`, `Importando`, `Pronto`, `Erro(mensagem)`. As regras que **precisam** ser iguais:
- **Consentimento (§2.8 do documento do iOS):** só PDF passa pela IA. PDF sem `leitura == true` → pergunta; recusou → erro
  "A fatura em PDF só é lida com a leitura por IA. Ative em Perfil e ajustes — ou envie OFX/CSV, que não passam pela IA.";
  com permissão e sem o aviso da fatura aceito → tela **"A fatura passa pela IA"** ("A fatura vai para o Claude (Anthropic) para
  ler as compras. Pode ter seu nome e endereço. O arquivo não fica guardado no SoftSpend, só as compras que você confirmar.
  OFX e CSV não vão para a IA."), "Continuar" (grava o aviso) e "Agora não" (não grava). OFX e CSV vão direto.
- **Ler:** só a partir de `Escolhendo`/`Consentindo`/`PedindoSenha`/`Erro` (um disparo duplicado depois de `Conferindo` não
  lê de novo); `acesso.exigirAcesso()`; `Lendo`; **antes**, `sync(forcar = true)` esperado no máximo **20 s** (`EsperaComTeto`,
  que a fase 4 já tem; o sync **não** é cancelado ao estourar o teto); só depois lê o `backendId` da viagem (a viagem criada sem
  internet pode ter acabado de subir). Se depois da espera a viagem ainda não tiver `backendId`, a leitura **não** é chamada
  (sem `ciclo_id` a prévia viria sem os vínculos e o "Importar" duplicaria gastos já lançados) e a etapa vira `Erro` com
  "Esta viagem ainda não foi enviada ao servidor. Confira a internet e tente de novo em instantes.";
  422 com "senha" na mensagem → `PedindoSenha` (`senhaIncorreta` se tem "incorreta");
  403 de assinatura → volta ao `Escolhendo` com o aviso de assinatura; `limiteDiarioIA` → "Você chegou ao limite de leituras
  de fatura por hoje. Amanhã volta; OFX e CSV não passam pela IA e funcionam agora."; 503 → "Leitura por IA indisponível no
  momento. Tente de novo mais tarde — OFX e CSV não passam pela IA e podem funcionar."; 429 → "Muitas leituras seguidas. Espere
  um minuto e tente de novo."; outro erro do servidor → a mensagem dele; sem rede → "Sem conexão com o servidor. Confira a
  internet e tente de novo."
- **A senha do PDF** só existe em memória: campo de senha (`PasswordVisualTransformation`, teclado de senha, sem autopreenchimento
  nem sugestão), **fora** do estado salvo, nunca em log, zerada ao ler e ao sair. Texto: "Fatura protegida por senha" / "Digite
  a senha do PDF. Ela vai só na requisição — o app não a guarda nem mostra de novo." / "Senha incorreta. Tente de novo — ela
  vai só na requisição e não é guardada."; botão "Ler fatura" (desligado com senha vazia).
- **Conferência:** três grupos em **"Já lançadas"** (compra dentro da viagem com `match` e não desvinculada), **"Faltam na
  viagem"** (compra dentro da viagem sem `match` ou desvinculada, **desmarcada por padrão**, mais "Marcar todas"/"Desmarcar
  todas"; estornos e encargos dentro da viagem aparecem logo abaixo, só leitura, nunca viram gasto) e **"Fora desta viagem
  (N)"** (recolhido, ignorado). A viagem do app casa o dia pela **data local** da compra (`diasValidos`). Cabeçalho com
  emissor, "···{final}", "fecha dd/MM", "vence dd/MM" e "total R$ …". Faixas: gastos ainda não enviados ("N gasto(s) ainda não
  enviado(s) pode(m) aparecer como faltando."), vencimento ausente ("O arquivo não trouxe o vencimento da fatura — informe a
  data para importar." + seletor de data, padrão a data da última compra), `soma_confere == false` ("Não consegui ler tudo:
  confira a lista antes de importar (diferença de R$ …)."), e os `avisos` do servidor. Sem compras: "Nenhuma compra foi lida
  deste arquivo.". Botões por linha: "Confirmar" (só no match "Revisar"), "Desvincular" e, na desvinculada, "Vincular de novo";
  nas de "Faltam", caixa "Marcar compra"/"Desmarcar compra". Selos do match: "Aguardando fatura", "Na fatura", "Revisar",
  "Confirmado" (`OpenFinanceMatchStatus.titulo`, que já existe).
- **Importar:** `Importando` (reentrada bloqueada: toque duplo não manda duas requisições); `gravarFatura` com **as compras
  mantidas** (tudo o que ficou dentro da viagem) e o vencimento informado; **só depois** de o servidor confirmar, cria os
  gastos marcados pelo caminho normal (`RepositorioViagens.criarGasto`, `pending`, título `tituloDoGasto(compra)` = o
  `TituloDoGasto.formatar(descricao)` da §10.2 + " (parcela X de Y)" quando há parcela, data = a do dia da compra); se
  `gravarFatura` falhar, **nenhum gasto é criado**. Depois `sync(forcar = true)` esperado até 20 s (o servidor concilia cada
  gasto ao recebê-lo), `conciliarFatura`, aplica os selos aos gastos locais (`aplicarOpenFinanceStatus`: grava os campos
  `openFinance*` do `GastosDia`, localizando o gasto pelo `backendId`, também em outra viagem), refaz os "Desvincular" e
  "Confirmar" decididos na conferência (a prévia não tem id de match; o vínculo é achado pelo `gasto_id`). Resumo: "N gasto(s)
  criado(s)" / "nenhum gasto novo", "N gasto(s) não foi/foram criado(s)", "N compra(s) já era(m) lançada(s)" e, se o teto de 20
  s venceu, "os gastos novos terminam de ser enviados em segundo plano", separados por " · ".
- **D7:** `importar()` roda em escopo do app; sair da tela cancela só a **leitura** (nada foi gravado até ali).
- Telas de mensagem (`Escolhendo`, `Pronto`, `Erro`): ícone, título grande e corpo, botão fixo embaixo. `Escolhendo`:
  "Conferir a fatura do cartão" / "Escolha a fatura em PDF, OFX ou CSV. O SoftSpend compara as compras com os gastos da viagem e
  mostra o que falta — nada é criado antes de você tocar em Importar.\n\nPDF protegido por senha funciona: o app pede a senha na
  hora e não a guarda." + "Escolher arquivo". `Lendo`: "Lendo a fatura…" / "A leitura por IA pode demorar até um minuto. Nada é
  gravado agora." `Importando`: "Importando…" / "Gravando a fatura e criando os gastos marcados." `Pronto`: "Fatura importada" /
  "{resumo}\n\nOs gastos novos aparecem na viagem com os outros; o selo "Na fatura" confirma o vínculo." + "Fechar". `Erro`:
  "Não foi dessa vez" / mensagem + "Escolher outro arquivo" e "Fechar".

### 9.4 Decidido na 5d

- **Depois do `POST /api/faturas` nada vira "erro".** Conciliar, aplicar os selos, desvincular e confirmar que falham
  só vão para o log (pela classe da exceção) e a tela termina em "Fatura importada", como os `try?` do iOS. Mostrar
  "Não foi dessa vez" com a fatura já gravada levaria a pessoa a importar de novo e duplicar os gastos.
- **A resposta da fatura gravada só exige o `id`.** Em `CreditCardBillDetailResponse` e `CreditCardTransactionResponse`
  os campos que a tela não usa são opcionais e as datas ficam como texto: um formato inesperado ali não pode derrubar
  o "Importar" depois de o servidor gravar. O iOS decodifica esses campos com tipo fixo.
- **A senha do PDF zera no começo de cada leitura** (e ao sair da tela): ela vai só naquela requisição, e na volta
  do 422 o campo aparece vazio, com "Senha incorreta…". O iOS mantém o texto digitado no campo.
- **`403 subscription_required` na leitura** volta à escolha com o `AVISO_ASSINATURA` da leitura do comprovante (D9),
  numa faixa abaixo do texto. A frase própria da fatura entra junto com a tela de planos, na fase 8.
- **"Selos nos gastos"** = gravar os campos `openFinance*` do gasto (`Repositorio.aplicarOpenFinanceStatus`), achando o
  gasto pelo `backendId` em qualquer viagem, sem mexer no estado de envio. Paridade: o iOS também não mostra esse
  selo em nenhuma tela de gasto; mostrar seria melhoria nova nos dois apps.
- **Texto do `Pronto`:** em vez de "o selo "Na fatura" confirma o vínculo." (selo que nenhuma tela mostra), "o vínculo
  com a fatura foi registrado.".

## 10. Compras sem viagem

### 10.1 A fila (`services/ComprasAguardandoViagem.kt`)

Porta de `ComprasAguardandoViagem.swift`: `CompraAguardandoViagem(id: UUID, userId: String, valor: BigDecimal,
estabelecimento: String, cartao: String?, categoria: Categoria, recebidaEm: Instant)` num JSON (valor como **texto**, nunca
`Double`), no arquivo `noBackupFilesDir/compras-aguardando-viagem.json`, com:
- toda leitura e gravação sob **uma trava** (`Mutex`/`synchronized`): `adicionar` e `remover` leem e regravam o arquivo inteiro;
- escrita atômica (`gravarArquivoAtomico` do cofre); arquivo ausente = lista vazia; **corrompido** (JSON que não decodifica)
  é movido para `<nome>.corrompido-<yyyyMMdd-HHmmss UTC>-<uuid>` (mesma `QuarentenaArquivo` do banco da fase 3a, poda nas 5 mais
  novas) e lê como vazio; arquivo que **existe mas não lê** (I/O) faz `ler`/`contem` lançarem e `adicionar`/`remover` abortarem
  (ler como vazio esconderia a fila ou faria a regravação apagar a fila inteira); só o `todas()` da limpeza e dos testes tolera a falha;
- teto de **50 por usuário** (passou, sai a mais antiga); nunca sai por tempo; tudo filtra por `userId` (itens de outro usuário
  ficam intocados e escondidos); `contem(id)`, `remover(id)` e `removerTodos(userId)` (usado pelo `apagarDadosLocais`) — os
  dois últimos devolvem se a remoção gravou de verdade (`false` na falha de leitura/gravação; `remover` também devolve
  `false` quando o id já não está na fila);
- `adicionar` **lança** quando não consegue gravar (quem chama, a fase 6, responde "lance no app" em vez de "guardado").

### 10.2 `TituloDoGasto` e a viagem do dia (`services/TituloDoGasto.kt`, `services/ViagemDoDia.kt`)

- `TituloDoGasto.formatar(estabelecimento)` (a regra do `tituloDoGasto` do `RegistroApplePay`, que a fase 6 reaproveita):
  espaços das pontas e repetidos fora, MAIÚSCULAS passam por `InterpretadorComprovante.formatarTitulo`, vazio vira "Compra no
  cartão", corta em 60. Também usado pela fatura (§9.3).
- `viagemEDia(data: LocalDate, userId, viagens)`: a viagem do usuário, sem `deletadoEm`, cujo intervalo (o mesmo de
  `intervaloViagem` da fase 4) **contém** a data (em sobreposição, a que começou primeiro) e o dia vivo daquela data;
  `null` quando não há onde lançar. Lê as viagens do **banco**, não do estado da tela (a lista pode ainda não ter carregado e a
  folha diria "Crie a viagem desta data" por engano).

### 10.3 Aviso, folha e "Lançar"

- **Aviso no Início** (padrão `AlertaPendencia`, abaixo do resumo, nos estados em andamento e encerrada): **"1 compra esperando
  uma viagem"** / **"N compras esperando uma viagem"** + botão **"Ver"** (dica "Ver as compras"). Relê a fila ao abrir o Início e
  ao voltar para ele; sem usuário logado, vazia. Se o arquivo existe mas não lê, o lugar do aviso mostra a `FalhaDeLeitura` com
  **"Tentar de novo"** e as compras já lidas não somem do estado — nunca uma fila vazia falsa.
- **Folha "Compras sem viagem"** (`ModalBottomSheet`, altura média/cheia; botão "Fechar"): um cartão por compra, a mais recente
  primeiro: ícone da categoria, estabelecimento (1 linha), "{cartão} · dd/MM, HH:mm" (sem o cartão: só "dd/MM, HH:mm"), valor sem "R$".
  Com viagem possível: **"Lançar em {Cidade} · dd/MM"**; sem: **"Crie a viagem desta data para lançar"**. Sempre **"Descartar"**
  (destrutivo), que pede **"Descartar esta compra?"** com **"{estabelecimento}, {BRL}. A compra sai da fila e não tem desfazer."**.
  A folha fecha sozinha quando a última sai.
- **"Lançar"** (`lancar(compra, dia)`): recusa **antes de gravar e sem tirar da fila** se o banco abriu só em memória por
  falta de espaço (`Abertura.semEspacoNoDisco`: "Sem espaço no celular; libere espaço e lance de novo."); confere que o `id`
  **ainda está na fila** (a lista da folha é uma cópia: um toque depois de lançado vira no-op); tira a compra da fila
  **antes de gravar** — não regravando a remoção, nenhum gasto nasce e a tela avisa "Não foi possível lançar esta compra
  agora. Tente de novo." (`FilaNaoGravou`); grava o gasto pelo `RepositorioViagens` com `criadoEm = recebidaEm` (a data em
  que a compra aconteceu, não a de hoje), título `TituloDoGasto.formatar`, soma no total da viagem, `pending`; se essa
  gravação falha, a compra volta à fila; um "Lançar" em voo na mesma compra faz o 2º toque virar no-op silencioso; pede
  `sync(forcar = true)`.
- A fase 5 **não** cria a fila de produção sozinha: nenhum caminho da fase 5 chama `adicionar`. Os testes e uma tela de
  teste de UI povoam a fila direto.

## Receber pelo Compartilhar

Plano "Receber comprovante compartilhado de outro app" (15/12). Só no Android; no iPhone não existe.

### A porta de entrada (`scenes/ReceberNotaActivity.kt`)

- Exportada, com um filtro só: `SEND` + `DEFAULT` para `image/*` e `application/pdf`. Sem `SEND_MULTIPLE` e sem
  `text/*`: texto, link e vários arquivos não fazem o SoftSpend aparecer na lista (regra 1).
- `excludeFromRecents`, `noHistory` e `taskAffinity=""`: não fica nos recentes nem na pilha. Gira sem recriar
  (`configChanges` igual ao da `MainActivity`), para a leitura não se perder no meio.
- Mostra só "Abrindo o comprovante…". Não mostra gasto, então não passa pela cortina do bloqueio.
- Passos:
  - `NotaCompartilhada.validar(action, EXTRA_STREAM, packageName)`: um `Uri` só, `content://` e autoridade de outro app
    (nem igual nem começando com o `applicationId`). O resto vira "Não foi possível abrir este arquivo." (regra 2).
  - `NotaFiscal.abrir` em `Dispatchers.IO`, enquanto a permissão temporária do `Uri` vale (ela some quando a tela
    termina). Os limites são os de sempre: PDF até 9 MB, imagem até 48 MB (regra 3).
  - O resultado — imagem, PDF ou `Arquivo.Erro` com a frase — vai para a `NotaRecebida` (só memória, nunca em disco
    nem em `SavedStateHandle`). Um compartilhamento novo substitui o que esperava.
  - Abre o app com `getLaunchIntentForPackage` (sem extra nem `data`) e termina.
- Recriada (`savedInstanceState != null`), só termina: o mesmo compartilhamento não vale duas vezes.
- A `MainActivity` e o filtro dela não mudam: ela continua sem ler nada de fora.
- Nada do `Uri`, do nome ou do conteúdo vai para log; `NotaCompartilhada.Resultado`, `NotaRecebida`, `Arquivo.Pdf` e
  as classes de entrega da navegação têm `toString` sem o dado.

### Na navegação (`app/Navegacao.kt`)

- Quem consome é a navegação, por baixo do `ConteudoComBloqueio`. A nota só sai da `NotaRecebida` com o app na frente
  (`RESUMED`) e destrancado (`LocalBloqueado`). O bloqueio tranca no `onStart` do processo, antes do `RESUMED`; com o
  "Bloquear o app" ligado, a nota espera o desbloqueio sem ser descartada (regra 5).
- A `NotaRecebida.chegadas` avisa a navegação de um compartilhamento novo com o app já aberto; quem decide é sempre o
  `tomar()`, que entrega uma vez só.
- Sem ninguém logado (`NavegacaoApp`): a nota sai e o "Entrar" mostra "Entre na sua conta e compartilhe o comprovante
  de novo." com "OK" (regra 6).
- Logado (`AbasApp`), o destino vem do `destinoDaNota`:
  - A viagem é a do botão "+" do Início: a que o Início mostra (`observarViagemDoInicio`), só se estiver em andamento hoje.
  - Sem essa viagem: vai à raiz do Início e mostra "Crie uma viagem para lançar este comprovante." com "OK". A nota não
    fica guardada. Com um formulário aberto, ele não é tocado (a nota não teria onde entrar) e só o aviso aparece.
  - Com um formulário aberto (lançar, editar gasto, nova ou editar viagem, importar fatura — as telas cheias sem a barra
    de abas): pergunta "Descartar o que você estava preenchendo e lançar o comprovante recebido?" com "Descartar" e
    "Cancelar". "Descartar" tira o formulário da pilha (e o que estava digitado) e abre o lançamento; "Cancelar" (ou
    fechar a pergunta) mantém o formulário e a nota sai (regra 7).
  - Senão: abre `lancar/{cicloId}` — o "Confirmar gasto" no dia de hoje — na pilha da aba atual (regra 4).
- A entrega ao `LancarGastoViewModel` é pela `EntregaDaNota`, em memória e marcada com o `id` da entrada da pilha aberta
  para ela: só aquela entrada recebe, uma vez, pelo `receberNotaPronta` (consentimento em folha se nunca houve
  resposta; PDF não é lido; `Arquivo.Erro` vira aviso no formulário).
- Reabrir pelos recentes não anexa de novo: a nota já foi tomada. Sair da conta e apagar os dados locais esvaziam o que
  ainda esperava (regra 8).

### Testes

- `ManifestTest`: o filtro novo; que o "Compartilhar" só resolve imagem e PDF de um arquivo; que os exportados do app
  são a `MainActivity`, o bloco das Configurações rápidas, o widget e a `ReceberNotaActivity`; que a `MainActivity`
  segue só com o ícone; e as mesmas permissões de antes.
- `ReceberNotaActivityTest`: recusa vira aviso e abre o app sem extra nem `data`; recriada só termina; leitura do
  `EXTRA_STREAM`.
- `ReceberNotaNavegacaoTest`: sem sessão, sem viagem, com viagem, formulário aberto ("Descartar" e "Cancelar"),
  bloqueio ligado (com e sem formulário aberto: só depois de destrancar), segunda abertura e compartilhamento com o
  app aberto.

## 11. Segurança, privacidade e a Play Store

- **Nada de comprovante, texto lido, valor, título, senha da fatura ou URL em log, em `Toast`, em estado salvo ou em
  relatório de erro.** Os testes ligam um `Log` falso (Robolectric `ShadowLog`) e conferem que nada disso aparece.
- **Texto puro só em memória** (e na exceção da §7.4). Um teste de integração anexa uma nota e confere que **nenhum arquivo** de
  `filesDir`, `noBackupFilesDir`, `cacheDir` e `externalCacheDir` contém os bytes originais.
- O `FileProvider` continua `exported = false`, só com `cache-path` (relatórios e `camera/`); nenhum comprovante é compartilhado.
- **Backup do Android continua desligado** (`allowBackup = false`): a nota cifrada não sobe para o Google e a chave não
  restaura em outro aparelho (a nota de um aparelho velho não abriria no novo; ela volta do servidor pela `comprovanteUrl`).
- Para a fase 10 (formulário de segurança de dados da Play): o app **coleta** fotos de comprovante, texto lido, faturas e
  dados financeiros; **compartilha** com o servidor do SoftSpend (que repassa a leitura ao Claude (Anthropic), com o "sim" do
  consentimento); a imagem e o texto lidos **no aparelho** (ML Kit) não saem dele por causa da leitura local (conferir na
  página de divulgação de dados do ML Kit o que o próprio SDK envia, como métricas de uso, antes de preencher o formulário);
  a câmera é usada só com a permissão.
  Anotar na tarefa 10; esta fase não preenche formulário.
- ML Kit e CameraX não pedem outras permissões; conferir no **manifest mesclado** (`processDebugMainManifest`) que nada
  acrescenta permissão (o teste do manifesto cobre).

## 12. Testes

Unidade no PC (`./gradlew testDebugUnitTest`), com Room em memória, `FakeSyncApi`, `FakeFaturaApi`, `Clock` e `usuarioAtual`
falsos, e um `ArmazemDeChave` de software (o AndroidKeyStore não existe no JVM). **Cada caso é obrigatório; o Devin pode
acrescentar, não cortar.** Os nomes entre parênteses são os `@Test` do iOS (nomear o teste Kotlin de forma equivalente).

### 12.1 Cifra e nota (`ComprovanteCryptoTests`, novos)
- sem chave, cria uma e reutiliza nas chamadas seguintes (`semChaveCriaUmaEReutiliza`); chave existente é usada sem adicionar
  outra (`chaveExistenteEUsadaSemAdicionar`); corrida: duas chamadas juntas acabam com uma chave só e a nota de uma abre na outra
  (`chaveDuplicadaReleEUsaAExistente`);
- ida e volta devolve os mesmos bytes (vazio, pequeno e 9 MB) e `cifrado != original` (`idaEVoltaDevolveOsMesmosBytes`); o formato é
  `nonce(12) ‖ cifrado ‖ tag(16)`: tamanho = original + 28, e um vetor feito com `javax.crypto` puro abre;
- leitura `Indisponivel` **não** cria chave nova e **não** vira `NaoAbre` (`chaveIndisponivelLancaSemCriarOutra`); uma falha
  passageira seguida de leitura boa abre sem erro (repetição única); duas falhas = `Indisponivel`;
- bytes que a chave atual não abre (outra chave, `1,2,3`, arquivo curto, tag adulterada) = `NaoAbre`, sem exceção
  (`lerComprovanteDistingueChaveIndisponivelDeBytesIlegiveis`); `UnrecoverableKey` = `ChaveInutilizavel`;
- `NotasCifradas`: grava arquivo + ponteiro; falha ao gravar a linha apaga o arquivo; `ENOSPC` não deixa arquivo pela metade;
  remover apaga o arquivo só depois; varredura apaga órfão e `.tmp` velho e **não** apaga arquivo que a linha ainda aponta;
  `apagarDadosLocais(userId)` apaga `comprovantes/<userId>/` e não toca a de outro usuário; **nenhum arquivo com texto puro**.

### 12.2 Leitura (`InterpretadorComprovanteTests`, `LeituraComprovanteTests`, `NotaFiscalTests`)
- os 14 casos de `InterpretadorComprovanteTests.swift` e os 3 extras da §5.1; ordem de `Categoria.entries` igual à do iOS;
- `NotaFiscal.codificar`: imagem que cabe sai com qualidade 95 sem reduzir; que não cabe desce a qualidade até 40 e depois a
  resolução em 0,75; imagem minúscula devolve `null`; `comprimirParaOCR` limita o maior lado a 1280; EXIF não é copiado;
  imagem de 20 000 px de lado decodifica com `inSampleSize` sem estourar memória; PDF acima de 9 MB recusado; leitura limitada
  a `tamanhoMaximo + 1` bytes;
- `LeituraComprovante`: sem consentimento não faz nada e não chama a rede; com `false` idem; leitura local aplica antes de o
  servidor responder; a do servidor sobrepõe; campo **editado** não é sobrescrito; falha do servidor com leitura local =
  "Leitura feita no aparelho…"; sem leitura local = "Não foi possível ler…"; `403 subscription_required` = `avisoAssinatura`;
  `429 daily_ai_limit` = `avisoLimiteDiarioIA` e **mantém** a leitura local nos campos; `CancellationException` não vira aviso
  e a leitura cancelada não escreve; o corpo enviado é o JPEG de 1280 px no campo `imagem`.

### 12.3 Envio da nota (`EnvioDeComprovanteTests`, no estilo do §8.4 e §8.6 do `sync-android.md`)
- nota que abre sobe (`POST` com os bytes certos, mime certo, campo `imagem`), grava `comprovanteUrl`, limpa ponteiro e arquivo e o
  gasto fica `synced`;
- **anexar comprovante novo durante o upload sobe o novo** (`anexarComprovanteNovoDuranteOUploadSobeONovo`): ponteiro novo
  permanece, o gasto fica `pending` ("mudou durante o envio"), uma segunda passada envia a nota nova;
- remoção pendente faz `DELETE` sem abrir a nota nem tocar a chave; 404 com `request_id` conta como removido; 404 sem
  `request_id` é falha comum;
- `NaoAbre` marca `erroNotaNaoAbre` com backoff e **mantém** os bytes; "Descartar nota" depois destrava o envio do gasto;
  `Indisponivel` falha com backoff **sem** gravar `erroNotaNaoAbre`;
- 429 por minuto deixa o gasto `pending` sem erro (`comprovanteRecusadoFicaPendingSemErro`); troca de conta durante o upload não
  marca nada; gasto de dia ou viagem apagada não sobe; gasto sem `backendId` espera;
- gasto `failed` com nota guardada termina `pending`, 0 tentativas, sem backoff (§4.10 item 2).

### 12.4 Escritas e duplicatas (`SemEspacoSemInternetTests` completo, `GastoDuplicadoTests` de nota)
- sem espaço **e** sem internet recusa criar gasto **com** nota e anexar nota; com espaço ou com internet grava (a matriz inteira);
- duplicata herda a nota da outra **com o mime** e com um arquivo novo (apagar um não apaga o outro); com remoção pendente não
  herda; o que tem nota local ainda não enviada fica; sem comprovante fica o mais antigo;
- criar gasto com nota que falha ao proteger: nenhum gasto salvo; editar com nota que falha: gasto salvo e `FalhaComprovante`;
  editar/anexar/remover num gasto apagado: `GastoApagado` sem embrulho, sem gravar e sem sobrar arquivo de nota.

### 12.5 Importar fatura (`ImportarFaturaTests`, 27 casos) e `ArquivoFatura`
Os 27 casos de `ImportarFaturaTests.swift` com a `FakeFaturaApi` (todos), mais os do `ArquivoFatura` (extensão, vazio, tamanho,
leitura limitada). No mínimo: PDF sem consentimento pergunta e recusar vira o erro do OFX/CSV; OFX e CSV não pedem consentimento;
o aviso da fatura aparece só na primeira vez; "Agora não" do aviso não grava; 422 de senha volta a `PedindoSenha`; a senha não
aparece em estado salvo nem log; leitura espera o `sync` até o teto e não o cancela; `ler` repetido depois de `Conferindo` não lê
de novo; `gravarFatura` falhando = nenhum gasto criado; gastos marcados viram gastos `pending` com o título da parcela;
estorno e encargo nunca viram gasto; "Fora desta viagem" não vai nos gastos; toque duplo em "Importar" manda uma requisição;
sair da tela no meio do `importar` não o cancela e sair no meio da leitura cancela; desvincular e confirmar chamam as rotas
certas pelo `gasto_id`; vencimento ausente exige a data e a envia; `limiteDiarioIA`, 503, 429 e sem rede dão as frases certas;
datas "2026-07-21" decodificam como `LocalDate` e voltam iguais.

### 12.6 Fila "sem viagem" (`ComprasAguardandoViagemTests`, 12 casos)
Todos os 12 do iOS: ausente lê como vazia; corrompido vai para a quarentena e lê como vazio; ilegível por I/O faz `ler`/`contem`
lançarem e aborta `adicionar`/`remover` sem apagar nada; teto de 50 por usuário tira a mais antiga; itens de outro usuário ficam intocados e escondidos;
`adicionar` lança quando não grava; duas threads juntas não perdem item; `removerTodos(userId)`. Mais: `lancar` sem espaço não
grava nem tira da fila; toque duplo lança uma vez só; falha ao gravar mantém o item; `criadoEm` é o `recebidaEm`; data sem
viagem = só "Descartar"; viagem apagada não conta; sobreposição escolhe a que começou primeiro; valor volta sem perder casas.

### 12.7 Telas e manifesto
- Compose (`createComposeRule` com Robolectric): consentimento (os dois botões gravam o certo e aparecem uma vez só); câmera com
  um `ControladorDeCamera` falso nos estados `Preparando`, `Pronta`, `Indisponivel`, `SemPermissao` (textos, "Abrir
  Configurações", obturador desligado sem `Pronta`); Confirmar com leitura em andamento (status, região ao vivo, campo editado
  não muda); Detalhe do gasto nos quatro casos (nota que abre, PDF, `NaoAbre` com "Descartar nota", sem comprovante com
  "Adicionar comprovante"); Início com os dois botões; Perfil com o interruptor; conferência da fatura nos três grupos com
  "Marcar todas"; folha "Compras sem viagem" com viagem e sem; aviso do Início com 1 e com N.
- **Manifesto:** só `INTERNET`, `ACCESS_NETWORK_STATE` e `CAMERA`; `uses-feature` da câmera com `required="false"`; nenhuma
  permissão de mídia ou armazenamento; `allowBackup="false"`.
- **Instrumentado/manual (não roda no GitHub):** a câmera de verdade. O PR da 5b traz o resultado do roteiro abaixo.

### 12.8 Roteiro manual (num celular de verdade; o emulador serve para a câmera virtual)
1. Negar a câmera, ver o aviso e o atalho para as Configurações; liberar e voltar. 2. Fotografar um cupom, ver "Lendo o
comprovante com IA" e os campos preenchidos; **modo avião**: ver só a leitura do aparelho e "Leitura feita no
aparelho. Confira os valores antes de salvar." 3. Salvar sem internet, ligar a internet e ver a nota subir (o Detalhe mostra a
foto). 4. Girar o celular na câmera. 5. Escolher uma foto grande e um PDF pelas Fotos e por Arquivos. 6. "Descartar nota" de uma
nota que não abre (simular trocando a chave em build de teste). 7. Importar uma fatura em PDF, OFX e CSV. 8. Conferir no
**Android Studio > Device Explorer** que `files/` e `no_backup/` não têm JPEG legível.

## 13. Divisão em tarefas [Devin]

Cada uma é um PR, nenhuma é paralela (todas dependem da anterior na `main`; hoje os PRs não estão encadeados, então a
tarefa abre a branch a partir da `main` já com a anterior). Todas terminam com
`./gradlew testDebugUnitTest assembleDebug lintDebug`.

1. **5a, nota cifrada, leitura no aparelho e envio** (complexa): §3, §4, §5 e §6 inteiros, sem tela. `ComprovanteCrypto`,
   `ArmazemDeChave`, `NotasCifradas` (com a varredura), `NotaFiscal`, `InterpretadorComprovante`, `ComprovanteOCRLocal`,
   `LeituraComprovante`, `Consentimento`, `AcessoAssinatura`, `GastoExtraidoResponse` e `extrairGastoDeImagem`,
   `uploadComprovante`/`deleteComprovante` (no `SyncApi` e na `FakeSyncApi`), `EnvioDeComprovanteDoAparelho` ligado ao motor,
   `RepositorioViagens` (anexar, remover, criar com nota, deduplicação herdando a nota), `TituloDoGasto`, `apagarDadosLocais`
   apagando as notas, e a correção da frase do §2.4 do `sync-android.md`. Testes: §12.1 a §12.4 e o do `TituloDoGasto`.
2. **5b, câmera e lançar com foto** (complexa): §7 e §8.1 a §8.3 e §8.5 (Início e Perfil). Dependências do §7.1, manifesto
   (e o teste), `CameraComprovanteView`, galeria, câmera do sistema, `ConsentimentoLeituraView`, etapas do `LancarGastoView`,
   miniatura, status e leitura no Confirmar, o rodapé do Início e a linha do Perfil. Testes: §12.7 (câmera, consentimento,
   Confirmar, Início, Perfil, manifesto) e o roteiro do §12.8 itens 1 a 5, com o resultado no PR.
3. **5c, comprovante no Detalhe do gasto** (simples): §8.4. Foto, "Ampliar", PDF, foto do servidor, nota que não abre,
   "Descartar nota", "Adicionar comprovante" e "Trocar/Remover". Testes: o Detalhe do §12.7 e o item 6 do roteiro.
4. **5d, Importar fatura** (complexa): §9. DTOs, `FaturaApi`, `ArquivoFatura`, `ImportarFaturaViewModel`, a tela, o item no menu
   da viagem e os selos nos gastos. Testes: §12.5 e a conferência do §12.7; roteiro item 7.
5. **5e, Compras sem viagem** (simples): §10. `ComprasAguardandoViagem`, `viagemEDia`, o aviso do Início, a folha e o
   "Lançar"; `apagarDadosLocais` apagando as entradas do usuário. Testes: §12.6 e a folha e o aviso do §12.7.

O `TituloDoGasto` (§10.2) é pequeno e puro e a fatura (5d) também o usa: **nasce na 5a**, com os testes dele, e a 5d e a 5e só o
reaproveitam. A 5a depende das tarefas "Correções do motor de envio" (itens 1 a 3, em especial o 2) e "Correções de sessão e
conta" (o cofre de tokens e o `apagarDadosLocais`), que já estão na lista da fase 4.

## 14. Perguntas em aberto (não bloqueiam a 5a)

1. **A `comprovanteUrl` precisa de token?** O iOS a abre sem cabeçalho (`AsyncImage`). Se o servidor exigir autenticação, a
   foto de um gasto vindo de outro aparelho não carrega nem no iOS; a 5c confere e, se for o caso, abre pergunta (decisão de
   servidor, não do app).
2. **Chave inutilizável (`ChaveInutilizavel`):** não há recuperação automática (§3). Se aparecer em teste real, nova tarefa com
   rotação de alias (a nota antiga já estaria perdida de qualquer jeito).
3. **PDF de comprovante sem visualizador:** igual ao iOS, só mostra "PDF anexado". Abrir o PDF (por exemplo, no leitor do
   sistema) seria melhoria nova nos dois apps; não está nesta fase.
4. **Divergências do Swift que o Devin achar:** parar, descrever no PR e perguntar; não "consertar" o comportamento do iOS no
   Android (a regra de ouro do `sync-android.md`).
