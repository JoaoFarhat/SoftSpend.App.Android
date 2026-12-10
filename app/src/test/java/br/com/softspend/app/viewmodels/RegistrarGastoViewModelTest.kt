package br.com.softspend.app.viewmodels

import androidx.lifecycle.SavedStateHandle
import br.com.softspend.app.services.MotivoRecusa
import br.com.softspend.app.services.RegistroRapido
import br.com.softspend.app.services.ResultadoRegistro
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** O formulário rápido (docs/open-finance-e-atalhos-android.md §4.1 e §4.7). */
@OptIn(ExperimentalCoroutinesApi::class)
class RegistrarGastoViewModelTest {
    private val scheduler = TestCoroutineScheduler()
    private val chamadas = mutableListOf<Pair<String, String>>()
    private var resposta: suspend () -> ResultadoRegistro = { ResultadoRegistro.Duplicado }

    @Before fun preparar() = Dispatchers.setMain(StandardTestDispatcher(scheduler))

    @After fun limpar() = Dispatchers.resetMain()

    private fun vm(temUsuario: Boolean = true, salvo: SavedStateHandle = SavedStateHandle()) = RegistrarGastoViewModel(
        temUsuario = { temUsuario },
        registrar = { valor, estabelecimento ->
            chamadas += valor to estabelecimento
            resposta()
        },
        salvo = salvo,
    )

    @Test fun comecaVazioENaoGravaSemOToque() {
        val vm = vm()
        scheduler.advanceUntilIdle()
        assertEquals("", vm.estado.value.valor)
        assertEquals("", vm.estado.value.estabelecimento)
        assertNull(vm.estado.value.resposta)
        assertTrue(chamadas.isEmpty())
    }

    @Test fun semUsuarioJaAbreComAbrirOSoftSpend() {
        val vm = vm(temUsuario = false)
        assertEquals(RespostaRegistro.SemConta, vm.estado.value.resposta)
        assertEquals("Abra o SoftSpend e entre na sua conta.", vm.estado.value.resposta?.texto)
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertTrue(chamadas.isEmpty())
    }

    @Test fun registrarMandaOQueFoiDigitado() {
        resposta = { ResultadoRegistro.Gravado("Padaria", BigDecimal("12.34"), "Cuiabá, MT", LocalDate.of(2026, 9, 1)) }
        val vm = vm()
        vm.mudarValor("12,34")
        vm.mudarEstabelecimento("Padaria")
        vm.registrar()
        scheduler.advanceUntilIdle()

        assertEquals(listOf("12,34" to "Padaria"), chamadas)
        assertEquals(
            RespostaRegistro.Registrado("Gasto de R$ 12,34 em Padaria registrado em Cuiabá, MT, dia 1."),
            vm.estado.value.resposta,
        )
        assertFalse(vm.estado.value.gravando)
    }

    @Test fun guardadoSemViagemTambemFechaSozinho() {
        resposta = { ResultadoRegistro.GuardadoSemViagem("Spoleto", BigDecimal("43.10")) }
        val vm = vm()
        vm.mudarValor("43,10")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(
            RespostaRegistro.Registrado("Gasto de R$ 43,10 em Spoleto guardado: abra o SoftSpend para lançar numa viagem."),
            vm.estado.value.resposta,
        )
    }

    @Test fun toqueDuploGravaUmaVezSo() {
        val segurar = CompletableDeferred<Unit>()
        resposta = {
            segurar.await()
            ResultadoRegistro.GuardadoSemViagem("Padaria", BigDecimal("12.34"))
        }
        val vm = vm()
        vm.mudarValor("12,34")
        vm.registrar()
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.gravando)
        vm.registrar()
        segurar.complete(Unit)
        scheduler.advanceUntilIdle()
        // Depois da resposta, outro toque também não grava de novo.
        vm.registrar()
        scheduler.advanceUntilIdle()

