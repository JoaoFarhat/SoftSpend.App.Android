package br.com.softspend.app.services

import androidx.room.withTransaction
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * O que o motor de envio e a leitura do servidor têm a dizer sobre a viagem
 * compartilhada (docs/viagem-compartilhada-android.md §5). As telas mostram
 * cada aviso **uma vez**: leem [AvisosDaViagem.pendentes] e chamam
 * [AvisosDaViagem.mostrado] depois de mostrar.
 */
sealed interface AvisoDaViagem {
    /** A frase da tela. */
    val texto: String

    /** A conta é convidada e a alteração era só do dono: foi desfeita no aparelho. */
    data object SemPermissao : AvisoDaViagem {
        override val texto: String get() = ClasseDoErro.SemPermissao.MENSAGEM
    }

    /**
     * A conta não participa mais da viagem [cicloId] (o dono a tirou, ou a
     * viagem foi apagada): ela saiu do aparelho com os dias e os gastos.
     * [gastosNaoEnviados] são os gastos que ainda não tinham subido e se perderam.
     */
    data class SaiuDaViagem(val cicloId: UUID, val titulo: String, val gastosNaoEnviados: Int) : AvisoDaViagem {
        override val texto: String get() = textoDaSaida(gastosNaoEnviados)
    }

    companion object {
        const val SAIU_DA_VIAGEM = "Você não participa mais desta viagem."

        /** A frase da saída, com a contagem dos gastos que não tinham subido (nenhum: só a primeira frase). */
        fun textoDaSaida(gastosNaoEnviados: Int): String = when {
            gastosNaoEnviados <= 0 -> SAIU_DA_VIAGEM
            gastosNaoEnviados == 1 -> "$SAIU_DA_VIAGEM 1 gasto que ainda não tinha sido enviado foi descartado."
            else -> "$SAIU_DA_VIAGEM $gastosNaoEnviados gastos que ainda não tinham sido enviados foram descartados."
        }
    }
}

/** A fila dos avisos da viagem compartilhada (só na memória: o aviso vale para esta abertura do app). */
class AvisosDaViagem {
    private val _pendentes = MutableStateFlow<List<AvisoDaViagem>>(emptyList())

    /** Os avisos ainda não mostrados, do mais velho ao mais novo. */
    val pendentes: StateFlow<List<AvisoDaViagem>> = _pendentes.asStateFlow()

    /** Põe o aviso na fila; um igual que ainda espera não entra de novo (a tela mostra uma vez). */
    fun publicar(aviso: AvisoDaViagem) {
        _pendentes.update { if (aviso in it) it else it + aviso }
    }

    /** A tela mostrou: sai da fila. */
    fun mostrado(aviso: AvisoDaViagem) {
        _pendentes.update { it - aviso }
    }
}

/**
 * Tira do aparelho a viagem de que a conta não participa mais (404 da API numa
 * viagem de `papel` convidado): a linha da viagem sai e a cascata leva dias e
 * gastos, inclusive os que não tinham subido — o servidor não os aceitaria
 * mais. As notas cifradas desses gastos ficam para a varredura de órfãos.
 */
internal object SaidaDaViagem {
    /** Devolve o aviso a mostrar, ou `null` se a viagem já não estava no aparelho. */
    suspend fun remover(banco: SoftSpendDatabase, cicloId: UUID, userId: String): AvisoDaViagem.SaiuDaViagem? =
        banco.withTransaction {
            val ciclo = banco.cicloDao().buscar(cicloId, userId) ?: return@withTransaction null
            val naoEnviados = banco.gastoDao().listarDaViagem(cicloId, userId)
                .count { it.deletadoEm == null && it.syncStatus != SyncStatus.SYNCED }
            banco.cicloDao().apagar(cicloId, userId)
            AvisoDaViagem.SaiuDaViagem(cicloId, ciclo.titulo, naoEnviados)
        }
}
