package br.com.softspend.app.network

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Os três formatos de data do decoder do iOS (`datasDecodificam` e `dataInvalidaLanca`). */
class DatasDaAPITest {
    @Serializable
    private data class ComData(@Serializable(with = DataDaAPI::class) val data: Instant)

    private val base = Instant.parse("2026-11-25T10:30:00Z")

    private fun ler(texto: String) = jsonDaAPI.decodeFromString(ComData.serializer(), """{"data":"$texto","extra":1}""").data

    @Test fun isoComFracao() = assertEquals(base.plusMillis(123), ler("2026-11-25T10:30:00.123Z"))

    @Test fun isoSemFracao() = assertEquals(base, ler("2026-11-25T10:30:00Z"))

    @Test fun isoComDeslocamento() = assertEquals(base, ler("2026-11-25T07:30:00-03:00"))

    @Test fun semFusoEhUTC() = assertEquals(base, ler("2026-11-25T10:30:00"))

    @Test(expected = SerializationException::class)
    fun dataInvalidaLanca() {
        ler("25/11/2026")
    }

    @Test fun formatosQueOIOSNaoLeDevolvemNull() {
        assertNull(lerDataDaAPI("2026-11-25"))
        assertNull(lerDataDaAPI("2026-02-30T10:30:00Z"))
    }

    @Test fun escreveISOEmUTCSemFracao() {
        assertEquals(
            """{"data":"2026-11-25T10:30:00Z"}""",
            jsonDaAPI.encodeToString(ComData.serializer(), ComData(base.plusMillis(123))),
        )
    }
}
