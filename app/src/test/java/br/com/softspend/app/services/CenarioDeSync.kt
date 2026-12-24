package br.com.softspend.app.services

import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.network.FakeSyncApi
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

/** Sorteio fixo dos testes de sync: sem acréscimo no backoff. */
internal val semSorteio: () -> Double = { 0.0 }

/** Relógio dos testes: parado em [instante] até o teste avançar. */
internal class RelogioDeTeste(
    @Volatile var instante: Instant,
    private val fuso: ZoneId = ZoneId.systemDefault(),
) : Clock() {
    override fun getZone(): ZoneId = fuso
    override fun withZone(zone: ZoneId): Clock = RelogioDeTeste(instante, zone)
    override fun instant(): Instant = instante

    fun avancar(segundos: Long) {
        instante = instante.plusSeconds(segundos)
    }
}

/** O usuário logado falso (o `UsuarioFalso` do iOS): o teste troca de conta no meio do envio. */
internal class UsuarioFalso(id: String?) {
    @Volatile var id: String? = id
}

/**
 * Montagem dos testes do motor de envio: banco Room em memória, a
 * [FakeSyncApi], o relógio e o usuário falsos, e ajudantes que fazem o papel
 * da tela (criar, editar e apagar gravando direto no banco).
 */
internal class CenarioDeSync(val userId: String = "usuario-teste") : AutoCloseable {
    val banco: SoftSpendDatabase = bancoEmMemoria(ApplicationProvider.getApplicationContext())
    val api = FakeSyncApi()
    val relogio = RelogioDeTeste(Instant.parse("2026-09-01T15:00:00Z"))
    val usuario = UsuarioFalso(userId)
    val registros: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val engine = novoEngine()

    /** `criadoEm` crescente e único: a ordem de envio dos testes não depende do milissegundo. */
    private var proximoCriadoEm = Instant.parse("2026-08-01T00:00:00Z")

    fun novoEngine(): SyncEngine = SyncEngine(
        banco = banco,
        api = api,
        relogio = relogio,
        usuarioAtual = { usuario.id },
        sorteio = semSorteio,
        registrar = { registros.add(it) },
    )

    override fun close() = banco.close()

    /** O "agora" que o motor usa (o do relógio). */
    val agora: Instant get() = relogio.instant()

    suspend fun sync(forcar: Boolean = false): Int = engine.sync(userId, forcar)

    /** Sync em segundo plano, para mexer no banco com a requisição parada no portão. */
    fun CoroutineScope.iniciarSync(forcar: Boolean = false): Deferred<Int> = async { sync(forcar) }

    /** O `dia.data` de hoje (+[mais] dias): a data de hoje no fuso do relógio do teste. */
    fun hoje(mais: Long = 0): LocalDate =
        DiaDoCalendario.diaDoInstante(relogio.instant(), relogio.zone).plusDays(mais)

    private fun criadoEm(): Instant = proximoCriadoEm.also { proximoCriadoEm = it.plusSeconds(1) }

    // region Montagem

    suspend fun inserirCiclo(
        titulo: String = "Cuiabá, MT",
        valorTotal: BigDecimal = BigDecimal("300"),
        gastoTotal: BigDecimal = BigDecimal.ZERO,
        diaria: BigDecimal = BigDecimal("100"),
        periodo: String = "01/09 - 03/09",
        dono: String = userId,
        papel: String = PapelNaViagem.DONO,
    ): CicloSoftex {
        val ciclo = CicloSoftex(
            userId = dono,
            valorTotal = valorTotal,
            gastoTotal = gastoTotal,
            diaria = diaria,
            periodo = periodo,
            titulo = titulo,
            criadoEm = criadoEm(),
            papel = papel,
        )
        check(banco.cicloDao().inserir(ciclo, dono))
        return ciclo
    }

    suspend fun inserirDia(cicloId: UUID, data: LocalDate = hoje(), saldo: BigDecimal = BigDecimal("100"), dono: String = userId): DiaSoftex {
        val dia = DiaSoftex(cicloId = cicloId, data = data, saldo = saldo, criadoEm = criadoEm())
        check(banco.diaDao().inserir(dia, dono))
        return dia
    }

    suspend fun inserirGasto(
        diaId: UUID,
        valor: BigDecimal = BigDecimal("25"),
        titulo: String = "Almoço",
        categoria: Categoria = Categoria.ALIMENTACAO,
        dono: String = userId,
    ): GastosDia {
        val gasto = GastosDia(diaId = diaId, valor = valor, titulo = titulo, categoria = categoria, criadoEm = criadoEm())
        check(banco.gastoDao().inserir(gasto, dono))
        return gasto
    }

    /** Viagem → dia → gasto (R$ 25, "Almoço") criados sem internet: nada com `backendId`. */
    suspend fun criarViagemOffline(comGasto: Boolean = true, gastoTotal: BigDecimal = BigDecimal.ZERO): CicloSoftex {
        val ciclo = inserirCiclo(gastoTotal = gastoTotal)
        val dia = inserirDia(ciclo.id)
        if (comGasto) inserirGasto(dia.id)
        return ciclo
    }

