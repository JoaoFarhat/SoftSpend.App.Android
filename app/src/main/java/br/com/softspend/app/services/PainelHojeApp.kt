package br.com.softspend.app.services

import android.content.Context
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
 * Até a 9c não há widget: a implementação do aparelho é [Nenhum].
 */
interface AvisadorDoWidget {
    suspend fun avisar()

    /** Sem widget (fase 9b): não faz nada. */
    object Nenhum : AvisadorDoWidget {
        override suspend fun avisar() = Unit
    }

    companion object {

        /** O avisador do app. A fase 9c troca por um que chama o `updateAll` do widget. */
        @Suppress("UNUSED_PARAMETER")
        fun doAparelho(contexto: Context): AvisadorDoWidget = Nenhum
    }
}

object PainelHojeApp {

    /**
     * Resumo da viagem do início (a que contém hoje; senão a próxima, senão a
     * última — [cicloDoInicio]), com os dias e gastos do [ResumoViagem].
     * `null` sem usuário ou sem viagem — o chamador decide entre gravar e
     * apagar ([atualizar]).
     *
     * Diferente do iOS, não filtra apagados nem `userId` aqui: [viagens] já
     * chega só com o que é vivo e do usuário logado (`observarViagens()` do
     * `RepositorioViagens`).
     */
    fun montar(
        viagens: List<Viagem>,
        userId: String,
        hoje: LocalDate,
        fuso: ZoneId = ZoneId.systemDefault(),
    ): PainelHoje? {
        if (userId.isEmpty()) return null
        val viagem = cicloDoInicio(viagens, hoje, fuso) ?: return null
        val resumo = ResumoViagem(viagem, hoje, fuso)
        return PainelHoje(
            userId = userId,
            cicloId = viagem.id,
            cidade = viagem.titulo,
            diaria = resumo.diaria,
            dias = resumo.dias.map { DiaPainel(it.data, it.gasto) },
        )
    }

    /**
     * Regrava o resumo, ou o apaga quando o [montar] dá `null` (sem viagem,
     * sem usuário), para o widget não mostrar dado velho. Devolve `true`
     * quando o conteúdo mudou — é quando o widget precisa ser avisado.
     * [aindaVale] vai para o [PainelHoje.gravar] (conferido dentro da trava).
     */
    fun atualizar(
        viagens: List<Viagem>,
        userId: String,
        hoje: LocalDate,
        arquivo: File,
        fuso: ZoneId = ZoneId.systemDefault(),
        aindaVale: () -> Boolean = { true },
    ): Boolean {
        val painel = montar(viagens, userId, hoje, fuso) ?: return PainelHoje.apagar(arquivo)
        return PainelHoje.gravar(painel, arquivo, aindaVale)
    }
}
