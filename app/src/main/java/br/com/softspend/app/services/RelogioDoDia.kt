package br.com.softspend.app.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * O fuso do celular **agora** (docs/fuso-horario.md §3, item 2). É o único
 * lugar do app que lê `ZoneId.systemDefault()`: quem precisa do fuso chama
 * esta função na hora da conta e passa o resultado adiante. Nenhuma função
 * tem fuso como valor padrão de parâmetro.
 */
fun fusoDoCelular(): ZoneId = ZoneId.systemDefault()

/**
 * O "hoje" do app (docs/telas-android.md §2.2 — o `MainView.agora` do iOS):
 * um `StateFlow<LocalDate>` que todos os ViewModels leem, nunca
 * `LocalDate.now()` solto (a virada do dia tem que atualizar a tela e os
 * testes injetam o [relogio]). Atualiza em [atualizar] — chamado no
 * `ON_RESUME` da atividade — e nos broadcasts `ACTION_DATE_CHANGED`,
 * `ACTION_TIME_CHANGED` e `ACTION_TIMEZONE_CHANGED` ([registrar]).
 *
 * O fuso **não é guardado** (docs/fuso-horario.md §3, item 2): a função
 * [fuso] (em produção, [fusoDoCelular]) é lida a cada conta, então depois de
 * trocar de fuso o "hoje" é o dia do fuso novo. O [relogio] entra só como
 * fonte do instante.
 */
class RelogioDoDia(
    private val relogio: Clock = Clock.systemUTC(),
    private val fuso: () -> ZoneId,
) {
    private var aoTrocarFuso: () -> Unit = {}

    /**
     * Com aviso de troca de fuso (o lembrete de fim do dia): a data pode
     * continuar a mesma e o [hoje] não emitir. Construtor separado para o
     * lambda final dos usos antigos continuar sendo o [fuso].
     */
    constructor(
        relogio: Clock = Clock.systemUTC(),
        fuso: () -> ZoneId,
        aoTrocarFuso: () -> Unit,
    ) : this(relogio, fuso) {
        this.aoTrocarFuso = aoTrocarFuso
    }

    private val _hoje = MutableStateFlow(lerHoje())
    val hoje: StateFlow<LocalDate> = _hoje.asStateFlow()

    /** O fuso usado agora, lido na hora (a data de uma compra da fila, no Início). */
    fun fusoAgora(): ZoneId = fuso()

    private fun lerHoje(): LocalDate = DiaDoCalendario.diaDoInstante(relogio.instant(), fuso())

    /** Relê o relógio e o fuso (retomada do app, virada do dia, troca de fuso). */
    fun atualizar() {
        // O StateFlow não emite valor igual: trocar de fuso sem mudar a data não refaz as telas.
        _hoje.value = lerHoje()
    }

    /** Liga os broadcasts de data/hora/fuso; devolve o receiver para desligar se precisar. */
    fun registrar(contexto: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val trocouFuso = intent.action == Intent.ACTION_TIMEZONE_CHANGED
                if (trocouFuso) {
                    // O java.util.TimeZone guarda o fuso padrão em cache no processo; sem
                    // limpar, o ZoneId.systemDefault() pode devolver o fuso antigo até o
                    // app reiniciar. Com null, a próxima leitura busca o fuso do sistema.
                    // Conferência no emulador (docs/fuso-horario.md §4.3, item 1): o
                    // Devin local registra no PR se a tela mudava sem esta linha.
                    TimeZone.setDefault(null)
                }
                atualizar()
                // O StateFlow não emite quando a data continua a mesma; o lembrete,
                // que depende da hora local, é avisado mesmo assim.
                if (trocouFuso) aoTrocarFuso()
            }
        }
        contexto.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            },
        )
        return receiver
    }
}
