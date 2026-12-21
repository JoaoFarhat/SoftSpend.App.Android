package br.com.softspend.app.models

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Update
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow

// Os DAOs do banco no aparelho (docs/sync-android.md §2.6). Tudo `suspend`
// (o Room roda fora da thread principal) e tudo filtrado por `userId`: nenhuma
// consulta aceita "todos os usuários" — nem a do `apagarDadosLocais`, que
// apaga só o `userId` pedido. Dia e gasto não têm `userId` próprio: o dono é
// o da viagem, e o filtro é por `JOIN`/subconsulta em `ciclo`.
//
// Escrita: `inserir`/`atualizar` conferem o dono dentro de uma transação e
// devolvem `false` (sem gravar nada) se a linha ou o pai é de outra conta.
// As consultas do sync (fase 3b) e do refresh (fase 3d) entram aqui com a
// mesma regra.

/** Um dia a enviar com o `backendId` da viagem (`null` enquanto ela não subiu: o dia espera). */
data class DiaParaEnviar(
    @Embedded val dia: DiaSoftex,
    val cicloBackendId: Long?,
)

/** Um gasto a enviar com o `backendId` do dia (`null` enquanto o dia não subiu: o gasto espera). */
data class GastoParaEnviar(
    @Embedded val gasto: GastosDia,
    val diaBackendId: Long?,
)

/** Um gasto lido com o `syncError` da viagem dele, sem carregar a viagem inteira. */
data class GastoComErroDaViagem(
    @Embedded val gasto: GastosDia,
    val syncErrorDaViagem: String?,
)

/** Um dia com os gastos dele (inclusive os marcados; as telas filtram `deletadoEm`). */
data class DiaComGastos(
    @Embedded val dia: DiaSoftex,
    @Relation(parentColumn = "id", entityColumn = "diaId")
    val gastos: List<GastosDia>,
)

/** A viagem com dias e gastos carregados junto (o `observarViagens` da fase 4). */
data class CicloComDias(
    @Embedded val ciclo: CicloSoftex,
    @Relation(entity = DiaSoftex::class, parentColumn = "id", entityColumn = "cicloId")
    val dias: List<DiaComGastos>,
)

/**
 * A viagem com o primeiro e o último dia vivo (`MIN`/`MAX` do `observarIntervalos`;
 * nulos quando não há dia vivo — aí o intervalo sai do `periodo`, como o
 * `intervaloViagem`). Sem gastos: uma escrita em `gasto` não reemite esta leitura.
 * `dia.data` é texto `"yyyy-MM-dd"`: o `MIN`/`MAX` do texto é o da data.
 */
data class CicloComIntervalo(
    @Embedded val ciclo: CicloSoftex,
    val primeiroDia: LocalDate?,
    val ultimoDia: LocalDate?,
)

@Dao
abstract class CicloDao {
    @Query("SELECT * FROM ciclo WHERE id = :id AND userId = :userId")
    abstract suspend fun buscar(id: UUID, userId: String): CicloSoftex?

    /** Todas as viagens do usuário (inclusive as marcadas como apagadas), das mais velhas às mais novas. */
    @Query("SELECT * FROM ciclo WHERE userId = :userId ORDER BY criadoEm, id")
    abstract suspend fun listar(userId: String): List<CicloSoftex>

    /** Grava uma viagem nova de [userId]; `false` se a viagem é de outro usuário. */
    @Transaction
    open suspend fun inserir(ciclo: CicloSoftex, userId: String): Boolean {
        if (ciclo.userId != userId) return false
        inserirLinha(ciclo)
        return true
    }

    /** Regrava a viagem; `false` (sem gravar) se ela não existe para [userId] ou mudaria de dono. */
    @Transaction
    open suspend fun atualizar(ciclo: CicloSoftex, userId: String): Boolean {
        if (ciclo.userId != userId || buscar(ciclo.id, userId) == null) return false
        return atualizarLinha(ciclo) == 1
    }