        assertEquals(1, chamadas.size)
    }

    @Test fun valorInvalidoFicaNoFormularioParaCorrigir() {
        resposta = { ResultadoRegistro.Recusado(MotivoRecusa.ValorInvalido) }
        val vm = vm()
        vm.mudarValor("abc")
        vm.registrar()
        scheduler.advanceUntilIdle()

        assertNull(vm.estado.value.resposta)
        assertEquals("Não entendi o valor da compra.", vm.estado.value.erroValor)
        // Corrigiu: a frase some e dá para tentar de novo.
        vm.mudarValor("12,34")
        assertNull(vm.estado.value.erroValor)
        resposta = { ResultadoRegistro.Duplicado }
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(2, chamadas.size)
        assertEquals(RespostaRegistro.Aviso("Essa compra já estava registrada."), vm.estado.value.resposta)
    }

    @Test fun falhaNaGravacaoDizNaoConsegui() {
        resposta = { throw IOException("disco") }
        val vm = vm()
        vm.mudarValor("12,34")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(RespostaRegistro.Aviso(RegistroRapido.TEXTO_FALHA), vm.estado.value.resposta)
        assertFalse(vm.estado.value.gravando)
    }

    @Test fun semEspacoESemUsuarioNaHoraDeGravar() {
        resposta = { ResultadoRegistro.Recusado(MotivoRecusa.SemEspaco) }
        val vm = vm()
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(
            RespostaRegistro.Aviso("Sem espaço no celular; libere espaço e lance no app."),
            vm.estado.value.resposta,
        )

        resposta = { ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario) }
        val outro = vm()
        outro.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(RespostaRegistro.SemConta, outro.estado.value.resposta)
    }

    @Test fun recriarComOMesmoSavedStateHandleRestauraCamposSemOTransitorio() {
        val segurar = CompletableDeferred<Unit>()
        resposta = {
            segurar.await()
            ResultadoRegistro.GuardadoSemViagem("Padaria", BigDecimal("12.34"))
        }
        val salvo = SavedStateHandle()
        val vm = vm(salvo = salvo)
        vm.mudarValor("12,34")
        vm.mudarEstabelecimento("Padaria")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.gravando)

        // O Android matou o processo durante a gravação: um ViewModel novo com o mesmo estado salvo.
        val recriado = vm(salvo = salvo)
        assertEquals("12,34", recriado.estado.value.valor)
        assertEquals("Padaria", recriado.estado.value.estabelecimento)
        assertFalse(recriado.estado.value.gravando)
        assertNull(recriado.estado.value.resposta)

        segurar.complete(Unit)
        scheduler.advanceUntilIdle()
    }

    @Test fun recriarDepoisDeAvisoRestauraCamposSemResposta() {
        val salvo = SavedStateHandle()
        val vm = vm(salvo = salvo)
        vm.mudarValor("12,34")
        vm.mudarEstabelecimento("Padaria")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals(RespostaRegistro.Aviso("Essa compra já estava registrada."), vm.estado.value.resposta)

        val recriado = vm(salvo = salvo)
        assertEquals("12,34", recriado.estado.value.valor)
        assertEquals("Padaria", recriado.estado.value.estabelecimento)
        assertFalse(recriado.estado.value.gravando)
        assertNull(recriado.estado.value.resposta)
    }

    @Test fun recriarDepoisDeValorInvalidoRestauraCamposSemErro() {
        resposta = { ResultadoRegistro.Recusado(MotivoRecusa.ValorInvalido) }
        val salvo = SavedStateHandle()
        val vm = vm(salvo = salvo)
        vm.mudarValor("abc")
        vm.mudarEstabelecimento("Padaria")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertEquals("Não entendi o valor da compra.", vm.estado.value.erroValor)

        val recriado = vm(salvo = salvo)
        assertEquals("abc", recriado.estado.value.valor)
        assertEquals("Padaria", recriado.estado.value.estabelecimento)
        assertNull(recriado.estado.value.erroValor)
        assertNull(recriado.estado.value.resposta)
    }

    @Test fun depoisDeRegistradoRecriarComOMesmoSavedStateHandleVoltaVazio() {
        resposta = { ResultadoRegistro.Gravado("Padaria", BigDecimal("12.34"), "Cuiabá, MT", LocalDate.of(2026, 9, 1)) }
        val salvo = SavedStateHandle()
        val vm = vm(salvo = salvo)
        vm.mudarValor("12,34")
        vm.mudarEstabelecimento("Padaria")
        vm.registrar()
        scheduler.advanceUntilIdle()
        assertTrue(vm.estado.value.resposta is RespostaRegistro.Registrado)

        val recriado = vm(salvo = salvo)
        assertEquals("", recriado.estado.value.valor)
        assertEquals("", recriado.estado.value.estabelecimento)
        assertFalse(recriado.estado.value.gravando)
        assertNull(recriado.estado.value.resposta)
    }

    @Test fun camposTemLimite() {
        val vm = vm()
        vm.mudarValor("1".repeat(50))
        vm.mudarEstabelecimento("A".repeat(500))
        assertEquals(RegistrarGastoViewModel.LIMITE_VALOR, vm.estado.value.valor.length)
        assertEquals(RegistrarGastoViewModel.LIMITE_ESTABELECIMENTO, vm.estado.value.estabelecimento.length)
    }
}
