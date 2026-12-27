package br.com.softspend.app.services

import br.com.softspend.app.models.Categoria
import br.com.softspend.app.models.CicloSoftex
import br.com.softspend.app.models.DiaSoftex
import br.com.softspend.app.models.PapelNaViagem
import br.com.softspend.app.models.SyncStatus
import br.com.softspend.app.models.UserDTO
import br.com.softspend.app.models.Viagem
import br.com.softspend.app.network.FakeListasAPI
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Porta do `RegistroApplePayTests` e do `UsuarioSalvoTests` do iOS
 * (docs/open-finance-e-atalhos-android.md §4.7) — menos os casos de cartão e
 * de moeda (D4). Room em memória pelo `RepositorioViagens` de verdade e a fila
 * "sem viagem" num arquivo temporário.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class RegistroRapidoTest {
    @get:Rule val pasta = TemporaryFolder()

    private val userId = "u1"
    private val s = CenarioDeSync(userId)
    private val fuso: ZoneId = ZoneId.systemDefault()
    private val usuario = GuardaUsuarioEmMemoria().apply { salvo = UserDTO(userId, "Ana", "ana", "ana@exemplo.com") }
    private val repo = RepositorioViagens(
        banco = s.banco,
        api = FakeListasAPI(),
        usuarioAtual = { usuario.ler()?.id },
        estaConectado = { false },
        semEspaco = { false },
        relogio = s.relogio,
    )
    private val fila by lazy { ComprasAguardandoViagem(File(pasta.root, ComprasAguardandoViagem.NOME_ARQUIVO)) }
    private var agora: Instant = s.agora
    private val hoje: LocalDate get() = agora.atZone(fuso).toLocalDate()

    @After fun fechar() = s.close()

    // region Apoio

    /** Viagem com um dia em cada data de [dias] (deslocamento em dias a partir de hoje). */
    private suspend fun viagem(
        vararg dias: Long,
        titulo: String = "Cuiabá, MT",
        dono: String = userId,
        papel: String = PapelNaViagem.DONO,
    ): Pair<CicloSoftex, List<DiaSoftex>> {
        val ciclo = s.inserirCiclo(titulo = titulo, valorTotal = BigDecimal("700"), diaria = BigDecimal("100"), dono = dono, papel = papel)
        val criados = dias.map { s.inserirDia(ciclo.id, data = s.hoje(it), dono = dono) }
        return ciclo to criados
    }

    private suspend fun registrar(
        valor: String = "12,34",
        estabelecimento: String = "Padaria",
        semEspaco: Boolean = false,
        filaUsada: FilaDeComprasAguardandoViagem = fila,
        avisos: AvisosDeDiaria? = null,
        bancoPassageiro: Boolean = false,
    ): ResultadoRegistro = RegistroRapido.registrar(
        valor = valor,
        estabelecimento = estabelecimento,
        usuario = usuario,
        fila = filaUsada,
        repositorio = repo,
        semEspaco = { semEspaco },
        bancoPassageiro = { bancoPassageiro },
        agora = agora,
        fuso = fuso,
        avisos = avisos,
    )

    private fun dec(texto: String) = BigDecimal(texto)

    /** Conta qualquer chamada ao caminho antigo, que montaria o histórico inteiro. */
    private class RepositorioContandoViagens(
        private val base: Repositorio,
    ) : Repositorio by base {
        var chamadasObservarViagens = 0

        override fun observarViagens(): Flow<List<Viagem>> {
            chamadasObservarViagens++
            return base.observarViagens()
        }
    }

    // endregion

    // region Gravação

    @Test fun gravaNoDiaDeHojeESomaNoTotal() = runTest {
        val (ciclo, dias) = viagem(0, 1)

        val r = registrar("R$ 12,34", "PADARIA PÃO QUENTE")

        assertEquals(ResultadoRegistro.Gravado("Padaria Pão Quente", dec("12.34"), "Cuiabá, MT", hoje), r)
        val gasto = s.gastos().single()
        assertEquals(dias[0].id, gasto.diaId)
        assertEquals("Padaria Pão Quente", gasto.titulo)
        assertValor("12.34", gasto.valor)
        assertEquals(SyncStatus.PENDING.valor, gasto.syncStatusRaw)
        assertEquals(agora, gasto.criadoEm)
        assertValor("12.34", s.ciclo(ciclo.id)!!.gastoTotal)
        assertTrue(fila.todas().isEmpty())
    }

    /** Com uma duplicata antiga no mesmo dia, o gasto vai para a cópia que o servidor conhece. */
    @Test fun diaDuplicadoGravaNoQueJaEstaNoServidor() = runTest {
        val (ciclo, _) = viagem()
        val semServidor = DiaSoftex(
            id = UUID.fromString("00000000-0000-0000-0000-000000000001"),
            cicloId = ciclo.id,
            data = hoje,
            saldo = dec("100"),
        )
        val doServidor = semServidor.copy(
            id = UUID.fromString("00000000-0000-0000-0000-000000000002"),
            backendId = 22L,
            syncStatusRaw = SyncStatus.SYNCED.valor,
        )
        check(s.banco.diaDao().inserir(semServidor, userId))
        check(s.banco.diaDao().inserir(doServidor, userId))

        val r = registrar()

        assertTrue(r is ResultadoRegistro.Gravado)
        assertEquals(doServidor.id, s.gastos().single().diaId)
    }

    @Test fun naoDuplicaOGastoNoDia() = runTest {
        viagem(0)
        registrar()
        assertEquals(1, s.gastos().size)
        registrar("50,00", "Outro lugar")
        assertEquals(2, s.gastos().size)
    }

    /**
     * Histórico grande, registro frio: a compra cai no dia de hoje e a segunda
     * igual é recusada sem passar pelo `observarViagens` — as 50 viagens não
     * são montadas e a duplicata não percorre os 2.000 gastos em memória. Os
     * 5 s são de relógio de parede e medem só os dois registros (a semente fica fora).
     */
    @Test fun com50ViagensE2000GastosGravaNoDiaCertoEBarraDuplicataSemObservarViagens() = runTest {
        val atual = s.inserirCiclo(titulo = "Atual")
        val diaAtual = s.inserirDia(atual.id, data = hoje)
        val diasDas50 = mutableListOf(diaAtual)
        for (i in 1 until 50) {
            val antiga = s.inserirCiclo(titulo = "Antiga $i")
            diasDas50 += s.inserirDia(antiga.id, data = hoje.minusDays((i + 1).toLong()))
        }
        for (dia in diasDas50) repeat(40) { s.inserirGasto(dia.id) }
        assertEquals(2_000, s.gastos().size)

        val contado = RepositorioContandoViagens(repo)
        val inicio = System.nanoTime()
        val primeiro = RegistroRapido.registrar(
            valor = "12,34", estabelecimento = "Padaria", usuario = usuario, fila = fila,
            repositorio = contado, semEspaco = { false }, agora = agora, fuso = fuso,
        )
        val segundo = RegistroRapido.registrar(
            valor = "12,34", estabelecimento = "Padaria", usuario = usuario, fila = fila,
            repositorio = contado, semEspaco = { false }, agora = agora, fuso = fuso,
        )
        val milissegundos = (System.nanoTime() - inicio) / 1_000_000

        assertTrue(primeiro is ResultadoRegistro.Gravado)
        assertEquals(ResultadoRegistro.Duplicado, segundo)
        assertEquals(0, contado.chamadasObservarViagens)
        val gastosDoDia = s.banco.gastoDao().listarDoDia(diaAtual.id, userId).filter { it.deletadoEm == null }
        assertEquals(41, gastosDoDia.size)
        assertTrue(gastosDoDia.any { it.titulo == "Padaria" && it.criadoEm == agora })
        assertTrue("dois registros levaram ${milissegundos}ms", milissegundos < 5_000)
    }

    @Test fun categoriaSugerida() = runTest {
        viagem(0)
        registrar("30,00", "Uber")
        registrar("40,00", "Cinemark")
        registrar("10,00", "Estabelecimento Sem Nome Conhecido")

        val gastos = s.gastos()
        assertEquals(Categoria.TRANSPORTE, gastos.first { it.titulo == "Uber" }.categoria)
        assertEquals(Categoria.LAZER, gastos.first { it.titulo == "Cinemark" }.categoria)
        assertEquals(Categoria.OUTROS, gastos.first { it.titulo == "Estabelecimento Sem Nome Conhecido" }.categoria)
    }

    @Test fun estabelecimentoVazioViraCompraNoCartao() = runTest {
        viagem(0)
        registrar("10,00", "   ")
        assertEquals("Compra no cartão", s.gastos().single().titulo)
    }

    @Test fun tituloCortadoEm60Caracteres() = runTest {
        viagem(0)
        registrar("10,00", "A".repeat(80))
        assertEquals(60, s.gastos().single().titulo.length)
    }

    // endregion

    // region Qual viagem conta

    @Test fun viagemEncerradaNaoConta() = runTest {
        viagem(-5, -3)
        assertTrue(registrar() is ResultadoRegistro.GuardadoSemViagem)
        assertTrue(s.gastos().isEmpty())
    }

    @Test fun viagemFuturaNaoConta() = runTest {
        viagem(2, 4)
        assertTrue(registrar() is ResultadoRegistro.GuardadoSemViagem)
        assertTrue(s.gastos().isEmpty())
    }

    @Test fun viagemApagadaNaoConta() = runTest {
        val (ciclo, _) = viagem(0)
        s.alterarCiclo(ciclo.id) { it.copy(deletadoEm = agora) }
        assertTrue(registrar() is ResultadoRegistro.GuardadoSemViagem)
    }

    @Test fun viagemDeOutroUsuarioNaoConta() = runTest {
        viagem(0, dono = "u2")
        assertTrue(registrar() is ResultadoRegistro.GuardadoSemViagem)
        assertEquals(1, fila.ler(userId).size)
    }

    @Test fun sobreposicaoUsaAQueComecouPrimeiro() = runTest {
        viagem(-2, -1, 0, 1, titulo = "Primeira")
        viagem(0, 1, 2, titulo = "Segunda")
        val r = registrar() as ResultadoRegistro.Gravado
        assertEquals("Primeira", r.viagem)
    }

    @Test fun sobreposicaoComConvidadoUsaASua() = runTest {
        viagem(-2, -1, 0, 1, titulo = "Viagem do grupo", papel = PapelNaViagem.CONVIDADO)
        val (_, diasSua) = viagem(0, 1, 2, titulo = "Minha viagem")

        val r = registrar() as ResultadoRegistro.Gravado

        assertEquals("Minha viagem", r.viagem)
        assertEquals(diasSua[0].id, s.gastos().single().diaId)
        assertTrue(RegistroRapido.texto(r).contains("Minha viagem"))
    }

    // endregion

    // region Fila "sem viagem"

    @Test fun semViagemVaiParaFila() = runTest {
        val r = registrar("R$ 43,10", "PIZZARIA SPOLETO")

        assertEquals(ResultadoRegistro.GuardadoSemViagem("Pizzaria Spoleto", dec("43.10")), r)
        val item = fila.ler(userId).single()
        assertValor("43.10", item.valor)
        assertEquals("Pizzaria Spoleto", item.estabelecimento)
        assertEquals(null, item.cartao)
        assertEquals(agora, item.recebidaEm)
        assertEquals(Categoria.ALIMENTACAO, item.categoria)
        assertTrue(s.gastos().isEmpty())
    }

    @Test fun viagemSemDiaLocalDeHojeVaiParaFila() = runTest {
        // O intervalo (ontem → amanhã) contém hoje, mas o dia de hoje não existe no aparelho.
        viagem(-1, 1)
        assertTrue(registrar() is ResultadoRegistro.GuardadoSemViagem)
        assertEquals(1, fila.ler(userId).size)
    }

    @Test fun falhaNaGravacaoDaFilaPropagaErro() = runTest {
        // A "pasta" da fila é um arquivo comum: a gravação atômica não tem onde escrever.
        val naoEhPasta = pasta.newFile("nao-eh-pasta")
        val filaQueFalha = ComprasAguardandoViagem(File(naoEhPasta, ComprasAguardandoViagem.NOME_ARQUIVO))
        try {
            registrar(filaUsada = filaQueFalha)
            fail("a falha da fila tinha de chegar a quem chamou (a tela diz \"Não consegui gravar\")")
        } catch (e: AssertionError) {
            throw e
        } catch (e: Exception) {
            // A tela responde com RegistroRapido.TEXTO_FALHA (RegistrarGastoViewModelTest).
        }
        assertTrue(filaQueFalha.ler(userId).isEmpty())
    }

    // endregion

    // region Duplicata (janela de 60 s)

    @Test fun duplicataEm30sEhBarrada() = runTest {
        viagem(0)
        registrar("12,34", "Padaria")
        agora = agora.plusSeconds(30)
        assertEquals(ResultadoRegistro.Duplicado, registrar("12,34", "Padaria"))
        assertEquals(1, s.gastos().size)
    }

    @Test fun compraEm61sGrava() = runTest {
        viagem(0)
        registrar("12,34", "Padaria")
        agora = agora.plusSeconds(61)
        assertTrue(registrar("12,34", "Padaria") is ResultadoRegistro.Gravado)
        assertEquals(2, s.gastos().size)
    }

    @Test fun duplicataComTituloEmOutraCaixaEAcento() = runTest {
        viagem(0)
        registrar("12,34", "Pão de Açúcar")
        agora = agora.plusSeconds(10)
        assertEquals(ResultadoRegistro.Duplicado, registrar("12,34", "PAO  DE  ACUCAR"))
    }

    @Test fun valorDiferenteNaoEhDuplicata() = runTest {
        viagem(0)
        registrar("12,34", "Padaria")
        agora = agora.plusSeconds(10)
        assertTrue(registrar("12,35", "Padaria") is ResultadoRegistro.Gravado)
    }

    @Test fun duplicataContraItemDaFila() = runTest {
        registrar("12,34", "Padaria")
        agora = agora.plusSeconds(10)
        assertEquals(ResultadoRegistro.Duplicado, registrar("12,34", "Padaria"))
        assertEquals(1, fila.ler(userId).size)
    }

    /**
     * A mesma compra está na fila, mas o arquivo não lê na conferência. Mesmo
     * se a leitura voltar antes do `adicionar`, o registro falha antes de
     * gravar — a compra não entra repetida (a tela responde `TEXTO_FALHA`).
     */
    @Test fun filaIlegivelNaDuplicataNaoGravaNemDeixaRepetir() = runTest {
        val original = CompraAguardandoViagem(
            id = UUID.randomUUID(), userId = userId, valor = dec("12.34"), estabelecimento = "Padaria",
            cartao = null, categoria = Categoria.ALIMENTACAO, recebidaEm = agora.minusSeconds(10),
        )
        fila.adicionar(original)
        val arquivo = File(pasta.root, ComprasAguardandoViagem.NOME_ARQUIVO)
        val conteudoOriginal = arquivo.readBytes()
        // Uma pasta no lugar do arquivo: existe, mas não lê.
        check(arquivo.delete())
        check(arquivo.mkdir())
        var chamadasAdicionar = 0
        val filaQueVoltaNoMeio = object : FilaDeComprasAguardandoViagem {
            override fun ler(userId: String): List<CompraAguardandoViagem> = fila.ler(userId)

            override fun contem(id: UUID): Boolean = fila.contem(id)

            override fun adicionar(compra: CompraAguardandoViagem) {
                chamadasAdicionar++
                if (arquivo.isDirectory) {
                    check(arquivo.delete())
                    arquivo.writeBytes(conteudoOriginal)
                }
                fila.adicionar(compra)
            }

            override fun remover(id: UUID): Boolean = fila.remover(id)
        }

        try {
            registrar("12,34", "Padaria", filaUsada = filaQueVoltaNoMeio)
            fail("com a fila ilegível o registro tinha que falhar antes de gravar")
        } catch (e: IOException) {
            // Esperado: quem chamou transforma a exceção em RegistroRapido.TEXTO_FALHA.
        } finally {
            if (arquivo.isDirectory) {
                check(arquivo.delete())
                arquivo.writeBytes(conteudoOriginal)
            }
        }

        assertEquals(0, chamadasAdicionar)
        assertTrue(s.gastos().isEmpty())
        assertEquals(listOf(original.id), fila.ler(userId).map { it.id })
    }

    @Test fun gastoApagadoNaoContaParaDuplicata() = runTest {
        viagem(0)
        registrar("12,34", "Padaria")
        val apagado = s.gastos().single()
        s.alterarGasto(apagado.id) { it.copy(deletadoEm = agora) }
        agora = agora.plusSeconds(10)
        assertTrue(registrar("12,34", "Padaria") is ResultadoRegistro.Gravado)
    }

    @Test fun gastoLancadoPorOutraContaNaoEhDuplicata() = runTest {
        viagem(0, papel = PapelNaViagem.CONVIDADO)
        registrar("150,00", "Restaurante")
        val lancadoPelaAna = s.gastos().single()
        s.alterarGasto(lancadoPelaAna.id) { it.copy(lancadoPor = "ana") }
        agora = agora.plusSeconds(10)

        assertTrue(registrar("150,00", "Restaurante") is ResultadoRegistro.Gravado)
        assertEquals(2, s.gastos().size)
    }

    @Test fun gastoLancadoPeloProprioUsuarioEhDuplicata() = runTest {
        viagem(0, papel = PapelNaViagem.CONVIDADO)
        registrar("150,00", "Restaurante")
        val lancadoPorMim = s.gastos().single()
        s.alterarGasto(lancadoPorMim.id) { it.copy(lancadoPor = userId) }
        agora = agora.plusSeconds(10)

        assertEquals(ResultadoRegistro.Duplicado, registrar("150,00", "Restaurante"))
        assertEquals(1, s.gastos().size)
    }

    @Test fun gastoSemLancadoPorEhDuplicata() = runTest {
        viagem(0, papel = PapelNaViagem.CONVIDADO)
        registrar("150,00", "Restaurante")
        val semAutor = s.gastos().single()
        s.alterarGasto(semAutor.id) { it.copy(lancadoPor = null) }
        agora = agora.plusSeconds(10)

        assertEquals(ResultadoRegistro.Duplicado, registrar("150,00", "Restaurante"))
        assertEquals(1, s.gastos().size)
    }

    @Test fun duplicataDeOutroUsuarioNaoConta() = runTest {
        // Mesma compra, há 10 s, mas na fila e na viagem de outra conta.
        val (_, diasOutro) = viagem(0, dono = "u2")
        s.inserirGasto(diasOutro[0].id, valor = dec("12.34"), titulo = "Padaria", dono = "u2")
        fila.adicionar(
            CompraAguardandoViagem(
                id = UUID.randomUUID(), userId = "u2", valor = dec("12.34"), estabelecimento = "Padaria",
                cartao = null, categoria = Categoria.ALIMENTACAO, recebidaEm = agora.minusSeconds(10),
            ),
        )
        assertTrue(registrar("12,34", "Padaria") is ResultadoRegistro.GuardadoSemViagem)
    }

    // endregion

    // region Recusas

    @Test fun valorInvalido() = runTest {
        viagem(0)
        for (texto in listOf("0", "", "abc", "R$ 100.001,00")) {
            assertEquals(texto, ResultadoRegistro.Recusado(MotivoRecusa.ValorInvalido), registrar(texto))
        }
        assertTrue(s.gastos().isEmpty())
        assertTrue(fila.ler(userId).isEmpty())
    }

    /**
     * O `UsuarioSalvoTests` do iOS: o registro usa o `user_data` salvo, não o
     * token — com `user_data` e sem token no cofre, grava; sem usuário, recusa.
     */
    @Test fun semUsuarioRecusaENaoGrava() = runTest {
        viagem(0)
        // Este cenário não tem cofre de tokens nenhum: só o `user_data`.
        assertTrue(registrar() is ResultadoRegistro.Gravado)

        usuario.apagar()
        agora = agora.plusSeconds(120)
        assertEquals(ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario), registrar("99,00", "Outra"))
        assertEquals(1, s.gastos().size)
        assertTrue(fila.todas().isEmpty())
    }

    @Test fun usuarioComIdVazioRecusa() = runTest {
        usuario.gravar(UserDTO("", "Ana", "ana", "ana@exemplo.com"))
        assertEquals(ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario), registrar())
        assertTrue(fila.todas().isEmpty())
    }

    @Test fun bancoPassageiroRecusaAntesDeGravarENaoMexeNaFila() = runTest {
        viagem(0)
        assertEquals(
            ResultadoRegistro.Recusado(MotivoRecusa.BancoPassageiro),
            registrar(semEspaco = true, bancoPassageiro = true),
        )
        assertTrue(s.gastos().isEmpty())
        assertTrue(fila.todas().isEmpty())
    }

    @Test fun semEspacoRecusaAntesDeGravarENaoMexeNaFila() = runTest {
        viagem(0)
        assertEquals(ResultadoRegistro.Recusado(MotivoRecusa.SemEspaco), registrar(semEspaco = true))
        assertTrue(s.gastos().isEmpty())
        assertTrue(fila.todas().isEmpty())
        // Nem o arquivo da fila nasce.
        assertFalse(File(pasta.root, ComprasAguardandoViagem.NOME_ARQUIVO).exists())
    }

    @Test fun diaApagadoNaCorridaDaGravacaoRecusaComAFrase() = runTest {
        val viagemDeHoje = viagemDeTeste(ida = hoje, volta = hoje)
        val dia = viagemDeHoje.dias.single()
        val repositorioQueFalhaNaGravacao = object : Repositorio by FakeRepositorioViagens() {
            override suspend fun destinoNoDia(data: LocalDate, fuso: ZoneId): ViagemDoDia.Destino =
                ViagemDoDia.Destino(viagemDeHoje, dia)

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
                throw DiaApagado()
            }
        }

        val resultado = RegistroRapido.registrar(
            valor = "12,34",
            estabelecimento = "Padaria",
            usuario = usuario,
            fila = fila,
            repositorio = repositorioQueFalhaNaGravacao,
            semEspaco = { false },
            agora = agora,
            fuso = fuso,
        )

        assertEquals(ResultadoRegistro.Recusado(MotivoRecusa.DiaApagado), resultado)
        assertEquals(DiaApagado.MENSAGEM, RegistroRapido.texto(resultado))
        assertTrue(fila.todas().isEmpty())
    }

    // endregion

    // region Aviso de diária depois de gravar (D6)

    @Test fun gravadoConfereOAvisoDeDiariaSemPedirPermissao() = runTest {
        viagem(0)
        val negada = BancadaDeAvisos(
            CoroutineScope(Dispatchers.Unconfined),
            permissao = PermissaoFalsa(permitidaAgora = false, versaoSdk = 33, resposta = true),
        )

        registrar("90,00", "Restaurante", avisos = negada.avisos)

        // O aviso não sai nem fica marcado como dado; o formulário nunca vira um pedido de permissão.
        assertTrue(negada.guarda.chaves.isEmpty())
        assertEquals(0, negada.permissao.pedidos)
        assertTrue(negada.notificador.enviadas.isEmpty())
    }

    @Test fun gravadoComPermissaoDadaNotifica() = runTest {
        viagem(0)
        val dada = BancadaDeAvisos(CoroutineScope(Dispatchers.Unconfined))

        registrar("90,00", "Restaurante", avisos = dada.avisos)

        assertEquals(1, dada.notificador.enviadas.size)
        assertEquals("Você usou 80% da diária de hoje", dada.notificador.enviadas.single().second.titulo)
    }

    @Test fun guardadoSemViagemNaoAvisa() = runTest {
        val dada = BancadaDeAvisos(CoroutineScope(Dispatchers.Unconfined))
        registrar("90,00", "Restaurante", avisos = dada.avisos)
        assertTrue(dada.guarda.chaves.isEmpty())
        assertTrue(dada.notificador.enviadas.isEmpty())
    }

    // endregion

    // region Textos (§4.4)

    @Test fun textosDaTela() {
        assertEquals(
            "Gasto de R$ 12,34 em Padaria registrado em Cuiabá, MT, dia 1.",
            RegistroRapido.texto(ResultadoRegistro.Gravado("Padaria", dec("12.34"), "Cuiabá, MT", LocalDate.of(2026, 9, 1))),
        )
        assertEquals(
            "Gasto de R$ 43,10 em Spoleto guardado: abra o SoftSpend para lançar numa viagem.",
            RegistroRapido.texto(ResultadoRegistro.GuardadoSemViagem("Spoleto", dec("43.10"))),
        )
        assertEquals("Essa compra já estava registrada.", RegistroRapido.texto(ResultadoRegistro.Duplicado))
        assertEquals("Abra o SoftSpend e entre na sua conta.", RegistroRapido.texto(ResultadoRegistro.Recusado(MotivoRecusa.SemUsuario)))
        assertEquals("Não entendi o valor da compra.", RegistroRapido.texto(ResultadoRegistro.Recusado(MotivoRecusa.ValorInvalido)))
        assertEquals(
            "Sem espaço no celular; libere espaço e lance no app.",
            RegistroRapido.texto(ResultadoRegistro.Recusado(MotivoRecusa.SemEspaco)),
        )
        assertEquals(
            "Não foi possível abrir seus dados agora. Feche e abra o app de novo.",
            RegistroRapido.texto(ResultadoRegistro.Recusado(MotivoRecusa.BancoPassageiro)),
        )
        assertEquals("Não consegui gravar a compra. Lance no app.", RegistroRapido.TEXTO_FALHA)
    }

    // endregion
}
