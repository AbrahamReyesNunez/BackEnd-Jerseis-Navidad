# Cómo usar Swagger para probar la API

**Swagger** es una página web que genera el propio backend con **todas las rutas de la API**: qué datos espera cada una, qué devuelve y qué errores puede dar. Además, deja **probarlas desde el navegador**, sin escribir código del front ni instalar Postman.

Se genera a partir del código, así que **siempre está al día**: si alguien cambia una ruta, Swagger cambia solo. Es el contrato entre el back y el front. Si Swagger y otro documento no coinciden, manda Swagger.

> Swagger solo funciona **en tu ordenador**. En el servidor real está apagado a propósito (`SWAGGER_ACTIVADO=false`), para que nadie de fuera vea la lista de la API. No intentéis abrirlo en el dominio del concurso: dará 404 y es lo correcto.

---

## 1. Lo que necesitas (solo la primera vez)

1. **Java 21 o superior.** Compruébalo en una terminal con `java -version`.
2. **El repositorio del backend** clonado en tu ordenador.
3. **Una base de datos MySQL 8 en tu ordenador.** Elige una opción:
   - **Con Docker** (lo más fácil): en la carpeta del backend, ejecuta
     ```powershell
     docker compose up -d
     ```
     y ya está. Para pararla: `docker compose down` (los datos no se pierden).
   - **Sin Docker:** instala **MySQL Community Server 8.4** desde dev.mysql.com (apunta la contraseña de `root`), abre **MySQL Workbench** y ejecuta:
     ```sql
     CREATE DATABASE jerseys CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
     CREATE USER 'jerseys'@'localhost' IDENTIFIED BY 'jerseys';
     GRANT ALL PRIVILEGES ON jerseys.* TO 'jerseys'@'localhost';
     ```

No hace falta instalar Maven: el proyecto trae `mvnw.cmd`, que lo descarga solo.

> **Tranquilos con los datos:** en vuestro ordenador el backend usa **vuestra base de datos local**, no la del concurso. Podéis crear usuarios, votar y borrar lo que queráis: no tocáis nada del concurso real.

---

## 2. Arrancar el backend con Swagger encendido

En una terminal (PowerShell), dentro de la carpeta del backend:

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

- Las comillas de `"-Dspring-boot.run.profiles=dev"` son necesarias en PowerShell.
- El perfil **`dev`** es el que enciende Swagger. Sin él, Swagger está apagado y el backend ni arranca (le faltan las claves).
- La primera vez tarda un rato porque descarga las dependencias.

Cuando en la consola aparezca `Started JerseysBackendApplication`, ya está funcionando. **No cierres esa terminal**: si la cierras, el backend se apaga. Para pararlo, pulsa `Ctrl + C` en ella.

---

## 3. Abrir Swagger

Abre en el navegador:

**http://localhost:8080/swagger-ui.html**

Verás las rutas agrupadas por secciones:

| Sección | Qué hay | Quién puede usarlo |
| --- | --- | --- |
| Autenticación | Registro, verificar el correo, login, recuperar la contraseña, `/yo` | Todos (`/yo` necesita sesión) |
| Fase | En qué fase está el concurso | Todos |
| Jerseys | Subir tu jersey, ver los tuyos, ver los del concurso | Con sesión iniciada |
| Votos | Votar y ver tus votos | Con sesión iniciada |
| Mi cuenta | Cambiar la contraseña, borrar la cuenta | Con sesión iniciada |
| Jurado | Elegir los ganadores de las 4 categorías | Solo `JURADO` |
| Ranking | Clasificación con puntos | Solo `ADMIN` |
| Resultados | Los ganadores publicados | Todos, pero solo en la fase `RESULTADOS` |
| Admin | Usuarios, jerseys, votos, fechas del concurso | Solo `ADMIN` |

Al pulsar una ruta se despliega y enseña:

- **Parameters:** los datos que van en la ruta o en la URL (por ejemplo, el `{id}`).
- **Request body:** el JSON que hay que enviar, con un ejemplo.
- **Responses:** lo que devuelve si va bien y los códigos de error posibles.

Al final de la página, en **Schemas**, están todos los JSON de la API con sus campos.

> Si usáis Postman o queréis generar código, el mismo contrato en JSON está en **http://localhost:8080/v3/api-docs**. En Postman: *Import* → pegáis esa URL.

---

## 4. Probar tu primera ruta

Empieza por una pública, que no necesita sesión:

1. Despliega **`GET /api/fase`**.
2. Pulsa **Try it out** (a la derecha).
3. Pulsa **Execute**.

