package br.com.softspend.app.services

import br.com.softspend.app.tema.PreferenciaTema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** O [GuardaTema] dos testes: guarda em memória e conta as gravações. */
internal class TemaEmMemoria(inicial: PreferenciaTema = PreferenciaTema.automatico) : GuardaTema {
    private val _tema = MutableStateFlow(inicial)
    override val tema: StateFlow<PreferenciaTema> = _tema
    val gravados = mutableListOf<PreferenciaTema>()

    override fun gravar(tema: PreferenciaTema) {
        gravados += tema
        _tema.value = tema
    }
}
