package com.jerseys.backend.jersey;

import com.jerseys.backend.jersey.JerseyDtos.JerseyVotableResponse;
import com.jerseys.backend.jersey.JerseyDtos.MiJerseyResponse;
import com.jerseys.backend.jersey.JerseyDtos.MisJerseysResponse;
import com.jerseys.backend.seguridad.UsuarioActual;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/jerseys")
@Tag(name = "Jerseys", description = "Subir tu jersey (uno por persona) y ver los del concurso")
public class JerseyController {

    private final JerseyService jerseyService;

    public JerseyController(JerseyService jerseyService) {
        this.jerseyService = jerseyService;
    }

    /**
     * Subida de archivos: el front envía un formulario "multipart/form-data" con el campo "foto"
     * (delante, obligatoria) y, si quiere, "fotoTrasera" (detrás, opcional).
     * En JS:  const fd = new FormData();
     *         fd.append("foto", inputDelante.files[0]);
     *         if (inputDetras.files[0]) fd.append("fotoTrasera", inputDetras.files[0]);
     *         fetch("/api/jerseys", { method: "POST", headers: { Authorization: "Bearer " + token }, body: fd })
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Sube un jersey: 'foto' (delante, obligatoria) y 'fotoTrasera' (detrás, opcional). "
            + "Solo en fase SUBIDA, un jersey por persona; si el admin te lo elimina, puedes subir otro")
    public MiJerseyResponse subir(@AuthenticationPrincipal UsuarioActual yo,
                                  @RequestPart("foto") MultipartFile foto,
                                  @RequestPart(value = "fotoTrasera", required = false) MultipartFile fotoTrasera) {
        return jerseyService.subir(yo.id(), foto, fotoTrasera);
    }

    @GetMapping("/mios")
    @Operation(summary = "Tus jerseys, el más reciente primero: el activo (como mucho uno) y los que te haya "
            + "eliminado el admin, con el motivo. Lista vacía si no has subido ninguno")
    public MisJerseysResponse mios(@AuthenticationPrincipal UsuarioActual yo) {
        return jerseyService.misJerseys(yo.id());
    }

    @GetMapping
    @Operation(summary = "Galería: los jerseys del concurso desde la fase VOTACION. PÚBLICA (sin sesión también). "
            + "Anónimos (solo nº y fotos); con sesión, 'esPropio' marca el tuyo")
    public List<JerseyVotableResponse> listar(@AuthenticationPrincipal UsuarioActual yo) {
        return jerseyService.listarParaVotar(yo == null ? null : yo.id());
    }
}
