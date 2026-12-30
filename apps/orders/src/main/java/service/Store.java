package service;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import javax.sql.DataSource;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** PostgreSQL: a bounded pool, and the migrations. */
@Configuration(proxyBeanMethods = false)
class Store {

    /** Closed by Spring after the last request. It connects when it is used first. */
    @Bean
    static HikariDataSource dataSource(Settings settings) {
        return connect(settings.databaseUrl());
    }

    /** The start fails when the database does not answer, so that a version that cannot reach it never gets ready. */
    @Bean
    static SmartLifecycle databaseAnswers(DataSource database) {
        return new SmartLifecycle() {
            private volatile boolean running;

            @Override
            public void start() {
                try (var _ = database.getConnection()) {
                    running = true;
                } catch (SQLException exception) {
                    throw new IllegalStateException("cannot reach the database", exception);
                }
            }

            @Override
            public void stop() {
                running = false;
            }

            @Override
            public boolean isRunning() {
                return running;
            }

            // Before the server listens.
            @Override
            public int getPhase() {
                return 0;
            }
        };
    }

    static HikariDataSource connect(String url) {
        var config = new HikariConfig();
        // The driver takes user and password apart from the address. An error must not have them.
        try {
            var uri = URI.create(url);
            var user = uri.getRawUserInfo().split(":", 2);
            config.setJdbcUrl("jdbc:postgresql://%s:%d%s".formatted(uri.getHost(), uri.getPort(), uri.getPath()));
            config.setUsername(URLDecoder.decode(user[0], StandardCharsets.UTF_8));
            config.setPassword(URLDecoder.decode(user[1], StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | NullPointerException | ArrayIndexOutOfBoundsException _) {
            throw new Settings.SettingsException(
                    "DATABASE_URL is not like postgresql://<user>:<password>@<host>:<port>/<database>");
        }
        // Of one pod. Postgres takes 100, and a canary doubles the pods.
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(1);
        // A connection is not kept for ever: the database can move behind its name.
        config.setMaxLifetime(Duration.ofMinutes(30).toMillis());
        config.setIdleTimeout(Duration.ofMinutes(5).toMillis());
        // A request fails rather than wait longer for a connection.
        config.setConnectionTimeout(Duration.ofSeconds(5).toMillis());
        config.setInitializationFailTimeout(-1);
        return new HikariDataSource(config);
    }

    /**
     * Applies the files of migrations/ that the database does not have yet, by name. During a canary and after a
     * rollback the version before runs on the new schema: a migration only adds. What nothing uses any more goes in a
     * later release.
     */
    static void migrate(DataSource database) throws SQLException, IOException {
        var files = new PathMatchingResourcePatternResolver().getResources("classpath:migrations/*.sql");
        Arrays.sort(files, Comparator.comparing(Resource::getFilename));
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            // One at a time; the lock ends with the transaction.
            execute(connection, "SELECT pg_advisory_xact_lock(1)");
            execute(connection, """
                    CREATE TABLE IF NOT EXISTS migrations
                      (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())""");
            for (var file : files) {
                if (isNew(connection, file)) {
                    execute(connection, file.getContentAsString(StandardCharsets.UTF_8));
                }
            }
            connection.commit();
        }
    }

    private static boolean isNew(Connection connection, Resource file) throws SQLException {
        try (var insert =
                connection.prepareStatement("INSERT INTO migrations (name) VALUES (?) ON CONFLICT DO NOTHING")) {
            insert.setString(1, file.getFilename());
            return insert.executeUpdate() == 1;
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
