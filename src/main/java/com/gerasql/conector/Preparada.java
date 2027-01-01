package com.gerasql.conector;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.UUID;

// java.sql.PreparedStatement. Los valores se escapan aquí; el servidor no prepara nada
final class Preparada extends Sentencia {

    private static final DateTimeFormatter FECHA_HORA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSS");
    private static final DateTimeFormatter CON_ZONA = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSSxxx");

    private final String sql;
    private final String devolver;
    private final Object[] valores;
    private final boolean[] puestos;

    Preparada(Enlace enlace, String sql, String devolver) {
        super(enlace, PreparedStatement.class);
        this.sql = sql;
        this.devolver = devolver;
        valores = new Object[GeraSQL.parametros(sql)];
        puestos = new boolean[valores.length];
    }

    private Object[] valores() throws SQLException {

        for (int i = 0; i < puestos.length; i++) {
            if (!puestos[i]) {
                throw new SQLException("Falta el valor del parámetro " + (i + 1), "07001");
            }
        }

        return valores.clone();
    }

    boolean execute() throws SQLException {
        return ejecutar(sql, devolver, valores());
    }

    ResultSet executeQuery() throws SQLException {
        return consultar(sql, valores());
    }

    int executeUpdate() throws SQLException {
        return actualizar(sql, devolver, valores());
    }

    void addBatch() throws SQLException {
        Object[] copia = valores();
        encolar(() -> actualizar(sql, devolver, copia));
    }

    void clearParameters() {
        Arrays.fill(valores, null);
        Arrays.fill(puestos, false);
    }

    void setObject(int indice, Object valor) throws SQLException {

        if (indice < 1 || indice > valores.length) {
            throw new SQLException("No existe el parámetro " + indice, "07009");
        }

        valores[indice - 1] = convertir(valor);
        puestos[indice - 1] = true;
    }

    private static Object convertir(Object valor) throws SQLException {

        if (valor == null || valor instanceof String || valor instanceof Boolean || valor instanceof Integer
                || valor instanceof Long || valor instanceof Double || valor instanceof BigDecimal || valor instanceof byte[]) {
            return valor;
        }

        if (valor instanceof Short || valor instanceof Byte) {
            return ((Number) valor).intValue();
        }

        if (valor instanceof Float numero) {
            return Double.valueOf(numero.toString());
        }

        if (valor instanceof BigInteger numero) {
            return new BigDecimal(numero);
        }

        if (valor instanceof Date || valor instanceof LocalDate || valor instanceof UUID || valor instanceof Character) {
            return valor.toString();
        }

        if (valor instanceof Timestamp momento) {
            return FECHA_HORA.format(momento.toLocalDateTime());
        }

        if (valor instanceof LocalDateTime momento) {
            return FECHA_HORA.format(momento);
        }

        if (valor instanceof OffsetDateTime momento) {
            return CON_ZONA.format(momento);
        }

        if (valor instanceof ZonedDateTime momento) {
            return CON_ZONA.format(momento);
        }

        if (valor instanceof Instant momento) {
            return CON_ZONA.format(momento.atOffset(ZoneOffset.UTC));
        }

        if (valor.getClass() == java.util.Date.class) {
            return convertir(new Timestamp(((java.util.Date) valor).getTime()));
        }

        throw new SQLException("Valor no admitido: " + valor.getClass().getName(), "07006");
    }

    // El servidor convierte el valor al tipo de la columna
    void setObject(int indice, Object valor, int tipo) throws SQLException {
        setObject(indice, valor);
    }

    void setObject(int indice, Object valor, int tipo, int decimales) throws SQLException {
        setObject(indice, valor);
    }

    void setNull(int indice, int tipo) throws SQLException {
        setObject(indice, null);
    }

    void setNull(int indice, int tipo, String nombre) throws SQLException {
        setObject(indice, null);
    }

    void setString(int indice, String valor) throws SQLException {
        setObject(indice, valor);
    }

    void setNString(int indice, String valor) throws SQLException {
        setObject(indice, valor);
    }

    void setBoolean(int indice, boolean valor) throws SQLException {
        setObject(indice, valor);
    }

    void setByte(int indice, byte valor) throws SQLException {
        setObject(indice, valor);
    }

    void setShort(int indice, short valor) throws SQLException {
        setObject(indice, valor);
    }

    void setInt(int indice, int valor) throws SQLException {
        setObject(indice, valor);
    }

    void setLong(int indice, long valor) throws SQLException {
        setObject(indice, valor);
    }

    void setFloat(int indice, float valor) throws SQLException {
        setObject(indice, valor);
    }

    void setDouble(int indice, double valor) throws SQLException {
        setObject(indice, valor);
    }

    void setBigDecimal(int indice, BigDecimal valor) throws SQLException {
        setObject(indice, valor);
    }

    void setBytes(int indice, byte[] valor) throws SQLException {
        setObject(indice, valor);
    }

    void setDate(int indice, Date valor) throws SQLException {
        setObject(indice, valor);
    }

    void setTimestamp(int indice, Timestamp valor) throws SQLException {
        setObject(indice, valor);
    }
}
