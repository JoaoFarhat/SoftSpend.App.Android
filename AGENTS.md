# Convenções do projeto

- Referência de comportamento: o app iOS (`C:/Users/joaof/Documents/GitHub/SoftSpend/SoftexVamo`) e o servidor (`C:/Users/joaof/Documents/GitHub/SoftSpend.App.Backend/Python`). Telas, fluxos, textos e regras seguem o iOS; os arquivos Kotlin têm o mesmo nome dos arquivos Swift sempre que fizer sentido, para facilitar repetir no Android uma mudança feita no iOS.
- Organização: pacotes em `br.com.softspend.app` espelhando as pastas do iOS (`app`, `network`, `models`, `services`, `scenes`, `componentes`, `tema`).
- Cores: usar `coresSoftSpend` (de `tema/Tema.kt`), com os mesmos nomes dos colorsets do iOS (`accentColor`, `cardBackground`, `cinza`, `surfaceBackground`, `textPrimary`, `textSecondary`) — nunca `Color(0xFF...)` solto nas telas.
- Nomenclatura: identificadores novos (componentes de UI, recursos) em português camelCase; tipos de domínio já existentes no iOS seguem em inglês (`User`, `CicloSoftex`, `GastosDia`...).
- Segredos (tokens, chaves) só pelo Android Keystore. Nada de texto de gasto, token, chave ou senha em log. O backup do Android fica desligado (`allowBackup="false"` e regras de extração vazias).
- Ambientes: `debug` e `release` apontam para o mesmo `BuildConfig.BASE_URL` (`https://softspend.com.br`, o `APIEnvironment.production` do iOS); o sufixo `.debug` separa o app de desenvolvimento do de produção no aparelho.
- Lembrete de fim do dia = um alarme só, inexato (`AlarmManager.set` com `RTC`), sem permissão nova (nada de alarme exato, serviço em primeiro plano, WorkManager ou receiver de boot); detalhes em `docs/open-finance-e-atalhos-android.md` §3.3.1.
- Viagem compartilhada (`docs/viagem-compartilhada-android.md`): `papel`, `membros` e `lancadoPor` são só leitura (nunca sobem); o resumo vai sempre com `compartilhadas=true`; o motor nunca manda edição/exclusão da viagem nem dias quando `papel == convidado`; 403 de convidado desfaz sem backoff e 404 de convidado (conferido com `GET /ciclos/{id}`) tira a viagem do aparelho com aviso (`AvisosDaViagem`).
- Commits: mensagens simples, sem trailers "Generated with" ou "Co-Authored-By".
- Build: `./gradlew assembleDebug`. Testes: `./gradlew testDebugUnitTest`; instrumentados (com o emulador ligado): `./gradlew connectedDebugAndroidTest`. Lint: `./gradlew lintDebug`.
