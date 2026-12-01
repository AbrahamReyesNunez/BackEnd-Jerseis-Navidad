package com.jerseys.backend;

import com.jayway.jsonpath.JsonPath;
import com.jerseys.backend.auth.TokenVerificacionRepository;
import com.jerseys.backend.aviso.AvisosService;
import com.jerseys.backend.correo.CorreoService;
import com.jerseys.backend.correo.CorreoService.Destinatario;
import com.jerseys.backend.voto.VotoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Test de INTEGRACIÓN: arranca la aplicación entera (Spring + PostgreSQL real + Flyway)
 * y hace peticiones HTTP simuladas, igual que las haría el front.
 *
 * Recorre el concurso de principio a fin: registro → verificación → login → subida
 * → votación → ranking → decisión del jurado → resultados, comprobando también que las reglas rechazan lo que deben.
 */
@SpringBootTest(properties = "SWAGGER_ACTIVADO=true") // aquí sí: hay un test de Swagger
@ActiveProfiles("test")
@Import(BaseDeDatosDePrueba.class)
class FlujoCompletoTest {

    @Autowired
    private WebApplicationContext contexto;

    @Autowired
    private TokenVerificacionRepository tokens;

    /** El servicio de correo de verdad, pero "espiado": podemos ver con qué datos se le llama (p. ej. el enlace). */
    @MockitoSpyBean
    private CorreoService correo;

