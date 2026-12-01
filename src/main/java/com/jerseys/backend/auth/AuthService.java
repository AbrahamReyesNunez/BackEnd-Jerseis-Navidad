package com.jerseys.backend.auth;

import com.jerseys.backend.auth.VerificadorGoogle.CuentaGoogle;
import com.jerseys.backend.auth.dto.AuthDtos.GoogleRequest;
import com.jerseys.backend.auth.dto.AuthDtos.LoginRequest;
import com.jerseys.backend.auth.dto.AuthDtos.LoginResponse;
import com.jerseys.backend.auth.dto.AuthDtos.RegistroRequest;
import com.jerseys.backend.auth.dto.AuthDtos.UsuarioResponse;
import com.jerseys.backend.comun.ApiException;
import com.jerseys.backend.comun.DatosCliente;
import com.jerseys.backend.comun.HashSeguro;
import com.jerseys.backend.config.AppProperties;
import com.jerseys.backend.correo.CorreoService;
import com.jerseys.backend.seguridad.JwtService;
import com.jerseys.backend.usuario.NormalizadorEmail;
import com.jerseys.backend.usuario.Usuario;
import com.jerseys.backend.usuario.UsuarioRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

/**
 * SERVICIO: aquí vive la lógica de negocio (las reglas). Los controladores solo
 * reciben la petición y llaman al servicio; los repositorios solo hablan con la BD.
 *
 *   Controlador  →  Servicio  →  Repositorio  →  Base de datos
 */
@Service
public class AuthService {

    private static final Duration VALIDEZ_TOKEN_EMAIL = Duration.ofHours(24);
    /** El enlace para cambiar la contraseña caduca antes: si alguien lo encuentra luego, ya no sirve. */
    private static final Duration VALIDEZ_TOKEN_PASSWORD = Duration.ofHours(1);
    private static final SecureRandom ALEATORIO = new SecureRandom();
    /** Largo del nombre: las mismas reglas que el registro (RegistroRequest) y la columna usuarios.nombre. */
    private static final int MIN_NOMBRE = 2;
    private static final int MAX_NOMBRE = 60;

    private final UsuarioRepository usuarios;
    private final TokenVerificacionRepository tokens;
    private final PasswordEncoder codificador;
    private final JwtService jwtService;
    private final CorreoService correo;
    private final HashSeguro hash;
    private final DetectorCorreoTemporal correosTemporales;
    private final AppProperties props;
    private final Clock reloj;

    // INYECCIÓN DE DEPENDENCIAS: no hacemos "new" de nada. Spring ve el constructor,
    // busca un objeto de cada tipo y nos lo pasa ya creado.
    public AuthService(UsuarioRepository usuarios, TokenVerificacionRepository tokens, PasswordEncoder codificador,
                       JwtService jwtService, CorreoService correo, HashSeguro hash,
                       DetectorCorreoTemporal correosTemporales, AppProperties props, Clock reloj) {
        this.usuarios = usuarios;
        this.tokens = tokens;
        this.codificador = codificador;
        this.jwtService = jwtService;
        this.correo = correo;
        this.hash = hash;
        this.correosTemporales = correosTemporales;
        this.props = props;
        this.reloj = reloj;
    }

    /**
     * @Transactional: todo lo que hace este método en la BD es "todo o nada".
     * Si algo falla a mitad, se deshacen también los cambios anteriores (rollback).
     */
    @Transactional
    public void registrar(RegistroRequest datos, DatosCliente cliente) {
        comprobarQueNoEsTemporal(datos.email());
        String normalizado = NormalizadorEmail.normalizar(datos.email());
        if (usuarios.existsByEmailNormalizado(normalizado)) {
            throw ApiException.conflicto("EMAIL_YA_REGISTRADO", "Ya existe una cuenta con ese email");
        }
        // El CAPTCHA se comprueba antes, en AuthController (fuera de la transacción).

        Usuario usuario = new Usuario(datos.email().trim(), normalizado, datos.nombre().trim(),
                codificador.encode(datos.password()));
        usuario.registrarConsentimiento(props.privacidad().versionActual(), reloj.instant());
        usuario.setIpRegistroHash(hash.hmac(cliente.ip()));
        usuarios.save(usuario);

        enviarCorreoVerificacion(usuario);
    }

    @Transactional
    public void reenviarVerificacion(String email) {
        // Respondemos igual exista o no la cuenta, para no revelar qué emails están registrados.
        usuarios.findByEmailNormalizado(NormalizadorEmail.normalizar(email))
                .filter(u -> !u.isVerificado())
                .ifPresent(u -> {
                    tokens.invalidarPendientes(u, TokenVerificacion.Tipo.VERIFICACION_EMAIL);
                    enviarCorreoVerificacion(u);
                });
    }

