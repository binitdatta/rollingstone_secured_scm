package com.rollingstone.test.containers;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Locates the repository root (the directory holding {@code infra/images.env}) from the test working directory, so
 * tests use the same pinned images and infrastructure files as the Compose stack.
 *
 * <p>Implements: ADR-0001 §6.
 */
public final class RepositoryRoot {

    private RepositoryRoot() {
    }

    public static Path find() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("infra/images.env"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot find infra/images.env above " + System.getProperty("user.dir"));
    }

    public static Path resolve(String relative) {
        return find().resolve(relative);
    }
}
