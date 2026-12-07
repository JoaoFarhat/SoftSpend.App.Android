package br.com.softspend.app.models

/**
 * `Models/Enums/SyncStatusEnum.swift` do iOS. [valor] é o `rawValue` de lá,
 * gravado na coluna `syncStatusRaw`. `SYNCING` existe no enum, mas o iOS não
 * grava (docs/sync-android.md §2.1).
 */
enum class SyncStatus(val valor: String) {
    /** Nunca foi sincronizado (ou mudou desde a última vez). */
    PENDING("pending"),

    /** Tentando agora. */
    SYNCING("syncing"),

    /** Sucesso. */
    SYNCED("synced"),

    /** Erro (com backoff). */
    FAILED("failed"),
    ;

    companion object {
        /** `null` para um texto desconhecido; as entidades caem em [PENDING], como o `?? .pending` do iOS. */
        fun deValor(valor: String?): SyncStatus? = entries.firstOrNull { it.valor == valor }
    }
}
