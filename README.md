# EventFlow — Guest Service

**Guest Service** is a Java 21 / Spring Boot 4.1.3 cloud-native microservice in the **EventFlow** platform.

It owns **event guest lists, RFC-4180 CSV bulk import, RSVP status tracking, and day-of attendance check-in**. Guests do not need EventFlow accounts. For every read, write, statistics, or import request, Guest Service verifies organizer ownership against **Event Service** through a fault-tolerant, fail-closed Resilience4j HTTP client.

---

## Table of Contents

1. [Architecture Overview](#architecture-overview)
2. [Project Structure & What Does What](#project-structure--what-does-what)
3. [Used Features & Cloud-Native Best Practices](#used-features--cloud-native-best-practices)
4. [RSO Grading Criteria Implemented (*Kriterij ocenjevanja*)](#rso-grading-criteria-implemented-kriterij-ocenjevanja)
5. [API Contract, Scope Matrix & CSV Format](#api-contract-scope-matrix--csv-format)
6. [Configuration Reference](#configuration-reference)
7. [Local Development, Testing & CI/CD](#local-development-testing--cicd)

---

## Architecture Overview

Guest Service implements **Clean Architecture**, **Database-per-Service**, **Zero-Trust Authorization**, and **Resilience4j Fault Isolation**:

```mermaid
flowchart LR
    Client["Flutter Web / Swagger Client"]
    Gateway["API Gateway - Envoy"]
    UserSvc["User Service :8081 (RS256 JWKS)"]
    EventSvc["Event Service :8082 (/internal/events)"]
    K8sCM["K8s Dynamic ConfigMap"]

    subgraph GuestSvc["Guest Service :8083"]
        Sec["Security Layer (RS256 JWT + Scopes)"]
        Web["Web Layer (GuestController)"]
        Svc["Service Layer (GuestService + GuestCsvParser)"]
        ResClient["ResilientEventOwnershipClient (Retry -> CB -> Bulkhead -> Timeout)"]
        Repo["Repository Layer (Event-Scoped JPA)"]
        DynCfg["Dynamic Config (@RefreshScope)"]
    end

    GuestDB[("PostgreSQL 17: guest_db / guest_prod_db")]

    Client -->|"REST + Bearer JWT"| Gateway
    Gateway --> Sec
    Sec -.->|"Fetch/Cache Public Keys"| UserSvc
    Sec --> Web
    Web --> Svc
    Svc --> ResClient
    ResClient -->|"Ownership Check (Forwarded JWT)"| EventSvc
    Svc --> Repo
    Svc --> DynCfg
    K8sCM -.->|"Live Watch (No Restart)"| DynCfg
    Repo -->|"JDBC + Flyway (guest_app)"| GuestDB
```

### Key Architectural Principles

- **Database-per-Service:** Owns `guest_db` (`guest_prod_db` in production) exclusively. Stores `event_id` as a logical UUID reference only (zero cross-DB foreign keys or shared JPA entities) and enforces `UNIQUE (event_id, normalized_email)` directly in PostgreSQL.
- **Fail-Closed Resilient Ownership Verification:** Every operation verifies that the caller (from JWT `sub`) owns `eventId` via `Event Service`. If Event Service is slow, returning 5xx, or down, the **Retry -> Circuit Breaker -> Bulkhead -> Explicit Timeout** pipeline protects Guest Service from thread exhaustion and fails closed with `503 Service Unavailable` + `Retry-After: 30` (never bypassing authorization).
- **Double Scoping on Individual Guests:** Single-guest reads, updates, and deletions verify event ownership **and** query strictly by `(guestId, eventId)`, preventing cross-event ID enumeration.
- **Clean Architecture (Enforced by ArchUnit):** `web` never accesses `repository` directly; `domain` has zero dependencies on `web`, `service`, or `client`.

---

## Project Structure & What Does What

```text
eventflow-guest-service-1/
├── .github/workflows/ci-cd.yaml           # CI tests (Postgres 17 + Helm lint), dev deploy, manual prod promotion
├── Dockerfile                             # Multi-stage Java 21 JDK build -> non-root JRE runtime (UID 10001)
├── docker-compose.yml                     # Local PostgreSQL 17 database on port 5435
├── pom.xml                                # Spring Boot 4.1.3, Spring Cloud 2025.1.5, Resilience4j, Commons CSV, Springdoc 3.2, ArchUnit
├── helm/                                  # Kubernetes Helm chart (dev & prod environments)
│   ├── Chart.yaml                         # Chart metadata (v0.1.0)
│   ├── values.yaml                        # Shared defaults, JWT/Event URLs, dynamic config defaults, probes
│   ├── values-dev.yaml                    # Dev DB URL/user (guest_db/guest_app), Swagger enabled
│   ├── values-prod.yaml                   # Prod DB URL/user (guest_prod_db/guest_prod_app), 2 replicas, PDB on
│   └── templates/
│       ├── _helpers.tpl                   # Standard Kubernetes label and naming helpers
│       ├── deployment.yaml                # RollingUpdate (maxUnavailable: 0), preStop sleep, securityContext, probes
│       ├── service.yaml                   # ClusterIP Service on port 8083
│       ├── configmap.yaml                 # Static env config (triggers rollout via checksum/config)
│       ├── dynamic-configmap.yaml         # Live-watched dynamic ConfigMap (updates runtime without pod restart)
│       ├── rbac.yaml                      # Dedicated ServiceAccount + namespace-scoped Role/RoleBinding
│       └── pdb.yaml                       # PodDisruptionBudget for high availability in production
└── src/
    ├── main/
    │   ├── java/com/eventflow/guest/
    │   │   ├── GuestServiceApplication.java          # Spring Boot entry point
    │   │   ├── client/
    │   │   │   ├── EventOwnershipClient.java         # Port interface for Event Service ownership verification
    │   │   │   ├── EventOwnershipDto.java            # Response contract from Event Service internal endpoint
    │   │   │   └── ResilientEventOwnershipClient.java # RestClient + Timeouts + Resilience4j CB/Retry/Bulkhead + Micrometer
    │   │   ├── config/
    │   │   │   ├── EventServiceClientProperties.java # Typed timeouts & Resilience4j thresholds (app.event-service.*)
    │   │   │   ├── GuestDynamicProperties.java       # @RefreshScope @Validated runtime settings (app.guests.*)
    │   │   │   ├── JwtProperties.java                # Typed JWT JWKS/issuer/audience settings (app.security.jwt.*)
    │   │   │   ├── OpenApiConfig.java                # Springdoc OpenAPI 3 metadata & Bearer JWT security scheme
    │   │   │   └── SecurityConfig.java               # OAuth2 Resource Server, RS256 decoder, scope mapping, permit rules
    │   │   ├── security/
    │   │   │   ├── AudienceValidator.java            # Validates JWT `aud` contains `eventflow-api`
    │   │   │   └── CurrentOrganizerProvider.java     # Extracts verified organizer UUID & Bearer token from JWT
    │   │   ├── domain/
    │   │   │   ├── GuestEntity.java                  # JPA entity, normalized email helper, RSVP/attendance timestamps, @Version
    │   │   │   ├── RsvpStatus.java                   # Enum: PENDING, CONFIRMED, DECLINED
    │   │   │   └── AttendanceStatus.java             # Enum: NOT_CHECKED_IN, CHECKED_IN, NO_SHOW
    │   │   ├── repository/
    │   │   │   └── GuestRepository.java              # Event-scoped search, batch duplicate check, GROUP BY stats queries
    │   │   ├── service/
    │   │   │   ├── GuestCsvParser.java               # Bounded RFC-4180 CSV parser (BOM, headers/headerless, validation)
    │   │   │   ├── GuestMapper.java                  # Maps GuestEntity -> GuestResponse
    │   │   │   └── GuestService.java                 # CRUD, RSVP/attendance transitions, stats, batch CSV import
    │   │   └── web/
    │   │       ├── GuestController.java              # REST endpoints under /api/events/{eventId}/guests
    │   │       ├── dto/                              # Immutable Java 21 record DTOs (Create/Update/Response/Stats/CsvImport/Page)
    │   │       └── error/                            # Domain/client exceptions + RFC 9457 GlobalExceptionHandler
    │   └── resources/
    │       ├── application.yaml                      # Spring Boot, HikariCP, Virtual Threads, Resilience4j, Actuator, K8s reload
    │       └── db/migration/
    │           ├── V1__create_guests.sql             # Preserved empty placeholder (Azure Flyway checksum compatibility)
    │           └── V2__create_guests_table.sql       # Creates `guests` table, UNIQUE(event_id, normalized_email), indexes
    └── test/java/com/eventflow/guest/
        ├── TestJwtFactory.java                       # Generates real 2048-bit RSA keys, JWKS JSON, and RS256 JWTs
        ├── service/GuestCsvParserTest.java           # Unit tests: BOM, headered/headerless CSV, invalid emails, max rows
        ├── service/GuestServiceTest.java             # Unit tests: CRUD, duplicate emails, quotas, stats, RSVP/check-in, CSV kill switch
        ├── client/ResilientEventOwnershipClientTest.java # Fault-injection tests: 503 retries, Circuit Breaker OPEN, 404 ignore, read timeout
        ├── web/GuestControllerSecurityTest.java      # WebMvc tests: real RS256 JWT checks (401/403/409/503), multipart CSV upload
        ├── CleanArchitectureTest.java                # ArchUnit tests enforcing layer boundaries
        └── GuestServiceIntegrationIT.java            # Full PostgreSQL 17 + Flyway + JWKS + Event Service stub E2E tests
```

---

## Used Features & Cloud-Native Best Practices

| Area | Technology / Mechanism | What It Does |
|---|---|---|
| **Fault Tolerance & Isolation** | Resilience4j (`CircuitBreaker`, `Retry`, `Bulkhead`, `Micrometer`) + explicit HTTP timeouts | Protects Guest Service from Event Service slowdowns/outages: `1s` connect / `2s` read timeouts, exponential backoff + jitter retries on transient `5xx`/network errors, count-based & slow-call Circuit Breaker (ignoring `404`/`403` business responses), Bulkhead concurrency cap (`25`), and fail-closed `503`. |
| **CSV Bulk Import** | Apache Commons CSV (`1.14.1`) + single-batch DB duplicate lookup | Streams UTF-8 (with BOM support) headered or headerless CSVs, enforces dynamic row and byte limits, verifies event ownership **once** (no N+1 calls), deduplicates in-file and existing DB emails idempotently, and returns structured row-level errors. |
| **Database & Migrations** | PostgreSQL 17 + Flyway + JPA `ddl-auto: validate` + `@Version` | Dedicated `guest_db`/`guest_prod_db` schema via `V2__create_guests_table.sql` (preserving `V1`), DB-enforced `UNIQUE (event_id, normalized_email)`, and SQL `GROUP BY` stats aggregation without loading rows into JVM memory. |
| **Security (Zero-Trust)** | Spring Security OAuth2 Resource Server + Nimbus RS256 JWKS | Validates RS256 JWTs (`iss`, `aud`, `exp`, `guests:read` / `guests:write`), forwards verified Bearer token strictly to `EVENT_SERVICE_BASE_URL` (never logged), and scopes every query to the verified event. |
| **Dynamic Configuration** | Spring Cloud Kubernetes Config (`mode: polling`, `15s`, `read-type: SINGLE`, `strategy: refresh`) + `@RefreshScope` | Polls `guest-service-dynamic` via a least-privilege namespace `Role` (`verbs: ["get"]` locked to `resourceNames: ["guest-service-dynamic"]`) so limits and kill switches reload without restarting pods. |
| **Health Probes & Metrics** | Spring Boot Actuator (`/livez`, `/readyz`, `/actuator/prometheus`) | DB-free `/livez` liveness probe (never restarts pods when Event Service or DB has a transient blip), DB-aware `/readyz` readiness probe, and Prometheus metrics including `resilience4j_circuitbreaker_*`, `resilience4j_retry_*`, and `resilience4j_bulkhead_*`. |
| **Zero-Downtime & Hardening** | Java 21 Virtual Threads, `RollingUpdate` (`maxUnavailable: 0`), `preStop` sleep (`5s`), `server.shutdown=graceful`, `PodDisruptionBudget`, non-root UID `10001` | Clean connection draining on deploy/scale-down, restricted container `securityContext`, and high availability in production. |

---

## RSO Grading Criteria Implemented (*Kriterij ocenjevanja*)

Mapping against `[SLO] Navodila za projekt in kriterij ocenjevanja.pdf`:

| Index | Requirement (*Zahteva*) | Mandatory | Weight | Status in Guest Service | How It Is Implemented |
|---:|---|---:|---:|---|---|
| **1** | **Repozitorij** | Da | 2% | Implemented | GitHub repository in `RSOskupina11`, `dev`/`main` branching strategy, complete `README.md`. |
| **2** | **Mikrostoritve in Cloud-native aplikacija** | Da | 5% | Implemented | Independent Spring Boot microservice, synchronous REST integration with Event Service, 12-Factor stateless design, Clean Architecture enforced by `CleanArchitectureTest`, Kubernetes manifests. |
| **3** | **Podatkovna baza za vsako mikrostoritev** | Da | 3% | Implemented | Dedicated PostgreSQL 17 DB/user (`guest_db`/`guest_app`, `guest_prod_db`/`guest_prod_app`), Flyway migrations, logical `event_id` reference with zero cross-DB FKs or queries. |
| **4** | **Dokumentacija** | Da | 3% | Implemented | Architecture diagram, package breakdown, API/CSV/scope docs, resilience & config reference tables in this `README.md`. |
| **5** | **Dokumentacija API** | Ne | 4% | Implemented | Springdoc OpenAPI 3 (`/swagger-ui.html`, `/v3/api-docs`), Bearer JWT security scheme, DTO & multipart CSV schemas, RFC 9457 error responses (`API_DOCS_ENABLED`). |
| **6** | **Cevovod CI/CD** | Ne | 6% | Implemented | `.github/workflows/ci-cd.yaml`: `postgres:17` + `./mvnw clean verify` + Helm lint/template on `dev`/PR; commit-SHA Docker build/push to ACR & dev deploy on `main`; manual promotion to prod. |
| **7** | **Helm charts** | Ne | 5% | Implemented | Parameterized `helm/` chart with `values.yaml`, `values-dev.yaml`, `values-prod.yaml`, dynamic ConfigMap, namespace RBAC, and production PDB. |
| **8** | **Namestitev v oblak** | Da | 6% | Ready / Configured | Wired for Azure AKS (`rso-cluster`), ACR (`eventflow.azurecr.io`), and Azure PostgreSQL Flexible Server (`eventflow-db`) in `eventflow` & `eventflow-prod`. |
| **11** | **Preverjanje zdravja** | Ne | 5% | Implemented | Actuator `/livez` (DB-free liveness), `/readyz` (DB-aware readiness), and `startupProbe` wired in `helm/templates/deployment.yaml`. |
| **13** | **Izolacija in toleranca napak** | Ne | 6% | Implemented | Full Resilience4j pipeline (`CircuitBreaker`, `Retry` with exponential backoff + jitter, `Bulkhead`, explicit connect/read timeouts, fail-closed `503`), verified via `ResilientEventOwnershipClientTest` against a real HTTP fault stub. |
| **14** | **Upravljanje s konfiguracijo** | Ne | 5% | Implemented | Separated static ConfigMap, K8s Secret, env vars, and live-reloaded `guest-service-dynamic-config` (`@RefreshScope` + `@Validated`) with full parameter table below. |
| **20** | **Zbiranje metrik** | Ne | 6% | Implemented (App Side) | Micrometer Prometheus registry exposing `/actuator/prometheus` including Resilience4j Circuit Breaker, Retry, Bulkhead, HTTP, JVM, and HikariCP metrics. |

> **Future Extension Seams (Coordinated with Bojan):**
> - **Public Opaque-Token RSVP:** Ready for a `V3` Flyway migration adding an `invitation_tokens` table (SHA-256 hashed tokens, expiry, revocation) once the Invitation Service contract is finalized.
> - **#18 Event Streaming (NATS JetStream):** Ready for a Transactional Outbox (`outbox_events` table written in the same DB transaction) to publish `GuestAdded.v1` / `GuestRsvpUpdated.v1` events to NATS JetStream.

---

## API Contract, Scope Matrix & CSV Format

All routes live under `/api/events/{eventId}/guests`:

| Method | Path | Required Scope | Success | Description |
|---|---|---|---|---|
| `POST` | `/api/events/{eventId}/guests` | `guests:write` | `201 Created` | Manually add a guest (`409 Conflict` on duplicate normalized email) |
| `POST` | `/api/events/{eventId}/guests/import` | `guests:write` | `200 OK` | Bulk CSV upload (`multipart/form-data`, part `file`), deduplicating in-file & DB emails |
| `GET` | `/api/events/{eventId}/guests` | `guests:read` | `200 OK` | Paginated guest list (`rsvpStatus`, `attendanceStatus`, `search`, `page`, `size`) |
| `GET` | `/api/events/{eventId}/guests/stats` | `guests:read` | `200 OK` | Aggregated RSVP (`PENDING`/`CONFIRMED`/`DECLINED`) & attendance (`NOT_CHECKED_IN`/`CHECKED_IN`/`NO_SHOW`) counts |
| `GET` | `/api/events/{eventId}/guests/{guestId}` | `guests:read` | `200 OK` | Retrieve single guest scoped to `(guestId, eventId)` |
| `PATCH` | `/api/events/{eventId}/guests/{guestId}` | `guests:write` | `200 OK` | Update email, name, notes, RSVP status, or attendance check-in (auto-stamps response/check-in time) |
| `DELETE` | `/api/events/{eventId}/guests/{guestId}` | `guests:write` | `204 No Content` | Remove guest from event |

### Supported CSV Import Formats

UTF-8 (with optional BOM), RFC-4180 quoting:
- **Headered:** `email,fullName,notes` (also accepts `emailAddress`, `name`, `firstName` + `lastName`, `note`)
- **Headerless:** `email` or `email,fullName,notes`

---

## Configuration Reference

### Static Parameters & Secrets

| Parameter / Env Var | Source | Default | Purpose |
|---|---|---|---|
| `SERVER_PORT` | ConfigMap / Env | `8083` | HTTP listener port |
| `DB_URL` | ConfigMap / Env | `jdbc:postgresql://localhost:5435/guest_db` | PostgreSQL JDBC URL |
| `DB_USERNAME` | ConfigMap / Env | `guest_app` | PostgreSQL user |
| `DB_PASSWORD` | K8s Secret (`guest-service-db`) | *(required)* | PostgreSQL password (never committed to Git/ConfigMaps) |
| `DB_POOL_MAX_SIZE` | Env | `5` | HikariCP maximum connection pool size (sized for shared Azure PostgreSQL) |
| `JWT_JWKS_URI` | ConfigMap / Env | `http://localhost:8081/.well-known/jwks.json` | User Service JWKS URI (`http://user-service:8081/.well-known/jwks.json` in AKS) |
| `JWT_ISSUER` | ConfigMap / Env | `https://auth.eventflow.example` (`https://auth.prod.eventflow.example` in prod) | Expected JWT `iss` claim |
| `JWT_AUDIENCE` | ConfigMap / Env | `eventflow-api` | Expected JWT `aud` claim |
| `EVENT_SERVICE_BASE_URL` | ConfigMap / Env | `http://localhost:8082` | Event Service base URL (`http://event-service:8082` in AKS) |
| `EVENT_SERVICE_CONNECT_TIMEOUT_MS` | Env | `1000` | HTTP connect timeout to Event Service (ms) |
| `EVENT_SERVICE_READ_TIMEOUT_MS` | Env | `2000` | HTTP read timeout to Event Service (ms) |
| `API_DOCS_ENABLED` | ConfigMap / Env | `true` (`false` in prod) | Enables/disables `/swagger-ui.html` and `/v3/api-docs` |
| `KUBERNETES_CONFIG_ENABLED` | ConfigMap / Env | `false` (`true` in AKS) | Activates Kubernetes ConfigMap live reload (`polling` every 15s) |
| `KUBERNETES_CONFIG_NAME` | ConfigMap / Env | `guest-service-dynamic` | Target Kubernetes ConfigMap read at runtime |

### Dynamic Runtime Parameters (`guest-service-dynamic`)

Can be changed at runtime without rebuilding or restarting pods:

| Property Key | Default | Bounds | Behavior |
|---|---|---|---|
| `app.guests.max-guests-per-event` | `500` | `1..50000` | Caps total guests per event (`422 Unprocessable Content` when exceeded) |
| `app.guests.csv-import-enabled` | `true` | `boolean` | Operational kill switch; when `false`, CSV import returns `503 Service Unavailable` + `Retry-After: 30` |
| `app.guests.csv-max-rows` | `200` | `1..10000` | Maximum CSV rows accepted per upload (`400 Bad Request` when exceeded) |
| `app.guests.csv-max-file-size-bytes` | `1048576` | `1024..10485760` | Maximum CSV file size in bytes (1 MiB default) |
| `app.guests.default-page-size` | `20` | `1..100` | Default `size` for `GET /api/events/{eventId}/guests` |
| `app.guests.max-page-size` | `100` | `1..500` | Maximum allowed `size` for `GET /api/events/{eventId}/guests` |

---

## Local Development, Testing & CI/CD

### Run Locally

```bash
# 1. Start local PostgreSQL 17 on port 5435
docker compose up -d

# 2. Fast unit, CSV, Resilience4j, RS256 JWT security, and ArchUnit tests (no DB required)
./mvnw test

# 3. Full verification including PostgreSQL 17 + Flyway E2E integration tests
DB_PASSWORD=guest_local_pass ./mvnw clean verify

# 4. Run locally alongside Event Service (:8082) and User Service (:8081)
DB_PASSWORD=guest_local_pass \
JWT_JWKS_URI=http://localhost:8081/.well-known/jwks.json \
EVENT_SERVICE_BASE_URL=http://localhost:8082 \
./mvnw spring-boot:run
```

- **Swagger UI:** `http://localhost:8083/swagger-ui.html`
- **Health Probes:** `http://localhost:8083/livez` and `http://localhost:8083/readyz`
- **Prometheus Metrics:** `http://localhost:8083/actuator/prometheus`

### CI/CD Workflow & Live Config Demo

- **Push to `dev` / PR to `main`:** Runs `./mvnw --batch-mode clean verify` against CI `postgres:17` and validates Helm charts (`values-dev.yaml`, `values-prod.yaml`).
- **Merge to `main`:** Builds commit-SHA image, pushes to ACR, and deploys via Helm to `eventflow`.
- **Manual workflow dispatch on `main`:** Promotes the verified dev image and matching chart to `eventflow-prod`.
- **Live dynamic config update demo (AKS `eventflow`):**
  ```bash
  kubectl patch configmap guest-service-dynamic -n eventflow \
    --type merge -p '{"data":{"app.guests.csv-import-enabled":"false"}}'
  ```
