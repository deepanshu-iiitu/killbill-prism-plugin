/*
 * Copyright 2024-2026 The Billing Project, LLC
 *
 * The Billing Project licenses this file to you under the Apache License,
 * version 2.0 (the "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at:
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 */

package org.killbill.billing.plugin.prism.servlet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.inject.Inject;
import javax.inject.Singleton;

import org.jooby.MediaType;
import org.jooby.Result;
import org.jooby.Results;
import org.jooby.Status;
import org.jooby.mvc.Body;
import org.jooby.mvc.Header;
import org.jooby.mvc.POST;
import org.jooby.mvc.Path;
import org.killbill.billing.account.api.Account;
import org.killbill.billing.account.api.AccountApiException;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillClock;
import org.killbill.billing.payment.api.PaymentApiException;
import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.killbill.billing.plugin.api.PluginCallContext;
import org.killbill.billing.plugin.api.PluginTenantContext;
import org.killbill.billing.plugin.prism.PrismActivator;
import org.killbill.billing.plugin.prism.PrismConfig;
import org.killbill.billing.plugin.prism.PrismConfigurationHandler;
import org.killbill.billing.plugin.prism.dao.PrismDao;
import org.killbill.billing.plugin.prism.dao.PrismResponseRecord;
import org.killbill.billing.util.callcontext.CallContext;
import org.killbill.billing.util.callcontext.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * Jooby servlet for inbound webhooks.
 *
 * <p>Path: {@code POST /plugins/prism-plugin/webhook/{connector}/{tenant}}.
 * Connector ∈ {@code stripe | adyen}. The tenant UUID is in the URL because
 * webhooks arrive without Kill Bill auth — we need to know which tenant's
 * config to use for HMAC verification.
 *
 * <p>Pipeline (per DESIGN.md §6):
 * <ol>
 *   <li>Look up per-tenant config; reject 400 if the connector has no entry.
 *   <li>Verify the signature using the connector-specific scheme (Stripe HMAC
 *       over {@code timestamp.body}; Adyen HMAC over a colon-joined data
 *       string). Reject 401 on mismatch.
 *   <li>Extract the connector event id and target {@code connector_transaction_id}.
 *   <li>Dedupe via {@code prism_webhooks(connector, event_id)} unique index.
 *   <li>Look up the prior {@code prism_responses} row, update its status,
 *       call {@code PaymentApi.notifyPendingTransactionOfStateChanged} so
 *       Kill Bill advances the PENDING transaction.
 *   <li>Persist the raw event into {@code prism_webhooks} and mark it processed.
 * </ol>
 */
@Singleton
@Path("/webhook")
public class PrismWebhookServlet {

    private static final Logger logger = LoggerFactory.getLogger(PrismWebhookServlet.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Maximum allowed skew between a Stripe webhook's `t` and now (signature replay window). */
    private static final long STRIPE_MAX_SKEW_SECONDS = 5 * 60L;

    private final PrismConfigurationHandler configurationHandler;
    private final PrismDao dao;
    private final OSGIKillbillAPI killbillAPI;
    private final OSGIKillbillClock clock;

    @Inject
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "Shared plugin framework reference, intentional")
    public PrismWebhookServlet(final PrismConfigurationHandler configurationHandler,
                               final PrismDao dao,
                               final OSGIKillbillAPI killbillAPI,
                               final OSGIKillbillClock clock) {
        this.configurationHandler = configurationHandler;
        this.dao = dao;
        this.killbillAPI = killbillAPI;
        this.clock = clock;
    }

