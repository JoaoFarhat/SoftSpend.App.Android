package br.com.softspend.app.scenes

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import br.com.softspend.app.app.SoftSpendApp
import br.com.softspend.app.services.NotaCompartilhada
import br.com.softspend.app.services.NotaFiscal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A porta de entrada do "Compartilhar": guarda o que recebeu na `NotaRecebida`,
 * abre o app pelo ícone (sem extra nem `data`) e termina; recriada, só termina.
 */
@RunWith(RobolectricTestRunner::class)
// O build roda em Java 17; o SDK 36 do targetSdk pediria Java 21 no Robolectric.
@Config(sdk = [34])
class ReceberNotaActivityTest {

    private val app: SoftSpendApp get() = RuntimeEnvironment.getApplication() as SoftSpendApp

    /** Um texto (o filtro não deixa chegar, mas um intent explícito chega): vira a frase única de recusa. */
    private fun intentDeTexto() = Intent(app, ReceberNotaActivity::class.java)
        .setAction(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "recibo")

    @Test fun recusaViraAvisoEAbreOAppSemNadaDeFora() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val atividade = Robolectric.buildActivity(ReceberNotaActivity::class.java, intentDeTexto()).setup().get()

        assertEquals(NotaFiscal.Arquivo.Erro(NotaCompartilhada.ERRO_ABRIR), app.notaRecebida.tomar())
        val aberta = shadowOf(atividade).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, aberta.action)
        assertEquals(app.packageName, aberta.component?.packageName)
        assertEquals("br.com.softspend.app.app.MainActivity", aberta.component?.className)
        assertNull(aberta.data)
        assertTrue(aberta.extras == null || aberta.extras!!.isEmpty)
        assertTrue(atividade.isFinishing)
    }

    @Test fun recriadaSoTermina() {
        val antes = app.notaRecebida.chegadas.value

        val atividade = Robolectric.buildActivity(ReceberNotaActivity::class.java, intentDeTexto())
            .create(Bundle())
            .get()

        assertTrue(atividade.isFinishing)
        assertEquals(antes, app.notaRecebida.chegadas.value)
        assertNull(app.notaRecebida.tomar())
        assertNull(shadowOf(atividade).nextStartedActivity)
    }

    @Test fun urisDoIntent() {
        val um = Uri.parse("content://outro.app/recibo")
        val dois = Uri.parse("content://outro.app/recibo-2")

        assertEquals(listOf(um), ReceberNotaActivity.urisDoIntent(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, um)))
        assertEquals(
            listOf(um, dois),
            ReceberNotaActivity.urisDoIntent(
                Intent(Intent.ACTION_SEND).putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(um, dois)),
            ),
        )
        assertEquals(emptyList<Uri>(), ReceberNotaActivity.urisDoIntent(Intent(Intent.ACTION_SEND)))
        assertEquals(emptyList<Uri>(), ReceberNotaActivity.urisDoIntent(null))
    }
}