    /** Tira a linha do banco (não é a exclusão suave): a cascata leva os dias e os gastos dela. */
    @Query("DELETE FROM ciclo WHERE id = :id AND userId = :userId")
    abstract suspend fun apagar(id: UUID, userId: String): Int

    /** Tira do banco todas as viagens de [userId] — e, pela cascata, os dias e gastos delas. Só para o `apagarDadosLocais`. */
    @Query("DELETE FROM ciclo WHERE userId = :userId")
    abstract suspend fun apagarDoUsuario(userId: String): Int

    // region Sync (fase 3b, docs/sync-android.md §4). 'synced' é o SyncStatus.SYNCED.valor.

    /** Viagens vivas com alteração a enviar (`syncCiclos`), das mais velhas às mais novas. */
    @Query(
        """
        SELECT * FROM ciclo
        WHERE userId = :userId AND syncStatusRaw != 'synced' AND deletadoEm IS NULL
        ORDER BY criadoEm, id
        """,
    )
    abstract suspend fun listarParaEnviar(userId: String): List<CicloSoftex>

    /** Viagens apagadas cujo `DELETE` ainda não subiu (`syncDeletions`). */
    @Query(
        """
        SELECT * FROM ciclo
        WHERE userId = :userId AND syncStatusRaw != 'synced' AND deletadoEm IS NOT NULL
        ORDER BY criadoEm, id
        """,
    )
    abstract suspend fun listarApagadasParaEnviar(userId: String): List<CicloSoftex>

    /**
     * Dias e gastos da viagem com alteração local que o servidor ainda não
     * conhece (`syncStatus != synced` ou `deletadoEm`), inclusive os apagados
     * — o `alteracoesNaoEnviadas` do iOS. A edição da própria viagem não conta.
     */
    @Query(
        """
        SELECT
            (SELECT COUNT(*) FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
             WHERE dia.cicloId = :cicloId AND ciclo.userId = :userId
               AND (dia.syncStatusRaw != 'synced' OR dia.deletadoEm IS NOT NULL))
          + (SELECT COUNT(*) FROM gasto JOIN dia ON dia.id = gasto.diaId JOIN ciclo ON ciclo.id = dia.cicloId
             WHERE dia.cicloId = :cicloId AND ciclo.userId = :userId
               AND (gasto.syncStatusRaw != 'synced' OR gasto.deletadoEm IS NOT NULL))
        """,
    )
    abstract suspend fun contarAlteracoesNaViagem(cicloId: UUID, userId: String): Int

    /**
     * "N alterações aguardando envio" (§4.9): viagens vivas não sincronizadas,
     * mais dias e gastos não sincronizados cujos pais (viagem e, no gasto, o
     * dia) não estão apagados (T8). Uma consulta só: a soma é de um instante.
     */
    @Query(
        """
        SELECT
            (SELECT COUNT(*) FROM ciclo
             WHERE userId = :userId AND syncStatusRaw != 'synced' AND deletadoEm IS NULL)
          + (SELECT COUNT(*) FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
             WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL
               AND dia.syncStatusRaw != 'synced' AND dia.deletadoEm IS NULL)
          + (SELECT COUNT(*) FROM gasto JOIN dia ON dia.id = gasto.diaId JOIN ciclo ON ciclo.id = dia.cicloId
             WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL AND dia.deletadoEm IS NULL
               AND gasto.syncStatusRaw != 'synced' AND gasto.deletadoEm IS NULL)
        """,
    )
    abstract suspend fun contarPendentes(userId: String): Int

    // endregion

    // region Limpeza de mortos (fase 3c, docs/sync-android.md §5). 'synced' é o SyncStatus.SYNCED.valor.

    // region Leituras das telas e casamento do refresh (fase 3d/4, docs/telas-android.md §3).

    /** Viagens vivas com dias e gastos, `criadoEm` decrescente (o `allCiclos` do iOS). */
    @Transaction
    @Query("SELECT * FROM ciclo WHERE userId = :userId AND deletadoEm IS NULL ORDER BY criadoEm DESC, id")
    abstract fun observarViagens(userId: String): Flow<List<CicloComDias>>

