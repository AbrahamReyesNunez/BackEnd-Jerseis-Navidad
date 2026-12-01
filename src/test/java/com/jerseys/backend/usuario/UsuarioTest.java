package com.jerseys.backend.usuario;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class UsuarioTest {

    @Test
    void borrarLaCuentaLaDesenlazaDeGoogle() {
        // El id de Google es un dato personal. Y si se quedara, esa cuenta de Google ya no podría
        // registrarse otra vez: entraría en la cuenta borrada (y bloqueada).
        Usuario ana = new Usuario("ana@gmail.com", "ana@gmail.com", "Ana", "hash-de-la-contrasena");
        ana.enlazarGoogle("108234567890123456789");

        ana.borrarDatosPersonales("hash-inservible", Instant.parse("2026-12-11T10:00:00Z"));

        assertThat(ana.getGoogleSub()).isNull();
    }
}
