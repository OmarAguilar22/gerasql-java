package com.gerasql.conector;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// java.sql.DatabaseMetaData, a partir de SHOW COLUMNS, SHOW INDEXES y SHOW FOREIGN KEYS
final class Metadatos {

    // El esquema de las tablas que no indican ninguno
    static final String PUBLICO = "PUBLIC";

    // Las preguntas de sí o no que se responden con sí
    static final Set<String> ADMITE = Set.of(
            "supportsTransactions", "supportsDataDefinitionAndDataManipulationTransactions", "supportsBatchUpdates",
            "supportsGetGeneratedKeys", "supportsOuterJoins", "supportsFullOuterJoins", "supportsLimitedOuterJoins",
            "supportsGroupBy", "supportsGroupByUnrelated", "supportsOrderByUnrelated", "supportsExpressionsInOrderBy",
            "supportsColumnAliasing", "supportsUnion", "supportsUnionAll", "supportsSubqueriesInComparisons",
            "supportsSubqueriesInExists", "supportsSubqueriesInIns", "supportsCorrelatedSubqueries",
            "supportsNonNullableColumns", "supportsSchemasInDataManipulation", "supportsSchemasInTableDefinitions",
            "nullPlusNonNullIsNull", "nullsAreSortedLow", "storesUpperCaseIdentifiers", "allTablesAreSelectable"
    );

    private static final Pattern TAMANO = Pattern.compile(".*\\((\\d+)(?:,\\s*(\\d+))?\\)");

    private record Columna(
            String esquema, String tabla, String nombre, String tipo, boolean admiteNull, String defecto, Integer clave, int posicion
    ) {
    }

    private final Enlace enlace;

    Metadatos(Enlace enlace) {
        this.enlace = enlace;
    }

    private List<Columna> columnas(String esquema, String tabla) throws SQLException {

        List<Columna> salida = new ArrayList<>();
        String anterior = null;
        int posicion = 0;

        // Sin abrir una transacción: solo es una pregunta sobre la base
        for (Object[] fila : enlace.enviar("SHOW COLUMNS").filas()) {

            String completa = (String) fila[0];
            posicion = completa.equals(anterior) ? posicion + 1 : 1;
            anterior = completa;

            Columna columna = new Columna(esquema(completa), nombre(completa),
                    (String) fila[1], (String) fila[2], (Boolean) fila[3], (String) fila[4], (Integer) fila[5], posicion);

            if (coincide(columna.esquema(), esquema) && coincide(columna.tabla(), tabla)) {
                salida.add(columna);
            }
        }

        return salida;
    }

    private static String esquema(String completa) {
        int punto = completa.indexOf('.');
        return punto < 0 ? PUBLICO : completa.substring(0, punto);
    }

    private static String nombre(String completa) {
        return completa.substring(completa.indexOf('.') + 1);
    }

    // Aquí tabla es un nombre, no un patrón. null vale para todas
    private static boolean es(String completa, String esquema, String tabla) {
        return (tabla == null || nombre(completa).equalsIgnoreCase(tabla))
                && (esquema == null || esquema(completa).equalsIgnoreCase(esquema));
    }

    // Como LIKE, sin distinguir mayúsculas. null vale para todo
    private static boolean coincide(String texto, String patron) {

        if (patron == null) {
            return true;
        }

        StringBuilder regex = new StringBuilder();

        for (int i = 0; i < patron.length(); i++) {
            char c = patron.charAt(i);
            if (c == '\\' && i + 1 < patron.length()) {
                regex.append(Pattern.quote(String.valueOf(patron.charAt(++i))));
            } else {
                regex.append(c == '%' ? ".*" : c == '_' ? "." : Pattern.quote(String.valueOf(c)));
            }
        }

        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(texto).matches();
    }

    // Las columnas que empiezan por # son números, y por ?, verdadero o falso
    private static ResultSet tabla(String columnas, List<Object[]> filas) {
        return Puente.crear(ResultSet.class, new Cursor(new GeraSQL.Tabla(Arrays.stream(columnas.split(" "))
                .map(c -> new GeraSQL.Columna(c.replaceFirst("^[#?]", ""),
                        c.startsWith("#") ? "INT" : c.startsWith("?") ? "BOOL" : "TEXT")).toList(), filas, ""), null));
    }

    private static Object[] fila(Object... valores) {
        return valores;
    }

    ResultSet getTables(String catalogo, String esquema, String tabla, String[] tipos) throws SQLException {

        List<Object[]> filas = new ArrayList<>();

        if (tipos == null || Arrays.asList(tipos).contains("TABLE")) {
            for (Columna c : columnas(esquema, tabla)) {
                if (c.posicion() == 1) {
                    filas.add(fila(null, c.esquema(), c.tabla(), "TABLE", null, null, null, null, null, null));
                }
            }
        }

        filas.sort(Comparator.comparing((Object[] f) -> (String) f[1]).thenComparing(f -> (String) f[2]));
        return tabla("TABLE_CAT TABLE_SCHEM TABLE_NAME TABLE_TYPE REMARKS TYPE_CAT TYPE_SCHEM TYPE_NAME"
                + " SELF_REFERENCING_COL_NAME REF_GENERATION", filas);
    }

