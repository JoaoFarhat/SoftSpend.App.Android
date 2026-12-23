package br.com.softspend.app.models

import br.com.softspend.app.network.CotacaoSugerida
import br.com.softspend.app.services.GastoEmMoeda
import br.com.softspend.app.services.LimiteTexto
import br.com.softspend.app.services.LimiteValor
import br.com.softspend.app.services.MoedaNaTela
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

// A parte sem foto do `Services/LancamentoGasto.swift` e do
// `ConfirmarGastoView.swift` do iOS (docs/telas-android.md §4.1 e §7.5): pura,
// sem Android, para rodar como teste de unidade no PC.

/** Quanto ainda dá para gastar hoje depois de um gasto de [valor] (`livreHoje − valor`). Negativo = passa da diária. */
fun sobraDepois(valor: BigDecimal, resumo: ResumoViagem): BigDecimal = resumo.livreHoje.subtract(valor)

/** 43.10 → "43,10", como o campo de valor mostra (`textoValorBRL` do iOS). */
fun textoValorBRL(valor: BigDecimal): String = formatarValorSemSimbolo(valor)

/**
 * Um dia por data (`diasValidos` do iOS): com duplicata antiga ainda no
 * aparelho, fica o que já está no servidor (ou o que tem mais gastos), para o
 * gasto não ir para a cópia. Do primeiro ao último dia.
 */
fun diasValidos(viagem: Viagem?): List<Dia> =
    viagem?.dias.orEmpty()
        .groupBy { it.data }
        .values
        .map { mesmos -> mesmos.maxWith(compareBy<Dia>({ if (it.backendId != null) 1 else 0 }, { it.gastos.size })) }
        .sortedBy { it.data }

/** O dia da viagem que cai em [hoje]; senão o primeiro dia (`diaDeHoje` do iOS). */
fun diaDeHoje(viagem: Viagem?, hoje: LocalDate): Dia? {
    val dias = diasValidos(viagem)
    return dias.firstOrNull { it.data == hoje } ?: dias.firstOrNull()
}

/**
 * O gasto sendo lançado ou editado (`RascunhoGasto` do iOS, sem a parte do
 * comprovante, que é da fase 5). Imutável: o ViewModel troca a cópia.
 */
