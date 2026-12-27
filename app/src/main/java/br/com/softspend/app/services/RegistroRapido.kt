package br.com.softspend.app.services

import android.util.Log
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.Gasto
import br.com.softspend.app.tema.formatarBRL
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first

// Porta de `RegistroApplePay.registrar` (`Services/RegistroApplePay.swift` do
// iOS) para o atalho "Registrar gasto" do Android
// (docs/open-finance-e-atalhos-android.md §4.3). Sem o filtro por cartão e sem
// a checagem de moeda (D4): no Android quem digita é a pessoa, não a automação.

/** Por que o registro foi recusado (nada foi gravado). */
enum class MotivoRecusa {
    SemUsuario,
    ValorInvalido,
    SemEspaco,

    /** O banco abriu só em memória por um erro passageiro (`BancoLocal.Abertura.aberturaPassageira`). */
    BancoPassageiro,
    DiaApagado,
}

/** O que o registro rápido fez; a tela monta a frase com [RegistroRapido.texto]. */
sealed interface ResultadoRegistro {
    /** Gravou no dia de hoje da viagem aberta. */
    data class Gravado(val titulo: String, val valor: BigDecimal, val viagem: String, val dia: LocalDate) : ResultadoRegistro

    /** Sem viagem aberta (ou sem o dia de hoje nela): foi para a fila "sem viagem" da 5e. */
    data class GuardadoSemViagem(val titulo: String, val valor: BigDecimal) : ResultadoRegistro

    /** A mesma compra já tinha sido registrada há menos de 60 s: nada mudou. */
    data object Duplicado : ResultadoRegistro

    data class Recusado(val motivo: MotivoRecusa) : ResultadoRegistro
}

object RegistroRapido {
    /** Janela deslizante de duplicata: a mesma compra duas vezes em menos de 60 s vira uma. */
    const val JANELA_DUPLICATA_SEGUNDOS = 60L

    /** A gravação lançou (o Room ou o arquivo da fila falhou): nunca diz "guardado". */
    const val TEXTO_FALHA = "Não consegui gravar a compra. Lance no app."

    private const val TAG = "RegistroRapido"

    /**
     * Registra a compra digitada no formulário rápido. Ordem das checagens
     * (§4.3): sem espaço → sem usuário → valor → título e categoria →
     * duplicata → viagem aberta de hoje (grava) ou fila "sem viagem".
     *
     * - [usuario] é o `user_data` salvo (o `UsuarioSalvo`), **não** o token: com
     *   o cofre ilegível a compra ainda grava no aparelho e sobe depois.
     * - [repositorio] tem de estar ligado ao **mesmo** usuário de [usuario]:
     *   `observarViagens` já traz só as viagens vivas dele.
     * - Lança quando a gravação falha (Room ou o arquivo da fila): a tela
     *   responde [TEXTO_FALHA].
     * - Depois de gravar num dia de viagem, confere o aviso de diária (D6) sem
     *   nunca pedir a permissão de notificação.
     */
    suspend fun registrar(
        valor: String,
        estabelecimento: String,
        usuario: GuardaUsuarioSalvo,
        fila: FilaDeComprasAguardandoViagem,
        repositorio: Repositorio,
        semEspaco: () -> Boolean,
        agora: Instant,
        /** O "só em memória" de [semEspaco] é por erro passageiro: recusa com [MotivoRecusa.BancoPassageiro]. */
        bancoPassageiro: () -> Boolean = { false },
        /** O fuso do celular no momento do registro (o "hoje" da compra); sem padrão. */
        fuso: ZoneId,
        avisos: AvisosDeDiaria? = null,
    ): ResultadoRegistro {
        // Com o banco só em memória, o gasto sumiria ao fechar o app: recusa
        // antes de gravar e sem mexer na fila.
        if (semEspaco()) {
            val motivo = if (bancoPassageiro()) MotivoRecusa.BancoPassageiro else MotivoRecusa.SemEspaco
            return ResultadoRegistro.Recusado(motivo)
        }

        val userId = usuario.ler()?.id?.takeIf { it.isNotEmpty() }
            ?: return ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario)

        val quantia = ValorDaCompra.interpretar(valor)
            ?: return ResultadoRegistro.Recusado(MotivoRecusa.ValorInvalido)

        val titulo = TituloDoGasto.formatar(estabelecimento)
        val categoria = InterpretadorComprovante.inferirCategoria(listOf(estabelecimento)) ?: Categoria.OUTROS

        val limiteDaDuplicata = agora.minusSeconds(JANELA_DUPLICATA_SEGUNDOS)
        val gastosDaJanela = repositorio.gastosCriadosDepois(limiteDaDuplicata)
        if (ehDuplicata(titulo, quantia, userId, gastosDaJanela, fila, limiteDaDuplicata)) return ResultadoRegistro.Duplicado

