package com.gerasql.conector;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.ZoneId;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// jdbc:gerasql://HOST:PUERTO, con las propiedades user, password, huella y claveDeRed.
// Las dos últimas también pueden ir en la dirección: ?huella=...&claveDeRed=...
public final class Driver implements java.sql.Driver {

    static final int MAYOR = 0;
    static final int MENOR = 2;

    private static final Pattern DIRECCION = Pattern.compile("(jdbc:gerasql://([^:/?]+)(?::(\\d{1,5}))?)/?(?:\\?(.*))?");
    private static final String[] PROPIEDADES = {"user", "password", "huella", "claveDeRed"};

    static {
        try {
            DriverManager.registerDriver(new Driver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith("jdbc:gerasql:");
    }

    @Override
    public Connection connect(String url, Properties indicadas) throws SQLException {

        if (!acceptsURL(url)) {
            return null;
        }

        Matcher partes = DIRECCION.matcher(url);

        if (!partes.matches()) {
            throw new SQLException("Se esperaba jdbc:gerasql://HOST:PUERTO", "08001");
        }

        Properties datos = new Properties();

        if (partes.group(4) != null) {
            for (String dato : partes.group(4).split("&")) {
                String[] par = dato.split("=", 2);
                // El + de una clave en Base64 no es un espacio
                datos.setProperty(par[0], par.length == 1 ? ""
                        : URLDecoder.decode(par[1].replace("+", "%2B"), StandardCharsets.UTF_8));
            }
        }

        for (String nombre : PROPIEDADES) {

            String valor = indicadas == null ? null : indicadas.getProperty(nombre);

            if (valor != null) {
                datos.setProperty(nombre, valor);
            }

            if (datos.getProperty(nombre) == null) {
                throw new SQLException("Falta la propiedad " + nombre, "08001");
            }
        }

        try {

            GeraSQL db = GeraSQL.conectar(partes.group(2), partes.group(3) == null ? 5454 : Integer.parseInt(partes.group(3)),
                    datos.getProperty("huella"), datos.getProperty("claveDeRed"), datos.getProperty("user"), datos.getProperty("password"));

            try {
                // Un Timestamp es un instante en la zona de este programa, no en la del servidor
                db.query("SET TIME ZONE '" + ZoneId.systemDefault() + "'");
            } catch (IOException | RuntimeException e) {
                db.close();
                throw e;
            }

            // Sin los datos de la dirección: getURL se suele escribir en los registros
            return new Enlace(db, partes.group(1), datos.getProperty("user")).conexion;

        } catch (GeraSQL.ErrorDelServidor e) {
            throw new SQLException(e.getMessage(), "28000", e);
        } catch (IOException | IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), "08001", e);
        }
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties indicadas) {

        DriverPropertyInfo[] salida = new DriverPropertyInfo[PROPIEDADES.length];

        for (int i = 0; i < salida.length; i++) {
            salida[i] = new DriverPropertyInfo(PROPIEDADES[i], indicadas == null ? null : indicadas.getProperty(PROPIEDADES[i]));
            salida[i].required = true;
        }

        return salida;
    }

    @Override
    public int getMajorVersion() {
        return MAYOR;
    }

    @Override
    public int getMinorVersion() {
        return MENOR;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("El driver no escribe registros");
    }
}
