package br.com.softspend.app.services

import android.graphics.Bitmap
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.GastoExtraidoResponse
import br.com.softspend.app.models.RascunhoGasto
import br.com.softspend.app.network.APIError
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * `LeituraComprovante` (docs/comprovante-android.md §5.3 e §12.2): sem o "sim"
 * do consentimento nada sai; a leitura do aparelho aplica antes do servidor;
 * o servidor sobrepõe, menos o que a pessoa digitou; cada falha tem a frase
 * do iOS; cancelamento nunca vira aviso.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LeituraComprovanteTest {

    private val foto: Bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
    private val consentimento = ConsentimentoEmMemoria(leituraAutomatica = true)
    private val jpegOCR = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)
    private var rascunho = RascunhoGasto()
    private val ordem = mutableListOf<String>()
    private val enviados = mutableListOf<ByteArray>()

    private fun local(titulo: String? = null, valor: String? = null, categoria: Categoria? = null) = object : LeitorLocal {
        override suspend fun extrair(bitmap: Bitmap): GastoLocalExtraido {
            ordem += "local"
            return GastoLocalExtraido(titulo, valor?.let(::BigDecimal), categoria)
        }
    }

    private fun leitura(
        lerLocal: LeitorLocal = local(),
        acesso: AcessoAssinatura = AcessoSemPlanos,
        extrair: suspend (ByteArray) -> GastoExtraidoResponse = { GastoExtraidoResponse("Padaria Real", BigDecimal("23.40"), "ALIMENTACAO") },
    ) = LeituraComprovante(
        consentimento = consentimento,
        extrair = { bytes ->
            ordem += "servidor"
            enviados += bytes
            extrair(bytes)
        },
        acesso = acesso,
        lerLocal = lerLocal,
        comprimir = { jpegOCR },
        registrar = {},
    )

    private val aplicar: AplicarLeitura = { titulo, valor, categoria ->
        ordem += "aplicar"
        rascunho = rascunho.aplicarLeitura(titulo, valor, categoria)
    }

    @Test fun semConsentimentoNaoFazNadaENaoChamaARede() = runTest {
        consentimento.leituraAutomatica = null
        assertNull(leitura(lerLocal = local(titulo = "Padaria")).ler(foto, aplicar))
        consentimento.leituraAutomatica = false
        assertNull(leitura(lerLocal = local(titulo = "Padaria")).ler(foto, aplicar))

        assertEquals(emptyList<String>(), ordem)
        assertEquals(RascunhoGasto(), rascunho)
    }

    @Test fun leituraLocalAplicaAntesDeOServidorResponder() = runTest {
        val resposta = CompletableDeferred<GastoExtraidoResponse>()
        val tarefa = async(start = CoroutineStart.UNDISPATCHED) {
            leitura(lerLocal = local(titulo = "Padaria do aparelho", valor = "10.00"), extrair = { resposta.await() })
                .ler(foto, aplicar)
        }

        assertEquals(listOf("local", "aplicar", "servidor"), ordem)
        assertEquals("Padaria do aparelho", rascunho.titulo)
        assertEquals("10,00", rascunho.valorTexto)

        resposta.complete(GastoExtraidoResponse("Padaria Real", BigDecimal("23.40"), "ALIMENTACAO"))
        assertNull(tarefa.await())
        // A do servidor sobrepõe a local.
        assertEquals("Padaria Real", rascunho.titulo)
        assertEquals("23,40", rascunho.valorTexto)
        assertEquals(Categoria.ALIMENTACAO, rascunho.categoria)
        assertTrue(rascunho.leuComprovante)
    }

    @Test fun campoEditadoNaoESobrescrito() = runTest {
        rascunho = RascunhoGasto().comTitulo("Meu título").comCategoria(Categoria.LAZER)

        leitura(lerLocal = local(titulo = "Do aparelho", categoria = Categoria.COMPRAS)).ler(foto, aplicar)

        assertEquals("Meu título", rascunho.titulo)
        assertEquals(Categoria.LAZER, rascunho.categoria)
        // O que não foi editado entra.
        assertEquals("23,40", rascunho.valorTexto)
        // A leitura nunca marca campo como editado.
        assertFalse(RascunhoGasto.Campo.VALOR in rascunho.camposEditados)
    }

    @Test fun falhaDoServidorComLeituraLocal() = runTest {
        val aviso = leitura(lerLocal = local(valor = "12.50"), extrair = { throw IOException("sem rede") }).ler(foto, aplicar)
        assertEquals("Leitura feita no aparelho. Confira os valores antes de salvar.", aviso)
        assertEquals("12,50", rascunho.valorTexto)
    }

    @Test fun falhaDoServidorSemLeituraLocal() = runTest {
        val aviso = leitura(extrair = { throw APIError.ServerError("Erro no servidor", "r", 500) }).ler(foto, aplicar)
        assertEquals("Não foi possível ler o comprovante. Preencha os campos.", aviso)
    }

    @Test fun assinaturaNecessariaDaOAvisoDeAssinatura() = runTest {
        val aviso = leitura(extrair = { throw APIError.ServerError(APIError.CODIGO_ASSINATURA_NECESSARIA, "r", 403) })
            .ler(foto, aplicar)
        assertEquals(
            "A leitura por IA faz parte da assinatura. Os campos seguem livres para preencher à mão.",
            aviso,
        )
    }

    @Test fun semAcessoNaoChamaNada() = runTest {
        val semAcesso = object : AcessoAssinatura {
            override fun exigirAcesso() = false
            override fun tratarErroDeAcesso(erro: Throwable) = false
        }
        assertEquals(LeituraComprovante.AVISO_ASSINATURA, leitura(acesso = semAcesso).ler(foto, aplicar))
        assertEquals(emptyList<String>(), ordem)
    }

    /** 429 `daily_ai_limit`: o aviso do limite diário, e a leitura local continua nos campos. */
    @Test fun limiteDiarioMantemALeituraLocal() = runTest {
        val aviso = leitura(
            lerLocal = local(titulo = "Posto Shell", valor = "150.00", categoria = Categoria.TRANSPORTE),
            extrair = { throw APIError.ServerError(APIError.CODIGO_LIMITE_DIARIO_IA, "r", 429) },
        ).ler(foto, aplicar)

        assertEquals("Você chegou ao limite de leituras por IA de hoje. Preencha os campos à mão.", aviso)
        assertEquals("Posto Shell", rascunho.titulo)
        assertEquals("150,00", rascunho.valorTexto)
        assertEquals(Categoria.TRANSPORTE, rascunho.categoria)
    }

    /** Cancelada no meio do servidor: nada de aviso, e a resposta que chega depois não escreve. */
    @Test fun cancelamentoNaoViraAvisoENaoEscreve() = runTest {
        val resposta = CompletableDeferred<GastoExtraidoResponse>()
        var avisoDevolvido: String? = "nada ainda"
        val tarefa = async(start = CoroutineStart.UNDISPATCHED) {
            avisoDevolvido = leitura(extrair = { resposta.await() }).ler(foto, aplicar)
        }
        assertEquals(listOf("local", "servidor"), ordem)

        tarefa.cancel()
        resposta.complete(GastoExtraidoResponse("Tarde demais", BigDecimal("99"), "LAZER"))
        tarefa.join()

        assertTrue(tarefa.isCancelled)
        assertEquals("nada ainda", avisoDevolvido)
        assertEquals(RascunhoGasto(), rascunho)
    }

    /** O corpo enviado é a cópia de leitura (o JPEG de 1280 px), não a nota guardada. */
    @Test fun enviaACopiaDeLeitura() = runTest {
        leitura().ler(foto, aplicar)
        assertEquals(1, enviados.size)
        assertTrue(enviados.single().contentEquals(jpegOCR))
    }

    /** Categoria que o app não conhece não é aplicada (o resto é). */
    @Test fun categoriaDesconhecidaDoServidorNaoEntra() = runTest {
        rascunho = RascunhoGasto(categoria = Categoria.OUTROS)
        leitura(extrair = { GastoExtraidoResponse("Hotel", BigDecimal("300"), "HOSPEDAGEM") }).ler(foto, aplicar)
        assertEquals("Hotel", rascunho.titulo)
        assertEquals(Categoria.OUTROS, rascunho.categoria)
    }

    /** Nada do que foi lido vai para o log. */
    @Test fun nadaLidoVaiParaOLog() = runTest {
        ShadowLog.clear()
        LeituraComprovante(
            consentimento = consentimento,
            extrair = { throw IOException("sem rede") },
            lerLocal = local(titulo = "Farmácia Segredo", valor = "77.77"),
            comprimir = { jpegOCR },
        ).ler(foto, aplicar)

        val textos = ShadowLog.getLogs().joinToString("\n") { it.msg.orEmpty() }
        assertFalse(textos.contains("Segredo"))
        assertFalse(textos.contains("77.77"))
        assertFalse(textos.contains("77,77"))
    }
}
