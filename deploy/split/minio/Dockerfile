# Attachment storage of compose.split.web.yml. The binaries and their checksums are those of
# backend/app/src/test/resources/minio, which local Compose and the monolith tests use.
FROM alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
RUN set -eu; \
    case "$(uname -m)" in \
      x86_64) arch=amd64; server_sha=bd3a3e65c48d35613fe1c556e77a18bccb8aee911b6293ca5f6112f73376c105 ;; \
      aarch64) arch=arm64; server_sha=b830c0862eadd2adb0db07118858fb917ac8002a9fde7a8eb0cc5234699ba40d ;; \
      *) echo "Unsupported MinIO architecture" >&2; exit 1 ;; \
    esac; \
    server=RELEASE.2024-05-10T01-41-38Z; \
    cd /usr/local/bin; \
    wget -qO minio "https://github.com/minio/minio/releases/download/$server/minio.linux-$arch.$server"; \
    echo "$server_sha  minio" | sha256sum -c -; \
    chmod 755 minio; \
    mkdir /data; \
    chown 10001:10001 /data
USER 10001:10001
ENV HOME=/tmp
# A top-level directory is a bucket, so no client needs the root credentials to create it.
ENTRYPOINT ["sh", "-ec", "mkdir -p /data/devflow-attachments && exec minio server /data --address :9000 --console-address 127.0.0.1:9001 --certs-dir /tmp/certs"]
