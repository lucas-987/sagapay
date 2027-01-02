# SagaPay — peer-to-peer payments

Maven multi-module: `common`, `contracts`, `ledger-accounts-service`,
`transfer-orchestrator`, `fraud-detection-service`, `api-gateway`, and `build-rules`, the
checks of the build that the other modules share in test scope.

## Repository

Part of **SagaPay**. Specification, milestones and design decisions:
[sagapay-spec](https://github.com/lucas-987/sagapay-spec). Specified and delivered with
[specwrit](https://github.com/lucas-987/specwrit).

| | |
|---|---|
| Role | backend services, contracts, local infrastructure |
| Stack | Java 25, Spring Boot 4, Maven multi-module |
| Related repositories | — |

## Package layout

The three service modules (`ledger-accounts-service`, `transfer-orchestrator`,
`fraud-detection-service`) are hexagonal, under `dev.treyer.sagapay.ledger`,
`.orchestrator` and `.fraud`:

```
domain/         entities, value objects, pure logic
application/
  port/in/      use cases the domain exposes
  port/out/     what the application needs from the outside
  service/      implements the in ports, owns the transaction
adapter/
  in/           grpc, rest, kafka, scheduler: call the in ports
  out/          persistence, grpc, rest, redis, messaging: implement the out ports
config/
```

Dependencies point inwards only: adapters depend on the application, the application on
the domain. JPA entities live in `domain/` and are not duplicated as pure domain classes
behind a mapper. A row that is only a storage format, such as the record the ledger keeps to
answer a replay, stays in its persistence adapter.

## Contracts

The `contracts` module holds the definitions several modules compile against: the gRPC
proto files. Each service owns its OpenAPI document and generates its own Spring MVC
interfaces from it, in `interfaceOnly` mode (no controller is generated):

- `ledger-accounts-service/src/main/resources/openapi/ledger-accounts-service.openapi.yaml`
- `transfer-orchestrator/src/main/resources/openapi/transfer-service.openapi.yaml`
- `transfer-orchestrator/src/main/resources/openapi/activity-stream.openapi.yaml`, whose models
  alone are generated

The `contracts` module also holds `events.asyncapi.yaml`, the AsyncAPI document of the Kafka events, and their Avro schemas, one record per event, in `src/main/resources/avro/`. The build generates a class for each record. An application that decodes a record declares its class trusted to Avro (`ClassSecurityValidator`, or the `org.apache.avro.SERIALIZABLE_PACKAGES` system property), which builds no other.

### Formatting the contracts

Prettier formats the OpenAPI and AsyncAPI documents (`.prettierrc.json`). `./mvnw verify` fails
on a document Prettier would change and names it. To rewrite them:

```bash
./mvnw -N verify -Dcontracts.npm.script=format
```

The build downloads its own Node and npm into `target/`, so neither has to be installed. Prettier
does not turn a long quoted or plain description into a `>-` block: write it as one.

### Linting the contract names

`./mvnw verify` also fails on a name the contracts' rules refuse: buf's standard rules for the
proto files (`buf.yaml`), and Spectral for the rest (`.spectral.js`): the verb of each
`operationId` and RPC, from the list of its service, the case of the schema names, and each
event's name and data schema. An `operationId` and an RPC also act on a business term of their
service, and an event is a business term of any service and a participle. The terms and command
verbs of a service are in the `naming-vocabulary.yaml` of its module; the reading verbs every
service shares and the participles are in the one of `common`. It refuses what those rules do not cover: a
document that is not OpenAPI 3.1 or AsyncAPI 3.0, webhooks, callbacks and `components.pathItems`,
and a channel message that is not a `$ref` to the component of the same name. The rules have tests
of their own, in `spectral/`, run by `verify` before the contracts are linted. To run both alone:

```bash
./mvnw -N verify
```

### Regenerating the contracts

```bash
./mvnw -pl contracts,ledger-accounts-service,transfer-orchestrator generate-sources
```

Generated sources are under each module's `target/generated-sources/` (not versioned, regenerated on every build): `protobuf/` and `avro/` in `contracts`, `openapi-ledger/` in `ledger-accounts-service`, `openapi-transfer/` in `transfer-orchestrator`.

## Running the stack locally

The Docker Compose stack runs the API gateway, the ledger, the transfer orchestrator and the fraud service with their databases, Kafka, two Redis (one of the gateway, one of the fraud service), Keycloak and the schema registry. The gateway on port 8080 is the entry a client uses: it checks the token and routes each call to the orchestrator or the ledger. The ledger and the orchestrator start with the `local` profile: the ledger seeds sample accounts (`marco` holds 150000.00 EUR). The orchestrator and the ledger refuse a call without a valid token, and the orchestrator's own calls to the ledger carry a token of its own, which the ledger's gRPC API admits. The ledger's REST API serves each token's owner their own wallet.

The orchestrator logs in to Keycloak with its certificate, over TLS, and its token is bound to that certificate (RFC 8705); it has no client secret and does not start without its certificate and key. The orchestrator calls the ledger's gRPC port over mutual TLS with the same certificate: it refuses a ledger whose certificate is not of the local authority or does not name the host it calls, and the ledger refuses a client without a certificate of that authority. It also refuses, as unauthenticated, a call whose token is not bound to the certificate of its connection, so a token taken from the orchestrator is useless with another certificate. A TLS failure is an outage: the transfer waits and is resumed. The ledger does not start without its certificate and key; its REST port stays plain HTTP. The stack still sends the bearer tokens of the REST calls over plain HTTP, with the realm's `sslRequired` at `none`: that is for a local stack only, anywhere else they need TLS.

```bash
cp .env.example .env     # then fill in every empty password
cp infra/keycloak.env.example infra/keycloak.env    # and the sample users' passwords
sh infra/scripts/certs/generate-certificates.sh    # the certificates of the stack, needs openssl
docker compose --env-file .env -f infra/docker-compose.yml up --build
```

The published ports (8080 to 8084, 8180, the databases, Redis and Kafka) are bound on `127.0.0.1` only: the stack sends its tokens over plain HTTP, so no other machine reaches it. They must be free on the host, so stop any other stack first.

### Limit per address

The gateway counts the requests of each client address before it verifies their token, in the memory of each instance: 50 requests per second, with a burst of 100 at once (`GATEWAY_ADDRESS_REQUESTS_PER_SECOND`, `GATEWAY_ADDRESS_BURST`, read by the gateway's process). Above it, the answer is `429` with a `TOO_MANY_REQUESTS` problem document and `Retry-After`. The client address is the peer of the connection, unless that peer is a proxy of `GATEWAY_TRUSTED_PROXIES`: `X-Forwarded-For` is then read from its end up to the first address that is not one of them. `GATEWAY_EXEMPT_ADDRESSES` are never refused. Both lists are comma-separated IP addresses or CIDR ranges, and both are empty by default. The management port is not limited. The gateway logs a refused address (`requests refused, address above its limit`, field `client.address`, level `WARN`) at most once a minute (`GATEWAY_ADDRESS_REFUSAL_LOG_INTERVAL_MS`, read by the gateway's process), and remembers no more addresses than it counts.

A token that names a key the gateway does not hold makes it read Keycloak's key set again. It reads it at most once every 10 seconds (`GATEWAY_KEY_SET_MIN_READ_INTERVAL_MS`, read by the gateway's process), so a key Keycloak has just added, or a Keycloak that has just become reachable, can take that long to be seen. A read that has no answer after 5 seconds (`GATEWAY_KEY_SET_READ_TIMEOUT_MS`, read by the gateway's process) fails, as do the requests waiting for it.

### Limit per user

The gateway also counts the requests of each user, identified by the `sub` of the verified token, in a Redis of its own (`redis-gateway`, published on port 6380) that all its instances share:

| Requests | Sustained rate | Burst | Settings |
|---|---|---|---|
| Sending money (`POST /v1/transfers`) | 5 per second | 10 | `GATEWAY_USER_MONEY_SENDING_REQUESTS_PER_SECOND`, `GATEWAY_USER_MONEY_SENDING_BURST` |
| Any other, the confirmation of a transfer included | 20 per second | 40 | `GATEWAY_USER_OTHER_REQUESTS_PER_SECOND`, `GATEWAY_USER_OTHER_REQUESTS_BURST` |

The settings are read by the gateway's process, and a burst must be at least its rate. Above a limit, the answer is the `429` of the limit per address, with a `Retry-After` of one second. Opening the activity stream is one request, and an open stream is never cut.

When Redis is stopped or does not answer within 100 ms (`GATEWAY_USER_LIMIT_TIMEOUT`), the request is accepted: the limit per address still applies, `ratelimit_check_skipped_total` counts the request, the `GatewayUserLimitUnavailable` alert is raised, and the gateway logs once when Redis stops answering, with the cause, and once when it answers again. After a long outage the gateway can take up to 30 seconds to reconnect.

### Certificates

`sh infra/scripts/certs/generate-certificates.sh` creates a local certificate authority and, with P-384 keys, one certificate for each of Keycloak, the orchestrator and the ledger, named after its Compose service (`keycloak`, `transfer-orchestrator`, `ledger-accounts-service`), in `infra/certs/`. Git ignores the directory and the image builds leave it out. Only its owner can enter it, which keeps the keys private on the host, while a container reads the files of the one directory mounted into it. That needs a file system that applies POSIX permissions: on one that ignores them, such as a mounted NTFS drive, every user of the host can read the keys, the authority's included, so write them elsewhere. The authority is valid five years and a certificate one year. Running the script again changes nothing, except that it replaces a certificate with less than 30 days left, or one that no longer fits (missing, other name, other key type, not signed by the authority); an authority with less than a year left is replaced with every certificate. `--replace` replaces them all on demand. A last argument writes them to another directory, which `SAGAPAY_CERTS_DIR` then names by its absolute path, since Compose resolves a relative one from `infra/`. Give the script a directory of its own, outside the repository: it closes that directory to other users, and only `infra/certs/` is kept out of Git and of the images. A certificate renewed under the same authority needs no restart. The orchestrator and the ledger read their new files about ten seconds after they stop changing, and new connections use the new certificate; the orchestrator also asks for a new token and opens a new connection to the ledger. A renewal is taken whole: while the certificate, the key and the authority do not all load, or the key is not the certificate's, the previous ones stay in use and an error is logged. The health of a service and its `ssl.chain.expiry` metric report the certificate in use, and `/actuator/health` answers 503 once that certificate has expired. Keycloak reloads its own files hourly. After the authority changes, restart what reads it: `docker compose --env-file .env -f infra/docker-compose.yml restart keycloak transfer-orchestrator ledger-accounts-service`.

Keycloak listens twice. Browsers and the commands below use `http://localhost:8180`, which stays the issuer of every token. Inside the Compose network it also serves TLS at `https://keycloak:8443`, which is not published on the host: it asks for a client certificate without requiring one, and accepts only a certificate of the local authority. The orchestrator logs in there with its own certificate: the realm admits the certificate whose subject is `CN=transfer-orchestrator`, and writes its fingerprint into the token (`cnf`, `x5t#S256`).

Actuator has a port of its own on every service, never published to the host: gateway 9080, ledger 9081, orchestrator 9082, fraud service 9083. Only the stack's network reaches them, and the application ports serve no Actuator endpoint. `GET /actuator/health` answers `{"status":"UP"}` there with no credential, and the Compose health checks read it. `GET /actuator/prometheus` answers only to the scraper's credential (HTTP Basic, user `SCRAPER_USERNAME`, password `SCRAPER_PASSWORD`): `401` with no credential or with a user token. Health and Prometheus are the only endpoints exposed.

### Secrets

Compose takes each secret from its variable in `.env` or the shell and mounts it as a file of `/run/secrets` in the containers that need it, so that `docker inspect` shows none in the environment of any container. The services read that folder as a [configuration tree](https://docs.spring.io/spring-boot/reference/features/external-config.html#features.external-config.files.configtree), one file per property: `LEDGER_DB_PASSWORD`, `ORCHESTRATOR_DB_PASSWORD`, `FRAUD_DB_PASSWORD`, `LEDGER_APP_PASSWORD`, `ORCHESTRATOR_APP_PASSWORD`, `FRAUD_APP_PASSWORD`, `SAGAPAY_FRAUD_VERIFICATION_CODE` and `scraper.password`. A line break that ends a file is not part of the value. A service with a secret missing or empty does not start, and names it: `missing or empty secrets: LEDGER_APP_PASSWORD`. `docker compose up` itself fails when a variable of a secret it has to mount is not set.

Compose does not recreate a container when only the value of a secret changes, and one it created while a variable was unset has no file for it. After a change in `.env`, run `up -d --force-recreate` with the names of the services that mount the changed secret. Without names it recreates every container, `kafka` included, which keeps its data [inside its container](#recreating-the-kafka-data). A database keeps the passwords it was created with: changing one also takes `down --volumes`, which deletes the data.

Keycloak reads the password of its administrator and those of the sample users (`<HANDLE>_PASSWORD`) from its environment only. Its container mounts them as files, `KEYCLOAK_ADMIN_PASSWORD` and `infra/keycloak.env`, and its startup script (`infra/scripts/keycloak/start-keycloak.sh`) sets them in the environment of the Keycloak process. `infra/keycloak.env` is mounted with its permissions on the host and Keycloak runs as a user of its own, so the file must be readable by all (`chmod 644`). Each of its lines is `NAME=value`, and the value is taken as it is written: quotes would be part of the password.

The registry and its database, Kafka Connect, the one-shot services of the outboxes and the PostgreSQL exporters read their secrets from the same folder. The configuration of a connector names the file of its password, so that Kafka stores no password.

Running the ledger or the orchestrator outside Compose is not supported: each needs its certificate, and the orchestrator reaches Keycloak over TLS and the ledger over gRPC inside the Compose network only. The gateway or the fraud service, started from an IDE or with `./mvnw spring-boot:run`, needs no secret file. It reads the same names from its environment, and the fraud service also reads them from the repository's `.env` when its working directory is its own module. The scraper's password is the exception: set it as the `SCRAPER_PASSWORD` environment variable. To give the secrets as files instead, name their folder in `SECRETS_DIR` (default `/run/secrets`).

### Settings

Read from `.env` or the shell:

| Variable | Meaning | Default |
|---|---|---|
| `LEDGER_DB_PASSWORD`, `ORCHESTRATOR_DB_PASSWORD`, `FRAUD_DB_PASSWORD` | password of the schema owner (`SAGAPAY_DB_USERNAME`, `sagapay` by default) of each service database, which runs its migrations; an existing database keeps the password it was created with | none, fill in |
| `APICURIO_DB_PASSWORD` | password of the account of the registry's database (`APICURIO_DB_USERNAME`, `apicurio` by default) | none, fill in |
| `SCRAPER_PASSWORD` | password of the metrics scraper on the management ports; every service refuses to start without it | none, required |
| `SCRAPER_USERNAME` | user name of the metrics scraper | `scraper` |
| `KEYCLOAK_ADMIN_PASSWORD` | password of the Keycloak admin console (user `admin`, port 8180) | none, required |
| `ORCHESTRATOR_CLIENT_ID` | client id the orchestrator presents to Keycloak to call the ledger (`transfer-orchestrator`) | none, required |
| `SAGAPAY_FRAUD_VERIFICATION_CODE` | code the sender submits to confirm a blocked transfer; the curl commands below read it from the shell | none, required |
| `SAGA_CONFIRMATION_WINDOW_MS` | how long a blocked transfer waits for its confirmation, less if its reservation expires first | `120000` |
| `FRAUD_CONNECTOR_PASSWORD` | password of the database role Debezium reads the fraud outbox with ([Outboxes](#outboxes)) | none, fill in |
| `ORCHESTRATOR_CONNECTOR_PASSWORD` | the same for the outbox of the orchestrator | none, fill in |
| `SAGA_SCREENING_TIMEOUT_MS` | how long the orchestrator waits for the fraud verdict | `10000` |
| `SAGA_CONFIRMATION_RESERVATION_MARGIN_MS` | time kept between a confirmation deadline and the expiry of the reservation | `5000` |
| `SAGA_RESUMPTION_BATCH_SIZE` | most transfers the resumption job claims at once per kind of work, fewer when they could not all be resumed before the claim expires; a run takes batches until none is full | `100` |
| `SAGA_RESUMPTION_MAX_PARALLEL_LEDGER_CALLS` | most ledger calls the resumption job of one orchestrator has in flight | `8` |
| `LEDGER_RESERVATION_TTL_MS` | how long a reservation holds its money, at least 60000 | `300000` |
| `FRAUD_RULES_VELOCITY_WINDOW_SECONDS` | length of the window the velocity rule counts over | `3600` |
| `GRAFANA_ADMIN_PASSWORD` | password of the Grafana admin account, with `--profile observability` | none, fill in |
| `PROMETHEUS_HOST_PORT` | host port Prometheus is published on, with `--profile observability` | `9090` |
| `GRAFANA_HOST_PORT` | host port Grafana is published on, with `--profile observability` | `3000` |
| `ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD`, `FRAUD_OUTBOX_MONITOR_PASSWORD` | passwords of the database roles the metrics exporters read each outbox database with, with `--profile observability` | none, fill in |
| `GATEWAY_HOST_PORT` | host port the gateway is published on; the examples below assume the default | `8080` |
| `SAGAPAY_SEED_MANIFEST` | manifest of the accounts the ledger seeds at startup, mounted read-only into it | `infra/seed/sample-manifest.json` |
| `KEYCLOAK_REALM_DIR` | directory of the realm file Keycloak imports | `infra/keycloak` |
| `KEYCLOAK_ENV_FILE` | env file that gives the realm's users their passwords | `infra/keycloak.env` |
| `SAGAPAY_CERTS_DIR` | absolute path of the directory of the certificates made by `generate-certificates.sh` | `infra/certs` |
| `MAVEN_MIRROR_URL` | optional Maven mirror used by the image builds | empty |

### Schema registry

Apicurio keeps the Avro schemas of the events in a database of its own and serves Confluent's API on `http://localhost:8084/apis/ccompat/v7` beside its own on `http://localhost:8084/apis/registry/v3`. It takes any call without a credential, which only a local stack allows. Once the topics are created, `apicurio-schema-init` sets the `FULL` rule of each schema of `contracts/src/main/resources/avro/`, registers it under the full name of its record, and exits; the orchestrator and the fraud service start after it. Under `FULL`, a new version reads what the latest one wrote and the latest one reads what it writes, so that a producer and a consumer are released in either order: a field is added or removed only if it has a default. A second start registers nothing new. A schema the rule refuses stops the start: `docker compose logs apicurio-schema-init` gives the registry's reason.

```bash
curl -s http://localhost:8084/apis/ccompat/v7/subjects
```

The transfer orchestrator encodes an event of `payments.transfers`, and the fraud service a result of `payments.fraud.results`, in the transaction that writes it, and the outbox row holds the bytes Kafka receives. An event longer than `OUTBOX_MAX_PAYLOAD_BYTES` (65536 by default, well under what Kafka accepts) fails that transaction. The orchestrator and the fraud service write and read the events with Apicurio's Avro serializers, in Confluent's message format. They find the registry's own API at `SCHEMA_REGISTRY_URL` and give up on a call after `SCHEMA_REGISTRY_TIMEOUT_MS` (5000 by default). Each loads the schemas it needs when it starts: a running service goes on without the registry, and a service does not start without it.

To read the event a row holds, give its payload in hexadecimal to the decoder that ships in the orchestrator's image, from the root of the repository. For a fraud result, read the row from the database of the fraud service instead (`postgres-fraud`, `fraud_svc`):

```bash
compose() { docker compose --env-file .env -f infra/docker-compose.yml "$@"; }
compose exec -T postgres-orchestrator psql -U sagapay -d orchestrator_svc \
  -Atc "select encode(payload, 'hex') from outbox where id = '<row id>'" \
  | compose exec -T transfer-orchestrator java -cp app.jar -Dloader.main=dev.treyer.sagapay.common.event.DecodeOutboxPayloadCommand org.springframework.boot.loader.launch.PropertiesLauncher
```

On a pull request, CI registers the schemas of the base branch in a new registry and asks it about those of the branch. It fails on a change the rule refuses, and on a record that is removed or renamed, which the registry cannot see since it compares a schema within one subject only.

### Outboxes

Debezium, in Kafka Connect (`kafka-connect`), publishes each row inserted into the outbox of the orchestrator to `payments.transfers`, keyed by the sender, and each row of the fraud service to `payments.fraud.results`, keyed by the transfer: it reads the database log through a replication slot and copies the bytes of the row, with its attributes in the headers. The events of one key keep the order in which they were stored. It writes nothing back, so a row says nothing about its publication: to find out whether an event was published, search Kafka for its id (`ce_id`). The delivery is at least once. A row written outside any trace is published with a `traceparent` header that has no value.

Each service creates its outbox with its migrations, when it starts. Then a first one-shot service creates the database role of the connector, its publication and its replication slot, and a second one creates or updates the connector from its configuration:

| Outbox | Role, publication and slot | Connector | Configuration | Starts after them |
|---|---|---|---|---|
| fraud service | `fraud-outbox-init` | `fraud-debezium-connector-init` | [`fraud-outbox-connector.json`](infra/debezium/fraud-outbox-connector.json) | the orchestrator, so that no transfer asks for a fraud result before the slot that keeps it exists |
| orchestrator | `orchestrator-outbox-init` | `orchestrator-debezium-connector-init` | [`orchestrator-outbox-connector.json`](infra/debezium/orchestrator-outbox-connector.json) | the gateway, so that no transfer is accepted before the slot that keeps its events exists |

The connector waits while Kafka is unavailable, and reconnects when its database restarts. After an outage of more than about a minute, publication resumes about 5 minutes after Kafka is back: Kafka Connect stopped the connector when it lost Kafka, and waits `scheduled.rebalance.max.delay.ms` (5 minutes by default) before it takes it back. No event is lost, and some can be published again, with the same `ce_id`. Meanwhile the status of the connector can still say `RUNNING`, its state metrics are absent and `OutboxConnectorNotRunning` stays raised. Nothing has to be restarted.

The task of the connector stops on any other error, which its status shows:

```bash
docker compose --env-file .env -f infra/docker-compose.yml exec kafka-connect \
  curl -s http://localhost:8083/connectors/orchestrator-outbox/status
```

The connector of the fraud service is `fraud-outbox`.

The database keeps its log until the connector has read it, up to 1 GB (`max_slot_wal_keep_size`): beyond that the slot is lost, and the connector no longer reads the events it had not read. A stopped connector is therefore to be restarted before that: [Restarting a stopped connector](#restarting-a-stopped-connector).

Both services delete the rows of their outbox that are older than `OUTBOX_PURGE_RETENTION` (`3d` by default; a value written without a unit is in days), so that the tables stop growing. A deletion publishes nothing and loses no event, since the connector reads insertions from the database log; the recent rows are kept to investigate a problem, or to publish them again if a slot is lost. A run starts every `OUTBOX_PURGE_INTERVAL_MS` (5000 by default) and deletes at most `OUTBOX_PURGE_BATCH_SIZE` rows (5000 by default), oldest first: the two must together stay above the rate at which events are stored. A run that deletes rows logs their number.

#### Restarting a stopped connector

The alert `OutboxConnectorNotRunning` names the connector, and `ReplicationSlotLogRetained` names the database whose log grows. `ReplicationSlotNotReported` names a database whose log is not watched: its exporter is down (`compose --profile observability up -d postgres-orchestrator-exporter`), cannot read the database (`compose --profile observability logs postgres-orchestrator-exporter`), or the database has no slot left (step 2 below). No event is lost while the slot exists: the events wait in the log of the database. Run the commands from the root of the repository, here for the orchestrator; for the fraud service replace `orchestrator` with `fraud` (service `postgres-fraud`, database `fraud_svc`, slot `fraud_outbox`, connector `fraud-outbox`), and `orchestrator-debezium-connector-init` with `fraud-debezium-connector-init`.

```bash
compose() { docker compose --env-file .env -f infra/docker-compose.yml "$@"; }
database() { compose exec -T postgres-orchestrator psql -U sagapay -d orchestrator_svc -Atc "$1"; }
rest() { compose exec -T kafka-connect curl -s "$@"; }
connector=http://localhost:8083/connectors/orchestrator-outbox
```

**Find the cause.**

1. `rest $connector/status` shows the state of the connector and of its task, and in `trace` the error that stopped the task. `compose logs kafka-connect` has the rest.
2. `database "select slot_name, active, wal_status, invalidation_reason, pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) from pg_replication_slots"` shows the slot and the log it holds. A `wal_status` of `lost`, or no row, is a lost slot: go to "Recreating a lost slot".

| What the status shows | Cause | What to do |
|---|---|---|
| no answer | Kafka Connect is down | `compose up -d kafka-connect` |
| `404`, no such connector | the Kafka data was recreated | `compose run --rm --no-deps orchestrator-debezium-connector-init` |
| `PAUSED` or `STOPPED` | an operator paused or stopped it | `rest -X PUT $connector/resume` |
| a `FAILED` task, `password authentication failed` | the password of the database role and the one Kafka Connect reads differ | set `ORCHESTRATOR_CONNECTOR_PASSWORD` in `.env`, then `compose run --rm --no-deps orchestrator-outbox-init` and `compose up -d --force-recreate kafka-connect` |
| a `FAILED` task, another error | the `trace` names it | repair it |

**Restart it.** Once the cause is repaired, `rest -X POST "$connector/restart?includeTasks=true&onlyFailed=true"`. The status must show `RUNNING` for the connector and for its task, the log held by the slot must fall, and the alerts end. PostgreSQL releases the log only while the database is written to: on a database that gets no write, the log and the alert on its size stay until the next one, without growing.

**Recreating a lost slot.** A new slot only keeps what is stored after it, so the connector publishes again every row the outbox still holds, with a snapshot. Consumers ignore the events they have already processed. A row older than `OUTBOX_PURGE_RETENTION` has been deleted and is not published again: when the connector was stopped longer than that, a deleted row that was never published is lost and cannot be published again: a transfer still waiting for its screening fails at its screening deadline and its reservation is released, and a transfer already settled keeps its state, so that only the consumers of its final event miss it. The commands need `jq` on the machine.

1. Stop the connector and forget its position: `rest -X PUT $connector/stop`, then `rest -X DELETE $connector/offsets`.
2. Drop the lost slot and create a new one: `database "select pg_drop_replication_slot(slot_name) from pg_replication_slots where slot_name = 'orchestrator_outbox'"`, then `compose run --rm --no-deps orchestrator-outbox-init`.
3. Let the role of the connector read the table for the snapshot: `database "grant select on outbox to orchestrator_connector"`.
4. Start the connector with [`outbox-republication.json`](infra/debezium/outbox-republication.json) over its configuration, which takes a snapshot of the rows in the order they were stored:

   ```bash
   jq -s '.[0] + .[1]' infra/debezium/orchestrator-outbox-connector.json infra/debezium/outbox-republication.json \
     | compose exec -T kafka-connect curl -s -X PUT -H 'Content-Type: application/json' --data @- $connector/config
   rest -X PUT $connector/resume
   ```

5. Wait until `rest $connector/offsets` shows an offset without a `snapshot` field: the rows are then in Kafka. It takes up to a minute after the snapshot. Do not change the configuration earlier: it restarts the task, which would interrupt the snapshot.
6. Take the read access back and restore the configuration: `database "revoke select on outbox from orchestrator_connector"`, then `compose run --rm --no-deps orchestrator-debezium-connector-init`.
7. Check the status, as after a restart.

#### Replacing a relay in an existing environment

An environment whose services still publish their outbox with a scheduled relay, as in v0.1, moves to the connectors with a short interruption. The order matters: a connector takes no snapshot, and the migrations of the new services empty the outbox, so nothing may be written before the slot exists. A migration refuses to run while its outbox still holds a row the relay has not published, or a quarantined key: start the previous version again and go back to step 2.

**Check the stored amounts first, before anything is stopped and before you check out the new version.** The new version refuses to upgrade a database that holds an amount with more decimals than its currency allows, such as `1.005` EUR or `80.5` JPY, which v0.1 accepted. Run this from the checkout of the running version; each query must return no row. A row it returns has to be corrected by hand, since no migration rewrites money.

```bash
compose() { docker compose --env-file .env -f infra/docker-compose.yml "$@"; }
query() { compose exec -T "$1" psql -U sagapay -d "$2" -Atc "$3"; }
allowed="case
  when currency in ('ADP','BEF','BIF','BYB','BYR','CLP','DJF','ESP','GNF','GRD','ISK','ITL','JPY','KMF','KRW','LUF','MGF','PTE','PYG','ROL','RWF','TPE','TRL','UGX','UYI','VND','VUV','XAF','XOF','XPF') then 0
  when currency in ('BHD','IQD','JOD','KWD','LYD','OMR','TND') then 3
  when currency in ('CLF','XAG','XAU','XBA','XBB','XBC','XBD','XDR','XFO','XFU','XPD','XPT','XSU','XTS','XUA','XXX') then 4
  else 2 end"
query postgres ledger_svc "select id, balance, currency from accounts where scale(trim_scale(balance)) > $allowed"
query postgres ledger_svc "select r.id, r.amount, currency from reservations r join accounts a on a.id = r.account_id where scale(trim_scale(r.amount)) > $allowed"
query postgres ledger_svc "select p.id, p.amount, currency from postings p join accounts a on a.id = p.account_id where scale(trim_scale(p.amount)) > $allowed"
query postgres-orchestrator orchestrator_svc "select id, amount, currency from transfers where scale(trim_scale(amount)) > $allowed"
query postgres-fraud fraud_svc "select case_id, amount, currency from fraud_cases where scale(trim_scale(amount)) > $allowed"
```

Then check out the new version and set in `.env`:

- `LEDGER_DB_PASSWORD`, `ORCHESTRATOR_DB_PASSWORD` and `FRAUD_DB_PASSWORD`, each to the value `SAGAPAY_DB_PASSWORD` had: an existing database keeps its password;
- `APICURIO_DB_PASSWORD`, a new value, for the database of the schema registry;
- `ORCHESTRATOR_CONNECTOR_PASSWORD` and `FRAUD_CONNECTOR_PASSWORD`;
- `ORCHESTRATOR_OUTBOX_MONITOR_PASSWORD` and `FRAUD_OUTBOX_MONITOR_PASSWORD`, if you run the `observability` profile.

Create the [certificates](#certificates) too, which the new version mounts into its containers and does not start without. The script needs openssl:

```bash
sh infra/scripts/certs/generate-certificates.sh
```

Then run the commands from the root of the repository:

```bash
compose() { docker compose --env-file .env -f infra/docker-compose.yml "$@"; }
orchestrator_db() { compose exec -T postgres-orchestrator psql -U sagapay -d orchestrator_svc -Atc "$1"; }
fraud_db() { compose exec -T postgres-fraud psql -U sagapay -d fraud_svc -Atc "$1"; }
unpublished="select (select count(*) from outbox where published_at is null), (select count(*) from outbox_quarantine)"
```

1. **Stop the writes**: `compose stop api-gateway`. The services and their relays go on.
2. **Wait until every row is published.** `orchestrator_db "select count(*) from transfers where status not in ('POSTED', 'FAILED')"` must answer `0`: a transfer still in progress writes further events. Then `orchestrator_db "$unpublished"` and `fraud_db "$unpublished"` must both answer `0|0`, unpublished rows and quarantined keys. A quarantined key is never published: repair its row and delete its entry from `outbox_quarantine` first.
3. **Remove the relays**: `compose stop transfer-orchestrator fraud-detection-service`, then run the two `$unpublished` queries again. If one of them no longer answers `0|0`, `compose start` the two services and go back to step 2.
4. **Create the slots and start the connectors**: `compose up -d --build orchestrator-debezium-connector-init`. It starts the new services, without the gateway, and each pair of one-shot services of the table above; the migrations of the new services remove what the relays used. Both connectors must report `RUNNING`, for the connector and for its task, on the status address above.
5. **Resume the writes**: `compose up -d --build --wait --remove-orphans`. `--build` rebuilds the images of the ledger and of the gateway, and `--remove-orphans` removes the container of v0.1's `postgres` service, now `postgres-ledger`, which otherwise keeps its port and its volume.

### Recreating the Kafka data

The broker keeps its data inside its container, not in a named volume. A broker may not read the data that a newer version wrote, so after a change of the Kafka version start from an empty broker. `docker compose up` does it when the image changes, since it replaces the container. To do it on demand, with the stack running:

```bash
docker compose --env-file .env -f infra/docker-compose.yml up -d --force-recreate kafka kafka-init
```

`kafka-init` creates the topics again. The databases are not touched, and the events that no service had read yet are lost: to start the whole stack from nothing instead, stop it with `docker compose --env-file .env -f infra/docker-compose.yml down --volumes`, then start it again.

### Observability

`docker compose --profile observability up` adds Prometheus, the Kafka exporter, a PostgreSQL exporter for each of the two outbox databases, the OpenTelemetry Collector, Tempo, Loki and Grafana to the stack; a plain `docker compose up` leaves them out. Prometheus (`http://localhost:9090`) scrapes the four services on their management ports with the scraper credential, and Kafka Connect and the three exporters, every 15 seconds, and evaluates the alert rules of `infra/observability/prometheus/alerts.yml`: a shortened confirmation window, a circuit breaker of the gateway that stays open, requests the gateway accepts without a per-user limit, a connector that is not running (`OutboxConnectorNotRunning`, which names it), a replication slot that retains more than 512 MiB of log (`ReplicationSlotLogRetained`, which names its database), a database whose exporter is down or returns no replication slot (`ReplicationSlotNotReported`, which names it) and a certificate of the orchestrator or the ledger with less than 30 days left, or the authority they trust with less than 365 (`CertificateExpiringSoon`, on `ssl_chain_expiry_seconds`, which names the service, the bundle and whether the certificate is presented or trusted). A service that is down shows as `up == 0` in Prometheus. Grafana (`http://localhost:3000`) provisions its Prometheus data source and five views from `infra/observability/grafana`: services, saga, Kafka lag, ledger balance and outbox. The outbox view shows, for both connectors, their state and that of their task, the log their slot retains and how far behind they publish; that delay only changes when an event is published, so it can look normal while a connector is stopped. The views are readable without signing in; the admin account is `admin` with `GRAFANA_ADMIN_PASSWORD`. The rules and their tests are checked with `promtool` (`PromtoolRulesTest`). The services export spans to the Collector, which forwards them to Tempo; every service always writes its JSON logs to a rolling file in its own named volume (`LOG_FILE_MAX_SIZE`, default 10MB, and `LOG_FILE_MAX_FILES` rotated files, default 4, both settable in `.env`), which the Collector reads, with its offsets kept in a volume, and forwards to Loki. The standard output of every container is bounded too, by Docker's `json-file` driver at 5 files of 10 MB. Loki, Tempo and the Collector publish no port; Grafana's Tempo and Loki data sources link a trace to its logs and a log line to its trace.

### Accounts and users: the manifest

The accounts of the local stack are the identities of `infra/seed/sample-manifest.json`: for each one an id, a handle, a display name, a currency, an opening balance and whether it logs in. Under the `local` profile the ledger reads the manifest at the path of `ledger.seed.manifest-path` (`LEDGER_SEED_MANIFEST_PATH`) when it starts and creates the accounts it does not have yet; a missing or malformed manifest stops the startup with its path. Without the `local` profile the seeder does not exist, and no endpoint creates or credits an account.

The users of the realm come from the same file. `infra/keycloak/sagapay-realm.json` is generated: the hand-written rest of the realm (clients and scopes) is `infra/seed/sagapay-realm.base.json`, and each identity that logs in gets a user with its account's id and a password read from the variable `<HANDLE>_PASSWORD` of `infra/keycloak.env`. After a change to the manifest or the base, regenerate the file (a test fails while it differs):

```bash
node infra/scripts/seed/generate-realm.mjs --manifest infra/seed/sample-manifest.json \
  --base infra/seed/sagapay-realm.base.json --out infra/keycloak/sagapay-realm.json
```

## Load run

`node infra/scripts/run/load-run.mjs [--profile functional|reference] [--seed 1] [--run-dir <directory>] [--keep]` runs a k6 workload against a stack of its own. It needs Docker, Node and the development dependencies (`npm ci`), and runs k6 from its image (`K6_IMAGE`, default `grafana/k6:2.4.0`) on the host network.

1. It generates a manifest of synthetic identities, the realm that matches it, a password for each identity, the secrets of the stack and its certificates into the run directory (`--run-dir`, by default a new directory under the system's temporary directory; a directory inside the repository is refused, so nothing of the run is ever tracked). Only its owner can enter the directory it creates, and `compose.env`, which holds secrets, is readable by the owner alone. `keycloak.env`, which holds the users' passwords, is readable by all, because Keycloak's container mounts it: the directory keeps the other users of the host out. The directory is bind-mounted into containers: the Docker daemon must see the same path, which a daemon on another machine does not unless the path is shared.
2. It starts a Compose project of its own (`sagapay-load-<run>`, `infra/docker-compose.yml` with `infra/docker-compose.load.yml`) that publishes only the gateway and Keycloak, on free ports of the loopback address: any other stack on the same Docker host keeps running beside it, untouched. The ledger seeds the run's manifest at startup. All the load comes from one address, so the override exempts the private address ranges from the gateway's [limit per address](#limit-per-address). It also turns every fraud rule off so that no transfer waits for a confirmation.
3. It prints the active settings (the run's settings and the fraud rules of the resolved Compose file).
4. It snapshots the ledger's opening state into `snapshot.json` of the run directory: the balance of each account, the balances and the debit and credit postings of each currency.
5. It runs `infra/load/workload.mjs`, which it has bundled with everything it imports into `workload.js` of the run directory, since k6 resolves no npm package. The k6 identities log in with the `sagapay-cli` client once before the workload and refresh their token a minute before it expires. Each transfer is chosen from the seed and its number alone, so two runs with the same seed send the same sequence: the sender is any identity, the recipient is the hot account for 20 % of the submissions and otherwise follows a Zipf distribution, and 5 % of the submissions repeat the previous one with the same sender, payload and `Idempotency-Key`. The summary is written to `summary.json`. The workload fails (exit code 99) unless every planned transfer was accepted, none was refused and no request was unauthorized; the script exits with the exit code of k6, and stops with an error naming the k6 command when k6 did not run to its end.
6. It removes the project and its volumes, unless `--keep` is given.

The `functional` profile (20 identities, 200 transfers) is the small run that proves the workload; `reference` (1000 identities, 1000 transfers per second for five minutes) is the performance profile.

## Chaos run

`node infra/scripts/chaos/run.mjs [--outage ledger|kafka] [--profile functional|reference] [--seed 1] [--run-dir <directory>] [--keep] [--startup-timeout-seconds 600] [--recovery-timeout-seconds 300] [--observe-timeout-seconds 120] [--outage-after-completed 10] [--outage-seconds 40] [--workload-timeout-seconds 900]` runs the workload of the [load run](#load-run) and an outage, of the ledger by default, on a stack of its own, then proves that the transfers recovered, that the accounting reconciles and that the outage can be followed in Grafana. It needs what the load run needs, and pulls the images of the observability profile, and exits with status 0 only when every step succeeded and every accounting check holds. Every other outcome exits with status 1 and prints its cause on the error output.

1. It prepares the run directory and starts the stack like the load run, with the `observability` profile (Prometheus, Tempo, Loki, Grafana and the Collector), as in production: Prometheus and Grafana are published on free ports of the loopback address like the gateway. It waits at most `--startup-timeout-seconds` for every service to be healthy (the build counts: Compose is stopped a half minute after that bound). A stack that is not ready in time fails the run, naming the services that are not. Every other call to Compose or to a database is bounded too (three minutes), and a call that does not end fails the run, naming the command.
2. It prints the active settings, snapshots the opening state and starts the workload without waiting for it.
3. It polls the orchestrator's database every half second. Once `--outage-after-completed` transfers of the run are completed, it kills the ledger container, keeps it down for `--outage-seconds` (at least two of Prometheus's scrape intervals of the ledger plus 10 seconds, 40 with the 15 seconds of `infra/observability/prometheus/prometheus.yml`, which the command reads: a shorter outage may leave the ledger no failed scrape, so a shorter value is refused and the default is that minimum), then starts it again and waits at most `--startup-timeout-seconds` for it to be healthy. Fewer completed transfers than that within `--observe-timeout-seconds` fail the run before any outage.
4. It waits for the workload to end (a non-zero k6 status fails the run; k6 is stopped after `--workload-timeout-seconds`, and as soon as the run fails for another cause), then for the transfers of the run to settle: none is left in an intermediate state or with a release due. The bound is `--recovery-timeout-seconds`, counted from the moment the workload is over and the ledger is back, and a run that is not settled by then fails, naming the transfers.
5. It requires an affected transfer: one created before the ledger was back that still called it once it was. An outage that caught no transfer (the workload was over before it started, or the ledger was down too briefly) fails the run.
6. It runs the accounting checks of `infra/scripts/accounting/check-run.mjs` against the opening snapshot, and fails naming each check that does not hold and the accounts or transfers that break it.
7. It reads the telemetry of the outage through Grafana's HTTP API and its provisioned data sources, as the operator does (anonymous viewer access, no credential), and fails naming each check that does not hold. A check that does not hold is read again every 5 seconds for a minute, the time the telemetry takes to reach Grafana. The checks are the scenarios `@M6-S07` to `@M6-S10`: Prometheus shows the ledger target down then up within the outage; Tempo holds the trace of the submission of an affected transfer, found from the log line that created it, with the spans of the gateway and of the orchestrator and a failed ledger call (unavailable, or refused by the circuit breaker); Loki returns the orchestrator's logs of that trace, and by transfer id the logs of its recovery in the orchestrator and the ledger, and in fraud when the recovery goes through its screening; Tempo holds the trace of that recovery, found by transfer id; and the meters of the orchestrator show the transfers waiting to settle above zero while the ledger is down and back to zero once the run settled, the count of settled transfers rising after the restart, and the balance gauge resuming. The transfer followed is the first affected transfer caught at its reservation when the run has one, otherwise one caught at its posting; the run does not fail for lack of the first.
8. It removes the stack, unless `--keep` is given.

The outage kills the ledger container (`docker compose kill`) and starts it again (`docker compose up --no-deps --wait`); the other services keep running.

With `--outage kafka` the run kills the Kafka container instead, the same way, and the minimum of `--outage-seconds` does not apply. Steps 1 to 4 and 8 are the same. Once the transfers have settled, the run compares the ids of the events in the outbox of the orchestrator and in that of the fraud service with the `ce_id` headers of `payments.transfers` and `payments.fraud.results`, reading the topics again for at most `--recovery-timeout-seconds` while an event is missing. It fails naming each event that is in no record, also when the transfers did not settle; a second record of an event is accepted and counted. It also fails when an outbox holds no event or has deleted a row since the stack was created, since the comparison would then not see every event: a stack of a run is new and keeps its rows for `OUTBOX_PURGE_RETENTION` (`3d`), far longer than the run lasts. An outage during which no event was stored fails the run, and the accounting checks of step 6 follow. The Grafana checks of step 7 are those of the ledger outage and are not run.

The run directory is the evidence of the run, kept after a failure too, with the files of the steps that ran:

| File | Content |
|---|---|
| `settings.json` | the settings of the workload |
| `chaos-settings.json` | the profile, the seed, the time bounds and the outage settings |
| `events.json` | with `--outage kafka`: for each outbox, the number of events stored, of records in its topic and of events sent more than once, and the missing events |
| `machine.json` | the system, the processor, the memory, the Node.js version and the k6 image |
| `snapshot.json` | the opening snapshot |
| `summary.json` | the summary of k6 |
| `outage.json` | when the ledger or Kafka was told to stop, was down, was started again and was ready, and what the outage affected: the affected transfers (their count, and the first twenty), or for Kafka the number of events stored while it was down |
| `performance.json` | the accepted and completed transfers per second, the postings per second, the latency of the requests, and the time the transfers took to settle; the lag of the fraud consumer is not measured by the command (`null`) |
| `checks.json` | each accounting check, whether it passed and its violations |
| `diagnosis.json` | the transfer the diagnosis followed (its id, the id of its submission trace and of its recovery trace, and the stage the outage caught it at: `reservation` or `posting`), and each diagnosis check with its name, whether it passed and its violations |
| `result.json` | whether the run passed and, when it did not, why |

## Following an outage in Grafana

After a [chaos run](#chaos-run) kept with `--keep`, the stack is still up and Grafana shows the outage. This is the path an operator follows from the signal to what happened to an affected transfer; `diagnosis.json` of the run names the transfer the command followed and its two traces. Grafana's port is a free one: `docker port sagapay-load-<run directory name in lower case>-grafana-1 3000` prints it, and Grafana is readable without signing in. Set the time range of every view around the outage (`outage.json` of the run holds its times).

1. See the outage. In the "Ledger balance" view, the panel "Ledger scrape target up" drops to 0 when the ledger is stopped and returns to 1 once it is back, and the panel "Total balance of the accounts" has a gap over the same period. The same series are `up{job="ledger-accounts-service"}` and `balance_accounts` in Explore with the Prometheus data source. In the "Saga" view, the panel "Transfers waiting to settle by state" grows while the ledger is down and drains to zero after it is back, and the panel "Transfers settled per second by outcome" rises after the restart.
2. Find the trace of an affected transfer's submission. In Explore with the Tempo data source, search with TraceQL `{ resource.service.name = "api-gateway" } && { kind = client && status = error && (span.rpc.service = "sagapay.ledger.v1.LedgerService" || span.rpc.method =~ "sagapay[.]ledger[.]v1[.]LedgerService/.*") }`. The query has two conditions on the call because the two kinds of spans name the ledger differently: the gRPC instrumentation writes the service in `rpc.service`, and the span of a refused call writes it in `rpc.method`, before the method. Open a trace of the list: it shows the spans of the gateway and of the orchestrator, and the call to the ledger that failed, a span named `sagapay.ledger.v1.LedgerService/<method>` in error. It shows in one of two ways: the call went out and the ledger was unavailable, and `grpc.status_code` is `UNAVAILABLE`; or the circuit breaker of the orchestrator refused the call, and the span has `circuit_breaker.rejected` set to `true` and no `grpc.status_code`.
3. Read its logs. From the trace, the link to its logs opens Loki with `{service_name=~".+"} | trace_id="<trace id>"`. The orchestrator's lines for that trace carry the transfer id in the field `transfer_id`; the last one says the ledger was unavailable and the transfer is left to the resumption job.
4. Follow the transfer after the outage. Copy the `transfer_id`. The resumption job retries each transfer in a trace of its own: in Explore with the Tempo data source, search with TraceQL `{ name = "transfer-resumption" && span.transfer.id = "<transfer id>" }`. The traces of the retries made while the ledger was down are in error; the first one with a ledger call that succeeded is the recovery. A transfer the outage caught at its reservation is reserved again there (a `ReserveFunds` call) and goes on through fraud screening; one caught at its posting only shows a `PostTransfer` call. Then search Loki with `{service_name=~".+"} | transfer_id="<transfer id>"` over a range that ends after the ledger was back. The lines of the orchestrator and the ledger for this transfer are listed, and those of the fraud service too for a transfer caught at its reservation: the lines of its recovery (for a transfer caught at its posting, the orchestrator's and the ledger's `transfer posted`) are in another trace than the submission's. The transfer id is what links the two.

## Getting a token

Compose also starts Keycloak on port 8180 with the `sagapay` realm. Its users `marco`, `ines`, `hugo`, `julien` and `gina` have the passwords you set in `infra/keycloak.env` (`MARCO_PASSWORD`, `INES_PASSWORD`, `HUGO_PASSWORD`, `JULIEN_PASSWORD` and `GINA_PASSWORD`), and each one's id is the id of the sample account with the same handle ([the manifest](#accounts-and-users-the-manifest)). The public client `sagapay-cli` allows getting a token from the command line:

```bash
set -a; . infra/keycloak.env; set +a    # exports MARCO_PASSWORD
curl -s http://localhost:8180/realms/sagapay/protocol/openid-connect/token \
  -d grant_type=password -d client_id=sagapay-cli -d username=marco -d password="$MARCO_PASSWORD" \
  | jq -r .access_token
```

The token's `sub` is `marco`'s account id and its issuer is `http://localhost:8180/realms/sagapay`
whichever address the token was fetched from, so a browser follows Keycloak's links with no change
to its hosts file. The services check that issuer and keep fetching keys and service tokens at
`http://keycloak:8180`.

After 5 failed logins, the realm locks a user's account for 30 minutes, never permanently. The locked account gets the answer of a wrong password, on the token endpoint and on the login page. A successful login, or 12 hours without a failure, starts the count again; a failure that follows the end of a lock within those 12 hours locks the account at once. Keycloak does not import the realm over one it already holds: a container created before the realm file changed needs `--force-recreate`.

## Running the frontend stack

Set up `.env`, `infra/keycloak.env` and the certificates as above. From the backend checkout, use Docker Compose 2.24.4 or later and point `SAGAPAY_FRONTEND_DIR` at an absolute path to the [frontend checkout](https://github.com/lucas-987/sagapay-frontend). For sibling checkouts:

```bash
export SAGAPAY_FRONTEND_DIR="$(realpath ../sagapay-frontend)"
docker compose --env-file .env -f infra/docker-compose.yml -f infra/docker-compose.frontend.yml up --build --wait
```

Open `http://localhost:8088`. The frontend serves the built SPA and forwards same-origin
`/v1` requests to the gateway on a shared network. Only the SPA on port 8088 and Keycloak
on port 8180 have host bindings, both on `127.0.0.1`. Set `SAGAPAY_BUILD_HTTPS_PROXY`
if the frontend image build needs an HTTPS proxy.

To run the browser tests against this stack, use the [frontend checkout](https://github.com/lucas-987/sagapay-frontend)
and its README: Playwright signs in as `julien`, `gina`, `hugo` and `ines` with the passwords of
`infra/keycloak.env` and confirms a held transfer with `SAGAPAY_FRAUD_VERIFICATION_CODE`. The fraud
check that holds a transfer fires once per sender and new recipient, so run them on a fresh
database (stop the stack with `--volumes`, below).

Use the same two Compose files and environment to stop the stack. `--volumes` also deletes its
databases, so the next run starts empty:

```bash
docker compose --env-file .env -f infra/docker-compose.yml -f infra/docker-compose.frontend.yml down --volumes
```

## Signing in from a browser

The public client `sagapay-frontend` signs customers in with the authorization code flow and PKCE
(S256 required). It accepts the callback `/auth/callback` and the logout return to `/` on the built
SPA (`http://localhost:8088`) and on Vite's dev server (`http://localhost:5173`), and no other
redirect address. Sign in as any of the realm's users with their password from `infra/keycloak.env`.

## Trying the fraud flow

With the default fraud rules, 500.00 EUR sent to a recipient the sender never paid is
flagged. This holds once per recipient: after the transfer is posted the recipient is no
longer new and the same amount is not flagged again. To start over, reset the stack with
`docker compose --env-file .env -f infra/docker-compose.yml down -v`. Every call below goes
through the gateway on port 8080 with the token of the signed-in user, who is the sender
whatever the request says. The commands use `marco` as sender and `ines` as recipient. They
need `curl`, `jq` and `uuidgen`, the verification code in the shell, which `--env-file` does
not provide, and `marco`'s password (see "Getting a token"). The activity stream stays open,
so run it in a second terminal.

A call without a valid token is refused at the gateway:

```bash
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8080/v1/wallet    # 401
```

Terminal 2, the activity stream of the signed-in user. Each event is pushed as it happens;
`-N` keeps `curl` from buffering it:

```bash
set -a; . infra/keycloak.env; set +a    # exports MARCO_PASSWORD
TOKEN=$(curl -s http://localhost:8180/realms/sagapay/protocol/openid-connect/token \
  -d grant_type=password -d client_id=sagapay-cli -d username=marco -d password="$MARCO_PASSWORD" \
  | jq -r .access_token)
curl -N -H "Authorization: Bearer $TOKEN" -H 'Accept: text/event-stream' http://localhost:8080/v1/activity:stream
```

Terminal 1, the transfer:

```bash
set -a; . ./.env; . infra/keycloak.env; set +a    # exports SAGAPAY_FRAUD_VERIFICATION_CODE, MARCO_PASSWORD

# 0. Get marco's token: it names the sender of every call below.
TOKEN=$(curl -s http://localhost:8180/realms/sagapay/protocol/openid-connect/token \
  -d grant_type=password -d client_id=sagapay-cli -d username=marco -d password="$MARCO_PASSWORD" \
  | jq -r .access_token)

RECIPIENT=$(curl -s -H "Authorization: Bearer $TOKEN" 'http://localhost:8080/v1/accounts:lookup?handle=ines' | jq -r .accountId)

# 1. Send the transfer: 202, the body holds the transfer id. The token expires after a few
#    minutes: get a new one when a call answers 401.
ID=$(curl -s -X POST http://localhost:8080/v1/transfers \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H 'Content-Type: application/json' \
  -d "{\"toUserId\": \"$RECIPIENT\", \"amount\": {\"currency\": \"EUR\", \"amount\": \"500.00\"}}" \
  | jq -r .id)

# 2. A moment later the stream shows `event: transfer.blocked`, and the transfer is flagged:
#    "status": "BLOCKED".
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/v1/transfers/$ID | jq .status

# 3. Confirm it with the configured code: 202.
curl -s -o /dev/null -w '%{http_code}\n' -X POST http://localhost:8080/v1/transfers/${ID}:confirm \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"verificationToken\": \"$SAGAPAY_FRAUD_VERIFICATION_CODE\"}"

# 4. The stream shows `event: transfer.posted`, and the transfer is posted: "status": "POSTED".
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/v1/transfers/$ID | jq .status

# 5. marco's wallet, with the new balance: the stream carries no balance, so it is read from the
#    ledger, which serves the wallet of the token's owner.
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8080/v1/wallet | jq .
```

To watch a flagged transfer expire, repeat step 1 to another seeded recipient (`hugo`)
and do not confirm. Once the confirmation window has passed (two minutes by default;
shorten it with `SAGA_CONFIRMATION_WINDOW_MS`), the transfer shows
`"status": "FAILED"` with `"failureReason": "VERIFICATION_EXPIRED"`, and a confirm
answers `410`.

The end-to-end test `LocalStackFraudFlowE2ETest` drives this same stack from
`infra/docker-compose.yml` with a 10 second window: through the gateway for the flow above,
and on each service's own port to check that a service refuses a call without a token.
