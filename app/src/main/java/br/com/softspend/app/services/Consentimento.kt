package br.com.softspend.app.services

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * A resposta da pessoa à leitura automática de comprovante ou fatura pelo
 * Claude (Anthropic) — o `Consentimento` de `Services/LancamentoGasto.swift` do iOS
 * (docs/comprovante-android.md §5.4). Exigência da LGPD: sem `true`, a foto ou
 * o arquivo nunca sai para leitura.
 *
 * Mora nas SharedPreferences `softspend` (as do tema), com as chaves do iOS.
 * O `apagarDadosLocais` limpa as preferências: excluir a conta zera o consentimento.
 */
interface Consentimento {
    /** `null` = ainda não perguntado; `true` = permitiu; `false` = "Agora não". */
    var leituraAutomatica: Boolean?

    /** `true` = o aviso da primeira fatura foi aceito com "Continuar" ("Agora não" não grava). */
    var avisoFatura: Boolean

    companion object {
        const val CHAVE = "consentimentoLeituraAutomatica"
        const val CHAVE_AVISO_FATURA = "consentimentoAvisoFatura"
    }
}

/** O [Consentimento] nas SharedPreferences do app. */
class ConsentimentoSalvo(private val preferencias: SharedPreferences) : Consentimento {
    constructor(contexto: Context) : this(contexto.getSharedPreferences(TemaSalvo.ARQUIVO, Context.MODE_PRIVATE))

    override var leituraAutomatica: Boolean?
        get() = if (preferencias.contains(Consentimento.CHAVE)) preferencias.getBoolean(Consentimento.CHAVE, false) else null
        set(valor) = preferencias.edit {
            if (valor == null) remove(Consentimento.CHAVE) else putBoolean(Consentimento.CHAVE, valor)
        }

    override var avisoFatura: Boolean
        get() = preferencias.getBoolean(Consentimento.CHAVE_AVISO_FATURA, false)
        set(valor) = preferencias.edit { putBoolean(Consentimento.CHAVE_AVISO_FATURA, valor) }
}

/** Consentimento em memória (testes e telas de prévia). */
class ConsentimentoEmMemoria(
    override var leituraAutomatica: Boolean? = null,
    override var avisoFatura: Boolean = false,
) : Consentimento
