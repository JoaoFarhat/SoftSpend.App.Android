package br.com.softspend.app.network

import br.com.softspend.app.models.CicloCreateRequest
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.CicloUpdateRequest
import br.com.softspend.app.models.DiaLoteRequest
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastoCreateRequest
import br.com.softspend.app.models.GastoUpdateRequest
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.MembroResponse
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Servidor falso para testar o `SyncEngine` sem rede (o `FakeSyncAPI.swift`
 * dos testes do iOS).
 *
 * - Guarda viagens, dias e gastos em memória, com ids sequenciais e
 *   deduplicação por `client_id` (como o servidor).
 * - [segurar] devolve um [Portao]: a chamada àquele endpoint fica parada num
 *   [CompletableDeferred] até [Portao.liberar]. Dá para esperar a chamada
 *   chegar ([Portao.aguardarChegada]), mexer no banco "durante" a requisição
 *   e só então liberar.
 * - [falhar] faz o endpoint lançar erro (depois do portão, se houver) até
 *   [pararDeFalhar].
 * - [chamadas] registra cada chamada, na ordem.
 *
 * Não tem `PUT /ciclos/{id}/dias/lote` porque o [SyncApi] não tem: nenhum
 * cenário consegue chamá-lo (docs/sync-android.md §8.4, teste novo).
 */
class FakeSyncApi : SyncApi {

    enum class Endpoint {
        POST_CICLO, PUT_CICLO, DELETE_CICLO,
        POST_DIAS_LOTE, DELETE_DIA,
        POST_GASTO, PUT_GASTO, DELETE_GASTO,
        UPLOAD_COMPROVANTE, DELETE_COMPROVANTE,
        GET_CICLO,
    }

    /** Um `uploadComprovante` recebido: o gasto, os bytes e o mime (para conferir o que subiu). */
    class UploadRecebido(val gastoId: Long, val bytes: ByteArray, val mime: String) {
        override fun toString() = "UploadRecebido($gastoId, ${bytes.size} bytes, $mime)"
    }

    data class CicloRemoto(
        val id: Long,
        val clientId: String?,
        val titulo: String,
        val valorTotal: BigDecimal,
        val diaria: BigDecimal,
        val periodo: String,
        val moeda: String = "BRL",
        /** O `papel` da conta do teste; `null` = servidor antigo, sem o campo (vale "dono"). */
        val papel: String? = null,
        /** Os `membros`; `null` = o servidor não manda a lista. */
        val membros: List<MembroResponse>? = null,
        /** O `criado_em` que o servidor guarda (o do `POST`); `null` = servidor antigo, sem o campo. */
        val criadoEm: Instant? = null,
    )

    /** [dataLocal] é o `data_local` recebido: o servidor o grava e devolve. */
    data class DiaRemoto(
        val id: Long,
        val clientId: String?,
        val cicloId: Long,
        val data: Instant,
        val dataLocal: String?,
        val saldo: BigDecimal,
    )

    /**
     * Os campos de moeda seguem o servidor: o PUT grava o que vier, inclusive
     * `null`. O [pagoPor] segue o `docs/quem-pagou.md`: o POST repetido não
     * troca a marca, e o PUT sem a chave `pago_por` no corpo a mantém.
     */
    data class GastoRemoto(
        val id: Long,
        val clientId: String?,
        val diaId: Long,
        val titulo: String,
        val valor: BigDecimal,
        val categoria: String,
        val moedaOriginal: String? = null,
        val valorOriginal: BigDecimal? = null,
        val cotacao: BigDecimal? = null,
        val pagoPor: String? = null,
        /** A conta que lançou (`lancado_por`); `null` = gasto antigo, vale como do dono. */
        val lancadoPor: String? = null,
        /** O `criado_em` que o servidor guarda (o do `POST`); `null` = servidor antigo, sem o campo. */
        val criadoEm: Instant? = null,
    )

    /** Os corpos JSON dos `putGasto`, como o NetworkManager os mandaria (para conferir a chave `pago_por`). */
    val corposPutGasto: List<kotlinx.serialization.json.JsonObject>
        get() = pedidosGasto.filterIsInstance<PedidoDeGasto.Editar>().map { corpoDoPut(it.pedido) }

