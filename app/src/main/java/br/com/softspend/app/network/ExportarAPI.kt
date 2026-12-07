package br.com.softspend.app.network

import br.com.softspend.app.models.FormatoExportacao

/**
 * A exportação do relatório da viagem (`exportarCiclo` do `NetworkManager.swift`
 * do iOS, docs/telas-android.md §7.4). Em produção quem implementa é o
 * [NetworkManager]; nos testes, uma falsa.
 */
interface ExportarAPI {
    /**
     * `GET /ciclos/{cicloId}/export?formato=pdf|csv&comprovantes=imagem`: o
     * arquivo montado pelo servidor. [cicloId] é o `backendId` da viagem.
     */
    suspend fun exportarCiclo(cicloId: Long, formato: FormatoExportacao): ByteArray
}
