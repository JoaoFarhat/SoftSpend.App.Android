package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.CicloResponse
import br.com.softspend.app.models.DiaSoftexResponse
import br.com.softspend.app.models.GastosDiaResponse
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI.Rota
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Sair da viagem" com o banco de verdade (em memória): a viagem do convidado
 * sai do aparelho (lista e painel do widget) com dias e gastos, sem o aviso
 * "Você não participa mais desta viagem."; o 404 conta como saída feita.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SairDaViagemTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val eu = "conv-1"
    private val banco: SoftSpendDatabase = bancoEmMemoria(contexto)
    private val avisos = AvisosDaViagem()
    private val repo = RepositorioViagens(
        banco = banco,
        api = ListasDoServidorFalso(FakeSyncApi()),
        usuarioAtual = { eu },
        estaConectado = { true },
        semEspaco = { false },
        avisos = avisos,
    )
    private val api = FakeViagemCompartilhadaAPI()
    private val convites = ConvitesDaViagem(api, repo)

    @After fun fechar() = banco.close()

    private fun viagemDoConvidado(): UUID = runBlocking {
        repo.gravarViagemRecebida(
            CicloResponse(
                id = 10,
                clientId = "remoto-10",
                valorTotal = BigDecimal("300"),
                gastoTotal = BigDecimal("40"),
                periodo = "01/09 - 03/09",
                diaria = BigDecimal("100"),
                titulo = "Lisboa",
                papel = PapelNaViagem.CONVIDADO,
                membros = listOf(
                    MembroResponse("dono-1", "ana", PapelNaViagem.DONO),
                    MembroResponse(eu, "bia", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z")),
                ),
                dias = listOf(
                    DiaSoftexResponse(
                        id = 1000,
                        clientId = "dia-10",
                        data = Instant.parse("2026-09-01T00:00:00Z"),
                        dataLocal = "2026-09-01",
                        saldo = BigDecimal("100"),
                        gastos = listOf(
                            GastosDiaResponse(
                                id = 10_000,
                                clientId = "gasto-10",
                                diaId = 1000,
                                valor = BigDecimal("40"),
                                titulo = "Pastel de nata",
                                categoria = "ALIMENTACAO",
                                lancadoPor = eu,
                            ),
                        ),
                    ),
                ),
            ),
        )!!
    }

    @Test fun sairTiraAViagemDoAparelhoSemAviso() = runBlocking {
        val id = viagemDoConvidado()
        assertEquals(listOf(id), repo.observarViagens().first().map { it.id })

        convites.sairDaViagem(id, 10, eu)

        assertEquals(listOf("REMOVER 10"), api.chamadas)
        assertTrue(repo.observarViagens().first().isEmpty())
        assertNull(banco.cicloDao().buscar(id, eu))
        assertTrue(banco.gastoDao().listarDaViagem(id, eu).isEmpty())
        // Quem saiu sabe: nada do "Você não participa mais desta viagem.".
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    @Test fun sairQuandoOServidorJaNaoTemAContaContaComoSaida() = runBlocking {
        val id = viagemDoConvidado()
        api.falhas[Rota.REMOVER] = APIError.ServerError("Participante não encontrado", "req-1", 404)

        convites.sairDaViagem(id, 10, eu)

        assertNull(banco.cicloDao().buscar(id, eu))
        assertTrue(avisos.pendentes.value.isEmpty())
    }

    @Test fun falhaDeRedeAoSairMantemAViagem() {
        val id = viagemDoConvidado()
        api.falhas[Rota.REMOVER] = java.io.IOException("sem rede")

        val erro = runCatching { runBlocking { convites.sairDaViagem(id, 10, eu) } }.exceptionOrNull()

        assertTrue(erro is java.io.IOException)
        runBlocking { assertEquals(id, banco.cicloDao().buscar(id, eu)?.id) }
    }
}
