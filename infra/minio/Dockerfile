FROM alpine:3.23
ADD --checksum=sha256:7c5bd8512c6e966455b1d198209358b2d191c77a83ab377c4073281065fb855f https://github.com/minio/minio/releases/download/RELEASE.2025-09-07T16-13-09Z/minio.linux-amd64.RELEASE.2025-09-07T16-13-09Z /usr/local/bin/minio
RUN chmod 0755 /usr/local/bin/minio && mkdir /data && chown 10001:10001 /data
ENV HOME=/data
USER 10001:10001
ENTRYPOINT ["/usr/local/bin/minio"]
