# Keep the server and CLI versions shared by Compose and Testcontainers.
FROM alpine:3.22
RUN set -eu; \
    case "$(uname -m)" in \
      x86_64) arch=amd64; \
        server_sha=bd3a3e65c48d35613fe1c556e77a18bccb8aee911b6293ca5f6112f73376c105; \
        client_sha=360196aa51e7664996abbd3a522bdf4749188744a4d36d9bc0c4068d7dfad9e2 ;; \
      aarch64) arch=arm64; \
        server_sha=b830c0862eadd2adb0db07118858fb917ac8002a9fde7a8eb0cc5234699ba40d; \
        client_sha=3af6501fd9b36780ce6715290f84458480eada7ff4ca4d26a593ec04592bbf3d ;; \
      *) echo "Unsupported MinIO architecture" >&2; exit 1 ;; \
    esac; \
    server=RELEASE.2024-05-10T01-41-38Z; \
    client=RELEASE.2024-05-09T17-04-24Z; \
    cd /usr/local/bin; \
    wget -qO minio "https://github.com/minio/minio/releases/download/$server/minio.linux-$arch.$server"; \
    echo "$server_sha  minio" | sha256sum -c -; \
    wget -qO mc "https://github.com/minio/mc/releases/download/$client/mc.linux-$arch.$client"; \
    echo "$client_sha  mc" | sha256sum -c -; \
    chmod 755 minio mc
ENTRYPOINT ["minio"]
