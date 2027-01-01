package com.gerasql.conector;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;

// java.sql.ResultSet, solo hacia delante y de lectura, y su ResultSetMetaData.
// Puente convierte el nombre de una columna en su número
final class Cursor {

    private final GeraSQL.Tabla tabla;
    private final Statement sentencia;
    private int fila = -1;
    private boolean nulo;
    private boolean cerrado;

    Cursor(GeraSQL.Tabla tabla, Statement sentencia) {
        this.tabla = tabla;
        this.sentencia = sentencia;
    }

    // El de java.sql.Types para un tipo de GeraSQL, con o sin precisión
    static int tipoJdbc(String tipo) {
        return switch (tipo.replaceFirst("\\(.*", "")) {
            case "INT" -> Types.INTEGER;
            case "BIGINT" -> Types.BIGINT;
            case "FLOAT" -> Types.DOUBLE;
            case "DECIMAL" -> Types.DECIMAL;
            case "BOOL" -> Types.BOOLEAN;
            case "DATE" -> Types.DATE;
            case "TIMESTAMP", "TIMESTAMPTZ" -> Types.TIMESTAMP;
            case "BLOB" -> Types.VARBINARY;
            case "UUID", "JSON" -> Types.OTHER;
            default -> Types.VARCHAR;
        };
    }

    private Object leer(int columna) throws SQLException {

        if (cerrado) {
            throw new SQLException("El resultado está cerrado");
        }

        if (fila < 0 || fila >= tabla.filas().size()) {
            throw new SQLException("No hay ninguna fila: llama antes a next");
        }

        if (columna < 1 || columna > tabla.columnas().size()) {
            throw new SQLException("No existe la columna " + columna, "07009");
        }

        Object valor = tabla.filas().get(fila)[columna - 1];
        nulo = valor == null;
        return valor;
    }

    private String tipo(int columna) {
        return tabla.columnas().get(columna - 1).tipo();
    }

    boolean next() throws SQLException {

        if (cerrado) {
            throw new SQLException("El resultado está cerrado");
        }

        fila = Math.min(fila + 1, tabla.filas().size());
        return fila < tabla.filas().size();
    }

    int findColumn(String nombre) throws SQLException {

        for (int i = 0; i < tabla.columnas().size(); i++) {
            if (tabla.columnas().get(i).nombre().equalsIgnoreCase(nombre)) {
                return i + 1;
            }
        }

        throw new SQLException("No existe la columna " + nombre, "42703");
    }

    boolean wasNull() {
        return nulo;
    }

    Object getObject(int columna) throws SQLException {

        Object valor = leer(columna);

        if (valor == null) {
            return null;
        }

        return switch (tipo(columna)) {
            case "DECIMAL" -> getBigDecimal(columna);
            case "DATE" -> getDate(columna);
            case "TIMESTAMP", "TIMESTAMPTZ" -> getTimestamp(columna);
            case "UUID" -> UUID.fromString((String) valor);
            default -> valor;
        };
    }

    <T> T getObject(int columna, Class<T> clase) throws SQLException {

        Object valor = leer(columna);

        if (valor == null) {
            return null;
        }

        Object convertido = clase == String.class ? getString(columna)
                : clase == Integer.class ? (Object) getInt(columna)
                : clase == Long.class ? (Object) getLong(columna)
                : clase == Double.class ? (Object) getDouble(columna)
                : clase == Boolean.class ? (Object) getBoolean(columna)
                : clase == BigDecimal.class ? getBigDecimal(columna)
                : clase == Date.class ? getDate(columna)
                : clase == LocalDate.class ? fecha(columna)
                : clase == Timestamp.class ? getTimestamp(columna)
                : clase == LocalDateTime.class ? getTimestamp(columna).toLocalDateTime()
                : clase == Instant.class ? getTimestamp(columna).toInstant()
                : clase == OffsetDateTime.class && tipo(columna).equals("TIMESTAMPTZ") ? conZona(valor)
                : getObject(columna);

        if (!clase.isInstance(convertido)) {
            throw new SQLException("No se puede leer " + tipo(columna) + " como " + clase.getSimpleName(), "07006");
        }

        return clase.cast(convertido);
    }

