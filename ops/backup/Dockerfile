# The backup job: pg_dump from Postgres 18, encrypted with age to a post-quantum recipient.
# age 1.3+ makes hybrid ML-KEM-768 + X25519 keys (age-keygen -pq); built from source, pinned.
FROM golang:1.25-alpine AS age
ARG AGE_VERSION=v1.4.0
RUN CGO_ENABLED=0 go install "filippo.io/age/cmd/...@${AGE_VERSION}"

FROM postgres:18-alpine
COPY --from=age /go/bin/age /go/bin/age-keygen /usr/local/bin/
COPY backup.sh restore.sh drill.sh make-backup-key.sh /usr/local/bin/
ENTRYPOINT ["/usr/local/bin/backup.sh"]
