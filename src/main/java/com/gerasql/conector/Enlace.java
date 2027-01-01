package com.gerasql.conector;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// java.sql.Connection
final class Enlace {

    // Un SELECT no cambia nada, salvo que use NEXTVAL
    private static final Pattern LECTURA = Pattern.compile("[\\s(]*(SELECT|EXPLAIN|SHOW)\\b(?!.*\\bNEXTVAL\\b).*",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    // El servidor no lo conoce: bloquear filas es tomar el turno de escritura, abriendo la transacción
    private static final Pattern FOR_UPDATE = Pattern.compile("\\s+FOR\\s+UPDATE(\\s+OF\\s+[\\w.,\\s]+)?[;\\s]*$", Pattern.CASE_INSENSITIVE);

    final Connection conexion = Puente.crear(Connection.class, this);
    final String url;
    final String usuario;

    private final GeraSQL db;
    private boolean autoCommit = true;
    private boolean soloLectura;
    private int aislamiento = Connection.TRANSACTION_SERIALIZABLE;

    // El servidor deshizo la transacción por un error: confirmar lo que siga guardaría solo una parte
    private boolean revertida;

    Enlace(GeraSQL db, String url, String usuario) {
        this.db = db;
        this.url = url;
        this.usuario = usuario;
    }

    // Una instrucción del programa: abre la transacción si hace falta
    GeraSQL.Tabla ejecutar(String sql, Object... valores) throws SQLException {

        if (revertida) {
            throw new SQLException("La transacción se revirtió: llama a rollback", "25P02");
        }

        Matcher bloqueo = FOR_UPDATE.matcher(sql);
        boolean bloquear = bloqueo.find();
        String instruccion = bloquear ? sql.substring(0, bloqueo.start()) : sql;

        // En GeraSQL, una transacción abierta hace esperar a las demás escrituras. Con READ COMMITTED se abre
        // al escribir: lo leído antes puede haber cambiado
        if (!autoCommit && !soloLectura && !db.enTransaccion()
                && (aislamiento == Connection.TRANSACTION_SERIALIZABLE || bloquear || !LECTURA.matcher(sql).matches())) {
            enviar("BEGIN");
        }

        boolean abierta = db.enTransaccion();

        try {
            return enviar(instruccion, valores);
        } catch (SQLException e) {
            revertida = !autoCommit && abierta && !db.enTransaccion();
            throw e;
        }
    }

    GeraSQL.Tabla enviar(String sql, Object... valores) throws SQLException {

        if (db.cerrada()) {
            throw new SQLException("La conexión está cerrada", "08003");
        }

        try {
            return db.ejecutar(sql, valores);
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), "08006", e);
        } catch (GeraSQL.ErrorDelServidor e) {
            throw new SQLException(e.getMessage(), "HY000", e);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), "07000", e);
        }
    }

    boolean getAutoCommit() {
        return autoCommit;
    }

    void setAutoCommit(boolean valor) throws SQLException {
        if (valor && !autoCommit) {
            commit();
        }
        autoCommit = valor;
    }

    void commit() throws SQLException {

        exigirManual();

        if (revertida) {
            throw new SQLException("La transacción se revirtió: no hay nada que confirmar", "25P02");
        }

        if (db.enTransaccion()) {
            enviar("COMMIT");
        }
    }

    void rollback() throws SQLException {

        exigirManual();
        revertida = false;

        if (db.enTransaccion()) {
            enviar("ROLLBACK");
        }
    }

    private void exigirManual() throws SQLException {
        if (autoCommit) {
            throw new SQLException("Con autoCommit no hay transacción que confirmar ni deshacer", "25000");
        }
    }

    // El servidor deshace lo que no se confirmó
    void close() throws SQLException {
        try {
            db.close();
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), "08006", e);
        }
    }

    void abort(Executor ejecutor) throws SQLException {
        close();
    }

    boolean isClosed() {
        return db.cerrada();
    }

    boolean isValid(int segundos) throws SQLException {

        if (segundos < 0) {
            throw new SQLException("El tiempo no puede ser negativo");
        }

        if (db.cerrada()) {
            return false;
        }

        try {
            int antes = db.espera();
            db.setEspera((int) Math.min(segundos * 1000L, Integer.MAX_VALUE));
            db.query("SELECT 1");
            db.setEspera(antes);
            return true;
        } catch (IOException | GeraSQL.ErrorDelServidor e) {
            close();
            return false;
        }
    }

    int getNetworkTimeout() throws SQLException {
        try {
            return db.espera();
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), "08006", e);
        }
    }

    void setNetworkTimeout(Executor ejecutor, int milisegundos) throws SQLException {
        try {
            db.setEspera(milisegundos);
        } catch (IOException e) {
            throw new SQLException(e.getMessage(), "08006", e);
        }
    }

    Statement createStatement() {
        return new Sentencia(this, Statement.class).proxy;
    }

    Statement createStatement(int tipo, int concurrencia) {
        return createStatement();
    }

    Statement createStatement(int tipo, int concurrencia, int duracion) {
        return createStatement();
    }

    PreparedStatement prepareStatement(String sql) {
        return (PreparedStatement) new Preparada(this, sql, null).proxy;
    }

    PreparedStatement prepareStatement(String sql, int claves) {
        return (PreparedStatement) new Preparada(this, sql, Sentencia.devolver(claves)).proxy;
    }

    PreparedStatement prepareStatement(String sql, String[] columnas) {
        return (PreparedStatement) new Preparada(this, sql, String.join(", ", columnas)).proxy;
    }

    PreparedStatement prepareStatement(String sql, int tipo, int concurrencia) {
        return prepareStatement(sql);
    }

    PreparedStatement prepareStatement(String sql, int tipo, int concurrencia, int duracion) {
        return prepareStatement(sql);
    }

    DatabaseMetaData getMetaData() {
        return Puente.crear(DatabaseMetaData.class, new Metadatos(this));
    }

    String nativeSQL(String sql) {
        return sql;
    }

    boolean isReadOnly() {
        return soloLectura;
    }

    void setReadOnly(boolean valor) throws SQLException {
        if (db.enTransaccion()) {
            throw new SQLException("No se puede cambiar con una transacción abierta", "25001");
        }
        soloLectura = valor;
    }

    int getTransactionIsolation() {
        return aislamiento;
    }

    // JDBC permite dar un nivel más estricto que el pedido
    void setTransactionIsolation(int nivel) throws SQLException {

        if (db.enTransaccion()) {
            throw new SQLException("No se puede cambiar con una transacción abierta", "25001");
        }

        aislamiento = switch (nivel) {
            case Connection.TRANSACTION_READ_UNCOMMITTED, Connection.TRANSACTION_READ_COMMITTED ->
                    Connection.TRANSACTION_READ_COMMITTED;
            case Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_SERIALIZABLE ->
                    Connection.TRANSACTION_SERIALIZABLE;
            default -> throw new SQLException("Nivel de aislamiento no admitido: " + nivel);
        };
    }

    int getHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    void setHoldability(int duracion) {
    }

    String getCatalog() {
        return null;
    }

    void setCatalog(String catalogo) {
    }

    String getSchema() {
        return Metadatos.PUBLICO;
    }

    void setSchema(String esquema) throws SQLException {
        if (!Metadatos.PUBLICO.equalsIgnoreCase(esquema)) {
            throw new SQLFeatureNotSupportedException("Escribe el esquema delante de la tabla: " + esquema + ".tabla");
        }
    }

    Properties getClientInfo() {
        return new Properties();
    }

    SQLWarning getWarnings() {
        return null;
    }

    void clearWarnings() {
    }
}