    /** Uma viagem com dias e gastos; `null` quando a linha some (apagada de vez). */
    @Transaction
    @Query("SELECT * FROM ciclo WHERE id = :id AND userId = :userId")
    abstract fun observarViagem(id: UUID, userId: String): Flow<CicloComDias?>

    /**
     * Viagens vivas com o primeiro e o último dia vivo de cada uma (o
     * `intervaloViagem`, sem carregar dias nem gastos) — a base leve da
     * escolha da viagem do início (`cicloIdDoInicio`). Observa só `ciclo` e
     * `dia`: um gasto lançado não reemite esta lista.
     */
    @Query(
        """
        SELECT ciclo.*, MIN(dia.data) AS primeiroDia, MAX(dia.data) AS ultimoDia
        FROM ciclo LEFT JOIN dia ON dia.cicloId = ciclo.id AND dia.deletadoEm IS NULL
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL
        GROUP BY ciclo.id
        ORDER BY ciclo.criadoEm DESC, ciclo.id
        """,
    )
    abstract fun observarIntervalos(userId: String): Flow<List<CicloComIntervalo>>

    /**
     * Só os intervalos que contêm [data], mais os de viagem sem dia vivo
     * (nessas o intervalo sai do `periodo` em Kotlin). Leitura uma vez só,
     * sem dias nem gastos: é a peneira barata antes de carregar a escolhida.
     */
    @Query(
        """
        SELECT ciclo.*, MIN(dia.data) AS primeiroDia, MAX(dia.data) AS ultimoDia
        FROM ciclo LEFT JOIN dia ON dia.cicloId = ciclo.id AND dia.deletadoEm IS NULL
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL
        GROUP BY ciclo.id
        HAVING MIN(dia.data) IS NULL OR (MIN(dia.data) <= :data AND MAX(dia.data) >= :data)
        ORDER BY ciclo.criadoEm DESC, ciclo.id
        """,
    )
    abstract suspend fun intervalosContendo(userId: String, data: LocalDate): List<CicloComIntervalo>

    /** Uma viagem com dias e gastos, lida uma vez só (não observada). */
    @Transaction
    @Query("SELECT * FROM ciclo WHERE id = :id AND userId = :userId")
    abstract suspend fun buscarComDias(id: UUID, userId: String): CicloComDias?

    /** Casa um ciclo do servidor pelo `backendId` (inclusive os com exclusão pendente). */
    @Query("SELECT * FROM ciclo WHERE backendId = :backendId AND userId = :userId")
    abstract suspend fun buscarPorBackendId(backendId: Long, userId: String): CicloSoftex?

    /** Casa pelo `clientId` (idempotência: o POST ainda em voo quando a leitura chega). */
    @Query("SELECT * FROM ciclo WHERE clientId = :clientId AND userId = :userId")
    abstract suspend fun buscarPorClientId(clientId: String, userId: String): CicloSoftex?

    // endregion

    /**
     * Apaga de vez as viagens mortas: `deletadoEm` mais velho que [limite] e já
     * `synced` (o `DELETE` já subiu). A cascata leva dias e gastos dela.
     * Viagem apagada e **não enviada** nunca entra aqui, por mais velha que seja.
     */
    @Query(
        """
        DELETE FROM ciclo
        WHERE userId = :userId AND syncStatusRaw = 'synced' AND deletadoEm IS NOT NULL AND deletadoEm < :limite
        """,
    )
    abstract suspend fun apagarMortos(userId: String, limite: Instant): Int

    // endregion

    @Insert
    protected abstract suspend fun inserirLinha(ciclo: CicloSoftex)

    @Update
    protected abstract suspend fun atualizarLinha(ciclo: CicloSoftex): Int
}

