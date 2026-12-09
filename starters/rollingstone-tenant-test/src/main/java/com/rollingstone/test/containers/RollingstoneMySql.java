package com.rollingstone.test.containers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * One MySQL 8.4 container per test JVM, from the pinned image. Connections use TLS (MySQL 8.4 generates its server
 * certificate at initialization) because the test JVM runs BC-FIPS approved-only, exactly like the services, and
 * MySQL's non-TLS password exchange would need RSA-OAEP with SHA-1.
 *
 * <p>Implements: docs/plan/PHASE-2-FOUNDATION.md §2.3 "Test environment", §4.1 "Tests"; DEV-01; FEDRAMP §7.
 */
public final class RollingstoneMySql {

    /** Production: VERIFY_IDENTITY against the environment CA. Tests: encrypted, approved TLS versions. */
    public static final String TLS_PARAMETERS = "sslMode=REQUIRED&tlsVersions=TLSv1.3,TLSv1.2";

    private static final String ROOT_PASSWORD = TestSecrets.password();
    private static GenericContainer<?> container;

    private RollingstoneMySql() {
    }

    public static synchronized GenericContainer<?> container() {
        if (container == null) {
            GenericContainer<?> mysql = new GenericContainer<>(PinnedImages.mysql())
                    .withExposedPorts(3306)
                    .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASSWORD)
                    .withCommand("--sql-generate-invisible-primary-key=OFF", "--character-set-server=utf8mb4",
                            "--collation-server=utf8mb4_unicode_ci", "--require-secure-transport=ON")
                    .waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*", 1)
                            .withStartupTimeout(Duration.ofMinutes(3)));
            mysql.start();
            container = mysql;
        }
        return container;
    }

    public static String jdbcUrl(String schema) {
        GenericContainer<?> mysql = container();
        return "jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306) + "/" + (schema == null ? "" : schema)
                + "?" + TLS_PARAMETERS;
    }

    public static Connection rootConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(null), "root", ROOT_PASSWORD);
    }

    /** Test-only credentials for a provisioned schema owner. */
    public record Credentials(String username, String password) {
    }

    /**
     * Creates a schema and a user owning only that schema, for fixture applications. Services use the least-privilege
     * users from {@code infra/local/mysql} instead (DEV-02 control 4).
     */
    public static Credentials provisionSchemaOwner(String schema, String username) {
        String password = TestSecrets.password();
        executeAsRoot("CREATE DATABASE IF NOT EXISTS `" + schema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci",
                "CREATE USER IF NOT EXISTS '" + username + "'@'%' IDENTIFIED BY '" + password + "' REQUIRE SSL",
                "GRANT ALL PRIVILEGES ON `" + schema + "`.* TO '" + username + "'@'%'");
        return new Credentials(username, password);
    }

    private static final java.util.Map<String, java.util.Map<String, String>> PROVISIONED = new java.util.HashMap<>();

    /**
     * Applies a users template such as {@code infra/local/mysql/rollingstone-users.sql.tmpl}, the same file the Compose
     * stack uses, replacing each {@code @@NAME@@} placeholder with a generated password. Runs once per JVM per template.
     *
     * @return placeholder name to generated password
     */
    public static synchronized java.util.Map<String, String> provisionFromTemplate(String repositoryRelativePath) {
        return PROVISIONED.computeIfAbsent(repositoryRelativePath, path -> {
            String template;
            try {
                template = java.nio.file.Files.readString(RepositoryRoot.resolve(path));
            }
            catch (java.io.IOException ex) {
                throw new IllegalStateException("Cannot read " + path, ex);
            }
            java.util.Map<String, String> passwords = new java.util.LinkedHashMap<>();
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("@@([A-Z_]+)@@").matcher(template);
            while (matcher.find()) {
                passwords.computeIfAbsent(matcher.group(1), name -> TestSecrets.password());
            }
            String sql = template.replaceAll("(?m)^--.*$", "");
            for (java.util.Map.Entry<String, String> entry : passwords.entrySet()) {
                sql = sql.replace("@@" + entry.getKey() + "@@", entry.getValue());
            }
            executeAsRoot(java.util.Arrays.stream(sql.split(";")).map(String::trim).filter(statement -> !statement.isEmpty())
                    .toArray(String[]::new));
            return java.util.Map.copyOf(passwords);
        });
    }

    /** Opens a connection as the given user (for least-privilege tests). */
    public static Connection connectionAs(String schema, String username, String password) throws SQLException {
        return DriverManager.getConnection(jdbcUrl(schema), username, password);
    }

    /** Runs administrative SQL as root (schema and user provisioning in tests). */
    public static void executeAsRoot(String... statements) {
        try (Connection connection = rootConnection(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
        catch (SQLException ex) {
            throw new IllegalStateException("MySQL provisioning failed: " + ex.getMessage(), ex);
        }
    }
}
