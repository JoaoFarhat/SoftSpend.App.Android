package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.MembroResponse
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.APIError
import br.com.softspend.app.network.FakeSyncApi
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI
import br.com.softspend.app.network.FakeViagemCompartilhadaAPI.Rota
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoverParticipanteTest {

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val eu = "dono-1"
    private val dono = MembroResponse(eu, "joao", PapelNaViagem.DONO)
    private val ana = MembroResponse("conv-1", "ana", PapelNaViagem.CONVIDADO, Instant.parse("2026-08-20T10:00:00Z"))
    private val banco: SoftSpendDatabase = bancoEmMemoria(contexto)
    private val servidor = FakeSyncApi()
    private val listas = ListasDoServidorFalso(servidor)
    private var conectado = true
    private val repo = RepositorioViagens(
        banco = banco,
        api = listas,
        usuarioAtual = { eu },
        estaConectado = { conectado },
        semEspaco = { false },
    )
    private val api = FakeViagemCompartilhadaAPI()
    private val convites = ConvitesDaViagem(api, repo)

    @After fun fechar() = banco.close()

    private suspend fun viagemDoDonoComAna(comDias: Boolean = true): Pair<UUID, Long> {
        val remoto = servidor.semearViagem(
            titulo = "Lisboa",
            papel = PapelNaViagem.DONO,
            membros = listOf(dono, ana),
        )
        if (comDias) servidor.semearDia(remoto.id, LocalDate.of(2026, 9, 1))
        val resposta = listas.getCiclo(remoto.id).copy(
            dias = if (comDias) listas.getDias(remoto.id, skip = 0, limit = 100) else null,
        )
        return repo.gravarViagemRecebida(resposta)!! to remoto.id
    }

    private fun anaSaiuNoServidor() {
        listas.ajustarCiclo = { resposta ->
            resposta.copy(membros = resposta.membros?.filterNot { it.id == ana.id })
        }
    }

    @Test fun removerCom404ReleAViagemSemErro() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna()
        assertEquals(listOf(eu, ana.id), repo.observarViagens().first().single().membros.map { it.id })
        anaSaiuNoServidor()
        api.falhas[Rota.REMOVER] = APIError.ServerError("Participante não encontrado", "req-1", 404)

        convites.removerParticipante(id, backendId, ana.id)

        assertEquals(listOf("REMOVER $backendId"), api.chamadas)
        assertEquals(listOf(eu), repo.observarViagens().first().single().membros.map { it.id })
    }

    @Test fun falhaDaReleituraDepoisDoDeleteNaoSobe() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna(comDias = false)
        conectado = false

        convites.removerParticipante(id, backendId, ana.id)

        assertEquals(listOf("REMOVER $backendId"), api.chamadas)
    }

    @Test fun falhaDaReleituraDepoisDo404NaoSobe() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna(comDias = false)
        conectado = false
        api.falhas[Rota.REMOVER] = APIError.ServerError("Participante não encontrado", "req-1", 404)

        convites.removerParticipante(id, backendId, ana.id)

        assertEquals(listOf("REMOVER $backendId"), api.chamadas)
    }

    @Test fun erro500DoDeleteSobe() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna()
        val falha = APIError.ServerError("Falha", "req-1", 500)
        api.falhas[Rota.REMOVER] = falha

        val erro = runCatching { convites.removerParticipante(id, backendId, ana.id) }.exceptionOrNull()

        assertSame(falha, erro)
    }

    @Test fun erro403DoDeleteSobe() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna()
        val falha = APIError.ServerError("Só quem criou a viagem pode fazer isso", "req-1", 403)
        api.falhas[Rota.REMOVER] = falha

        val erro = runCatching { convites.removerParticipante(id, backendId, ana.id) }.exceptionOrNull()

        assertSame(falha, erro)
    }

    @Test fun falhaDeRedeDoDeleteSobe() = runBlocking {
        val (id, backendId) = viagemDoDonoComAna()
        api.falhas[Rota.REMOVER] = IOException("sem rede")

        val erro = runCatching { convites.removerParticipante(id, backendId, ana.id) }.exceptionOrNull()

        assertTrue(erro is IOException)
    }
}
