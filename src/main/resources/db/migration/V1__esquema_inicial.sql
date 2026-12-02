-- =====================================================================
-- V1: esquema de la base de datos (MySQL 8).
--
-- Hasta diciembre de 2026 el backend usaba PostgreSQL, con 13 migraciones (V1-V13,
-- están en el historial de Git). Al pasar a MySQL la base de datos empieza vacía, así que
-- se juntaron en esta: las tablas son las mismas que dejaba la V13.
--
-- REGLA DE ORO DE FLYWAY: un script que ya se ha ejecutado NO se modifica
-- nunca. Si necesitas cambiar algo, crea V2__descripcion.sql, V3__..., etc.
-- Flyway guarda en la tabla "flyway_schema_history" qué scripts ha aplicado.
--
-- Diferencias con PostgreSQL que hay que tener en cuenta al escribir migraciones:
--  * Las claves ajenas van SIEMPRE como "FOREIGN KEY (...) REFERENCES ...". MySQL acepta
--    "usuario_id BIGINT REFERENCES usuarios (id)" en la columna, pero lo IGNORA sin avisar.
--  * Las fechas son DATETIME(6) y se guardan SIEMPRE en UTC (lo hace Hibernate: ver
--    hibernate.jdbc.time_zone en application.properties). Las pone siempre el backend.
--  * No hay índices "parciales" (con WHERE). Ver la tabla votos.
--  * Los textos que se comparan tal cual (emails, tokens, nombres de archivo) usan
--    COLLATE utf8mb4_bin. Con la de por defecto, MySQL da por iguales "Ana" y "ana",
--    o "jose" y "josé".
-- =====================================================================

