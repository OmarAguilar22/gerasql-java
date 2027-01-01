package com.gerasql.conector;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Conector de GeraSQL para Java. El protocolo está en docs/como-funciona.md de GeraSQL.
// Se puede usar desde varios hilos: atiende una consulta a la vez
public final class GeraSQL implements AutoCloseable {

    private static final String SALUDO = "GeraSQL/1 json";
    private static final int PARTE = 0;
    private static final int ERROR = 2;
    private static final int TAG = 16;
    private static final int MAX_TROZO = 16_384;
    private static final int ESPERA = 10_000;

    private final Socket red;
    private final DataInputStream entrada;
    private final OutputStream salida;
    private final SecretKeySpec delCliente;
    private final SecretKeySpec delServidor;
    private long enviados;
    private long recibidos;
    private boolean enTransaccion;
    private ByteBuffer sobra = ByteBuffer.allocate(0);

    // Las filas de un SELECT o, en lo demás, el mensaje del servidor.
    // INT llega como Integer, BIGINT como Long, FLOAT como Double, BOOL como Boolean, BLOB como byte[] y lo demás como String
    public record Resultado(List<Map<String, Object>> filas, String mensaje) {
    }

    // La respuesta sin perder nada: el orden de las columnas, sus tipos y las que se llaman igual.
    // columnas es null si no devolvió filas
    record Tabla(List<Columna> columnas, List<Object[]> filas, String mensaje) {
    }

    record Columna(String nombre, String tipo) {
    }

    // El servidor rechazó la instrucción. La conexión sigue abierta
    public static final class ErrorDelServidor extends RuntimeException {
        ErrorDelServidor(String mensaje) {
            super(mensaje);
        }
    }

    public static GeraSQL conectar(
            String host, int port, String huella, String claveDeRed, String usuario, String password
    ) throws IOException {

        byte[] clave = Base64.getDecoder().decode(claveDeRed.strip());

        if (clave.length != 32) {
            throw new IllegalArgumentException("La clave de red no es válida: son 44 caracteres");
        }

        Socket red = new Socket();

        try {

            red.connect(new InetSocketAddress(host, port), ESPERA);
            red.setSoTimeout(ESPERA);

            SSLContext contexto = SSLContext.getInstance("TLS");
            contexto.init(null, new TrustManager[]{new PorHuella(huella)}, null);

            SSLSocket tls = (SSLSocket) contexto.getSocketFactory().createSocket(red, host, port, true);
            tls.setEnabledProtocols(new String[]{"TLSv1.3"});
            tls.startHandshake();

            GeraSQL conexion = new GeraSQL(red, tls, clave);
            conexion.iniciarSesion(usuario, password);

            red.setSoTimeout(0);
            return conexion;

        } catch (GeneralSecurityException e) {
            red.close();
            throw new IOException(e);
        } catch (IOException | RuntimeException e) {
            red.close();
            throw e;
        }
    }

    // La segunda capa de cifrado, dentro de TLS
    private GeraSQL(Socket red, SSLSocket tls, byte[] clave) throws IOException, GeneralSecurityException {

        this.red = red;
        entrada = new DataInputStream(new BufferedInputStream(tls.getInputStream()));
        salida = tls.getOutputStream();

        byte[] mio = new byte[32];
        new SecureRandom().nextBytes(mio);
        salida.write(mio);
        byte[] suyo = leerRed(32);

        delCliente = llave(clave, "cliente", mio, suyo);
        delServidor = llave(clave, "servidor", mio, suyo);
    }

    private void iniciarSesion(String usuario, String password) throws IOException {

        enviar(SALUDO);
        enviar(usuario);
        enviar(password);

        try {
            recibir();
        } catch (ErrorDelServidor e) {
            throw e.getMessage().isEmpty() ? new ErrorDelServidor("Usuario o contraseña incorrectos") : e;
        }
    }

    // Cada ? del SQL se sustituye por un valor, ya escapado
    public Resultado query(String sql, Object... valores) throws IOException {

        Tabla tabla = ejecutar(sql, valores);

        if (tabla.columnas() == null) {
            return new Resultado(List.of(), tabla.mensaje());
        }

        List<Map<String, Object>> filas = new ArrayList<>();

        for (Object[] valoresFila : tabla.filas()) {

            Map<String, Object> fila = new LinkedHashMap<>();

            for (int i = 0; i < valoresFila.length; i++) {
                fila.put(tabla.columnas().get(i).nombre(), valoresFila[i]);
            }

            filas.add(fila);
        }

        return new Resultado(filas, "");
    }

    synchronized Tabla ejecutar(String sql, Object... valores) throws IOException {

        String peticion = unir(sql, valores);

        try {
            enviar(peticion);
            return leerTabla(recibir());
        } catch (IOException e) {
            // A medias, la siguiente consulta leería la respuesta de esta
            close();
            throw e;
        }
    }

