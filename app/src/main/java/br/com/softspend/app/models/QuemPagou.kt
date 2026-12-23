package br.com.softspend.app.models

/**
 * Quem pagou o gasto (o `pago_por` do servidor, `docs/quem-pagou.md` do
 * backend). Só app Android por enquanto. [valorServidor] é o texto cru do
 * fio e da coluna `gasto.pagoPor`; [rotulo] é o mesmo do relatório PDF/CSV.
 *
 * "Não informado" não é um caso do enum: é `null` (marca ausente, `null` do
 * servidor ou texto que o app não conhece).
 */
enum class QuemPagou(val valorServidor: String, val rotulo: String) {
    PROPRIO("PROPRIO", "Do próprio bolso"),
    EMPRESA("EMPRESA", "Cartão da empresa"),
    ADIANTAMENTO("ADIANTAMENTO", "Adiantamento"),
    ;

    companion object {
        /** O texto cru lido sem quebrar: `null`, vazio ou desconhecido viram `null` ("não informado"). */
        fun deValorServidor(valor: String?): QuemPagou? = entries.firstOrNull { it.valorServidor == valor }
    }
}

/**
 * A marca na criação e na edição do gasto (no molde do [MoedaDoGasto]).
 *
 * - [NaoMexeu] (o padrão): o gasto fica com a marca que tem, e o `PUT` não
 *   leva a chave `pago_por` (o servidor mantém a gravada, inclusive uma posta
 *   em outro aparelho).
 * - [Marcar]: a pessoa escolheu; `null` = voltou a "não informado". Liga o
 *   `pagoPorMexido`, mesmo que o valor seja o mesmo de antes.
 */
sealed interface MarcaQuemPagou {
    fun aplicar(gasto: GastosDia): GastosDia

    data object NaoMexeu : MarcaQuemPagou {
        override fun aplicar(gasto: GastosDia) = gasto
    }

    data class Marcar(val quemPagou: QuemPagou?) : MarcaQuemPagou {
        override fun aplicar(gasto: GastosDia) =
            gasto.copy(pagoPor = quemPagou?.valorServidor, pagoPorMexido = true)
    }
}
