package br.com.softspend.app.network

import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * O [NetworkManager] nas rotas da viagem compartilhada: o resumo sempre com
 * `compartilhadas=true` (sem mexer no cursor `antes_de`), o `GET /ciclos/{id}`
 * e as rotas de convite e participantes. O código do convite não vai para o log.
 */
class ViagemCompartilhadaAPITest {
    private val servidor = ServidorDeTeste()
    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val rede = managerDeTeste(servidor, logs = logs)

    @After fun fechar() = servidor.close()

    private val cicloJson =
        """{"id":7,"valor_total":300,"gasto_total":55,"periodo":"01/09 - 03/09","diaria":100,"titulo":"Lisboa",""" +
            """"papel":"convidado","membros":[{"id":"u-dono","username":"ana","papel":"dono"}]}"""

    @Test fun resumoVaiSempreComCompartilhadasEOCursorNaoMuda() = runBlocking {
        servidor.rota = { resposta(200, "[]") }
        val listas: ListasAPI = rede

        listas.getCiclosResumo(antesDe = null, skip = 0, limit = 5)
        listas.getCiclosResumo(antesDe = 42, skip = 0, limit = 5)

        val caminhos = servidor.pedidos.map { it.path.orEmpty() }
        assertEquals("/usuario/ciclos/resumo?skip=0&limit=5&compartilhadas=true", caminhos[0])
        assertEquals("/usuario/ciclos/resumo?skip=0&limit=5&compartilhadas=true&antes_de=42", caminhos[1])
        assertTrue(servidor.pedidos.all { it.method == "GET" })
    }

    @Test fun getCicloLePapelEMembros() = runBlocking {
        servidor.rota = { resposta(200, cicloJson) }

        val ciclo = rede.getCiclo(7)

        assertEquals("GET /ciclos/7", servidor.pedidos.single().let { "${it.method} ${it.path}" })
        assertEquals("convidado", ciclo.papelOuPadrao)
        assertEquals(listOf("ana"), ciclo.membros?.map { it.username })
    }

    @Test fun rotasDeConviteEParticipantes() = runBlocking {
        servidor.rota = { pedido ->
            when (pedido.path) {
                "/ciclos/7/convites" ->
                    if (pedido.method == "POST") resposta(201, """{"codigo":"ABC123","expira_em":"2026-12-29T10:00:00Z"}""") else resposta(204)
                "/convites/aceitar" -> resposta(200, cicloJson)
                "/ciclos/7/participantes" ->
                    resposta(200, """[{"id":"u-dono","username":"ana","papel":"dono"},{"id":"u-bia","username":"bia","papel":"convidado","entrou_em":"2026-08-20T10:00:00Z"}]""")
                else -> resposta(204)
            }
        }
        val api: ViagemCompartilhadaAPI = rede

        assertEquals("ABC123", api.gerarConvite(7).codigo)
        api.cancelarConvites(7)
        val aceita = api.aceitarConvite("ABC123")
        val participantes = api.getParticipantes(7)
        api.removerParticipante(7, "6f1c2d3e-0000-4a5b-9c8d-123456789abc")

        assertEquals(
            listOf(
                "POST /ciclos/7/convites",
                "DELETE /ciclos/7/convites",
                "POST /convites/aceitar",
                "GET /ciclos/7/participantes",
                "DELETE /ciclos/7/participantes/6f1c2d3e-0000-4a5b-9c8d-123456789abc",
            ),
            servidor.pedidos.map { "${it.method} ${it.path}" },
        )
        val corpoDoAceite = servidor.pedidos[2].body.readUtf8()
        assertEquals("ABC123", jsonDaAPI.parseToJsonElement(corpoDoAceite).jsonObject.getValue("codigo").jsonPrimitive.content)
        assertEquals(7L, aceita.id)
        assertEquals(listOf("ana", "bia"), participantes.map { it.username })
        // O código do convite é segredo de quem convida: fora do log.
        assertFalse(logs.any { "ABC123" in it })
    }

    @Test fun idDeParticipanteForaDoFormatoNaoEntraNoEndereco() {
        esperarErro<IllegalArgumentException> { rede.removerParticipante(7, "../auth/conta") }
        assertTrue(servidor.pedidos.isEmpty())
    }
}