Debajo aparecen:

- **Curl:** la petición equivalente por si quieres repetirla desde la terminal.
- **Request URL:** la dirección a la que se ha llamado.
- **Server response:** el **código** (200, 400, 403…) y el **JSON** que ha devuelto el backend. Esto es exactamente lo que recibirá vuestro `fetch` en el front.

Si algo falla, el backend siempre responde con el mismo formato de error:

```json
{ "codigo": "FASE_INCORRECTA", "mensaje": "…", "campos": null }
```

El `mensaje` está pensado para enseñárselo al usuario tal cual. Si el fallo es de un formulario, `campos` dice qué casilla está mal.

---

## 5. Iniciar sesión y usar el botón Authorize

Casi todas las rutas necesitan saber **quién eres**. Eso se hace con un **token** (JWT) que te da el login.

En desarrollo ya existe un administrador:

- Email: `admin@jerseys.local`
- Contraseña: `admin12345`

Pasos:

1. Despliega **`POST /api/auth/login`** → **Try it out**, escribe en el cuerpo:
   ```json
   { "email": "admin@jerseys.local", "password": "admin12345" }
   ```
   y pulsa **Execute**.
2. En la respuesta, copia el valor de **`token`** (el texto largo que empieza por `eyJ…`), **sin las comillas**.
3. Sube arriba del todo y pulsa el botón **Authorize** 🔓.
4. Pega el token en la casilla y pulsa **Authorize** y luego **Close**.

Ahora los candados de las rutas salen **cerrados** 🔒: Swagger enviará el token en cada petición que hagas.

⚠️ Errores típicos:

- **No escribas `Bearer` delante del token.** Swagger ya lo añade solo. Si lo escribes, se enviará `Bearer Bearer eyJ…` y te dará **401**.
- **Si recargas la página, se pierde el token.** Vuelve a pegarlo con Authorize.
- El token **caduca a las 12 horas**, y también deja de valer si cambias la contraseña de ese usuario. Si de repente todo da **401**, haz login otra vez.
- **401** = no has iniciado sesión (falta el token o no vale). **403** = sí has iniciado sesión, pero tu rol no puede hacer eso, o no es la fase correcta.

Para **cambiar de usuario**: Authorize → **Logout**, haz login con el otro usuario y pega el nuevo token.

---

## 6. Crearte un usuario normal

El admin no puede hacerlo todo (por ejemplo, el jurado es otro rol). Para probar como un participante:

1. **`POST /api/auth/registro`** con, por ejemplo:
   ```json
   {
     "email": "ana@prueba.com",
     "nombre": "Ana",
     "password": "contraseña123",
     "aceptaPrivacidad": true,
     "aceptaConsentimiento": true,
     "mayorDe18": true
   }
   ```
   En tu ordenador el CAPTCHA está desactivado, así que no hace falta `captchaToken`.
2. **El correo de verificación no se envía:** aparece escrito en la **consola donde arrancaste el backend**. Busca el enlace (`…/api/auth/verificar?token=…`), cópialo y ábrelo en el navegador. Te llevará a `/verificacion.html`, que puede dar 404 si el front aún no la tiene, pero **la cuenta ya queda activada**.
3. Haz login con ese usuario (`POST /api/auth/login`) y pega su token en **Authorize**.

Si intentas entrar sin haber abierto el enlace, el login responde **403 `CUENTA_NO_VERIFICADA`**.

---

## 7. Cambiar la fase del concurso (para poder probarlo todo)

Muchas rutas solo funcionan en una fase concreta: subir un jersey solo en `SUBIDA`, votar solo en `VOTACION`… Si no es la fase correcta, responden **403 `FASE_INCORRECTA`**.

Como estáis en vuestro ordenador, podéis **mover las fechas** para estar en la fase que queráis. Con el token del **admin**:

1. **`GET /api/fase`** para ver la fase actual.
2. **`PUT /api/admin/configuracion`** con las 6 fechas. Van en **UTC** (la `Z` del final; en invierno, España va una hora por delante). Tienen que ir **en orden**, o dará 400 `FECHAS_INCORRECTAS`.

Ejemplo para estar en **`SUBIDA`**: pon `inicioSubida` en el pasado y el resto en el futuro (cambia los días según la fecha de hoy):

```json
{
  "inicioSubida":          "2026-11-01T11:00:00Z",
  "finSubida":             "2027-01-10T11:00:00Z",
  "inicioVotacion":        "2027-01-10T11:00:00Z",
  "finVotacion":           "2027-01-13T11:00:00Z",
  "finJurado":             "2027-01-14T11:00:00Z",
  "publicacionResultados": "2027-01-16T11:00:00Z"
}
```

