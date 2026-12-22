package br.com.softspend.app.services

import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.QuemPagou
import java.math.BigDecimal

/**
 * Quanto a pessoa tem a receber de volta na viagem: a mesma conta do
 * `CicloResponse.a_reembolsar` do servidor (`docs/quem-pagou.md`), feita no
 * aparelho para valer sem internet e com gasto ainda não enviado (o valor do
 * servidor não é guardado).
 *
 * Soma o [GastosDia.valor] **em reais** (nunca o `valorOriginal` de um gasto
 * em outra moeda) dos gastos marcados [QuemPagou.PROPRIO] que não foram
 * apagados. Sem marca, com marca desconhecida, `EMPRESA` ou `ADIANTAMENTO`,
 * o gasto não entra. Só cálculo, em [BigDecimal]; nada vai para log.
 */
object ReembolsoDaViagem {
    fun aReembolsar(gastos: Iterable<GastosDia>): BigDecimal =
        gastos.asSequence()
            .filter { it.deletadoEm == null && it.quemPagou == QuemPagou.PROPRIO }
            .fold(BigDecimal.ZERO) { total, gasto -> total.add(gasto.valor) }
}
