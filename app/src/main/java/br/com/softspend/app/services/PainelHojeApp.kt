package br.com.softspend.app.services

import br.com.softspend.app.models.DiaPainel
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

// Espelho de `Services/PainelHojeApp.swift` do iOS (§3.1 de
// docs/paridade-android.md): monta o `PainelHoje` e o grava. Quem avisa o
// widget é o `PainelHojeAtualizador` (D4), não esta função — assim ela é
// testável sem Glance.

/**
 * Avisa o widget de que o resumo mudou (o `updateAll` do Glance, fase 9c).
 * Os testes usam [Nenhum] ou um falso; o app, o `AvisadorDoGlance` do pacote
 * `widget`, entregue pelo `SoftSpendApp` (este pacote não conhece o Glance).
 */
interface AvisadorDoWidget {
    suspend fun avisar()

    /** Não avisa ninguém (testes e quem não tem widget a avisar). */
    object Nenhum : AvisadorDoWidget {
        override suspend fun avisar() = Unit
    }
}

object PainelHojeApp {

    /**
     * Resumo da viagem já escolhida para o início, com os dias e gastos do
     * [ResumoViagem]. `null` sem usuário ou sem viagem — o chamador decide
     * entre gravar e apagar ([atualizar]).
     *
     * Diferente do iOS, não filtra apagados nem `userId` aqui: a viagem já
     * chega só com o que é vivo e do usuário logado (`observarViagemDoInicio()`
     * do `RepositorioViagens`).
     */
    fun montar(
        viagem: Viagem?,
        userId: String,
        hoje: LocalDate,
    ): PainelHoje? {
        if (userId.isEmpty()) return null
        val escolhida = viagem ?: return null
        val resumo = ResumoViagem(escolhida, hoje)
        return PainelHoje(
            userId = userId,
            cicloId = escolhida.id,
            cidade = escolhida.titulo,
            diaria = resumo.diaria,
            total = resumo.total,
            dias = resumo.dias.map { DiaPainel(it.data, it.gasto) },
        )
    }

    /**
     * Resumo da viagem do início (a que contém hoje; senão a próxima, senão a
     * última — [cicloDoInicio]) escolhida da [viagens]. Mantido para quem já
     * tem a lista; o caminho leve do app passa a viagem escolhida ao [montar].
     */
    fun montar(
        viagens: List<Viagem>,
        userId: String,
        hoje: LocalDate,
        fuso: ZoneId,
    ): PainelHoje? = montar(cicloDoInicio(viagens, hoje, fuso), userId, hoje)

    /**
     * Regrava o resumo da viagem já escolhida, ou o apaga quando o [montar]
     * dá `null` (sem viagem, sem usuário), para o widget não mostrar dado
     * velho. Devolve `true` quando o conteúdo mudou — é quando o widget
     * precisa ser avisado. [aindaVale] vai para o [PainelHoje.gravar]
     * (conferido dentro da trava).
     */
    fun atualizar(
        viagem: Viagem?,
        userId: String,
        hoje: LocalDate,
        arquivo: File,
        aindaVale: () -> Boolean = { true },
    ): Boolean {
        val painel = montar(viagem, userId, hoje) ?: return PainelHoje.apagar(arquivo)
        return PainelHoje.gravar(painel, arquivo, aindaVale)
    }

    /**
     * Versão com a lista de viagens do [atualizar]: escolhe a do início e
     * chama o caminho da viagem já escolhida.
     */
    fun atualizar(
        viagens: List<Viagem>,
        userId: String,
        hoje: LocalDate,
        arquivo: File,
        fuso: ZoneId,
        aindaVale: () -> Boolean = { true },
    ): Boolean = atualizar(cicloDoInicio(viagens, hoje, fuso), userId, hoje, arquivo, aindaVale)
}