        val hoje = DiaDoCalendario.diaDoInstante(agora, fuso)
        val destino = repositorio.destinoNoDia(hoje, fuso)
        if (destino != null) {
            try {
                repositorio.criarGasto(
                    diaId = destino.dia.id,
                    titulo = titulo,
                    valor = quantia,
                    categoria = categoria,
                    criadoEm = agora,
                )
            } catch (e: DiaApagado) {
                return ResultadoRegistro.Recusado(MotivoRecusa.DiaApagado)
            }
            avisar(avisos, repositorio, destino.viagem.id, hoje)
            return ResultadoRegistro.Gravado(titulo, quantia, destino.viagem.titulo, destino.dia.data)
        }

        // Sem viagem aberta ou sem o dia de hoje: guarda na fila (nunca num dia
        // errado). `adicionar` lança se o arquivo não gravou.
        fila.adicionar(
            CompraAguardandoViagem(
                id = UUID.randomUUID(),
                userId = userId,
                valor = quantia,
                estabelecimento = titulo,
                cartao = null,
                categoria = categoria,
                recebidaEm = agora,
            ),
        )
        return ResultadoRegistro.GuardadoSemViagem(titulo, quantia)
    }

    /** A frase da tela para cada resultado (§4.4: os textos do iOS, sem "Apple Pay" nem "iPhone"). */
    fun texto(resultado: ResultadoRegistro): String = when (resultado) {
        is ResultadoRegistro.Gravado ->
            "Gasto de ${formatarBRL(resultado.valor)} em ${resultado.titulo} registrado em ${resultado.viagem}, dia ${resultado.dia.dayOfMonth}."
        is ResultadoRegistro.GuardadoSemViagem ->
            "Gasto de ${formatarBRL(resultado.valor)} em ${resultado.titulo} guardado: abra o SoftSpend para lançar numa viagem."
        ResultadoRegistro.Duplicado -> "Essa compra já estava registrada."
        is ResultadoRegistro.Recusado -> when (resultado.motivo) {
            MotivoRecusa.SemUsuario -> "Abra o SoftSpend e entre na sua conta."
            MotivoRecusa.ValorInvalido -> "Não entendi o valor da compra."
            MotivoRecusa.SemEspaco -> "Sem espaço no celular; libere espaço e lance no app."
            MotivoRecusa.BancoPassageiro -> BANCO_PASSAGEIRO_MENSAGEM
            MotivoRecusa.DiaApagado -> DiaApagado.MENSAGEM
        }
    }

    /** Comparação de duplicata: sem acento, sem maiúsculas, sem espaços repetidos. */
    fun normalizarTitulo(texto: String): String =
        InterpretadorComprovante.normalizar(texto).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * Já existe gasto vivo do usuário **ou item da fila** com o mesmo valor e o
     * mesmo título, criado depois de [limite]. Na viagem compartilhada, o gasto
     * com `lancadoPor` de outra conta não conta (duas pessoas podem pagar a
     * mesma conta); `lancadoPor` nulo — gasto deste celular ainda não enviado,
     * ou antigo — continua contando. Os [gastos] já vêm só do usuário, vivos e
     * dentro da janela (o repositório filtra `userId`, `deletadoEm` e `criadoEm`
     * no SQLite); a conferência do instante aqui é só cinto e suspensório para
     * um repositório de teste menos fiel.
     */
    private fun ehDuplicata(
        titulo: String,
        valor: BigDecimal,
        userId: String,
        gastos: List<Gasto>,
        fila: FilaDeComprasAguardandoViagem,
        limite: Instant,
    ): Boolean {
        val alvo = normalizarTitulo(titulo)
        val bateGasto = gastos.any {
            val deOutraConta = it.lancadoPor != null && it.lancadoPor != userId
            !deOutraConta && it.criadoEm.isAfter(limite) && it.valor.compareTo(valor) == 0 && normalizarTitulo(it.titulo) == alvo
        }
        if (bateGasto) return true
        return fila.ler(userId).any {
            it.recebidaEm.isAfter(limite) && it.valor.compareTo(valor) == 0 && normalizarTitulo(it.estabelecimento) == alvo
        }
    }

    /** O aviso de diária depois de gravar (D6), com a viagem relida do banco. Falha aqui não desfaz o gasto. */
    private suspend fun avisar(avisos: AvisosDeDiaria?, repositorio: Repositorio, cicloId: UUID, hoje: LocalDate) {
        if (avisos == null) return
        try {
            val viagem = repositorio.observarViagem(cicloId).first() ?: return
            avisos.verificar(viagem, hoje, podePedirPermissao = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "aviso de diária não conferido (${e::class.simpleName})")
        }
    }
}
