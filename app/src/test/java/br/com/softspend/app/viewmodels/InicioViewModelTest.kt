package br.com.softspend.app.viewmodels

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.network.APIError
import br.com.softspend.app.services.CompraAguardandoViagem
import br.com.softspend.app.services.ComprasAguardandoViagem
import br.com.softspend.app.services.FakeRepositorioViagens
import br.com.softspend.app.services.RelogioDoDia
import br.com.softspend.app.services.gastoDeTeste
import br.com.softspend.app.services.viagemDeTeste
import java.io.File
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * §9.1 de `docs/telas-android.md`: os estados da tela do Início, a virada do
 * dia recalculando, o puxar para atualizar chamando `sync(forcar = true)` e o
 * apagar com falha mostrando o diálogo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InicioViewModelTest {

    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val scheduler = TestCoroutineScheduler()
    private val repo = FakeRepositorioViagens()
    private var agora = Instant.parse("2026-07-05T12:00:00Z")
    private val relogio by lazy {
        RelogioDoDia(relogio = object : Clock() {
            override fun getZone() = fuso
            override fun withZone(zone: ZoneId) = this
            override fun instant() = agora
        }, fuso = { fuso })
    }
    private var chamadasSync = 0

    @Before fun preparar() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        repo.viagens.value = emptyList()
        chamadasSync = 0
        agora = Instant.parse("2026-07-05T12:00:00Z")
    }

    @After fun limpar() = Dispatchers.resetMain()

    private fun vm(): InicioViewModel {
        val vm = InicioViewModel(repo, relogio) { chamadasSync++ }
        scheduler.advanceUntilIdle()
        return vm
    }

    private fun dia(n: Int) = LocalDate.of(2026, 7, n)

    @Test fun semViagemMostraVazio() {
        val vm = vm()
        assertNull(vm.estado.value.viagem)
    }

    @Test fun dentroDoPeriodoEstadoDurante() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val estado = vm.estado.value
        assertEquals(EstadoViagem.Durante(dia = 5, de = 10), estado.resumo?.estado)
        // livreHoje = diária - gasto de hoje (0): 450
        assertEquals(0, BigDecimal("450").compareTo(estado.resumo!!.livreHoje))
    }

    @Test fun antesDaViagemEstadoAntes() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(10), volta = dia(15)))
        val vm = vm()
        assertEquals(EstadoViagem.Antes(5), vm.estado.value.resumo?.estado)
    }

    @Test fun depoisDaViagemEstadoEncerrada() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(3)))
        val vm = vm()
        assertEquals(EstadoViagem.Encerrada, vm.estado.value.resumo?.estado)
    }

    @Test fun virarODiaRecalcula() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(5), volta = dia(6)))
        val vm = vm()
        assertTrue(vm.estado.value.resumo?.estado is EstadoViagem.Durante)
        // Dia vira: a viagem acabou ontem.
        agora = Instant.parse("2026-07-07T12:00:00Z")
        relogio.atualizar()
        scheduler.advanceUntilIdle()
        assertEquals(EstadoViagem.Encerrada, vm.estado.value.resumo?.estado)
    }

    @Test fun gastoLancadoEntraNaListaDeHoje() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        val hoje = viagem.dias.first { it.data == dia(5) }
        repo.viagens.value = listOf(viagem)
        val vm = vm()
        assertTrue(vm.estado.value.gastosDeHoje.isEmpty())
        repo.viagens.value = listOf(
            viagem.copy(dias = viagem.dias.map {
                if (it.id == hoje.id) it.copy(gastos = listOf(gastoDeTeste(diaId = hoje.id))) else it
            }),
        )
        scheduler.advanceUntilIdle()
        assertEquals(1, vm.estado.value.gastosDeHoje.size)
    }

    @Test fun puxarParaAtualizarChamaSyncForcadoSemErro() {
        val vm = vm()
        vm.puxarParaAtualizar()
        scheduler.advanceUntilIdle()
        assertEquals(1, chamadasSync)
        // O puxar também relê o servidor (init + a relida forçada).
        assertEquals(2, repo.chamadasAtualizar)
        assertEquals(1, repo.chamadasAtualizarForcado)
        assertNull(vm.estado.value.erro)
    }

    @Test fun apagarGastoComFalhaMostraODialogo() {
        val viagem = viagemDeTeste(ida = dia(1), volta = dia(10))
        val hoje = viagem.dias.first { it.data == dia(5) }
        val gasto = gastoDeTeste(diaId = hoje.id)
        repo.viagens.value = listOf(viagem.copy(dias = viagem.dias.map {
            if (it.id == hoje.id) it.copy(gastos = listOf(gasto)) else it
        }))
        val vm = vm()
        repo.erroNaProximaEscrita = APIError.ServerError("Não deu certo", "req-1", 500)
        vm.apagarGasto(gasto.id)
        scheduler.advanceUntilIdle()
        assertNotNull(vm.estado.value.erro)
        assertEquals("Não deu certo", vm.estado.value.erro?.mensagem)
        vm.erroLido()
        assertNull(vm.estado.value.erro)
    }

    @Test fun tocarDiaMostraTotalEscondeAposQuatroSegundos() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val dia = vm.estado.value.resumo!!.dias.first()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        assertEquals(dia.data, vm.estado.value.diaTocado?.data)
        scheduler.advanceTimeBy(4_001)
        scheduler.runCurrent()
        assertNull(vm.estado.value.diaTocado)
    }

    /**
     * O fuso da fila é lido na hora (docs/fuso-horario.md §4.2): a compra de
     * 21/07 01:30Z é do dia 20 em São Paulo e do dia 21 em Paris — trocar o
     * fuso e abrir a folha de novo muda o destino, sem recriar o ViewModel.
     */
    @Test fun abrirFilaLeOFusoNaHora() {
        val pasta = Files.createTempDirectory("fila-fuso").toFile()
        try {
            val fila = ComprasAguardandoViagem(File(pasta, ComprasAguardandoViagem.NOME_ARQUIVO), registrar = {})
            val compra = CompraAguardandoViagem(
                id = UUID.randomUUID(), userId = "u1", valor = BigDecimal("43.10"),
                estabelecimento = "Padaria", cartao = "Nubank", categoria = Categoria.ALIMENTACAO,
                recebidaEm = Instant.parse("2026-07-21T01:30:00Z"),
            )
            fila.adicionar(compra)
            repo.viagens.value = listOf(viagemDeTeste(ida = dia(20), volta = dia(21)))
            var fusoAgora: ZoneId = ZoneId.of("America/Sao_Paulo")
            val vm = InicioViewModel(repo, relogio, fila = fila, usuarioId = { "u1" }, fuso = { fusoAgora }) {}
            scheduler.advanceUntilIdle()

            vm.abrirFila()
            scheduler.advanceUntilIdle()
            assertEquals(dia(20), vm.estado.value.destinosCompras[compra.id]?.dia?.data)

            fusoAgora = ZoneId.of("Europe/Paris")
            vm.fecharFila()
            vm.abrirFila()
            scheduler.advanceUntilIdle()
            assertEquals(dia(21), vm.estado.value.destinosCompras[compra.id]?.dia?.data)
        } finally {
            pasta.deleteRecursively()
        }
    }

    @Test fun tocarNaMesmaBarraEsconde() {
        repo.viagens.value = listOf(viagemDeTeste(ida = dia(1), volta = dia(10)))
        val vm = vm()
        val dia = vm.estado.value.resumo!!.dias.first()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        vm.tocarDia(dia)
        scheduler.runCurrent()
        assertNull(vm.estado.value.diaTocado)
    }
}