    /** Troca a marca no servidor, como outro aparelho faria. */
    fun marcarNoServidor(gastoId: Long, pagoPor: String?) {
        synchronized(trava) {
            val i = _gastos.indexOfFirst { it.id == gastoId }
            check(i >= 0) { "gasto $gastoId não está no servidor" }
            _gastos[i] = _gastos[i].copy(pagoPor = pagoPor)
        }
    }

    /** Um pedido de gasto recebido (POST ou PUT), para conferir o que subiu. */
    sealed interface PedidoDeGasto {
        data class Criar(val pedido: GastoCreateRequest) : PedidoDeGasto
        data class Editar(val gastoId: Long, val pedido: GastoUpdateRequest) : PedidoDeGasto
    }

    private val trava = Any()
    private val _chamadas = mutableListOf<Endpoint>()
    private val _lotesDias = mutableListOf<List<DiaLoteRequest>>()
    private val _pedidosGasto = mutableListOf<PedidoDeGasto>()
    private val _ciclos = mutableListOf<CicloRemoto>()
    private val _dias = mutableListOf<DiaRemoto>()
    private val _gastos = mutableListOf<GastoRemoto>()
    private var proximoId = 1L
    private val portoes = mutableMapOf<Endpoint, Portao>()
    private val falhas = mutableMapOf<Endpoint, Exception>()
    private val respostasPerdidas = mutableSetOf<Endpoint>()
    private val omitidosDaResposta = mutableSetOf<String>()
    private val _uploads = mutableListOf<UploadRecebido>()
    private val comprovantes = mutableMapOf<Long, String>()

    /** Os `uploadComprovante` que chegaram (inclusive os que falharam ou ficaram no portão). */
    val uploads: List<UploadRecebido> get() = synchronized(trava) { _uploads.toList() }

    /** A `comprovante_url` que o servidor guarda de cada gasto. */
    fun comprovanteUrl(gastoId: Long): String? = synchronized(trava) { comprovantes[gastoId] }

    // region Leitura do estado (para os testes)

    val chamadas: List<Endpoint> get() = synchronized(trava) { _chamadas.toList() }

    /** O que cada `postDiasLote` recebeu, na ordem (inclusive os que falharam ou ficaram no portão). */
    val lotesDias: List<List<DiaLoteRequest>> get() = synchronized(trava) { _lotesDias.toList() }

    /** O que cada `postGasto`/`putGasto` recebeu, na ordem (inclusive os que falharam ou ficaram no portão). */
    val pedidosGasto: List<PedidoDeGasto> get() = synchronized(trava) { _pedidosGasto.toList() }
    val ciclos: List<CicloRemoto> get() = synchronized(trava) { _ciclos.toList() }
    val dias: List<DiaRemoto> get() = synchronized(trava) { _dias.toList() }
    val gastos: List<GastoRemoto> get() = synchronized(trava) { _gastos.toList() }

    // endregion

    // region Controle

    /** A próxima (e as seguintes) chamada a [endpoint] espera o portão abrir. */
    fun segurar(endpoint: Endpoint): Portao = Portao().also { synchronized(trava) { portoes[endpoint] = it } }

    fun falhar(endpoint: Endpoint, erro: Exception = erroSimulado()) {
        synchronized(trava) { falhas[endpoint] = erro }
    }

    fun pararDeFalhar(endpoint: Endpoint) {
        synchronized(trava) { falhas.remove(endpoint) }
    }

    /**
     * A próxima chamada a [endpoint] é **processada** (o item fica no
     * servidor) e depois lança [respostaPerdida], como um timeout com o pedido
     * já atendido. Vale uma vez. Para `POST_CICLO`, `POST_DIAS_LOTE` e `POST_GASTO`.
     */
    fun perderResposta(endpoint: Endpoint) {
        synchronized(trava) { respostasPerdidas += endpoint }
    }

    /** O `postCiclo` processa (a viagem fica no servidor) mas responde sem `id`. */
    @Volatile var responderViagemSemId = false

    /** Esquece as chamadas registradas: o teste confere só o que o sync em teste fez. */
    fun limparChamadas() {
        synchronized(trava) {
            _chamadas.clear()
            _lotesDias.clear()
            _pedidosGasto.clear()
        }
    }

    // region Viagem compartilhada

    private val semAcesso = mutableSetOf<Long>()

    /** A conta que lança agora: vai no `lancado_por` do gasto criado pelo `postGasto`. */
    @Volatile var contaQueLanca: String? = null

