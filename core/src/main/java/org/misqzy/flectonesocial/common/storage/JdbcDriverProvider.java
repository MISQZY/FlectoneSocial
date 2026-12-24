package org.misqzy.flectonesocial.common.storage;

import java.sql.Driver;

/**
 * Resolves JDBC {@link Driver} instances (either from classpath in tests or via Libby in production).
 */
@FunctionalInterface
public interface JdbcDriverProvider {

    JdbcDriverProvider CLASSPATH = type -> {
        Class<?> driverClass = Class.forName(driverClassName(type));
        return (Driver) driverClass.getDeclaredConstructor().newInstance();
    };

    Driver load(StorageType type) throws Exception;

    static String driverClassName(StorageType type) {
        return switch (type) {
            case H2 -> "org.h2.Driver";
            case MYSQL -> "com.mysql.cj.jdbc.Driver";
            case MARIADB -> "org.mariadb.jdbc.Driver";
        };
    }
}