    boolean enTransaccion() {
        return enTransaccion;
    }

    boolean cerrada() {
        return red.isClosed();
    }

    // En milisegundos; 0 es esperar siempre
    int espera() throws IOException {
        return red.getSoTimeout();
    }

    void setEspera(int milisegundos) throws IOException {
        red.setSoTimeout(milisegundos);
    }

    // Cierra la conexión de red directamente: cerrar la de TLS puede bloquearse si el otro lado no lee
    @Override
    public void close() throws IOException {
        red.close();
    }

    private void enviar(String texto) throws IOException {

        byte[] mensaje = texto.getBytes(StandardCharsets.UTF_8);
        byte[] datos = ByteBuffer.allocate(4 + mensaje.length).putInt(mensaje.length).put(mensaje).array();

        for (int i = 0; i < datos.length; i += MAX_TROZO) {
            byte[] trozo = aes(Cipher.ENCRYPT_MODE, delCliente, enviados++, datos, i, Math.min(MAX_TROZO, datos.length - i));
            salida.write(ByteBuffer.allocate(4 + trozo.length).putInt(trozo.length).put(trozo).array());
        }
    }

    private String recibir() throws IOException {

        ByteArrayOutputStream partes = new ByteArrayOutputStream();
        int clase;

        while ((clase = leer(1)[0]) == PARTE) {
            partes.writeBytes(leerTexto());
        }

        enTransaccion = leer(1)[0] != 0;
        byte[] fin = leerTexto();

        if (clase == ERROR) {
            throw new ErrorDelServidor(new String(fin, StandardCharsets.UTF_8));
        }

        return partes.toString(StandardCharsets.UTF_8);
    }

    private byte[] leerTexto() throws IOException {
        return leer(ByteBuffer.wrap(leer(4)).getInt());
    }

    private byte[] leer(int cantidad) throws IOException {

        ByteBuffer leido = ByteBuffer.allocate(cantidad);

        while (leido.hasRemaining()) {

            if (!sobra.hasRemaining()) {
                byte[] cifrado = leerRed(ByteBuffer.wrap(leerRed(4)).getInt());
                sobra = ByteBuffer.wrap(aes(Cipher.DECRYPT_MODE, delServidor, recibidos++, cifrado, 0, cifrado.length));
            }

            int n = Math.min(leido.remaining(), sobra.remaining());
            leido.put(sobra.slice().limit(n));
            sobra.position(sobra.position() + n);
        }

        return leido.array();
    }

    private byte[] leerRed(int cantidad) throws IOException {

        if (cantidad < 0 || cantidad > MAX_TROZO + TAG) {
            throw new IOException("El servidor envió un trozo de tamaño no válido");
        }

        try {
            byte[] datos = new byte[cantidad];
            entrada.readFully(datos);
            return datos;
        } catch (EOFException e) {
            throw new IOException("El servidor cerró la conexión. Si es al conectar, comprueba la clave de red", e);
        }
    }

