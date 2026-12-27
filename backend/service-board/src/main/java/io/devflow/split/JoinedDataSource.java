package io.devflow.split;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Lets the transport store work inside an open Spring transaction, which then commits or rolls back for it.
 * Without a transaction it hands out ordinary connections.
 */
final class JoinedDataSource extends DelegatingDataSource {
    JoinedDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) return super.getConnection();
        DataSource target = obtainTargetDataSource();
        Connection connection = DataSourceUtils.getConnection(target);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                    boolean plain = arguments == null || arguments.length == 0;
                    switch (method.getName()) {
                        case "close" -> {
                            DataSourceUtils.releaseConnection(connection, target);
                            return null;
                        }
                        // The store throws after a rollback, and that rolls the whole transaction back.
                        case "commit", "setAutoCommit" -> {
                            return null;
                        }
                        case "rollback" -> {
                            if (plain) return null;
                        }
                        default -> { }
                    }
                    try {
                        return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failed) {
                        throw failed.getCause();
                    }
                });
    }
}
