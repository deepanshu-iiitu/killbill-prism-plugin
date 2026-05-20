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

package org.killbill.billing.plugin.prism;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import org.joda.time.DateTime;
import org.killbill.billing.catalog.api.Currency;
import org.killbill.billing.osgi.libs.killbill.OSGIConfigPropertiesService;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.payment.api.PaymentMethodPlugin;
import org.killbill.billing.payment.api.PluginProperty;
import org.killbill.billing.payment.api.TransactionType;
import org.killbill.billing.payment.plugin.api.GatewayNotification;
import org.killbill.billing.payment.plugin.api.HostedPaymentPageFormDescriptor;
import org.killbill.billing.payment.plugin.api.PaymentMethodInfoPlugin;
import org.killbill.billing.payment.plugin.api.PaymentPluginApi;
import org.killbill.billing.payment.plugin.api.PaymentPluginApiException;
import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.killbill.billing.payment.plugin.api.PaymentTransactionInfoPlugin;
import org.killbill.billing.plugin.api.PluginProperties;
import org.killbill.billing.plugin.api.payment.PluginPaymentMethodInfoPlugin;
import org.killbill.billing.plugin.api.payment.PluginPaymentMethodPlugin;
import org.killbill.billing.plugin.api.payment.PluginPaymentTransactionInfoPlugin;
import org.killbill.billing.plugin.prism.dao.PrismDao;
import org.killbill.billing.plugin.prism.dao.PrismPaymentMethodRecord;
import org.killbill.billing.plugin.prism.dao.PrismResponseRecord;
import org.killbill.billing.util.callcontext.CallContext;
import org.killbill.billing.util.callcontext.TenantContext;
import org.killbill.billing.util.entity.Pagination;
import org.killbill.clock.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Payment-flow implementation for the Prism plugin.
 *
 * <p><strong>Why implements rather than extends.</strong> The framework's
 * {@code PluginPaymentPluginApi<RESP_R, RESP_T, PM_R, PM_T>} is parameterised
 * by jOOQ-generated {@code UpdatableRecord} / {@code Table} types. We use a
 * JDBI-based {@link PrismDao} instead — see DESIGN.md §SDK-binding's sister
 * TODO. Once we wire jOOQ codegen, this class switches to
 * {@code extends PluginPaymentPluginApi<...>} and the helpers below collapse
 * into inherited methods. For now everything is here.
 */
public class PrismPaymentPluginApi implements PaymentPluginApi {

    private static final Logger logger = LoggerFactory.getLogger(PrismPaymentPluginApi.class);

    /** Plugin property that overrides which Prism connector to route through. */
    public static final String PROPERTY_PRISM_CONNECTOR = "prismConnector";
    /** Plugin property carrying a pre-tokenized connector token (e.g. Stripe {@code pm_…}). */
    public static final String PROPERTY_PRISM_CONNECTOR_TOKEN = "prismConnectorToken";
    /** Plugin property carrying a connector customer id (e.g. Stripe {@code cus_…}, Adyen shopperReference). */
    public static final String PROPERTY_PRISM_CONNECTOR_CUSTOMER_ID = "prismConnectorCustomerId";

