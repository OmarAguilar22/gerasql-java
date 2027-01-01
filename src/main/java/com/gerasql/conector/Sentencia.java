package com.gerasql.conector;

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// java.sql.Statement
class Sentencia {

    private static final Pattern CUENTA = Pattern.compile("Registros \\p{L}+: (\\d+)");
    private static final Pattern INSERT = Pattern.compile("\\s*INSERT\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RETURNING = Pattern.compile("\\bRETURNING\\b", Pattern.CASE_INSENSITIVE);

    interface Ejecucion {
        void ejecutar() throws SQLException;
    }

    final Statement proxy;
    final Enlace enlace;

    private final List<Ejecucion> lote = new ArrayList<>();
    private ResultSet resultado;
    private ResultSet claves;
    private int cuenta = -1;
    private int maximo;
    private boolean cerrada;

    Sentencia(Enlace enlace, Class<? extends Statement> tipo) {
        this.enlace = enlace;
        proxy = Puente.crear(tipo, this);
    }

    // Las columnas que pedir en RETURNING; null si no se piden
    static String devolver(int claves) {
        return claves == Statement.RETURN_GENERATED_KEYS ? "*" : null;
    }

    // true si devolvió filas
    final boolean ejecutar(String sql, String devolver, Object... valores) throws SQLException {

        if (cerrada) {
            throw new SQLException("La sentencia está cerrada");
        }

        cerrarResultado();

        boolean generar = devolver != null && INSERT.matcher(sql).matches()
                && !RETURNING.matcher(sql.replaceAll("'[^']*'", "")).find();

        GeraSQL.Tabla tabla = enlace.ejecutar(
                generar ? sql.replaceFirst("[;\\s]+$", "") + "\nRETURNING " + devolver : sql, valores);

        if (generar) {
            claves = cursor(tabla);
            cuenta = tabla.filas().size();
            return false;
        }

        if (tabla.columnas() == null) {
            Matcher registros = CUENTA.matcher(tabla.mensaje());
            cuenta = registros.matches() ? Integer.parseInt(registros.group(1))
                    : tabla.mensaje().startsWith("Registro insertado") ? 1 : 0;
            return false;
        }

        if (maximo > 0 && tabla.filas().size() > maximo) {
            tabla = new GeraSQL.Tabla(tabla.columnas(), tabla.filas().subList(0, maximo), "");
        }

        resultado = cursor(tabla);
        return true;
    }

    private ResultSet cursor(GeraSQL.Tabla tabla) {
        return Puente.crear(ResultSet.class, new Cursor(tabla, proxy));
    }

    final ResultSet consultar(String sql, Object... valores) throws SQLException {
        if (!ejecutar(sql, null, valores)) {
            throw new SQLException("La instrucción no devuelve filas");
        }
        return resultado;
    }

    final int actualizar(String sql, String devolver, Object... valores) throws SQLException {
        if (ejecutar(sql, devolver, valores)) {
            throw new SQLException("La instrucción devuelve filas: usa executeQuery");
        }
        return cuenta;
    }

    final void encolar(Ejecucion ejecucion) {
        lote.add(ejecucion);
    }

    boolean execute(String sql) throws SQLException {
        return ejecutar(sql, null);
    }

    boolean execute(String sql, int claves) throws SQLException {
        return ejecutar(sql, devolver(claves));
    }

    boolean execute(String sql, String[] columnas) throws SQLException {
        return ejecutar(sql, String.join(", ", columnas));
    }

    ResultSet executeQuery(String sql) throws SQLException {
        return consultar(sql);
    }

    int executeUpdate(String sql) throws SQLException {
        return actualizar(sql, null);
    }

    int executeUpdate(String sql, int claves) throws SQLException {
        return actualizar(sql, devolver(claves));
    }

    int executeUpdate(String sql, String[] columnas) throws SQLException {
        return actualizar(sql, String.join(", ", columnas));
    }

    void addBatch(String sql) {
        encolar(() -> actualizar(sql, null));
    }

    void clearBatch() {
        lote.clear();
    }

    int[] executeBatch() throws SQLException {

        int[] cuentas = new int[lote.size()];

        try {
            for (int i = 0; i < cuentas.length; i++) {
                try {
                    lote.get(i).ejecutar();
                } catch (SQLException e) {
                    throw new BatchUpdateException(e.getMessage(), e.getSQLState(), 0, Arrays.copyOf(cuentas, i), e);
                }
                cuentas[i] = cuenta;
            }
        } finally {
            lote.clear();
        }

        return cuentas;
    }

    ResultSet getResultSet() {
        return resultado;
    }

    int getUpdateCount() {
        return cuenta;
    }

    boolean getMoreResults() throws SQLException {
        cerrarResultado();
        return false;
    }

    ResultSet getGeneratedKeys() {
        return claves != null ? claves : cursor(new GeraSQL.Tabla(List.of(), List.of(), ""));
    }

    private void cerrarResultado() throws SQLException {

        if (resultado != null) {
            resultado.close();
        }

        resultado = null;
        claves = null;
        cuenta = -1;
    }

    void close() throws SQLException {
        cerrarResultado();
        cerrada = true;
    }

    boolean isClosed() {
        return cerrada;
    }

    Connection getConnection() {
        return enlace.conexion;
    }

    int getMaxRows() {
        return maximo;
    }

    void setMaxRows(int filas) {
        maximo = filas;
    }

    int getQueryTimeout() {
        return 0;
    }

    // El tiempo máximo lo pone el servidor. Aceptarlo sin cumplirlo sería peor que avisar
    void setQueryTimeout(int segundos) throws SQLException {
        if (segundos != 0) {
            throw new SQLFeatureNotSupportedException("GeraSQL no admite un tiempo máximo por sentencia");
        }
    }

    // Las filas llegan todas juntas
    int getFetchSize() {
        return 0;
    }

    void setFetchSize(int filas) {
    }

    int getFetchDirection() {
        return ResultSet.FETCH_FORWARD;
    }

    void setFetchDirection(int sentido) {
    }

    int getResultSetType() {
        return ResultSet.TYPE_FORWARD_ONLY;
    }

    int getResultSetConcurrency() {
        return ResultSet.CONCUR_READ_ONLY;
    }

    int getResultSetHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    void setEscapeProcessing(boolean valor) {
    }

    boolean isPoolable() {
        return false;
    }

    void setPoolable(boolean valor) {
    }

    SQLWarning getWarnings() {
        return null;
    }

    void clearWarnings() {
    }
}
