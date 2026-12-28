# The backup job: pg_dump from Postgres 18, encrypted with age to a post-quantum recipient.
# age 1.3+ makes hybrid ML-KEM-768 + X25519 keys (age-keygen -pq); built from source, pinned.
FROM golang:1.25-alpine AS age
ARG AGE_VERSION=v1.4.0
RUN CGO_ENABLED=0 go install "filippo.io/age/cmd/...@${AGE_VERSION}"

FROM postgres:18-alpine
# gosu is only for the server's entrypoint, which this job never runs; the base image ships it built
# with an old Go (Trivy flags its crypto/tls), so drop it.
RUN rm -f /usr/local/bin/gosu
COPY --from=age /go/bin/age /go/bin/age-keygen /usr/local/bin/
COPY backup.sh restore.sh drill.sh make-backup-key.sh /usr/local/bin/
ENTRYPOINT ["/usr/local/bin/backup.sh"]
