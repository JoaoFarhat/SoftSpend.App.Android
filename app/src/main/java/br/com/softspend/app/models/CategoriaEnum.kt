package br.com.softspend.app.models

/**
 * `Models/Enums/CategoriaEnum.swift` do iOS. [valorServidor] é o `rawValue`
 * de lá: o texto que vai no JSON e na coluna `categoria` do banco.
 *
 * O banco guarda o texto cru ([GastosDia.categoriaRaw]) e não o enum: um
 * valor que este app ainda não conhece (o servidor ganhou uma categoria
 * nova) não derruba a leitura e não se perde ao regravar a linha.
 */
enum class Categoria(val valorServidor: String, val nomeLocalizado: String) {
    ALIMENTACAO("ALIMENTACAO", "Alimentação"),
    TRANSPORTE("TRANSPORTE", "Transporte"),
    LAZER("LAZER", "Lazer"),
    COMPRAS("COMPRAS", "Compras"),
    OUTROS("OUTROS", "Outros"),
    ;

    companion object {
        /** `null` para um texto desconhecido: quem chama decide o padrão. */
        fun deValorServidor(valor: String?): Categoria? = entries.firstOrNull { it.valorServidor == valor }
    }
}