    String getString(int columna) throws SQLException {
        Object valor = leer(columna);
        return valor == null ? null : valor instanceof byte[] bytes ? "\\x" + HexFormat.of().formatHex(bytes) : valor.toString();
    }

    String getNString(int columna) throws SQLException {
        return getString(columna);
    }

    BigDecimal getBigDecimal(int columna) throws SQLException {

        Object valor = leer(columna);

        if (valor == null || valor instanceof Boolean) {
            return valor == null ? null : valor == Boolean.TRUE ? BigDecimal.ONE : BigDecimal.ZERO;
        }

        try {
            return new BigDecimal(valor.toString().strip());
        } catch (NumberFormatException e) {
            throw new SQLException("No es un número: " + tipo(columna), "22018", e);
        }
    }

    // Sin decimales; falla si no cabe, en vez de dar otro número
    private long entero(int columna, long minimo, long maximo) throws SQLException {

        BigDecimal numero = getBigDecimal(columna);

        if (numero == null) {
            return 0;
        }

        if (numero.compareTo(BigDecimal.valueOf(minimo)) < 0 || numero.compareTo(BigDecimal.valueOf(maximo)) > 0) {
            throw new SQLException("Número fuera de rango: " + numero, "22003");
        }

        return numero.longValue();
    }

    byte getByte(int columna) throws SQLException {
        return (byte) entero(columna, Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    short getShort(int columna) throws SQLException {
        return (short) entero(columna, Short.MIN_VALUE, Short.MAX_VALUE);
    }

    int getInt(int columna) throws SQLException {
        return (int) entero(columna, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    long getLong(int columna) throws SQLException {
        return entero(columna, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    double getDouble(int columna) throws SQLException {
        BigDecimal numero = getBigDecimal(columna);
        return numero == null ? 0 : numero.doubleValue();
    }

    float getFloat(int columna) throws SQLException {
        return (float) getDouble(columna);
    }

    boolean getBoolean(int columna) throws SQLException {

        Object valor = leer(columna);

        if (valor == null || valor instanceof Boolean) {
            return valor == Boolean.TRUE;
        }

        return valor.toString().equalsIgnoreCase("true")
                || !valor.toString().equalsIgnoreCase("false") && getBigDecimal(columna).signum() != 0;
    }

    byte[] getBytes(int columna) throws SQLException {
        Object valor = leer(columna);
        return valor == null ? null : valor instanceof byte[] bytes ? bytes : valor.toString().getBytes(StandardCharsets.UTF_8);
    }

    Date getDate(int columna) throws SQLException {
        LocalDate fecha = fecha(columna);
        return fecha == null ? null : Date.valueOf(fecha);
    }

    private LocalDate fecha(int columna) throws SQLException {

        Object valor = leer(columna);

        try {
            return valor == null ? null : LocalDate.parse(valor.toString().split(" ")[0]);
        } catch (DateTimeException e) {
            throw new SQLException("No es una fecha: " + tipo(columna), "22007", e);
        }
    }

    Timestamp getTimestamp(int columna) throws SQLException {

        Object valor = leer(columna);

        if (valor == null) {
            return null;
        }

        try {
            return switch (tipo(columna)) {
                case "TIMESTAMPTZ" -> Timestamp.from(conZona(valor).toInstant());
                case "DATE" -> Timestamp.valueOf(LocalDate.parse(valor.toString()).atStartOfDay());
                default -> Timestamp.valueOf(LocalDateTime.parse(valor.toString().replace(' ', 'T')));
            };
        } catch (DateTimeException e) {
            throw new SQLException("No es una fecha con hora: " + tipo(columna), "22007", e);
        }
    }

    private static OffsetDateTime conZona(Object valor) {
        return OffsetDateTime.parse(valor.toString().replace(' ', 'T'));
    }

    boolean isBeforeFirst() {
        return fila < 0 && !tabla.filas().isEmpty();
    }

    boolean isFirst() {
        return fila == 0 && !tabla.filas().isEmpty();
    }

    boolean isLast() {
        return fila >= 0 && fila == tabla.filas().size() - 1;
    }

    boolean isAfterLast() {
        return fila >= tabla.filas().size() && !tabla.filas().isEmpty();
    }

    int getRow() {
        return fila < tabla.filas().size() ? fila + 1 : 0;
    }

    Statement getStatement() {
        return sentencia;
    }

    void close() {
        cerrado = true;
    }

    boolean isClosed() {
        return cerrado;
    }

    int getType() {
        return ResultSet.TYPE_FORWARD_ONLY;
    }

    int getConcurrency() {
        return ResultSet.CONCUR_READ_ONLY;
    }

    int getHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    int getFetchSize() {
        return 0;
    }

    void setFetchSize(int filas) {
    }

    SQLWarning getWarnings() {
        return null;
    }

    void clearWarnings() {
    }

    ResultSetMetaData getMetaData() {
        return Puente.crear(ResultSetMetaData.class, new Columnas());
    }

    // java.sql.ResultSetMetaData. El servidor no dice de qué tabla sale cada columna, ni su precisión
    final class Columnas {

        int getColumnCount() {
            return tabla.columnas().size();
        }

        private GeraSQL.Columna columna(int columna) throws SQLException {
            if (columna < 1 || columna > tabla.columnas().size()) {
                throw new SQLException("No existe la columna " + columna, "07009");
            }
            return tabla.columnas().get(columna - 1);
        }

        String getColumnName(int columna) throws SQLException {
            return columna(columna).nombre();
        }

        String getColumnLabel(int columna) throws SQLException {
            return columna(columna).nombre();
        }

        int getColumnType(int columna) throws SQLException {
            return tipoJdbc(columna(columna).tipo());
        }

        String getColumnTypeName(int columna) throws SQLException {
            return columna(columna).tipo();
        }

        String getColumnClassName(int columna) throws SQLException {
            return (switch (columna(columna).tipo()) {
                case "INT" -> Integer.class;
                case "BIGINT" -> Long.class;
                case "FLOAT" -> Double.class;
                case "DECIMAL" -> BigDecimal.class;
                case "BOOL" -> Boolean.class;
                case "DATE" -> Date.class;
                case "TIMESTAMP", "TIMESTAMPTZ" -> Timestamp.class;
                case "BLOB" -> byte[].class;
                case "UUID" -> UUID.class;
                default -> String.class;
            }).getName();
        }

        int getColumnDisplaySize(int columna) {
            return 40;
        }

        int getPrecision(int columna) {
            return 0;
        }

        int getScale(int columna) {
            return 0;
        }

        int isNullable(int columna) {
            return ResultSetMetaData.columnNullableUnknown;
        }

        boolean isSigned(int columna) throws SQLException {
            return switch (columna(columna).tipo()) {
                case "INT", "BIGINT", "FLOAT", "DECIMAL" -> true;
                default -> false;
            };
        }

        boolean isAutoIncrement(int columna) {
            return false;
        }

        boolean isCaseSensitive(int columna) {
            return true;
        }

        boolean isCurrency(int columna) {
            return false;
        }

        boolean isSearchable(int columna) {
            return true;
        }

        boolean isReadOnly(int columna) {
            return true;
        }

        boolean isWritable(int columna) {
            return false;
        }

        boolean isDefinitelyWritable(int columna) {
            return false;
        }

        String getTableName(int columna) {
            return "";
        }

        String getSchemaName(int columna) {
            return "";
        }

        String getCatalogName(int columna) {
            return "";
        }
    }
}