    /** Resultado de verificar: el controlador lo usa para redirigir a la página adecuada del front. */
    public enum ResultadoVerificacion { OK, CADUCADO, INVALIDO }

    @Transactional
    public ResultadoVerificacion verificar(String token) {
        return tokens.findByTokenAndTipo(token, TokenVerificacion.Tipo.VERIFICACION_EMAIL)
                .map(t -> {
                    if (!t.esValido(reloj.instant())) {
                        return t.isUsado() && t.getUsuario().isVerificado()
                                ? ResultadoVerificacion.OK // ya estaba verificada: doble clic en el enlace
                                : ResultadoVerificacion.CADUCADO;
                    }
                    t.marcarUsado();
                    t.getUsuario().setVerificado(true);
                    // No hace falta llamar a save(): dentro de una transacción, Hibernate guarda
                    // solo los cambios de las entidades que ha cargado ("dirty checking").
                    return ResultadoVerificacion.OK;
                })
                .orElse(ResultadoVerificacion.INVALIDO);
    }

    /**
     * "He olvidado mi contraseña": manda un enlace para poner una nueva.
     * Respondemos igual exista o no la cuenta (no revelamos qué emails están registrados).
     * A una cuenta bloqueada por el admin no se le manda nada: no podría entrar igualmente.
     */
    @Transactional
    public void olvidePassword(String email) {
        usuarios.findByEmailNormalizado(NormalizadorEmail.normalizar(email))
                .filter(Usuario::isActivo)
                .ifPresent(u -> {
                    // Solo vale el último enlace que se pida
                    tokens.invalidarPendientes(u, TokenVerificacion.Tipo.RECUPERAR_PASSWORD);
                    String token = generarTokenAleatorio();
                    // Guardamos el HMAC del token, no el token: el de verdad solo está en el correo
                    tokens.save(new TokenVerificacion(u, hash.hmac(token), TokenVerificacion.Tipo.RECUPERAR_PASSWORD,
                            reloj.instant().plus(VALIDEZ_TOKEN_PASSWORD)));
                    // Una página del FRONT con el formulario de la nueva contraseña (no una ruta de la API):
                    // si un antivirus del correo "abre" el enlace para revisarlo, no gasta el token.
                    String enlace = props.urlPublica() + "/restablecer-password.html?token=" + token;
                    correo.enviarRecuperacionPassword(u.getEmail(), u.getNombre(), enlace);
                });
    }

