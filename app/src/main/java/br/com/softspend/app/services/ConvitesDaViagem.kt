package br.com.softspend.app.services

import br.com.softspend.app.models.ConviteResponse
import br.com.softspend.app.network.ViagemCompartilhadaAPI
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * O que o Detalhe da viagem pede ao servidor sobre quem participa: o dono
 * tira alguém, o convidado sai. Separado para os testes da tela.
 */
interface ParticipantesDaViagem {
    /** O 404 de quem já não participa conta como remoção feita; falha da releitura depois dele não sobe. */
    suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String)
    suspend fun sairDaViagem(cicloId: UUID, cicloBackendId: Long, meuId: String)
}

/**
 * Convite e participantes da viagem compartilhada, para as telas da próxima
 * etapa (docs/viagem-compartilhada-android.md §3): chama o servidor e grava
 * no aparelho o que voltou. Sem tela nesta versão.
 *
 * Os erros sobem como vieram (`APIError`, `IOException`): a tela os mostra
 * com o `paraErro` de sempre. O código do convite nunca vai para o log.
 */
class ConvitesDaViagem(
    private val api: ViagemCompartilhadaAPI,
    private val repositorio: RepositorioViagens,
) : ParticipantesDaViagem {
    /** O dono gera um código para a viagem [cicloBackendId]. */
    suspend fun gerarConvite(cicloBackendId: Long): ConviteResponse = api.gerarConvite(cicloBackendId)

    /** O dono cancela os códigos em aberto. */
    suspend fun cancelarConvites(cicloBackendId: Long) = api.cancelarConvites(cicloBackendId)

    /**
     * Entra na viagem do [codigo] (espaços das pontas saem) e a grava no
     * aparelho com os dias e gastos que vieram. Devolve o `id` local da
     * viagem, ou `null` sem ninguém logado.
     */
    suspend fun aceitarConvite(codigo: String): UUID? {
        val viagem = api.aceitarConvite(codigo.trim())
        return repositorio.gravarViagemRecebida(viagem)
    }

    /** Relê quem participa da viagem [cicloId] (no servidor, [cicloBackendId]) e grava no aparelho. */
    suspend fun atualizarMembros(cicloId: UUID, cicloBackendId: Long) {
        val membros = api.getParticipantes(cicloBackendId).map { it.paraMembro() }
        repositorio.gravarMembros(cicloId, membros)
    }

    /**
     * Tira a conta [userId] da viagem. O 404 do `DELETE` (a pessoa já tinha
     * saído ou sido tirada) conta como remoção feita. Depois relê a viagem:
     * na do dono, os membros mudam. Falha dessa releitura não sobe, porque a
     * remoção já aconteceu e a próxima abertura relê de novo.
     */
    override suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String) {
        try {
            api.removerParticipante(cicloBackendId, userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (PoliticaDeReenvio.classificar(e) != ClasseDoErro.NaoEncontrado) throw e
        }
        try {
            repositorio.relerViagem(cicloId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
    }

    /**
     * O convidado sai da viagem: `DELETE .../participantes/{meuId}` e a
     * viagem sai do aparelho (lista, Início e widget leem o mesmo banco) sem
     * o aviso "Você não participa mais desta viagem." — quem saiu sabe. O
     * 404 da API (já tinha saído ou sido tirado) conta como saída feita.
     */
    override suspend fun sairDaViagem(cicloId: UUID, cicloBackendId: Long, meuId: String) {
        try {
            api.removerParticipante(cicloBackendId, meuId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (PoliticaDeReenvio.classificar(e) != ClasseDoErro.NaoEncontrado) throw e
        }
        repositorio.tirarViagemDoAparelho(cicloId)
    }
}