data class RascunhoGasto(
    val titulo: String = "",
    val valorTexto: String = "",
    val categoria: Categoria = Categoria.ALIMENTACAO,
    /** Dia escolhido (id local); `null` = "Escolher". */
    val diaId: UUID? = null,
    /** Gasto em edição; `null` = gasto novo. */
    val gastoId: UUID? = null,
    /** Valor e data do dia do gasto antes da edição (já contados no resumo de hoje). */
    val valorOriginal: BigDecimal = BigDecimal.ZERO,
    val dataOriginal: LocalDate? = null,
    /** Campos que a pessoa digitou: a leitura do comprovante (fase 5) não os sobrescreve. */
    val camposEditados: Set<Campo> = emptySet(),
    /** Aviso do salvamento, em `alertaTexto` acima da Descrição. */
    val aviso: String? = null,
    val salvando: Boolean = false,
    /** Algum resultado da leitura do comprovante já preencheu os campos (fase 5). */
    val leuComprovante: Boolean = false,
    /** Código ISO da moeda em que [valorTexto] está. Real = gasto em reais, sem cotação. Muda só por [trocarMoeda]. */
    val moeda: String = MoedaNaTela.REAL,
    /** Campo da cotação (reais por 1 unidade da moeda), como aparece na tela. */
    val cotacaoTexto: String = "",
    /** A pessoa digitou a cotação (ou ela veio guardada no gasto em edição): a sugestão que chega depois não a troca. */
    val cotacaoFixada: Boolean = false,
    val origemCotacao: OrigemCotacao? = null,
    /** Moeda, valor nela e cotação do gasto em edição, como estavam (só gasto em outra moeda). */
    val moedaGuardada: MoedaGuardada? = null,
    /** Quem pagou quando o formulário abriu: a do gasto ao editar; `null` ao lançar. */
    val quemPagouInicial: QuemPagou? = null,
    /** O que está escolhido no seletor "Quem pagou"; `null` = "Não informado". */
    val quemPagou: QuemPagou? = null,
) {
    enum class Campo { TITULO, VALOR, CATEGORIA }

    /** De onde veio a cotação que está no campo. */
    sealed interface OrigemCotacao {
        /** Sugestão do servidor (Banco Central), com o dia da PTAX quando ele veio legível. */
        data class BancoCentral(val data: LocalDate?) : OrigemCotacao

        /** A busca falhou: a última usada nesta moeda. */
        data object UltimaUsada : OrigemCotacao

        /** Digitada pela pessoa. */
        data object Digitada : OrigemCotacao

        /** A do gasto em edição, sem buscar de novo. */
        data object Guardada : OrigemCotacao
    }

    /** Os três dados de moeda de um gasto já salvo em outra moeda. */
    data class MoedaGuardada(val moeda: String, val valor: BigDecimal, val cotacao: BigDecimal)

    val editando: Boolean get() = gastoId != null

    val emReais: Boolean get() = moeda == MoedaNaTela.REAL

    /** O número digitado, na moeda escolhida: "43,10", "43.10" ou "R$ 1.183" → 2 casas. Inválido vale 0. */
    val valorDigitado: BigDecimal get() = lerValorDigitado(valorTexto) ?: BigDecimal.ZERO

    /** Cotação do campo; `null` em reais ou com o campo vazio, zero ou ilegível. */
    val cotacao: BigDecimal? get() = if (emReais) null else MoedaNaTela.lerCotacao(cotacaoTexto)

    /**
     * O valor em reais — o que vai para o total, a diária e o teto. Em outra
     * moeda, `valorDigitado × cotacao` (2 casas); sem cotação, 0.
     */
    val valor: BigDecimal
        get() {
            if (emReais) return valorDigitado
            val cotacao = this.cotacao
            // Edição sem mexer em moeda, valor e cotação: fica o valor em reais
            // guardado. O servidor aceita 1 centavo de diferença na conta, e
            // recalcular mudaria o total da viagem numa edição só do título.
            val guardada = moedaGuardada
            if (guardada != null && cotacao != null && guardada.moeda == moeda &&
                guardada.valor.compareTo(valorDigitado) == 0 && guardada.cotacao.compareTo(cotacao) == 0
            ) {
                return valorOriginal
            }
            return GastoEmMoeda.converter(valorDigitado, cotacao) ?: BigDecimal.ZERO
        }

    /** Outra moeda sem cotação válida: o Salvar fica desligado. */
    val faltaCotacao: Boolean get() = !emReais && cotacao == null

    /** O que vai para o repositório; `null` em outra moeda sem cotação (não grava). */
    val moedaDoGasto: MoedaDoGasto?
        get() {
            if (emReais) return MoedaDoGasto.Reais
            val cotacao = this.cotacao ?: return null
            return MoedaDoGasto.Definir(moeda, valorDigitado, cotacao)
        }

    /** Descrição não vazia + cotação (em outra moeda) + valor original e valor em reais nos tetos + dia escolhido + não salvando. */
    val podeSalvar: Boolean
        get() = titulo.isNotBlank() &&
            !faltaCotacao &&
            valor > BigDecimal.ZERO &&
            valorDigitado <= LimiteValor.MAXIMO_ORIGINAL &&
            valor <= LimiteValor.MAXIMO &&
            diaId != null &&
            !salvando

    /** Motivo de o Salvar estar desligado quando o valor passa de um teto do servidor. */
    val erroValor: String?
        get() = when {
            textoDeValorPassaDoLimite(valorTexto) -> LimiteValor.MENSAGEM
            valorDigitado > LimiteValor.MAXIMO_ORIGINAL && !emReais -> LimiteValor.MENSAGEM_ORIGINAL
            valor > LimiteValor.MAXIMO -> LimiteValor.MENSAGEM
            else -> null
        }

    /** Edição feita pela pessoa (`marcarEditado` do iOS). */
    fun marcarEditado(campo: Campo): RascunhoGasto = copy(camposEditados = camposEditados + campo)

    fun comTitulo(texto: String): RascunhoGasto = copy(titulo = LimiteTexto.cortarTitulo(texto)).marcarEditado(Campo.TITULO)
    fun comValor(texto: String): RascunhoGasto = copy(valorTexto = texto).marcarEditado(Campo.VALOR)
    fun comCategoria(nova: Categoria): RascunhoGasto = copy(categoria = nova).marcarEditado(Campo.CATEGORIA)
    fun comQuemPagou(nova: QuemPagou?): RascunhoGasto = copy(quemPagou = nova)

    /**
     * O que vai para o repositório: [MarcaQuemPagou.Marcar] só quando a
     * escolha é diferente da que o formulário abriu; escolher a mesma opção
     * (ou não tocar no seletor) é [MarcaQuemPagou.NaoMexeu], e o `PUT` sai
     * sem `pago_por`.
     */
    val marcaQuemPagou: MarcaQuemPagou
        get() = if (quemPagou == quemPagouInicial) MarcaQuemPagou.NaoMexeu else MarcaQuemPagou.Marcar(quemPagou)

    /**
     * O que a leitura do comprovante pode preencher (o `aplicar` do iOS,
     * docs/comprovante-android.md §5.3): título não vazio (cortado no limite
     * do servidor), valor > 0 e categoria — cada um só se a pessoa ainda não o
     * editou. A leitura nunca marca campo como editado.
     */
    fun aplicarLeitura(titulo: String?, valor: BigDecimal?, categoria: Categoria?): RascunhoGasto {
        var r = this
        if (!titulo.isNullOrEmpty() && Campo.TITULO !in camposEditados) {
            r = r.copy(titulo = LimiteTexto.titulo(titulo), leuComprovante = true)
        }
        if (valor != null && valor > BigDecimal.ZERO && Campo.VALOR !in camposEditados) {
            r = r.copy(valorTexto = textoValorBRL(valor), leuComprovante = true)
        }
        if (categoria != null && Campo.CATEGORIA !in camposEditados) {
            r = r.copy(categoria = categoria)
        }
        return r
    }

    /**
     * Marca o salvamento como em andamento (`iniciarSalvamento` do iOS).
     * `null` se já estava salvando ou se ainda não dá para salvar: o segundo
     * toque é ignorado.
     */
    fun iniciarSalvamento(): RascunhoGasto? = if (podeSalvar) copy(salvando = true, aviso = null) else null

    // MARK: Moeda e cotação

    /**
     * Troca a moeda do valor digitado (o `trocarMoeda` do iOS). Real limpa a
     * cotação (o gasto salva sem os três campos); outra moeda zera a cotação
     * para a sugestão chegar. O número digitado fica: a pessoa escolheu a
     * moeda dele. Moeda fora da lista vira Real.
     */
    fun trocarMoeda(codigo: String): RascunhoGasto {
        val nova = MoedaNaTela.codigoValido(codigo)
        if (nova == moeda) return this
        return copy(moeda = nova, cotacaoTexto = "", cotacaoFixada = false, origemCotacao = null)
    }

    /** Cotação digitada: fica fixa, a sugestão que chegar depois não a troca. */
    fun editarCotacao(texto: String): RascunhoGasto = copy(
        cotacaoTexto = texto.take(MoedaNaTela.MAX_CARACTERES_COTACAO),
        cotacaoFixada = true,
        origemCotacao = OrigemCotacao.Digitada,
    )

    /** Em outra moeda, sem cotação fixada e com o campo vazio: a tela pede a sugestão. */
    val precisaDeSugestao: Boolean get() = !emReais && !cotacaoFixada && cotacaoTexto.isEmpty()

    /**
     * A resposta da busca na moeda [moedaDaBusca]: a [sugestao] do servidor
     * ou, sem ela (a busca falhou), a [ultimaUsada] nesta moeda; sem nenhuma,
     * o campo fica vazio para a pessoa digitar. Cotação fixada (digitada ou
     * guardada) ou moeda trocada no meio: nada muda.
     */
    fun receberSugestao(moedaDaBusca: String, sugestao: CotacaoSugerida?, ultimaUsada: BigDecimal?): RascunhoGasto {
        if (cotacaoFixada || moedaDaBusca != moeda || emReais) return this
        if (sugestao != null && sugestao.cotacao > BigDecimal.ZERO) {
            return copy(
                cotacaoTexto = MoedaNaTela.textoCotacao(sugestao.cotacao),
                origemCotacao = OrigemCotacao.BancoCentral(sugestao.data),
            )
        }
        if (ultimaUsada != null && ultimaUsada > BigDecimal.ZERO) {
            return copy(cotacaoTexto = MoedaNaTela.textoCotacao(ultimaUsada), origemCotacao = OrigemCotacao.UltimaUsada)
        }
        return this
    }

    companion object {
        /**
         * O rascunho de quem abre "Editar" no detalhe do gasto: com a moeda, o
         * valor nela e a cotação guardados, sem buscar a cotação de novo. Sem
         * os três juntos, em reais.
         */
        fun editando(gasto: Gasto, dataDoDia: LocalDate): RascunhoGasto {
            val base = RascunhoGasto(
                titulo = gasto.titulo,
                valorTexto = textoValorBRL(gasto.valor),
                categoria = gasto.categoria,
                diaId = gasto.diaId,
                gastoId = gasto.id,
                valorOriginal = gasto.valor,
                dataOriginal = dataDoDia,
                quemPagouInicial = gasto.quemPagou,
                quemPagou = gasto.quemPagou,
            )
            val codigo = GastoEmMoeda.moeda(gasto.moedaOriginal)?.codigo
            val original = gasto.valorOriginal
            val cotacao = gasto.cotacao
            if (codigo == null || codigo == MoedaNaTela.REAL || original == null || cotacao == null ||
                cotacao <= BigDecimal.ZERO
            ) {
                return base
            }
            return base.copy(
                valorTexto = textoValorBRL(original),
                moeda = codigo,
                cotacaoTexto = MoedaNaTela.textoCotacao(cotacao),
                cotacaoFixada = true,
                origemCotacao = OrigemCotacao.Guardada,
                moedaGuardada = MoedaGuardada(codigo, original, cotacao),
            )
        }

        /**
         * O rascunho de "Lançar de novo": copia descrição, valor e categoria,
         * mas nasce gasto novo (`gastoId` e `diaId` vazios) e sem nenhum campo
         * marcado como digitado — a leitura da nota ainda pode trocá-los. Em
         * outra moeda vêm a moeda e o valor nela; a cotação é pedida de novo.
         */
        fun copiando(gasto: Gasto): RascunhoGasto {
            val codigo = GastoEmMoeda.moeda(gasto.moedaOriginal)?.codigo
            val original = gasto.valorOriginal
            val emOutraMoeda = codigo != null && codigo != MoedaNaTela.REAL && original != null
            return RascunhoGasto(
                titulo = gasto.titulo,
                valorTexto = textoValorBRL(if (emOutraMoeda) original else gasto.valor),
                categoria = gasto.categoria,
                moeda = if (emOutraMoeda) codigo else MoedaNaTela.REAL,
            )
        }
    }
}

