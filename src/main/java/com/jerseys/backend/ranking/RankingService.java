package com.jerseys.backend.ranking;

import com.jerseys.backend.jersey.EstadoJersey;
import com.jerseys.backend.jersey.Jersey;
import com.jerseys.backend.jersey.JerseyRepository;
import com.jerseys.backend.jersey.JerseyService;
import com.jerseys.backend.premio.Categoria;
import com.jerseys.backend.premio.GanadorCategoriaRepository;
import com.jerseys.backend.voto.Voto;
import com.jerseys.backend.voto.VotoRepository;
import com.jerseys.backend.voto.VotoService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Calcula el ranking del voto popular: suma de puntos de los votos válidos (no anulados).
 * Con un voto por persona, los puntos son el número de votos.
 * Empate en el PRIMER puesto: lo decide el jurado y el admin lo marca (ver ganadorPopular).
 * En la lista, los empatados salen por orden de subida (el que se subió antes, primero).
 *
 * Se calcula en Java porque es fácil de leer y, para un concurso de este tamaño,
 * rapidísimo. Con millones de votos convendría hacerlo en SQL (GROUP BY).
 */
@Service
public class RankingService {

    /** imagenTraseraUrl es null si el jersey no tiene foto de detrás. */
    public record PosicionRanking(int posicion, Long jerseyId, String imagenUrl, String imagenTraseraUrl,
                                  String autor, int puntos, int numeroVotos,
                                  Map<Integer, Integer> votosPorPuntuacion) {}

    private final VotoRepository votos;
    private final JerseyRepository jerseys;
    private final JerseyService jerseyService;
    private final GanadorCategoriaRepository ganadores;

    public RankingService(VotoRepository votos, JerseyRepository jerseys, JerseyService jerseyService,
                          GanadorCategoriaRepository ganadores) {
        this.votos = votos;
        this.jerseys = jerseys;
        this.jerseyService = jerseyService;
        this.ganadores = ganadores;
    }

    @Transactional(readOnly = true)
    public List<PosicionRanking> calcular() {
        // Votos válidos, agrupados por jersey
        Map<Long, List<Voto>> votosPorJersey = votos.findValidosParaRanking().stream()
                .collect(Collectors.groupingBy(v -> v.getJersey().getId()));

        // Partimos de TODOS los jerseys aprobados, para que salgan también los que tienen 0 votos
        List<Fila> filas = new ArrayList<>();
        for (Jersey j : jerseys.findByEstadoConUsuario(EstadoJersey.APROBADO)) {
            filas.add(new Fila(j, votosPorJersey.getOrDefault(j.getId(), List.of())));
        }

        Comparator<Fila> orden = Comparator.comparingInt(Fila::puntos).reversed();
        for (int p = VotoService.MAX_VOTOS; p >= 1; p--) {
            final int puntuacion = p;
            orden = orden.thenComparing(Comparator.comparingInt((Fila f) -> f.cuantosDe(puntuacion)).reversed());
        }
        orden = orden.thenComparing(f -> f.jersey().getId());
        filas.sort(orden);

        List<PosicionRanking> ranking = new ArrayList<>();
        for (int i = 0; i < filas.size(); i++) {
            Fila f = filas.get(i);
            ranking.add(new PosicionRanking(i + 1, f.jersey().getId(), jerseyService.url(f.jersey()),
                    jerseyService.urlTrasera(f.jersey()), f.jersey().getUsuario().getNombre(), f.puntos(),
                    f.votos().size(), f.desglose()));
        }
        return ranking;
    }

    /**
     * El ganador del voto popular: el jersey con más votos. Vacío si nadie ha recibido ningún voto
     * (no tiene sentido declarar ganador a un jersey con 0).
     * Si hay EMPATE en el primer puesto, lo decide el jurado en persona y el admin lo marca como
     * premio POPULAR (PUT /api/jurado/ganadores/POPULAR). Mientras no lo marque, también vacío.
     */
    @Transactional(readOnly = true)
    public Optional<PosicionRanking> ganadorPopular() {
        List<PosicionRanking> primeros = enCabeza();
        if (primeros.size() <= 1) {
            return primeros.stream().findFirst();
        }
        return ganadores.findById(Categoria.POPULAR)
                .map(g -> g.getJersey().getId())
                .flatMap(elegido -> primeros.stream().filter(p -> p.jerseyId().equals(elegido)).findFirst());
    }

    /**
     * Los jerseys que comparten el primer puesto (con al menos un voto).
     * Vacío = nadie tiene votos; uno = ganador claro; dos o más = empate que decide el jurado.
     */
    @Transactional(readOnly = true)
    public List<PosicionRanking> enCabeza() {
        List<PosicionRanking> ranking = calcular();
        if (ranking.isEmpty() || ranking.get(0).puntos() == 0) {
            return List.of();
        }
        int maximo = ranking.get(0).puntos();
        return ranking.stream().filter(p -> p.puntos() == maximo).toList();
    }

    private record Fila(Jersey jersey, List<Voto> votos) {
        int puntos() {
            return votos.stream().mapToInt(Voto::getPuntos).sum();
        }

        int cuantosDe(int puntuacion) {
            return (int) votos.stream().filter(v -> v.getPuntos() == puntuacion).count();
        }

        Map<Integer, Integer> desglose() {
            Map<Integer, Integer> mapa = new HashMap<>();
            for (int p = VotoService.MAX_VOTOS; p >= 1; p--) {
                mapa.put(p, cuantosDe(p));
            }
            return mapa;
        }
    }
}
