# Design decisions

Each record says what was decided, why, and what was given up. They are short on purpose: the
reasoning matters more than the prose.

| # | Decision |
| --- | --- |
| [0001](0001-spring-owns-money-python-owns-maths.md) | Spring owns the money, Python owns the maths |
| [0002](0002-redis-streams-instead-of-kafka.md) | Redis Streams instead of Kafka |
| [0003](0003-asynchronous-proposals.md) | Proposals are asynchronous (202 + worker) |
| [0004](0004-per-lot-convex-qp.md) | A per-lot convex QP, solved with cvxpy |
| [0005](0005-pessimistic-locks-and-versions.md) | Pessimistic locks in a fixed order, plus versions for stale proposals |
| [0006](0006-own-jwt-roles-not-entra.md) | Roles in our own JWT, not Entra ID |
| [0007](0007-wash-sales-adjust-basis.md) | Wash sales adjust basis by default; blocking is a policy |
| [0008](0008-shrinkage-by-default.md) | Ledoit-Wolf shrinkage as the default risk model |
| [0010](0010-quantum-safe-records-and-tls.md) | Quantum-safe signed records (ML-DSA) and HTTPS (ML-KEM hybrid) |
| [0011](0011-post-quantum-links-inside-the-stack.md) | Post-quantum TLS (ML-KEM + ML-DSA) on every link inside the stack |
| [0012](0012-signed-results-and-messages.md) | The services sign their results and queue messages with ML-DSA |
| [0013](0013-hybrid-signatures-and-the-last-plain-links.md) | Hybrid ML-DSA + Ed25519 signatures, and post-quantum TLS on the last plain links |
