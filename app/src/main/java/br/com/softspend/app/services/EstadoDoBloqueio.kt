package br.com.softspend.app.services

// A máquina de estados do bloqueio do app, pura (sem Android, sem relógio,
// sem corrotina): cada linha da tabela de `docs/bloqueio-do-app.md` é um ramo
// de [transicao]. O `BloqueioDoApp` só traduz os avisos do sistema em eventos
// e guarda o estado; o iOS repete esta mesma tabela.

/** Onde a máquina estava quando o pedido abriu: é para lá que volta se ele não desbloquear. */
enum class OrigemDoPedido { Livre, Trancado }

/**
 * O `onStop` que chegou com um pedido aberto. [desde] `null` = o processo
 * nunca esteve na frente (partida a frio): conta como fora desde sempre.
 * [voltou] = o `onStart` já chegou depois dele, ainda com o pedido aberto.
 */
data class ParadaNoPedido(val desde: Long?, val voltou: Boolean)

/** Como um pedido de desbloqueio terminou. */
enum class FimDoPedido {
    /** Digital, rosto ou senha conferidos. */
    Desbloqueou,

    /** A pessoa fechou o pedido (ou o sistema o cancelou). */
    Cancelou,

    /** O pedido não chegou a abrir (a tela não ficou em `RESUMED`, ou foi descartado). */
    NaoAbriu,

    /** O pedido deu erro (exceção do `BiometricPrompt`); o `BloqueioDoApp` registra no log. */
    Falhou,

    /** A corrotina de quem pediu morreu no meio (a tela saiu da composição). */
    Interrompido,

    /** O celular não tem bloqueio de tela: destranca só desta vez, sem mudar a escolha. */
    SemTrava,
}

sealed interface EstadoDoBloqueio {
    /** Destrancado, com a tela na frente (ou sem prazo correndo). */
    data object Livre : EstadoDoBloqueio

    /** Destrancado, fora do app desde [paradoEm]; `null` = partida a frio (o estado inicial). */
    data class Contando(val paradoEm: Long?) : EstadoDoBloqueio

    /** A cortina está fechada; [pedirSozinho] = o próximo `onResume` pede uma vez, sem toque. */
    data class Trancado(val pedirSozinho: Boolean) : EstadoDoBloqueio

    /**
     * Um pedido ao sistema está aberto. [id] separa o pedido vigente de um
     * descartado (a resposta tardia dele é ignorada); [paradoDuranteOPedido]
     * guarda o `onStop` do meio, que só some se o pedido desbloquear.
     */
    data class Pedindo(
        val id: Long,
        val origem: OrigemDoPedido,
        val paradoDuranteOPedido: ParadaNoPedido?,
    ) : EstadoDoBloqueio

    /** A cortina aparece: trancado, inclusive com o pedido de desbloqueio aberto. */
    val trancado: Boolean
        get() = this is Trancado || (this is Pedindo && origem == OrigemDoPedido.Trancado)

    companion object {
        /** O processo acabou de nascer: o primeiro `onStart` é a partida a frio. */
        val INICIAL: EstadoDoBloqueio = Contando(null)
    }
}

sealed interface EventoDoBloqueio {
    /** O `onStart` do processo. */
    data class Comecou(val agora: Long) : EventoDoBloqueio

    /** O `onStop` do processo. */
    data class Parou(val agora: Long) : EventoDoBloqueio

    /**
     * Um pedido quer abrir. Com outro pedido aberto, só entra no lugar dele
     * se [peloToque] (o botão "Desbloquear") e [podeDescartarOAtual] (o atual
     * é de outra entrada e ainda não abriu o prompt).
     */
    data class PedidoComecou(
        val id: Long,
        val peloToque: Boolean,
        val podeDescartarOAtual: Boolean,
    ) : EventoDoBloqueio

    /** O pedido [id] terminou; se ele não é o vigente, nada muda. */
    data class PedidoTerminou(val id: Long, val fim: FimDoPedido, val agora: Long) : EventoDoBloqueio

    /** Desligou a escolha (sair da conta, apagar a conta, Perfil). */
    data object Desligou : EventoDoBloqueio
}

/** Fora do app por mais que isto, tranca na volta. */
const val ESPERA_DO_BLOQUEIO_MS = 30_000L

/**
 * A transição pura: o próximo estado para [evento] a partir de [estado].
 * [podeTrancar] é "o bloqueio está ligado, há sessão e o celular tem trava";
 * só é consultado quando o prazo já mandaria trancar (ler a sessão toca no Keystore).
 */
fun transicao(
    estado: EstadoDoBloqueio,
    evento: EventoDoBloqueio,
    podeTrancar: () -> Boolean,
): EstadoDoBloqueio = when (evento) {
    is EventoDoBloqueio.Comecou -> aoComecar(estado, evento.agora, podeTrancar)
    is EventoDoBloqueio.Parou -> aoParar(estado, evento.agora)
    is EventoDoBloqueio.PedidoComecou -> aoPedir(estado, evento)
    is EventoDoBloqueio.PedidoTerminou -> aoTerminarPedido(estado, evento, podeTrancar)
    EventoDoBloqueio.Desligou -> aoDesligar(estado)
}

