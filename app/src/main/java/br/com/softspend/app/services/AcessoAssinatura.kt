package br.com.softspend.app.services

import br.com.softspend.app.network.APIError

/**
 * A costura da assinatura que a leitura por IA e a fatura consultam (o
 * `exigirAcesso`/`tratarErroDeAcesso` do `AssinaturaViewModel` do iOS;
 * docs/comprovante-android.md D9). A fase 8 liga a tela de planos aqui.
 */
interface AcessoAssinatura {
    /** Pode usar a IA agora? `false` = devolve o aviso de assinatura sem chamar a rede. */
    fun exigirAcesso(): Boolean

    /** O erro é o `403 subscription_required`? (a fase 8 abre os planos daqui). */
    fun tratarErroDeAcesso(erro: Throwable): Boolean
}

/**
 * Fase 5 (D9): sem o app de planos, [exigirAcesso] é sempre `true` e o
 * `403 subscription_required` vira só o aviso.
 */
object AcessoSemPlanos : AcessoAssinatura {
    override fun exigirAcesso(): Boolean = true
    override fun tratarErroDeAcesso(erro: Throwable): Boolean = erro is APIError && erro.assinaturaNecessaria
}