    /** Cambia la contraseña con el token del enlace. Cierra todas las sesiones abiertas de esa cuenta. */
    @Transactional
    public void restablecerPassword(String token, String nuevaPassword) {
        TokenVerificacion t = tokens.findByTokenAndTipo(hash.hmac(token), TokenVerificacion.Tipo.RECUPERAR_PASSWORD)
                .filter(encontrado -> !encontrado.isUsado())
                .orElseThrow(() -> ApiException.peticionInvalida("ENLACE_NO_VALIDO",
                        "Este enlace no es válido o ya se ha usado. Pide otro desde «¿Has olvidado tu contraseña?»."));
        if (t.haCaducado(reloj.instant())) {
            throw ApiException.peticionInvalida("ENLACE_CADUCADO",
                    "Este enlace ha caducado (dura 1 hora). Pide otro desde «¿Has olvidado tu contraseña?».");
        }
        Usuario usuario = t.getUsuario();
        if (!usuario.isActivo()) {
            throw ApiException.prohibido("CUENTA_BLOQUEADA", "Tu cuenta está bloqueada");
        }
        t.marcarUsado();
        tokens.invalidarPendientes(usuario, TokenVerificacion.Tipo.RECUPERAR_PASSWORD);
        usuario.cambiarPassword(codificador.encode(nuevaPassword));
    }

    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest datos) {
        Usuario usuario = usuarios.findByEmailNormalizado(NormalizadorEmail.normalizar(datos.email()))
                .filter(u -> codificador.matches(datos.password(), u.getPasswordHash()))
                // Mismo mensaje si falla el email o la contraseña: no damos pistas a un atacante
                .orElseThrow(() -> ApiException.noAutorizado("CREDENCIALES_INCORRECTAS",
                        "Email o contraseña incorrectos"));

        if (!usuario.isVerificado()) {
            throw ApiException.prohibido("CUENTA_NO_VERIFICADA",
                    "Tienes que confirmar tu email antes de entrar. Revisa tu correo.");
        }
        if (!usuario.isActivo()) {
            throw ApiException.prohibido("CUENTA_BLOQUEADA", "Tu cuenta está bloqueada");
        }
        return new LoginResponse(jwtService.generar(usuario), jwtService.segundosDeValidez(),
                UsuarioResponse.de(usuario));
    }

    /**
     * «Continuar con Google»: entra si ya tiene cuenta y, si no, la crea. Devuelve el mismo JWT que el login.
     * La cuenta de Google llega ya comprobada por VerificadorGoogle (en el controlador, fuera de la transacción).
     */
    @Transactional
    public LoginResponse entrarConGoogle(CuentaGoogle google, GoogleRequest datos, DatosCliente cliente) {
        Usuario usuario = usuarios.findByGoogleSub(google.id())          // 1) ya ha entrado antes con Google
                .orElseGet(() -> enlazarOCrear(google, datos, cliente));
        if (!usuario.isActivo()) {
            throw ApiException.prohibido("CUENTA_BLOQUEADA", "Tu cuenta está bloqueada");
        }
        return new LoginResponse(jwtService.generar(usuario), jwtService.segundosDeValidez(),
                UsuarioResponse.de(usuario));
    }

    private Usuario enlazarOCrear(CuentaGoogle google, GoogleRequest datos, DatosCliente cliente) {
        String normalizado = NormalizadorEmail.normalizar(google.email());
        Usuario mismoEmail = usuarios.findByEmailNormalizado(normalizado).orElse(null);

        // 2) Ya tenía cuenta con contraseña y ese email verificado: es suya, se enlaza
        if (mismoEmail != null && mismoEmail.isVerificado()) {
            if (mismoEmail.getGoogleSub() != null) {
                // Otra cuenta de Google tiene ahora ese email (p. ej. una empresa lo ha reasignado)
                throw ApiException.conflicto("EMAIL_CON_OTRA_CUENTA_DE_GOOGLE",
                        "Ese email ya está enlazado con otra cuenta de Google. Entra con tu email y contraseña.");
            }
            mismoEmail.enlazarGoogle(google.id());
            return mismoEmail;
        }

        // 3) Cuenta nueva: hacen falta un nombre elegido por la persona y las mismas casillas que en el registro
        boolean sinNombre = datos.nombre() == null || datos.nombre().isBlank();
        if (sinNombre || !(datos.mayorDe18() && datos.aceptaPrivacidad() && datos.aceptaConsentimiento())) {
            throw ApiException.peticionInvalida("REGISTRO_GOOGLE_INCOMPLETO",
                    "Para crear tu cuenta, elige tu nombre, confirma que tienes 18 años o más y acepta la "
                            + "política de privacidad y el consentimiento.");
        }
        String nombre = datos.nombre().trim();
        if (nombre.length() < MIN_NOMBRE || nombre.length() > MAX_NOMBRE) {
            throw ApiException.peticionInvalida("NOMBRE_NO_VALIDO", "El nombre debe tener entre 2 y 60 caracteres");
        }
        comprobarQueNoEsTemporal(google.email());
        // Contraseña aleatoria que nadie conoce: si quiere una, la pone con «¿Has olvidado tu contraseña?»
        String passwordQueNadieSabe = codificador.encode(generarTokenAleatorio());
        Usuario usuario;
        if (mismoEmail == null) {
            usuario = new Usuario(google.email(), normalizado, nombre, passwordQueNadieSabe);
        } else {
            // Había una cuenta SIN verificar con ese email: nadie demostró que fuera suyo (pudo crearla
            // otra persona) y, sin verificar, no ha podido entrar ni subir ni votar. Pasa a ser de quien
            // lo ha demostrado con Google: con su nombre, sus casillas y sin la contraseña de antes.
            usuario = mismoEmail;
            usuario.setNombre(nombre);
            usuario.cambiarPassword(passwordQueNadieSabe);
        }
        usuario.enlazarGoogle(google.id());
        usuario.registrarConsentimiento(props.privacidad().versionActual(), reloj.instant());
        usuario.setIpRegistroHash(hash.hmac(cliente.ip()));
        return usuarios.save(usuario);
    }

    private void comprobarQueNoEsTemporal(String email) {
        if (correosTemporales.esTemporal(email)) {
            throw ApiException.peticionInvalida("EMAIL_TEMPORAL",
                    "No se admiten correos temporales. Regístrate con tu correo habitual.");
        }
    }

    private void enviarCorreoVerificacion(Usuario usuario) {
        String token = generarTokenAleatorio();
        tokens.save(new TokenVerificacion(usuario, token, TokenVerificacion.Tipo.VERIFICACION_EMAIL,
                reloj.instant().plus(VALIDEZ_TOKEN_EMAIL)));
        String enlace = props.urlPublica() + "/api/auth/verificar?token=" + token;
        correo.enviarVerificacion(usuario.getEmail(), usuario.getNombre(), enlace);
    }

    /** 32 bytes aleatorios criptográficamente seguros, en Base64 apto para URLs (43 caracteres). */
    private static String generarTokenAleatorio() {
        byte[] bytes = new byte[32];
        ALEATORIO.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
