package com.jerseys.backend.auth;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.jerseys.backend.comun.ApiException;
import com.jerseys.backend.config.AppProperties;
import com.jerseys.backend.config.AppProperties.Google;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * Comprueba el "ID token" de «Continuar con Google».
 *
 * Cómo funciona:
 *   1. El FRONT muestra el botón de Google (con el ID de cliente, que es PÚBLICO).
 *   2. Cuando la persona elige su cuenta, Google le da al front un ID token: un JWT
 *      FIRMADO POR GOOGLE con su id ("sub"), su email y su nombre.
 *   3. El front lo manda a POST /api/auth/google, en el campo "credential".
 *   4. El BACKEND (esta clase) comprueba con la librería de Google que:
 *        - la firma es de Google (con sus claves públicas, que se descargan y se guardan un rato),
 *        - lo ha emitido Google (accounts.google.com),
 *        - es para NUESTRA app (el "aud" es nuestro ID de cliente),
 *        - no ha caducado (dura 1 hora),
 *      y además que Google ha verificado el email (email_verified).
 *
 * El paso 4 es imprescindible: el front no puede fiarse de sí mismo, cualquiera podría mandar
 * a la API un JSON diciendo "soy ana@gmail.com".
 */
@Component
public class VerificadorGoogle {

    /**
     * Lo que nos interesa de la cuenta de Google. "id" es el "sub": no cambia nunca (el email sí puede).
     * El nombre de Google no se usa: al crear la cuenta, cada persona elige el suyo.
     */
    public record CuentaGoogle(String id, String email) {}

    private static final Logger log = LoggerFactory.getLogger(VerificadorGoogle.class);

    /** null = falta el ID de cliente (GOOGLE_CLIENT_ID): «Continuar con Google» no funciona. */
    private final GoogleIdTokenVerifier comprobador;

    @Autowired // Spring usa este constructor; el otro es para los tests
    public VerificadorGoogle(AppProperties props) {
        this(crearComprobador(props.google()));
    }

    VerificadorGoogle(GoogleIdTokenVerifier comprobador) {
        this.comprobador = comprobador;
    }

    /** El comprobador de la librería de Google, que solo acepta tokens para nuestro ID de cliente. */
    static GoogleIdTokenVerifier crearComprobador(Google config) {
        if (config == null || config.clientId() == null || config.clientId().isBlank()) {
            log.warn("«Continuar con Google» DESACTIVADO: falta GOOGLE_CLIENT_ID");
            return null;
        }
        return new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), GsonFactory.getDefaultInstance())
                .setAudience(List.of(config.clientId().trim()))
                .build();
    }

    /** Devuelve la cuenta de Google del token, o lanza 401 si el token no vale (503 si no se puede comprobar). */
    public CuentaGoogle comprobar(String credencial) {
        if (comprobador == null) {
            throw ApiException.servicioNoDisponible("GOOGLE_NO_CONFIGURADO",
                    "El inicio de sesión con Google no está disponible. Entra con tu email y contraseña.");
        }
        GoogleIdToken token;
        try {
            token = comprobador.verify(credencial);   // null si la firma, el emisor, el "aud" o la fecha no cuadran
        } catch (IllegalArgumentException e) {
            token = null;                              // ni siquiera tiene forma de JWT
        } catch (GeneralSecurityException | IOException e) {
            log.warn("No se ha podido comprobar el token de Google: {}", e.toString());
            throw ApiException.servicioNoDisponible("GOOGLE_NO_DISPONIBLE",
                    "No se ha podido conectar con Google. Inténtalo de nuevo en un momento.");
        }
        // Sin email_verified no sabemos si el email es suyo: podría quedarse con la cuenta de otro
        if (token == null || !Boolean.TRUE.equals(token.getPayload().getEmailVerified())) {
            throw ApiException.noAutorizado("GOOGLE_TOKEN_INVALIDO",
                    "No se ha podido iniciar sesión con Google. Vuelve a intentarlo.");
        }
        GoogleIdToken.Payload datos = token.getPayload();
        return new CuentaGoogle(datos.getSubject(), datos.getEmail());
    }
}
