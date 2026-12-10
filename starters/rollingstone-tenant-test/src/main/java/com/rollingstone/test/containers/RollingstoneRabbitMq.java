package com.rollingstone.test.containers;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.rabbitmq.client.ConnectionFactory;

/**
 * One RabbitMQ container per test JVM, from the pinned image, with the topology, users and permissions of
 * {@code infra/rabbitmq/definitions.json.tmpl} loaded at boot: the same file the Compose stack and
 * {@code infra/local/native/setup.sh rabbitmq} use. Passwords are generated per run and registered with the log
 * leak scanner. Because definitions are loaded at boot, the broker seeds neither the "guest" user nor the "/" vhost.
 *
 * <p>Implements: ADR-0005; DEV-13; ADR-0001 §6; WMS §17; FEDRAMP §8 "Messaging", §12 "Messaging".
 */
public final class RollingstoneRabbitMq {

    public static final String BUSINESS_VHOST = "rollingstone";
    public static final String AUDIT_VHOST = "rollingstone-audit";
    public static final String ADMIN_USER = "rollingstone-broker-admin";

    private static final String TEMPLATE = "infra/rabbitmq/definitions.json.tmpl";
    private static final String CONFIG = "infra/rabbitmq/rollingstone.conf";

    private static GenericContainer<?> container;
    private static Map<String, String> passwords;

    private RollingstoneRabbitMq() {
    }

    public static synchronized GenericContainer<?> container() {
        if (container == null) {
            String template = read(TEMPLATE);
            Map<String, String> generated = new LinkedHashMap<>();
            Matcher matcher = Pattern.compile("@@([A-Z_]+)@@").matcher(template);
            while (matcher.find()) {
                generated.computeIfAbsent(matcher.group(1), name -> TestSecrets.password());
            }
            String definitions = template;
            for (Map.Entry<String, String> entry : generated.entrySet()) {
                definitions = definitions.replace("@@" + entry.getKey() + "@@", entry.getValue());
            }
            GenericContainer<?> rabbit = new GenericContainer<>(PinnedImages.rabbitmq())
                    .withExposedPorts(5672)
                    .withCopyToContainer(Transferable.of(definitions), "/etc/rabbitmq/definitions.json")
                    .withCopyToContainer(Transferable.of(read(CONFIG)), "/etc/rabbitmq/conf.d/20-rollingstone.conf")
                    .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
            rabbit.start();
            passwords = Map.copyOf(generated);
            container = rabbit;
        }
        return container;
    }

    public static String host() {
        return container().getHost();
    }

    public static int port() {
        return container().getMappedPort(5672);
    }

    /** The generated password for a template placeholder, e.g. {@code RABBITMQ_INVENTORY_PASSWORD}. */
    public static String password(String placeholder) {
        container();
        String value = passwords.get(placeholder);
        if (value == null) {
            throw new IllegalArgumentException("No placeholder @@" + placeholder + "@@ in " + TEMPLATE);
        }
        return value;
    }

    /** A client connection factory for one user and vhost (for tests that act as a consumer or check permissions). */
    public static ConnectionFactory connectionFactory(String username, String password, String vhost) {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(host());
        factory.setPort(port());
        factory.setUsername(username);
        factory.setPassword(password);
        factory.setVirtualHost(vhost);
        return factory;
    }

    /** The broker administrator: tests only, to read streams and queues the way a consumer would. */
    public static ConnectionFactory adminConnectionFactory(String vhost) {
        return connectionFactory(ADMIN_USER, password("RABBITMQ_ADMIN_PASSWORD"), vhost);
    }

    private static String read(String path) {
        try {
            return Files.readString(RepositoryRoot.resolve(path));
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + path, ex);
        }
    }
}
