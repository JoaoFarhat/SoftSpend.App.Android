package br.com.softspend.app.widget

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/** A escolha do tamanho da linha de valor do widget, com a largura estimada em dp. */
class TamanhoDoValorTest {

    /** Os dois textos do enunciado nos dois tamanhos e nas duas escalas pedidas. */
    @Test fun matrizDosValoresNasLargurasEEscalas() {
        data class Caso(val texto: String, val largura: Int, val escala: Float, val esperado: Int)

        val casos = listOf(
            Caso("R$ 45,00", 86, 1.0f, 15),
            Caso("R$ 45,00", 86, 2.0f, 15),
            Caso("R$ 45,00", 160, 1.0f, 22),
            Caso("R$ 45,00", 160, 2.0f, 15),
            Caso("R$ 12.345,67", 86, 1.0f, 15),
            Caso("R$ 12.345,67", 86, 2.0f, 15),
            Caso("R$ 12.345,67", 160, 1.0f, 22),
            Caso("R$ 12.345,67", 160, 2.0f, 15),
        )

        for (caso in casos) {
            assertEquals(
                "${caso.texto} em ${caso.largura} dp com fonte ×${caso.escala}",
                caso.esperado.sp,
                tamanhoDoValor(caso.texto, caso.largura.dp, caso.escala),
            )
        }
    }

    @Test fun usa22SpQuandoEleCabe() {
        assertEquals(22.sp, tamanhoDoValor("R$ 45,00", 106.dp, 1.0f))
    }

    @Test fun caiPara18SpQuando22NaoCabe() {
        // 8 × 0,6 × 18 = 86,4 dp; 22 sp estimaria 105,6 dp.
        assertEquals(18.sp, tamanhoDoValor("R$ 45,00", 100.dp, 1.0f))
    }

    @Test fun caiPara15SpQuando18TambemNaoCabe() {
        // Em 86 dp faltam 0,4 dp para 18 sp; 15 sp estima 72 dp e cabe.
        assertEquals(15.sp, tamanhoDoValor("R$ 45,00", 86.dp, 1.0f))
    }

    @Test fun nuncaDesceAbaixoDe15Sp() {
        assertEquals(15.sp, tamanhoDoValor("R$ 12.345,67", 86.dp, 1.0f))
        assertEquals(15.sp, tamanhoDoValor("R$ 12.345,67", 40.dp, 2.0f))
    }

    @Test fun aEscalaDaFonteEntraNaLargura() {
        // Com fonte ×2, 18 sp estimaria 172,8 dp e 15 sp estima 144 dp.
        assertEquals(15.sp, tamanhoDoValor("R$ 45,00", 160.dp, 2.0f))
    }
}
