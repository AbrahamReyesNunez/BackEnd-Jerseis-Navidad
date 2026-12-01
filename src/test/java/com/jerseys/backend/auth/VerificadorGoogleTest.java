package com.jerseys.backend.auth;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.json.webtoken.JsonWebSignature;
import com.jerseys.backend.auth.VerificadorGoogle.CuentaGoogle;
import com.jerseys.backend.comun.ApiException;
import com.jerseys.backend.config.AppProperties.Google;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Test UNITARIO: no llama a Google de verdad. El comprobador de la librería de Google
 * (GoogleIdTokenVerifier: firma, emisor, destinatario y caducidad) se simula con Mockito
 * para probar qué hace NUESTRA clase con cada respuesta, sin Internet.
 */
class VerificadorGoogleTest {

    private static final String CLIENT_ID = "123456-abc.apps.googleusercontent.com";

    private final GoogleIdTokenVerifier google = mock(GoogleIdTokenVerifier.class);
    private final VerificadorGoogle verificador = new VerificadorGoogle(google);

    @Test
    void tokenValidoDevuelveLaCuentaDeGoogle() throws Exception {
        when(google.verify("token-bueno")).thenReturn(token("108234567890123456789", "ana@gmail.com", true, "Ana García"));

        // El nombre de Google no se usa: al crear la cuenta, cada persona elige el suyo
        assertThat(verificador.comprobar("token-bueno"))
                .isEqualTo(new CuentaGoogle("108234567890123456789", "ana@gmail.com"));
    }

    @Test
    void tokenRechazadoPorGoogleDa401() throws Exception {
        // verify() devuelve null si la firma, el destinatario o la caducidad no cuadran
        when(google.verify("token-caducado")).thenReturn(null);

        comprobarError(() -> verificador.comprobar("token-caducado"), HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALIDO");
    }

    @Test
    void textoQueNoEsUnTokenDa401() throws Exception {
        // La librería lanza IllegalArgumentException si ni siquiera tiene forma de JWT
        when(google.verify("esto-no-es-un-jwt")).thenThrow(new IllegalArgumentException());

        comprobarError(() -> verificador.comprobar("esto-no-es-un-jwt"), HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALIDO");
    }

    @Test
    void emailSinVerificarPorGoogleDa401() throws Exception {
        // Sin email_verified no sabemos si el email es suyo: podría quedarse con la cuenta de otro
        when(google.verify("token-email-sin-verificar"))
                .thenReturn(token("108234567890123456789", "ana@empresa.com", false, "Ana"));

        comprobarError(() -> verificador.comprobar("token-email-sin-verificar"),
                HttpStatus.UNAUTHORIZED, "GOOGLE_TOKEN_INVALIDO");
    }

    @Test
    void sinConexionConGoogleDa503() throws Exception {
        // La primera vez hay que descargar las claves públicas de Google
        when(google.verify("token-bueno")).thenThrow(new IOException("Connection timed out"));

        comprobarError(() -> verificador.comprobar("token-bueno"), HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_NO_DISPONIBLE");
    }

    @Test
    void sinClientIdConfiguradoDa503() {
        VerificadorGoogle sinConfigurar = new VerificadorGoogle(VerificadorGoogle.crearComprobador(new Google("  ")));

        comprobarError(() -> sinConfigurar.comprobar("token-bueno"),
                HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_NO_CONFIGURADO");
    }

    @Test
    void soloAceptaTokensEmitidosParaNuestraApp() {
        // El destinatario ("aud") tiene que ser NUESTRO client ID. Si no se comprobara, un token
        // que otra web con «Continuar con Google» consiguió de un usuario serviría para entrar aquí como él.
        GoogleIdTokenVerifier comprobador = VerificadorGoogle.crearComprobador(new Google(CLIENT_ID));

        assertThat(comprobador.getAudience()).containsExactly(CLIENT_ID);
    }

    /** Un ID token como los que da Google, con todos sus campos habituales (la firma da igual: se simula). */
    private static GoogleIdToken token(String sub, String email, boolean emailVerificado, String nombre) {
        GoogleIdToken.Payload datos = new GoogleIdToken.Payload()
                .setIssuer("https://accounts.google.com")
                .setAudience(CLIENT_ID)
                .setAuthorizedParty(CLIENT_ID)
                .setSubject(sub)
                .setEmail(email)
                .setEmailVerified(emailVerificado)
                .setIssuedAtTimeSeconds(1_796_000_000L)
                .setExpirationTimeSeconds(1_796_003_600L);
        datos.set("name", nombre);
        datos.set("given_name", nombre.split(" ")[0]);
        datos.set("picture", "https://lh3.googleusercontent.com/a/foto");
        return new GoogleIdToken(new JsonWebSignature.Header().setAlgorithm("RS256").setType("JWT"),
                datos, new byte[0], new byte[0]);
    }

    private static void comprobarError(Runnable accion, HttpStatus estado, String codigo) {
        assertThatThrownBy(accion::run).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getEstado()).isEqualTo(estado);
            assertThat(e.getCodigo()).isEqualTo(codigo);
        });
    }
}
