package com.gerasql.conector;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

// Las interfaces de JDBC tienen cientos de métodos. Cada clase escribe solo los que admite, con el mismo
// nombre y parámetros; los demás responden que no se admiten
final class Puente {

    private Puente() {
    }

    static <T> T crear(Class<T> tipo, Object destino) {
        return tipo.cast(Proxy.newProxyInstance(Puente.class.getClassLoader(), new Class<?>[]{tipo},
                (proxy, metodo, args) -> llamar(tipo, destino, proxy, metodo, args)));
    }

    private static Object llamar(Class<?> tipo, Object destino, Object proxy, Method metodo, Object[] args) throws Throwable {

        String nombre = metodo.getName();

        switch (nombre) {
            case "equals" -> {
                return proxy == args[0];
            }
            case "hashCode" -> {
                return System.identityHashCode(proxy);
            }
            case "toString" -> {
                return "GeraSQL " + tipo.getSimpleName();
            }
            case "isWrapperFor" -> {
                return ((Class<?>) args[0]).isInstance(proxy);
            }
            case "unwrap" -> {
                if (((Class<?>) args[0]).isInstance(proxy)) {
                    return proxy;
                }
                throw new SQLException("No es un " + args[0]);
            }
            default -> {
            }
        }

        Class<?>[] parametros = metodo.getParameterTypes();

        // getInt("id") es getInt(1)
        if (destino instanceof Cursor cursor && nombre.startsWith("get") && parametros.length > 0 && parametros[0] == String.class) {
            parametros[0] = int.class;
            args[0] = cursor.findColumn((String) args[0]);
        }

        for (Class<?> clase = destino.getClass(); clase != Object.class; clase = clase.getSuperclass()) {

            Method propio;

            try {
                propio = clase.getDeclaredMethod(nombre, parametros);
            } catch (NoSuchMethodException e) {
                continue;
            }

            try {
                return propio.invoke(destino, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        if (metodo.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, metodo, args);
        }

        // Lo que no se sabe del servidor: no lo admite, o no se conoce su límite
        if (tipo == DatabaseMetaData.class && metodo.getReturnType() == boolean.class) {
            return Metadatos.ADMITE.contains(nombre);
        }

        if (tipo == DatabaseMetaData.class && metodo.getReturnType() == int.class) {
            return 0;
        }

        throw new SQLFeatureNotSupportedException("GeraSQL no admite " + tipo.getSimpleName() + "." + nombre);
    }
}