Para pasar a **`VOTACION`**, vuelve a llamar con `finSubida` e `inicioVotacion` en el pasado, y así con el resto. La fase en la que estás depende de qué fechas ya han pasado:

| Fase | Cuándo |
| --- | --- |
| `PREPARACION` | Todavía no ha llegado `inicioSubida` |
| `SUBIDA` | Entre `inicioSubida` y `finSubida` |
| `VOTACION` | Entre `inicioVotacion` y `finVotacion` |
| `DECISION_JURADO` | Entre `finVotacion` y `finJurado` |
| `ESPERA_RESULTADOS` | Entre `finJurado` y `publicacionResultados` |
| `RESULTADOS` | Desde `publicacionResultados` |

---

## 8. Recetas para las rutas más usadas

### Subir un jersey (con foto)

En fase `SUBIDA` y con el token de un usuario:

1. **`POST /api/jerseys`** → **Try it out**.
2. En **`foto`** pulsa **Seleccionar archivo** y elige una imagen (la de delante, obligatoria).
3. En **`fotoTrasera`** puedes elegir otra (opcional). Si no la quieres mandar, déjala sin archivo.
4. **Execute**. Si va bien, responde **201** con la `imagenUrl`. Esa URL se puede abrir en el navegador para ver la foto.

Comprueba tu jersey con **`GET /api/jerseys/mios`**.

### Votar

En fase `VOTACION`:

1. **`GET /api/jerseys`** te da los jerseys que se pueden votar (`esPropio: true` es el tuyo, que no puedes votar).
2. **`GET /api/votos/pendientes`** te dice qué puntos tienes que repartir: normalmente `[3, 2, 1]`. Si hay menos jerseys de otras personas, te tocan menos puntos. Para probarlo bien, crea al menos 3 usuarios más y sube un jersey con cada uno.
3. **`POST /api/votos`** con todos esos votos de golpe, a jerseys distintos:
   ```json
   { "votos": [ { "jerseyId": 12, "puntos": 3 }, { "jerseyId": 3, "puntos": 2 }, { "jerseyId": 8, "puntos": 1 } ] }
   ```
4. **`GET /api/votos/mios`** para ver los que has dado. Si intentas votar otra vez, responde **409 `YA_HAS_VOTADO`**.

### Probar como jurado

1. Con el token del **admin**, busca el `id` del usuario en **`GET /api/admin/usuarios`**.
2. **`PATCH /api/admin/usuarios/{id}/rol`** con `{ "rol": "JURADO" }`. El cambio vale al momento, sin volver a hacer login.
3. Con el token de **ese usuario**, en fase `DECISION_JURADO`, usa las rutas de **Jurado**.

Ojo: el admin **no** puede usar las rutas de Jurado (le dará 403). El jurado tiene que ser otro usuario.

---

## 9. Si algo no funciona

| Qué pasa | Por qué | Solución |
| --- | --- | --- |
| `localhost:8080` no carga | El backend no está arrancado o ha fallado | Mira la terminal. Si pone `Communications link failure`, la base de datos MySQL no está encendida (`docker compose up -d`) |
| `swagger-ui.html` da 404 | Has arrancado sin el perfil `dev` | Arranca con `"-Dspring-boot.run.profiles=dev"` |
| `Port 8080 was already in use` | Ya tienes otro backend abierto | Ciérralo (`Ctrl + C` en su terminal) o cierra el proceso de Java |
| Todo da **401** | Falta el token, ha caducado o has escrito `Bearer` delante | Haz login otra vez y pega **solo** el token en Authorize |
| **403 `SIN_PERMISO`** | Tu rol no puede usar esa ruta | Entra con el usuario adecuado (admin, jurado…) |
| **403 `FASE_INCORRECTA`** | No estás en la fase de esa ruta | Cambia las fechas (sección 7) |
| **429** | Demasiados intentos seguidos desde tu IP (login, registro…) | Espera unos minutos o reinicia el backend |
| **Failed to fetch** en Swagger | El backend se ha parado mientras probabas | Vuelve a arrancarlo |

Si después de esto sigue fallando, pasad al equipo del backend **la ruta, el JSON que enviasteis y la respuesta completa** (o lo que salga en rojo en la consola del backend).

Para saber más de cómo funciona el backend por dentro: [GUIA.md](GUIA.md).
