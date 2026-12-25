package io.devflow.config;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/** Reject split targets before Flyway or Hibernate creates any database connections. */
public final class ComparisonDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    static final String[] URLS = {"spring.datasource.url", "spring.datasource.hikari.jdbc-url", "spring.flyway.url"};
    private static final String OWNERS = "(auth|board|gitci|ai|notification)";
    private static final Pattern SPLIT = Pattern.compile(
            "(?i)(^|[/=:])(?:devflow_" + OWNERS + "|" + OWNERS + "_(?:runtime|migration))($|[/?&#;])");

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        initializeEnvironment(context.getEnvironment());
    }

    void initializeEnvironment(Environment environment) {
        var binder = Binder.get(environment);
        for (String key : URLS) {
            binder.bind(key, String.class).ifBound(ComparisonDatabase::rejectSplit);
        }
        for (String key : new String[]{"spring.datasource.username", "spring.datasource.hikari.username",
                "spring.flyway.user", "spring.datasource.hikari.data-source-properties.database-name"}) {
            binder.bind(key, String.class).ifBound(ComparisonDatabase::rejectSplit);
        }
        for (String key : new String[]{"PGDATABASE", "PGDBNAME", "PGUSER"}) {
            rejectSplit(environment.getProperty(key, ""));
        }
        binder.bind("spring.datasource.hikari.data-source-properties", Bindable.mapOf(String.class, String.class))
                .ifBound(properties -> properties.forEach((key, value) -> {
                    if (key.replaceAll("[-_]", "").matches("(?i)url|jdbcurl|user(name)?|database(name)?|pg(database|dbname|user)")) {
                        rejectSplit(value);
                    }
                }));
    }

    private static void rejectSplit(String value) {
        String decoded = URLDecoder.decode(value.replaceAll("%(?![0-9A-Fa-f]{2})", "%25"), StandardCharsets.UTF_8);
        if (SPLIT.matcher(decoded.strip()).find()) {
            throw new IllegalStateException("Split databases are forbidden in the comparison application");
        }
    }
}