    /**
     * A conta do teste deixou de participar da viagem [cicloId] (o dono a
     * tirou): toda rota da viagem, dos dias e dos gastos dela devolve 404 da API.
     */
    fun tirarAcesso(cicloId: Long) {
        synchronized(trava) { semAcesso += cicloId }
    }

    /** Uma viagem que já está no servidor (de outra conta, quando [papel] é "convidado"). */
    fun semearViagem(
        titulo: String = "Lisboa",
        valorTotal: BigDecimal = BigDecimal("300"),
        diaria: BigDecimal = BigDecimal("100"),
        periodo: String = "01/09 - 03/09",
        papel: String? = null,
        membros: List<MembroResponse>? = null,
        criadoEm: Instant? = null,
    ): CicloRemoto = synchronized(trava) {
        CicloRemoto(
            novoId(), "remoto-${proximoId}", titulo, valorTotal, diaria, periodo,
            papel = papel, membros = membros, criadoEm = criadoEm,
        ).also { _ciclos += it }
    }

    fun semearDia(cicloId: Long, data: LocalDate, saldo: BigDecimal = BigDecimal("100")): DiaRemoto = synchronized(trava) {
        DiaRemoto(novoId(), "dia-remoto-${proximoId}", cicloId, data.atStartOfDay(ZoneOffset.UTC).toInstant(), data.toString(), saldo)
            .also { _dias += it }
    }

    fun semearGasto(
        diaId: Long,
        valor: BigDecimal,
        titulo: String,
        lancadoPor: String? = null,
        categoria: String = "ALIMENTACAO",
        criadoEm: Instant? = null,
    ): GastoRemoto = synchronized(trava) {
        GastoRemoto(
            novoId(), "gasto-remoto-${proximoId}", diaId, titulo, valor, categoria,
            lancadoPor = lancadoPor, criadoEm = criadoEm,
        ).also { _gastos += it }
    }

    /** Troca o `criado_em` do gasto no servidor (o gasto lançado antes da leitura). */
    fun mudarCriadoEmNoServidor(gastoId: Long, criadoEm: Instant?) {
        synchronized(trava) {
            val i = _gastos.indexOfFirst { it.id == gastoId }
            check(i >= 0) { "gasto $gastoId não está no servidor" }
            _gastos[i] = _gastos[i].copy(criadoEm = criadoEm)
        }
    }

    /** 404 da API para a viagem de que a conta saiu. Chamar com a trava. */
    private fun exigirAcesso(cicloId: Long?) {
        if (cicloId != null && cicloId in semAcesso) throw naoEncontrado()
    }

    /** O 403 do servidor quando o convidado pede o que só o dono faz. Chamar com a trava. */
    private fun exigirDono(cicloId: Long) {
        exigirAcesso(cicloId)
        if (_ciclos.firstOrNull { it.id == cicloId }?.papel == "convidado") throw soODono()
    }

    private fun cicloDoDia(diaId: Long): Long? = _dias.firstOrNull { it.id == diaId }?.cicloId

    private fun cicloDoGasto(gastoId: Long): Long? = _gastos.firstOrNull { it.id == gastoId }?.let { cicloDoDia(it.diaId) }

    /** O que o `getCiclo` devolve (sem os dias: o repositório os lê pelo `getDias`). */
    override suspend fun getCiclo(cicloId: Long): CicloResponse {
        entrar(Endpoint.GET_CICLO)
        return synchronized(trava) {
            exigirAcesso(cicloId)
            respostaCiclo(_ciclos.firstOrNull { it.id == cicloId } ?: throw naoEncontrado())
        }
    }

    /** A viagem está fora do alcance da conta (para a `ListasDoServidorFalso`). */
    fun semAcessoA(cicloId: Long): Boolean = synchronized(trava) { cicloId in semAcesso }

    // endregion

    /** O `postDiasLote` processa o dia com este `client_id` mas não o devolve na resposta. */
    fun omitirDaResposta(clientId: String) {
        synchronized(trava) { omitidosDaResposta += clientId }
    }

    /**
     * Reescreve a resposta do `postDiasLote`, depois de processar o pedido:
     * recebe o que seria devolvido e todos os dias da viagem no servidor
     * (para o teste devolver outros dias, em outra ordem). `null`: a resposta normal.
     */
    @Volatile var reescreverRespostaDosDias: ReescritaDosDias? = null

