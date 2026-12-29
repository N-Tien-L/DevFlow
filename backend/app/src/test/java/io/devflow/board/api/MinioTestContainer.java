package io.devflow.board.api;

import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

final class MinioTestContainer {

    // Both classes use the same lazy image build. Each container gets its own data directory.
    private static final ImageFromDockerfile IMAGE = new ImageFromDockerfile()
            .withFileFromClasspath("Dockerfile", "minio/Dockerfile");

    private MinioTestContainer() {
    }

    static GenericContainer<?> create(String accessKey, String secretKey) {
        return new GenericContainer<>(IMAGE)
                .withEnv("MINIO_ROOT_USER", accessKey)
                .withEnv("MINIO_ROOT_PASSWORD", secretKey)
                .withCommand("server /data")
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000)
                        .withStartupTimeout(Duration.ofMinutes(2)));
    }
}
