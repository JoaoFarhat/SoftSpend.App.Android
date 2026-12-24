package br.com.softspend.app.services

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteFullException
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.CofreDeTokensFalso
import br.com.softspend.app.network.FakeRedefinicaoSenhaAPI
import br.com.softspend.app.models.AuthResponse
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** O alarme como o `AlarmManager` o guarda: um só por `PendingIntent` (o mesmo `requestCode`). */
internal class AgendadorFalso(var permitidaAgora: Boolean = true) : AgendadorDeLembretes {
    var alarme: Pair<Instant, String>? = null
    var cancelamentos = 0

    /** Bandeja de notificações: (canal, id). Começa com um aviso de diária que nunca pode sair. */
    val bandeja = mutableListOf(NotificacoesDoAparelho.CANAL to "80-viagem-2026-07-21")

    val alarmes: List<Pair<Instant, String>> get() = listOfNotNull(alarme)

    override fun agendar(instante: Instant, id: String) {
        alarme = instante to id
    }

    override fun cancelar() {
        cancelamentos++
        alarme = null
    }

    override fun notificar(id: String, titulo: String, corpo: String) {
        bandeja.removeAll { it.second == id }
        bandeja += NotificacoesDoAparelho.CANAL_LEMBRETE to id
        ultimoTitulo = titulo
        ultimoCorpo = corpo
    }

    var ultimoTitulo: String? = null
    var ultimoCorpo: String? = null

    override fun cancelarNotificacoes() {
        bandeja.removeAll { it.first == NotificacoesDoAparelho.CANAL_LEMBRETE }
    }

    override fun permitida(): Boolean = permitidaAgora
}

internal class GuardaLembreteEmMemoria(ativo: Boolean = true) : GuardaLembrete {
    private val _ativo = MutableStateFlow(ativo)
    override val lembreteAtivo: StateFlow<Boolean> = _ativo
    override var permissaoPedida: Boolean = false
    override fun gravarLembreteAtivo(ativo: Boolean) {
        _ativo.value = ativo
    }
}

