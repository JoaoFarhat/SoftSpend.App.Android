package br.com.softspend.app.services

import android.content.Context
import androidx.core.content.edit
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
 * `AuthService.deleteAccount` só depois do `DELETE /auth/conta` dar certo —
 * falhou no servidor, nada local sai.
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
     *   em memória por falta de espaço ([BancoLocal.Abertura.semEspacoNoDisco]),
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
     *   avisando o widget para voltar a "Sem viagem".
     *
     * [banco] é preguiçoso: abrir o banco não é motivo para deixar as
     * preferências e o cofre para trás. Falha numa parte não impede as
     * outras; a falha do banco — e a das notas, da fila, das quarentenas e do resumo —
     * sobe no fim para o chamador (no `deleteAccount` ela só sai no log,
     * porque a conta já não existe no servidor e não há o que desfazer).
     *
     * [apagarNotasDoUsuario] e [removerComprasDoUsuario] entram por parâmetro
     * para o teste simular a falha sem depender de permissão do sistema de
     * arquivos; em produção são os pontos únicos das notas e da fila.
     */
    suspend fun apagar(
        userId: String,
        contexto: Context,
        cofre: Cofre,
        apagarNotasDoUsuario: (File, String) -> Boolean = { raiz, id -> NotasCifradas.apagarDoUsuario(raiz, id) },
        removerComprasDoUsuario: (File, String) -> Boolean = { raiz, id -> ComprasAguardandoViagem.removerDoUsuario(raiz, id) },
        apagarResumoDoWidget: (File) -> Boolean = { arquivo -> PainelHoje.apagar(arquivo) },
        avisadorDoWidget: AvisadorDoWidget = AvisadorDoWidget.Nenhum,
        banco: suspend () -> BancoLocal.Abertura,
    ) {
        val falhaNoBanco = try {
            val abertura = banco()
            if (abertura.semEspacoNoDisco) {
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
        apagarPreferencias(contexto)
        apagarCofre(cofre)
        PastaDeRelatorios.apagarTodos(contexto.cacheDir)
        val falhaNosArquivos = apagarArquivos(contexto, userId, apagarNotasDoUsuario, removerComprasDoUsuario)
        val falhaNoResumo = apagarResumo(contexto, apagarResumoDoWidget, avisadorDoWidget)
        (falhaNoBanco ?: falhaNosArquivos ?: falhaNoResumo)?.let { throw it }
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
    ): Throwable? {
        var falha: Throwable? = null
        fun registrar(e: Throwable) {
            if (falha == null) falha = e
        }
        runCatching {
            check(apagarNotasDoUsuario(contexto.noBackupFilesDir, userId)) { "As notas cifradas não saíram." }
        }.onFailure(::registrar)
        runCatching { File(contexto.cacheDir, PASTA_CAMERA).deleteRecursively() }.onFailure(::registrar)
        runCatching {
            check(removerComprasDoUsuario(contexto.noBackupFilesDir, userId)) { "A fila sem viagem não saiu." }
        }.onFailure(::registrar)
        runCatching { apagarQuarentenaDoBanco(contexto.filesDir) }.onFailure(::registrar)
        runCatching { apagarCorrompidosDaFila(contexto.noBackupFilesDir) }.onFailure(::registrar)
        return falha
    }

    /**
     * As pastas `filesDir/softspend-backup-*` (a quarentena do banco): cópias
     * do banco inteiro, com gasto de todos os usuários — excluir a conta
     * apaga todas. Uma pasta que não sai conta como falha e sobe no fim.
     */
    private fun apagarQuarentenaDoBanco(filesDir: File) {
        val restantes = filesDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith(BancoLocal.PREFIXO_BACKUP) }
            ?.filter { !it.deleteRecursively() && it.exists() }
            .orEmpty()
        if (restantes.isNotEmpty()) {
            throw IllegalStateException(
                "Pastas de backup que não saíram: ${restantes.joinToString { it.name }}",
            )
        }
    }

    /**
     * Os `compras-aguardando-viagem.json.corrompido-*` do `noBackupFilesDir`:
     * cópias da fila inteira (misturam usuários) com estabelecimento e valor.
     * Um arquivo que não sai conta como falha e sobe no fim.
     */
    private fun apagarCorrompidosDaFila(noBackupFilesDir: File) {
        val prefixo = "${ComprasAguardandoViagem.NOME_ARQUIVO}.corrompido-"
        val restantes = noBackupFilesDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(prefixo) }
            ?.filter { !it.delete() && it.exists() }
            .orEmpty()
        if (restantes.isNotEmpty()) {
            throw IllegalStateException(
                "Cópias corrompidas da fila que não saíram: ${restantes.joinToString { it.name }}",
            )
        }
    }

    /** Todas as SharedPreferences do app, em commit síncrono: exclusão de
     *  conta não pode ficar valendo a batida do `apply`. Exceção: a escolha
     *  "Avisos de diária" (fase 6a) fica; as chaves dos avisos já enviados e a
     *  marca de "permissão já pedida" saem com o resto. */
    private fun apagarPreferencias(contexto: Context) {
        File(contexto.applicationInfo.dataDir, "shared_prefs")
            .listFiles()
            ?.filter { it.isFile && it.extension == "xml" }
            ?.forEach { arquivo ->
                val preferencias = contexto.getSharedPreferences(arquivo.nameWithoutExtension, Context.MODE_PRIVATE)
                val avisosAtivos = if (arquivo.nameWithoutExtension == AvisosSalvos.ARQUIVO &&
                    preferencias.contains(AvisoDiaria.CHAVE_ATIVOS)
                ) {
                    preferencias.getBoolean(AvisoDiaria.CHAVE_ATIVOS, true)
                } else {
                    null
                }
                preferencias.edit(commit = true) {
                    clear()
                    avisosAtivos?.let { putBoolean(AvisoDiaria.CHAVE_ATIVOS, it) }
                }
            }
    }

    /** Todo segredo do cofre, um `apagar` por nome (o `nomes()` existe para
     *  isto: segredos que entrarem depois saem junto, sem editar aqui). */
    private fun apagarCofre(cofre: Cofre) {
        cofre.nomes().forEach { nome -> runCatching { cofre.apagar(nome) } }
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
