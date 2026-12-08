# Regras do R8 para o SoftSpend. Acrescentar só o necessário.

# O fallback de mensagem (`erro.message ?: erro.javaClass.simpleName`) aparece
# na linha "Envio" do detalhe do gasto e nos `registrar()` do SyncEngine/cofre:
# sem o nome, o release mostraria "f2.c" e os logs da loja perderiam a
# identidade da exceção. Só o nome; a implementação segue minificada.
-keepnames class * extends java.lang.Throwable

# O que foi conferido e NÃO precisa de keep hoje (dez/2026 — `assembleRelease`
# limpo e o APK aberto no emulador: "Entrar" sobe, senha errada mostra a frase
# do servidor e a conta de teste mostra o Início com a viagem):
#
# - DTOs `@Serializable` de `models/` e `network/`: toda chamada passa o
#   serializer explícito (`APIErrorResponse.serializer()`), referência direta
#   que o R8 acompanha — o caminho reflexivo do kotlinx.serialization
#   (`Class.forName("<classe>$$serializer")`, campo `INSTANCE` por nome) não é
#   usado. A própria `kotlinx-serialization-core` já traz as regras de
#   Companion/INSTANCE/anotações para quem usa esse caminho. SE um dia entrar
#   um `Json.decodeFromString<T>()` reificado ou serialização polimórfica
#   (`classDiscriminator`/`@Polymorphic`), aí sim valem as regras oficiais da
#   biblioteca — até lá ficam de fora.
#
# - Room: `Room.databaseBuilder` acha `SoftSpendDatabase_Impl` por
#   `Class.forName("<pacote>.<nome>_Impl")`; o AAR do `room-runtime` já traz
#   `-keep class * extends androidx.room.RoomDatabase { void <init>(); }`, que
#   cobre o `_Impl` porque ele estende a classe do banco — o `mapping.txt` do
#   release confirma o nome preservado (`br.com.softspend.app.models.
#   SoftSpendDatabase_Impl`). Os `*Dao_Impl` são instanciados estaticamente
#   pelo `_Impl`, então podem ser renomeados à vontade.
#
# - ML Kit (OCR do comprovante): os `*Registrar` são instanciados por
#   `Class.forName` a partir do meta-data `com.google.firebase.components:*`
#   do manifesto; o AAR `firebase-components` já traz
#   `-keep class * implements com.google.firebase.components.ComponentRegistrar`
#   (os três aparecem com nome e construtor no `seeds.txt` do release).
#   Métodos nativos (`native <methods>`) e os campos dos protos do OCR
#   (`extends ...zbuf`) também vêm com keep nos AARs do ML Kit.
#
# - CameraX: não é dependência (o fluxo de foto é fase futura) — nada a manter.
#
# - OkHttp, kotlinx-coroutines e Play Services (`@KeepName`, `@DynamiteApi`,
#   `ReflectedParcelable`): cada um traz suas consumer rules.
