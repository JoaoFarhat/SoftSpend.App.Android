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
    -alias upload \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass <senha-do-keystore> -keypass <senha-da-chave>
```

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

## CI

O workflow `.github/workflows/android.yml` roda nos PRs e pushes para a `main`
(`ubuntu-latest`, JDK 17, cache do Gradle): `testDebugUnitTest assembleDebug assembleRelease lintDebug`.