/** A faixa da diária do Lançar (§7.5): só durante a viagem e só para o dia de hoje. */
sealed interface FaixaDiaria {
    /** "Hoje ainda sobra **{BRL}** depois deste" (`ok`/`okFundo`). */
    data class Sobra(val valor: BigDecimal) : FaixaDiaria

    /** "Passa **{BRL}** da diária" (`alertaTexto`/`alertaFundo`). */
    data class Passa(val valor: BigDecimal) : FaixaDiaria
}

/**
 * A faixa da diária (`faixaSobra` do `ConfirmarGastoView.swift`): durante a
 * viagem e com o dia de hoje escolhido. Na edição, o valor antigo já está no
 * total de hoje: desconta [RascunhoGasto.valorOriginal] se o dia original
 * também era hoje.
 */
fun faixaDaDiaria(viagem: Viagem?, hoje: LocalDate, rascunho: RascunhoGasto, dataEscolhida: LocalDate?): FaixaDiaria? {
    val resumo = ResumoViagem(viagem, hoje)
    if (resumo.estado !is EstadoViagem.Durante) return null
    if (dataEscolhida != hoje) return null
    val jaContado = if (rascunho.dataOriginal == hoje) rascunho.valorOriginal else BigDecimal.ZERO
    val sobra = sobraDepois(rascunho.valor.subtract(jaContado), resumo)
    return if (sobra < BigDecimal.ZERO) FaixaDiaria.Passa(sobra.negate()) else FaixaDiaria.Sobra(sobra)
}
