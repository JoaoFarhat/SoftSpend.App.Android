package br.com.softspend.app.services

import br.com.softspend.app.models.EstadoViagem
import br.com.softspend.app.models.ResumoViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.models.cicloDoInicio
import br.com.softspend.app.models.nomeCidade
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

// Porta pura de `Services/LembreteFimDoDia.swift` do iOS: decide os lembretes,
// mas não agenda nem mostra notificação. O repositório entrega só viagens
// vivas do usuário, com dias e gastos vivos (`RepositorioViagens.paraViagem`).
object LembreteFimDoDia {

    /** Um lembrete a agendar na noite de [dia], às [hora]:00 no fuso do cálculo. */
    data class LembretePlanejado(
        val id: String,
        val dia: LocalDate,
        val hora: Int,
        val titulo: String,
        val corpo: String,
    )

    /**
     * `yyyy-MM-dd` no calendário ISO, qualquer que seja o idioma ou o
     * calendário do aparelho (o mesmo formato da `AvisoDiaria.chave`).
     */
    private val FORMATO_ID: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
        .withChronology(IsoChronology.INSTANCE)
        .withResolverStyle(ResolverStyle.STRICT)

    /**
     * Lembretes das noites da viagem que o início mostra, de hoje até
     * [maxDias] dias da viagem à frente. Hoje só entra antes das [hora]:00 —
     * na hora exata ainda entra — e um dia com pelo menos um gasto não recebe
     * lembrete. O teto é contado antes de tirar os dias com gasto, como no iOS.
     */
    fun planejar(
        viagens: List<Viagem>,
        agora: Instant,
        fuso: ZoneId,
        hora: Int = 20,
        maxDias: Int = 14,
    ): List<LembretePlanejado> {
        if (maxDias <= 0 || hora !in 0..23) return emptyList()

        val hoje = agora.atZone(fuso).toLocalDate()
        val viagem = cicloDoInicio(viagens, hoje, fuso) ?: return emptyList()
        val resumo = ResumoViagem(viagem, hoje)
        if (resumo.estado !is EstadoViagem.Durante) return emptyList()

        val diasComGasto = viagem.dias.filter { it.gastos.isNotEmpty() }.map { it.data }.toSet()
        val cidade = nomeCidade(viagem.titulo)
        val titulo = "Você não lançou nada hoje em $cidade"
        val corpo = "Lance agora para a diária e o relatório ficarem certos."

        return resumo.dias.asSequence()
            .filter { !it.data.isBefore(hoje) }
            .take(maxDias)
            .filterNot { it.data == hoje && passouDaHora(agora, hoje, hora, fuso) }
            .filterNot { it.data in diasComGasto }
            .map { dia ->
                LembretePlanejado(
                    id = "lembrete-${viagem.id}-${FORMATO_ID.format(dia.data)}",
                    dia = dia.data,
                    hora = hora,
                    titulo = titulo,
                    corpo = corpo,
                )
            }
            .toList()
    }

    /** `true` quando [agora] já passou das [hora]:00 do próprio [hoje]; no instante exato ainda não passou. */
    private fun passouDaHora(agora: Instant, hoje: LocalDate, hora: Int, fuso: ZoneId): Boolean {
        val limite = hoje.atTime(hora, 0).atZone(fuso).toInstant()
        return agora.isAfter(limite)
    }
}
