# gerasql-java

Conector de GeraSQL para Java 17 o posterior. No tiene dependencias.

## Instalar

```
mvn install
```

Y en el `pom.xml` de tu aplicación:

```xml
<dependency>
    <groupId>com.gerasql</groupId>
    <artifactId>gerasql-java</artifactId>
    <version>0.2.0</version>
</dependency>
```

## Usar

El servidor debe estar en marcha y escuchando por red. La huella la muestra al arrancar, y la clave de red está en su archivo `llave.red`. No escribas la clave ni la contraseña en el código.

```java
import com.gerasql.conector.GeraSQL;

try (GeraSQL db = GeraSQL.conectar("192.168.0.10", 5454, System.getenv("HUELLA"),
        System.getenv("CLAVE_DE_RED"), "ana", System.getenv("CLAVE"))) {

    var filas = db.query("SELECT * FROM pedidos WHERE cliente = ?", nombre).filas();
}
```

- Pasa los valores con `?`, sin comillas. **No pegues en el SQL datos escritos por un usuario:** permitiría una inyección SQL.
- `query` devuelve las `filas()` de un `SELECT` o, en lo demás, el `mensaje()` del servidor.
- Si dos columnas se llaman igual, solo queda la última: usa `AS`.
- Una conexión atiende una consulta a la vez; las demás esperan su turno.

| GeraSQL | Java |
|---|---|
| `INT`, `FLOAT`, `BOOL` | `Integer`, `Double`, `Boolean` |
| `JSON` | `String` con el JSON |
| `BLOB` | `byte[]` |
| `DECIMAL`, fechas, `UUID` y `TEXT` | `String`. Para operar: `new BigDecimal(texto)` |
| `NULL` | `null` |

## Usar con JDBC

El conector también es un driver JDBC. Sirve para el código que ya usa `java.sql`:

```java
Properties datos = new Properties();
datos.setProperty("user", "ana");
datos.setProperty("password", System.getenv("CLAVE"));
datos.setProperty("huella", System.getenv("HUELLA"));
datos.setProperty("claveDeRed", System.getenv("CLAVE_DE_RED"));

try (Connection c = DriverManager.getConnection("jdbc:gerasql://192.168.0.10:5454", datos);
     PreparedStatement p = c.prepareStatement("INSERT INTO clientes (nombre) VALUES (?)", Statement.RETURN_GENERATED_KEYS)) {

    p.setString(1, nombre);
    p.executeUpdate();

    ResultSet claves = p.getGeneratedKeys();
    claves.next();
    int id = claves.getInt("id");
}
```

- Si un programa solo deja escribir la dirección, `huella` y `claveDeRed` pueden ir en ella: `jdbc:gerasql://HOST:5454?huella=...&claveDeRed=...`. Ten cuidado: las direcciones suelen acabar en los registros.
- **Transacciones:** con `setAutoCommit(false)`, la primera instrucción abre una transacción. En GeraSQL solo escribe una a la vez, y las demás esperan hasta `commit` o `rollback`. Si solo vas a leer, usa `setReadOnly(true)` y no harás esperar a nadie.
- **Claves generadas:** usan `INSERT ... RETURNING`, así que hace falta permiso de `SELECT` en la tabla. Pide las columnas por su nombre, con `getInt("id")`: sin indicar cuáles quieres, llegan todas.
- **Metadatos:** tablas, columnas, claves primarias y esquemas. El servidor no informa de las claves foráneas ni de los índices.
- **No admite** `CallableStatement`, `Blob`, `Clob`, `Savepoint`, resultados que se recorran hacia atrás ni `setQueryTimeout`. Responde con `SQLFeatureNotSupportedException`.
- Las filas de un resultado llegan todas juntas: en tablas grandes, usa `LIMIT`.
- Hibernate necesita además un dialecto, que no está hecho.
- Necesita un servidor de GeraSQL con `RETURNING` y `SHOW COLUMNS`.

## Probar

Las pruebas necesitan un servidor de verdad. Compila antes este proyecto con `mvn test-compile`. Desde la carpeta de GeraSQL, ya compilado:

```
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.Prueba
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.PruebaJdbc
```

En Linux y macOS, el separador es `:` en vez de `;`.
