package br.com.softspend.app.scenes

import br.com.softspend.app.services.InterpretadorComprovante
import br.com.softspend.app.tema.formatarBRL
import java.math.BigDecimal

/** Rótulos dos botões repetidos da conferência: cada um diz qual compra ele altera. */
object RotulosFatura {
    fun marcar(descricao: String, valor: BigDecimal, marcada: Boolean): String =
        rotulo(if (marcada) "Desmarcar" else "Marcar", descricao, valor)

    fun confirmar(descricao: String, valor: BigDecimal): String = rotulo("Confirmar", descricao, valor)

    fun desvincular(descricao: String, valor: BigDecimal): String = rotulo("Desvincular", descricao, valor)

    fun vincularDeNovo(descricao: String, valor: BigDecimal): String = rotulo("Vincular de novo", descricao, valor)

    private fun rotulo(acao: String, descricao: String, valor: BigDecimal): String =
        "$acao compra ${InterpretadorComprovante.formatarTitulo(descricao)}, ${formatarBRL(valor)}"
}
