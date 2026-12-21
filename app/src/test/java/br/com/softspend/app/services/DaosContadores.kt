package br.com.softspend.app.services

import br.com.softspend.app.models.ComprovanteCifrado
import br.com.softspend.app.models.DiaDao
import br.com.softspend.app.models.DiaParaEnviar
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastoComErroDaViagem
import br.com.softspend.app.models.GastoDao
import br.com.softspend.app.models.GastoParaEnviar
import br.com.softspend.app.models.GastosDia
import java.time.Instant
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.flow.Flow

internal class DiaDaoContador(private val base: DiaDao) : DiaDao() {
    val chamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val totalChamadas: Int get() = chamadas.size

    fun zerar() = chamadas.clear()

    private suspend fun <T> contando(nome: String, bloco: suspend () -> T): T {
        chamadas += nome
        return bloco()
    }

    override suspend fun buscar(id: UUID, userId: String): DiaSoftex? = contando("buscar") { base.buscar(id, userId) }

    override suspend fun listarDaViagem(cicloId: UUID, userId: String): List<DiaSoftex> =
        contando("listarDaViagem") { base.listarDaViagem(cicloId, userId) }

    override suspend fun inserir(dia: DiaSoftex, userId: String): Boolean = contando("inserir") { base.inserir(dia, userId) }

    override suspend fun atualizar(dia: DiaSoftex, userId: String): Boolean = contando("atualizar") { base.atualizar(dia, userId) }

    override suspend fun apagar(id: UUID, userId: String): Int = contando("apagar") { base.apagar(id, userId) }

    override suspend fun listarParaEnviar(userId: String): List<DiaParaEnviar> =
        contando("listarParaEnviar") { base.listarParaEnviar(userId) }

    override suspend fun listarApagadosParaEnviar(userId: String): List<DiaParaEnviar> =
        contando("listarApagadosParaEnviar") { base.listarApagadosParaEnviar(userId) }

    override suspend fun listarApagadosNaoConcluidos(userId: String): List<UUID> =
        contando("listarApagadosNaoConcluidos") { base.listarApagadosNaoConcluidos(userId) }

    override suspend fun listarComErro(userId: String, erro: String): List<DiaSoftex> =
        contando("listarComErro") { base.listarComErro(userId, erro) }

    override fun observar(id: UUID, userId: String): Flow<DiaSoftex?> {
        chamadas += "observar"
        return base.observar(id, userId)
    }

    override suspend fun buscarPorBackendId(backendId: Long, userId: String): DiaSoftex? =
        contando("buscarPorBackendId") { base.buscarPorBackendId(backendId, userId) }

    override suspend fun listarPorClientId(clientId: String, userId: String): List<DiaSoftex> =
        contando("listarPorClientId") { base.listarPorClientId(clientId, userId) }

    override suspend fun listarPorBackendIds(backendIds: Collection<Long>, userId: String): List<DiaSoftex> =
        contando("listarPorBackendIds") { base.listarPorBackendIds(backendIds, userId) }

    override suspend fun listarPorClientIds(clientIds: Collection<String>, userId: String): List<DiaSoftex> =
        contando("listarPorClientIds") { base.listarPorClientIds(clientIds, userId) }

    override suspend fun apagarMortos(userId: String, limite: Instant): Int =
        contando("apagarMortos") { base.apagarMortos(userId, limite) }

    override suspend fun listarPorBackendIdsTrecho(backendIds: List<Long>, userId: String): List<DiaSoftex> =
        throw UnsupportedOperationException()

    override suspend fun listarPorClientIdsTrecho(clientIds: List<String>, userId: String): List<DiaSoftex> =
        throw UnsupportedOperationException()

    override suspend fun viagemEhDoUsuario(cicloId: UUID, userId: String): Boolean =
        throw UnsupportedOperationException()

    override suspend fun inserirLinha(dia: DiaSoftex) = throw UnsupportedOperationException()

    override suspend fun atualizarLinha(dia: DiaSoftex): Int = throw UnsupportedOperationException()
}

internal class GastoDaoContador(private val base: GastoDao) : GastoDao() {
    val chamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val totalChamadas: Int get() = chamadas.size

    fun zerar() = chamadas.clear()

    private suspend fun <T> contando(nome: String, bloco: suspend () -> T): T {
        chamadas += nome
        return bloco()
    }

    override suspend fun buscar(id: UUID, userId: String): GastosDia? = contando("buscar") { base.buscar(id, userId) }

    override suspend fun listarDoDia(diaId: UUID, userId: String): List<GastosDia> =
        contando("listarDoDia") { base.listarDoDia(diaId, userId) }