    @POST
    @Path("/:connector/:tenant")
    public Result handle(final String connector,
                         final String tenant,
                         @Body final String body,
                         @Header("Stripe-Signature") final Optional<String> stripeSignature) {
        if (body == null || body.isEmpty()) {
            return Results.with("empty body", Status.BAD_REQUEST);
        }

        final UUID kbTenantId;
        try {
            kbTenantId = UUID.fromString(tenant);
        } catch (final IllegalArgumentException e) {
            logger.warn("Webhook rejected: tenant '{}' is not a UUID", tenant);
            return Results.with("invalid tenant", Status.BAD_REQUEST);
        }

        final PrismConfig cfg = configurationHandler.getConfigurable(kbTenantId);
        final PrismConfig.ConnectorCredentials creds = cfg == null ? null : cfg.getConnector(connector);
        if (creds == null) {
            logger.warn("Webhook rejected: no config for connector '{}' on tenant {}", connector, kbTenantId);
            return Results.with("connector not configured", Status.BAD_REQUEST);
        }

        try {
            switch (connector.toLowerCase()) {
                case "stripe":
                    return handleStripe(body, stripeSignature.orElse(null), creds, kbTenantId);
                case "adyen":
                    return handleAdyen(body, creds, kbTenantId);
                default:
                    logger.warn("Webhook rejected: unsupported connector '{}'", connector);
                    return Results.with("unsupported connector", Status.BAD_REQUEST);
            }
        } catch (final RuntimeException e) {
            logger.error("Unhandled error processing webhook connector={} tenant={}", connector, kbTenantId, e);
            return Results.with("internal error", Status.SERVER_ERROR);
        }
    }

    // ========================================================================
    // Stripe
    // ========================================================================

    private Result handleStripe(final String body,
                                final String signatureHeader,
                                final PrismConfig.ConnectorCredentials creds,
                                final UUID kbTenantId) {
        final String secret = creds.getWebhookSecret();
        if (secret == null || secret.isBlank()) {
            logger.warn("Stripe webhook rejected: no webhookSecret in tenant {} config", kbTenantId);
            return Results.with("webhook secret not configured", Status.BAD_REQUEST);
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return Results.with("missing Stripe-Signature header", Status.UNAUTHORIZED);
        }
        if (!verifyStripeSignature(body, signatureHeader, secret)) {
            logger.warn("Stripe webhook rejected: signature mismatch on tenant {}", kbTenantId);
            return Results.with("signature mismatch", Status.UNAUTHORIZED);
        }

        final JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (final Exception e) {
            return Results.with("invalid JSON", Status.BAD_REQUEST);
        }

        final String eventId = textOrNull(root.get("id"));
        final String eventType = textOrNull(root.get("type"));
        final JsonNode obj = root.path("data").path("object");
        final String connectorTransactionId = textOrNull(obj.get("id"));

        if (eventId == null) {
            return Results.with("missing event id", Status.BAD_REQUEST);
        }
        return dispatch("stripe", eventId, eventType, body, connectorTransactionId,
                stripeStatusFor(eventType), kbTenantId, Results.ok("{\"received\":true}").type(MediaType.json));
    }

    private static boolean verifyStripeSignature(final String body, final String header, final String secret) {
        Map<String, String> parts = new LinkedHashMap<>();
        for (final String chunk : header.split(",")) {
            final int eq = chunk.indexOf('=');
            if (eq > 0) {
                parts.put(chunk.substring(0, eq).trim(), chunk.substring(eq + 1).trim());
            }
        }
        final String timestamp = parts.get("t");
        final String v1 = parts.get("v1");
        if (timestamp == null || v1 == null) {
            return false;
        }
        try {
            final long ts = Long.parseLong(timestamp);
            if (Math.abs(System.currentTimeMillis() / 1000L - ts) > STRIPE_MAX_SKEW_SECONDS) {
                return false;
            }
        } catch (final NumberFormatException e) {
            return false;
        }
        final String signed = timestamp + "." + body;
        final byte[] computed = hmacSha256(secret.getBytes(StandardCharsets.UTF_8),
                signed.getBytes(StandardCharsets.UTF_8));
        return MessageDigest.isEqual(HexCodec.toHex(computed).getBytes(StandardCharsets.UTF_8),
                v1.getBytes(StandardCharsets.UTF_8));
    }

    private static String stripeStatusFor(final String eventType) {
        if (eventType == null) {
            return PaymentPluginStatus.UNDEFINED.name();
        }
        switch (eventType) {
            case "payment_intent.succeeded":
            case "charge.succeeded":
            case "charge.captured":
            case "charge.refunded":
            case "payment_intent.canceled":
            case "refund.updated":
                return PaymentPluginStatus.PROCESSED.name();
            case "payment_intent.payment_failed":
            case "charge.failed":
            case "charge.refund.failed":
                return PaymentPluginStatus.ERROR.name();
            case "payment_intent.processing":
            case "payment_intent.requires_action":
                return PaymentPluginStatus.PENDING.name();
            default:
                return PaymentPluginStatus.UNDEFINED.name();
        }
    }

    // ========================================================================
    // Adyen
    // ========================================================================

