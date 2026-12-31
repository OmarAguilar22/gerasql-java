package com.gerasql.conector;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// La ejecuta ConectorCheck, en el repositorio de GeraSQL, que arranca un servidor de verdad
public class Prueba {

    private interface Accion {
        void ejecutar() throws Exception;
    }

    private static GeraSQL conectar(String huella, String clave, String password) throws Exception {
        return GeraSQL.conectar("127.0.0.1", Integer.parseInt(System.getenv("PUERTO")), huella, clave, "admin", password);
    }

    public static void main(String[] args) throws Exception {

        String huella = System.getenv("HUELLA");
        String clave = System.getenv("CLAVE_DE_RED");
        String password = System.getenv("CLAVE");

        falla("Huella desconocida", () -> conectar("00".repeat(32), clave, password));
        falla("", () -> conectar(huella, Base64.getEncoder().encodeToString(new byte[32]), password));
        falla("incorrectos", () -> conectar(huella, clave, "contraseña-mala"));

        GeraSQL db = conectar(huella, clave, password);

        db.query("CREATE TABLE clientes (id INT PRIMARY KEY, nombre TEXT)");
        String ataque = "Ñandú 'x'); DROP TABLE clientes; --";
        comprobar(true, db.query("INSERT INTO clientes VALUES (?, ?)", 1, ataque).mensaje().contains("insertado"));
        db.query("INSERT INTO clientes VALUES (?, ?)", -2, null);
        comprobar(List.of(Map.of("id", 1, "nombre", ataque)),
                db.query("SELECT * FROM clientes WHERE nombre = ?", ataque).filas());
        Map<String, Object> nulo = db.query("SELECT nombre FROM clientes WHERE id = ?", -2).filas().get(0);
        comprobar(true, nulo.containsKey("nombre") && nulo.get("nombre") == null);
        comprobar(List.of(), db.query("SELECT id FROM clientes WHERE id = ?", 99).filas());

        // Un ? entre comillas es texto
        comprobar(List.of(Map.of("a", "it's ?", "b", "?")), db.query("SELECT 'it''s ?' AS a, ? AS b", "?").filas());
        falla("no coincide", () -> db.query("SELECT ?"));
        falla("no coincide", () -> db.query("SELECT 1", 1));
        falla("no admitido", () -> db.query("SELECT ?", Double.NaN));

        db.query("CREATE TABLE tipos (i INT, f FLOAT, d DECIMAL(20,2), b BOOL, t TEXT, n TEXT, j JSON, x BLOB, a DATE)");
        db.query("INSERT INTO tipos VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", -7, 0.5, new BigDecimal("123456789012345678.90"),
                false, "NULL", null, "{\"lista\": [1, \"d,]\\\"os\", null]}", new byte[]{0, -1}, "2024-05-10");
        Map<String, Object> fila = db.query("SELECT * FROM tipos").filas().get(0);
        comprobar(Arrays.asList(-7, 0.5, "123456789012345678.90", false, "NULL", null),
                List.copyOf(fila.keySet()).subList(0, 6).stream().map(fila::get).toList());
        comprobar("{\"lista\":[1,\"d,]\\\"os\",null]}", fila.get("j").toString().replace(" ", ""));
        comprobar(true, Arrays.equals(new byte[]{0, -1}, (byte[]) fila.get("x")));
        comprobar("2024-05-10", fila.get("a"));
        db.query("UPDATE tipos SET f = ?", 1e300);
        comprobar(List.of(Map.of("f", 1e300)), db.query("SELECT f FROM tipos").filas());
        String raro = "tab\t salto\n comilla \" barra \\ \u0001 😀";
        comprobar(List.of(Map.of("t", raro)), db.query("SELECT ? AS t", raro).filas());

        // Una instrucción puede no devolver nada
        db.query("CREATE PROCEDURE nada() BEGIN END");
        comprobar(List.of(), db.query("CALL nada()").filas());

        // Un error no corta la conexión
        falla("", () -> db.query("SELECT * FROM no_existe"));

        // Más de un trozo cifrado en cada sentido
        String largo = "á".repeat(1000);
        db.query("CREATE TABLE largos (id INT PRIMARY KEY, s TEXT)");
        for (int i = 0; i < 60; i++) {
            db.query("INSERT INTO largos VALUES (?, ?)", i, largo);
        }
        List<Map<String, Object>> largos = db.query("SELECT s FROM largos").filas();
        comprobar(60, largos.size());
        comprobar(true, largos.stream().allMatch(f -> f.get("s").equals(largo)));
        falla("no_existe", () -> db.query("SELECT id FROM largos WHERE s = ? AND no_existe = 1", "x".repeat(50_000)));

        db.close();
        falla("", () -> db.query("SELECT 1"));
    }

    private static void falla(String texto, Accion accion) {
        try {
            accion.ejecutar();
        } catch (Exception e) {
            comprobar(true, String.valueOf(e.getMessage()).contains(texto));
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