    // endregion

    // region Infra

    /** Registra a chamada, espera o portão (se houver) e lança a falha (se houver). */
    private suspend fun entrar(endpoint: Endpoint) {
        val portao = synchronized(trava) {
            _chamadas += endpoint
            portoes[endpoint]
        }
        portao?.esperar()
        synchronized(trava) { falhas[endpoint] }?.let { throw it }
    }

    /** Depois de processar: lança se a resposta desta chamada deve se perder. */
    private fun <T> entregar(resposta: T, endpoint: Endpoint): T {
        val perdeu = synchronized(trava) { respostasPerdidas.remove(endpoint) }
        if (perdeu) throw respostaPerdida()
        return resposta
    }

    private fun novoId(): Long = proximoId++

    /** O corpo do PUT pelo mesmo serializador do NetworkManager. */
    private fun corpoDoPut(pedido: GastoUpdateRequest): kotlinx.serialization.json.JsonObject =
        jsonDaAPI.parseToJsonElement(jsonDaAPI.encodeToString(GastoUpdateRequest.serializadorDaAPI, pedido)).jsonObject

    private fun respostaCiclo(c: CicloRemoto): CicloResponse {
        val idsDias = _dias.filter { it.cicloId == c.id }.map { it.id }.toSet()
        val gastoTotal = _gastos.filter { it.diaId in idsDias }.fold(BigDecimal.ZERO) { total, g -> total + g.valor }
        return CicloResponse(
            id = c.id, clientId = c.clientId, valorTotal = c.valorTotal, gastoTotal = gastoTotal,
            periodo = c.periodo, diaria = c.diaria, titulo = c.titulo, moeda = c.moeda,
            papel = c.papel, membros = c.membros, criadoEm = c.criadoEm,
        )
    }

    private fun respostaDia(d: DiaRemoto) =
        DiaSoftexResponse(id = d.id, clientId = d.clientId, data = d.data, dataLocal = d.dataLocal, saldo = d.saldo)

    private fun respostaGasto(g: GastoRemoto) = GastosDiaResponse(
        id = g.id, clientId = g.clientId, diaId = g.diaId, valor = g.valor, titulo = g.titulo, categoria = g.categoria,
        comprovanteUrl = comprovantes[g.id],
        moedaOriginal = g.moedaOriginal, valorOriginal = g.valorOriginal, cotacao = g.cotacao,
        pagoPor = g.pagoPor,
        lancadoPor = g.lancadoPor,
        criadoEm = g.criadoEm,
    )

    /** Cria o dia se não existe um com o mesmo `client_id` na viagem. Chamar com a trava. */
    private fun criarOuAcharDia(pedido: DiaLoteRequest, ciclo: CicloRemoto): DiaRemoto {
        pedido.clientId?.let { clientId ->
            _dias.firstOrNull { it.cicloId == ciclo.id && it.clientId == clientId }?.let { return it }
        }
        val dia = DiaRemoto(novoId(), pedido.clientId, ciclo.id, pedido.data, pedido.dataLocal, ciclo.diaria)
        _dias += dia
        return dia
    }

    private fun removerDias(ids: Set<Long>) {
        _gastos.removeAll { it.diaId in ids }
        _dias.removeAll { it.id in ids }
    }

    // endregion

    // region SyncApi — viagens

    override suspend fun postCiclo(pedido: CicloCreateRequest): CicloResponse {
        entrar(Endpoint.POST_CICLO)
        val resposta = synchronized(trava) {
            val existente = pedido.clientId?.let { clientId -> _ciclos.firstOrNull { it.clientId == clientId } }
            if (existente != null) {
                respostaCiclo(existente)
            } else {
                val ciclo = CicloRemoto(
                    novoId(), pedido.clientId, pedido.titulo, pedido.valorTotal, pedido.diaria, pedido.periodo, pedido.moeda,
                    criadoEm = pedido.criadoEm,
                )
                _ciclos += ciclo
                respostaCiclo(ciclo)
            }
        }
        return entregar(if (responderViagemSemId) resposta.copy(id = null) else resposta, Endpoint.POST_CICLO)
    }

