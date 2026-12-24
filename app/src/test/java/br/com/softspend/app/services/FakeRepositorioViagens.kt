package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.EstadoDaLeitura
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastoComViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import br.com.softspend.app.models.proximaViagemDoPainel
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

// O `FakeRepositorioViagens` em memória dos testes de ViewModel
// (docs/telas-android.md §9): emite a lista de viagens da mão do teste e
// conta as chamadas de leitura; `erro` faz a próxima escrita falhar.
internal class FakeRepositorioViagens : Repositorio {
    val viagens = MutableStateFlow<List<Viagem>>(emptyList())
    private val leitura = MutableStateFlow(EstadoDaLeitura(carregando = false, temMaisPaginas = true))
    override val estadoDaLeitura get() = leitura

    var chamadasAtualizar = 0
    var chamadasAtualizarForcado = 0
    var chamadasCarregarMais = 0
    val viagensAbertas = mutableListOf<UUID>()
    var erroNaProximaEscrita: Exception? = null

    /** Com valor, a próxima leitura de [observarViagens] falha com ele (uma vez só). */
    var erroNaLeitura: Exception? = null
    var chamadasObservarViagens = 0

    override fun observarViagens(): Flow<List<Viagem>> {
        chamadasObservarViagens++
        val erro = erroNaLeitura ?: return viagens
        erroNaLeitura = null
        return flow<List<Viagem>> { throw erro }
    }
    override fun observarViagem(cicloId: UUID): Flow<Viagem?> =
        viagens.map { lista -> lista.firstOrNull { it.id == cicloId } }
    override fun observarViagemDoInicio(hoje: Flow<LocalDate>): Flow<Viagem?> =
        // O fuso só entra no ano do `periodo` de viagem sem dias; o do teste é o da máquina.
        combine(viagens, hoje) { lista, h -> cicloDoInicio(lista, h, fusoDoCelular()) }
    override fun observarViagensDoPainel(hoje: Flow<LocalDate>): Flow<ViagensDoPainel> =
        combine(viagens, hoje) { lista, h ->
            val atual = cicloDoInicio(lista, h, fusoDoCelular())
            ViagensDoPainel(atual, proximaViagemDoPainel(lista, atual, fusoDoCelular()))
        }
    override fun observarGasto(gastoId: UUID): Flow<GastoComViagem?> =
        viagens.map { lista ->
            lista.firstNotNullOfOrNull { v ->
                v.dias.firstNotNullOfOrNull { d -> d.gastos.firstOrNull { it.id == gastoId }?.let { GastoComViagem(it, d, v) } }
            }
        }

    var chamadasDestinoNoDia = 0
    override suspend fun destinoNoDia(data: LocalDate, fuso: ZoneId): ViagemDoDia.Destino? {
        chamadasDestinoNoDia++
        erroNaLeitura?.let { erroNaLeitura = null; throw it }
        return ViagemDoDia.viagemEDia(data, viagens.value, fuso)
    }

    override suspend fun gastosCriadosDepois(limite: Instant): List<Gasto> =
        viagens.value.flatMap { it.dias }.flatMap { it.gastos }.filter { it.criadoEm.isAfter(limite) }

    var erroNaProximaAtualizacao: Exception? = null

    /**
     * Com valor, `atualizar` e `abrirViagem` anotam que começaram e param nele
     * até o teste completar: mede se as duas leituras correm juntas.
     */
    var portaoDaLeitura: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** "atualizar"/"abrirViagem", na ordem em que começaram e em que terminaram. */
    val leiturasIniciadas = mutableListOf<String>()
    val leiturasTerminadas = mutableListOf<String>()

    override suspend fun atualizar(forcar: Boolean) {
        chamadasAtualizar++
        if (forcar) chamadasAtualizarForcado++
        leiturasIniciadas += "atualizar"
        portaoDaLeitura?.await()
        leiturasTerminadas += "atualizar"
        erroNaProximaAtualizacao?.let { erroNaProximaAtualizacao = null; throw it }
    }
    override suspend fun carregarMaisViagens() { chamadasCarregarMais++ }

    /** Com valor, a próxima `abrirViagem` falha com ele (o `ErroLeituraDaViagem` de "sem dias locais"). */
    var erroNaAbertura: Exception? = null
    override suspend fun abrirViagem(cicloId: UUID) {
        leiturasIniciadas += "abrirViagem"
        portaoDaLeitura?.await()
        leiturasTerminadas += "abrirViagem"
        erroNaAbertura?.let { erroNaAbertura = null; throw it }
        viagensAbertas += cicloId
    }

    /** Uma chamada de `criarViagem`/`editarViagem` que chegou a gravar (`cicloId` nulo = criar). */
    data class ViagemGravada(
        val cicloId: UUID?,
        val destino: String,
        val ida: LocalDate,
        val volta: LocalDate,
        val total: BigDecimal,
        /** A moeda pedida; `null` = editar sem mexer na moeda. */
        val moeda: String? = "BRL",
    )
    val viagensGravadas = mutableListOf<ViagemGravada>()

