package com.gerasql.conector;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.Properties;
import java.util.TimeZone;
import java.util.UUID;

// El driver JDBC. La ejecuta ConectorCheck, en el repositorio de GeraSQL, que arranca un servidor de verdad
public class PruebaJdbc {

    private interface Accion {
        void ejecutar() throws Exception;
    }

    private static Properties datos(String password) {
        Properties datos = new Properties();
        datos.setProperty("user", "admin");
        datos.setProperty("password", password);
        return datos;
    }

    public static void main(String[] args) throws Exception {

        // Distinta de la del servidor: los momentos no deben desplazarse
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));

        String base = "jdbc:gerasql://127.0.0.1:" + System.getenv("PUERTO");
        String url = base + "?huella=" + System.getenv("HUELLA") + "&claveDeRed=" + System.getenv("CLAVE_DE_RED");
        String password = System.getenv("CLAVE");

        falla("Falta la propiedad huella", () -> DriverManager.getConnection(base, datos(password)));
        falla("incorrectos", () -> DriverManager.getConnection(url, datos("contraseña-mala")));
        DriverManager.getConnection(base + "/?claveDeRed=" + URLEncoder.encode(System.getenv("CLAVE_DE_RED"), StandardCharsets.UTF_8)
                + "&huella=" + System.getenv("HUELLA"), datos(password)).close();

        try (Connection c = DriverManager.getConnection(url, datos(password));
             Connection otra = DriverManager.getConnection(url, datos(password));
             Statement s = c.createStatement()) {

            sentencias(c, s);
            tipos(c, s);
            transacciones(c, otra);
            metadatos(c, s, base);

            comprobar(true, c.isValid(5));
            c.close();
            comprobar(true, c.isClosed());
            comprobar(false, c.isValid(5));
            falla("cerrada", () -> s.executeQuery("SELECT 1"));
        }
    }

    private static void sentencias(Connection c, Statement s) throws Exception {

        comprobar(0, s.executeUpdate("CREATE TABLE personas (id SERIAL PRIMARY KEY, nombre VARCHAR(40) NOT NULL, saldo DECIMAL(10,2))"));

        String ataque = "Ñandú 'x'); DROP TABLE personas; --";

        try (PreparedStatement p = c.prepareStatement("INSERT INTO personas (nombre, saldo) VALUES (?, ?);", Statement.RETURN_GENERATED_KEYS)) {
            falla("Falta el valor del parámetro 1", p::executeUpdate);
            p.setString(1, ataque);
            p.setBigDecimal(2, new BigDecimal("12.50"));
            comprobar(1, p.executeUpdate());
            ResultSet claves = p.getGeneratedKeys();
            comprobar(true, claves.next());
            comprobar(1L, claves.getLong(1));
            falla("No existe el parámetro 3", () -> p.setInt(3, 1));
        }

        try (Statement otra = c.createStatement()) {
            otra.execute("CREATE TABLE enormes (id BIGSERIAL PRIMARY KEY, n BIGINT)");
            otra.executeUpdate("INSERT INTO enormes (n) VALUES (9223372036854775807), (-9223372036854775808), (NULL)");
            ResultSet r = otra.executeQuery("SELECT n, id FROM enormes ORDER BY id");
            comprobar(java.sql.Types.BIGINT, r.getMetaData().getColumnType(1));
            comprobar("java.lang.Long", r.getMetaData().getColumnClassName(1));
            comprobar(true, r.next());
            comprobar(Long.MAX_VALUE, r.getObject(1));
            comprobar(1, r.getInt(2));
            falla("rango", () -> r.getInt(1));
            comprobar(true, r.next());
            comprobar(Long.MIN_VALUE, r.getLong(1));
            comprobar(true, r.next());
            comprobar(0L, r.getLong(1));
            comprobar(true, r.wasNull());
            otra.execute("DROP TABLE enormes");
        }

        try (PreparedStatement p = c.prepareStatement("INSERT INTO personas (nombre) VALUES (?)", new String[]{"id"})) {
            p.setString(1, "RETURNING");
            p.executeUpdate();
            ResultSet claves = p.getGeneratedKeys();
            comprobar(true, claves.next());
            comprobar(1, claves.getMetaData().getColumnCount());
            comprobar(2, claves.getInt("id"));
        }

        try (PreparedStatement p = c.prepareStatement("SELECT id, nombre AS n, saldo FROM personas WHERE nombre = ? OR id = ? ORDER BY id")) {
            p.setString(1, ataque);
            p.setLong(2, 2);
            ResultSet r = p.executeQuery();
            falla("next", () -> r.getInt(1));
            comprobar(true, r.next());
            comprobar(ataque, r.getString("N"));
            comprobar(new BigDecimal("12.50"), r.getObject("saldo"));
            comprobar(12, r.getInt(3));
            comprobar(false, r.wasNull());
            comprobar(true, r.next());
            comprobar(0.0, r.getDouble("saldo"));
            comprobar(true, r.wasNull());
            comprobar(false, r.next());
            falla("No existe la columna nada", () -> r.getInt("nada"));
            comprobar("n", r.getMetaData().getColumnLabel(2));
            comprobar(Types.DECIMAL, r.getMetaData().getColumnType(3));
        }

        comprobar(2, s.executeUpdate("UPDATE personas SET saldo = 1"));
        comprobar(true, s.execute("SELECT 1 AS a, 2 AS a"));
        ResultSet repetidas = s.getResultSet();
        repetidas.next();
        comprobar(2, repetidas.getInt(2));
        comprobar(false, s.getMoreResults());
        comprobar(-1, s.getUpdateCount());
        comprobar(true, repetidas.isClosed());
        falla("no devuelve filas", () -> s.executeQuery("UPDATE personas SET saldo = 2"));
        falla("usa executeQuery", () -> s.executeUpdate("SELECT 1"));

        try (PreparedStatement p = c.prepareStatement("INSERT INTO personas (id, nombre) VALUES (?, 'lote')")) {
            for (int id : new int[]{10, 11, 10, 12}) {
                p.setInt(1, id);
                p.addBatch();
            }
            try {
                p.executeBatch();
                throw new AssertionError("El lote debía fallar");
            } catch (BatchUpdateException e) {
                comprobar("[1, 1]", Arrays.toString(e.getUpdateCounts()));
            }
        }

        s.setMaxRows(1);
        ResultSet una = s.executeQuery("SELECT id FROM personas");
        comprobar(true, una.next() && !una.next());
        s.setMaxRows(0);

        try {
            c.prepareCall("CALL x()");
            throw new AssertionError("prepareCall no se admite");
        } catch (SQLFeatureNotSupportedException e) {
            // esperado
        }
    }

    private static void tipos(Connection c, Statement s) throws Exception {

        s.executeUpdate("CREATE TABLE tipos (i INT, f FLOAT, d DECIMAL(20,2), b BOOL, t TEXT, x BLOB, a DATE, m TIMESTAMP, z TIMESTAMPTZ, u UUID, j JSON)");

        Instant instante = Instant.parse("2026-01-02T03:04:05.123456Z");
        LocalDateTime local = LocalDateTime.of(2026, 5, 10, 9, 0);
        UUID uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

        try (PreparedStatement p = c.prepareStatement("INSERT INTO tipos VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            p.setShort(1, (short) -7);
            p.setDouble(2, 0.1);
            p.setBigDecimal(3, new BigDecimal("123456789012345678.90"));
            p.setBoolean(4, true);
            p.setNull(5, Types.VARCHAR);
            p.setBytes(6, new byte[]{0, -1});
            p.setDate(7, Date.valueOf("2024-02-29"));
            p.setObject(8, local);
            p.setTimestamp(9, Timestamp.from(instante));
            p.setObject(10, uuid);
            p.setObject(11, "{\"a\": 1}", Types.OTHER);
            comprobar(1, p.executeUpdate());
        }

        ResultSet r = s.executeQuery("SELECT * FROM tipos");
        r.next();
        comprobar(-7, r.getObject(1));
        comprobar(0.1, r.getObject(2));
        comprobar(new BigDecimal("123456789012345678.90"), r.getBigDecimal(3));
        falla("fuera de rango", () -> r.getInt(3));
        comprobar(true, r.getBoolean(4));
        comprobar(null, r.getObject(5));
        comprobar(true, Arrays.equals(new byte[]{0, -1}, r.getBytes(6)));
        comprobar(LocalDate.of(2024, 2, 29), r.getObject(7, LocalDate.class));
        comprobar(Date.valueOf("2024-02-29"), r.getObject("a"));
        comprobar(local, r.getObject(8, LocalDateTime.class));
        comprobar(instante, r.getTimestamp(9).toInstant());
        comprobar(instante, r.getObject(9, java.time.OffsetDateTime.class).toInstant());
        comprobar(uuid, r.getObject(10));
        comprobar("{\"a\":1}", r.getString(11).replace(" ", ""));
        falla("No es un número", () -> r.getInt("a"));

        try (PreparedStatement p = c.prepareStatement("SELECT COUNT(*) FROM tipos WHERE z = ? AND a BETWEEN ? AND ? AND u = ?")) {
            p.setTimestamp(1, Timestamp.from(instante));
            p.setObject(2, LocalDate.of(2024, 1, 1));
            p.setDate(3, Date.valueOf("2024-12-31"));
            p.setObject(4, uuid);
            ResultSet cuenta = p.executeQuery();
            cuenta.next();
            comprobar(1, cuenta.getInt(1));
        }
    }

    private static int contar(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM cuentas")) {
            r.next();
            return r.getInt(1);
        }
    }

    private static void transacciones(Connection c, Connection otra) throws Exception {

        try (Statement s = c.createStatement()) {

            s.executeUpdate("CREATE TABLE cuentas (id INT PRIMARY KEY)");
            falla("autoCommit", c::commit);

            c.setAutoCommit(false);
            s.executeUpdate("INSERT INTO cuentas VALUES (1)");
            comprobar(0, contar(otra));
            c.rollback();
            comprobar(0, contar(otra));

            s.executeUpdate("INSERT INTO cuentas VALUES (2)");
            falla("", () -> s.executeUpdate("INSERT INTO cuentas VALUES (2)"));
            s.executeUpdate("INSERT INTO cuentas VALUES (3)");
            c.commit();
            comprobar(2, contar(otra));

            // Volver a autoCommit confirma lo pendiente
            s.executeUpdate("INSERT INTO cuentas VALUES (4)");
            c.setAutoCommit(true);
            comprobar(3, contar(otra));

            // De solo lectura no hace esperar a quien escribe
            c.setAutoCommit(false);
            c.setReadOnly(true);
            contar(c);
            try (Statement o = otra.createStatement()) {
                comprobar(1, o.executeUpdate("INSERT INTO cuentas VALUES (5)"));
            }
            c.setReadOnly(false);

            // Con READ COMMITTED, leer tampoco hace esperar, y se ve lo que confirman los demás
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            comprobar(4, contar(c));
            try (Statement o = otra.createStatement()) {
                comprobar(1, o.executeUpdate("INSERT INTO cuentas VALUES (6)"));
            }
            comprobar(5, contar(c));
            s.executeUpdate("INSERT INTO cuentas VALUES (7)");
            comprobar(6, contar(c));
            comprobar(5, contar(otra));
            falla("transacción abierta", () -> c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED));
            c.rollback();
            comprobar(5, contar(c));

            // NEXTVAL escribe, así que abre la transacción
            s.executeUpdate("CREATE SEQUENCE folio");
            c.commit();
            s.executeQuery("SELECT NEXTVAL('folio')");
            falla("transacción abierta", () -> c.setReadOnly(true));
            c.commit();

            // FOR UPDATE también
            s.executeQuery("SELECT id FROM cuentas WHERE id = 2 FOR UPDATE");
            falla("transacción abierta", () -> c.setReadOnly(true));

            // Otra conexión puede cambiar otra fila, pero esa no
            try (Statement o = otra.createStatement()) {
                comprobar(1, o.executeUpdate("UPDATE cuentas SET id = 60 WHERE id = 6"));
                comprobar(1, o.executeUpdate("UPDATE cuentas SET id = 6 WHERE id = 60"));

                CompletableFuture<Integer> espera = CompletableFuture.supplyAsync(() -> {
                    try {
                        return o.executeUpdate("UPDATE cuentas SET id = 2 WHERE id = 2");
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                Thread.sleep(500);
                comprobar(false, espera.isDone());
                c.commit();
                comprobar(1, espera.get(5, TimeUnit.SECONDS));
            }

            // Lo que devuelve filas también cuenta como escritura
            comprobar(true, s.executeQuery("DELETE FROM cuentas RETURNING id").next());
            comprobar(0, contar(c));
            c.rollback();
            comprobar(5, contar(c));

            falla("READ COMMITTED", () -> c.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE));
            c.setAutoCommit(true);
        }
    }

    private static void metadatos(Connection c, Statement s, String base) throws Exception {

        s.executeUpdate("CREATE SCHEMA ventas");
        s.executeUpdate("CREATE TABLE ventas.lineas (pedido INT, numero INT, nota TEXT DEFAULT 'x', PRIMARY KEY (numero, pedido))");

        DatabaseMetaData m = c.getMetaData();
        comprobar(base, m.getURL());
        comprobar("GeraSQL", m.getDatabaseProductName());
        comprobar(true, m.supportsTransactions());
        comprobar(false, m.supportsStoredProcedures());
        comprobar(List.of("PUBLIC.CUENTAS", "PUBLIC.PERSONAS", "PUBLIC.TIPOS", "VENTAS.LINEAS"),
                leer(m.getTables(null, null, "%", new String[]{"TABLE"}), "TABLE_SCHEM", "TABLE_NAME"));
        comprobar(List.of(), leer(m.getTables(null, null, "%", new String[]{"VIEW"}), "TABLE_NAME"));
        comprobar(List.of("PUBLIC", "VENTAS"), leer(m.getSchemas(), "TABLE_SCHEM"));
        comprobar(List.of("id.4.null.NO.YES.1", "nombre.12.40.NO.NO.2", "saldo.3.10.YES.NO.3"), leer(
                m.getColumns(null, "PUBLIC", "personas", null),
                "COLUMN_NAME", "DATA_TYPE", "COLUMN_SIZE", "IS_NULLABLE", "IS_AUTOINCREMENT", "ORDINAL_POSITION"));
        s.executeUpdate("CREATE TABLE ventas.notas (id INT, p INT, n INT, FOREIGN KEY (n, p) REFERENCES ventas.lineas (numero, pedido) ON DELETE CASCADE)");
        s.executeUpdate("CREATE INDEX por_id ON ventas.notas (id)");
        List<String> claves = List.of("LINEAS.numero.NOTAS.n.1.0", "LINEAS.pedido.NOTAS.p.2.0");
        String[] campos = {"PKTABLE_NAME", "PKCOLUMN_NAME", "FKTABLE_NAME", "FKCOLUMN_NAME", "KEY_SEQ", "DELETE_RULE"};
        comprobar(claves, leer(m.getImportedKeys(null, "VENTAS", "NOTAS"), campos));
        comprobar(claves, leer(m.getExportedKeys(null, "VENTAS", "LINEAS"), campos));
        comprobar(List.of(), leer(m.getExportedKeys(null, "VENTAS", "NOTAS"), campos));
        // La clave foránea también crea el suyo
        comprobar(List.of("true.1.n", "true.2.p", "true.1.id"), leer(m.getIndexInfo(null, "VENTAS", "NOTAS", false, true), "NON_UNIQUE", "ORDINAL_POSITION", "COLUMN_NAME"));
        comprobar(List.of(), leer(m.getIndexInfo(null, "VENTAS", "NOTAS", true, true), "INDEX_NAME"));
        comprobar(List.of("numero.1", "pedido.2"), leer(m.getPrimaryKeys(null, "VENTAS", "LINEAS"), "COLUMN_NAME", "KEY_SEQ"));
    }

    private static List<String> leer(ResultSet r, String... columnas) throws SQLException {
        List<String> filas = new ArrayList<>();
        while (r.next()) {
            List<String> fila = new ArrayList<>();
            for (String columna : columnas) {
                fila.add(r.getString(columna));
            }
            filas.add(String.join(".", fila));
        }
        return filas;
    }

    private static void falla(String texto, Accion accion) throws Exception {
        try {
            accion.ejecutar();
        } catch (SQLException e) {
            comprobar(true, String.valueOf(e.getMessage()).contains(texto) ? true : e.getMessage());
            return;
        }
        throw new AssertionError("Debió fallar: " + texto);
    }

    private static void comprobar(Object esperado, Object recibido) {
        if (!Objects.equals(esperado, recibido)) {
            throw new AssertionError("Se esperaba " + esperado + " y llegó " + recibido);
        }
    }
}
