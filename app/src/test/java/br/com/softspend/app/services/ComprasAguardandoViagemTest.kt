package br.com.softspend.app.services

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.Dia
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.GastosDia
import br.com.softspend.app.models.MembroDaViagem
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SoftSpendDatabase
import br.com.softspend.app.models.bancoEmMemoria
import br.com.softspend.app.models.comoLocalDate
import br.com.softspend.app.models.contar
import br.com.softspend.app.network.FakeListasAPI
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `ComprasAguardandoViagemTests.swift` do iOS (§12.6 de
 * docs/comprovante-android.md): a fila JSON — leitura, gravação atômica,
 * quarentena, teto por usuário, isolamento e o `lancar`/`viagemEDia` por cima.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ComprasAguardandoViagemTest {

    private val userId = "u1"
    private val fuso: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val contexto: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var pasta: File
    private lateinit var arquivo: File
    private lateinit var fila: ComprasAguardandoViagem
    private var banco: SoftSpendDatabase? = null

    @Before fun montar() {
        pasta = Files.createTempDirectory("fila").toFile()
        arquivo = File(pasta, "fila.json")
        fila = ComprasAguardandoViagem(arquivo)
    }

    @After fun desmontar() {
        banco?.close()
        pasta.deleteRecursively()
    }

    private fun compra(
        userId: String = this.userId,
        valor: BigDecimal = BigDecimal("10"),
        estabelecimento: String = "Padaria",
        cartao: String? = "Nubank",
        categoria: Categoria = Categoria.ALIMENTACAO,
        recebidaEm: Instant = Instant.parse("2026-11-14T14:32:00Z"),
    ) = CompraAguardandoViagem(
        id = UUID.randomUUID(), userId = userId, valor = valor, estabelecimento = estabelecimento,
        cartao = cartao, categoria = categoria, recebidaEm = recebidaEm,
    )

    private fun banco(): SoftSpendDatabase = banco ?: bancoEmMemoria(contexto).also { banco = it }

    private fun repositorio() = RepositorioViagens(
        banco = banco(),
        api = FakeListasAPI(),
        usuarioAtual = { userId },
        estaConectado = { true },
        semEspaco = { false },
    )

    /** Viagem viva de 13 a 15/11 no banco (datas de calendário). */
    private suspend fun viagemNoBanco(
        userId: String = this.userId,
        papel: String = PapelNaViagem.DONO,
        membros: List<MembroDaViagem> = emptyList(),
    ): CicloSoftex {
        val ciclo = CicloSoftex(
            userId = userId, valorTotal = BigDecimal("700"), gastoTotal = BigDecimal.ZERO,
            diaria = BigDecimal("100"), periodo = "13/11 - 15/11", titulo = "Cuiabá, MT",
            papel = papel, membros = membros,
        )
        check(banco().cicloDao().inserir(ciclo, userId))
        for (d in 13..15) {
            check(
                banco().diaDao().inserir(
                    DiaSoftex(cicloId = ciclo.id, data = LocalDate.of(2026, 11, d), saldo = BigDecimal("100")),
                    userId,
                ),
            )
        }
        return ciclo
    }

    /** O `ler`/`gravar` do iOS: arquivo ausente lê como vazia e grava. */
    @Test fun lerEGravar() {
        assertTrue(fila.ler(userId).isEmpty())
        assertTrue(fila.todas().isEmpty())
        assertFalse(fila.contem(UUID.randomUUID()))

        val item = compra(valor = BigDecimal("42"))
        fila.adicionar(item)

        // Uma instância nova lê o que ficou gravado.
        val lida = ComprasAguardandoViagem(arquivo)
        assertEquals(listOf(item), lida.ler(userId))
        assertEquals(listOf(item), lida.todas())
        assertTrue(lida.contem(item.id))
    }

    /** Arquivo ausente não é falha: a fila lê como vazia e o id simplesmente não está nela. */
    @Test fun lerEContemComArquivoAusenteDevolvemVazioEFalse() {
        assertFalse(arquivo.exists())
        assertTrue(fila.ler(userId).isEmpty())
        assertFalse(fila.contem(UUID.randomUUID()))
    }

    /** O `ler` também manda o JSON corrompido para a quarentena e devolve vazio. */
    @Test fun lerComArquivoCorrompidoVaiParaQuarentenaEDevolveVazio() {
        arquivo.writeText("lixo não-json")

        assertTrue(fila.ler(userId).isEmpty())

        assertFalse(arquivo.exists())
        val corrompidos = corrompidos()
        assertEquals(1, corrompidos.size)
        assertEquals("lixo não-json", corrompidos.single().readText())
    }

    /** Passou de 50 no mesmo usuário, a mais antiga (`recebidaEm`) sai. */
    @Test fun tetoDe50PorUsuario() {
        for (i in 0..50) {
            fila.adicionar(compra(valor = BigDecimal(i), recebidaEm = Instant.ofEpochSecond(i.toLong())))
        }
        val itens = fila.ler(userId)
        assertEquals(50, itens.size)
        // A mais antiga (recebidaEm = 0) saiu; a mais nova ficou.
        assertFalse(itens.any { it.recebidaEm == Instant.EPOCH })
        assertTrue(itens.any { it.recebidaEm == Instant.ofEpochSecond(50) })
    }

    @Test fun isolamentoPorUsuario() {
        val daMaria = compra(userId = "maria")
        val doJoao = compra(userId = "joao")
        fila.adicionar(daMaria)
        fila.adicionar(doJoao)

        assertEquals(listOf(daMaria), fila.ler("maria"))
        assertEquals(listOf(doJoao), fila.ler("joao"))
        assertEquals(2, fila.todas().size)
    }

    /** O teto de 50 é por usuário: 50 de um e 10 de outro convivem. */
    @Test fun tetoEhPorUsuario() {
        for (i in 1..50) fila.adicionar(compra(userId = "u1", valor = BigDecimal(i)))
        for (i in 1..10) fila.adicionar(compra(userId = "u2", valor = BigDecimal(i)))
        assertEquals(50, fila.ler("u1").size)
        assertEquals(10, fila.ler("u2").size)
        assertEquals(60, fila.todas().size)
    }

    /** Arquivo que não decodifica vai para `<nome>.corrompido-*` e lê como vazio. */
    @Test fun arquivoCorrompidoVaiParaQuarentenaELeComoVazio() {
        arquivo.writeText("lixo não-json")
        assertFalse(fila.contem(UUID.randomUUID()))
        assertTrue(fila.ler(userId).isEmpty())
        assertTrue(fila.todas().isEmpty())

        // O arquivo saiu e a cópia ficou guardada (recuperável), não sobrescrita.
        assertFalse(arquivo.exists())
        val corrompidos = corrompidos()
        assertEquals(1, corrompidos.size)
        assertEquals("lixo não-json", corrompidos.single().readText())

        // E segue funcionando: grava e lê de novo.
        fila.adicionar(compra(valor = BigDecimal("7")))
        assertEquals(1, fila.ler(userId).size)
    }

    /** Dois corrompidos no mesmo segundo geram arquivos distintos. */
    @Test fun duasQuarentenasSeguidasGeramDoisArquivosESegueGravando() {
        val agora = Instant.parse("2026-12-07T15:00:00Z")
        val f = ComprasAguardandoViagem(arquivo, agora = { agora })
        arquivo.writeText("lixo 1")
        assertTrue(f.todas().isEmpty())
        arquivo.writeText("lixo 2")
        assertTrue(f.todas().isEmpty())

        val corrompidos = corrompidos()
        assertEquals(2, corrompidos.size)
        assertEquals(
            setOf("lixo 1", "lixo 2"),
            corrompidos.map { it.readText() }.toSet(),
        )
    }

    @Test fun quarentenaGuardaSoAsCincoMaisNovas() {
        // O carimbo tem precisão de segundo; um relógio que avança deixa a
        // ordem "mais nova" determinística (no mesmo segundo o uuid decide).
        var instante = Instant.parse("2026-12-07T15:00:00Z")
        val f = ComprasAguardandoViagem(arquivo, agora = { instante.also { instante = it.plusSeconds(1) } })
        for (i in 1..7) {
            arquivo.writeText("lixo $i")
            f.todas()
        }
        val corrompidos = corrompidos().sortedBy { it.name }
        assertEquals(QuarentenaArquivo.MAXIMO_GUARDADAS, corrompidos.size)
        // As mais novas ficaram (a 1 e a 2 foram podadas).
        assertEquals(setOf("lixo 3", "lixo 4", "lixo 5", "lixo 6", "lixo 7"), corrompidos.map { it.readText() }.toSet())
    }

    private fun corrompidos(): List<File> =
        pasta.listFiles()?.filter { it.name.startsWith("${arquivo.name}.corrompido-") } ?: emptyList()

    /**
     * Arquivo que existe mas não lê (I/O): `ler` e `contem` lançam para quem
     * decide avisar, `todas` segue vazio só para a limpeza/testes, e
     * `adicionar`/`remover` abortam **sem apagar nada** — ler como vazio e
     * regravar apagaria a fila inteira. Voltou a leitura, a fila continua lá.
     */
    @Test fun arquivoIlegivelNaoEhLidoComoVazioNemSobrescrito() {
        val registros = mutableListOf<String>()
        val fila = ComprasAguardandoViagem(arquivo, registrar = { registros += it })
        fila.adicionar(compra(valor = BigDecimal("42")))
        val originais = arquivo.readBytes()
        // Uma pasta no lugar do arquivo: existe, mas não lê.
        check(arquivo.delete())
        check(arquivo.mkdir())
        try {
            try {
                fila.ler(userId)
                fail("ler num arquivo ilegível tinha que lançar")
            } catch (e: Exception) { /* esperado */ }
            assertTrue(fila.todas().isEmpty())
            try {
                fila.contem(UUID.randomUUID())
                fail("contem num arquivo ilegível tinha que lançar")
            } catch (e: Exception) { /* esperado */ }

            try {
                fila.adicionar(compra())
                fail("adicionar num arquivo ilegível tinha que lançar")
            } catch (e: Exception) { /* esperado */ }

            // `remover` aborta no log, sem tocar o arquivo.
            assertFalse(fila.remover(UUID.randomUUID()))
            assertFalse(fila.removerTodos(userId))
            assertTrue(arquivo.isDirectory)
        } finally {
            check(arquivo.delete())
            arquivo.writeBytes(originais)
        }
        assertTrue(
            "log com mais que o tipo do erro: ${registros.firstOrNull()}",
            registros.first().matches(Regex("Não leu a fila: [A-Za-z0-9]+")),
        )
        assertEquals(listOf(BigDecimal("42")), fila.ler(userId).map { it.valor })
    }

    /** Pasta que não existe: a escrita atômica falha e `adicionar` lança —
     *  quem chama responde erro em vez de "guardado" com a compra perdida. */
    @Test fun adicionarEmPastaInexistenteLanca() {
        val quebrada = ComprasAguardandoViagem(File(File(pasta, "nao-existe"), "fila.json"))
        try {
            quebrada.adicionar(compra())
            fail("adicionar numa pasta inexistente tinha que lançar")
        } catch (e: Exception) { /* esperado */ }
        // Ler segue devolvendo lista vazia, sem derrubar o app.
        assertTrue(quebrada.ler(userId).isEmpty())
    }

    /** A trava serializa ler+regravar: threads juntas não perdem item. */
    @Test fun duasThreadsJuntasNaoPerdemItem() {
        val itens = (1..12).map { compra(valor = BigDecimal(it)) }
        val erros = Collections.synchronizedList(mutableListOf<Throwable>())
        val threads = itens.map { item ->
            Thread {
                try {
                    fila.adicionar(item)
                } catch (e: Throwable) {
                    erros += e
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertTrue("gravações falharam: $erros", erros.isEmpty())
        assertEquals(itens.map { it.id }.toSet(), fila.ler(userId).map { it.id }.toSet())
    }

    /** `remover(id)` tira só o item e regrava; `removerTodos` limpa só o usuário. */
    @Test fun removerTiraSoOIdERemoverTodosLimpaSoOUsuario() {
        val a = compra(userId = "u1")
        val b = compra(userId = "u1")
        val c = compra(userId = "u2")
        fila.adicionar(a)
        fila.adicionar(b)
        fila.adicionar(c)

        assertTrue(fila.remover(a.id))
        assertEquals(listOf(b), fila.ler("u1"))
        assertEquals(listOf(c), fila.ler("u2"))

        assertTrue(fila.removerTodos("u1"))
        assertTrue(fila.ler("u1").isEmpty())
        assertEquals(listOf(c), fila.ler("u2"))
        assertEquals(1, fila.todas().size)
    }

    /** Id que não está na fila não conta como removido: o "Lançar" não pode seguir por engano. */
    @Test fun removerComIdForaDaFilaDevolveFalse() {
        val item = compra()
        fila.adicionar(item)

        assertFalse(fila.remover(UUID.randomUUID()))
        assertEquals(listOf(item), fila.ler(userId))
    }

    /** `remover`/`removerTodos` devolvem `false` quando a fila não grava — e nada se perde. */
    @Test fun removerERemoverTodosDevolvemFalsoQuandoNaoGrava() {
        val item = compra()
        fila.adicionar(item)
        // Uma pasta no lugar do `.tmp` (com arquivo dentro para a limpeza do
        // erro não removê-la): a leitura segue, a escrita atômica falha sempre.
        val tmp = File(pasta, "${arquivo.name}.tmp")
        check(tmp.mkdir())
        File(tmp, "x").writeText("x")
        try {
            assertFalse(fila.remover(item.id))
            assertFalse(fila.removerTodos(userId))
        } finally {
            File(tmp, "x").delete()
            check(tmp.delete())
        }
        // O item continuou na fila: nada some sem querer.
        assertEquals(listOf(item), fila.ler(userId))
        // Voltou a gravar, a remoção funciona.
        assertTrue(fila.remover(item.id))
        assertTrue(fila.ler(userId).isEmpty())
    }

    // MARK: - `viagemEDia` (§10.2)

    @Test fun viagemEDiaSemViagemDaNull() {
        assertNull(ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), emptyList(), fuso))
    }

    /** Sem viagem viva para aquela data, a folha mostra só "Descartar". */
    @Test fun viagemEDiaDataForaDaViagemDaNull() = runTest {
        viagemNoBanco()
        val viagens = repositorio().observarViagens().first()
        assertNull(ViagemDoDia.viagemEDia(LocalDate.of(2026, 8, 10), viagens, fuso))
    }

    /** A viagem apagada não conta: `observarViagens` já a filtra do banco. */
    @Test fun viagemEDiaViagemApagadaNaoConta() = runTest {
        val ciclo = viagemNoBanco()
        check(
            banco().cicloDao().atualizar(
                ciclo.copy(deletadoEm = Instant.parse("2026-12-01T00:00:00Z")),
                userId,
            ),
        )
        val viagens = repositorio().observarViagens().first()
        assertTrue(viagens.isEmpty())
        assertNull(ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), viagens, fuso))
    }

    /** Viagem de outro usuário não conta: o banco só entrega a do logado. */
    @Test fun viagemEDiaViagemDeOutroUsuarioNaoConta() = runTest {
        viagemNoBanco(userId = "u2")
        val viagens = repositorio().observarViagens().first()
        assertTrue(viagens.isEmpty())
        assertNull(ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), viagens, fuso))
    }

    /** A data cai dentro da viagem e devolve o dia vivo daquela data. */
    @Test fun viagemEDiaDentroDaViagemDevolveODia() = runTest {
        viagemNoBanco()
        val viagens = repositorio().observarViagens().first()
        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), viagens, fuso)
        assertEquals(viagens.single().id, destino?.viagem?.id)
        assertEquals(LocalDate.of(2026, 11, 14), destino?.dia?.data)
    }

    /** A viagem de convidado é destino do lançamento como qualquer outra, mesmo com gastos de outras contas. */
    @Test fun viagemEDiaComConvidadoDevolveODiaMesmoComGastosDeOutrasContas() = runTest {
        val ciclo = viagemNoBanco(
            papel = PapelNaViagem.CONVIDADO,
            membros = listOf(
                MembroDaViagem("dono-1", "ana", PapelNaViagem.DONO),
                MembroDaViagem("conv-1", "bia", PapelNaViagem.CONVIDADO),
                MembroDaViagem("conv-2", "caio", PapelNaViagem.CONVIDADO),
            ),
        )
        val dia14 = banco().diaDao().listarDaViagem(ciclo.id, userId).first {
            it.data == LocalDate.of(2026, 11, 14)
        }
        for ((valor, autor) in listOf("30" to "dono-1", "12" to "conv-2")) {
            val gasto = GastosDia(
                diaId = dia14.id,
                valor = BigDecimal(valor),
                titulo = "x",
                categoria = Categoria.ALIMENTACAO,
            ).copy(lancadoPor = autor)
            check(banco().gastoDao().inserir(gasto, userId))
        }

        val viagens = repositorio().observarViagens().first()
        val viagem = viagens.single()
        assertEquals(PapelNaViagem.CONVIDADO, viagem.papel)
        assertEquals(
            setOf("dono-1", "conv-2"),
            viagem.dias.flatMap { it.gastos }.mapNotNull { it.lancadoPor }.toSet(),
        )

        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 14), viagens, fuso)
        assertEquals(viagem.id, destino?.viagem?.id)
        assertEquals(dia14.id, destino?.dia?.id)
        assertEquals(LocalDate.of(2026, 11, 14), destino?.dia?.data)
    }

    /** Duplicata antiga na mesma data: vale o dia que já está no servidor, mesmo depois na lista. */
    @Test fun viagemEDiaComDuplicataDevolveODoServidor() {
        val data = LocalDate.of(2026, 11, 14)
        val base = viagemDeTeste(ida = LocalDate.of(2026, 11, 13), volta = LocalDate.of(2026, 11, 15))
        val semServidor = base.dias[1].copy(id = UUID.randomUUID(), backendId = null)
        val doServidor = base.dias[1].copy(backendId = 22L)
        val viagem = base.copy(dias = listOf(base.dias[0], semServidor, doServidor, base.dias[2]))

        val destino = ViagemDoDia.viagemEDia(data, listOf(viagem), fuso)

        assertEquals(doServidor.id, destino?.dia?.id)
    }

    /** Sem `backendId` nas duas cópias, vale a que já tem mais gastos. */
    @Test fun viagemEDiaComDuplicataSemBackendDevolveAQueTemMaisGastos() {
        val data = LocalDate.of(2026, 11, 14)
        val base = viagemDeTeste(ida = LocalDate.of(2026, 11, 13), volta = LocalDate.of(2026, 11, 15))
        val vazia = base.dias[1].copy(id = UUID.randomUUID(), backendId = null)
        val comGastos = base.dias[1].copy(
            backendId = null,
            gastos = listOf(gastoDeTeste(diaId = base.dias[1].id)),
        )
        val viagem = base.copy(dias = listOf(base.dias[0], vazia, comGastos, base.dias[2]))

        val destino = ViagemDoDia.viagemEDia(data, listOf(viagem), fuso)

        assertEquals(comGastos.id, destino?.dia?.id)
        assertEquals(1, destino?.dia?.gastos?.size)
    }

    /** Sobreposição entre duas do mesmo tipo: a que começou primeiro (`comecouAntes` — como `cicloDoInicio`). */
    @Test fun viagemEDiaSobreposicaoEscolheAQueComecouPrimeiro() {
        val primeira = viagemDeTeste(ida = LocalDate.of(2026, 11, 10), volta = LocalDate.of(2026, 11, 15))
        val depois = viagemDeTeste(ida = LocalDate.of(2026, 11, 12), volta = LocalDate.of(2026, 11, 20))
        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 13), listOf(depois, primeira), fuso)
        assertEquals(primeira.id, destino?.viagem?.id)
        assertEquals(LocalDate.of(2026, 11, 13), destino?.dia?.data)
    }

    @Test fun viagemEDiaSobreposicaoComConvidadoEscolheASua() {
        val convidado = viagemDeTeste(
            ida = LocalDate.of(2026, 11, 10),
            volta = LocalDate.of(2026, 11, 15),
            papel = PapelNaViagem.CONVIDADO,
        )
        val sua = viagemDeTeste(ida = LocalDate.of(2026, 11, 12), volta = LocalDate.of(2026, 11, 20))

        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 13), listOf(convidado, sua), fuso)

        assertEquals(sua.id, destino?.viagem?.id)
        assertEquals(LocalDate.of(2026, 11, 13), destino?.dia?.data)
    }

    @Test fun viagemEDiaSobreposicaoEntreConvidadosEscolheAQueComecouPrimeiro() {
        val primeira = viagemDeTeste(
            ida = LocalDate.of(2026, 11, 10),
            volta = LocalDate.of(2026, 11, 15),
            papel = PapelNaViagem.CONVIDADO,
        )
        val depois = viagemDeTeste(
            ida = LocalDate.of(2026, 11, 12),
            volta = LocalDate.of(2026, 11, 20),
            papel = PapelNaViagem.CONVIDADO,
        )

        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 13), listOf(depois, primeira), fuso)

        assertEquals(primeira.id, destino?.viagem?.id)
    }

    @Test fun viagemEDiaSoComConvidadoCobrindoEscolheEla() {
        val convidado = viagemDeTeste(
            ida = LocalDate.of(2026, 11, 10),
            volta = LocalDate.of(2026, 11, 15),
            papel = PapelNaViagem.CONVIDADO,
        )
        val suaForaDoDia = viagemDeTeste(ida = LocalDate.of(2026, 11, 16), volta = LocalDate.of(2026, 11, 20))

        val destino = ViagemDoDia.viagemEDia(LocalDate.of(2026, 11, 13), listOf(suaForaDoDia, convidado), fuso)

        assertEquals(convidado.id, destino?.viagem?.id)
        assertEquals(LocalDate.of(2026, 11, 13), destino?.dia?.data)
    }

    // MARK: - `lancar` (§10.3)

    /** Toque duplo em "Lançar": o `id` fora da fila vira no-op — sem gasto duplicado. */
    @Test fun lancarComItemForaDaFilaNaoGrava() = runTest {
        viagemNoBanco()
        val viagens = repositorio().observarViagens().first()
        val item = compra() // nunca entrou na fila
        val destino = ViagemDoDia.viagemEDia(item.recebidaEm.comoLocalDate(fuso), viagens, fuso)!!

        ViagemDoDia.lancar(item, destino.dia, repositorio(), fila) { false }

        assertEquals(0, banco().gastoDao().listarDoDia(destino.dia.id, userId).size)
    }

    /** "Lançar" tira o item da fila **antes** de gravar; `criadoEm` é o `recebidaEm`. */
    @Test fun lancarRemoveAntesDoSave() = runTest {
        val ciclo = viagemNoBanco()
        val recebida = Instant.parse("2026-11-14T14:32:00Z")
        val item = compra(valor = BigDecimal("30"), recebidaEm = recebida)
        fila.adicionar(item)
        val repoReal = repositorio()
        val viagens = repoReal.observarViagens().first()
        val destino = ViagemDoDia.viagemEDia(recebida.comoLocalDate(fuso), viagens, fuso)!!
        var estavaForaDaFilaAoGravar = false
        val repo = object : Repositorio by repoReal {
            override suspend fun criarGasto(
                diaId: UUID,
                titulo: String,
                valor: BigDecimal,
                categoria: Categoria,
                comprovante: ComprovanteParaGravar?,
                criadoEm: Instant?,
                moedaOriginal: String?,
                valorOriginal: BigDecimal?,
                cotacao: BigDecimal?,
                quemPagou: br.com.softspend.app.models.MarcaQuemPagou,
            ) {
                estavaForaDaFilaAoGravar = !fila.contem(item.id)
                repoReal.criarGasto(
                    diaId, titulo, valor, categoria, comprovante, criadoEm,
                    moedaOriginal, valorOriginal, cotacao, quemPagou,
                )
            }
        }

        ViagemDoDia.lancar(item, destino.dia, repo, fila) { false }

        assertTrue(estavaForaDaFilaAoGravar)
        assertTrue(fila.ler(userId).isEmpty())
        val gastos = banco().gastoDao().listarDoDia(destino.dia.id, userId)
        assertEquals(1, gastos.size)
        assertEquals(0, BigDecimal("30").compareTo(gastos.single().valor))
        assertEquals("Padaria", gastos.single().titulo)
        // `criadoEm` é quando a compra aconteceu, não quando foi lançada.
        assertEquals(recebida, gastos.single().criadoEm)
        assertEquals(
            0,
            BigDecimal("30").compareTo(banco().cicloDao().buscar(ciclo.id, userId)!!.gastoTotal),
        )
    }

    /** Falhou a gravação depois da remoção (dia que não existe no banco): a compra volta à fila. */
    @Test fun lancarQueFalhaDevolveACompraParaAFila() = runTest {
        val item = compra()
        fila.adicionar(item)
        val diaInexistente = Dia(
            id = UUID.randomUUID(), backendId = null,
            data = item.recebidaEm.comoLocalDate(fuso),
            saldo = BigDecimal.ZERO, gastos = emptyList(),
        )
        try {
            ViagemDoDia.lancar(item, diaInexistente, repositorio(), fila) { false }
            fail("lancar num dia inexistente tinha que falhar")
        } catch (e: Exception) { /* esperado */ }

        assertEquals(listOf(item), fila.ler(userId))
        assertEquals(0, banco().contar("gasto"))
    }

    /** O dia saiu da viagem depois da folha abrir: nada grava e a compra volta à fila. */
    @Test fun lancarEmDiaApagadoDevolveACompraParaAFila() = runTest {
        val ciclo = viagemNoBanco()
        val item = compra()
        fila.adicionar(item)
        val repo = repositorio()
        val destino = ViagemDoDia.viagemEDia(
            item.recebidaEm.comoLocalDate(fuso),
            repo.observarViagens().first(),
            fuso,
        )!!
        val dia = checkNotNull(banco().diaDao().buscar(destino.dia.id, userId))
        check(banco().diaDao().atualizar(dia.copy(deletadoEm = Instant.parse("2026-12-01T00:00:00Z")), userId))

        try {
            ViagemDoDia.lancar(item, destino.dia, repo, fila) { false }
            fail("lancar num dia apagado tinha que falhar")
        } catch (e: DiaApagado) {
            assertEquals(DiaApagado.MENSAGEM, e.message)
        }

        assertEquals(listOf(item), fila.ler(userId))
        assertEquals(0, banco().contar("gasto"))
        assertEquals(
            0,
            BigDecimal.ZERO.compareTo(banco().cicloDao().buscar(ciclo.id, userId)!!.gastoTotal),
        )
    }

    /**
     * O `contem` da 1ª tentativa roda um 2º `lancar` inteiro da mesma compra
     * antes de responder: no Android o id já está em `emAndamento`, então o
     * 2º é no-op e a 1ª grava **uma vez só**. Antes do `add` vir primeiro, o
     * 2º terminava de gravar e tirar da fila e a 1ª repetia o gasto.
     */
    @Test fun contemQueRodaOutroLancarNaoDuplica() = runTest {
        val item = compra()
        val itens = mutableListOf(item)
        val repo = FakeRepositorioViagens()
        val dia = Dia(
            id = UUID.randomUUID(), backendId = null,
            data = item.recebidaEm.comoLocalDate(fuso),
            saldo = BigDecimal.ZERO, gastos = emptyList(),
        )
        var primeiraLeitura = true
        val filaReentrante = object : FilaDeComprasAguardandoViagem {
            var elaMesma: FilaDeComprasAguardandoViagem? = null

            override fun ler(userId: String): List<CompraAguardandoViagem> =
                itens.filter { it.userId == userId }

            override fun contem(id: UUID): Boolean {
                // A leitura acontece antes do 2º `lancar`: mesmo que ele tire
                // o item da fila, esta 1ª chamada responde o `true` que viu.
                val estavaNaFila = itens.any { it.id == id }
                if (primeiraLeitura) {
                    primeiraLeitura = false
                    runBlocking {
                        ViagemDoDia.lancar(item, dia, repo, elaMesma!!) { false }
                    }
                }
                return estavaNaFila
            }

            override fun adicionar(compra: CompraAguardandoViagem) {
                itens += compra
            }

            override fun remover(id: UUID): Boolean =
                itens.removeAll { it.id == id }
        }.also { it.elaMesma = it }

        ViagemDoDia.lancar(item, dia, repo, filaReentrante) { false }

        assertEquals(1, repo.gastosGravados.size)
        assertTrue(itens.isEmpty())
    }

    /**
     * A fila não lê nem para conferir o `id`: nada é gravado, a pessoa é
     * avisada e a compra **não** fica presa — quando a leitura volta, o mesmo
     * "Lançar em …" grava normalmente.
     */
    @Test fun lancarComContemIlegivelLancaSemGravarNemPrender() = runTest {
        val item = compra()
        var contemDeveFalhar = true
        val itens = mutableListOf(item)
        val filaIlegivel = object : FilaDeComprasAguardandoViagem {
            override fun ler(userId: String): List<CompraAguardandoViagem> =
                itens.filter { it.userId == userId }

            override fun contem(id: UUID): Boolean {
                if (contemDeveFalhar) throw IOException("falha de leitura")
                return itens.any { it.id == id }
            }

            override fun adicionar(compra: CompraAguardandoViagem) {
                itens += compra
            }

            override fun remover(id: UUID): Boolean =
                itens.removeAll { it.id == id }
        }
        var gastosCriados = 0
        val repo = object : Repositorio by FakeRepositorioViagens() {
            override suspend fun criarGasto(
                diaId: UUID,
                titulo: String,
                valor: BigDecimal,
                categoria: Categoria,
                comprovante: ComprovanteParaGravar?,
                criadoEm: Instant?,
                moedaOriginal: String?,
                valorOriginal: BigDecimal?,
                cotacao: BigDecimal?,
                quemPagou: br.com.softspend.app.models.MarcaQuemPagou,
            ) {
                gastosCriados++
            }
        }
        val dia = Dia(
            id = UUID.randomUUID(), backendId = null,
            data = item.recebidaEm.comoLocalDate(fuso),
            saldo = BigDecimal.ZERO, gastos = emptyList(),
        )

        try {
            ViagemDoDia.lancar(item, dia, repo, filaIlegivel) { false }
            fail("lancar com a fila ilegível tinha que avisar")
        } catch (e: ErroCompraSemViagem.FilaIlegivel) {
            assertEquals("Não foi possível ler esta compra agora. Tente de novo.", e.message)
        }
        assertEquals(0, gastosCriados)

        contemDeveFalhar = false
        ViagemDoDia.lancar(item, dia, repo, filaIlegivel) { false }
        assertEquals(1, gastosCriados)
        assertTrue(itens.isEmpty())
    }

    /**
     * A fila lê mas não regrava (o `.tmp` é uma pasta): a compra não sai dela,
     * então **nenhum** gasto nasce. A pessoa é avisada e um segundo toque
     * repete o aviso, ainda sem gasto.
     */
    @Test fun lancarComFilaQueNaoGravaNaoCriaEAvisa() = runTest {
        viagemNoBanco()
        val item = compra()
        fila.adicionar(item)
        // Uma pasta no lugar do `.tmp` (com arquivo dentro): a fila lê mas
        // não grava — a escrita atômica falha e o `.tmp` sobrevive ao erro.
        val tmp = File(pasta, "${arquivo.name}.tmp")
        check(tmp.mkdir())
        File(tmp, "x").writeText("x")
        val repo = repositorio()
        val destino = ViagemDoDia.viagemEDia(
            item.recebidaEm.comoLocalDate(fuso),
            repo.observarViagens().first(),
            fuso,
        )!!

        try {
            ViagemDoDia.lancar(item, destino.dia, repo, fila) { false }
            fail("lancar com a fila sem gravar tinha que avisar")
        } catch (e: ErroCompraSemViagem.FilaNaoGravou) {
            assertEquals("Não foi possível lançar esta compra agora. Tente de novo.", e.message)
        }
        assertEquals(0, banco().contar("gasto"))
        assertEquals(listOf(item), fila.ler(userId))

        try {
            ViagemDoDia.lancar(item, destino.dia, repo, fila) { false }
            fail("segundo lancar sem a fila gravar tinha que avisar")
        } catch (e: ErroCompraSemViagem.FilaNaoGravou) { /* esperado */ }
        assertEquals(0, banco().contar("gasto"))
    }

    /**
     * Dois "Lançar" na mesma compra com a gravação ainda em voo: o 1º cria o
     * gasto e o 2º é no-op **silencioso** (nada de aviso falso de "compra
     * presa") — como o toque duplo já era tratado.
     */
    @Test fun doisLancarJuntosCriaUmaVezSemErro() = runTest {
        val item = compra()
        fila.adicionar(item)
        val chegouNoCriar = CompletableDeferred<Unit>()
        val liberarCriar = CompletableDeferred<Unit>()
        var gastosCriados = 0
        val repo = object : Repositorio by FakeRepositorioViagens() {
            override suspend fun criarGasto(
                diaId: UUID,
                titulo: String,
                valor: BigDecimal,
                categoria: Categoria,
                comprovante: ComprovanteParaGravar?,
                criadoEm: Instant?,
                moedaOriginal: String?,
                valorOriginal: BigDecimal?,
                cotacao: BigDecimal?,
                quemPagou: br.com.softspend.app.models.MarcaQuemPagou,
            ) {
                chegouNoCriar.complete(Unit)
                liberarCriar.await()
                gastosCriados++
            }
        }
        val dia = Dia(
            id = UUID.randomUUID(), backendId = null,
            data = item.recebidaEm.comoLocalDate(fuso),
            saldo = BigDecimal.ZERO, gastos = emptyList(),
        )

        val primeiro = async(Dispatchers.Default) {
            ViagemDoDia.lancar(item, dia, repo, fila) { false }
        }
        // O 1º está dentro do criarGasto; o 2º toque chega agora: no-op, sem erro.
        chegouNoCriar.await()
        ViagemDoDia.lancar(item, dia, repo, fila) { false }
        liberarCriar.complete(Unit)
        primeiro.await()

        assertEquals(1, gastosCriados)
        assertTrue(fila.ler(userId).isEmpty())
    }

    /** Sem espaço (banco só em memória): recusa **antes** de gravar e sem tirar da fila. */
    @Test fun lancarSemEspacoNaoGravaNemTira() = runTest {
        viagemNoBanco()
        val item = compra()
        fila.adicionar(item)
        val destino = ViagemDoDia.viagemEDia(
            item.recebidaEm.comoLocalDate(fuso),
            repositorio().observarViagens().first(),
            fuso,
        )!!

        try {
            ViagemDoDia.lancar(item, destino.dia, repositorio(), fila) { true }
            fail("lancar sem espaço tinha que lançar SemEspaco")
        } catch (e: ErroCompraSemViagem.SemEspaco) {
            assertEquals("Sem espaço no celular; libere espaço e lance de novo.", e.message)
        }

        assertEquals(1, fila.ler(userId).size)
        assertEquals(0, banco().contar("gasto"))
    }

    /** Banco só em memória por erro passageiro: a mesma recusa, com a frase de fechar e abrir o app. */
    @Test fun lancarComBancoPassageiroNaoGravaNemTira() = runTest {
        viagemNoBanco()
        val item = compra()
        fila.adicionar(item)
        val destino = ViagemDoDia.viagemEDia(
            item.recebidaEm.comoLocalDate(fuso),
            repositorio().observarViagens().first(),
            fuso,
        )!!

        try {
            ViagemDoDia.lancar(item, destino.dia, repositorio(), fila, bancoPassageiro = { true }) { true }
            fail("lancar com o banco passageiro tinha que lançar SemEspaco")
        } catch (e: ErroCompraSemViagem.SemEspaco) {
            assertEquals("Não foi possível abrir seus dados agora. Feche e abra o app de novo.", e.message)
        }

        assertEquals(1, fila.ler(userId).size)
        assertEquals(0, banco().contar("gasto"))
    }

    /** O valor vai e volta como texto no JSON, sem perder casas ("43.10" não vira 43.1). */
    @Test fun valorVoltaSemPerderCasas() {
        val item = compra(valor = BigDecimal("43.10"))
        fila.adicionar(item)
        val lida = ComprasAguardandoViagem(arquivo).ler(userId).single()
        assertEquals("43.10", lida.valor.toPlainString())
        assertTrue(arquivo.readText().contains("\"valor\":\"43.10\""))
    }
}