/**
 * O lembrete de fim do dia agendado com um alarme só (`LembreteFimDoDiaApp`),
 * sobre o agendador falso. Fuso de São Paulo, viagem de 20 a 24 de julho de 2026.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class LembreteFimDoDiaAppTest {
    private val fuso = ZoneId.of("America/Sao_Paulo")
    private val lisboa = ZoneId.of("Europe/Lisbon")
    private val scheduler = TestCoroutineScheduler()

    private fun d(dia: Int): LocalDate = LocalDate.of(2026, 7, dia)
    private fun noFuso(dia: Int, hora: Int, minuto: Int = 0, zona: ZoneId): Instant =
        LocalDateTime.of(2026, 7, dia, hora, minuto).atZone(zona).toInstant()
    private fun em(dia: Int, hora: Int, minuto: Int = 0): Instant = noFuso(dia, hora, minuto, fuso)
    private fun idDe(viagem: Viagem, dia: Int) = "lembrete-${viagem.id}-2026-07-${"%02d".format(dia)}"

    private fun comGasto(viagem: Viagem, vararg dias: Int): Viagem = viagem.copy(
        dias = viagem.dias.map { dia ->
            if (dia.data.dayOfMonth in dias) dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id))) else dia
        },
    )

    private inner class Bancada(
        ativo: Boolean = true,
        permitida: Boolean = true,
        var usuario: String? = "u1",
        fusos: () -> ZoneId = { fuso },
    ) {
        val agendador = AgendadorFalso(permitida)
        val guarda = GuardaLembreteEmMemoria(ativo)
        val permissao = PermissaoFalsa(permitidaAgora = permitida, resposta = false)
        var viagens: List<Viagem> = emptyList()
        var erroDoBanco: Exception? = null
        var semEspaco = false
        var agora: Instant = em(21, 10)
        val leituras = mutableListOf<LocalDate>()
        var bloqueio = false
        var leiturasDoBloqueio = 0

        val lembrete = LembreteFimDoDiaApp(
            agendador = agendador,
            guarda = guarda,
            pedido = permissao,
            usuarioAtual = { usuario },
            lerViagens = { _, hoje ->
                leituras += hoje
                erroDoBanco?.let { throw it }
                viagens
            },
            semEspaco = { semEspaco },
            escopo = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler)),
            fuso = fusos,
            agora = { agora },
            registrar = {},
            bloqueioAtivo = {
                leiturasDoBloqueio++
                bloqueio
            },
        )

        fun replanejar(viagens: List<Viagem> = this.viagens, instante: Instant = agora) =
            lembrete.replanejar(viagens, usuario, instante)
    }

    private val viagem = viagemDeTeste(ida = d(20), volta = d(24))

    // region Um alarme só

    @Test fun replanejarDuasVezesDeixaUmAlarmeSoNoMesmoInstante() {
        val b = Bancada()

        b.replanejar(listOf(viagem))
        val primeiro = b.agendador.alarmes
        b.replanejar(listOf(viagem))

        assertEquals(1, b.agendador.alarmes.size)
        assertEquals(primeiro, b.agendador.alarmes)
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)
    }

    @Test fun salvarGastoHojeMoveParaAmanhaEApagarTrazHojeDeVolta() {
        val b = Bancada()
        b.replanejar(listOf(viagem))
        assertEquals(em(21, 20), b.agendador.alarme?.first)

        b.replanejar(listOf(comGasto(viagem, 21)))
        assertEquals(em(22, 20) to idDe(viagem, 22), b.agendador.alarme)

        b.replanejar(listOf(viagem))
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)
    }

    @Test fun encurtarAViagemTiraOsDiasQueSairam() {
        val b = Bancada(usuario = "u1")
        b.agora = em(21, 21)
        b.replanejar(listOf(viagem))
        assertEquals(em(22, 20), b.agendador.alarme?.first)

        // A viagem passou a acabar hoje: depois das 20h não sobra noite nenhuma.
        val encurtada = viagem.copy(dias = viagem.dias.filter { it.data <= d(21) })
        b.replanejar(listOf(encurtada))
        assertTrue(b.agendador.alarmes.isEmpty())

        // Encurtada até o dia 23, com gasto no 22: só o 23 fica.
        val ate23 = comGasto(viagem.copy(dias = viagem.dias.filter { it.data <= d(23) }), 22)
        b.replanejar(listOf(ate23))
        assertEquals(em(23, 20) to idDe(viagem, 23), b.agendador.alarme)
    }

    // endregion

    // region Disparo

    @Test fun disparoSemGastoNotificaEReplanejaParaAmanha() = runBlocking {
        val b = Bancada()
        b.viagens = listOf(viagem)

        val notificou = b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 7))

        assertTrue(notificou)
        assertTrue(NotificacoesDoAparelho.CANAL_LEMBRETE to idDe(viagem, 21) in b.agendador.bandeja)
        assertEquals("Você não lançou nada hoje em Cuiabá", b.agendador.ultimoTitulo)
        assertFalse(b.agendador.ultimoCorpo.orEmpty().contains("R$"))
        assertEquals(em(22, 20) to idDe(viagem, 22), b.agendador.alarme)
        // Releu o banco para o dia do disparo.
        assertEquals(listOf(d(21)), b.leituras)
    }

    /** Lisboa → São Paulo: o instante das 20h de Lisboa é 16h em São Paulo. */
    @Test fun alarmeAgendadoEmLisboaDisparaAs16EmSaoPauloSemNotificarEFicaParaAs20Locais() = runBlocking {
        var zona = lisboa
        val b = Bancada(fusos = { zona })
        b.viagens = listOf(viagem)
        b.agora = noFuso(21, 10, zona = lisboa)
        b.replanejar()
        val vinteEmLisboa = noFuso(21, 20, zona = lisboa)
        assertEquals(vinteEmLisboa to idDe(viagem, 21), b.agendador.alarme)
        assertEquals(16, vinteEmLisboa.atZone(fuso).hour)

        zona = fuso
        val notificou = b.lembrete.aoDisparar(idDe(viagem, 21), vinteEmLisboa)

        assertFalse(notificou)
        assertTrue(b.agendador.bandeja.none { it.first == NotificacoesDoAparelho.CANAL_LEMBRETE })
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)
    }

    /** São Paulo → Lisboa às 15h de Lisboa: a troca de fuso já move o alarme para as 20h de Lisboa. */
    @Test fun trocaDeFusoDeSaoPauloParaLisboaAs15ReplanejaParaAs20DeLisboa() = runBlocking {
        var zona = fuso
        val b = Bancada(fusos = { zona })
        b.viagens = listOf(viagem)
        val instanteDaTroca = noFuso(21, 11, zona = fuso)
        b.agora = instanteDaTroca
        b.replanejar()
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)

        zona = lisboa
        assertEquals(15, instanteDaTroca.atZone(lisboa).hour)
        b.lembrete.replanejarAgora()

        assertEquals(noFuso(21, 20, zona = lisboa) to idDe(viagem, 21), b.agendador.alarme)
    }

    /**
     * Com o "Bloquear o app" ligado, o título sai sem a cidade. O bloqueio é
     * lido no disparo, não ao agendar: ligado depois de agendar, já vale.
     */
    @Test fun disparoComBloqueioLigadoEscondeACidade() = runBlocking {
        val b = Bancada()
        b.viagens = listOf(viagem)
        b.replanejar()
        assertEquals(0, b.leiturasDoBloqueio)

        b.bloqueio = true
        assertTrue(b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 3)))

        assertEquals("Você não lançou nada hoje", b.agendador.ultimoTitulo)
        assertFalse(b.agendador.ultimoTitulo.orEmpty().contains("Cuiabá"))
        assertFalse(b.agendador.ultimoCorpo.orEmpty().contains("Cuiabá"))
        assertEquals(1, b.leiturasDoBloqueio)

        // Desligado de novo, o disparo seguinte volta a dizer a cidade.
        b.bloqueio = false
        assertTrue(b.lembrete.aoDisparar(idDe(viagem, 22), em(22, 20, 3)))
        assertEquals("Você não lançou nada hoje em Cuiabá", b.agendador.ultimoTitulo)
    }

    @Test fun disparoComGastoLancadoNoMeioTempoNaoNotificaEReplaneja() = runBlocking {
        val b = Bancada()
        // O gasto chegou pela sincronização (lançado em outro aparelho).
        b.viagens = listOf(comGasto(viagem, 21))

        val notificou = b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 30))

        assertFalse(notificou)
        assertTrue(b.agendador.bandeja.none { it.first == NotificacoesDoAparelho.CANAL_LEMBRETE })
        assertEquals(em(22, 20) to idDe(viagem, 22), b.agendador.alarme)
    }

    /** Na viagem de convidado, gasto de qualquer pessoa no dia lido do banco cala o lembrete. */
    @Test fun disparoEmViagemDeConvidadoComGastoDeOutraContaNaoNotifica() = runBlocking {
        val b = Bancada()
        val convidada = viagem.copy(
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("u1", "bia", PapelNaViagem.CONVIDADO),
            ),
        )
        b.viagens = listOf(convidada)
        b.replanejar()
        assertEquals(em(21, 20) to idDe(convidada, 21), b.agendador.alarme)

        // O gasto de outra conta chega ao banco depois do agendamento (pela sincronização).
        val comGastoDeOutraConta = convidada.copy(
            dias = convidada.dias.map { dia ->
                if (dia.data == d(21)) {
                    dia.copy(gastos = listOf(gastoDeTeste(diaId = dia.id).copy(lancadoPor = "dono-1")))
                } else {
                    dia
                }
            },
        )
        assertEquals(PapelNaViagem.CONVIDADO, comGastoDeOutraConta.papel)
        assertEquals(
            setOf("dono-1"),
            comGastoDeOutraConta.dias.flatMap { it.gastos }.mapNotNull { it.lancadoPor }.toSet(),
        )
        b.viagens = listOf(comGastoDeOutraConta)

        val notificou = b.lembrete.aoDisparar(idDe(convidada, 21), em(21, 20, 30))

        assertFalse(notificou)
        assertTrue(b.agendador.bandeja.none { it.first == NotificacoesDoAparelho.CANAL_LEMBRETE })
        assertEquals(em(22, 20) to idDe(convidada, 22), b.agendador.alarme)
        assertEquals(listOf(d(21)), b.leituras)
    }

    @Test fun disparoDepoisDaMeiaNoiteNaoNotificaODiaAnterior() = runBlocking {
        val b = Bancada()
        b.viagens = listOf(viagem)

        val notificou = b.lembrete.aoDisparar(idDe(viagem, 21), em(22, 0, 40))

        assertFalse(notificou)
        assertTrue(b.agendador.bandeja.none { it.first == NotificacoesDoAparelho.CANAL_LEMBRETE })
        assertEquals(em(22, 20) to idDe(viagem, 22), b.agendador.alarme)
    }

    @Test fun disparoComViagemQueNaoEstaMaisDuranteNaoNotifica() = runBlocking {
        val b = Bancada()
        // A viagem foi mudada para agosto: o dia 21 de julho saiu dela.
        b.viagens = listOf(viagemDeTeste(ida = LocalDate.of(2026, 8, 1), volta = LocalDate.of(2026, 8, 3)))

        assertFalse(b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 5)))
        assertTrue(b.agendador.alarmes.isEmpty())
    }

    @Test fun disparoSemUsuarioNaoNotificaNemAgenda() = runBlocking {
        val b = Bancada(usuario = null)
        b.viagens = listOf(viagem)

        assertFalse(b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 5)))
        assertTrue(b.agendador.alarmes.isEmpty())
        assertTrue(b.leituras.isEmpty())
    }

    // endregion

    // region Zero alarmes

    @Test fun sairDaContaDeixaZeroAlarmesENuncaTiraOAvisoDeDiaria() {
        val b = Bancada()
        b.replanejar(listOf(viagem))
        b.agendador.notificar(idDe(viagem, 20), "t", "c")

        b.lembrete.sair()

        assertTrue(b.agendador.alarmes.isEmpty())
        assertEquals(listOf(NotificacoesDoAparelho.CANAL to "80-viagem-2026-07-21"), b.agendador.bandeja)
    }

    @Test fun trocarDeContaReplanejaParaANova() {
        val b = Bancada(usuario = "a")
        b.replanejar(listOf(viagem))

        b.lembrete.sair()
        assertTrue(b.agendador.alarmes.isEmpty())

        b.usuario = "b"
        val daOutra = viagemDeTeste(titulo = "Recife, PE", ida = d(21), volta = d(22))
        b.replanejar(listOf(daOutra))
        assertEquals(em(21, 20) to idDe(daOutra, 21), b.agendador.alarme)
    }

    @Test fun usuarioVazioSoCancela() {
        val b = Bancada()
        b.replanejar(listOf(viagem))

        b.lembrete.replanejar(listOf(viagem), "", b.agora)

        assertTrue(b.agendador.alarmes.isEmpty())
    }

    @Test fun chaveDesligadaDeixaZeroAlarmesENaoPede() {
        val b = Bancada(permitida = false)
        b.viagens = listOf(viagem)
        b.agendador.permitidaAgora = true
        b.replanejar()
        assertEquals(1, b.agendador.alarmes.size)
        b.agendador.permitidaAgora = false

        b.lembrete.mudarChave(false)
        scheduler.advanceUntilIdle()

        assertFalse(b.guarda.lembreteAtivo.value)
        assertTrue(b.agendador.alarmes.isEmpty())
        assertEquals(0, b.permissao.pedidos)

        // Desligada, nem um gasto salvo pede.
        assertNull(b.lembrete.aoSalvarGasto(viagem, d(21)))
        scheduler.advanceUntilIdle()
        assertEquals(0, b.permissao.pedidos)
    }

    @Test fun permissaoNegadaDeixaZeroAlarmesENaoPedeDeNovo() {
        val b = Bancada(permitida = false)
        b.viagens = listOf(viagem)
        // A pergunta já foi feita (pelos avisos de diária ou pelo lembrete) e a pessoa negou.
        b.guarda.permissaoPedida = true

        b.lembrete.mudarChave(true)
        scheduler.advanceUntilIdle()
        b.replanejar()
        b.lembrete.aoSalvarGasto(viagem, d(21))
        scheduler.advanceUntilIdle()

        assertTrue(b.agendador.alarmes.isEmpty())
        assertEquals(0, b.permissao.pedidos)
    }

    @Test fun ligarAChavePedeUmaVezSoEReplaneja() {
        val b = Bancada(ativo = false, permitida = false)
        b.viagens = listOf(viagem)
        b.permissao.resposta = true

        b.lembrete.mudarChave(true)
        scheduler.advanceUntilIdle()

        assertEquals(1, b.permissao.pedidos)
        assertTrue(b.guarda.permissaoPedida)
        // Permitiu: o agendador passa a ver a permissão e o alarme sai.
        b.agendador.permitidaAgora = true
        b.lembrete.mudarChave(true)
        scheduler.advanceUntilIdle()
        assertEquals(1, b.permissao.pedidos)
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)
    }

    @Test fun primeiroGastoNumaViagemDurantePedeUmaVezSo() {
        val b = Bancada(permitida = false)
        b.viagens = listOf(viagem)

        b.lembrete.aoSalvarGasto(viagem, d(21))
        scheduler.advanceUntilIdle()
        b.lembrete.aoSalvarGasto(viagem, d(21))
        scheduler.advanceUntilIdle()

        assertEquals(1, b.permissao.pedidos)
        assertTrue(b.agendador.alarmes.isEmpty())
    }

    @Test fun gastoForaDaViagemDuranteNaoPede() {
        val b = Bancada(permitida = false)
        val futura = viagemDeTeste(ida = d(25), volta = d(28))

        assertNull(b.lembrete.aoSalvarGasto(futura, d(21)))
        scheduler.advanceUntilIdle()
        assertEquals(0, b.permissao.pedidos)
    }

    // endregion

    // region Banco ilegível e sem espaço

    @Test fun bancoIlegivelNaoMexeNoAlarme() = runBlocking {
        val b = Bancada()
        b.replanejar(listOf(viagem))
        val antes = b.agendador.alarmes
        val cancelamentosAntes = b.agendador.cancelamentos

        b.erroDoBanco = SQLiteDatabaseCorruptException("arquivo corrompido")
        b.lembrete.replanejarAgora()
        assertFalse(b.lembrete.aoDisparar(idDe(viagem, 21), em(21, 20, 5)))

        assertEquals(antes, b.agendador.alarmes)
        assertEquals(cancelamentosAntes, b.agendador.cancelamentos)
    }

    @Test fun bancoSemEspacoNaoMexeNoAlarme() = runBlocking {
        val b = Bancada()
        b.replanejar(listOf(viagem))
        val antes = b.agendador.alarmes
        val cancelamentosAntes = b.agendador.cancelamentos

        // O erro de disco cheio na leitura...
        b.erroDoBanco = SQLiteFullException("database or disk is full")
        b.lembrete.replanejarAgora()
        // ... e o banco aberto só em memória (a lista vazia dele não é a verdadeira).
        b.erroDoBanco = null
        b.semEspaco = true
        b.lembrete.replanejarAgora()
        b.replanejar(emptyList())

        assertEquals(antes, b.agendador.alarmes)
        assertEquals(cancelamentosAntes, b.agendador.cancelamentos)
    }

    // endregion

    // region Um ponto só: o PainelHojeAtualizador

    @Test fun painelHojeAtualizadorReplanejaECancelaSemUsuario() {
        val b = Bancada()
        val usuario = MutableStateFlow<String?>("u1")
        val viagensDoPainel = MutableStateFlow(ViagensDoPainel(viagem, null))
        val arquivo = File(RuntimeEnvironment.getApplication().cacheDir, "painel-${UUID.randomUUID()}.json")
        val escopo = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        PainelHojeAtualizador(
            usuario = usuario,
            viagensDoPainel = { _ -> viagensDoPainel },
            hoje = MutableStateFlow(d(21)),
            arquivo = arquivo,
            avisador = AvisadorDoWidget.Nenhum,
            usuarioAtual = { usuario.value },
            espera = 10,
            io = StandardTestDispatcher(scheduler),
            agoraMs = { scheduler.currentTime },
            registrar = {},
            aoLer = { id, v -> b.lembrete.replanejar(listOfNotNull(v), id, b.agora) },
        ).iniciar(escopo)

        scheduler.advanceUntilIdle()
        assertEquals(em(21, 20) to idDe(viagem, 21), b.agendador.alarme)

        // Gravar o gasto de hoje: o mesmo ponto move o alarme para amanhã.
        viagensDoPainel.value = ViagensDoPainel(comGasto(viagem, 21), null)
        scheduler.advanceUntilIdle()
        assertEquals(em(22, 20) to idDe(viagem, 22), b.agendador.alarme)

        // Sair da conta: zero alarmes.
        usuario.value = null
        scheduler.advanceUntilIdle()
        assertTrue(b.agendador.alarmes.isEmpty())

        escopo.cancel()
        arquivo.delete()
    }

    @Test fun leituraQueFalhaNoAtualizadorNaoCancela() {
        val b = Bancada()
        b.replanejar(listOf(viagem))
        val antes = b.agendador.alarmes
        val escopo = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val arquivo = File(RuntimeEnvironment.getApplication().cacheDir, "painel-${UUID.randomUUID()}.json")
        PainelHojeAtualizador(
            usuario = MutableStateFlow("u1"),
            viagensDoPainel = { _ -> flow<ViagensDoPainel> { throw SQLiteDatabaseCorruptException("corrompido") } },
            hoje = MutableStateFlow(d(21)),
            arquivo = arquivo,
            avisador = AvisadorDoWidget.Nenhum,
            usuarioAtual = { "u1" },
            espera = 10,
            io = StandardTestDispatcher(scheduler),
            agoraMs = { scheduler.currentTime },
            registrar = {},
            aoLer = { id, v -> b.lembrete.replanejar(listOfNotNull(v), id, b.agora) },
        ).iniciar(escopo)

        scheduler.advanceTimeBy(5_000)
        scheduler.runCurrent()

        assertEquals(antes, b.agendador.alarmes)
        escopo.cancel()
        arquivo.delete()
    }

    // endregion

    // region Sair e excluir a conta pelo AuthService

    private val respostaAuth = AuthResponse(
        id = "u1", nome = "Teste", username = "u1", email = "u1@x.com",
        accessToken = "access-teste", refreshToken = "refresh-teste",
        expiresIn = 3600, tokenType = "bearer",
    )

    private fun authCom(b: Bancada): AuthService {
        val cofre = CofreDeTokensFalso(access = null, refresh = null)
        return AuthService(
            usuario = GuardaUsuarioEmMemoria(),
            tokens = cofre,
            apiDeSessao = FakeRedefinicaoSenhaAPI(),
            entrarNoServidor = { respostaAuth },
            registrarNoServidor = { respostaAuth },
            deletarContaNoServidor = {},
            apagarDadosLocais = {},
            lerRefreshTokenParaRevogar = { cofre.refreshToken },
            descartarTokensEmMemoria = {},
            revogarSessaoNoServidor = {},
            exclusoes = ExclusoesPendentesEmMemoria(),
            registrar = {},
            escopo = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler)),
            cancelarLembrete = b.lembrete::sair,
        ).also { runBlocking { it.login("u1@x.com", "senha") } }
    }

    @Test fun logoutCancelaOAlarme() {
        val b = Bancada()
        val auth = authCom(b)
        b.replanejar(listOf(viagem))

        auth.logout()

        assertTrue(b.agendador.alarmes.isEmpty())
        assertTrue(NotificacoesDoAparelho.CANAL to "80-viagem-2026-07-21" in b.agendador.bandeja)
    }

    @Test fun logoutPorLoginIlegivelCancelaOAlarme() {
        val b = Bancada()
        val auth = authCom(b)
        b.replanejar(listOf(viagem))

        auth.logoutPorLoginIlegivel()

        assertTrue(b.agendador.alarmes.isEmpty())
    }

    @Test fun excluirAContaCancelaOAlarme() = runBlocking {
        val b = Bancada()
        val auth = authCom(b)
        b.replanejar(listOf(viagem))

        auth.deleteAccount()

        assertFalse(auth.autenticado)
        assertTrue(b.agendador.alarmes.isEmpty())
        assertTrue(NotificacoesDoAparelho.CANAL to "80-viagem-2026-07-21" in b.agendador.bandeja)
    }

    // endregion
}
