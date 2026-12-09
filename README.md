# SoftSpend.App.Android

App Android do SoftSpend em Kotlin com Jetpack Compose. Mesmo comportamento do app iOS (`SoftSpend/SoftexVamo`) e mesma API (`SoftSpend/Python`).

## Requisitos

- JDK 17 e Android SDK com a plataforma 36.
- `local.properties` com `sdk.dir` apontando para o SDK (o Android Studio cria sozinho).

## Comandos

- Build de desenvolvimento: `./gradlew assembleDebug`
- Build de release (R8): `./gradlew assembleRelease`
- Testes de unidade (inclui os testes de tela com Robolectric): `./gradlew testDebugUnitTest`
- Lint: `./gradlew lintDebug`
- Tudo de uma vez, como no CI: `./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug`

## Assinatura da versão da loja

O `release` é assinado com a **chave de envio** (upload key) quando as quatro
variáveis `SOFTSPEND_UPLOAD_*` estão definidas. Sem elas, sai com a chave de
debug — o CI continua compilando, mas a Play Store recusa APK/AAB assinado com
ela. A chave e as senhas nunca entram no Git (o `.gitignore` já barra `*.jks`
e `*.keystore`).

### Gerar a chave de envio (uma vez só)

```
keytool -genkeypair -v \
    -keystore softspend-upload.jks \
    -storetype JKS \
    -alias upload \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass <senha-do-keystore> -keypass <senha-da-chave>
```

O `-storetype JKS` é necessário: sem ele o JDK gera PKCS12, que não aceita
senha da chave diferente da senha do keystore.

### Onde guardar

- O `.jks` fica **fora do repositório**, num lugar com backup: cofre de senhas
  (1Password/Bitwarden) ou drive cifrado da PurpTech. Com o Play App Signing
  ligado, perder a chave de envio ainda permite pedir a troca no Play Console;
  sem ele, o app não recebe mais atualizações.
- As senhas do keystore e da chave podem ser diferentes; guardar as duas junto
  com o `.jks`.

### Apontar o build para a chave

Duas opções — variável de ambiente tem prioridade sobre o `gradle.properties`:

1. Entradas no `~/.gradle/gradle.properties` (vale para todos os clones da
   máquina, sem tocar no `gradle.properties` do projeto, que é versionado):

   ```
   SOFTSPEND_UPLOAD_KEYSTORE=C:/caminho/para/softspend-upload.jks
   SOFTSPEND_UPLOAD_KEYSTORE_SENHA=senha-do-keystore
   SOFTSPEND_UPLOAD_KEY_ALIAS=upload
   SOFTSPEND_UPLOAD_KEY_SENHA=senha-da-chave
   ```

2. Variáveis de ambiente com os mesmos nomes (é o formato para um CI de
   release, lendo de secrets).

Se só uma parte estiver definida, o build avisa quais faltam e volta para a
chave de debug. Para conferir a assinatura do APK gerado:

```
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

O `Signer #1 certificate DN` tem que ser o da chave de envio — nunca
`CN=Android Debug`.

### Secrets do workflow de lançamento

O workflow manual `.github/workflows/lancamento.yml` roda no ambiente `release`
do GitHub. Antes da primeira execução, crie esse ambiente com aprovação
obrigatória, restrinja os deployments à branch `main` em Settings → Environments
→ `release` → Deployment branches (selecione "Selected branches" e adicione só
`main`) e cadastre nele estes quatro secrets:

- `SOFTSPEND_UPLOAD_KEYSTORE`: o conteúdo do `softspend-upload.jks` em base64
  (não o caminho do arquivo).
- `SOFTSPEND_UPLOAD_KEYSTORE_SENHA`: a senha do keystore.
- `SOFTSPEND_UPLOAD_KEY_ALIAS`: o alias da chave (`upload`, se a chave foi
  gerada com o comando acima).
- `SOFTSPEND_UPLOAD_KEY_SENHA`: a senha da chave.

O workflow decodifica o primeiro secret para um arquivo temporário, apaga esse
arquivo ao final mesmo em caso de falha e passa ao Gradle as quatro variáveis
com os nomes acima. Nesse ponto há uma diferença proposital: no secret,
`SOFTSPEND_UPLOAD_KEYSTORE` é o `.jks` em base64; dentro do passo de build e no
uso local, a variável é o caminho do arquivo decodificado. O workflow só gera e
publica o AAB e o `mapping.txt` como artefatos (retenção de 90 dias); ele nunca
envia nada à Play.

### Certificado público da chave de envio

O Play Console pede o certificado público da chave de envio ao configurar o
Play App Signing. Exporte com:

```
keytool -export -rfc \
    -keystore softspend-upload.jks \
    -alias upload \
    -file softspend-upload-certificado.pem
```

O `keytool` pede a senha do keystore; não use `-storepass` na linha de comando
para ela não ficar no histórico do terminal. O `softspend-upload-certificado.pem`
é público. O `.jks` e as senhas continuam secretos.

## CI

O workflow `.github/workflows/android.yml` roda nos PRs e pushes para a `main`
(`ubuntu-latest`, JDK 17, cache do Gradle): `testDebugUnitTest assembleDebug assembleRelease lintDebug`.
