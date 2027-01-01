<p align="center"><a href="https://github.com/OmarAguilar22/gerasql-java/blob/master/README.md">English</a> · <b>Español</b></p>

# gerasql-java

Conector de GeraSQL para Java 17 o posterior. No tiene dependencias.

## Instalar

En el `pom.xml` de tu aplicación:

```xml
<dependency>
    <groupId>io.github.omaraguilar22</groupId>
    <artifactId>gerasql-java</artifactId>
    <version>0.5.0</version>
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
| `INT`, `BIGINT`, `FLOAT`, `BOOL` | `Integer`, `Long`, `Double`, `Boolean` |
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
- **Transacciones:** con `setAutoCommit(false)`, la primera escritura abre una transacción. Dos transacciones pueden escribir a la vez si cambian filas distintas; si es la misma, la segunda espera. El único nivel es `READ_COMMITTED`: lo que leíste puede cambiar antes de que escribas. Para evitarlo, lee con `SELECT ... FOR UPDATE`. Pedir `REPEATABLE_READ` o `SERIALIZABLE` da un error.
- **Claves generadas:** usan `INSERT ... RETURNING`, así que hace falta permiso de `SELECT` en la tabla. Pide las columnas por su nombre, con `getInt("id")`: sin indicar cuáles quieres, llegan todas.
- **Metadatos:** tablas, columnas, claves primarias y foráneas, índices y esquemas.
- **No admite** `CallableStatement`, `Blob`, `Clob`, `Savepoint`, resultados que se recorran hacia atrás ni `setQueryTimeout`. Responde con `SQLFeatureNotSupportedException`.
- Las filas de un resultado llegan todas juntas: en tablas grandes, usa `LIMIT`.
- Necesita un servidor de GeraSQL que tenga `SELECT ... FOR UPDATE`. **Actualiza los dos a la vez:** la versión 0.4.0 o anterior no bloquea las filas con un servidor nuevo, aunque uses `FOR UPDATE`.

### HikariCP

```java
HikariConfig config = new HikariConfig();
config.setJdbcUrl("jdbc:gerasql://192.168.0.10:5454");
config.setUsername("ana");
config.setPassword(System.getenv("CLAVE"));
config.addDataSourceProperty("huella", System.getenv("HUELLA"));
config.addDataSourceProperty("claveDeRed", System.getenv("CLAVE_DE_RED"));
config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
```

## Usar con Hibernate y Criteria

Funciona con Hibernate 6.6 y 7.4, también con la API Criteria. Añade `hibernate-core` a tu proyecto e indica el dialecto:

```properties
hibernate.dialect=com.gerasql.conector.GeraSQLDialect
```

```java
CriteriaBuilder cb = em.getCriteriaBuilder();
CriteriaQuery<Cliente> q = cb.createQuery(Cliente.class);
Root<Cliente> c = q.from(Cliente.class);

q.where(cb.like(cb.lower(c.get("nombre")), "an%"), cb.isNotEmpty(c.get("pedidos")))
        .orderBy(cb.asc(c.get("nombre")));

List<Cliente> clientes = em.createQuery(q).setMaxResults(10).getResultList();
```

- Si dos usuarios pueden cambiar lo mismo, añade `@Version` a la entidad o léela con `LockModeType.PESSIMISTIC_WRITE`. Si no, el último en guardar pisa al otro.
- `GenerationType.IDENTITY` y `SEQUENCE` funcionan. Evita `TABLE`: pide el número por otra conexión y puede quedarse esperando a la tuya.
- **`Long` se guarda como `BIGINT`**: hace falta un servidor GeraSQL que lo tenga. En las tablas creadas con la versión 0.3.0 la columna sigue siendo `INT`, y un número mayor que 2147483647 falla al guardarse.
- `hbm2ddl.auto=update` crea las tablas y las columnas que falten. No cambia el tipo de una columna ni borra las que sobran.
- No hay funciones para sacar partes de una fecha, como `year(...)`, ni para redondear, ni funciones de ventana.

## DBeaver

Crea un driver nuevo en *Base de datos > Administrador de controladores*, con el `.jar` de `target`, la clase `com.gerasql.conector.Driver` y la URL `jdbc:gerasql://{host}[:{port}]`. Pon `huella` y `claveDeRed` en las propiedades del driver. Todavía no está probado.

## Probar

Las pruebas necesitan un servidor de verdad. Compila antes este proyecto con `mvn test-compile`. Desde la carpeta de GeraSQL, ya compilado:

```
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.Prueba
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.PruebaJdbc
```

`PruebaHibernate` se ejecuta igual, añadiendo Hibernate y HikariCP al classpath: `mvn dependency:copy-dependencies` los deja en `target/dependency`.

En Linux y macOS, el separador es `:` en vez de `;`.

## Licencia

[MIT](https://github.com/OmarAguilar22/gerasql-java/blob/master/LICENSE): cualquiera puede usarlo, modificarlo y distribuirlo.
