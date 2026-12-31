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
    <version>0.1.0</version>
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
- No es un driver JDBC.
- Si dos columnas se llaman igual, solo queda la última: usa `AS`.
- Una conexión atiende una consulta a la vez; las demás esperan su turno.

| GeraSQL | Java |
|---|---|
| `INT`, `FLOAT`, `BOOL` | `Integer`, `Double`, `Boolean` |
| `JSON` | `String` con el JSON |
| `BLOB` | `byte[]` |
| `DECIMAL`, fechas, `UUID` y `TEXT` | `String`. Para operar: `new BigDecimal(texto)` |
| `NULL` | `null` |

## Probar

Las pruebas necesitan un servidor de verdad. Compila antes este proyecto con `mvn test-compile`. Desde la carpeta de GeraSQL, ya compilado:

```
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.Prueba
```

En Linux y macOS, el separador es `:` en vez de `;`.