    private static SecretKeySpec llave(byte[] clave, String sentido, byte[] mio, byte[] suyo)
            throws GeneralSecurityException {

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(clave, "HmacSHA256"));
        mac.update(sentido.getBytes(StandardCharsets.UTF_8));
        mac.update(mio);
        mac.update(suyo);
        return new SecretKeySpec(mac.doFinal(), "AES");
    }

    private static byte[] aes(int modo, SecretKeySpec llave, long numero, byte[] datos, int inicio, int cantidad)
            throws IOException {

        try {
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] nonce = ByteBuffer.allocate(12).putInt(0).putLong(numero).array();
            aes.init(modo, llave, new GCMParameterSpec(TAG * 8, nonce));
            return aes.doFinal(datos, inicio, cantidad);
        } catch (GeneralSecurityException e) {
            throw new IOException("No se pudo cifrar o descifrar la conexión", e);
        }
    }

    static int parametros(String sql) {

        String[] trozos = sql.split("'", -1);
        int total = 0;

        for (int i = 0; i < trozos.length; i += 2) {
            total += (int) trozos[i].chars().filter(c -> c == '?').count();
        }

        return total;
    }

    private static String unir(String sql, Object[] valores) {

        String[] trozos = sql.split("'", -1);
        StringBuilder salida = new StringBuilder();
        int usados = 0;

        for (int i = 0; i < trozos.length; i++) {

            if (i > 0) {
                salida.append('\'');
            }

            // Los trozos pares están fuera de las comillas: solo ahí un ? es un valor
            for (char c : trozos[i].toCharArray()) {

                if (c != '?' || i % 2 == 1) {
                    salida.append(c);
                    continue;
                }

                if (usados == valores.length) {
                    throw new IllegalArgumentException("El número de ? no coincide con el de valores");
                }

                salida.append(' ').append(literal(valores[usados++])).append(' ');
            }
        }

        if (usados != valores.length) {
            throw new IllegalArgumentException("El número de ? no coincide con el de valores");
        }

        return salida.toString();
    }

    private static String literal(Object valor) {

        if (valor == null) {
            return "NULL";
        }

        if (valor instanceof String texto) {
            return "'" + texto.replace("'", "''") + "'";
        }

        if (valor instanceof Boolean || valor instanceof Integer || valor instanceof Long
                || valor instanceof Double numero && Double.isFinite(numero)) {
            return valor.toString();
        }

        if (valor instanceof BigDecimal numero) {
            return numero.toPlainString();
        }

        if (valor instanceof byte[] bytes) {
            return "'\\x" + HexFormat.of().formatHex(bytes) + "'";
        }

        throw new IllegalArgumentException(
                "Valor no admitido: usa String, Integer, Long, Double, BigDecimal, Boolean, byte[] o null");
    }

    // Una línea por valor JSON: las columnas y las filas de un SELECT, o los mensajes de lo demás
    private static Tabla leerTabla(String texto) {

        List<String> lineas = Arrays.stream(texto.split("\n")).filter(linea -> !linea.isEmpty()).toList();

        if (!texto.startsWith("[")) {
            StringBuilder mensaje = new StringBuilder();
            lineas.forEach(linea -> mensaje.append(cadena(linea)));
            return new Tabla(null, List.of(), mensaje.toString());
        }

        List<Columna> columnas = elementos(lineas.get(0)).stream().map(GeraSQL::elementos)
                .map(c -> new Columna(cadena(c.get(0)), cadena(c.get(1)))).toList();
        List<Object[]> filas = new ArrayList<>();

        for (String linea : lineas.subList(1, lineas.size())) {

            List<String> valores = elementos(linea);
            Object[] fila = new Object[valores.size()];

            for (int k = 0; k < fila.length; k++) {
                fila[k] = convertir(valores.get(k), columnas.get(k).tipo());
            }

            filas.add(fila);
        }

        return new Tabla(columnas, filas, "");
    }

    private static Object convertir(String valor, String tipo) {

        if (valor.equals("null")) {
            return null;
        }

        return switch (tipo) {
            case "INT" -> Integer.valueOf(valor);
            case "BIGINT" -> Long.valueOf(valor);
            case "FLOAT" -> Double.valueOf(valor);
            case "BOOL" -> Boolean.valueOf(valor);
            case "BLOB" -> HexFormat.of().parseHex(cadena(valor).substring(2));
            case "JSON" -> valor;
            default -> valor.startsWith("\"") ? cadena(valor) : valor;
        };
    }

    // Los elementos de una lista JSON, cada uno tal como está escrito
    private static List<String> elementos(String lista) {

        List<String> salida = new ArrayList<>();
        int nivel = 0;
        int inicio = 1;
        boolean entreComillas = false;

        for (int i = 0; i < lista.length(); i++) {

            char c = lista.charAt(i);

            if (entreComillas) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    entreComillas = false;
                }
                continue;
            }

            switch (c) {
                case '"' -> entreComillas = true;
                case '[', '{' -> nivel++;
                case ']', '}' -> nivel--;
                default -> { }
            }

            if (c == ',' && nivel == 1 || nivel == 0) {
                salida.add(lista.substring(inicio, i));
                inicio = i + 1;
            }
        }

        return salida;
    }

    private static String cadena(String json) {

        StringBuilder salida = new StringBuilder();

        for (int i = 1; i < json.length() - 1; i++) {

            char c = json.charAt(i);

            if (c != '\\') {
                salida.append(c);
                continue;
            }

            c = json.charAt(++i);

            switch (c) {
                case 'n' -> salida.append('\n');
                case 't' -> salida.append('\t');
                case 'r' -> salida.append('\r');
                case 'b' -> salida.append('\b');
                case 'f' -> salida.append('\f');
                case 'u' -> {
                    salida.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> salida.append(c);
            }
        }

        return salida.toString();
    }

    // El certificado no lo firma ninguna autoridad: lo que identifica al servidor es la huella
    private record PorHuella(String huella) implements X509TrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] cadena, String tipo) throws CertificateException {
            throw new CertificateException("Solo se admiten servidores");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] cadena, String tipo) throws CertificateException {

            String recibida;

            try {
                recibida = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cadena[0].getEncoded()));
            } catch (GeneralSecurityException e) {
                throw new CertificateException(e);
            }

            if (!recibida.equals(huella)) {
                throw new CertificateException("Huella desconocida. La del servidor es " + recibida);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
