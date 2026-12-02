package com.jerseys.backend.auth;

import com.jayway.jsonpath.JsonPath;
import com.jerseys.backend.BaseDeDatosDePrueba;
import com.jerseys.backend.auth.VerificadorGoogle.CuentaGoogle;
import com.jerseys.backend.usuario.Usuario;
import com.jerseys.backend.usuario.UsuarioRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Test de INTEGRACIÓN de «Continuar con Google» (POST /api/auth/google): aplicación entera
 * con PostgreSQL real. Lo único simulado es Google (VerificadorGoogle): cada "credencial" de
 * prueba equivale al ID token de una cuenta de Google concreta. VerificadorGoogleTest prueba
 * aparte la comprobación del token.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(BaseDeDatosDePrueba.class)
class LoginConGoogleTest {

    @Autowired
    private WebApplicationContext contexto;

    @Autowired
    private TokenVerificacionRepository tokens;

    @Autowired
    private UsuarioRepository usuarios;

    @MockitoBean
    private VerificadorGoogle google;

    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        mvc = MockMvcBuilders.webAppContextSetup(contexto).apply(springSecurity()).build();
    }

    @Test
    void laPrimeraVezPideNombreYCasillasYNoCreaLaCuenta() throws Exception {
        cuentaDeGoogle("cred-nuria", "sub-nuria", "nuria@gmail.com");

        mvc.perform(entrarConGoogle("cred-nuria"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REGISTRO_GOOGLE_INCOMPLETO"));

        assertThat(usuarios.findByEmailNormalizado("nuria@gmail.com")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"false,true,true", "true,false,true", "true,true,false"})
    void cadaCasillaEsObligatoriaParaCrearLaCuenta(boolean mayorDe18, boolean privacidad, boolean consentimiento)
            throws Exception {
        cuentaDeGoogle("cred-casillas", "sub-casillas", "casillas@gmail.com");

        mvc.perform(entrarConGoogle("cred-casillas", "Casillas", mayorDe18, privacidad, consentimiento))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REGISTRO_GOOGLE_INCOMPLETO"));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void elNombreEsObligatorioParaCrearLaCuenta(String nombre) throws Exception {
        cuentaDeGoogle("cred-sin-nombre", "sub-sin-nombre", "sin.nombre@gmail.com");

        mvc.perform(entrarConGoogle("cred-sin-nombre", nombre, true, true, true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REGISTRO_GOOGLE_INCOMPLETO"));

        assertThat(usuarios.findByEmailNormalizado("sinnombre@gmail.com")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "  B  ", "Nombre de sesenta y un caracteres xxxxxxxxxxxxxxxxxxxxxxxxxxx"})
    void unNombreDeMenosDe2OMasDe60CaracteresDa400(String nombre) throws Exception {
        cuentaDeGoogle("cred-nombre-malo", "sub-nombre-malo", "nombre.malo@gmail.com");

        mvc.perform(crearCuentaConGoogle("cred-nombre-malo", nombre))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("NOMBRE_NO_VALIDO"))
                .andExpect(jsonPath("$.mensaje").value("El nombre debe tener entre 2 y 60 caracteres"));
    }

    @Test
    void conNombreYCasillasCreaLaCuentaVerificadaConElNombreElegido() throws Exception {
        cuentaDeGoogle("cred-oscar", "sub-oscar", "oscar@gmail.com");

        MvcResult r = mvc.perform(crearCuentaConGoogle("cred-oscar", "  El Rey del Jersey  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usuario.email").value("oscar@gmail.com"))
                .andExpect(jsonPath("$.usuario.nombre").value("El Rey del Jersey"))
                .andExpect(jsonPath("$.usuario.rol").value("USUARIO"))
                .andReturn();

        // El token vale para las rutas protegidas, igual que el del login con contraseña
        String token = JsonPath.read(r.getResponse().getContentAsString(), "$.token");
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nombre").value("El Rey del Jersey"));
        // Google ya ha comprobado el email; y queda la prueba de las casillas aceptadas
        Usuario oscar = usuarios.findByEmailNormalizado("oscar@gmail.com").orElseThrow();
        assertThat(oscar.isVerificado()).isTrue();
        assertThat(oscar.getPrivacidadAceptadaEn()).isNotNull();
    }

    @Test
    void laSegundaVezEntraSinNombreNiCasillasAunqueHayaCambiadoSuEmail() throws Exception {
        cuentaDeGoogle("cred-quique-1", "sub-quique", "quique@empresa.com");
        long id = idDe(mvc.perform(crearCuentaConGoogle("cred-quique-1", "Quique")).andExpect(status().isOk()).andReturn());

        // Más tarde cambia el email de su cuenta de Google, pero el "sub" es el mismo
        cuentaDeGoogle("cred-quique-2", "sub-quique", "enrique@empresa.com");
        long despues = idDe(mvc.perform(entrarConGoogle("cred-quique-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usuario.nombre").value("Quique"))
                .andReturn());

        assertThat(despues).isEqualTo(id);
    }

    @Test
    void unaCuentaConContrasenaYElMismoEmailSeEnlazaYConservaSuNombre() throws Exception {
        String sesion = registrarVerificarYEntrar("rosa.mar@gmail.com", "Rosa");
        long id = idDeSesion(sesion);
        // Google da el email sin el punto: en Gmail es el mismo buzón
        cuentaDeGoogle("cred-rosa", "sub-rosa", "rosamar@gmail.com");

        long conGoogle = idDe(mvc.perform(entrarConGoogle("cred-rosa"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usuario.nombre").value("Rosa"))
                .andReturn());

        assertThat(conGoogle).isEqualTo(id);
        login("rosa.mar@gmail.com", "password123", 200);   // su contraseña sigue valiendo
    }

    @Test
    void unaCuentaSinVerificarConSuEmailPasaASerSuyaYPierdeLaContrasena() throws Exception {
        // Alguien se registró con el email de Sara (no pudo verificarlo: el correo no es suyo)
        registrar("sara@gmail.com", "Intruso");
        cuentaDeGoogle("cred-sara", "sub-sara", "sara@gmail.com");

        // El nombre y las casillas del intruso no valen: Sara tiene que poner los suyos
        mvc.perform(entrarConGoogle("cred-sara"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("REGISTRO_GOOGLE_INCOMPLETO"));
        mvc.perform(crearCuentaConGoogle("cred-sara", "Sara Gómez"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usuario.nombre").value("Sara Gómez"));

        login("sara@gmail.com", "password123", 401);   // la contraseña del intruso ya no entra
    }

    @Test
    void unEmailYaEnlazadoConOtraCuentaDeGoogleDa409() throws Exception {
        cuentaDeGoogle("cred-teo", "sub-teo", "teo@empresa.com");
        mvc.perform(crearCuentaConGoogle("cred-teo", "Teo")).andExpect(status().isOk());

        // Otra cuenta de Google distinta que ahora usa ese email (p. ej. la empresa lo reasignó)
        cuentaDeGoogle("cred-otro-teo", "sub-otro-teo", "teo@empresa.com");

        mvc.perform(crearCuentaConGoogle("cred-otro-teo", "Teo Nuevo"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("EMAIL_CON_OTRA_CUENTA_DE_GOOGLE"));
    }

    @Test
    void unaCuentaBloqueadaNoPuedeEntrar() throws Exception {
        cuentaDeGoogle("cred-ursula", "sub-ursula", "ursula@gmail.com");
        long id = idDe(mvc.perform(crearCuentaConGoogle("cred-ursula", "Úrsula")).andExpect(status().isOk()).andReturn());
        String admin = login("admin@test.local", "admin12345", 200);
        mvc.perform(patch("/api/admin/usuarios/" + id + "/activo").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"activo\":false}"))
                .andExpect(status().isOk());

        mvc.perform(entrarConGoogle("cred-ursula"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("CUENTA_BLOQUEADA"));
    }

    @Test
    void unCorreoTemporalNoPuedeCrearCuenta() throws Exception {
        // Se puede crear una cuenta de Google con un correo que no sea de Gmail, también uno temporal
        cuentaDeGoogle("cred-temporal", "sub-temporal", "tramposo@mailinator.com");

        mvc.perform(crearCuentaConGoogle("cred-temporal", "Tramposo"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("EMAIL_TEMPORAL"));
    }

    @Test
    void cuentaDemasiadosIntentosComoElLogin() throws Exception {
        // Comparte el límite del login (30 en los tests), desde una IP propia para no gastar el de los demás
        cuentaDeGoogle("cred-insistente", "sub-insistente", "insistente@gmail.com");
        for (int i = 0; i < 30; i++) {
            mvc.perform(entrarConGoogle("cred-insistente").with(desdeIp("192.0.2.70")))
                    .andExpect(status().isBadRequest());
        }

        mvc.perform(entrarConGoogle("cred-insistente").with(desdeIp("192.0.2.70")))
                .andExpect(status().isTooManyRequests());
    }

    // ===================== Ayudantes =====================

    /** Simula que esa credencial es el ID token de esa cuenta de Google (ya comprobado). */
    private void cuentaDeGoogle(String credencial, String sub, String email) {
        when(google.comprobar(credencial)).thenReturn(new CuentaGoogle(sub, email));
    }

    /** Solo el token de Google: es lo que manda el front al pulsar el botón. */
    private static MockHttpServletRequestBuilder entrarConGoogle(String credencial) {
        return entrarConGoogle(credencial, null, false, false, false);
    }

    /** Cuenta nueva: el token, el nombre elegido y las tres casillas marcadas. */
    private static MockHttpServletRequestBuilder crearCuentaConGoogle(String credencial, String nombre) {
        return entrarConGoogle(credencial, nombre, true, true, true);
    }

    private static MockHttpServletRequestBuilder entrarConGoogle(String credencial, String nombre, boolean mayorDe18,
                                                                 boolean privacidad, boolean consentimiento) {
        String campoNombre = nombre == null ? "" : "\"nombre\":\"%s\",".formatted(nombre);
        return post("/api/auth/google").contentType(MediaType.APPLICATION_JSON).content("""
                {"credential":"%s",%s"mayorDe18":%b,"aceptaPrivacidad":%b,"aceptaConsentimiento":%b}"""
                .formatted(credencial, campoNombre, mayorDe18, privacidad, consentimiento));
    }

    private static RequestPostProcessor desdeIp(String ip) {
        return peticion -> {
            peticion.setRemoteAddr(ip);
            return peticion;
        };
    }

    private static long idDe(MvcResult respuestaDeLogin) throws Exception {
        return ((Number) JsonPath.read(respuestaDeLogin.getResponse().getContentAsString(), "$.usuario.id")).longValue();
    }

    private long idDeSesion(String token) throws Exception {
        MvcResult r = mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + token)).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private void registrar(String email, String nombre) throws Exception {
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"%s","nombre":"%s","password":"password123",
                         "aceptaPrivacidad":true,"aceptaConsentimiento":true,"mayorDe18":true}"""
                        .formatted(email, nombre)))
                .andExpect(status().isCreated());
    }

    private String registrarVerificarYEntrar(String email, String nombre) throws Exception {
        registrar(email, nombre);
        String token = tokens.findFirstByUsuarioEmailOrderByIdDesc(email).orElseThrow().getToken();
        mvc.perform(get("/api/auth/verificar").param("token", token)).andExpect(status().isFound());
        return login(email, "password123", 200);
    }

    /** Login con contraseña; devuelve el token si se espera 200. */
    private String login(String email, String password, int estadoEsperado) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
                .andExpect(status().is(estadoEsperado))
                .andReturn();
        return estadoEsperado == 200 ? JsonPath.read(r.getResponse().getContentAsString(), "$.token") : null;
    }
}