    /** Viagem com [qtdDias] dias (a partir de hoje) e [gastosPorDia] gastos de R$ 10, 20, ... em cada um. */
    suspend fun criarViagem(qtdDias: Int, gastosPorDia: Int = 0, titulo: String = "Cuiabá, MT"): CicloSoftex {
        val ciclo = inserirCiclo(
            titulo = titulo,
            valorTotal = BigDecimal(100 * qtdDias),
            periodo = "01/09 - %02d/09".format(qtdDias),
        )
        for (i in 0 until qtdDias) {
            val dia = inserirDia(ciclo.id, data = hoje(i.toLong()))
            for (j in 0 until gastosPorDia) {
                inserirGasto(dia.id, valor = BigDecimal(10 * (j + 1)), titulo = "Gasto $i-$j")
            }
        }
        return ciclo
    }

    // endregion

    // region Leitura (sempre do banco, como a tela leria)

    suspend fun ciclos(): List<CicloSoftex> = banco.cicloDao().listar(userId)

    suspend fun ciclo(): CicloSoftex = ciclos().single()

    suspend fun ciclo(id: UUID): CicloSoftex? = banco.cicloDao().buscar(id, userId)

    /** Todos os dias do usuário, por data. */
    suspend fun dias(): List<DiaSoftex> =
        ciclos().flatMap { banco.diaDao().listarDaViagem(it.id, userId) }.sortedWith(compareBy({ it.data }, { it.criadoEm }))

    suspend fun dia(id: UUID): DiaSoftex? = banco.diaDao().buscar(id, userId)

    /** Todos os gastos do usuário, dos mais velhos aos mais novos. */
    suspend fun gastos(): List<GastosDia> =
        ciclos().flatMap { c -> banco.diaDao().listarDaViagem(c.id, userId) }
            .flatMap { banco.gastoDao().listarDoDia(it.id, userId) }
            .sortedBy { it.criadoEm }

    suspend fun gasto(id: UUID): GastosDia? = banco.gastoDao().buscar(id, userId)

    // endregion

    // region Escrita "da tela"

    suspend fun alterarCiclo(id: UUID, mudar: (CicloSoftex) -> CicloSoftex) {
        val atual = checkNotNull(ciclo(id))
        check(banco.cicloDao().atualizar(mudar(atual), userId))
    }

    suspend fun alterarDia(id: UUID, mudar: (DiaSoftex) -> DiaSoftex) {
        val atual = checkNotNull(dia(id))
        check(banco.diaDao().atualizar(mudar(atual), userId))
    }

    suspend fun alterarGasto(id: UUID, mudar: (GastosDia) -> GastosDia) {
        val atual = checkNotNull(gasto(id))
        check(banco.gastoDao().atualizar(mudar(atual), userId))
    }

    /** Como a tela edita a viagem: muda e volta a `pending`, sem erro. */
    suspend fun editarCiclo(id: UUID, mudar: (CicloSoftex) -> CicloSoftex) =
        alterarCiclo(id) { mudar(it).copy(syncStatusRaw = SyncStatus.PENDING.valor, syncError = null) }

    suspend fun editarDia(id: UUID, mudar: (DiaSoftex) -> DiaSoftex) =
        alterarDia(id) { mudar(it).copy(syncStatusRaw = SyncStatus.PENDING.valor, syncError = null) }

    suspend fun editarGasto(id: UUID, mudar: (GastosDia) -> GastosDia) =
        alterarGasto(id) { mudar(it).copy(syncStatusRaw = SyncStatus.PENDING.valor, syncError = null) }

    /** Soma [delta] ao `gastoTotal` da viagem (como a tela faz ao lançar, editar ou apagar um gasto). */
    suspend fun somarAoTotal(cicloId: UUID, delta: BigDecimal) =
        alterarCiclo(cicloId) { it.copy(gastoTotal = it.gastoTotal + delta) }

    /**
     * Como a edição da viagem faz ao tirar uma data: o dia e os gastos vivos
     * dele ganham `deletadoEm` e ficam `pending`, e os valores saem do total.
     */
    suspend fun apagarDiaComGastos(diaId: UUID) {
        val dia = checkNotNull(dia(diaId))
        editarDia(diaId) { it.copy(deletadoEm = agora) }
        for (gasto in banco.gastoDao().listarDoDia(diaId, userId).filter { it.deletadoEm == null }) {
            editarGasto(gasto.id) { it.copy(deletadoEm = agora) }
            somarAoTotal(dia.cicloId, gasto.valor.negate())
        }
    }

    // endregion
}

/** Item que mudou durante o envio: `pending`, sem tentativa nem backoff. */
internal fun esperarPendenteSemBackoff(estado: EstadoSync) {
    assertEquals(SyncStatus.PENDING, estado.syncStatus)
    assertEquals(0, estado.tentativas)
    assertNull(estado.proximaTentativaEm)
    assertNull(estado.syncError)
}

/** Decimal igual pelo valor (`25` e `25.00`). */
internal fun assertValor(esperado: String, atual: BigDecimal?) {
    if (atual == null || BigDecimal(esperado).compareTo(atual) != 0) {
        throw AssertionError("esperava $esperado, veio $atual")
    }
}
