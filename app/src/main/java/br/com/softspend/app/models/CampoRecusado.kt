package br.com.softspend.app.models

/**
 * `Models/CampoRecusado.swift`: nome amigável do campo que o servidor recusou
 * no 422 de validação (a chave `campos` do corpo). Com ele o item que não
 * sobe diz o que editar, em vez do genérico "Dados de entrada invalidos".
 */
object CampoRecusado {

    /** O nome técnico (o `loc` do erro) vira o que a pessoa vê na tela.
     *  Campo que o app não conhece cai no genérico "um dos dados". */
    fun nome(campo: String): String = when (campo) {
        "data" -> "a data"
        "diaria" -> "a diária"
        "valor", "valor_total" -> "o valor"
        "titulo" -> "o nome"
        "periodo" -> "o período"
        "categoria" -> "a categoria"
        else -> "um dos dados"
    }

    /** "O servidor não aceitou <lista>. Edite ou apague este item." — dois ou
     *  mais nomes unidos por vírgula e "e", sem repetir. `null`/vazio devolve
     *  `null`: o 422 segue com a mensagem do servidor (inclusive o
     *  `total_da_viagem_acima_do_limite`, que não traz `campos`). */
    fun mensagem(campos: List<String>?): String? {
        if (campos.isNullOrEmpty()) return null
        val nomes = campos.map(::nome).distinct()
        val lista = if (nomes.size == 1) {
            nomes[0]
        } else {
            nomes.dropLast(1).joinToString(", ") + " e " + nomes.last()
        }
        return "O servidor não aceitou $lista. Edite ou apague este item."
    }

    /** Frase do 422 no login e no cadastro: diz o que corrigir, sem falar de
     *  "item". `email` e `username` viram a mesma frase. Vários campos juntam
     *  as frases com um espaço, sem repetir, na ordem recebida; campo
     *  desconhecido é ignorado. Sempre devolve frase. */
    fun mensagemConta(campos: List<String>?): String {
        val generica = "Confira os dados digitados."
        val frases = campos.orEmpty().mapNotNull { campo ->
            when (campo) {
                "email", "username" -> "Confira o e-mail digitado."
                "nome" -> "O nome pode ter até 100 caracteres."
                "senha" -> "A senha precisa ter de 8 a 128 caracteres, com letra maiúscula, minúscula, número e caractere especial."
                else -> null
            }
        }.distinct()
        return if (frases.isEmpty()) generica else frases.joinToString(" ")
    }
}
