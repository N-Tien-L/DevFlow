package io.devflow.split;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.metrics.micrometer.MicrometerMetricsTrackerFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.BaseCallback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/** One fixed owner per executable. Migration jobs exit without starting HTTP. */
final class Database {
    static HikariDataSource openRuntimeDataSource(String owner, int pool) throws Exception {
        String role = owner + "_runtime";
        var config = new HikariConfig();
        if (!setting("DB_NAME", "devflow_" + owner).equals("devflow_" + owner)) {
            throw new IllegalStateException("Invalid database identity");
        }
        String host = setting("DB_HOST", "postgres");
        String tls = setting("DB_SSLMODE", "disable");
        if (!host.matches("[a-zA-Z0-9.-]+") || !tls.matches("disable|verify-full")) {
            throw new IllegalArgumentException("Invalid database host or SSL mode");
        }
        int port = positiveSetting("DB_PORT", 5432, 65535);
        config.setJdbcUrl("jdbc:postgresql://" + host + ":" + port + "/devflow_" + owner);
        config.addDataSourceProperty("sslmode", tls);
        if (tls.equals("verify-full")) {
            config.addDataSourceProperty("sslrootcert", setting("DB_SSLROOTCERT", "/run/secrets/db_ca"));
        }
        config.addDataSourceProperty("connectTimeout", "4");
        config.addDataSourceProperty("socketTimeout", "30");
        config.addDataSourceProperty("logServerErrorDetail", "false");
        config.setUsername(role);
        config.setPassword(Files.readString(Path.of(setting("DB_PASSWORD_FILE", "/run/secrets/db_password"))).strip());
        config.setMaximumPoolSize(pool);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(4000);
        return new HikariDataSource(config);
    }

    static void launch(String owner, int pool, String[] args) throws Exception {
        launch(owner, pool, args, (data, beans) -> {});
    }

    static void launch(String owner, int pool, String[] args,
            BiConsumer<DataSource, SingletonBeanRegistry> configure) throws Exception {
        boolean migrate = args.length == 1 && args[0].equals("migrate");
        if (args.length != 0 && !migrate) throw new IllegalArgumentException("Unexpected command");
        String role = owner + (migrate ? "_migration" : "_runtime");
        var config = new HikariConfig();
        if (!setting("DB_NAME", "devflow_" + owner).equals("devflow_" + owner)) {
            throw new IllegalStateException("Invalid database identity");
        }
        String host = setting("DB_HOST", "postgres");
        String tls = setting("DB_SSLMODE", "disable");
        if (!host.matches("[a-zA-Z0-9.-]+") || !tls.matches("disable|verify-full")) {
            throw new IllegalArgumentException("Invalid database host or SSL mode");
        }
        int port = positiveSetting("DB_PORT", 5432, 65535);
        int maxPool = migrate ? 3 : positiveSetting("DB_POOL_SIZE", pool, pool);
        config.setJdbcUrl("jdbc:postgresql://" + host + ":" + port + "/devflow_" + owner);
        config.addDataSourceProperty("sslmode", tls);
        if (tls.equals("verify-full")) {
            config.addDataSourceProperty("sslrootcert", setting("DB_SSLROOTCERT", "/run/secrets/db_ca"));
        }
        config.addDataSourceProperty("connectTimeout", "4");
        config.addDataSourceProperty("socketTimeout", "30");
        config.addDataSourceProperty("logServerErrorDetail", "false");
        config.setUsername(role);
        config.setPassword(Files.readString(Path.of(setting("DB_PASSWORD_FILE", "/run/secrets/db_password"))).strip());
        config.setMaximumPoolSize(maxPool);
        config.setPoolName(owner);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(4000);
        var data = new HikariDataSource(config);

        try {
            if (!ready(data, owner, role)) throw new IllegalStateException("Invalid database identity or extensions");
            var flyway = configureFlyway(data, "classpath:db/migration");
            if (migrate) {
                flyway.migrate();
                flyway.validate();
                return;
            }
            flyway.validate();
            if (flyway.info().current() == null) throw new IllegalStateException("Missing owned history");
            org.slf4j.LoggerFactory.getLogger(Database.class).info("Runtime pool limit {}", data.getMaximumPoolSize());
            Management.start(owner, () -> ready(data, owner, role), data::close, runtime(data, configure));
        } catch (RuntimeException failure) {
            data.close();
            throw failure;
        } finally {
            if (migrate) data.close();
        }
    }

    /** What a running service adds to the shared wiring for its pool. */
    static Consumer<SingletonBeanRegistry> runtime(HikariDataSource data,
            BiConsumer<DataSource, SingletonBeanRegistry> configure) {
        return beans -> {
            data.setMetricsTrackerFactory(new MicrometerMetricsTrackerFactory(Management.meters(beans)));
            configure.accept(data, beans);
        };
    }

    private static String setting(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static int positiveSetting(String name, int fallback, int max) {
        int value = Integer.parseInt(setting(name, Integer.toString(fallback)));
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid " + name);
        return value;
    }

    static Flyway configureFlyway(DataSource data, String... locations) {
        return Flyway.configure().dataSource(data).defaultSchema("history")
                .locations(locations).baselineOnMigrate(false).createSchemas(false)
                .cleanDisabled(true).failOnMissingLocations(true)
                .callbacks(new BaseCallback() {
                    @Override
                    public boolean supports(Event event, Context context) {
                        return event == Event.BEFORE_EACH_MIGRATE;
                    }

                    @Override
                    public void handle(Event event, Context context) {
                        try (var statement = context.getConnection().createStatement()) {
                            statement.execute("SET LOCAL search_path TO public");
                        } catch (SQLException e) {
                            throw new IllegalStateException("Cannot select domain schema", e);
                        }
                    }
                }).load();
    }

    static boolean ready(DataSource data, String owner, String role) {
        try (var connection = data.getConnection();
             var statement = connection.prepareStatement("""
                     SELECT current_database() = ? AND current_user = ?
                       AND EXISTS (SELECT FROM pg_extension WHERE extname = 'pgcrypto')
                       AND (? <> 'board' OR EXISTS (SELECT FROM pg_extension WHERE extname = 'pg_trgm'))
                     """)) {
            statement.setString(1, "devflow_" + owner);
            statement.setString(2, role);
            statement.setString(3, owner);
            statement.setQueryTimeout(2);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        } catch (SQLException unavailable) {
            return false;
        }
    }
}
