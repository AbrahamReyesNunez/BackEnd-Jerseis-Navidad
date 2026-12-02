package com.jerseys.backend;

import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Da a los tests una base de datos MySQL REAL, nueva y vacía. Flyway crea las tablas al
 * arrancar, igual que en producción.
 *
 * ¿De dónde sale el MySQL?
 *  - Si existe la variable de entorno BD_PRUEBAS_URL (por ejemplo jdbc:mysql://localhost:3306),
 *    de ese servidor. Es para quien tenga MySQL instalado y no Docker. Usuario y contraseña:
 *    BD_PRUEBAS_USUARIO y BD_PRUEBAS_PASSWORD (por defecto root y sin contraseña).
 *  - Si no, arranca un MySQL 8.4 en Docker (Testcontainers), una sola vez para todos los tests.
 *    Es lo que pasa en GitHub Actions. En vuestro ordenador hace falta Docker Desktop encendido.
 *
 * Cada contexto de Spring (cada combinación distinta de @SpringBootTest) crea su propia base de
 * datos, con un nombre aleatorio, y la borra al terminar: así unos tests no ven los datos de otros.
 */
@TestConfiguration(proxyBeanMethods = false)
public class BaseDeDatosDePrueba {

    /** Opciones de conexión: fechas en UTC y, sin SSL, permitir el login de MySQL 8. */
    private static final String OPCIONES = "?connectionTimeZone=UTC&allowPublicKeyRetrieval=true&useSSL=false";

    private static Servidor servidor;

    /**
     * Es un JdbcConnectionDetails: Spring Boot monta la conexión (Hikari, con la configuración de
     * application.properties) con estos datos en lugar de los de spring.datasource.url.
     */
    @Bean(destroyMethod = "borrar")
    public BaseDePrueba baseDePrueba() throws SQLException {
        return BaseDePrueba.crear(servidor());
    }

    private record Servidor(String url, String usuario, String password) {}

    @SuppressWarnings("resource") // el contenedor vive hasta el final de los tests: lo para Testcontainers
    private static synchronized Servidor servidor() {
        if (servidor == null) {
            String url = System.getenv("BD_PRUEBAS_URL");
            if (url != null && !url.isBlank()) {
                servidor = new Servidor(url.replaceAll("/+$", ""), variable("BD_PRUEBAS_USUARIO", "root"),
                        variable("BD_PRUEBAS_PASSWORD", ""));
            } else {
                // Testcontainers lo para solo cuando acaban los tests
                MySQLContainer mysql = new MySQLContainer("mysql:8.4");
                mysql.start();
                // root tiene la misma contraseña que el usuario de prueba, y puede crear bases de datos
                servidor = new Servidor("jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306),
                        "root", mysql.getPassword());
            }
        }
        return servidor;
    }

    private static String variable(String nombre, String porDefecto) {
        String valor = System.getenv(nombre);
        return valor == null ? porDefecto : valor;
    }

    /** Una base de datos de un contexto de tests. */
    public static final class BaseDePrueba implements JdbcConnectionDetails {

        private final Servidor servidor;
        private final String nombre;

        private BaseDePrueba(Servidor servidor, String nombre) {
            this.servidor = servidor;
            this.nombre = nombre;
        }

        static BaseDePrueba crear(Servidor servidor) throws SQLException {
            String nombre = "pruebas_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            ejecutar(servidor, "CREATE DATABASE " + nombre + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            return new BaseDePrueba(servidor, nombre);
        }

        public void borrar() throws SQLException {
            ejecutar(servidor, "DROP DATABASE IF EXISTS " + nombre);
        }

        private static void ejecutar(Servidor servidor, String sql) throws SQLException {
            try (Connection conexion = DriverManager.getConnection(servidor.url() + "/" + OPCIONES,
                    servidor.usuario(), servidor.password());
                 Statement sentencia = conexion.createStatement()) {
                sentencia.execute(sql);
            }
        }

        @Override
        public String getJdbcUrl() {
            return servidor.url() + "/" + nombre + OPCIONES;
        }

        @Override
        public String getUsername() {
            return servidor.usuario();
        }

        @Override
        public String getPassword() {
            return servidor.password();
        }
    }
}