    @Autowired
    private AvisosService avisos;

    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        mvc = MockMvcBuilders.webAppContextSetup(contexto).apply(springSecurity()).build();
    }

    @Test
    void concursoDePrincipioAFin() throws Exception {
        String admin = login("admin@test.local", "admin12345");

        // ----- Registro: las casillas son obligatorias -----
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"sin@casillas.com","nombre":"Sin","password":"12345678",
                         "aceptaPrivacidad":false,"aceptaConsentimiento":true,"mayorDe18":true}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DATOS_INVALIDOS"))
                .andExpect(jsonPath("$.campos.aceptaPrivacidad").exists());

        // Hay que confirmar que se es mayor de 18
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"menor@test.com","nombre":"Menor","password":"12345678",
                         "aceptaPrivacidad":true,"aceptaConsentimiento":true,"mayorDe18":false}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DATOS_INVALIDOS"))
                .andExpect(jsonPath("$.campos.mayorDe18").value("Debes tener 18 años o más para participar"));

        // Correos temporales (de usar y tirar) → 400
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("tramposo@mailinator.com", "Tramposo")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("EMAIL_TEMPORAL"));

        String ana = registrarVerificarYEntrar("ana@test.com", "Ana");
        String beto = registrarVerificarYEntrar("beto@test.com", "Beto");
        String carla = registrarVerificarYEntrar("carla@test.com", "Carla");

        // El mismo buzón de Gmail con otro alias no puede registrarse dos veces
        registrar("pepe.perez@gmail.com", "Pepe");
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("pepeperez+otra@gmail.com", "Pepe2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("EMAIL_YA_REGISTRADO"));

        // Sin verificar el email no se puede entrar
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"pepe.perez@gmail.com\",\"password\":\"password123\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("CUENTA_NO_VERIFICADA"));

        // Sin token, las rutas protegidas responden 401
        mvc.perform(get("/api/jerseys/mios")).andExpect(status().isUnauthorized());

        // Sin jerseys todavía: lista vacía (no 404)
        mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + ana))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maximo").value(1))
                .andExpect(jsonPath("$.activos").value(0))
                .andExpect(jsonPath("$.jerseys").isEmpty());

        // ----- Fase de SUBIDA -----
        Instant ahora = Instant.now();
        cambiarFechas(admin, ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS),
                ahora.plus(4, ChronoUnit.HOURS), ahora.plus(5, ChronoUnit.HOURS));
        mvc.perform(get("/api/fase")).andExpect(jsonPath("$.fase").value("SUBIDA"));

        // Ana sube su jersey con las dos fotos (delante y detrás); Carla, solo con la de delante
        MvcResult conDosFotos = mvc.perform(multipart("/api/jerseys").file(fotoPng()).file(fotoPng("fotoTrasera"))
                        .header("Authorization", "Bearer " + ana))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imagenUrl").isNotEmpty())
                .andExpect(jsonPath("$.imagenTraseraUrl").isNotEmpty())
                .andReturn();
        long jerseyAna = ((Number) JsonPath.read(conDosFotos.getResponse().getContentAsString(), "$.id")).longValue();
        // El backend sirve la foto, y Cloudflare y el navegador solo pueden guardarla 5 minutos
        // (si el admin la retira, deja de verse enseguida)
        String fotoAna = JsonPath.read(conDosFotos.getResponse().getContentAsString(), "$.imagenUrl");
        mvc.perform(get(fotoAna))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"));
        long jerseyCarla = subirJersey(carla);
        mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + carla))
                .andExpect(jsonPath("$.jerseys[0].imagenTraseraUrl").value(nullValue()));

        // La cuenta de administración no participa: no puede presentar jersey
        mvc.perform(multipart("/api/jerseys").file(fotoPng()).header("Authorization", "Bearer " + admin))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ADMIN_NO_PARTICIPA"));

        // Si la foto de detrás no vale, no se guarda NADA (ni la de delante) y el mensaje dice cuál falla
        long archivosAntes = archivosSubidos();
        var traseraFalsa = new MockMultipartFile("fotoTrasera", "detras.png", "image/png", "no soy una imagen".getBytes());
        mvc.perform(multipart("/api/jerseys").file(fotoPng()).file(traseraFalsa).header("Authorization", "Bearer " + beto))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("FORMATO_NO_VALIDO"))
                .andExpect(jsonPath("$.mensaje").value("Foto de detrás: La foto debe ser JPG o PNG"));
        mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + beto))
                .andExpect(jsonPath("$.activos").value(0));
        assertThat(archivosSubidos()).isEqualTo(archivosAntes);

        // Un archivo que no es una imagen → 400
        var falso = new MockMultipartFile("foto", "virus.png", "image/png", "no soy una imagen".getBytes());
        mvc.perform(multipart("/api/jerseys").file(falso).header("Authorization", "Bearer " + beto))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("FORMATO_NO_VALIDO"));

        // Un solo jersey por persona: el segundo → 409
        long jerseyBetoRetirado = subirJersey(beto);
        mvc.perform(multipart("/api/jerseys").file(fotoPng()).header("Authorization", "Bearer " + beto))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("LIMITE_DE_JERSEYS"));

        // Los eliminados no cuentan: si el admin se lo retira, Beto puede subir otro
        mvc.perform(post("/api/admin/jerseys/" + jerseyBetoRetirado + "/eliminar")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"Foto borrosa\"}"))
                .andExpect(status().isOk());
        long jerseyBeto = subirJersey(beto);
        mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + beto))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activos").value(1))
                .andExpect(jsonPath("$.jerseys.length()").value(2))
                .andExpect(jsonPath("$.jerseys[?(@.estado == 'ELIMINADO')].motivoEliminacion").value("Foto borrosa"));

        // Todavía no se puede votar
        mvc.perform(get("/api/jerseys").header("Authorization", "Bearer " + ana))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));

        // ----- Fase de VOTACION -----
        cambiarFechas(admin, ahora.minus(3, ChronoUnit.HOURS), ahora.minus(2, ChronoUnit.HOURS),
                ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS));

        // Al empezar la votación se avisa a todos por correo. Aunque se compruebe dos veces, sale UNA
        avisos.comprobar();
        avisos.comprobar();
        verify(correo, times(1)).enviarVotacionAbierta(
                argThat(incluye("ana@test.com", "beto@test.com", "carla@test.com")), any(), any());
        // La cuenta de administración no participa: no le llegan los avisos del concurso
        verify(correo).enviarVotacionAbierta(
                argThat(lista -> lista.stream().noneMatch(d -> d.email().equals("admin@test.local"))), any(), any());

        MvcResult lista = mvc.perform(get("/api/jerseys").header("Authorization", "Bearer " + ana))
                .andExpect(status().isOk())
                .andReturn();
        // 3 jerseys en concurso (Ana, Carla y Beto; el retirado no sale). La de Ana con sus dos fotos.
        List<Boolean> propios = JsonPath.read(lista.getResponse().getContentAsString(), "$[*].esPropio");
        assertThat(propios).hasSize(3).containsOnlyOnce(true);
        List<String> traseras = JsonPath.read(lista.getResponse().getContentAsString(), "$[*].imagenTraseraUrl");
        assertThat(traseras).filteredOn(t -> t != null).hasSize(1);

        // La galería es pública: sin sesión también se ve (anónima: nadie sale como «propio»)
        MvcResult publica = mvc.perform(get("/api/jerseys"))
                .andExpect(status().isOk())
                .andReturn();
        List<Boolean> propiosSinSesion = JsonPath.read(publica.getResponse().getContentAsString(), "$[*].esPropio");
        assertThat(propiosSinSesion).hasSize(3).containsOnly(false);
        // Pero para votar hay que entrar
        mvc.perform(post("/api/votos").contentType(MediaType.APPLICATION_JSON).content(votos(Map.of(jerseyBeto, 1))))
                .andExpect(status().isUnauthorized());

        // Votarse a sí misma → 400
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + ana)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyAna, 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("VOTO_PROPIO"));

        // Más de 1 punto (el sistema antiguo 3-2-1) → 400
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + ana)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyBeto, 3))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("DATOS_INVALIDOS"));

        // Un voto por persona: dos votos a la vez → 400
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + beto)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyAna, 1, jerseyCarla, 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("NUMERO_DE_VOTOS_INCORRECTO"))
                .andExpect(jsonPath("$.mensaje").value("Solo puedes votar a un jersey"));

        mvc.perform(get("/api/votos/pendientes").header("Authorization", "Bearer " + ana))
                .andExpect(jsonPath("$.puntos", contains(1)));
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + ana)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyBeto, 1))))
                .andExpect(status().isCreated());

        // El admin no participa: no vota, y no le queda nada por repartir
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyBeto, 1))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ADMIN_NO_PARTICIPA"));
        mvc.perform(get("/api/votos/pendientes").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.puntos").isEmpty());

        // Votar otra vez → 409
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + ana)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyCarla, 1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("YA_HAS_VOTADO"));

        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + carla)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyBeto, 1))))
                .andExpect(status().isCreated());

        // En votación el admin ya no puede eliminar fotos
        mvc.perform(post("/api/admin/jerseys/" + jerseyBeto + "/eliminar").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"prueba\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));

        // ----- Ranking: solo el admin ve los puntos -----
        mvc.perform(get("/api/ranking").header("Authorization", "Bearer " + ana))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("SIN_PERMISO"));

        // El admin sí: el jersey de Beto gana el popular con 2 votos (Ana y Carla)
        mvc.perform(get("/api/ranking").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].jerseyId").value(jerseyBeto))
                .andExpect(jsonPath("$[0].puntos").value(2))
                .andExpect(jsonPath("$[0].autor").value("Beto"));
        mvc.perform(get("/api/admin/jerseys").param("estado", "NOEXISTE").header("Authorization", "Bearer " + admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PARAMETRO_INVALIDO"));

        // ----- Panel de sospechosos -----
        // En este test todos se registran desde 127.0.0.1 en pocos segundos → ráfaga
        mvc.perform(get("/api/admin/sospechosos").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grupos[0].numCuentas").value(4))
                .andExpect(jsonPath("$.grupos[0].senales[0]").value("RAFAGA_REGISTROS"))
                .andExpect(jsonPath("$.papeletasIdenticas").isEmpty());
        // Solo para ADMIN
        mvc.perform(get("/api/admin/sospechosos").header("Authorization", "Bearer " + ana))
                .andExpect(status().isForbidden());

        // ----- Jurado -----
        // Un usuario normal no puede entrar en las rutas del jurado
        mvc.perform(get("/api/jurado/categorias").header("Authorization", "Bearer " + ana))
                .andExpect(status().isForbidden());

        // El jurado decide en persona y no tiene cuenta: lo que decide lo marca el admin.
        // Ya no hay rol JURADO ni «cambiar rol» (así tampoco se pueden crear más admins por la API)
        mvc.perform(patch("/api/admin/usuarios/" + idDe(carla) + "/rol").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"rol\":\"ADMIN\"}"))
                .andExpect(status().is4xxClientError());

        mvc.perform(get("/api/jurado/categorias").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].categoria").value("NAVIDENO"))
                .andExpect(jsonPath("$[0].nombre").value("El más navideño"))
                .andExpect(jsonPath("$[0].ganador").value(nullValue()));

        // Mientras dura la votación todavía no puede elegir ganadores
        mvc.perform(elegirGanador(admin, "NAVIDENO", jerseyAna))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));
        // Y los resultados aún no son públicos
        mvc.perform(get("/api/resultados"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));

        // ----- Fase DECISION_JURADO -----
        cambiarFechas(admin, ahora.minus(4, ChronoUnit.HOURS), ahora.minus(3, ChronoUnit.HOURS),
                ahora.minus(2, ChronoUnit.HOURS), ahora.minus(1, ChronoUnit.HOURS),
                ahora.plus(1, ChronoUnit.HOURS), ahora.plus(2, ChronoUnit.HOURS));
        mvc.perform(get("/api/fase")).andExpect(jsonPath("$.fase").value("DECISION_JURADO"));

        // Aviso de que se ha cerrado la votación
        avisos.comprobar();
        verify(correo).enviarVotacionCerrada(argThat(incluye("ana@test.com", "carla@test.com")), any(), any());

        // Ya no se puede votar, y el admin ya no puede anular votos (cambiaría el ganador popular)
        mvc.perform(post("/api/votos").header("Authorization", "Bearer " + beto)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(votos(Map.of(jerseyAna, 1))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));
        MvcResult todosLosVotos = mvc.perform(get("/api/admin/votos").header("Authorization", "Bearer " + admin))
                .andReturn();
        Number unVoto = JsonPath.read(todosLosVotos.getResponse().getContentAsString(), "$[0].id");
        mvc.perform(patch("/api/admin/votos/" + unVoto + "/anular").header("Authorization", "Bearer " + admin))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));

        // Para elegir salen todos los jerseys menos el del ganador popular (Beto)
        MvcResult candidatos = mvc.perform(get("/api/jurado/jerseys").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();
        List<Number> idsCandidatos = JsonPath.read(candidatos.getResponse().getContentAsString(), "$[*].id");
        assertThat(idsCandidatos).extracting(Number::longValue).containsExactlyInAnyOrder(jerseyAna, jerseyCarla);

        // El ganador popular no puede ganar otro premio, aunque se mande a mano
        mvc.perform(elegirGanador(admin, "NAVIDENO", jerseyBeto))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("YA_TIENE_PREMIO"));
        // El premio popular no lo decide el jurado (aquí no hay empate: Beto ganó claramente)
        mvc.perform(elegirGanador(admin, "POPULAR", jerseyAna))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("CATEGORIA_NO_VALIDA"));

        mvc.perform(elegirGanador(admin, "NAVIDENO", jerseyAna))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoria").value("NAVIDENO"))
                .andExpect(jsonPath("$.ganador.id").value(jerseyAna));

        // Un jersey, un premio: Ana ya ha ganado «El más navideño»
        mvc.perform(elegirGanador(admin, "ORIGINAL", jerseyAna))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("YA_TIENE_PREMIO"))
                .andExpect(jsonPath("$.mensaje").value("Ese jersey ya ha ganado «El más navideño». "
                        + "Solo hay un premio por jersey"));

        // Cambian de opinión: quitan el de «Navideño» y se lo dan en «Original»
        mvc.perform(delete("/api/jurado/ganadores/NAVIDENO").header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        mvc.perform(elegirGanador(admin, "ORIGINAL", jerseyAna)).andExpect(status().isOk());

        mvc.perform(get("/api/jurado/jerseys").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$[?(@.id == " + jerseyAna + ")].ganadorDe").value("ORIGINAL"))
                .andExpect(jsonPath("$[?(@.id == " + jerseyCarla + ")].ganadorDe").value(contains(nullValue())));
        mvc.perform(get("/api/jurado/categorias").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$[?(@.categoria == 'NAVIDENO')].ganador").value(contains(nullValue())))
                .andExpect(jsonPath("$[?(@.categoria == 'ORIGINAL')].ganador.id").value((int) jerseyAna));

        // El admin puede revisar los resultados antes de publicarlos; el público todavía no
        mvc.perform(get("/api/admin/resultados").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premios[0].categoria").value("POPULAR"))
                .andExpect(jsonPath("$.premios[0].ganador.autor").value("Beto"));
        mvc.perform(get("/api/resultados")).andExpect(status().isForbidden());

        // ----- Fase RESULTADOS -----
        cambiarFechas(admin, ahora.minus(6, ChronoUnit.HOURS), ahora.minus(5, ChronoUnit.HOURS),
                ahora.minus(4, ChronoUnit.HOURS), ahora.minus(3, ChronoUnit.HOURS),
                ahora.minus(2, ChronoUnit.HOURS), ahora.minus(1, ChronoUnit.HOURS));
        mvc.perform(get("/api/fase")).andExpect(jsonPath("$.fase").value("RESULTADOS"));

        // Aviso de los ganadores a todos; a Beto (popular) y a Ana (original), con su premio
        avisos.comprobar();
        verify(correo).enviarResultados(argThat(incluye("ana@test.com", "beto@test.com", "carla@test.com")), any(),
                argThat((Map<String, String> ganadores) ->
                        "El favorito del público".equals(ganadores.get("beto@test.com"))
                                && "El más creativo u original".equals(ganadores.get("ana@test.com"))
                                && !ganadores.containsKey("carla@test.com")),
                any());

        // Pasada la fase del jurado ya no se puede cambiar nada
        mvc.perform(elegirGanador(admin, "NAVIDENO", jerseyAna))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("FASE_INCORRECTA"));

        // Resultados públicos (sin iniciar sesión): quién ha ganado, sin puntos
        mvc.perform(get("/api/resultados"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premios.length()").value(4))
                .andExpect(jsonPath("$.premios[0].categoria").value("POPULAR"))
                .andExpect(jsonPath("$.premios[0].ganador.jerseyId").value(jerseyBeto))
                .andExpect(jsonPath("$.premios[0].ganador.autor").value("Beto"))
                .andExpect(jsonPath("$.premios[0].ganador.puntos").doesNotExist())
                .andExpect(jsonPath("$.premios[?(@.categoria == 'ORIGINAL')].ganador.autor").value("Ana"))
                // Categoría que el jurado dejó sin elegir: desierta
                .andExpect(jsonPath("$.premios[?(@.categoria == 'NAVIDENO')].ganador").value(contains(nullValue())));

        // ----- Ana borra su cuenta cuando ya se han dado los premios -----
        mvc.perform(borrarCuenta(ana, "no-es-esta"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PASSWORD_INCORRECTA"));
        mvc.perform(borrarCuenta(ana, "password123")).andExpect(status().isOk());
        // Ya no puede entrar, ni con la sesión que tenía abierta
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + ana))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"ana@test.com\",\"password\":\"password123\"}"))
                .andExpect(status().isUnauthorized());
        // Los premios ya estaban decididos: no cambian, pero ya no sale su nombre
        mvc.perform(get("/api/resultados"))
                .andExpect(jsonPath("$.premios[?(@.categoria == 'ORIGINAL')].ganador.autor").value("Cuenta borrada"));
        // Ni rastro de su email
        mvc.perform(get("/api/admin/usuarios").param("buscar", "ana@test.com").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.length()").value(0));

        // Fechas desordenadas (fin del jurado antes que fin de la votación) → 400
        mvc.perform(put("/api/admin/configuracion").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(cuerpoFechas(ahora, ahora.plusSeconds(10),
                                ahora.plusSeconds(20), ahora.plusSeconds(30), ahora.plusSeconds(25),
                                ahora.plusSeconds(40))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("FECHAS_INCORRECTAS"));
    }

    @Test
    void demasiadosLoginsDesdeLaMismaIpDan429() throws Exception {
        String cuerpo = "{\"email\":\"nadie@test.com\",\"password\":\"probando123\"}";
        // Una IP inventada, para no gastar los intentos de 127.0.0.1 que usan los demás tests
        int limite = 30; // app.limites.login.capacidad en application-test.properties
        for (int i = 0; i < limite; i++) {
            mvc.perform(post("/api/auth/login").with(desdeIp("203.0.113.7"))
                            .contentType(MediaType.APPLICATION_JSON).content(cuerpo))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/auth/login").with(desdeIp("203.0.113.7"))
                        .contentType(MediaType.APPLICATION_JSON).content(cuerpo))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.codigo").value("DEMASIADAS_PETICIONES"));

        // Otra IP sigue pudiendo intentarlo
        mvc.perform(post("/api/auth/login").with(desdeIp("203.0.113.8"))
                        .contentType(MediaType.APPLICATION_JSON).content(cuerpo))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void dosSubidasALaVezNoSuperanElMaximo() throws Exception {
        String admin = login("admin@test.local", "admin12345");
        Instant ahora = Instant.now();
        cambiarFechas(admin, ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS),
                ahora.plus(4, ChronoUnit.HOURS), ahora.plus(5, ChronoUnit.HOURS));

        // Usuario propio de este test, registrado desde otra IP para no mezclarse con los demás tests
        mvc.perform(post("/api/auth/registro").with(desdeIp("198.51.100.9")).contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("dani@test.com", "Dani")))
                .andExpect(status().isCreated());
        String tokenEmail = tokens.findFirstByUsuarioEmailOrderByIdDesc("dani@test.com").orElseThrow().getToken();
        mvc.perform(get("/api/auth/verificar").param("token", tokenEmail)).andExpect(status().isFound());
        String dani = login("dani@test.com", "password123");

        // Todavía no tiene jersey y manda DOS a la vez (doble clic, dos pestañas...)
        ExecutorService hilos = Executors.newFixedThreadPool(2);
        CountDownLatch salida = new CountDownLatch(1);
        Callable<Integer> subida = () -> {
            salida.await(); // los dos hilos arrancan a la vez
            return mvc.perform(multipart("/api/jerseys").file(fotoPng()).header("Authorization", "Bearer " + dani))
                    .andReturn().getResponse().getStatus();
        };
        Future<Integer> a = hilos.submit(subida);
        Future<Integer> b = hilos.submit(subida);
        salida.countDown();
        List<Integer> estados = List.of(a.get(60, TimeUnit.SECONDS), b.get(60, TimeUnit.SECONDS));
        hilos.shutdown();

        // Exactamente una entra (201) y la otra se rechaza (409)
        assertThat(estados).containsExactlyInAnyOrder(201, 409);
        mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + dani))
                .andExpect(jsonPath("$.activos").value(1));

        // Limpieza: retiramos el jersey de Dani para que no cuente en el concurso de los otros tests
        MvcResult mios = mvc.perform(get("/api/jerseys/mios").header("Authorization", "Bearer " + dani)).andReturn();
        List<Number> ids = JsonPath.read(mios.getResponse().getContentAsString(), "$.jerseys[*].id");
        assertThat(ids).hasSize(1);
        for (Number id : ids) {
            mvc.perform(post("/api/admin/jerseys/" + id + "/eliminar").header("Authorization", "Bearer " + admin)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"motivo\":\"limpieza del test\"}"))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void heOlvidadoMiContrasena() throws Exception {
        // Usuaria propia de este test, desde otra IP para no mezclarse con los demás tests
        String ip = "192.0.2.50";
        mvc.perform(post("/api/auth/registro").with(desdeIp(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("eva@test.com", "Eva")))
                .andExpect(status().isCreated());
        String tokenEmail = tokens.findFirstByUsuarioEmailOrderByIdDesc("eva@test.com").orElseThrow().getToken();
        mvc.perform(get("/api/auth/verificar").param("token", tokenEmail)).andExpect(status().isFound());
        String sesionVieja = login("eva@test.com", "password123");

        // Un email que no existe recibe la MISMA respuesta (no revelamos quién está registrado)
        String respuestaNoExiste = mvc.perform(post("/api/auth/olvide-password").with(desdeIp(ip))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"nadie@test.com\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        verify(correo, never()).enviarRecuperacionPassword(eq("nadie@test.com"), any(), any());

        // Eva lo pide dos veces: solo vale el último enlace
        for (int i = 0; i < 2; i++) {
            String respuesta = mvc.perform(post("/api/auth/olvide-password").with(desdeIp(ip))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"Eva@Test.com\"}"))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(respuesta).isEqualTo(respuestaNoExiste);
        }
        ArgumentCaptor<String> enlaces = ArgumentCaptor.forClass(String.class);
        verify(correo, times(2)).enviarRecuperacionPassword(eq("eva@test.com"), eq("Eva"), enlaces.capture());
        String primero = tokenDelEnlace(enlaces.getAllValues().get(0));
        String ultimo = tokenDelEnlace(enlaces.getAllValues().get(1));
        assertThat(enlaces.getValue()).startsWith("http://localhost:8080/restablecer-password.html?token=");

        // En la BD no está el token, sino su HMAC: leyendo la BD no se puede usar
        String guardado = tokens.findFirstByUsuarioEmailOrderByIdDesc("eva@test.com").orElseThrow().getToken();
        assertThat(guardado).isNotEqualTo(ultimo).hasSize(64);

        // El primer enlace ya no vale
        mvc.perform(restablecer(primero, "nueva-clave-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("ENLACE_NO_VALIDO"));
        // Contraseña demasiado corta → 400, y el enlace sigue sirviendo
        mvc.perform(restablecer(ultimo, "corta"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.campos.password").exists());

        mvc.perform(restablecer(ultimo, "nueva-clave-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mensaje").value("Contraseña cambiada. Ya puedes iniciar sesión con la nueva."));
        // Un solo uso
        mvc.perform(restablecer(ultimo, "otra-clave-2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("ENLACE_NO_VALIDO"));

        // La contraseña vieja ya no entra; la nueva sí
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"eva@test.com\",\"password\":\"password123\"}"))
                .andExpect(status().isUnauthorized());
        String sesionNueva = login("eva@test.com", "nueva-clave-1");

        // Las sesiones que estaban abiertas se han cerrado (por si era alguien con la contraseña vieja)
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + sesionVieja))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + sesionNueva))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("eva@test.com"));

        // Quien nunca verificó su email y pide cambiar la contraseña queda verificado:
        // el enlace le ha llegado a su correo, así que el correo es suyo
        mvc.perform(post("/api/auth/registro").with(desdeIp(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("fede@test.com", "Fede")))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/auth/olvide-password").with(desdeIp(ip))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"fede@test.com\"}"))
                .andExpect(status().isOk());
        ArgumentCaptor<String> enlaceFede = ArgumentCaptor.forClass(String.class);
        verify(correo).enviarRecuperacionPassword(eq("fede@test.com"), any(), enlaceFede.capture());
        mvc.perform(restablecer(tokenDelEnlace(enlaceFede.getValue()), "clave-de-fede"))
                .andExpect(status().isOk());
        login("fede@test.com", "clave-de-fede");

        // ----- Cambiar la contraseña desde el perfil (sabiendo la actual) -----
        mvc.perform(cambiarPassword(sesionNueva, ip, "no-es-esta", "otra-clave-3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("PASSWORD_INCORRECTA"));
        String sesionEnOtroNavegador = login("eva@test.com", "nueva-clave-1", ip);
        MvcResult cambio = mvc.perform(cambiarPassword(sesionNueva, ip, "nueva-clave-1", "otra-clave-3"))
                .andExpect(status().isOk())
                .andReturn();
        String tokenDevuelto = JsonPath.read(cambio.getResponse().getContentAsString(), "$.token");
        // Las demás sesiones se cierran; quien la ha cambiado sigue dentro con el token nuevo
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + sesionEnOtroNavegador))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + tokenDevuelto))
                .andExpect(status().isOk());
        login("eva@test.com", "otra-clave-3", ip);
    }

    @Test
    void borrarMiCuentaDuranteLaVotacion() throws Exception {
        // Usuarios propios de este test, desde otra IP para no mezclarse con los demás tests
        String ip = "192.0.2.60";
        String admin = login("admin@test.local", "admin12345", ip);
        Instant ahora = Instant.now();
        cambiarFechas(admin, ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS),
                ahora.plus(4, ChronoUnit.HOURS), ahora.plus(5, ChronoUnit.HOURS));
        String gema = registrarVerificarYEntrarDesde(ip, "gema@test.com", "Gema");
        String hugo = registrarVerificarYEntrarDesde(ip, "hugo@test.com", "Hugo");
        String ines = registrarVerificarYEntrarDesde(ip, "ines@test.com", "Ines");
        String javi = registrarVerificarYEntrarDesde(ip, "javi@test.com", "Javi");
        String kike = registrarVerificarYEntrarDesde(ip, "kike@test.com", "Kike");
        long jerseyGema = subirJersey(gema);
        long jerseyHugo = subirJersey(hugo);
        subirJersey(javi);
        long jerseyKike = subirJersey(kike);

        // ----- Votación -----
        cambiarFechas(admin, ahora.minus(3, ChronoUnit.HOURS), ahora.minus(2, ChronoUnit.HOURS),
                ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS));
        votarEnEsteOrden(ines, ip, jerseyGema);             // Ines vota a Gema
        votarEnEsteOrden(hugo, ip, jerseyGema);             // Hugo vota a Gema
        votarEnEsteOrden(gema, ip, jerseyHugo);             // Gema vota a Hugo
        votarEnEsteOrden(javi, ip, jerseyKike);             // Javi vota a Kike

        // El admin anula el voto de Javi a Kike: a Javi le llega un correo
        MvcResult todos = mvc.perform(get("/api/admin/votos").header("Authorization", "Bearer " + admin)).andReturn();
        List<Number> votoJaviAKike = JsonPath.read(todos.getResponse().getContentAsString(),
                "$[?(@.votanteEmail == 'javi@test.com' && @.jerseyId == " + jerseyKike + ")].id");
        mvc.perform(patch("/api/admin/votos/" + votoJaviAKike.get(0) + "/anular")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        verify(correo).enviarVotoAnulado(eq("javi@test.com"), eq("Javi"), eq(1),
                argThat((String motivo) -> motivo.contains("organización")));

        // Javi puede volver a votar, pero no al mismo jersey
        mvc.perform(get("/api/votos/pendientes").header("Authorization", "Bearer " + javi))
                .andExpect(jsonPath("$.puntos", contains(1)));
        mvc.perform(post("/api/votos").with(desdeIp(ip)).header("Authorization", "Bearer " + javi)
                        .contentType(MediaType.APPLICATION_JSON).content(votos(Map.of(jerseyKike, 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("JERSEY_YA_VOTADO"));
        mvc.perform(post("/api/votos").with(desdeIp(ip)).header("Authorization", "Bearer " + javi)
                        .contentType(MediaType.APPLICATION_JSON).content(votos(Map.of(jerseyHugo, 1))))
                .andExpect(status().isCreated());

        // El admin no puede borrar su propia cuenta (os podríais quedar sin ningún admin)
        mvc.perform(borrarCuenta(admin, "admin12345", ip))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.codigo").value("ADMIN_NO_PUEDE_BORRARSE"));

        // ----- Gema borra su cuenta en plena votación -----
        long idGema = idDe(gema);
        mvc.perform(borrarCuenta(gema, "password123", ip))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mensaje").value("Tu cuenta y tus datos se han borrado. ¡Gracias por participar!"));

        // Su jersey sale del concurso...
        MvcResult lista = mvc.perform(get("/api/jerseys").header("Authorization", "Bearer " + ines)).andReturn();
        List<Number> enConcurso = JsonPath.read(lista.getResponse().getContentAsString(), "$[*].id");
        assertThat(enConcurso).extracting(Number::longValue).doesNotContain(jerseyGema).contains(jerseyHugo);
        // ...y a quienes lo habían votado les llega un correo: ese voto ya no cuenta
        verify(correo).enviarVotoAnulado(eq("ines@test.com"), eq("Ines"), eq(1),
                argThat((String motivo) -> motivo.contains("retirado")));
        verify(correo).enviarVotoAnulado(eq("hugo@test.com"), eq("Hugo"), eq(1),
                argThat((String motivo) -> motivo.contains("retirado")));

        // ----- Ines vuelve a votar: su voto a Gema ya no cuenta -----
        mvc.perform(get("/api/votos/pendientes").header("Authorization", "Bearer " + ines))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.puntos", contains(1)));
        // En "mis votos" ve que se lo han anulado
        mvc.perform(get("/api/votos/mios").header("Authorization", "Bearer " + ines))
                .andExpect(jsonPath("$[?(@.anulado == true)].jerseyId", contains((int) jerseyGema)))
                .andExpect(jsonPath("$[?(@.anulado == false)]").isEmpty());
        // Vota a Kike
        mvc.perform(post("/api/votos").with(desdeIp(ip)).header("Authorization", "Bearer " + ines)
                        .contentType(MediaType.APPLICATION_JSON).content(papeletaDePendientes(ines, jerseyKike)))
                .andExpect(status().isCreated());
        MvcResult votosDeInes = mvc.perform(get("/api/admin/votos").header("Authorization", "Bearer " + admin))
                .andReturn();
        List<Integer> puntosAKike = JsonPath.read(votosDeInes.getResponse().getContentAsString(),
                "$[?(@.votanteEmail == 'ines@test.com' && @.jerseyId == " + jerseyKike + " && @.anulado == false)].puntos");
        assertThat(puntosAKike).containsExactly(1);
        // Ya no le queda nada por repartir
        mvc.perform(get("/api/votos/pendientes").header("Authorization", "Bearer " + ines))
                .andExpect(jsonPath("$.puntos").isEmpty());
        mvc.perform(post("/api/votos").with(desdeIp(ip)).header("Authorization", "Bearer " + ines)
                        .contentType(MediaType.APPLICATION_JSON).content(votos(Map.of(jerseyKike, 1))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("YA_HAS_VOTADO"));

        // Sus votos desaparecen, como si no hubiera votado
        MvcResult despues = mvc.perform(get("/api/admin/votos").header("Authorization", "Bearer " + admin)).andReturn();
        List<Number> votantes = JsonPath.read(despues.getResponse().getContentAsString(), "$[*].votanteId");
        assertThat(votantes).extracting(Number::longValue).doesNotContain(idGema);

        // No queda ni su email ni su nombre; la sesión que tenía ya no vale
        mvc.perform(get("/api/admin/usuarios").param("buscar", "gema").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/admin/usuarios").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$[?(@.id == " + idGema + ")].nombre").value("Cuenta borrada"));
        mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + gema))
                .andExpect(status().isUnauthorized());
        // El admin ya no puede tocar esa cuenta
        mvc.perform(patch("/api/admin/usuarios/" + idGema + "/activo").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"activo\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("CUENTA_BORRADA"));

        // Limpieza: Hugo e Ines también se dan de baja, para que sus votos y el jersey de Hugo
        // no cuenten en los demás tests
        mvc.perform(borrarCuenta(hugo, "password123", ip)).andExpect(status().isOk());
        mvc.perform(borrarCuenta(ines, "password123", ip)).andExpect(status().isOk());
        mvc.perform(borrarCuenta(javi, "password123", ip)).andExpect(status().isOk());
        mvc.perform(borrarCuenta(kike, "password123", ip)).andExpect(status().isOk());

        // Con el mismo email se puede volver a crear una cuenta (sus datos ya no están)
        mvc.perform(post("/api/auth/registro").with(desdeIp(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro("gema@test.com", "Gema")))
                .andExpect(status().isCreated());
    }

    @Test
    void empateEnElPopularLoDecideElJuradoYLoMarcaElAdmin() throws Exception {
        // Usuarios propios de este test, desde otra IP para no mezclarse con los demás tests
        String ip = "192.0.2.70";
        String admin = login("admin@test.local", "admin12345", ip);
        Instant ahora = Instant.now();
        cambiarFechas(admin, ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS),
                ahora.plus(4, ChronoUnit.HOURS), ahora.plus(5, ChronoUnit.HOURS));
        String lola = registrarVerificarYEntrarDesde(ip, "lola@test.com", "Lola");
        String mario = registrarVerificarYEntrarDesde(ip, "mario@test.com", "Mario");
        String nora = registrarVerificarYEntrarDesde(ip, "nora@test.com", "Nora");
        String oscar = registrarVerificarYEntrarDesde(ip, "oscar@test.com", "Oscar");
        long jerseyLola = subirJersey(lola);
        long jerseyMario = subirJersey(mario);
        long jerseyNora = subirJersey(nora);

        // ----- Votación: Lola y Mario empatan a 2 votos; Nora, 0 -----
        cambiarFechas(admin, ahora.minus(3, ChronoUnit.HOURS), ahora.minus(2, ChronoUnit.HOURS),
                ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS));
        votarEnEsteOrden(lola, ip, jerseyMario);
        votarEnEsteOrden(nora, ip, jerseyMario);
        votarEnEsteOrden(mario, ip, jerseyLola);
        votarEnEsteOrden(oscar, ip, jerseyLola);

        // ----- Decisión del jurado -----
        cambiarFechas(admin, ahora.minus(4, ChronoUnit.HOURS), ahora.minus(3, ChronoUnit.HOURS),
                ahora.minus(2, ChronoUnit.HOURS), ahora.minus(1, ChronoUnit.HOURS),
                ahora.plus(1, ChronoUnit.HOURS), ahora.plus(2, ChronoUnit.HOURS));

        // Con empate en cabeza no hay ganador popular hasta que lo decida el jurado
        MvcResult ranking = mvc.perform(get("/api/ranking").header("Authorization", "Bearer " + admin)).andReturn();
        List<Number> conDosVotos = JsonPath.read(ranking.getResponse().getContentAsString(), "$[?(@.puntos == 2)].jerseyId");
        assertThat(conDosVotos).extracting(Number::longValue).containsExactlyInAnyOrder(jerseyLola, jerseyMario);
        mvc.perform(get("/api/admin/resultados").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.premios[0].categoria").value("POPULAR"))
                .andExpect(jsonPath("$.premios[0].ganador").value(nullValue()));

        // Un usuario normal no puede marcarlo
        mvc.perform(elegirGanador(lola, "POPULAR", jerseyMario)).andExpect(status().isForbidden());
        // Solo se puede elegir entre los empatados
        mvc.perform(elegirGanador(admin, "POPULAR", jerseyNora))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.codigo").value("NO_ESTA_EMPATADO"));

        // El jurado decide en persona (no tiene cuenta) y el admin lo marca
        mvc.perform(elegirGanador(admin, "POPULAR", jerseyMario))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoria").value("POPULAR"))
                .andExpect(jsonPath("$.ganador.id").value(jerseyMario));
        mvc.perform(get("/api/admin/resultados").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.premios[0].ganador.jerseyId").value(jerseyMario))
                .andExpect(jsonPath("$.premios[0].ganador.autor").value("Mario"));
        // El admin también marca las categorías del jurado. Mario ya tiene premio; Lola no
        mvc.perform(elegirGanador(admin, "NAVIDENO", jerseyMario))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.codigo").value("YA_TIENE_PREMIO"));
        // (puede haber jerseys de otros tests: se mira solo que Mario ya no sale y Lola sí)
        mvc.perform(get("/api/jurado/jerseys").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + jerseyMario + ")]").isEmpty())
                .andExpect(jsonPath("$[?(@.id == " + jerseyLola + ")]").isNotEmpty());

        // Cambian de opinión: se quita y vuelve a no haber ganador popular
        mvc.perform(delete("/api/jurado/ganadores/POPULAR").header("Authorization", "Bearer " + admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/admin/resultados").header("Authorization", "Bearer " + admin))
                .andExpect(jsonPath("$.premios[0].ganador").value(nullValue()));

        // Limpieza: se dan de baja para que sus jerseys y votos no cuenten en los demás tests.
        // En plena votación, porque después los jerseys se quedan (los premios ya están decididos).
        cambiarFechas(admin, ahora.minus(3, ChronoUnit.HOURS), ahora.minus(2, ChronoUnit.HOURS),
                ahora.minus(1, ChronoUnit.HOURS), ahora.plus(1, ChronoUnit.HOURS),
                ahora.plus(2, ChronoUnit.HOURS), ahora.plus(3, ChronoUnit.HOURS));
        for (String token : List.of(lola, mario, nora, oscar)) {
            mvc.perform(borrarCuenta(token, "password123", ip)).andExpect(status().isOk());
        }
    }

    @Test
    void swaggerPublicaElContratoDeLaApi() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/auth/login']").exists())
                .andExpect(jsonPath("$.paths['/api/votos']").exists());
    }

    // ===================== Ayudantes =====================

    private static MockHttpServletRequestBuilder borrarCuenta(String token, String password) {
        return borrarCuenta(token, password, "127.0.0.1");
    }

    private static MockHttpServletRequestBuilder borrarCuenta(String token, String password, String ip) {
        return post("/api/cuenta/borrar").with(desdeIp(ip)).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"%s\"}".formatted(password));
    }

    private static MockHttpServletRequestBuilder cambiarPassword(String token, String ip, String actual, String nueva) {
        return post("/api/cuenta/cambiar-password").with(desdeIp(ip)).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"passwordActual\":\"%s\",\"passwordNueva\":\"%s\"}".formatted(actual, nueva));
    }

    /** ¿La lista de destinatarios de un aviso incluye estos emails? */
    private static ArgumentMatcher<List<Destinatario>> incluye(String... emails) {
        return lista -> lista.stream().map(Destinatario::email).toList().containsAll(List.of(emails));
    }

    /**
     * Vota al primer jersey indicado (un voto por persona). Si no se indica ninguno, al primer
     * jersey ajeno del concurso (depende de cuántos hayan dejado los demás tests).
     */
    private void votarEnEsteOrden(String token, String ip, long... preferidos) throws Exception {
        MvcResult r = mvc.perform(get("/api/jerseys").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        List<Number> ajenos = JsonPath.read(r.getResponse().getContentAsString(), "$[?(@.esPropio == false)].id");
        List<Long> orden = new ArrayList<>();
        for (long p : preferidos) {
            orden.add(p);
        }
        ajenos.stream().map(Number::longValue).filter(id -> !orden.contains(id)).forEach(orden::add);
        Map<Long, Integer> papeleta = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(VotoService.MAX_VOTOS, ajenos.size()); i++) {
            papeleta.put(orden.get(i), VotoService.MAX_VOTOS - i);
        }
        mvc.perform(post("/api/votos").with(desdeIp(ip)).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(votos(papeleta)))
                .andExpect(status().isCreated());
    }

    /**
     * Papeleta con los puntos que le quedan por repartir (GET /api/votos/pendientes): el más alto a
     * "primero" y el resto a otros jerseys que aún no haya votado (depende de lo que dejen los demás tests).
     */
    private String papeletaDePendientes(String token, long primero) throws Exception {
        String auth = "Bearer " + token;
        List<Integer> pendientes = JsonPath.read(mvc.perform(get("/api/votos/pendientes").header("Authorization", auth))
                .andReturn().getResponse().getContentAsString(), "$.puntos");
        List<Number> votados = JsonPath.read(mvc.perform(get("/api/votos/mios").header("Authorization", auth))
                .andReturn().getResponse().getContentAsString(), "$[*].jerseyId");
        List<Number> ajenos = JsonPath.read(mvc.perform(get("/api/jerseys").header("Authorization", auth))
                .andReturn().getResponse().getContentAsString(), "$[?(@.esPropio == false)].id");
        List<Long> orden = new ArrayList<>(List.of(primero));
        ajenos.stream().map(Number::longValue)
                .filter(id -> id != primero && votados.stream().noneMatch(v -> v.longValue() == id))
                .forEach(orden::add);
        Map<Long, Integer> papeleta = new LinkedHashMap<>();
        for (int i = 0; i < pendientes.size(); i++) {
            papeleta.put(orden.get(i), pendientes.get(i));
        }
        return votos(papeleta);
    }

    private String registrarVerificarYEntrarDesde(String ip, String email, String nombre) throws Exception {
        mvc.perform(post("/api/auth/registro").with(desdeIp(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro(email, nombre)))
                .andExpect(status().isCreated());
        String token = tokens.findFirstByUsuarioEmailOrderByIdDesc(email).orElseThrow().getToken();
        mvc.perform(get("/api/auth/verificar").param("token", token)).andExpect(status().isFound());
        return login(email, "password123", ip);
    }

    private static MockHttpServletRequestBuilder restablecer(String token, String password) {
        return post("/api/auth/restablecer-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"password\":\"%s\"}".formatted(token, password));
    }

    /** El token que va al final del enlace del correo (…?token=XXXX). */
    private static String tokenDelEnlace(String enlace) {
        return enlace.substring(enlace.indexOf("token=") + "token=".length());
    }

    /** Simula que la petición llega desde otra IP. */
    private static RequestPostProcessor desdeIp(String ip) {
        return peticion -> {
            peticion.setRemoteAddr(ip);
            return peticion;
        };
    }

    private String cuerpoRegistro(String email, String nombre) {
        return """
                {"email":"%s","nombre":"%s","password":"password123",
                 "aceptaPrivacidad":true,"aceptaConsentimiento":true,"mayorDe18":true}""".formatted(email, nombre);
    }

    /** El id del usuario dueño de un token. */
    private long idDe(String token) throws Exception {
        MvcResult r = mvc.perform(get("/api/auth/yo").header("Authorization", "Bearer " + token)).andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    /** PUT /api/jurado/ganadores/{categoria} con {"jerseyId": ...} */
    private static MockHttpServletRequestBuilder elegirGanador(String token, String categoria, long jerseyId) {
        return put("/api/jurado/ganadores/" + categoria).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"jerseyId\":" + jerseyId + "}");
    }

    private void registrar(String email, String nombre) throws Exception {
        mvc.perform(post("/api/auth/registro").contentType(MediaType.APPLICATION_JSON)
                        .content(cuerpoRegistro(email, nombre)))
                .andExpect(status().isCreated());
    }

    private String registrarVerificarYEntrar(String email, String nombre) throws Exception {
        registrar(email, nombre);
        // En un caso real el token llega por correo; aquí lo leemos de la base de datos
        String token = tokens.findFirstByUsuarioEmailOrderByIdDesc(email).orElseThrow().getToken();
        mvc.perform(get("/api/auth/verificar").param("token", token))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "http://localhost:8080/verificacion.html?resultado=ok"));
        return login(email, "password123");
    }

    private String login(String email, String password) throws Exception {
        return login(email, password, "127.0.0.1");
    }

    /** Desde otra IP, para no gastar los intentos de login de 127.0.0.1 (límite de 30 por hora en los tests). */
    private String login(String email, String password, String ip) throws Exception {
        MvcResult r = mvc.perform(post("/api/auth/login").with(desdeIp(ip)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.token");
    }

    private void cambiarFechas(String admin, Instant inicioSubida, Instant finSubida, Instant inicioVotacion,
                               Instant finVotacion, Instant finJurado, Instant publicacionResultados) throws Exception {
        mvc.perform(put("/api/admin/configuracion").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(cuerpoFechas(inicioSubida, finSubida,
                                inicioVotacion, finVotacion, finJurado, publicacionResultados)))
                .andExpect(status().isOk());
    }

    private static String cuerpoFechas(Instant inicioSubida, Instant finSubida, Instant inicioVotacion,
                                       Instant finVotacion, Instant finJurado, Instant publicacionResultados) {
        return """
                {"inicioSubida":"%s","finSubida":"%s","inicioVotacion":"%s","finVotacion":"%s",
                 "finJurado":"%s","publicacionResultados":"%s"}"""
                .formatted(inicioSubida, finSubida, inicioVotacion, finVotacion, finJurado, publicacionResultados);
    }

    private long subirJersey(String token) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/jerseys").file(fotoPng()).header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.estado").value("APROBADO"))
                .andReturn();
        return ((Number) JsonPath.read(r.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private String votos(Map<Long, Integer> puntosPorJersey) {
        StringBuilder sb = new StringBuilder("{\"votos\":[");
        puntosPorJersey.forEach((jersey, puntos) ->
                sb.append("{\"jerseyId\":").append(jersey).append(",\"puntos\":").append(puntos).append("},"));
        sb.setLength(sb.length() - 1);
        return sb.append("]}").toString();
    }

    /** Foto de delante (campo "foto"). */
    private static MockMultipartFile fotoPng() throws IOException {
        return fotoPng("foto");
    }

    /** Genera en memoria una imagen PNG de 400x300 con transparencia, en el campo del formulario indicado. */
    private static MockMultipartFile fotoPng(String campo) throws IOException {
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(50, 50, 300, 200);
        g.dispose();
        ByteArrayOutputStream salida = new ByteArrayOutputStream();
        ImageIO.write(img, "png", salida);
        return new MockMultipartFile(campo, "jersey.png", "image/png", salida.toByteArray());
    }

    /** Cuántas fotos hay guardadas en la carpeta de los tests (app.imagenes.directorio-local). */
    private static long archivosSubidos() throws IOException {
        Path carpeta = Path.of("target", "imagenes-test");
        if (!Files.exists(carpeta)) {
            return 0;
        }
        try (var archivos = Files.list(carpeta)) {
            return archivos.count();
        }
    }
}
