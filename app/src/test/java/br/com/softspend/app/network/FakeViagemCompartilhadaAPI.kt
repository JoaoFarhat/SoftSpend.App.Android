package br.com.softspend.app.network

import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.ConviteResponse
import br.com.softspend.app.models.MembroResponse
import java.time.Instant
import java.util.Collections

/**
 * As rotas do convite falsas (`ViagemCompartilhadaAPI`): devolve os códigos
 * de [codigos] em ordem, a viagem de [viagemDoConvite] no aceitar, e lança a
 * falha marcada em [falhas] (por rota).
 */
class FakeViagemCompartilhadaAPI : ViagemCompartilhadaAPI {
    enum class Rota { GERAR, CANCELAR, ACEITAR, PARTICIPANTES, REMOVER }

    /** As chamadas, na ordem: "GERAR 10", "CANCELAR 10", "ACEITAR" (o código fica em [codigosAceitos]). */
    val chamadas: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** O código exatamente como chegou ao `POST /convites/aceitar`. */
    val codigosAceitos: MutableList<String> = Collections.synchronizedList(mutableListOf())

    val falhas: MutableMap<Rota, Exception> = Collections.synchronizedMap(mutableMapOf())
    var codigos: ArrayDeque<String> = ArrayDeque(listOf("ABCD2345", "WXYZ6789", "MNPQ3456"))
    var viagemDoConvite: CicloResponse? = null
    var expiraEm: Instant = Instant.parse("2026-12-29T12:00:00Z")

    private fun entrar(rota: Rota, chamada: String) {
        chamadas += chamada
        falhas[rota]?.let { throw it }
    }

    override suspend fun gerarConvite(cicloId: Long): ConviteResponse {
        entrar(Rota.GERAR, "GERAR $cicloId")
        return ConviteResponse(codigo = codigos.removeFirst(), expiraEm = expiraEm)
    }

    override suspend fun cancelarConvites(cicloId: Long) {
        entrar(Rota.CANCELAR, "CANCELAR $cicloId")
    }

    override suspend fun aceitarConvite(codigo: String): CicloResponse {
        entrar(Rota.ACEITAR, "ACEITAR")
        codigosAceitos += codigo
        return viagemDoConvite ?: throw APIError.ServerError("invalid_invite_code", "req-teste", 400)
    }

    override suspend fun getParticipantes(cicloId: Long): List<MembroResponse> {
        entrar(Rota.PARTICIPANTES, "PARTICIPANTES $cicloId")
        return emptyList()
    }

    override suspend fun removerParticipante(cicloId: Long, userId: String) {
        entrar(Rota.REMOVER, "REMOVER $cicloId")
    }

    companion object {
        fun codigoInvalido() = APIError.ServerError("invalid_invite_code", "req-teste", 400)
        fun viagemCheia() = APIError.ServerError("trip_full", "req-teste", 409)
        fun semAssinatura() = APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "req-teste", 403)
        fun limitePorMinuto() = APIError.ServerError("Muitas tentativas em pouco tempo. Espere um minuto e tente de novo.", "req-teste", 429)
    }
}