    ResultSet getColumns(String catalogo, String esquema, String tabla, String columna) throws SQLException {

        List<Object[]> filas = new ArrayList<>();

        for (Columna c : columnas(esquema, tabla)) {

            if (!coincide(c.nombre(), columna)) {
                continue;
            }

            Matcher tamano = TAMANO.matcher(c.tipo());
            boolean conTamano = tamano.matches();

            filas.add(fila(null, c.esquema(), c.tabla(), c.nombre(), Cursor.tipoJdbc(c.tipo()), c.tipo().replaceFirst("\\(.*", ""),
                    conTamano ? Integer.valueOf(tamano.group(1)) : null, null,
                    conTamano && tamano.group(2) != null ? Integer.valueOf(tamano.group(2)) : null, 10,
                    c.admiteNull() ? DatabaseMetaData.columnNullable : DatabaseMetaData.columnNoNulls, null, c.defecto(), null, null,
                    null, c.posicion(), c.admiteNull() ? "YES" : "NO", null, null, null, null,
                    c.defecto() != null && c.defecto().startsWith("NEXTVAL") ? "YES" : "NO", "NO"));
        }

        filas.sort(Comparator.comparing((Object[] f) -> (String) f[1]).thenComparing(f -> (String) f[2])
                .thenComparing(f -> (Integer) f[16]));
        return tabla("TABLE_CAT TABLE_SCHEM TABLE_NAME COLUMN_NAME #DATA_TYPE TYPE_NAME #COLUMN_SIZE BUFFER_LENGTH"
                + " #DECIMAL_DIGITS #NUM_PREC_RADIX #NULLABLE REMARKS COLUMN_DEF #SQL_DATA_TYPE #SQL_DATETIME_SUB"
                + " #CHAR_OCTET_LENGTH #ORDINAL_POSITION IS_NULLABLE SCOPE_CATALOG SCOPE_SCHEMA SCOPE_TABLE"
                + " #SOURCE_DATA_TYPE IS_AUTOINCREMENT IS_GENERATEDCOLUMN", filas);
    }

    ResultSet getPrimaryKeys(String catalogo, String esquema, String tabla) throws SQLException {

        List<Object[]> filas = new ArrayList<>();

        for (Columna c : columnas(null, null)) {
            if (c.clave() != null && c.tabla().equalsIgnoreCase(tabla) && (esquema == null || c.esquema().equalsIgnoreCase(esquema))) {
                filas.add(fila(null, c.esquema(), c.tabla(), c.nombre(), c.clave(), null));
            }
        }

        filas.sort(Comparator.comparing(f -> (String) f[3]));
        return tabla("TABLE_CAT TABLE_SCHEM TABLE_NAME COLUMN_NAME #KEY_SEQ PK_NAME", filas);
    }

    ResultSet getIndexInfo(String catalogo, String esquema, String tabla, boolean unicos, boolean aproximado) throws SQLException {

        List<Object[]> filas = new ArrayList<>();

        for (Object[] f : enlace.enviar("SHOW INDEXES").filas()) {
            if (es((String) f[0], esquema, tabla) && (!unicos || (Boolean) f[2])) {
                filas.add(fila(null, esquema((String) f[0]), nombre((String) f[0]), !(Boolean) f[2], null, f[1],
                        (int) DatabaseMetaData.tableIndexOther, f[4], f[5], "A", null, null, null));
            }
        }

        filas.sort(Comparator.comparing((Object[] f) -> (Boolean) f[3]).thenComparing(f -> (String) f[5])
                .thenComparing(f -> (Integer) f[7]));
        return tabla("TABLE_CAT TABLE_SCHEM TABLE_NAME ?NON_UNIQUE INDEX_QUALIFIER INDEX_NAME #TYPE #ORDINAL_POSITION"
                + " COLUMN_NAME ASC_OR_DESC #CARDINALITY #PAGES FILTER_CONDITION", filas);
    }

    ResultSet getImportedKeys(String catalogo, String esquema, String tabla) throws SQLException {
        return foraneas(null, null, esquema, tabla);
    }

    ResultSet getExportedKeys(String catalogo, String esquema, String tabla) throws SQLException {
        return foraneas(esquema, tabla, null, null);
    }

    ResultSet getCrossReference(
            String catalogo, String esquema, String tabla, String otroCatalogo, String otroEsquema, String otra
    ) throws SQLException {
        return foraneas(esquema, tabla, otroEsquema, otra);
    }

