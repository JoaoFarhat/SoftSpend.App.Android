# SoftSpend.App.Android

App Android do SoftSpend em Kotlin com Jetpack Compose. Mesmo comportamento do app iOS (`SoftSpend/SoftexVamo`) e mesma API (`SoftSpend/Python`).

## Requisitos

- JDK 17 e Android SDK com a plataforma 36.
- `local.properties` com `sdk.dir` apontando para o SDK (o Android Studio cria sozinho).

## Comandos

- Build de desenvolvimento: `./gradlew assembleDebug`
- Testes de unidade (inclui os testes de tela com Robolectric): `./gradlew testDebugUnitTest`
- Lint: `./gradlew lintDebug`
- Tudo de uma vez, como no CI: `./gradlew testDebugUnitTest assembleDebug lintDebug`

## CI

O workflow `.github/workflows/android.yml` roda nos PRs e pushes para a `main`
(`ubuntu-latest`, JDK 17, cache do Gradle): `testDebugUnitTest assembleDebug lintDebug`.