    override suspend fun criarViagem(destino: String, ida: LocalDate, volta: LocalDate, total: BigDecimal, moeda: String) {
        falharSePreciso()
        viagensGravadas += ViagemGravada(null, destino, ida, volta, total, moeda)
    }
    override suspend fun editarViagem(
        cicloId: UUID,
        destino: String,
        ida: LocalDate,
        volta: LocalDate,
        total: BigDecimal,
        moeda: String?,
    ) {
        falharSePreciso()
        viagensGravadas += ViagemGravada(cicloId, destino, ida, volta, total, moeda)
    }
    override suspend fun apagarViagem(cicloId: UUID) {
        falharSePreciso()
        viagens.value = viagens.value.filter { it.id != cicloId }
    }
    /** Uma chamada de `criarGasto`/`editarGasto` que chegou a gravar (`gastoId` nulo = criar). */
    data class GastoGravado(
        val gastoId: UUID?,
        val diaId: UUID,
        val titulo: String,
        val valor: BigDecimal,
        val categoria: Categoria,
        /** O `recebidaEm` da fila "sem viagem" (fase 5e); `null` no lançamento comum. */
        val criadoEm: Instant? = null,
    )
    val gastosGravados = mutableListOf<GastoGravado>()
    val gastosApagados = mutableListOf<UUID>()

    /** A moeda de cada gasto gravado, na mesma ordem de [gastosGravados] (criar: `Reais` ou `Definir`). */
    val moedasGravadas = mutableListOf<br.com.softspend.app.models.MoedaDoGasto>()

    /** A marca de "quem pagou" de cada `criarGasto`/`editarGasto`, na ordem. */
    val marcasGravadas = mutableListOf<br.com.softspend.app.models.MarcaQuemPagou>()

    /** Com valor, a próxima escrita de gasto espera ele completar (para testar o "salvando"/"apagando"). */
    var segurarEscrita: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override suspend fun criarGasto(
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        comprovante: ComprovanteParaGravar?,
        criadoEm: Instant?,
        moedaOriginal: String?,
        valorOriginal: BigDecimal?,
        cotacao: BigDecimal?,
        quemPagou: br.com.softspend.app.models.MarcaQuemPagou,
    ) {
        segurarEscrita?.await()
        falharSePreciso()
        gastosGravados += GastoGravado(null, diaId, titulo, valor, categoria, criadoEm)
        marcasGravadas += quemPagou
        moedasGravadas += if (moedaOriginal != null && valorOriginal != null && cotacao != null) {
            br.com.softspend.app.models.MoedaDoGasto.Definir(moedaOriginal, valorOriginal, cotacao)
        } else {
            br.com.softspend.app.models.MoedaDoGasto.Reais
        }
        if (comprovante != null) comprovantesAnexados += gastosGravados.size.toString() to comprovante.mime
        if (refletirGastosCriados) {
            val novo = gastoDeTeste(titulo = titulo, valor = valor, diaId = diaId)
            viagens.value = viagens.value.map { v ->
                v.copy(dias = v.dias.map { d -> if (d.id == diaId) d.copy(gastos = d.gastos + novo) else d })
            }
        }
    }

    /** Com `true`, o gasto criado aparece na viagem emitida (como o banco de verdade faria). */
    var refletirGastosCriados = false

    /** Notas anexadas (id do gasto ou a posição do gasto criado, mime) e removidas. */
    val comprovantesAnexados = mutableListOf<Pair<String, String>>()
    val comprovantesRemovidos = mutableListOf<UUID>()

    /** O que [lerComprovante] devolve (a fase 5c troca). */
    var leituraDoComprovante: ResultadoLeitura? = null

    /** Com valor, o próximo `anexarComprovante` falha com ele (a edição já gravou: `FalhaComprovante`). */
    var erroAoAnexar: Exception? = null

    override suspend fun anexarComprovante(gastoId: UUID, bytes: ByteArray, mime: String) {
        erroAoAnexar?.let { erroAoAnexar = null; throw it }
        falharSePreciso()
        comprovantesAnexados += gastoId.toString() to mime
    }

    override suspend fun removerComprovante(gastoId: UUID) {
        falharSePreciso()
        comprovantesRemovidos += gastoId
    }

    override suspend fun lerComprovante(gastoId: UUID): ResultadoLeitura? = leituraDoComprovante

    /** O selo do Open Finance aplicado por `backendId` (o último ganha), como o `GastosDia` do iOS guardaria. */
    data class SeloOpenFinance(val status: String, val matchBackendId: Long?, val confirmado: Boolean)
    val selosOpenFinance = mutableMapOf<Long, SeloOpenFinance>()

    /** `backendId`s que existem "no aparelho" (o teste põe os dos gastos já lançados). */
    val backendIdsLocais = mutableSetOf<Long>()

    /** Com valor, toda gravação local do selo falha. */
    var erroAoAplicarSelo: Exception? = null

