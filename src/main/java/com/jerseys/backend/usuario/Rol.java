package com.jerseys.backend.usuario;

/**
 * Roles de la aplicación.
 * <ul>
 *   <li>USUARIO: sube su jersey y vota en el voto popular.</li>
 *   <li>ADMIN: la cuenta de administración (una sola, se crea al arrancar: ver AdminInicial). Gestiona
 *       cuentas, jerseys, votos y fechas, y marca en la web lo que decide el jurado. El ÚNICO que ve
 *       los votos y el ranking. No participa: no sube jersey, no vota y no puede borrarse.</li>
 * </ul>
 * Hubo un rol JURADO: se quitó en la migración V13, porque el jurado decide en persona y no tiene cuenta.
 */
public enum Rol {
    USUARIO,
    ADMIN
}
