package br.com.softspend.app.models

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import java.util.UUID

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
