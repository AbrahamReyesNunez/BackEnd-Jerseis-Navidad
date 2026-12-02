package com.jerseys.backend.premio;

/**
 * Los 4 premios del concurso, tal y como están en las bases (apartado 5). Nombres y criterios
 * copiados de las bases. Hubo una quinta categoría, DIVERTIDO, que no está en las bases: se quitó
 * en la migración V12.
 * <ul>
 *   <li>POPULAR: lo decide el voto popular, un voto por persona (vota todo el mundo, también el jurado).
 *       Si hay empate en el primer puesto, lo decide el jurado.</li>
 *   <li>Las otras tres: el jurado, reunido en persona, elige el ganador de cada una y el admin lo marca.</li>
 * </ul>
 * Un jersey solo puede ganar UN premio: el ganador popular no puede ganar una categoría del jurado,
 * ni un mismo jersey dos categorías del jurado.
 */
public enum Categoria {

    POPULAR("El favorito del público", "El mayor número de votos válidos recibidos en la web del concurso"),
    NAVIDENO("El más navideño", "Cómo representa la Navidad a través de sus motivos, colores y adornos"),
    ORIGINAL("El más creativo u original", "El ingenio de la idea y la forma de crear o personalizar la prenda"),
    EXTRAVAGANTE("El más extravagante", "Lo llamativo y atrevido del diseño y la combinación de sus elementos");

    private final String nombre;
    private final String descripcion;

    Categoria(String nombre, String descripcion) {
        this.nombre = nombre;
        this.descripcion = descripcion;
    }

    public String nombre() { return nombre; }

    public String descripcion() { return descripcion; }

    /** true para las tres categorías que decide el jurado. */
    public boolean esDelJurado() {
        return this != POPULAR;
    }
}
