package br.com.softspend.app.services

import br.com.softspend.app.models.ConviteResponse
import br.com.softspend.app.network.ViagemCompartilhadaAPI
import java.util.UUID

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
) {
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
     * Tira a conta [userId] da viagem: o dono tirando alguém, ou o convidado
     * saindo. Depois relê a viagem: na do dono, os membros mudam; quem saiu
     * recebe o 404 e a viagem sai do aparelho (com o aviso de sempre).
     */
    suspend fun removerParticipante(cicloId: UUID, cicloBackendId: Long, userId: String) {
        api.removerParticipante(cicloBackendId, userId)
        repositorio.relerViagem(cicloId)
    }
}