    override suspend fun aplicarOpenFinanceStatus(
        gastoBackendId: Long,
        status: String?,
        match: br.com.softspend.app.models.ExpenseTransactionMatchResponse?,
    ): Boolean {
        erroAoAplicarSelo?.let { throw it }
        val existe = gastoBackendId in backendIdsLocais ||
            viagens.value.any { v -> v.dias.any { d -> d.gastos.any { it.backendId == gastoBackendId } } }
        if (!existe) return false
        selosOpenFinance[gastoBackendId] = SeloOpenFinance(
            status = status ?: br.com.softspend.app.models.GastosDia.OPEN_FINANCE_STATUS_PADRAO,
            matchBackendId = match?.id,
            confirmado = match?.confirmedByUser ?: false,
        )
        return true
    }
    override suspend fun editarGasto(
        gastoId: UUID,
        diaId: UUID,
        titulo: String,
        valor: BigDecimal,
        categoria: Categoria,
        moeda: br.com.softspend.app.models.MoedaDoGasto,
        quemPagou: br.com.softspend.app.models.MarcaQuemPagou,
    ) {
        segurarEscrita?.await()
        falharSePreciso()
        gastosGravados += GastoGravado(gastoId, diaId, titulo, valor, categoria)
        moedasGravadas += moeda
        marcasGravadas += quemPagou
    }
    override suspend fun apagarGasto(gastoId: UUID) {
        segurarEscrita?.await()
        falharSePreciso()
        gastosApagados += gastoId
        viagens.value = viagens.value.map { v ->
            v.copy(dias = v.dias.map { d -> d.copy(gastos = d.gastos.filter { it.id != gastoId }) })
        }
    }
    /** Gastos em que a tela pediu "Tentar de novo", na ordem. */
    val gastosTentadosDeNovo = mutableListOf<UUID>()
    override suspend fun tentarDeNovoGasto(gastoId: UUID) {
        segurarEscrita?.await()
        falharSePreciso()
        gastosTentadosDeNovo += gastoId
        viagens.value = viagens.value.map { v ->
            v.copy(
                dias = v.dias.map { d ->
                    d.copy(
                        gastos = d.gastos.map {
                            if (it.id == gastoId) it.copy(syncStatus = SyncStatus.PENDING, syncError = null) else it
                        },
                    )
                },
            )
        }
    }
    /** Alterações não enviadas por viagem (o Fechar viagem lê); o teste troca para simular o sync. */
    var alteracoesNaoEnviadas: (UUID) -> Int = { 0 }
    override suspend fun contarAlteracoesDaViagem(cicloId: UUID): Int = alteracoesNaoEnviadas(cicloId)

    private fun falharSePreciso() {
        erroNaProximaEscrita?.let { erroNaProximaEscrita = null; throw it }
    }
}

// Fábricas de domínio dos testes (datas de calendário, BigDecimal).

internal fun viagemDeTeste(
    titulo: String = "Cuiabá, MT",
    ida: LocalDate,
    volta: LocalDate,
    total: BigDecimal = BigDecimal("2700"),
    diaria: BigDecimal = BigDecimal("450"),
    criadoEm: Instant = Instant.parse("2026-01-01T12:00:00Z"),
    papel: String = PapelNaViagem.DONO,
): Viagem {
    val dias = generateSequence(ida) { it.plusDays(1) }
        .takeWhile { !it.isAfter(volta) }
        .map { data -> br.com.softspend.app.models.Dia(id = UUID.randomUUID(), backendId = null, data = data, saldo = diaria, gastos = emptyList()) }
        .toList()
    return Viagem(
        id = UUID.randomUUID(), backendId = null, titulo = titulo, valorTotal = total,
        gastoTotal = BigDecimal.ZERO, diaria = diaria, periodo = "", criadoEm = criadoEm,
        syncStatus = SyncStatus.SYNCED, syncError = null, podeTerSidoCriadoNoServidor = false, dias = dias,
        papel = papel,
    )
}

internal fun gastoDeTeste(
    titulo: String = "Padaria",
    valor: BigDecimal = BigDecimal("30"),
    diaId: UUID,
    criadoEm: Instant = Instant.parse("2026-07-21T16:42:00Z"),
    comComprovante: Boolean = true,
    comprovantePdf: Boolean = false,
    comprovanteUrl: String? = null,
    syncStatus: SyncStatus = SyncStatus.SYNCED,
    categoria: Categoria = Categoria.ALIMENTACAO,
    moedaOriginal: String? = null,
) = br.com.softspend.app.models.Gasto(
    id = UUID.randomUUID(), backendId = null, diaId = diaId, titulo = titulo, valor = valor,
    categoria = categoria, criadoEm = criadoEm, syncStatus = syncStatus, syncError = null,
    comprovanteAnexado = comComprovante, syncErrorDaViagem = null,
    comprovantePdf = comprovantePdf, comprovanteUrl = comprovanteUrl,
    moedaOriginal = moedaOriginal,
)
