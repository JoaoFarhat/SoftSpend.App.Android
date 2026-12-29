package br.com.softspend.app.services

import br.com.softspend.app.models.Gasto
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.QuemPagou
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.ehCompartilhada
import java.math.BigDecimal

/**
 * Quanto a pessoa logada tem a receber de volta na viagem: a mesma conta do
 * `CicloResponse.a_reembolsar` do servidor (`docs/quem-pagou.md`), feita no
 * aparelho para valer sem internet e com gasto ainda não enviado (o valor do
 * servidor não é guardado). Na viagem compartilhada, quem monta a lista filtra
 * antes com [ehMeu]: os gastos lançados por outra conta não somam nem fazem a
 * linha "A reembolsar" aparecer.
 *
 * Soma o [GastosDia.valor] **em reais** (nunca o `valorOriginal` de um gasto
 * em outra moeda) dos gastos marcados [QuemPagou.PROPRIO] que não foram
 * apagados. Sem marca, com marca desconhecida, `EMPRESA` ou `ADIANTAMENTO`,
 * o gasto não entra. Só cálculo, em [BigDecimal]; nada vai para log.
 */
object ReembolsoDaViagem {
    /**
     * O gasto foi lançado pela conta logada. Com [meuId] ainda desconhecido,
     * só a viagem não compartilhada tem gasto meu; na compartilhada a conta
     * espera o id em vez de arriscar somar gasto de outra pessoa.
     * Com o id conhecido: `lancadoPor` preenchido só é meu quando é igual a [meuId];
     * `lancadoPor` nulo é meu quando ainda não subiu deste aparelho
     * ([Gasto.backendId] `null`) ou quando a pessoa é a dona — gasto antigo,
     * de antes do compartilhamento.
     */
    fun ehMeu(gasto: Gasto, viagem: Viagem, meuId: String?): Boolean {
        if (meuId == null) return !viagem.ehCompartilhada
        val autor = gasto.lancadoPor
        return if (autor == null) {
            gasto.backendId == null || !viagem.ehConvidado
        } else {
            autor == meuId
        }
    }

    fun aReembolsar(gastos: Iterable<GastosDia>): BigDecimal =
        gastos.asSequence()
            .filter { it.deletadoEm == null && it.quemPagou == QuemPagou.PROPRIO }
            .fold(BigDecimal.ZERO) { total, gasto -> total.add(gasto.valor) }

    /**
     * A soma para o [Gasto] do domínio (o da tela, que já só tem gastos
     * vivos; a autoria é filtrada por quem chama): o [Gasto.valor] em reais
     * dos marcados `PROPRIO`.
     */
    @JvmName("aReembolsarDoDominio")
    fun aReembolsar(gastos: Iterable<Gasto>): BigDecimal =
        gastos.asSequence()
            .filter { it.quemPagou == QuemPagou.PROPRIO }
            .fold(BigDecimal.ZERO) { total, gasto -> total.add(gasto.valor) }

    /**
     * Há a linha "A reembolsar" na tela: algum gasto da lista recebida tem
     * marca. Na viagem compartilhada, quem chama já filtrou os meus com [ehMeu].
     */
    fun temMarca(gastos: Iterable<Gasto>): Boolean = gastos.any { it.quemPagou != null }
}