    override suspend fun putCiclo(cicloId: Long, pedido: CicloUpdateRequest): CicloResponse {
        entrar(Endpoint.PUT_CICLO)
        return synchronized(trava) {
            exigirDono(cicloId)
            val i = _ciclos.indexOfFirst { it.id == cicloId }
            if (i < 0) throw naoEncontrado()
            _ciclos[i] = _ciclos[i].copy(
                titulo = pedido.titulo, valorTotal = pedido.valorTotal, diaria = pedido.diaria, periodo = pedido.periodo,
                moeda = pedido.moeda,
            )
            respostaCiclo(_ciclos[i])
        }
    }

    override suspend fun deleteCiclo(cicloId: Long) {
        entrar(Endpoint.DELETE_CICLO)
        synchronized(trava) {
            exigirDono(cicloId)
            if (_ciclos.none { it.id == cicloId }) throw naoEncontrado()
            removerDias(_dias.filter { it.cicloId == cicloId }.map { it.id }.toSet())
            _ciclos.removeAll { it.id == cicloId }
        }
    }

    // endregion

    // region SyncApi — dias

    override suspend fun postDiasLote(cicloId: Long, dias: List<DiaLoteRequest>): List<DiaSoftexResponse> {
        synchronized(trava) { _lotesDias.add(dias) }
        entrar(Endpoint.POST_DIAS_LOTE)
        val resposta = synchronized(trava) {
            exigirDono(cicloId)
            val ciclo = _ciclos.firstOrNull { it.id == cicloId } ?: throw naoEncontrado()
            val normal = dias.map { respostaDia(criarOuAcharDia(it, ciclo)) }.filter { it.clientId !in omitidosDaResposta }
            val reescrita = reescreverRespostaDosDias
            if (reescrita == null) normal else reescrita(normal, _dias.filter { it.cicloId == cicloId }.map { respostaDia(it) })
        }
        return entregar(resposta, Endpoint.POST_DIAS_LOTE)
    }

    override suspend fun deleteDia(diaId: Long) {
        entrar(Endpoint.DELETE_DIA)
        synchronized(trava) {
            cicloDoDia(diaId)?.let { exigirDono(it) }
            if (_dias.none { it.id == diaId }) throw naoEncontrado()
            removerDias(setOf(diaId))
        }
    }

    // endregion

    // region SyncApi — gastos

    override suspend fun postGasto(pedido: GastoCreateRequest): GastosDiaResponse {
        synchronized(trava) { _pedidosGasto += PedidoDeGasto.Criar(pedido) }
        entrar(Endpoint.POST_GASTO)
        val resposta = synchronized(trava) {
            exigirAcesso(cicloDoDia(pedido.diaId))
            if (_dias.none { it.id == pedido.diaId }) throw naoEncontrado()
            val existente = pedido.clientId?.let { clientId ->
                _gastos.firstOrNull { it.diaId == pedido.diaId && it.clientId == clientId }
            }
            if (existente != null) {
                respostaGasto(existente)
            } else {
                val gasto = GastoRemoto(
                    novoId(), pedido.clientId, pedido.diaId, pedido.titulo, pedido.valor, pedido.categoria,
                    pedido.moedaOriginal, pedido.valorOriginal, pedido.cotacao, pedido.pagoPor, lancadoPor = contaQueLanca,
                    criadoEm = pedido.criadoEm,
                )
                _gastos += gasto
                respostaGasto(gasto)
            }
        }
        return entregar(resposta, Endpoint.POST_GASTO)
    }

    override suspend fun putGasto(gastoId: Long, pedido: GastoUpdateRequest): GastosDiaResponse {
        synchronized(trava) { _pedidosGasto += PedidoDeGasto.Editar(gastoId, pedido) }
        entrar(Endpoint.PUT_GASTO)
        // O servidor só troca a marca com a chave no corpo (com valor ou `null`).
        val chavePagoPor = corpoDoPut(pedido)["pago_por"]
        return synchronized(trava) {
            exigirAcesso(cicloDoGasto(gastoId))
            val i = _gastos.indexOfFirst { it.id == gastoId }
            if (i < 0) throw naoEncontrado()
            if (pedido.diaId != null && _dias.none { it.id == pedido.diaId }) throw naoEncontrado()
            _gastos[i] = _gastos[i].copy(
                titulo = pedido.titulo,
                valor = pedido.valor,
                categoria = pedido.categoria,
                diaId = pedido.diaId ?: _gastos[i].diaId,
                // O corpo real leva as três chaves sempre: `null` limpa no servidor.
                moedaOriginal = pedido.moedaOriginal,
                valorOriginal = pedido.valorOriginal,
                cotacao = pedido.cotacao,
                pagoPor = when (chavePagoPor) {
                    null -> _gastos[i].pagoPor
                    is kotlinx.serialization.json.JsonNull -> null
                    else -> chavePagoPor.jsonPrimitive.content
                },
            )
            respostaGasto(_gastos[i])
        }
    }