    override suspend fun listarDaViagem(cicloId: UUID, userId: String): List<GastosDia> =
        contando("listarDaViagem") { base.listarDaViagem(cicloId, userId) }

    /**
     * Roda logo depois do `inserir`/`atualizar` de verdade, ainda dentro da
     * transação: o teste cancela aqui o `Job` de quem chamou (a tela fechando).
     */
    @Volatile var depoisDeGravar: (() -> Unit)? = null

    /** Lançado no lugar do `inserir`/`atualizar` (a transação que falha de verdade). */
    @Volatile var falhaAoGravar: Throwable? = null

    private suspend fun gravando(nome: String, bloco: suspend () -> Boolean): Boolean = contando(nome) {
        falhaAoGravar?.let { throw it }
        bloco().also { depoisDeGravar?.invoke() }
    }

    override suspend fun inserir(gasto: GastosDia, userId: String): Boolean = gravando("inserir") { base.inserir(gasto, userId) }

    override suspend fun atualizar(gasto: GastosDia, userId: String): Boolean =
        gravando("atualizar") { base.atualizar(gasto, userId) }

    override suspend fun apagar(id: UUID, userId: String): Int = contando("apagar") { base.apagar(id, userId) }

    override suspend fun listarParaEnviar(userId: String): List<GastoParaEnviar> =
        contando("listarParaEnviar") { base.listarParaEnviar(userId) }

    override suspend fun listarComprovantesParaEnviar(userId: String): List<GastoParaEnviar> =
        contando("listarComprovantesParaEnviar") { base.listarComprovantesParaEnviar(userId) }

    override suspend fun listarApagadosParaEnviar(userId: String): List<GastoParaEnviar> =
        contando("listarApagadosParaEnviar") { base.listarApagadosParaEnviar(userId) }

    override suspend fun listarApagadosNaoConcluidos(userId: String): List<UUID> =
        contando("listarApagadosNaoConcluidos") { base.listarApagadosNaoConcluidos(userId) }

    override suspend fun listarComErro(userId: String, erro: String): List<GastosDia> =
        contando("listarComErro") { base.listarComErro(userId, erro) }

    override fun observar(id: UUID, userId: String): Flow<GastosDia?> {
        chamadas += "observar"
        return base.observar(id, userId)
    }

    override suspend fun listarCriadosDepois(userId: String, limite: Instant): List<GastoComErroDaViagem> =
        contando("listarCriadosDepois") { base.listarCriadosDepois(userId, limite) }

    override suspend fun listarPorBackendId(backendId: Long, userId: String): List<GastosDia> =
        contando("listarPorBackendId") { base.listarPorBackendId(backendId, userId) }

    override suspend fun listarPorClientId(clientId: String, diaId: UUID, userId: String): List<GastosDia> =
        contando("listarPorClientId") { base.listarPorClientId(clientId, diaId, userId) }

    override suspend fun listarPorBackendIds(backendIds: Collection<Long>, userId: String): List<GastosDia> =
        contando("listarPorBackendIds") { base.listarPorBackendIds(backendIds, userId) }

    override suspend fun listarPorClientIds(clientIds: Collection<String>, userId: String): List<GastosDia> =
        contando("listarPorClientIds") { base.listarPorClientIds(clientIds, userId) }

    override suspend fun listarDosDias(diaIds: Collection<UUID>, userId: String): List<GastosDia> =
        contando("listarDosDias") { base.listarDosDias(diaIds, userId) }

    override suspend fun listarPonteirosDeComprovante(userId: String): List<ComprovanteCifrado> =
        contando("listarPonteirosDeComprovante") { base.listarPonteirosDeComprovante(userId) }

    override suspend fun apagarMortos(userId: String, limite: Instant): Int =
        contando("apagarMortos") { base.apagarMortos(userId, limite) }

    override suspend fun listarPorBackendIdsTrecho(backendIds: List<Long>, userId: String): List<GastosDia> =
        throw UnsupportedOperationException()

    override suspend fun listarPorClientIdsTrecho(clientIds: List<String>, userId: String): List<GastosDia> =
        throw UnsupportedOperationException()

    override suspend fun listarDosDiasTrecho(diaIds: List<UUID>, userId: String): List<GastosDia> =
        throw UnsupportedOperationException()

    override suspend fun diaEhDoUsuario(diaId: UUID, userId: String): Boolean =
        throw UnsupportedOperationException()

    override suspend fun inserirLinha(gasto: GastosDia) = throw UnsupportedOperationException()

    override suspend fun atualizarLinha(gasto: GastosDia): Int = throw UnsupportedOperationException()
}