@Dao
abstract class DiaDao {
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.id = :id AND ciclo.userId = :userId
        """,
    )
    abstract suspend fun buscar(id: UUID, userId: String): DiaSoftex?

    /** Os dias da viagem (inclusive os marcados como apagados), em ordem de data. */
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.cicloId = :cicloId AND ciclo.userId = :userId
        ORDER BY dia.data, dia.id
        """,
    )
    abstract suspend fun listarDaViagem(cicloId: UUID, userId: String): List<DiaSoftex>

    /** Grava um dia novo; `false` se a viagem dele não existe para [userId]. */
    @Transaction
    open suspend fun inserir(dia: DiaSoftex, userId: String): Boolean {
        if (!viagemEhDoUsuario(dia.cicloId, userId)) return false
        inserirLinha(dia)
        return true
    }

    /** Regrava o dia; `false` (sem gravar) se ele ou a viagem nova não é de [userId]. */
    @Transaction
    open suspend fun atualizar(dia: DiaSoftex, userId: String): Boolean {
        if (buscar(dia.id, userId) == null || !viagemEhDoUsuario(dia.cicloId, userId)) return false
        return atualizarLinha(dia) == 1
    }

    /** Tira a linha do banco (não é a exclusão suave): a cascata leva os gastos dele. */
    @Query("DELETE FROM dia WHERE id = :id AND cicloId IN (SELECT id FROM ciclo WHERE userId = :userId)")
    abstract suspend fun apagar(id: UUID, userId: String): Int

    // region Sync (fase 3b, docs/sync-android.md §4). 'synced' é o SyncStatus.SYNCED.valor.

    /** Dias vivos com alteração a enviar, de viagens vivas (T8), com o `backendId` da viagem (`syncDias`). */
    @Query(
        """
        SELECT dia.*, ciclo.backendId AS cicloBackendId FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL
          AND dia.syncStatusRaw != 'synced' AND dia.deletadoEm IS NULL
        ORDER BY dia.criadoEm, dia.id
        """,
    )
    abstract suspend fun listarParaEnviar(userId: String): List<DiaParaEnviar>

    /** Dias apagados cujo `DELETE` ainda não subiu, de viagens vivas (dia de viagem apagada sai com ela). */
    @Query(
        """
        SELECT dia.*, ciclo.backendId AS cicloBackendId FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL
          AND dia.syncStatusRaw != 'synced' AND dia.deletadoEm IS NOT NULL
        ORDER BY dia.criadoEm, dia.id
        """,
    )
    abstract suspend fun listarApagadosParaEnviar(userId: String): List<DiaParaEnviar>

    /** Ids de todos os dias apagados ainda não concluídos, com o pai apagado ou não (encerramento da cascata). */
    @Query(
        """
        SELECT dia.id FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND dia.syncStatusRaw != 'synced' AND dia.deletadoEm IS NOT NULL
        ORDER BY dia.criadoEm, dia.id
        """,
    )
    abstract suspend fun listarApagadosNaoConcluidos(userId: String): List<UUID>

    /** Dias marcados com [erro] no `syncError` (o texto antigo de "apagado em outro aparelho"). */
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND dia.syncError = :erro
        ORDER BY dia.criadoEm, dia.id
        """,
    )
    abstract suspend fun listarComErro(userId: String, erro: String): List<DiaSoftex>

    // endregion

    // region Leituras das telas e casamento do refresh (fase 3d/4).

    /** Um dia observado pela tela; `null` quando a linha some. */
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.id = :id AND ciclo.userId = :userId
        """,
    )
    abstract fun observar(id: UUID, userId: String): Flow<DiaSoftex?>

    /** Casa um dia do servidor pelo `backendId`, só de viagem do usuário. */
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.backendId = :backendId AND ciclo.userId = :userId
        """,
    )
    abstract suspend fun buscarPorBackendId(backendId: Long, userId: String): DiaSoftex?

    /** Mesmo `clientId` (duplicatas que ficaram), só de viagem do usuário: vivos primeiro, senão o que tem exclusão pendente. */
    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.clientId = :clientId AND ciclo.userId = :userId
        ORDER BY (dia.deletadoEm IS NULL) DESC, dia.criadoEm, dia.id
        """,
    )
    abstract suspend fun listarPorClientId(clientId: String, userId: String): List<DiaSoftex>

    open suspend fun listarPorBackendIds(backendIds: Collection<Long>, userId: String): List<DiaSoftex> =
        emLotes(backendIds) { listarPorBackendIdsTrecho(it, userId) }

    open suspend fun listarPorClientIds(clientIds: Collection<String>, userId: String): List<DiaSoftex> =
        emLotes(clientIds) { listarPorClientIdsTrecho(it, userId) }

    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.backendId IN (:backendIds) AND ciclo.userId = :userId
        ORDER BY dia.criadoEm, dia.id
        """,
    )
    protected abstract suspend fun listarPorBackendIdsTrecho(backendIds: List<Long>, userId: String): List<DiaSoftex>

    @Query(
        """
        SELECT dia.* FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.clientId IN (:clientIds) AND ciclo.userId = :userId
        ORDER BY (dia.deletadoEm IS NULL) DESC, dia.criadoEm, dia.id
        """,
    )
    protected abstract suspend fun listarPorClientIdsTrecho(clientIds: List<String>, userId: String): List<DiaSoftex>

    private suspend fun <T> emLotes(valores: Collection<T>, consulta: suspend (List<T>) -> List<DiaSoftex>): List<DiaSoftex> {
        if (valores.isEmpty()) return emptyList()
        return valores.distinct().chunked(900).flatMap { consulta(it) }
    }

    // endregion

    // region Limpeza de mortos (fase 3c, docs/sync-android.md §5).

    /**
     * Apaga de vez os dias mortos: `deletadoEm` mais velho que [limite] e já
     * `synced`, de viagem do usuário (a viagem morta já levou os dela pela
     * cascata). A cascata leva os gastos deles.
     */
    @Query(
        """
        DELETE FROM dia
        WHERE syncStatusRaw = 'synced' AND deletadoEm IS NOT NULL AND deletadoEm < :limite
          AND cicloId IN (SELECT id FROM ciclo WHERE userId = :userId)
        """,
    )
    abstract suspend fun apagarMortos(userId: String, limite: Instant): Int

    // endregion

    @Query("SELECT EXISTS(SELECT 1 FROM ciclo WHERE id = :cicloId AND userId = :userId)")
    protected abstract suspend fun viagemEhDoUsuario(cicloId: UUID, userId: String): Boolean

    @Insert
    protected abstract suspend fun inserirLinha(dia: DiaSoftex)

    @Update
    protected abstract suspend fun atualizarLinha(dia: DiaSoftex): Int
}

@Dao
abstract class GastoDao {
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.id = :id AND ciclo.userId = :userId
        """,
    )
    abstract suspend fun buscar(id: UUID, userId: String): GastosDia?

    /** Os gastos do dia (inclusive os marcados como apagados), dos mais velhos aos mais novos. */
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.diaId = :diaId AND ciclo.userId = :userId
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarDoDia(diaId: UUID, userId: String): List<GastosDia>

    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE dia.cicloId = :cicloId AND ciclo.userId = :userId
        ORDER BY dia.data, dia.id, gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarDaViagem(cicloId: UUID, userId: String): List<GastosDia>

    /** Grava um gasto novo; `false` se o dia dele não existe para [userId]. */
    @Transaction
    open suspend fun inserir(gasto: GastosDia, userId: String): Boolean {
        if (!diaEhDoUsuario(gasto.diaId, userId)) return false
        inserirLinha(gasto)
        return true
    }

    /** Regrava o gasto; `false` (sem gravar) se ele ou o dia novo não é de [userId]. */
    @Transaction
    open suspend fun atualizar(gasto: GastosDia, userId: String): Boolean {
        if (buscar(gasto.id, userId) == null || !diaEhDoUsuario(gasto.diaId, userId)) return false
        return atualizarLinha(gasto) == 1
    }

    /** Tira a linha do banco (não é a exclusão suave). */
    @Query(
        """
        DELETE FROM gasto WHERE id = :id AND diaId IN (
            SELECT dia.id FROM dia JOIN ciclo ON ciclo.id = dia.cicloId WHERE ciclo.userId = :userId
        )
        """,
    )
    abstract suspend fun apagar(id: UUID, userId: String): Int

    // region Sync (fase 3b, docs/sync-android.md §4). 'synced' é o SyncStatus.SYNCED.valor.

    /** Gastos vivos com alteração a enviar, de dia e viagem vivos (T8), com o `backendId` do dia (`syncGastos`). */
    @Query(
        """
        SELECT gasto.*, dia.backendId AS diaBackendId FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL AND dia.deletadoEm IS NULL
          AND gasto.syncStatusRaw != 'synced' AND gasto.deletadoEm IS NULL
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarParaEnviar(userId: String): List<GastoParaEnviar>

    /** Gastos vivos, já no servidor, com comprovante a enviar ou a remover (`syncComprovantes`, fase 5). */
    @Query(
        """
        SELECT gasto.*, dia.backendId AS diaBackendId FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL AND dia.deletadoEm IS NULL
          AND gasto.syncStatusRaw != 'synced' AND gasto.deletadoEm IS NULL AND gasto.backendId IS NOT NULL
          AND (gasto.comprovanteDataCriptografado IS NOT NULL OR gasto.comprovanteParaRemover = 1)
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarComprovantesParaEnviar(userId: String): List<GastoParaEnviar>

    /** Gastos apagados cujo `DELETE` ainda não subiu, com dia e viagem vivos (senão saem com o pai). */
    @Query(
        """
        SELECT gasto.*, dia.backendId AS diaBackendId FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL AND dia.deletadoEm IS NULL
          AND gasto.syncStatusRaw != 'synced' AND gasto.deletadoEm IS NOT NULL
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarApagadosParaEnviar(userId: String): List<GastoParaEnviar>

    /** Ids de todos os gastos apagados ainda não concluídos, com o pai apagado ou não (encerramento da cascata). */
    @Query(
        """
        SELECT gasto.id FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND gasto.syncStatusRaw != 'synced' AND gasto.deletadoEm IS NOT NULL
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarApagadosNaoConcluidos(userId: String): List<UUID>

    /** Gastos marcados com [erro] no `syncError` (o texto antigo de "apagado em outro aparelho"). */
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND gasto.syncError = :erro
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarComErro(userId: String, erro: String): List<GastosDia>

    // endregion

    // region Leituras das telas e casamento do refresh (fase 3d/4).

    /** Um gasto observado pelo detalhe; `null` quando a linha some. */
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.id = :id AND ciclo.userId = :userId
        """,
    )
    abstract fun observar(id: UUID, userId: String): Flow<GastosDia?>

    /**
     * Gastos vivos criados depois de [limite] (exclusivo), de dia e viagem
     * vivos do usuário. É a janela curta da duplicata do registro rápido: o
     * banco filtra antes de montar qualquer objeto, sem arrastar o histórico.
     */
    @Query(
        """
        SELECT gasto.*, ciclo.syncError AS syncErrorDaViagem FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND ciclo.deletadoEm IS NULL AND dia.deletadoEm IS NULL
          AND gasto.deletadoEm IS NULL AND gasto.criadoEm > :limite
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarCriadosDepois(userId: String, limite: Instant): List<GastoComErroDaViagem>

    /** Todos os gastos com este `backendId`, do usuário (duplicatas que ficaram — a dedup de gasto, T6). */
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.backendId = :backendId AND ciclo.userId = :userId
        """,
    )
    abstract suspend fun listarPorBackendId(backendId: Long, userId: String): List<GastosDia>

    /** Mesmo `clientId` no mesmo dia, do usuário; vivos primeiro (o `gastoLocal(clientId:no:)` do iOS). */
    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.clientId = :clientId AND gasto.diaId = :diaId AND ciclo.userId = :userId
        ORDER BY (gasto.deletadoEm IS NULL) DESC, gasto.criadoEm, gasto.id
        """,
    )
    abstract suspend fun listarPorClientId(clientId: String, diaId: UUID, userId: String): List<GastosDia>

    open suspend fun listarPorBackendIds(backendIds: Collection<Long>, userId: String): List<GastosDia> =
        emLotes(backendIds) { listarPorBackendIdsTrecho(it, userId) }

    open suspend fun listarPorClientIds(clientIds: Collection<String>, userId: String): List<GastosDia> =
        emLotes(clientIds) { listarPorClientIdsTrecho(it, userId) }

    open suspend fun listarDosDias(diaIds: Collection<UUID>, userId: String): List<GastosDia> =
        emLotes(diaIds) { listarDosDiasTrecho(it, userId) }

    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.backendId IN (:backendIds) AND ciclo.userId = :userId
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    protected abstract suspend fun listarPorBackendIdsTrecho(backendIds: List<Long>, userId: String): List<GastosDia>

    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.clientId IN (:clientIds) AND ciclo.userId = :userId
        ORDER BY (gasto.deletadoEm IS NULL) DESC, gasto.criadoEm, gasto.id
        """,
    )
    protected abstract suspend fun listarPorClientIdsTrecho(clientIds: List<String>, userId: String): List<GastosDia>

    @Query(
        """
        SELECT gasto.* FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE gasto.diaId IN (:diaIds) AND ciclo.userId = :userId
        ORDER BY gasto.criadoEm, gasto.id
        """,
    )
    protected abstract suspend fun listarDosDiasTrecho(diaIds: List<UUID>, userId: String): List<GastosDia>

    private suspend fun <T> emLotes(valores: Collection<T>, consulta: suspend (List<T>) -> List<GastosDia>): List<GastosDia> {
        if (valores.isEmpty()) return emptyList()
        return valores.distinct().chunked(900).flatMap { consulta(it) }
    }

    // endregion

    /**
     * Os ponteiros de nota que os gastos de [userId] guardam (inclusive os
     * apagados ainda não enviados): a varredura de órfãos (fase 5a) nunca
     * apaga um arquivo que uma linha ainda aponta. Só a coluna, sem a linha inteira.
     */
    @Query(
        """
        SELECT gasto.comprovanteDataCriptografado FROM gasto
        JOIN dia ON dia.id = gasto.diaId
        JOIN ciclo ON ciclo.id = dia.cicloId
        WHERE ciclo.userId = :userId AND gasto.comprovanteDataCriptografado IS NOT NULL
        """,
    )
    abstract suspend fun listarPonteirosDeComprovante(userId: String): List<ComprovanteCifrado>

    // region Limpeza de mortos (fase 3c, docs/sync-android.md §5).

    /**
     * Apaga de vez os gastos mortos: `deletadoEm` mais velho que [limite] e já
     * `synced`, de dia e viagem do usuário (os de pai morto já saíram pela
     * cascata). Gasto apagado e **não enviado** nunca entra aqui.
     */
    @Query(
        """
        DELETE FROM gasto
        WHERE syncStatusRaw = 'synced' AND deletadoEm IS NOT NULL AND deletadoEm < :limite
          AND diaId IN (SELECT dia.id FROM dia JOIN ciclo ON ciclo.id = dia.cicloId WHERE ciclo.userId = :userId)
        """,
    )
    abstract suspend fun apagarMortos(userId: String, limite: Instant): Int

    // endregion

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM dia JOIN ciclo ON ciclo.id = dia.cicloId
            WHERE dia.id = :diaId AND ciclo.userId = :userId
        )
        """,
    )
    protected abstract suspend fun diaEhDoUsuario(diaId: UUID, userId: String): Boolean

    @Insert
    protected abstract suspend fun inserirLinha(gasto: GastosDia)

    @Update
    protected abstract suspend fun atualizarLinha(gasto: GastosDia): Int
}