private fun passouDoPrazo(paradoEm: Long?, agora: Long): Boolean =
    paradoEm == null || agora - paradoEm > ESPERA_DO_BLOQUEIO_MS

/** Volta à frente depois de [paradoEm]: tranca se passou do prazo e pode trancar; se não, fica livre. */
private fun voltar(paradoEm: Long?, agora: Long, podeTrancar: () -> Boolean): EstadoDoBloqueio =
    if (passouDoPrazo(paradoEm, agora) && podeTrancar()) {
        EstadoDoBloqueio.Trancado(pedirSozinho = true)
    } else {
        EstadoDoBloqueio.Livre
    }

private fun aoComecar(estado: EstadoDoBloqueio, agora: Long, podeTrancar: () -> Boolean): EstadoDoBloqueio =
    when (estado) {
        EstadoDoBloqueio.Livre, is EstadoDoBloqueio.Trancado -> estado
        is EstadoDoBloqueio.Contando -> voltar(estado.paradoEm, agora, podeTrancar)
        // Quem decide é o fim do pedido: só marca que a tela voltou.
        is EstadoDoBloqueio.Pedindo -> estado.paradoDuranteOPedido?.let {
            estado.copy(paradoDuranteOPedido = it.copy(voltou = true))
        } ?: estado
    }

private fun aoParar(estado: EstadoDoBloqueio, agora: Long): EstadoDoBloqueio = when (estado) {
    EstadoDoBloqueio.Livre -> EstadoDoBloqueio.Contando(agora)
    // Um segundo `onStop` sem `onStart` no meio não encurta o tempo fora.
    is EstadoDoBloqueio.Contando, is EstadoDoBloqueio.Trancado -> estado
    is EstadoDoBloqueio.Pedindo -> {
        val parada = estado.paradoDuranteOPedido
        if (parada != null && !parada.voltou) {
            estado
        } else {
            estado.copy(paradoDuranteOPedido = ParadaNoPedido(desde = agora, voltou = false))
        }
    }
}

private fun aoPedir(estado: EstadoDoBloqueio, evento: EventoDoBloqueio.PedidoComecou): EstadoDoBloqueio =
    when (estado) {
        EstadoDoBloqueio.Livre -> EstadoDoBloqueio.Pedindo(evento.id, OrigemDoPedido.Livre, null)
        // Pedido com o app ainda fora (só em teste: o prompt precisa da tela): o tempo fora segue valendo.
        is EstadoDoBloqueio.Contando -> EstadoDoBloqueio.Pedindo(
            evento.id,
            OrigemDoPedido.Livre,
            ParadaNoPedido(desde = estado.paradoEm, voltou = false),
        )
        is EstadoDoBloqueio.Trancado -> EstadoDoBloqueio.Pedindo(evento.id, OrigemDoPedido.Trancado, null)
        is EstadoDoBloqueio.Pedindo ->
            if (evento.peloToque && evento.podeDescartarOAtual) estado.copy(id = evento.id) else estado
    }

private fun aoTerminarPedido(
    estado: EstadoDoBloqueio,
    evento: EventoDoBloqueio.PedidoTerminou,
    podeTrancar: () -> Boolean,
): EstadoDoBloqueio {
    if (estado !is EstadoDoBloqueio.Pedindo || estado.id != evento.id) return estado
    return when (evento.fim) {
        // O `onStop` do próprio pedido (senha do Android 8 a 10) some.
        FimDoPedido.Desbloqueou, FimDoPedido.SemTrava -> EstadoDoBloqueio.Livre
        FimDoPedido.Cancelou, FimDoPedido.NaoAbriu, FimDoPedido.Falhou, FimDoPedido.Interrompido ->
            when (estado.origem) {
                // Continua trancado, sem pedir sozinho de novo: espera o toque em "Desbloquear".
                OrigemDoPedido.Trancado -> EstadoDoBloqueio.Trancado(pedirSozinho = false)
                // O `onStop` do meio conta como um comum.
                OrigemDoPedido.Livre -> {
                    val parada = estado.paradoDuranteOPedido
                    when {
                        parada == null -> EstadoDoBloqueio.Livre
                        !parada.voltou -> EstadoDoBloqueio.Contando(parada.desde)
                        else -> voltar(parada.desde, evento.agora, podeTrancar)
                    }
                }
            }
    }
}

private fun aoDesligar(estado: EstadoDoBloqueio): EstadoDoBloqueio = when (estado) {
    is EstadoDoBloqueio.Trancado -> EstadoDoBloqueio.Livre
    is EstadoDoBloqueio.Pedindo -> estado.copy(origem = OrigemDoPedido.Livre)
    EstadoDoBloqueio.Livre, is EstadoDoBloqueio.Contando -> estado
}
