package br.com.softspend.app.services

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Costuras falsas do aviso de diária (fase 6a): guarda em memória, notificador
// que só anota e permissão com resposta escolhida pelo teste.

internal class GuardaAvisosEmMemoria(ativos: Boolean = true) : GuardaAvisos {
    private val _ativos = MutableStateFlow(ativos)
    override val ativos: StateFlow<Boolean> = _ativos
    val chaves = mutableSetOf<String>()
    override var permissaoPedida: Boolean = false

    override fun gravarAtivos(ativos: Boolean) {
        _ativos.value = ativos
    }

    override fun avisados(): Set<String> = chaves.toSet()

    override fun registrar(chaves: Set<String>) {
        val todas = AvisoDiaria.podar(this.chaves + chaves)
        this.chaves.clear()
        this.chaves += todas
    }

    override fun esquecer(chaves: Set<String>) {
        this.chaves -= chaves
    }
}

internal class NotificadorFalso : NotificadorDeAvisos {
    val enviadas = mutableListOf<Pair<String, ConteudoAviso>>()
    override fun notificar(chave: String, conteudo: ConteudoAviso) {
        enviadas += chave to conteudo
    }
}

/**
 * [permitida] é o estado do aparelho; [resposta] é o que a pessoa toca no
 * pedido (`null` = não havia tela para perguntar). Permitir liga [permitida].
 */
internal class PermissaoFalsa(
    var permitidaAgora: Boolean = false,
    override val versaoSdk: Int = 34,
    var resposta: Boolean? = false,
) : PermissaoDeNotificacao {
    var pedidos = 0
    override fun permitida(): Boolean = permitidaAgora
    override suspend fun pedir(): Boolean? {
        pedidos++
        if (resposta == true) permitidaAgora = true
        return resposta
    }
}

/** O conjunto montado, com o escopo do teste. */
internal class BancadaDeAvisos(
    escopo: CoroutineScope,
    val guarda: GuardaAvisosEmMemoria = GuardaAvisosEmMemoria(),
    val notificador: NotificadorFalso = NotificadorFalso(),
    val permissao: PermissaoFalsa = PermissaoFalsa(permitidaAgora = true),
    bloqueioAtivo: () -> Boolean = { false },
) {
    val avisos = AvisosDeDiaria(guarda, notificador, permissao, escopo, bloqueioAtivo)
}
