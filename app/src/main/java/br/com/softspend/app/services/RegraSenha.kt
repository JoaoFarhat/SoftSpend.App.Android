package br.com.softspend.app.services

/**
 * `Services/RegraSenha.swift` do iOS. Requisitos de senha do cadastro e da
 * senha nova do "Esqueci minha senha" — os mesmos do servidor
 * (`_validar_senha_forte` em `dtos/auth.py`).
 */
class RegraSenha(val senha: String) {

    val temMinimo: Boolean get() = senha.codePointCount(0, senha.length) >= 8
    val cabeNoMaximo: Boolean get() = senha.codePointCount(0, senha.length) <= 128
    val temMaiuscula: Boolean get() = senha.any { it.isUpperCase() }
    val temMinuscula: Boolean get() = senha.any { it.isLowerCase() }
    val temNumero: Boolean get() = senha.any { it.isDigit() }
    val temEspecial: Boolean get() = senha.any { it in ESPECIAIS }

    val valida: Boolean
        get() = temMinimo && cabeNoMaximo && temMaiuscula && temMinuscula && temNumero && temEspecial

    override fun equals(other: Any?) = other is RegraSenha && other.senha == senha
    override fun hashCode() = senha.hashCode()

    companion object {
        const val ESPECIAIS = "!@#$%^&*()_+-=[]{}|;:',.<>?/~`"
    }
}
