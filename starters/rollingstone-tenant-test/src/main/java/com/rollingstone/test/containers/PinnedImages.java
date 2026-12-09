package com.rollingstone.test.containers;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import org.testcontainers.utility.DockerImageName;

/**
 * The digest-pinned images from {@code infra/images.env}: the same images the Compose stack runs (ADR-0001 §6).
 *
 * <p>Implements: ADR-0001 §6; docs/plan/PHASE-2-FOUNDATION.md §4.1 "Tests".
 */
public final class PinnedImages {

    private static final Map<String, String> IMAGES = load();

    private PinnedImages() {
    }

    public static DockerImageName mysql() {
        return image("MYSQL_IMAGE").asCompatibleSubstituteFor("mysql");
    }

    public static DockerImageName keycloak() {
        return image("KEYCLOAK_IMAGE");
    }

    public static DockerImageName kafka() {
        return image("KAFKA_IMAGE").asCompatibleSubstituteFor("apache/kafka");
    }

    /** Converts {@code repo:tag@sha256:...} into a digest reference that Testcontainers understands. */
    static DockerImageName image(String key) {
        String value = IMAGES.get(key);
        if (value == null || !value.contains("@sha256:")) {
            throw new IllegalStateException(key + " in infra/images.env must be pinned by digest");
        }
        String[] parts = value.split("@", 2);
        String repository = parts[0];
        int slash = repository.lastIndexOf('/');
        int colon = repository.lastIndexOf(':');
        if (colon > slash) {
            repository = repository.substring(0, colon);
        }
        return DockerImageName.parse(repository + "@" + parts[1]);
    }

    private static Map<String, String> load() {
        Map<String, String> values = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(RepositoryRoot.resolve("infra/images.env"))) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("#") && trimmed.contains("=")) {
                    values.put(trimmed.substring(0, trimmed.indexOf('=')), trimmed.substring(trimmed.indexOf('=') + 1));
                }
            }
        }
        catch (IOException ex) {
            throw new IllegalStateException("Cannot read infra/images.env", ex);
        }
        return values;
    }
}