    private Result handleAdyen(final String body,
                               final PrismConfig.ConnectorCredentials creds,
                               final UUID kbTenantId) {
        final String hmacKey = creds.getHmacKey();
        if (hmacKey == null || hmacKey.isBlank()) {
            logger.warn("Adyen webhook rejected: no hmacKey in tenant {} config", kbTenantId);
            return Results.with("hmacKey not configured", Status.BAD_REQUEST);
        }

        final JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (final Exception e) {
            return Results.with("invalid JSON", Status.BAD_REQUEST);
        }

        final byte[] hmacKeyBytes;
        try {
            hmacKeyBytes = HexCodec.fromHex(hmacKey);
        } catch (final IllegalArgumentException e) {
            logger.error("Adyen hmacKey for tenant {} is not valid hex — rejecting", kbTenantId);
            return Results.with("hmacKey not hex", Status.BAD_REQUEST);
        }

        final JsonNode items = root.path("notificationItems");
        if (!items.isArray() || items.isEmpty()) {
            return Results.with("no notificationItems", Status.BAD_REQUEST);
        }

        for (final JsonNode wrap : items) {
            final JsonNode item = wrap.path("NotificationRequestItem");
            if (item.isMissingNode()) {
                continue;
            }
            if (!verifyAdyenItemHmac(item, hmacKeyBytes)) {
                logger.warn("Adyen webhook rejected: HMAC mismatch on tenant {}", kbTenantId);
                return Results.with("signature mismatch", Status.UNAUTHORIZED);
            }
            final String pspReference = textOrNull(item.get("pspReference"));
            final String eventCode = textOrNull(item.get("eventCode"));
            final boolean success = "true".equalsIgnoreCase(textOrNull(item.get("success")));
            final String eventId = pspReference == null ? null : pspReference + ":" + eventCode;
            if (eventId == null) {
                continue;
            }
            final String connectorTransactionId = textOrNull(item.get("originalReference"));
            final String connectorTxnId = connectorTransactionId != null ? connectorTransactionId : pspReference;
            dispatch("adyen", eventId, eventCode, item.toString(), connectorTxnId,
                    adyenStatusFor(eventCode, success), kbTenantId, null);
        }
        return Results.with("[accepted]", Status.OK).type(MediaType.plain);
    }

