package br.com.softspend.app.services

import android.content.Context
import br.com.softspend.app.models.BancoLocal
import br.com.softspend.app.models.PainelHoje
import br.com.softspend.app.network.Cofre
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

// Espelho de `Services/ApagarDadosLocais.swift` do iOS. Limpeza local ao
// excluir a conta (a §2 de `docs/publicacao.md` de lá, "Exclusão de conta
// pelo app" — a Play Store tem a mesma exigência): depois do
// `DELETE /auth/conta` dar certo, o aparelho não pode continuar guardando
// os dados dela.

/**
 * O ponto único que apaga os dados locais de um `userId`. Chamado pelo
 * `AuthService` para cada exclusão pendente ([ExclusoesPendentes]): depois do
 * `DELETE /auth/conta` dar certo, ou depois de a sessão da conta acabar com a
 * resposta do DELETE perdida. Recusado pelo servidor, nada local sai.
 *
 * O banco guarda várias contas, então a limpeza dele é por `userId` (os
 * dados dos outros usuários do aparelho ficam); as SharedPreferences e o
 * cofre só guardam a conta logada, então a limpeza deles é por arquivo.
 */
object ApagarDadosLocais {

    /**
     * Tira do aparelho tudo que é do [userId]:
     *
     * - no banco, as viagens dele — a cascata leva os dias e os gastos (e os
     *   ponteiros das notas, que moram na linha do gasto). Itens `pending` ou
     *   com `deletadoEm` saem também: a conta não existe mais no servidor e o
     *   sync nunca mais vai rodar para ela. Exceção: quando o banco abriu só
     *   em memória por falta de espaço ou erro passageiro ([BancoLocal.Abertura.soEmMemoria]),
     *   a limpeza por `userId` não tocaria o `softspend.db` do disco — onde os
     *   dados da conta excluída ficariam gravados — então o arquivo sai com o
     *   `-wal` e o `-shm`;
     * - as SharedPreferences do app (`usuario`, com o `user_data`, o tema, o
     *   "Bloquear o app" (`bloqueioAtivo`) e as chaves dos avisos de diária;
     *   só a escolha "Avisos de diária" fica);
     * - todos os segredos do [cofre] (hoje os dois tokens da sessão);
     * - os relatórios exportados no Fechar viagem (`cacheDir/relatorios/`,
     *   fase 4e): têm dado financeiro e só existem enquanto a folha de
     *   compartilhar precisa deles;
     * - as notas cifradas dele (`noBackupFilesDir/comprovantes/<userId>/`), a
     *   pasta `cacheDir/camera/` (fase 5a) e as compras da fila "sem viagem"
     *   dele (`noBackupFilesDir/compras-aguardando-viagem.json`, fase 5e). A
     *   chave do Keystore fica;
     * - as cópias de quarentena, que misturam usuários e por isso saem todas,
     *   sem filtro por conta: `filesDir/softspend-backup-*`
     *   ([BancoLocal.PREFIXO_BACKUP], o banco inteiro) e
     *   `noBackupFilesDir/compras-aguardando-viagem.json.corrompido-*` (a fila
     *   inteira — têm estabelecimento e valor de gastos);
     * - o resumo do widget (`noBackupFilesDir/painel-hoje.json`, fase 9b),
     *   avisando o widget para voltar a "Sem viagem";
     * - a nota recebida pelo "Compartilhar" que ainda esperava (só na memória,
     *   sem `userId`: qualquer limpeza de conta a descarta).
     *
     * [banco] é preguiçoso: abrir o banco não é motivo para deixar as
     * preferências e o cofre para trás. Falha numa parte não impede as
     * outras; a falha do banco — e a das preferências, do cofre, das notas,
     * da fila, das quarentenas, do resumo e da nota recebida — sobe no fim
     * para o chamador. A
     * limpeza é idempotente: o `AuthService` guarda a exclusão como pendente
     * ([ExclusoesPendentes]) e repete até ela terminar sem falha.
     *
     * [somenteDaConta]: outra conta já entrou no aparelho (a limpeza foi
     * retomada depois). Saem só as partes que são do [userId] — as linhas
     * dele no banco, as notas, as compras da fila — e as quarentenas, que
     * misturam usuários; as preferências, o cofre, os relatórios, a câmera e o
     * resumo do widget são da conta logada agora e ficam (os da conta
     * excluída já saíram na saída da sessão dela). Com o banco só em memória
     * ([BancoLocal.Abertura.soEmMemoria]) as linhas dele no disco não são
     * alcançáveis sem apagar a conta de agora junto: falha, e a limpeza tenta
     * de novo na próxima abertura.
     *
     * [apagarNotasDoUsuario] e [removerComprasDoUsuario] entram por parâmetro
     * para o teste simular a falha sem depender de permissão do sistema de
     * arquivos; em produção são os pontos únicos das notas e da fila.
     * [apagarCopiaDeQuarentena] idem, para cada cópia de quarentena (pasta
     * `softspend-backup-*` ou arquivo `.corrompido-*`): devolve se saiu.
     */
    suspend fun apagar(
        userId: String,
        contexto: Context,
        cofre: Cofre,
        apagarNotasDoUsuario: (File, String) -> Boolean = { raiz, id -> NotasCifradas.apagarDoUsuario(raiz, id) },
        removerComprasDoUsuario: (File, String) -> Boolean = { raiz, id -> ComprasAguardandoViagem.removerDoUsuario(raiz, id) },
        apagarCopiaDeQuarentena: (File) -> Boolean = { it.deleteRecursively() },
        apagarResumoDoWidget: (File) -> Boolean = { arquivo -> PainelHoje.apagar(arquivo) },
        avisadorDoWidget: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
        /**
         * Esvazia a nota recebida pelo "Compartilhar" (regra 8 do plano). Como
         * ela mora só na memória e não carrega o `userId`, qualquer limpeza de
         * conta a descarta — inclusive a retomada `somenteDaConta` — em vez de
         * arriscar entregá-la à conta errada.
         */
        esvaziarNotaRecebida: () -> Unit = {},
        somenteDaConta: Boolean = false,
        banco: suspend () -> BancoLocal.Abertura,
    ) {
        val falhaNaNotaRecebida = try {
            esvaziarNotaRecebida()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        val falhaNoBanco = try {
            val abertura = banco()
            if (abertura.soEmMemoria) {
                check(!somenteDaConta) { "Banco só em memória: as linhas da conta no disco ficam para a próxima abertura." }
                apagarArquivosDoBanco(contexto)
            } else {
                abertura.banco.cicloDao().apagarDoUsuario(userId)
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        if (somenteDaConta) {
            val falhaNosArquivos = apagarArquivos(
                contexto, userId, apagarNotasDoUsuario, removerComprasDoUsuario, apagarCopiaDeQuarentena,
                incluirCamera = false,
            )
            (falhaNaNotaRecebida ?: falhaNoBanco ?: falhaNosArquivos)?.let { throw it }
            return
        }
        val falhaNasPreferencias = runCatching { apagarPreferencias(contexto) }.exceptionOrNull()
        val falhaNoCofre = runCatching { apagarCofre(cofre) }.exceptionOrNull()
        val falhaNosRelatorios = runCatching { PastaDeRelatorios.apagarTodos(contexto.cacheDir) }.exceptionOrNull()
        val falhaNosArquivos = apagarArquivos(
            contexto, userId, apagarNotasDoUsuario, removerComprasDoUsuario, apagarCopiaDeQuarentena,
        )
        val falhaNoResumo = apagarResumo(contexto, apagarResumoDoWidget, avisadorDoWidget)
        (falhaNaNotaRecebida ?: falhaNoBanco ?: falhaNasPreferencias ?: falhaNoCofre
            ?: falhaNosRelatorios ?: falhaNosArquivos ?: falhaNoResumo)?.let { throw it }
    }

    /**
     * O resumo do widget (`noBackupFilesDir/painel-hoje.json`, fase 9b) e o
     * aviso ao widget, para ele voltar a "Sem viagem" na hora. O widget é
     * avisado mesmo se o arquivo não saiu; a falha do arquivo volta para o
     * [apagar] subir no fim, como a do banco.
     */
    private suspend fun apagarResumo(
        contexto: Context,
        apagarResumoDoWidget: (File) -> Boolean,
        avisadorDoWidget: AvisadorDoWidget,
    ): Throwable? {
        val falha = try {
            apagarResumoDoWidget(PainelHoje.arquivo(contexto))
            null
        } catch (e: Exception) {
            e
        }
        try {
            avisadorDoWidget.avisar()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // O arquivo já saiu (ou a falha dele sobe): o widget relê no próximo ciclo.
        }
        return falha
    }

    /** Pasta das fotos da câmera do sistema (docs/comprovante-android.md §7.4): texto puro, só de passagem. */
    const val PASTA_CAMERA = "camera"

    /**
     * As notas cifradas do [userId] (`noBackupFilesDir/comprovantes/<userId>/`,
     * fase 5a), a pasta `cacheDir/camera/` e as compras da fila "sem viagem"
     * dele (`noBackupFilesDir/compras-aguardando-viagem.json`, fase 5e), mais
     * as cópias de quarentena — `filesDir/softspend-backup-*` e os
     * `.corrompido-*` da fila — que misturam usuários e saem todas. O que é
     * de outra conta do aparelho fica (as notas e as compras vivas dela), e
     * a chave do Keystore também (outra conta pode ter notas).
     *
     * Uma parte que falha não impede as outras; a primeira falha volta para o
     * [apagar] subir no fim — a conta excluída não pode deixar cópia de gasto
     * no aparelho sem que o chamador saiba.
     */
    private fun apagarArquivos(
        contexto: Context,
        userId: String,
        apagarNotasDoUsuario: (File, String) -> Boolean,
        removerComprasDoUsuario: (File, String) -> Boolean,
        apagarCopiaDeQuarentena: (File) -> Boolean,
        incluirCamera: Boolean = true,
    ): Throwable? {
        var falha: Throwable? = null
        fun registrar(e: Throwable) {
            if (falha == null) falha = e
        }
        runCatching {
            check(apagarNotasDoUsuario(contexto.noBackupFilesDir, userId)) { "As notas cifradas não saíram." }
        }.onFailure(::registrar)
        if (incluirCamera) {
            runCatching {
                val camera = File(contexto.cacheDir, PASTA_CAMERA)
                check(camera.deleteRecursively() || !camera.exists()) { "A pasta da câmera não saiu." }
            }.onFailure(::registrar)
        }
        runCatching {
            check(removerComprasDoUsuario(contexto.noBackupFilesDir, userId)) { "A fila sem viagem não saiu." }
        }.onFailure(::registrar)
        runCatching { apagarQuarentenaDoBanco(contexto.filesDir, apagarCopiaDeQuarentena) }.onFailure(::registrar)
        runCatching { apagarCorrompidosDaFila(contexto.noBackupFilesDir, apagarCopiaDeQuarentena) }.onFailure(::registrar)
        return falha
    }

    /**
     * As pastas `filesDir/softspend-backup-*` (a quarentena do banco): cópias
     * do banco inteiro, com gasto de todos os usuários — excluir a conta
     * apaga todas. Uma pasta que não sai conta como falha e sobe no fim.
     */
    private fun apagarQuarentenaDoBanco(filesDir: File, apagarCopia: (File) -> Boolean) {
        val restantes = listarOuFalhar(filesDir)
            .filter { it.isDirectory && it.name.startsWith(BancoLocal.PREFIXO_BACKUP) }
            .filter { !apagarCopia(it) && it.exists() }
        check(restantes.isEmpty()) { "Pastas de backup que não saíram: ${restantes.joinToString { it.name }}" }
    }

    /**
     * Os `compras-aguardando-viagem.json.corrompido-*` do `noBackupFilesDir`:
     * cópias da fila inteira (misturam usuários) com estabelecimento e valor.
     * Um arquivo que não sai conta como falha e sobe no fim.
     */
    private fun apagarCorrompidosDaFila(noBackupFilesDir: File, apagarCopia: (File) -> Boolean) {
        val prefixo = "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-"
        val restantes = listarOuFalhar(noBackupFilesDir)
            .filter { it.isFile && it.name.startsWith(prefixo) }
            .filter { !apagarCopia(it) && it.exists() }
        check(restantes.isEmpty()) {
            "Cópias corrompidas da fila que não saíram: ${restantes.joinToString { it.name }}"
        }
    }

    /**
     * O conteúdo de [pasta]. Pasta que não existe não tem cópia nenhuma
     * (lista vazia); pasta que existe e não lista (erro de E/S, permissão)
     * é falha: a limpeza não pode dar por apagada a cópia que não conseguiu ver.
     */
    private fun listarOuFalhar(pasta: File): List<File> {
        if (!pasta.exists()) return emptyList()
        return checkNotNull(pasta.listFiles()) { "Não deu para listar a pasta ${pasta.name}." }.toList()
    }

    /** Todas as SharedPreferences do app, em commit síncrono: exclusão de
     *  conta não pode ficar valendo a batida do `apply`. Exceção: a escolha
     *  "Avisos de diária" (fase 6a) e a do "Lembrete de fim do dia" ficam; as chaves dos avisos já enviados e a
     *  marca de "permissão já pedida" saem com o resto. Um `commit` que não
     *  gravou conta como falha. */
    private fun apagarPreferencias(contexto: Context) {
        val naoGravaram = mutableListOf<String>()
        File(contexto.applicationInfo.dataDir, "shared_prefs")
            .listFiles()
            ?.filter { it.isFile && it.extension == "xml" }
            ?.forEach { arquivo ->
                val preferencias = contexto.getSharedPreferences(arquivo.nameWithoutExtension, Context.MODE_PRIVATE)
                // As escolhas "Avisos de diária" e "Lembrete de fim do dia" ficam.
                val escolhas = if (arquivo.nameWithoutExtension == AvisosSalvos.ARQUIVO) {
                    listOf(AvisoDiaria.CHAVE_ATIVOS, LembreteFimDoDiaApp.CHAVE_ATIVO)
                        .filter(preferencias::contains)
                        .associateWith { preferencias.getBoolean(it, true) }
                } else {
                    emptyMap()
                }
                val edicao = preferencias.edit().clear()
                escolhas.forEach { (chave, valor) -> edicao.putBoolean(chave, valor) }
                if (!edicao.commit()) naoGravaram += arquivo.nameWithoutExtension
            }
        check(naoGravaram.isEmpty()) { "Preferências que não saíram: ${naoGravaram.joinToString()}" }
    }

    /** Todo segredo do cofre, um `apagar` por nome (o `nomes()` existe para
     *  isto: segredos que entrarem depois saem junto, sem editar aqui). No
     *  fim o cofre tem que estar vazio: sobrou segredo, é falha. */
    private fun apagarCofre(cofre: Cofre) {
        cofre.nomes().forEach { nome -> runCatching { cofre.apagar(nome) } }
        val restantes = cofre.nomes().size
        check(restantes == 0) { "Segredos do cofre que não saíram: $restantes" }
    }

    /** O `softspend.db` do disco com o `-wal` e o `-shm` — só eles: outros
     *  arquivos da pasta de bancos não são do banco. Um arquivo que não sai
     *  conta como falha do banco e sobe no fim do [apagar]. */
    private fun apagarArquivosDoBanco(contexto: Context) {
        val arquivo = contexto.getDatabasePath(BancoLocal.NOME_ARQUIVO)
        val restantes = listOf("", "-wal", "-shm")
            .map { File(arquivo.parentFile, arquivo.name + it) }
            .filter { it.exists() && !it.delete() }
        if (restantes.isNotEmpty()) {
            throw IllegalStateException(
                "Arquivos do banco que não saíram: ${restantes.joinToString { it.name }}",
            )
        }
    }
}
