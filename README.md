<p align="center"><b>English</b> · <a href="https://github.com/OmarAguilar22/gerasql-java/blob/master/README.es.md">Español</a></p>

# gerasql-java

GeraSQL connector for Java 17 or later. It has no dependencies.

## Install

In your application's `pom.xml`:

```xml
<dependency>
    <groupId>io.github.omaraguilar22</groupId>
    <artifactId>gerasql-java</artifactId>
    <version>0.5.0</version>
</dependency>
```

## Use

The server must be running and listening on the network. It shows the fingerprint (`huella`) when it starts, and the network key is in its `llave.red` file. Do not write the key or the password in your code.

```java
import com.gerasql.conector.GeraSQL;

try (GeraSQL db = GeraSQL.conectar("192.168.0.10", 5454, System.getenv("HUELLA"),
        System.getenv("CLAVE_DE_RED"), "ana", System.getenv("CLAVE"))) {

    var filas = db.query("SELECT * FROM pedidos WHERE cliente = ?", nombre).filas();
}
```

- Pass values with `?`, without quotes. **Do not paste user input into the SQL:** it would allow SQL injection.
- `query` returns the rows of a `SELECT`, with `filas()`, or, for anything else, the server's message, with `mensaje()`.
- If two columns have the same name, only the last one is kept: use `AS`.
- A connection handles one query at a time; the others wait their turn.

| GeraSQL | Java |
|---|---|
| `INT`, `BIGINT`, `FLOAT`, `BOOL` | `Integer`, `Long`, `Double`, `Boolean` |
| `JSON` | `String` with the JSON |
| `BLOB` | `byte[]` |
| `DECIMAL`, dates, `UUID` and `TEXT` | `String`. For arithmetic: `new BigDecimal(text)` |
| `NULL` | `null` |

## Use with JDBC

The connector is also a JDBC driver. It works for code that already uses `java.sql`:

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

- If a program only lets you enter the URL, `huella` and `claveDeRed` can go in it: `jdbc:gerasql://HOST:5454?huella=...&claveDeRed=...`. Be careful: URLs often end up in logs.
- **Transactions:** with `setAutoCommit(false)`, the first write opens a transaction. Two transactions can write at the same time if they change different rows; if it is the same row, the second one waits. The only level is `READ_COMMITTED`: what you read can change before you write. To prevent that, read with `SELECT ... FOR UPDATE`. Asking for `REPEATABLE_READ` or `SERIALIZABLE` raises an error.
- **Generated keys:** they use `INSERT ... RETURNING`, so you need `SELECT` permission on the table. Ask for the columns by name, with `getInt("id")`: if you do not say which ones you want, you get them all.
- **Metadata:** tables, columns, primary and foreign keys, indexes and schemas.
- **Not supported:** `CallableStatement`, `Blob`, `Clob`, `Savepoint`, results that scroll backwards and `setQueryTimeout`. They throw `SQLFeatureNotSupportedException`.
- All the rows of a result arrive at once: on large tables, use `LIMIT`.
- It needs a GeraSQL server that has `SELECT ... FOR UPDATE`. **Update both at the same time:** version 0.4.0 or earlier does not lock the rows with a new server, even if you use `FOR UPDATE`.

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

## Use with Hibernate and Criteria

It works with Hibernate 6.6 and 7.4, including the Criteria API. Add `hibernate-core` to your project and set the dialect:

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

- If two users can change the same thing, add `@Version` to the entity or read it with `LockModeType.PESSIMISTIC_WRITE`. Otherwise, the last one to save overwrites the other.
- `GenerationType.IDENTITY` and `SEQUENCE` work. Avoid `TABLE`: it asks for the number on another connection and can get stuck waiting for yours.
- **`Long` is stored as `BIGINT`**: you need a GeraSQL server that has it. In tables created with version 0.3.0 the column is still `INT`, and saving a number above 2147483647 fails.
- `hbm2ddl.auto=update` creates the missing tables and columns. It does not change a column's type or drop the extra ones.
- There are no functions to extract parts of a date, such as `year(...)`, no rounding functions and no window functions.

## DBeaver

Create a new driver in *Database > Driver Manager*, with the `.jar` from `target`, the class `com.gerasql.conector.Driver` and the URL `jdbc:gerasql://{host}[:{port}]`. Put `huella` and `claveDeRed` in the driver properties. Not tested yet.

## Test

The tests need a real server. First build this project with `mvn test-compile`. From the GeraSQL folder, already compiled:

```
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.Prueba
java -cp "target/classes;target/test-classes" com.gerasql.ConectorCheck java -cp "../gerasql-java/target/classes;../gerasql-java/target/test-classes" com.gerasql.conector.PruebaJdbc
```

`PruebaHibernate` runs the same way, adding Hibernate and HikariCP to the classpath: `mvn dependency:copy-dependencies` puts them in `target/dependency`.

On Linux and macOS, the separator is `:` instead of `;`.

## License

[MIT](https://github.com/OmarAguilar22/gerasql-java/blob/master/LICENSE): anyone can use, modify and distribute it.
