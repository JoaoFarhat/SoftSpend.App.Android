package br.com.softspend.app.viewmodels

import br.com.softspend.app.models.FormularioViagem
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.services.ComparacaoViagens
import br.com.softspend.app.tema.formatarBRLCurto
import br.com.softspend.app.tema.formatarValorSemSimbolo
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/**
 * Estado da linha "Nas suas últimas viagens: R$ 175 por dia" da Nova viagem
 * (`ViewModels/SugestaoDiariaNovaViagem.swift` do iOS). Puro, sem Android: a
 * tela só mostra o texto e o toque; a leitura acontece uma vez e erro de
 * leitura vira ausência de sugestão, nunca aviso no formulário.
 */
class SugestaoDiariaNovaViagem(
    usada: Boolean = false,
) {
    /** Sugestão calculada; `null` esconde a linha. */
    var diaria: BigDecimal? = null
        private set

    /** Depois do "Usar" a linha não volta, mesmo se a pessoa apagar o campo. */
    var usada: Boolean = usada
        private set

    /** Calcula uma vez a partir das viagens já lidas do aparelho. */
    fun carregar(viagens: List<Viagem>, hoje: LocalDate) {
        diaria = ComparacaoViagens.sugestaoDiaria(viagens, hoje)
    }

    /**
     * Lê as viagens uma vez e calcula. Como no iOS, erro de leitura só esconde
     * a linha; cancelamento continua cancelamento e é relançado.
     */
    suspend fun carregar(hoje: LocalDate, lerViagens: suspend () -> List<Viagem>) {
        val viagens = try {
            lerViagens()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diaria = null
            return
        }
        carregar(viagens, hoje)
    }

    fun visivel(criando: Boolean, diariaTexto: String): Boolean =
        criando && !usada && diaria != null && diariaTexto.isEmpty()

    /** Texto da linha quando ela deve aparecer; `null` quando não deve. */
    fun texto(criando: Boolean, diariaTexto: String): String? {
        val valor = diaria
        if (!visivel(criando, diariaTexto) || valor == null) return null
        return "Nas suas últimas viagens: ${formatarBRLCurto(valor)} por dia"
    }

    /**
     * Botão "Usar": aplica pela [FormularioViagem.editarDiaria], como se a
     * pessoa tivesse digitado — mudar as datas depois recalcula o total pela
     * diária. Só preenche campo vazio; digitação da pessoa nunca é sobrescrita.
     */
    fun usar(form: FormularioViagem): FormularioViagem {
        val valor = diaria ?: return form
        if (form.diariaTexto.isNotEmpty()) return form
        val novo = form.editarDiaria(formatarValorSemSimbolo(valor))
        usada = true
        return novo
    }
}
