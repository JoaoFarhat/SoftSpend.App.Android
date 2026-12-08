package br.com.softspend.app.network

import br.com.softspend.app.models.FormatoExportacao
import java.io.File
import java.io.InputStream

/**
 * A exportação do relatório da viagem (`exportarCiclo` do `NetworkManager.swift`
 * do iOS, docs/telas-android.md §7.4). Em produção quem implementa é o
 * [NetworkManager]; nos testes, uma falsa.
 */
interface ExportarAPI {
    /**
     * `GET /ciclos/{cicloId}/export?formato=pdf|csv&comprovantes=imagem`: o
     * arquivo montado pelo servidor. [cicloId] é o `backendId` da viagem.
     *
     * O corpo desce por streaming direto para [gravar] (um relatório grande
     * não cabe inteiro na memória em celulares simples), que recebe também o
     * `Content-Length` anunciado (-1 se a resposta não trouxe) e devolve o
     * arquivo gravado.
     */
    suspend fun exportarCiclo(
        cicloId: Long,
        formato: FormatoExportacao,
        gravar: suspend (entrada: InputStream, tamanhoAnunciado: Long) -> File,
    ): File
}