    override suspend fun deleteGasto(gastoId: Long) {
        entrar(Endpoint.DELETE_GASTO)
        synchronized(trava) {
            exigirAcesso(cicloDoGasto(gastoId))
            if (_gastos.none { it.id == gastoId }) throw naoEncontrado()
            _gastos.removeAll { it.id == gastoId }
            comprovantes.remove(gastoId)
        }
    }

    // endregion

    // region SyncApi — comprovante (fase 5a)

    override suspend fun uploadComprovante(gastoId: Long, bytes: ByteArray, mime: String): GastosDiaResponse {
        synchronized(trava) { _uploads += UploadRecebido(gastoId, bytes.copyOf(), mime) }
        entrar(Endpoint.UPLOAD_COMPROVANTE)
        return synchronized(trava) {
            val gasto = _gastos.firstOrNull { it.id == gastoId } ?: throw naoEncontrado()
            val extensao = if (mime == "application/pdf") "pdf" else "jpg"
            comprovantes[gastoId] = "https://softspend.com.br/comprovantes/$gastoId-${_uploads.size}.$extensao"
            respostaGasto(gasto)
        }
    }

    override suspend fun deleteComprovante(gastoId: Long): GastosDiaResponse {
        entrar(Endpoint.DELETE_COMPROVANTE)
        return synchronized(trava) {
            val gasto = _gastos.firstOrNull { it.id == gastoId } ?: throw naoEncontrado()
            comprovantes.remove(gastoId)
            respostaGasto(gasto)
        }
    }

    // endregion

    companion object {
        /** 500 comum. */
        fun erroSimulado() = APIError.ServerError("Falha simulada", "-", 500)

        /** 404 **da API** (com `request_id`): o item ou o pai foi apagado em outro aparelho. */
        fun naoEncontrado() = APIError.ServerError("Não encontrado", "req-teste", 404)

        /** 404 de rota inexistente (sem `request_id`): não pode descartar nada. */
        fun rotaInexistente() = APIError.ServerError("Erro no servidor", "-", 404)

        /** 429 do limite por minuto. */
        fun limitePorMinuto() = APIError.ServerError("Rate limit exceeded", "", 429)

        /** 403 de viagem nova sem assinatura. */
        fun semAssinatura() = APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "-", 403)

        /** 403 do convidado que pede o que só o dono faz (a `SO_O_DONO` do servidor). */
        fun soODono() = APIError.ServerError("Só quem criou a viagem pode fazer isso", "req-teste", 403)

        /** O erro de quando a resposta "se perde" ([perderResposta]). */
        fun respostaPerdida() = SocketTimeoutException("timeout")
    }
}

/** (resposta normal, todos os dias da viagem no servidor) → o que o `postDiasLote` devolve. */
typealias ReescritaDosDias = (List<DiaSoftexResponse>, List<DiaSoftexResponse>) -> List<DiaSoftexResponse>

/** Segura uma chamada da [FakeSyncApi] até o teste liberar. */
class Portao {
    private val chegou = CompletableDeferred<Unit>()
    private val liberado = CompletableDeferred<Unit>()

    val jaChegou: Boolean get() = chegou.isCompleted

    /** Chamado pela API falsa: avisa que a requisição chegou e espera a liberação. */
    suspend fun esperar() {
        chegou.complete(Unit)
        liberado.await()
    }

    /** Chamado pelo teste: volta quando a requisição já está "no servidor". */
    suspend fun aguardarChegada() = chegou.await()

    /**
     * Espera a chamada chegar ou a [tarefa] (o `sync`) terminar sem ela:
     * devolve `false` no segundo caso, e o teste que falha não fica travado.
     */
    suspend fun chegouAntes(tarefa: Deferred<*>): Boolean = select {
        chegou.onAwait { true }
        tarefa.onAwait { false }
    }

    /** Deixa passar a chamada parada e as próximas. */
    fun liberar() {
        liberado.complete(Unit)
    }
}
