package org.qubership.integration.platform.engine.configuration.quartz;

import org.postgresql.ds.PGSimpleDataSource;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.impl.SchedulerRepository;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.utils.ConnectionProvider;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;

public final class PostgresQuartzScheduler implements AutoCloseable {
    private static final String SCHEMA = "/org/quartz/impl/jdbcjobstore/tables_postgres.sql";

    private final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17.2");
    private final String name = "snapshot-scheduler-" + UUID.randomUUID();

    public void start() throws Exception {
        postgres.start();
        try (Connection connection = postgres.createConnection("");
                Statement statement = connection.createStatement();
                InputStream schema = Objects.requireNonNull(getClass().getResourceAsStream(SCHEMA))) {
            statement.execute("create schema engine");
            statement.execute("set search_path to engine");
            statement.execute(new String(schema.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    public Scheduler createScheduler(int workers) throws SchedulerException {
        return createScheduler(workers, QuartzSchedulerProvider.getSchedulerProperties(name));
    }

    Scheduler createScheduler(int workers, Class<? extends JobStoreTX> store) throws SchedulerException {
        Properties props = QuartzSchedulerProvider.getSchedulerProperties(name);
        props.setProperty("org.quartz.jobStore.class", store.getName());
        return createScheduler(workers, props);
    }

    private Scheduler createScheduler(int workers, Properties props) throws SchedulerException {
        String instanceId = UUID.randomUUID().toString();
        String source = "quartz-test-" + instanceId;
        String prefix = "org.quartz.dataSource." + source;
        props.setProperty("org.quartz.scheduler.instanceId", instanceId);
        props.setProperty("org.quartz.threadPool.threadCount", Integer.toString(workers));
        props.setProperty("org.quartz.jobStore.dataSource", source);
        props.remove("org.quartz.dataSource.configs.connectionProvider.class");
        props.setProperty(prefix + ".connectionProvider.class", JdbcProvider.class.getName());
        props.setProperty(prefix + ".url", postgres.getJdbcUrl());
        props.setProperty(prefix + ".username", postgres.getUsername());
        props.setProperty(prefix + ".password", postgres.getPassword());

        Scheduler scheduler = new StdSchedulerFactory(props).getScheduler();
        // Keep the database cluster name while allowing another instance in this JVM.
        SchedulerRepository.getInstance().remove(name);
        return scheduler;
    }

    @Override
    public void close() {
        postgres.stop();
    }

    public static final class JdbcProvider implements ConnectionProvider {
        private final PGSimpleDataSource dataSource = new PGSimpleDataSource();

        public void setUrl(String url) {
            dataSource.setUrl(url);
        }

        public void setUsername(String username) {
            dataSource.setUser(username);
        }

        public void setPassword(String password) {
            dataSource.setPassword(password);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return dataSource.getConnection();
        }

        @Override
        public void shutdown() {
        }

        @Override
        public void initialize() {
        }
    }
}