    /**
     * Plugin properties that must never appear in {@code addPaymentMethod} —
     * the Prism plugin only accepts pre-tokenized payment methods.
     * Names match the framework's {@link PluginPaymentPluginApi} constants.
     */
    private static final String[] FORBIDDEN_RAW_CARD_PROPERTIES = {
            "ccNumber", "ccVerificationValue", "ccTrackData"
    };

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PrismConfigurationHandler configurationHandler;
    private final PrismClientFactory clientFactory;
    private final PrismDao dao;
    @SuppressWarnings("unused")
    private final OSGIKillbillAPI killbillAPI;
    @SuppressWarnings("unused")
    private final OSGIConfigPropertiesService configProperties;
    private final Clock clock;

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "Shared plugin framework reference, intentional")
    public PrismPaymentPluginApi(final PrismConfigurationHandler configurationHandler,
                                 final PrismClientFactory clientFactory,
                                 final PrismDao dao,
                                 final OSGIKillbillAPI killbillAPI,
                                 final OSGIConfigPropertiesService configProperties,
                                 final Clock clock) {
        this.configurationHandler = configurationHandler;
        this.clientFactory = clientFactory;
        this.dao = dao;
        this.killbillAPI = killbillAPI;
        this.configProperties = configProperties;
        this.clock = clock;
    }

    // ========================================================================
    // Payment flows
    // ========================================================================

    @Override
    public PaymentTransactionInfoPlugin authorizePayment(final UUID kbAccountId,
                                                         final UUID kbPaymentId,
                                                         final UUID kbTransactionId,
                                                         final UUID kbPaymentMethodId,
                                                         final BigDecimal amount,
                                                         final Currency currency,
                                                         final Iterable<PluginProperty> properties,
                                                         final CallContext context) throws PaymentPluginApiException {
        return doPayWithSdk(TransactionType.AUTHORIZE, kbAccountId, kbPaymentId, kbTransactionId,
                kbPaymentMethodId, amount, currency, properties, context, /* autoCapture= */ false);
    }

    @Override
    public PaymentTransactionInfoPlugin purchasePayment(final UUID kbAccountId,
                                                        final UUID kbPaymentId,
                                                        final UUID kbTransactionId,
                                                        final UUID kbPaymentMethodId,
                                                        final BigDecimal amount,
                                                        final Currency currency,
                                                        final Iterable<PluginProperty> properties,
                                                        final CallContext context) throws PaymentPluginApiException {
        return doPayWithSdk(TransactionType.PURCHASE, kbAccountId, kbPaymentId, kbTransactionId,
                kbPaymentMethodId, amount, currency, properties, context, /* autoCapture= */ true);
    }

    private PaymentTransactionInfoPlugin doPayWithSdk(final TransactionType txType,
                                                      final UUID kbAccountId,
                                                      final UUID kbPaymentId,
                                                      final UUID kbTransactionId,
                                                      final UUID kbPaymentMethodId,
                                                      final BigDecimal amount,
                                                      final Currency currency,
                                                      final Iterable<PluginProperty> properties,
                                                      final CallContext context,
                                                      final boolean autoCapture) throws PaymentPluginApiException {
        final UUID kbTenantId = context.getTenantId();
        final Optional<PaymentTransactionInfoPlugin> replay = existingTransaction(kbPaymentId, kbTransactionId, kbTenantId);
        if (replay.isPresent()) {
            logger.info("Idempotent replay: {} transaction {} already processed — returning stored result", txType, kbTransactionId);
            return replay.get();
        }
        final String connector = resolveConnector(kbPaymentMethodId, kbTenantId, properties);
        final String connectorToken = resolveConnectorToken(kbPaymentMethodId, kbTenantId, properties);
        final long minorAmount = toMinorUnits(amount, currency);

        final PrismClientFactory.PrismResult result = clientFactory.authorize(
                kbTenantId, connector, kbTransactionId, kbPaymentId,
                minorAmount, currency.toString(), autoCapture, connectorToken);

        persistResponse(kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                connector, txType, amount, currency, result, kbTenantId);
        return buildTransactionInfo(kbPaymentId, kbTransactionId, txType, amount, currency, result);
    }

    @Override
    public PaymentTransactionInfoPlugin capturePayment(final UUID kbAccountId,
                                                       final UUID kbPaymentId,
                                                       final UUID kbTransactionId,
                                                       final UUID kbPaymentMethodId,
                                                       final BigDecimal amount,
                                                       final Currency currency,
                                                       final Iterable<PluginProperty> properties,
                                                       final CallContext context) throws PaymentPluginApiException {
        final UUID kbTenantId = context.getTenantId();
        final Optional<PaymentTransactionInfoPlugin> replay = existingTransaction(kbPaymentId, kbTransactionId, kbTenantId);
        if (replay.isPresent()) {
            return replay.get();
        }
        final PrismResponseRecord prior = findCapturableAuth(kbPaymentId, kbTenantId);
        final long minorAmount = toMinorUnits(amount, currency);

        final PrismClientFactory.PrismResult result = clientFactory.capture(
                kbTenantId, prior.connector(), kbTransactionId, prior.connectorTransactionId(),
                minorAmount, currency.toString());

        persistResponse(kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                prior.connector(), TransactionType.CAPTURE, amount, currency, result, kbTenantId);
        return buildTransactionInfo(kbPaymentId, kbTransactionId, TransactionType.CAPTURE, amount, currency, result);
    }

    @Override
    public PaymentTransactionInfoPlugin voidPayment(final UUID kbAccountId,
                                                    final UUID kbPaymentId,
                                                    final UUID kbTransactionId,
                                                    final UUID kbPaymentMethodId,
                                                    final Iterable<PluginProperty> properties,
                                                    final CallContext context) throws PaymentPluginApiException {
        final UUID kbTenantId = context.getTenantId();
        final Optional<PaymentTransactionInfoPlugin> replay = existingTransaction(kbPaymentId, kbTransactionId, kbTenantId);
        if (replay.isPresent()) {
            return replay.get();
        }
        final PrismResponseRecord prior = findCapturableAuth(kbPaymentId, kbTenantId);

        final PrismClientFactory.PrismResult result = clientFactory.void_(
                kbTenantId, prior.connector(), kbTransactionId, prior.connectorTransactionId());

        persistResponse(kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                prior.connector(), TransactionType.VOID, /* amount= */ null, /* currency= */ null,
                result, kbTenantId);
        return buildTransactionInfo(kbPaymentId, kbTransactionId, TransactionType.VOID,
                /* amount= */ null, /* currency= */ null, result);
    }

    @Override
    public PaymentTransactionInfoPlugin creditPayment(final UUID kbAccountId,
                                                      final UUID kbPaymentId,
                                                      final UUID kbTransactionId,
                                                      final UUID kbPaymentMethodId,
                                                      final BigDecimal amount,
                                                      final Currency currency,
                                                      final Iterable<PluginProperty> properties,
                                                      final CallContext context) throws PaymentPluginApiException {
        // Prism's PaymentClient does not expose a credit/payout flow. Refunds
        // need a prior charge, which is not what creditPayment models. Until we
        // wire up PrismClientFactory's PayoutClient counterpart (v2), surface a
        // clean ERROR rather than crashing the framework.
        final PrismClientFactory.PrismResult result = new PrismClientFactory.PrismResult(
                PaymentPluginStatus.ERROR, null, null, "UNSUPPORTED_OPERATION",
                "creditPayment is not supported by Prism's PaymentClient; use refundPayment or a PayoutClient (v2)",
                null);
        final String connector = resolveConnector(kbPaymentMethodId, context.getTenantId(), properties);
        persistResponse(kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                connector, TransactionType.CREDIT, amount, currency, result, context.getTenantId());
        return buildTransactionInfo(kbPaymentId, kbTransactionId, TransactionType.CREDIT, amount, currency, result);
    }

    @Override
    public PaymentTransactionInfoPlugin refundPayment(final UUID kbAccountId,
                                                      final UUID kbPaymentId,
                                                      final UUID kbTransactionId,
                                                      final UUID kbPaymentMethodId,
                                                      final BigDecimal amount,
                                                      final Currency currency,
                                                      final Iterable<PluginProperty> properties,
                                                      final CallContext context) throws PaymentPluginApiException {
        final UUID kbTenantId = context.getTenantId();
        final Optional<PaymentTransactionInfoPlugin> replay = existingTransaction(kbPaymentId, kbTransactionId, kbTenantId);
        if (replay.isPresent()) {
            return replay.get();
        }
        final PrismResponseRecord prior = findRefundableCharge(kbPaymentId, kbTenantId);
        final long minorAmount = toMinorUnits(amount, currency);
        final String reason = PluginProperties.findPluginPropertyValue("refundReason", properties);

        final PrismClientFactory.PrismResult result = clientFactory.refund(
                kbTenantId, prior.connector(), kbTransactionId, prior.connectorTransactionId(),
                minorAmount, currency.toString(), reason);

        persistResponse(kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                prior.connector(), TransactionType.REFUND, amount, currency, result, kbTenantId);
        return buildTransactionInfo(kbPaymentId, kbTransactionId, TransactionType.REFUND, amount, currency, result);
    }

    @Override
    public List<PaymentTransactionInfoPlugin> getPaymentInfo(final UUID kbAccountId,
                                                             final UUID kbPaymentId,
                                                             final Iterable<PluginProperty> properties,
                                                             final TenantContext context) throws PaymentPluginApiException {
        final UUID kbTenantId = context.getTenantId();
        final List<PrismResponseRecord> records = dao.getResponses(kbPaymentId, kbTenantId);
        final List<PaymentTransactionInfoPlugin> out = new ArrayList<>(records.size());
        for (PrismResponseRecord r : records) {
            r = maybeRefreshPending(r, kbTenantId);
            out.add(buildTransactionInfoFromRecord(r));
        }
        return out;
    }

    /**
     * If a stored response is still PENDING and has a connector transaction id,
     * ask Prism for the current status. Updates the row + returns the refreshed
     * record on success; returns the original record on failure (we don't want
     * a flaky upstream to break {@code getPaymentInfo}).
     */
    private PrismResponseRecord maybeRefreshPending(final PrismResponseRecord r, final UUID kbTenantId) {
        if (!PaymentPluginStatus.PENDING.name().equals(r.transactionStatus())) {
            return r;
        }
        if (r.connectorTransactionId() == null) {
            return r;
        }
        try {
            final PrismClientFactory.PrismResult fresh = clientFactory.get(
                    kbTenantId, r.connector(), r.connectorTransactionId());
            if (fresh.status() == PaymentPluginStatus.PENDING) {
                return r;
            }
            dao.updateResponseStatus(r.recordId(), fresh.status().name(),
                    fresh.connectorResponseStatus(), fresh.connectorErrorCode(), fresh.connectorErrorMessage());
            return new PrismResponseRecord(
                    r.recordId(), r.kbAccountId(), r.kbPaymentId(), r.kbPaymentTransactionId(),
                    r.kbPaymentMethodId(), r.connector(), r.transactionType(), fresh.status().name(),
                    r.amount(), r.currency(), r.connectorTransactionId(),
                    fresh.connectorResponseStatus(), fresh.connectorErrorCode(), fresh.connectorErrorMessage(),
                    r.rawResponse(), r.createdDate(), r.updatedDate(), r.kbTenantId());
        } catch (final RuntimeException e) {
            logger.warn("Failed to refresh PENDING response {} (connector={}, txn={}) — returning stored value",
                    r.recordId(), r.connector(), r.connectorTransactionId(), e);
            return r;
        }
    }

    // ========================================================================
    // Helpers
    // ========================================================================

    /**
     * Idempotency guard. Kill Bill re-drives operations (after timeouts,
     * restarts, or janitor reconciliation) with the same {@code kbTransactionId}.
     * If we already recorded a response for it, replay that result instead of
     * calling the gateway again — otherwise a retry double-charges. The DB's
     * unique index on {@code kb_payment_transaction_id} backstops this against
     * races (KB also serializes payment ops per account).
     */
    private Optional<PaymentTransactionInfoPlugin> existingTransaction(final UUID kbPaymentId,
                                                                       final UUID kbTransactionId,
                                                                       final UUID kbTenantId) {
        return dao.getResponses(kbPaymentId, kbTenantId).stream()
                .filter(r -> kbTransactionId.toString().equals(r.kbPaymentTransactionId()))
                .reduce((a, b) -> b) // most recent
                .map(this::buildTransactionInfoFromRecord);
    }

    private String resolveConnector(final UUID kbPaymentMethodId,
                                    final UUID kbTenantId,
                                    final Iterable<PluginProperty> properties) throws PaymentPluginApiException {
        // 1. Plugin property override (per-request).
        final String fromProps = PluginProperties.findPluginPropertyValue(PROPERTY_PRISM_CONNECTOR, properties);
        if (fromProps != null && !fromProps.isBlank()) {
            return fromProps.trim();
        }
        // 2. Stored on the payment method.
        if (kbPaymentMethodId != null) {
            final Optional<PrismPaymentMethodRecord> pm = dao.getPaymentMethod(kbPaymentMethodId, kbTenantId);
            if (pm.isPresent() && pm.get().connector() != null) {
                return pm.get().connector();
            }
        }
        // 3. Tenant-config default.
        final PrismConfig cfg = configurationHandler.getConfigurable(kbTenantId);
        if (cfg != null && cfg.getDefaultConnector() != null && !cfg.getDefaultConnector().isBlank()) {
            return cfg.getDefaultConnector();
        }
        throw new PaymentPluginApiException(null,
                "Cannot resolve Prism connector: missing plugin property '" + PROPERTY_PRISM_CONNECTOR
                        + "', no connector stored on payment method " + kbPaymentMethodId
                        + ", and no defaultConnector in tenant config.");
    }

    private String resolveConnectorToken(final UUID kbPaymentMethodId,
                                         final UUID kbTenantId,
                                         final Iterable<PluginProperty> properties) {
        final String fromProps = PluginProperties.findPluginPropertyValue(PROPERTY_PRISM_CONNECTOR_TOKEN, properties);
        if (fromProps != null && !fromProps.isBlank()) {
            return fromProps;
        }
        if (kbPaymentMethodId == null) {
            return null;
        }
        return dao.getPaymentMethod(kbPaymentMethodId, kbTenantId)
                .map(PrismPaymentMethodRecord::connectorToken)
                .orElse(null);
    }

    private PrismResponseRecord findCapturableAuth(final UUID kbPaymentId, final UUID kbTenantId)
            throws PaymentPluginApiException {
        return dao.getResponses(kbPaymentId, kbTenantId).stream()
                .filter(r -> TransactionType.AUTHORIZE.name().equals(r.transactionType())
                        || TransactionType.PURCHASE.name().equals(r.transactionType()))
                // Only a successfully-authorized charge can be captured/voided —
                // skip pending (e.g. 3DS) or failed auths.
                .filter(r -> PaymentPluginStatus.PROCESSED.name().equals(r.transactionStatus()))
                .filter(r -> r.connectorTransactionId() != null)
                .reduce((a, b) -> b)  // most recent
                .orElseThrow(() -> new PaymentPluginApiException(null,
                        "No prior successful authorize/purchase with connector_transaction_id for payment " + kbPaymentId));
    }

    private PrismResponseRecord findRefundableCharge(final UUID kbPaymentId, final UUID kbTenantId)
            throws PaymentPluginApiException {
        return dao.getResponses(kbPaymentId, kbTenantId).stream()
                .filter(r -> TransactionType.CAPTURE.name().equals(r.transactionType())
                        || TransactionType.PURCHASE.name().equals(r.transactionType()))
                .filter(r -> PaymentPluginStatus.PROCESSED.name().equals(r.transactionStatus()))
                .filter(r -> r.connectorTransactionId() != null)
                .reduce((a, b) -> b)  // most recent
                .orElseThrow(() -> new PaymentPluginApiException(null,
                        "No prior captured/purchased response to refund for payment " + kbPaymentId));
    }

    /**
     * Converts a Kill Bill {@link BigDecimal} amount + ISO currency to Prism's
     * {@code Money.minorAmount} (long). Uses {@code java.util.Currency.getDefaultFractionDigits()}
     * to find the exponent — zero-decimal currencies like JPY are handled correctly.
     */
    private static long toMinorUnits(final BigDecimal amount, final Currency currency) throws PaymentPluginApiException {
        if (amount == null || currency == null) {
            throw new PaymentPluginApiException(null, "Missing amount or currency");
        }
        try {
            final int exponent = java.util.Currency.getInstance(currency.toString()).getDefaultFractionDigits();
            return amount.movePointRight(exponent).longValueExact();
        } catch (final ArithmeticException e) {
            throw new PaymentPluginApiException(null, "Amount " + amount + " does not fit in minor units for " + currency);
        }
    }

    private void persistResponse(final UUID kbAccountId,
                                 final UUID kbPaymentId,
                                 final UUID kbTransactionId,
                                 final UUID kbPaymentMethodId,
                                 final String connector,
                                 final TransactionType txType,
                                 final BigDecimal amount,
                                 final Currency currency,
                                 final PrismClientFactory.PrismResult result,
                                 final UUID kbTenantId) {
        try {
            dao.addResponse(
                    kbAccountId, kbPaymentId, kbTransactionId, kbPaymentMethodId,
                    connector, txType.name(), result.status().name(),
                    amount, currency == null ? null : currency.toString(),
                    result.connectorTransactionId(), result.connectorResponseStatus(),
                    result.connectorErrorCode(), result.connectorErrorMessage(),
                    result.rawResponse(), kbTenantId);
        } catch (final RuntimeException e) {
            // A DAO write failure shouldn't lose the gateway outcome — log
            // loudly and let the response propagate back to Kill Bill so the
            // operator can reconcile from gateway logs.
            logger.error("Failed to persist Prism response for payment={} txn={} connector={}",
                    kbPaymentId, kbTransactionId, connector, e);
        }
    }

    private PaymentTransactionInfoPlugin buildTransactionInfo(final UUID kbPaymentId,
                                                              final UUID kbTransactionId,
                                                              final TransactionType txType,
                                                              final BigDecimal amount,
                                                              final Currency currency,
                                                              final PrismClientFactory.PrismResult result) {
        final DateTime now = clock.getUTCNow();
        return new PluginPaymentTransactionInfoPlugin(
                kbPaymentId,
                kbTransactionId,
                txType,
                amount,
                currency,
                result.status(),
                result.connectorErrorMessage(),
                result.connectorErrorCode(),
                /* firstPaymentReferenceId= */ result.connectorTransactionId(),
                /* secondPaymentReferenceId= */ result.connectorResponseStatus(),
                /* createdDate= */ now,
                /* effectiveDate= */ now,
                /* properties= */ Collections.emptyList());
    }

    private PaymentTransactionInfoPlugin buildTransactionInfoFromRecord(final PrismResponseRecord r) {
        final PaymentPluginStatus status = parseStatus(r.transactionStatus());
        final TransactionType txType = parseTransactionType(r.transactionType());
        final Currency currency = r.currency() == null ? null : Currency.valueOf(r.currency());
        // Stored timestamps are UTC wall-clock (see PrismDao). Interpret them as
        // UTC rather than the JVM default zone so reported dates line up with
        // Kill Bill's UTC timeline regardless of the server's local zone.
        final DateTime created = r.createdDate() == null
                ? clock.getUTCNow()
                : new DateTime(r.createdDate().toInstant(java.time.ZoneOffset.UTC).toEpochMilli(),
                        org.joda.time.DateTimeZone.UTC);
        final DateTime updated = r.updatedDate() == null
                ? created
                : new DateTime(r.updatedDate().toInstant(java.time.ZoneOffset.UTC).toEpochMilli(),
                        org.joda.time.DateTimeZone.UTC);
        return new PluginPaymentTransactionInfoPlugin(
                UUID.fromString(r.kbPaymentId()),
                UUID.fromString(r.kbPaymentTransactionId()),
                txType,
                r.amount(),
                currency,
                status,
                r.connectorErrorMessage(),
                r.connectorErrorCode(),
                r.connectorTransactionId(),
                r.connectorResponseStatus(),
                created,
                updated,
                Collections.emptyList());
    }

    private static PaymentPluginStatus parseStatus(final String name) {
        if (name == null) return PaymentPluginStatus.UNDEFINED;
        try {
            return PaymentPluginStatus.valueOf(name);
        } catch (final IllegalArgumentException e) {
            return PaymentPluginStatus.UNDEFINED;
        }
    }

    private static TransactionType parseTransactionType(final String name) {
        if (name == null) {
            return TransactionType.PURCHASE;
        }
        try {
            return TransactionType.valueOf(name);
        } catch (final IllegalArgumentException e) {
            return TransactionType.PURCHASE;
        }
    }

    // ========================================================================
    // Unimplemented in v1 — see DESIGN.md §v1 scope
    // ========================================================================

    @Override
    public Pagination<PaymentTransactionInfoPlugin> searchPayments(final String searchKey,
                                                                   final Long offset,
                                                                   final Long limit,
                                                                   final Iterable<PluginProperty> properties,
                                                                   final TenantContext context) throws PaymentPluginApiException {
        // Not indexed for search in v1. Return empty rather than throwing — KB
        // admin tooling (Kaui) calls this and a thrown exception surfaces as a 500.
        return emptyPagination(offset);
    }

    // ========================================================================
    // Payment-method CRUD
    //
    // v1 only accepts pre-tokenized payment methods: the client app uses
    // Stripe.js / Adyen drop-in (or equivalent) to obtain a connector token
    // out-of-band, then passes it here as the {@code prismConnectorToken}
    // plugin property (or as {@code PaymentMethodPlugin.externalPaymentMethodId}).
    // Raw PAN/CVV/track data are explicitly rejected — see
    // {@link #rejectRawCardData(Map, UUID)}.
    // ========================================================================

    @Override
    public void addPaymentMethod(final UUID kbAccountId,
                                 final UUID kbPaymentMethodId,
                                 final PaymentMethodPlugin paymentMethodProps,
                                 final boolean setDefault,
                                 final Iterable<PluginProperty> properties,
                                 final CallContext context) throws PaymentPluginApiException {
        final Map<String, String> merged = mergeProperties(
                paymentMethodProps == null ? Collections.emptyList() : paymentMethodProps.getProperties(),
                properties);
        rejectRawCardData(merged, kbPaymentMethodId);

        final String connector = resolveConnectorFromMap(merged, context.getTenantId(), kbPaymentMethodId);

        String token = merged.remove(PROPERTY_PRISM_CONNECTOR_TOKEN);
        if ((token == null || token.isBlank()) && paymentMethodProps != null) {
            token = paymentMethodProps.getExternalPaymentMethodId();
        }
        final String customerId = merged.remove(PROPERTY_PRISM_CONNECTOR_CUSTOMER_ID);
        merged.remove(PROPERTY_PRISM_CONNECTOR);

        final String additionalDataJson = serializeExtras(merged);

        try {
            dao.addPaymentMethod(kbAccountId, kbPaymentMethodId, connector, customerId, token,
                    setDefault, additionalDataJson, context.getTenantId());
        } catch (final RuntimeException e) {
            throw new PaymentPluginApiException(null, "Failed to persist payment method " + kbPaymentMethodId + ": " + e.getMessage());
        }

        logger.info("Added payment method kbPaymentMethodId={} connector={} hasToken={} hasCustomerId={}",
                kbPaymentMethodId, connector, token != null, customerId != null);
    }

    @Override
    public void deletePaymentMethod(final UUID kbAccountId,
                                    final UUID kbPaymentMethodId,
                                    final Iterable<PluginProperty> properties,
                                    final CallContext context) throws PaymentPluginApiException {
        try {
            dao.markPaymentMethodDeleted(kbPaymentMethodId, context.getTenantId());
        } catch (final RuntimeException e) {
            throw new PaymentPluginApiException(null, "Failed to delete payment method " + kbPaymentMethodId + ": " + e.getMessage());
        }
    }

    @Override
    public PaymentMethodPlugin getPaymentMethodDetail(final UUID kbAccountId,
                                                      final UUID kbPaymentMethodId,
                                                      final Iterable<PluginProperty> properties,
                                                      final TenantContext context) throws PaymentPluginApiException {
        final PrismPaymentMethodRecord r = dao.getPaymentMethod(kbPaymentMethodId, context.getTenantId())
                .orElseThrow(() -> new PaymentPluginApiException(null,
                        "No payment method found for kbPaymentMethodId " + kbPaymentMethodId));

        final List<PluginProperty> props = new ArrayList<>();
        if (r.connector() != null) {
            props.add(new PluginProperty(PROPERTY_PRISM_CONNECTOR, r.connector(), false));
        }
        if (r.connectorCustomerId() != null) {
            props.add(new PluginProperty(PROPERTY_PRISM_CONNECTOR_CUSTOMER_ID, r.connectorCustomerId(), false));
        }
        if (r.connectorToken() != null) {
            props.add(new PluginProperty(PROPERTY_PRISM_CONNECTOR_TOKEN, r.connectorToken(), false));
        }
        deserializeExtras(r.additionalData()).forEach((k, v) ->
                props.add(new PluginProperty(k, v, false)));

        return new PluginPaymentMethodPlugin(
                UUID.fromString(r.kbPaymentMethodId()),
                r.connectorToken(),
                r.isDefault(),
                props);
    }

    @Override
    public void setDefaultPaymentMethod(final UUID kbAccountId,
                                        final UUID kbPaymentMethodId,
                                        final Iterable<PluginProperty> properties,
                                        final CallContext context) throws PaymentPluginApiException {
        // v1 no-op: Kill Bill tracks the default in its own kb_payment_methods
        // table (consulted before invoking the plugin). The prism_payment_methods
        // is_default column is informational only; we can persist it later if any
        // flow needs to look up the default without a round trip to KB.
        logger.debug("setDefaultPaymentMethod kbAccount={} kbPaymentMethod={} — handled by Kill Bill, no-op here",
                kbAccountId, kbPaymentMethodId);
    }

    @Override
    public List<PaymentMethodInfoPlugin> getPaymentMethods(final UUID kbAccountId,
                                                           final boolean refreshFromGateway,
                                                           final Iterable<PluginProperty> properties,
                                                           final CallContext context) throws PaymentPluginApiException {
        final List<PrismPaymentMethodRecord> rows = dao.getPaymentMethodsByAccount(kbAccountId, context.getTenantId());
        final List<PaymentMethodInfoPlugin> out = new ArrayList<>(rows.size());
        for (final PrismPaymentMethodRecord r : rows) {
            out.add(new PluginPaymentMethodInfoPlugin(
                    kbAccountId,
                    UUID.fromString(r.kbPaymentMethodId()),
                    r.isDefault(),
                    r.connectorToken()));
        }
        return out;
    }

    @Override
    public Pagination<PaymentMethodPlugin> searchPaymentMethods(final String searchKey,
                                                                final Long offset,
                                                                final Long limit,
                                                                final Iterable<PluginProperty> properties,
                                                                final TenantContext context) throws PaymentPluginApiException {
        // Not indexed for search in v1. Return empty rather than throwing.
        return emptyPagination(offset);
    }

    private static <T> Pagination<T> emptyPagination(final Long offset) {
        return new Pagination<T>() {
            @Override
            public Long getCurrentOffset() {
                return offset == null ? 0L : offset;
            }

            @Override
            public Long getNextOffset() {
                return null;
            }

            @Override
            public Long getMaxNbRecords() {
                return 0L;
            }

            @Override
            public Long getTotalNbRecords() {
                return 0L;
            }

            @Override
            public java.util.Iterator<T> iterator() {
                return Collections.emptyIterator();
            }

            @Override
            public void close() {
                // nothing to release
            }
        };
    }

    @Override
    public void resetPaymentMethods(final UUID kbAccountId,
                                    final List<PaymentMethodInfoPlugin> paymentMethods,
                                    final Iterable<PluginProperty> properties,
                                    final CallContext context) throws PaymentPluginApiException {
        // v1 no-op. The framework default (in PluginPaymentPluginApi) re-seeds the
        // plugin's DB from the input list, which is appropriate when this plugin
        // owns the canonical payment-method data. For Prism, tokens are created
        // out-of-band (Stripe.js / Adyen drop-in) and pushed via addPaymentMethod,
        // so Kill Bill has nothing newer to refresh us with.
        logger.debug("resetPaymentMethods: no-op (v1) for account {} with {} method(s)",
                kbAccountId, paymentMethods == null ? 0 : paymentMethods.size());
    }

    // --- payment-method helpers -----------------------------------------

    private void rejectRawCardData(final Map<String, String> merged, final UUID kbPaymentMethodId)
            throws PaymentPluginApiException {
        for (final String forbidden : FORBIDDEN_RAW_CARD_PROPERTIES) {
            final String value = merged.get(forbidden);
            if (value != null && !value.isBlank()) {
                logger.warn("Rejecting addPaymentMethod for kbPaymentMethodId={}: plugin property '{}' carries raw card data; "
                        + "pass a pre-tokenized payment method via '{}' instead.",
                        kbPaymentMethodId, forbidden, PROPERTY_PRISM_CONNECTOR_TOKEN);
                throw new PaymentPluginApiException(null,
                        "Raw card data is not accepted by the Prism plugin (offending property: '" + forbidden
                                + "'). Tokenize via Stripe.js / Adyen drop-in and pass the token as '"
                                + PROPERTY_PRISM_CONNECTOR_TOKEN + "'.");
            }
        }
    }

    /**
     * Variant of {@link #resolveConnector(UUID, UUID, Iterable)} for {@code addPaymentMethod}:
     * the kbPaymentMethodId isn't in the DAO yet, so the only sources are the
     * merged property map and the tenant config default.
     */
    private String resolveConnectorFromMap(final Map<String, String> merged,
                                           final UUID kbTenantId,
                                           final UUID kbPaymentMethodId) throws PaymentPluginApiException {
        final String fromProps = merged.get(PROPERTY_PRISM_CONNECTOR);
        if (fromProps != null && !fromProps.isBlank()) {
            return fromProps.trim();
        }
        final PrismConfig cfg = configurationHandler.getConfigurable(kbTenantId);
        if (cfg != null && cfg.getDefaultConnector() != null && !cfg.getDefaultConnector().isBlank()) {
            return cfg.getDefaultConnector();
        }
        throw new PaymentPluginApiException(null,
                "Cannot resolve Prism connector for new payment method " + kbPaymentMethodId
                        + ": missing plugin property '" + PROPERTY_PRISM_CONNECTOR
                        + "' and no defaultConnector in tenant config.");
    }

    private static Map<String, String> mergeProperties(final Iterable<PluginProperty> first,
                                                       final Iterable<PluginProperty> second) {
        final Map<String, String> out = new LinkedHashMap<>();
        appendProperties(out, first);
        // Query-time properties override the ones embedded in PaymentMethodPlugin —
        // matches the framework convention.
        appendProperties(out, second);
        return out;
    }

    private static void appendProperties(final Map<String, String> sink, final Iterable<PluginProperty> source) {
        if (source == null) {
            return;
        }
        for (final PluginProperty p : source) {
            if (p == null || p.getKey() == null || p.getValue() == null) {
                continue;
            }
            sink.put(p.getKey(), p.getValue().toString());
        }
    }

    private static String serializeExtras(final Map<String, String> extras) {
        if (extras == null || extras.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(extras);
        } catch (final Exception e) {
            logger.warn("Failed to serialize payment-method extras — dropping them: {}", e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> deserializeExtras(final String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            return (Map<String, String>) JSON.readValue(json, Map.class);
        } catch (final Exception e) {
            logger.warn("Failed to deserialize payment-method extras — returning empty: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    @Override
    public HostedPaymentPageFormDescriptor buildFormDescriptor(final UUID kbAccountId,
                                                               final Iterable<PluginProperty> customFields,
                                                               final Iterable<PluginProperty> properties,
                                                               final CallContext context) throws PaymentPluginApiException {
        throw new PaymentPluginApiException(null, "buildFormDescriptor not implemented");
    }

    @Override
    public GatewayNotification processNotification(final String notification,
                                                   final Iterable<PluginProperty> properties,
                                                   final CallContext context) throws PaymentPluginApiException {
        throw new PaymentPluginApiException(null, "processNotification not implemented");
    }
}