    // De las tablas que apuntan (hija) a las apuntadas (padre)
    private ResultSet foraneas(String esquemaPadre, String padre, String esquemaHija, String hija) throws SQLException {

        List<Object[]> filas = new ArrayList<>();

        for (Object[] f : enlace.enviar("SHOW FOREIGN KEYS").filas()) {

            String de = (String) f[0];
            String hacia = (String) f[4];

            if (es(hacia, esquemaPadre, padre) && es(de, esquemaHija, hija)) {
                // En GeraSQL no tienen nombre
                filas.add(fila(null, esquema(hacia), nombre(hacia), f[5], null, esquema(de), nombre(de), f[3], f[2],
                        DatabaseMetaData.importedKeyNoAction,
                        (Boolean) f[6] ? DatabaseMetaData.importedKeyCascade : DatabaseMetaData.importedKeyNoAction,
                        nombre(de) + "_FK" + f[1], null, DatabaseMetaData.importedKeyNotDeferrable));
            }
        }

        // Por la otra tabla: la apuntada, o la que apunta si se pidió por la apuntada
        int otra = hija == null ? 5 : 1;
        filas.sort(Comparator.comparing((Object[] f) -> (String) f[otra]).thenComparing(f -> (String) f[otra + 1])
                .thenComparing(f -> (String) f[11]).thenComparing(f -> (Integer) f[8]));
        return tabla("PKTABLE_CAT PKTABLE_SCHEM PKTABLE_NAME PKCOLUMN_NAME FKTABLE_CAT FKTABLE_SCHEM FKTABLE_NAME FKCOLUMN_NAME"
                + " #KEY_SEQ #UPDATE_RULE #DELETE_RULE FK_NAME PK_NAME #DEFERRABILITY", filas);
    }

    ResultSet getSchemas() throws SQLException {
        return getSchemas(null, null);
    }

    // Solo los que tienen alguna tabla que el usuario puede leer, y PUBLIC
    ResultSet getSchemas(String catalogo, String esquema) throws SQLException {

        Set<String> nombres = new java.util.TreeSet<>(Set.of(PUBLICO));
        columnas(null, null).forEach(c -> nombres.add(c.esquema()));

        return tabla("TABLE_SCHEM TABLE_CATALOG", new ArrayList<>(
                nombres.stream().filter(n -> coincide(n, esquema)).map(n -> fila(n, null)).toList()));
    }

    ResultSet getCatalogs() {
        return tabla("TABLE_CAT", List.of());
    }

    ResultSet getTableTypes() {
        return tabla("TABLE_TYPE", List.<Object[]>of(fila("TABLE")));
    }

    boolean supportsTransactionIsolationLevel(int nivel) {
        return nivel == Connection.TRANSACTION_SERIALIZABLE || nivel == Connection.TRANSACTION_READ_COMMITTED;
    }

    boolean supportsResultSetType(int tipo) {
        return tipo == ResultSet.TYPE_FORWARD_ONLY;
    }

    boolean supportsResultSetConcurrency(int tipo, int concurrencia) {
        return tipo == ResultSet.TYPE_FORWARD_ONLY && concurrencia == ResultSet.CONCUR_READ_ONLY;
    }

    boolean supportsResultSetHoldability(int duracion) {
        return duracion == ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    int getDefaultTransactionIsolation() {
        return Connection.TRANSACTION_SERIALIZABLE;
    }

    int getResultSetHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    Connection getConnection() {
        return enlace.conexion;
    }

    String getURL() {
        return enlace.url;
    }

    String getUserName() {
        return enlace.usuario;
    }

    String getDatabaseProductName() {
        return "GeraSQL";
    }

    // El servidor solo indica la versión del protocolo
    String getDatabaseProductVersion() {
        return "1";
    }

    int getDatabaseMajorVersion() {
        return 1;
    }

    String getDriverName() {
        return "gerasql-java";
    }

    String getDriverVersion() {
        return Driver.MAYOR + "." + Driver.MENOR;
    }

    int getDriverMajorVersion() {
        return Driver.MAYOR;
    }

    int getDriverMinorVersion() {
        return Driver.MENOR;
    }

    int getJDBCMajorVersion() {
        return 4;
    }

    int getJDBCMinorVersion() {
        return 3;
    }

    // Un espacio: los nombres no se pueden escribir entre comillas
    String getIdentifierQuoteString() {
        return " ";
    }

    String getSearchStringEscape() {
        return "\\";
    }

    String getExtraNameCharacters() {
        return "";
    }

    String getCatalogSeparator() {
        return "";
    }

    String getCatalogTerm() {
        return "";
    }

    String getSchemaTerm() {
        return "esquema";
    }

    String getProcedureTerm() {
        return "procedimiento";
    }

    String getSQLKeywords() {
        return "";
    }

    String getNumericFunctions() {
        return "";
    }

    String getStringFunctions() {
        return "";
    }

    String getSystemFunctions() {
        return "";
    }

    String getTimeDateFunctions() {
        return "";
    }
}