-- ---------------------------------------------------------------------
-- Usuarios
-- ---------------------------------------------------------------------
CREATE TABLE usuarios (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    email                   VARCHAR(254) COLLATE utf8mb4_bin NOT NULL,
    -- Email "limpio" (minúsculas, sin +alias, sin puntos en Gmail) para evitar cuentas duplicadas
    email_normalizado       VARCHAR(254) COLLATE utf8mb4_bin NOT NULL,
    nombre                  VARCHAR(60)  NOT NULL,
    -- Nunca se guarda la contraseña, solo su hash bcrypt
    password_hash           VARCHAR(100) NOT NULL,
    -- USUARIO: participa. ADMIN: la cuenta de administración (marca también lo que decide el jurado)
    rol                     VARCHAR(20)  NOT NULL DEFAULT 'USUARIO',
    verificado              BOOLEAN      NOT NULL DEFAULT FALSE,
    activo                  BOOLEAN      NOT NULL DEFAULT TRUE,
    fecha_registro          DATETIME(6)  NOT NULL,
    ip_registro_hash        VARCHAR(64),
    -- Prueba del consentimiento (protección de datos)
    privacidad_aceptada_en  DATETIME(6)  NOT NULL,
    privacidad_version      VARCHAR(20)  NOT NULL,
    consentimiento_en       DATETIME(6)  NOT NULL,
    mayor_18_confirmado     BOOLEAN      NOT NULL DEFAULT FALSE,
    -- Va dentro de cada JWT: al cambiar la contraseña se suma 1 y se cierran todas las sesiones
    version_sesion          INT          NOT NULL DEFAULT 0,
    -- NULL = cuenta normal. Si no, cuándo la borró su dueño: la fila se queda (los votos y
    -- jerseys apuntan a ella), pero sin datos personales
    borrada_en              DATETIME(6),
    -- Id de la cuenta de Google ("sub"), si se registró o entró con Google
    google_sub              VARCHAR(255) COLLATE utf8mb4_bin,
    CONSTRAINT pk_usuarios PRIMARY KEY (id),
    CONSTRAINT un_usuarios_email UNIQUE (email),
    CONSTRAINT un_usuarios_email_normalizado UNIQUE (email_normalizado),
    CONSTRAINT un_usuarios_google_sub UNIQUE (google_sub),
    CONSTRAINT usuarios_rol_check CHECK (rol IN ('USUARIO', 'ADMIN'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------
-- Enlaces de un solo uso: verificar el email y recuperar la contraseña.
-- De los de RECUPERAR_PASSWORD no se guarda el token, sino su HMAC.
-- ---------------------------------------------------------------------
CREATE TABLE tokens_verificacion (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    usuario_id  BIGINT       NOT NULL,
    token       VARCHAR(64)  COLLATE utf8mb4_bin NOT NULL,
    tipo        VARCHAR(30)  NOT NULL,
    expira      DATETIME(6)  NOT NULL,
    usado       BOOLEAN      NOT NULL DEFAULT FALSE,
    CONSTRAINT pk_tokens_verificacion PRIMARY KEY (id),
    CONSTRAINT un_tokens_verificacion_token UNIQUE (token),
    CONSTRAINT fk_tokens_usuario FOREIGN KEY (usuario_id) REFERENCES usuarios (id) ON DELETE CASCADE,
    CONSTRAINT tokens_verificacion_tipo_check CHECK (tipo IN ('VERIFICACION_EMAIL', 'RECUPERAR_PASSWORD'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------
-- Jerseys (como mucho 3 activos por usuario: lo comprueba JerseyService)
-- ---------------------------------------------------------------------
CREATE TABLE jerseys (
    id                     BIGINT       NOT NULL AUTO_INCREMENT,
    usuario_id             BIGINT       NOT NULL,
    -- Nombre del archivo de cada foto (un UUID, nunca el nombre original). La trasera es opcional.
    imagen_nombre          VARCHAR(100) COLLATE utf8mb4_bin NOT NULL,
    imagen_trasera_nombre  VARCHAR(100) COLLATE utf8mb4_bin,
    estado                 VARCHAR(20)  NOT NULL DEFAULT 'APROBADO',
    motivo_eliminacion     VARCHAR(500),
    eliminado_por          BIGINT,
    fecha_subida           DATETIME(6)  NOT NULL,
    fecha_eliminacion      DATETIME(6),
    CONSTRAINT pk_jerseys PRIMARY KEY (id),
    CONSTRAINT un_jerseys_imagen UNIQUE (imagen_nombre),
    CONSTRAINT un_jerseys_imagen_trasera UNIQUE (imagen_trasera_nombre),
    CONSTRAINT fk_jerseys_usuario FOREIGN KEY (usuario_id) REFERENCES usuarios (id),
    CONSTRAINT fk_jerseys_eliminado_por FOREIGN KEY (eliminado_por) REFERENCES usuarios (id),
    CONSTRAINT jerseys_estado_check CHECK (estado IN ('APROBADO', 'ELIMINADO'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE INDEX idx_jerseys_estado ON jerseys (estado);

-- ---------------------------------------------------------------------
-- Votos del voto popular: un voto por persona (puntos siempre 1).
-- Los anulados se quedan en la tabla (el admin los sigue viendo), pero NO cuentan para
-- las reglas: si te anulan el voto, puedes votar a otro jersey.
-- ---------------------------------------------------------------------
CREATE TABLE votos (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    usuario_id   BIGINT       NOT NULL,
    jersey_id    BIGINT       NOT NULL,
    puntos       INT          NOT NULL,
    fecha        DATETIME(6)  NOT NULL,
    ip_hash      VARCHAR(64),
    user_agent   VARCHAR(300),
    anulado      BOOLEAN      NOT NULL DEFAULT FALSE,
    anulado_por  BIGINT,
    -- MySQL no tiene índices únicos "parciales" (los de PostgreSQL con WHERE anulado = FALSE).
    -- Truco: esta columna la calcula MySQL y vale el usuario si el voto cuenta, o NULL si está
    -- anulado. Un índice único deja repetir NULL, así que los votos anulados no chocan.
    -- (La rellena MySQL sola: el backend no la conoce ni la escribe.)
    votante_si_valido BIGINT AS (CASE WHEN anulado THEN NULL ELSE usuario_id END) STORED,
    CONSTRAINT pk_votos PRIMARY KEY (id),
    CONSTRAINT fk_votos_usuario FOREIGN KEY (usuario_id) REFERENCES usuarios (id),
    CONSTRAINT fk_votos_jersey FOREIGN KEY (jersey_id) REFERENCES jerseys (id),
    CONSTRAINT fk_votos_anulado_por FOREIGN KEY (anulado_por) REFERENCES usuarios (id),
    CONSTRAINT votos_puntos_check CHECK (puntos = 1),
    -- Un usuario no puede tener dos votos que cuenten al mismo jersey...
    CONSTRAINT un_voto_jersey UNIQUE (votante_si_valido, jersey_id),
    -- ...ni dos votos que cuenten con la misma puntuación (= un voto por persona)
    CONSTRAINT un_voto_puntos UNIQUE (votante_si_valido, puntos)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE INDEX idx_votos_jersey ON votos (jersey_id);

-- ---------------------------------------------------------------------
-- Configuración del concurso: UNA sola fila (id = 1) con las fechas de las fases
-- y cuándo se mandó cada aviso por correo (NULL = todavía no).
-- ---------------------------------------------------------------------
CREATE TABLE configuracion (
    id                              INT          NOT NULL,
    inicio_subida                   DATETIME(6),
    fin_subida                      DATETIME(6),
    inicio_votacion                 DATETIME(6),
    fin_votacion                    DATETIME(6),
    -- La decisión del jurado va de fin_votacion a fin_jurado
    fin_jurado                      DATETIME(6),
    publicacion_resultados          DATETIME(6),
    aviso_votacion_enviado_en       DATETIME(6),
    aviso_fin_votacion_enviado_en   DATETIME(6),
    aviso_resultados_enviado_en     DATETIME(6),
    CONSTRAINT pk_configuracion PRIMARY KEY (id),
    CONSTRAINT configuracion_una_fila CHECK (id = 1)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

INSERT INTO configuracion (id) VALUES (1);

-- ---------------------------------------------------------------------
-- Ganadores que decide el jurado (en persona; los marca el admin).
--   PRIMARY KEY (categoria) -> como mucho un ganador por categoría.
--   UNIQUE (jersey_id)      -> un jersey no puede ganar dos premios.
-- POPULAR solo aparece aquí si hubo empate en el voto popular y lo decidió el jurado.
-- ---------------------------------------------------------------------
CREATE TABLE ganadores_categoria (
    categoria    VARCHAR(20)  NOT NULL,
    jersey_id    BIGINT       NOT NULL,
    elegido_por  BIGINT       NOT NULL,
    fecha        DATETIME(6)  NOT NULL,
    CONSTRAINT pk_ganadores_categoria PRIMARY KEY (categoria),
    CONSTRAINT un_ganadores_jersey UNIQUE (jersey_id),
    CONSTRAINT fk_ganadores_jersey FOREIGN KEY (jersey_id) REFERENCES jerseys (id),
    CONSTRAINT fk_ganadores_elegido_por FOREIGN KEY (elegido_por) REFERENCES usuarios (id),
    CONSTRAINT ganadores_categoria_categoria_check
        CHECK (categoria IN ('POPULAR', 'NAVIDENO', 'ORIGINAL', 'EXTRAVAGANTE'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
