package org.misqzy.flectonesocial.common.storage;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Minimal {@link DataSource} backed directly by an isolated {@link Driver} instance,
 * identical in design to FlectoneGrowth so HikariCP works cleanly with Libby's {@code IsolatedClassLoader}.
 */
public final class DriverBackedDataSource implements DataSource {

    private final Driver driver;
    private final String jdbcUrl;
    private final Properties baseProperties;
    private volatile int loginTimeout;

    public DriverBackedDataSource(Driver driver, String jdbcUrl, Properties properties) {
        this.driver = Objects.requireNonNull(driver, "driver");
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        this.baseProperties = copyProperties(properties);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return connect(copyProperties(baseProperties));
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        Properties props = copyProperties(baseProperties);
        if (username != null) props.setProperty("user", username);
        if (password != null) props.setProperty("password", password);
        return connect(props);
    }

    private Connection connect(Properties props) throws SQLException {
        Connection connection = driver.connect(jdbcUrl, props);
        if (connection == null) {
            throw new SQLException("JDBC driver " + driver.getClass().getName() + " declined URL");
        }
        return connection;
    }

    private static Properties copyProperties(Properties source) {
        Properties copy = new Properties();
        if (source != null) copy.putAll(source);
        return copy;
    }

    @Override
    public PrintWriter getLogWriter() {
        return null;
    }

    @Override
    public void setLogWriter(PrintWriter out) {}

    @Override
    public void setLoginTimeout(int seconds) {
        this.loginTimeout = Math.max(0, seconds);
    }

    @Override
    public int getLoginTimeout() {
        return this.loginTimeout;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface != null && iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("Not a wrapper for " + iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface != null && iface.isInstance(this);
    }
}
