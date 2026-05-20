<!--
Copyright 2024-2026 The Billing Project, LLC

The Billing Project licenses this file to you under the Apache License,
version 2.0 (the "License"); you may not use this file except in compliance
with the License. You may obtain a copy of the License at:

  http://www.apache.org/licenses/LICENSE-2.0
-->

# Changelog

All notable changes to **killbill-prism-plugin** are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.0.1] — 2026-05-19

Initial scaffold. A Kill Bill payment plugin that fans one integration out to many
payment processors via the [Hyperswitch Prism](https://github.com/juspay/hyperswitch-prism)
unified-connector library.

### Added

- **OSGi bundle** targeting Kill Bill `0.24.x` (Java 11 bytecode for runtime parity
  with the official `killbill/killbill:0.24.18` image).
- **Per-tenant YAML configuration** (`PrismConfig` + `PrismConfigurationHandler`)
  uploaded to `POST /1.0/kb/tenants/uploadPluginConfig/prism-plugin`; supports
  a `defaultConnector` plus arbitrary per-connector credentials.
- **`PrismClientFactory`** — reflective boundary to the Prism SDK
  (`com.juspay.hyperswitch.prism.*`); caches `PaymentClient` per
  `(tenantId, connector)`. All `Class.forName` / `Method.invoke` calls confined
  to this one class (verified by grep).
- **`PrismPaymentPluginApi`** implementing the 13 `PaymentPluginApi` methods:
  `authorizePayment`, `capturePayment`, `purchasePayment`, `voidPayment`,
  `creditPayment` (graceful `ERROR` — Prism has no credit flow),
  `refundPayment`, `getPaymentInfo` (refreshes PENDING rows from the gateway),
  plus full payment-method CRUD (`add`/`delete`/`getDetail`/`getMethods`/
  `setDefault`/`search`/`reset`) with **raw-card-data rejection** at the door.
- **JDBI v2 DAO** (`PrismDao` + 3 record POJOs) backed by three tables in
  `src/main/resources/ddl.sql`:
  `prism_payment_methods`, `prism_responses`, `prism_webhooks`. The webhooks
  table has a unique index on `(connector, event_id)` for idempotent redelivery.
- **Webhook handling** at `POST /plugins/prism-plugin/webhook/{connector}/{tenantId}`:
  - Stripe: HMAC-SHA256 over `timestamp.body` with `Stripe-Signature` header,
    5-minute timestamp tolerance, timing-safe compare.
  - Adyen: HMAC-SHA256 over the colon-joined item fields, base64-encoded,
    compared against `additionalData.hmacSignature` using a hex-decoded HMAC key.
  - Both deduped via the unique webhooks index; both notify Kill Bill via
    `PaymentApi.notifyPendingTransactionOfStateChanged` for `PROCESSED`/`ERROR`
    outcomes.
- **Healthcheck**: OSGi `Healthcheck` service + Jooby route at
  `GET /plugins/prism-plugin/healthcheck`.
- **Status mapping** locked in by tests: every Prism `PaymentStatus` /
  `RefundStatus` enum name to Kill Bill's `PaymentPluginStatus`, and SDK
  exception classes to `CANCELED` (network couldn't reach gateway) /
  `UNDEFINED` (gateway might have processed) / `ERROR` (gateway-confirmed
  rejection). See [DESIGN.md §5](./DESIGN.md#5-status-mapping).
- **Test suite (76 unit tests, all passing)**:
  - `PrismStatusMappingTest` — 46 `@DataProvider`-driven cases.
  - `PrismDaoTest` — 13 cases against in-memory H2 in MySQL compat mode.
  - `PrismClientFactoryTest` — 5 cases exercising the reflective builder wiring
    through stub SDK classes in `src/test/java/com/juspay/...`.
  - `PrismWebhookServletTest` — 12 cases covering both signature schemes
    (valid, tampered, missing, stale timestamp, duplicate) and the KB
    state-change notification path.
- **Stripe integration test suite** behind the `-Pintegration` Maven profile.
  Double-gated: skips cleanly if `STRIPE_TEST_API_KEY` is unset OR if the
  loaded `PaymentClient` is the test stub (no `authorize` method).
- **GitHub Actions CI** (`.github/workflows/ci.yml`) — `mvn clean verify` on
  Temurin 17 with a Maven cache, uploads the built JAR as an artifact.
- **DESIGN.md** — architecture, status mapping, idempotency, webhook design,
  v1 scope, and the SDK-binding section that documents the path to remove
  the reflective boundary once `io.hyperswitch:prism` ships to Maven Central.
- **Local-dev stack** at [`../infra/`](../infra/): MariaDB 10.6 + Kill Bill
  0.24.18 + Kaui via docker-compose, with a one-shot sidecar that loads the
  Kill Bill schema. [`../scripts/e2e-test.sh`](../scripts/e2e-test.sh) walks
  the full payment flow from a fresh stack.

### Known limitations

- **Not on Maven Central.** Currently a `0.0.1-SNAPSHOT` build.
- **Prism SDK gate.** `io.hyperswitch:prism` is not yet on Maven Central
  either; until it is, the plugin loads with `state=RUNNING` but registers
  no `PaymentPluginApi` service. Real gateway traffic requires
  `make pack` in the cloned hyperswitch-prism SDK followed by
  `mvn install:install-file` — full instructions in
  [DESIGN.md §SDK-binding](./DESIGN.md#9-sdk-binding).
- **v1 connectors:** Stripe and Adyen only. Adding another connector means
  extending the switch in `PrismClientFactory.build(...)` plus adding the
  signature verifier branch in `PrismWebhookServlet`.
- **Out of scope for v1:** Hosted Payment Page (`buildFormDescriptor`),
  3-D Secure / SCA, in-plugin tokenisation, `creditPayment`,
  `searchPayments`, a Janitor for `UNDEFINED`-status reconciliation.

[Unreleased]: https://github.com/deepanshu-iiitu/killbill-prism-plugin/compare/v0.0.1...HEAD
[0.0.1]: https://github.com/deepanshu-iiitu/killbill-prism-plugin/releases/tag/v0.0.1