    private static boolean verifyAdyenItemHmac(final JsonNode item, final byte[] hmacKey) {
        final String expected = textOrNull(item.path("additionalData").get("hmacSignature"));
        if (expected == null) {
            return false;
        }
        final JsonNode amount = item.path("amount");
        final String signed = String.join(":",
                nullSafe(textOrNull(item.get("pspReference"))),
                nullSafe(textOrNull(item.get("originalReference"))),
                nullSafe(textOrNull(item.get("merchantAccountCode"))),
                nullSafe(textOrNull(item.get("merchantReference"))),
                nullSafe(textOrNull(amount.get("value"))),
                nullSafe(textOrNull(amount.get("currency"))),
                nullSafe(textOrNull(item.get("eventCode"))),
                nullSafe(textOrNull(item.get("success"))));
        final byte[] computed = hmacSha256(hmacKey, signed.getBytes(StandardCharsets.UTF_8));
        final String encoded = Base64.getEncoder().encodeToString(computed);
        return MessageDigest.isEqual(encoded.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private static String adyenStatusFor(final String eventCode, final boolean success) {
        if (eventCode == null) {
            return PaymentPluginStatus.UNDEFINED.name();
        }
        if (!success) {
            return PaymentPluginStatus.ERROR.name();
        }
        switch (eventCode) {
            case "AUTHORISATION":
            case "CAPTURE":
            case "REFUND":
            case "CANCELLATION":
            case "CANCEL_OR_REFUND":
                return PaymentPluginStatus.PROCESSED.name();
            case "PENDING":
                return PaymentPluginStatus.PENDING.name();
            case "REFUND_FAILED":
            case "REFUNDED_REVERSED":
                return PaymentPluginStatus.ERROR.name();
            default:
                return PaymentPluginStatus.UNDEFINED.name();
        }
    }

    // ========================================================================
    // Common dispatch: dedupe, update prism_responses, notify KB, persist webhook
    // ========================================================================

    private Result dispatch(final String connector,
                            final String eventId,
                            final String eventType,
                            final String payload,
                            final String connectorTransactionId,
                            final String newStatusName,
                            final UUID kbTenantId,
                            final Result okResult) {
        // 1. Idempotency: have we already processed this event?
        final Optional<?> existing = dao.getWebhook(connector, eventId);
        if (existing.isPresent()) {
            logger.info("Duplicate webhook event {}:{} — already recorded, skipping", connector, eventId);
            return okResult == null ? Results.ok() : okResult;
        }

        // 2. Find the prior prism_responses row by (connector, connectorTransactionId).
        final Optional<PrismResponseRecord> priorOpt = connectorTransactionId == null
                ? Optional.empty()
                : dao.getResponseByConnectorTransactionId(connector, connectorTransactionId, kbTenantId);

        // 3. Persist the raw event. The (connector, event_id) unique index dedupes redelivery.
        long webhookRecordId = 0;
        try {
            webhookRecordId = dao.addWebhook(connector, eventId, eventType, payload,
                    priorOpt.map(r -> safeUuid(r.kbAccountId())).orElse(null),
                    priorOpt.map(r -> safeUuid(r.kbPaymentId())).orElse(null),
                    priorOpt.map(r -> safeUuid(r.kbPaymentTransactionId())).orElse(null),
                    kbTenantId);
        } catch (final RuntimeException e) {
            // Most likely a race-condition duplicate (concurrent delivery). Treat as success.
            logger.info("Webhook event {}:{} could not be inserted (likely duplicate): {}",
                    connector, eventId, e.getMessage());
            return okResult == null ? Results.ok() : okResult;
        }

        if (priorOpt.isEmpty()) {
            logger.warn("Webhook {}:{} has no matching prism_responses row for connectorTxn={} — recorded but cannot advance KB state",
                    connector, eventId, connectorTransactionId);
            dao.markWebhookProcessed(webhookRecordId, "no_matching_response");
            return okResult == null ? Results.ok() : okResult;
        }

        final PrismResponseRecord prior = priorOpt.get();

        // 4. Update prism_responses status if it changed.
        if (!newStatusName.equals(prior.transactionStatus())) {
            dao.updateResponseStatus(prior.recordId(), newStatusName, eventType, null, null);
        }

        // 5. Tell Kill Bill the pending transaction has moved.
        notifyKillBill(prior, newStatusName, kbTenantId);

        dao.markWebhookProcessed(webhookRecordId, null);
        return okResult == null ? Results.ok() : okResult;
    }

    private void notifyKillBill(final PrismResponseRecord r, final String newStatusName, final UUID kbTenantId) {
        if (!PaymentPluginStatus.PROCESSED.name().equals(newStatusName)
                && !PaymentPluginStatus.ERROR.name().equals(newStatusName)) {
            return; // PENDING / UNDEFINED → don't move KB state
        }
        final UUID kbAccountId = safeUuid(r.kbAccountId());
        final UUID kbTransactionId = safeUuid(r.kbPaymentTransactionId());
        if (kbAccountId == null || kbTransactionId == null) {
            return;
        }
        final TenantContext tc = new PluginTenantContext(kbAccountId, kbTenantId);
        final CallContext cc = new PluginCallContext(PrismActivator.PLUGIN_NAME,
                clock.getClock().getUTCNow(), kbAccountId, kbTenantId);
        try {
            final Account account = killbillAPI.getAccountUserApi().getAccountById(kbAccountId, tc);
            killbillAPI.getPaymentApi().notifyPendingTransactionOfStateChanged(
                    account,
                    kbTransactionId,
                    PaymentPluginStatus.PROCESSED.name().equals(newStatusName),
                    cc);
        } catch (final AccountApiException | PaymentApiException e) {
            logger.warn("Failed to notify Kill Bill of state change for transaction {} (account {}): {}",
                    kbTransactionId, kbAccountId, e.getMessage());
        }
    }

    // ========================================================================
    // Helpers
    // ========================================================================

    private static byte[] hmacSha256(final byte[] key, final byte[] data) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (final Exception e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }

    private static String textOrNull(final JsonNode n) {
        return (n == null || n.isNull() || !n.isValueNode()) ? null : n.asText();
    }

    private static String nullSafe(final String s) {
        return s == null ? "" : s;
    }

    private static UUID safeUuid(final String s) {
        if (s == null) return null;
        try {
            return UUID.fromString(s);
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }
}
