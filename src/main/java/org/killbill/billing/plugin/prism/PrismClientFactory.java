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

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import payments.PaymentClient;
import types.Payment;
import types.PaymentMethods;
import types.SdkConfig;

/**
 * Builds and caches Hyperswitch Prism {@code PaymentClient} instances per
 * {@code (tenantId, connector)} pair, then dispatches authorize / capture /
 * void / refund / get calls to the SDK and normalises responses into
 * {@link PrismResult} so {@code PrismPaymentPluginApi} stays free of SDK
 * types.
 *
 * <p>Compiles directly against {@code io.hyperswitch:prism:0.0.4}. Earlier
 * revisions used reflection because the SDK was not on Maven Central; that
 * indirection bought no runtime flexibility and hid signature mismatches
 * until first call. The SDK is now published to the local Maven repo by
 * {@code reference/hyperswitch-prism/sdk/java/Makefile} and pulled in as a
 * normal compile-scope dependency, so this class can use it directly.
 */
public class PrismClientFactory {

    private static final Logger logger = LoggerFactory.getLogger(PrismClientFactory.class);

    /** Public name of the SDK's entry-point class, used only by activator diagnostics. */
    public static final String SDK_PROBE_FQN = "payments.PaymentClient";

    /**
     * Kept for backwards compatibility with {@code PrismActivator}, which still
     * gates service registration on this check. Now that the SDK is a direct
     * compile dependency, if the class wasn't on the bundle classpath this
     * class itself would have failed to load — so reaching this method means
     * the SDK is present.
     */
    @SuppressWarnings("unused") // ClassLoader retained to preserve method signature
    public static boolean isSdkAvailable(final ClassLoader classLoader) {
        return true;
    }

    private final ConcurrentMap<String, PaymentClient> clients = new ConcurrentHashMap<>();
    private final PrismConfigurationHandler configurationHandler;

    public PrismClientFactory(final PrismConfigurationHandler configurationHandler) {
        this.configurationHandler = Objects.requireNonNull(configurationHandler, "configurationHandler");
    }

    /**
     * Returns a Prism {@code PaymentClient} for the given tenant and connector
     * slug ({@code "stripe"}, {@code "adyen"}, ...). Credentials come from the
     * per-tenant {@link PrismConfig}. Clients are cached by {@code (tenantId, connector)}.
     */
    public PaymentClient getPaymentClient(final UUID kbTenantId, final String connector) {
        Objects.requireNonNull(connector, "connector");
        final PrismConfig tenantConfig = configurationHandler.getConfigurable(kbTenantId);
        final PrismConfig.ConnectorCredentials creds = tenantConfig == null ? null : tenantConfig.getConnector(connector);
        if (creds == null) {
            throw new IllegalStateException("No Prism configuration for connector '" + connector
                    + "' on tenant " + kbTenantId + ". Upload tenant config via /1.0/kb/tenants/uploadPluginConfig/prism-plugin.");
        }
        final String key = (kbTenantId == null ? "default" : kbTenantId.toString()) + ":" + connector.toLowerCase();
        return clients.computeIfAbsent(key, k -> build(connector, creds));
    }

    private PaymentClient build(final String connector, final PrismConfig.ConnectorCredentials creds) {
        logger.info("Building Prism PaymentClient for connector={}", connector);
        final Payment.ConnectorSpecificConfig.Builder cscBuilder = Payment.ConnectorSpecificConfig.newBuilder();
        switch (connector.toLowerCase()) {
            case "stripe":
                cscBuilder.setStripe(Payment.StripeConfig.newBuilder()
                        .setApiKey(secret(creds.getApiKey()))
                        .build());
                break;
            case "adyen":
                final Payment.AdyenConfig.Builder adyen = Payment.AdyenConfig.newBuilder()
                        .setApiKey(secret(creds.getApiKey()));
                if (creds.getMerchantAccount() != null) {
                    adyen.setMerchantAccount(secret(creds.getMerchantAccount()));
                }
                cscBuilder.setAdyen(adyen.build());
                break;
            default:
                throw new IllegalArgumentException("Unsupported Prism connector: " + connector);
        }
        final SdkConfig.ConnectorConfig cc = SdkConfig.ConnectorConfig.newBuilder()
                .setConnectorConfig(cscBuilder.build())
                .build();
        return new PaymentClient(cc, SdkConfig.RequestConfig.getDefaultInstance(), null);
    }

    private static PaymentMethods.SecretString secret(final String value) {
        if (value == null) {
            throw new IllegalArgumentException("Missing required credential (apiKey/merchantAccount)");
        }
        return PaymentMethods.SecretString.newBuilder().setValue(value).build();
    }

    /** Discards cached clients (e.g. after a per-tenant config change). */
    public void invalidate(final UUID kbTenantId) {
        final String prefix = (kbTenantId == null ? "default" : kbTenantId.toString()) + ":";
        clients.keySet().removeIf(k -> k.startsWith(prefix));
    }

    // ========================================================================
    // Typed Prism API calls.
    // ========================================================================

    /**
     * Outcome of a Prism API call, normalised to Kill Bill semantics so
     * {@code PrismPaymentPluginApi} doesn't have to touch any SDK types.
     */
    public static final class PrismResult {
        private final PaymentPluginStatus status;
        private final String connectorTransactionId;
        private final String connectorResponseStatus;
        private final String connectorErrorCode;
        private final String connectorErrorMessage;
        private final String rawResponse;

        public PrismResult(final PaymentPluginStatus status,
                           final String connectorTransactionId,
                           final String connectorResponseStatus,
                           final String connectorErrorCode,
                           final String connectorErrorMessage,
                           final String rawResponse) {
            this.status = status;
            this.connectorTransactionId = connectorTransactionId;
            this.connectorResponseStatus = connectorResponseStatus;
            this.connectorErrorCode = connectorErrorCode;
            this.connectorErrorMessage = connectorErrorMessage;
            this.rawResponse = rawResponse;
        }

        public PaymentPluginStatus status() { return status; }
        public String connectorTransactionId() { return connectorTransactionId; }
        public String connectorResponseStatus() { return connectorResponseStatus; }
        public String connectorErrorCode() { return connectorErrorCode; }
        public String connectorErrorMessage() { return connectorErrorMessage; }
        public String rawResponse() { return rawResponse; }
    }

    public PrismResult authorize(final UUID kbTenantId,
                                 final String connector,
                                 final UUID kbTransactionId,
                                 final UUID kbPaymentId,
                                 final long minorAmount,
                                 final String currencyCode,
                                 final boolean autoCapture,
                                 final String connectorToken) {
        final PaymentClient client;
        try {
            client = getPaymentClient(kbTenantId, connector);
        } catch (final RuntimeException e) {
            return clientInitFailed(e);
        }
        try {
            final Payment.PaymentServiceAuthorizeRequest.Builder b = Payment.PaymentServiceAuthorizeRequest.newBuilder()
                    .setMerchantTransactionId(kbTransactionId.toString())
                    .setAmount(money(minorAmount, currencyCode))
                    .setCaptureMethod(autoCapture ? Payment.CaptureMethod.AUTOMATIC : Payment.CaptureMethod.MANUAL)
                    // The connector layer rejects requests without an address
                    // ("Address is required"). KB doesn't supply billing details
                    // here, so attach an empty billing address to satisfy the
                    // presence check.
                    .setAddress(Payment.PaymentAddress.newBuilder()
                            .setBillingAddress(Payment.Address.newBuilder().build())
                            .build())
                    .setAuthType(Payment.AuthenticationType.NO_THREE_DS);
            if (connectorToken != null) {
                // The plugin only deals in connector tokens (e.g. "tok_visa")
                // — no raw card data. Wrap as PaymentMethod.token.
                b.setPaymentMethod(PaymentMethods.PaymentMethod.newBuilder()
                        .setToken(PaymentMethods.TokenPaymentMethodType.newBuilder()
                                .setToken(PaymentMethods.SecretString.newBuilder().setValue(connectorToken).build())
                                .build())
                        .build());
            }
            // kbPaymentId is intentionally not forwarded to the SDK — there is
            // no setMerchantOrderId on the v0.0.4 authorize request, and the
            // transaction id we already pass uniquely identifies the call.
            final Payment.PaymentServiceAuthorizeResponse resp = client.authorize(b.build(), null);
            return fromAuthorizeResponse(resp);
        } catch (final RuntimeException e) {
            return mapException(e);
        }
    }

    public PrismResult capture(final UUID kbTenantId,
                               final String connector,
                               final UUID kbTransactionId,
                               final String connectorTransactionId,
                               final long minorAmount,
                               final String currencyCode) {
        final PaymentClient client;
        try {
            client = getPaymentClient(kbTenantId, connector);
        } catch (final RuntimeException e) {
            return clientInitFailed(e);
        }
        try {
            final Payment.PaymentServiceCaptureRequest req = Payment.PaymentServiceCaptureRequest.newBuilder()
                    .setMerchantCaptureId(kbTransactionId.toString())
                    .setConnectorTransactionId(connectorTransactionId)
                    .setAmountToCapture(money(minorAmount, currencyCode))
                    .build();
            final Payment.PaymentServiceCaptureResponse resp = client.capture(req, null);
            return fromCaptureResponse(resp);
        } catch (final RuntimeException e) {
            return mapException(e);
        }
    }

    public PrismResult void_(final UUID kbTenantId,
                             final String connector,
                             final UUID kbTransactionId,
                             final String connectorTransactionId) {
        final PaymentClient client;
        try {
            client = getPaymentClient(kbTenantId, connector);
        } catch (final RuntimeException e) {
            return clientInitFailed(e);
        }
        try {
            final Payment.PaymentServiceVoidRequest req = Payment.PaymentServiceVoidRequest.newBuilder()
                    .setMerchantVoidId(kbTransactionId.toString())
                    .setConnectorTransactionId(connectorTransactionId)
                    .build();
            // The SDK's Kotlin source declares this method as literally `void`,
            // which Java reserves as a keyword and refuses to compile against.
            // Reflection is the only way to dispatch — fortunately the
            // signature is unambiguous so there's no risk of picking the wrong
            // overload at runtime.
            final Payment.PaymentServiceVoidResponse resp = (Payment.PaymentServiceVoidResponse)
                    PaymentClient.class
                            .getMethod("void", Payment.PaymentServiceVoidRequest.class, SdkConfig.RequestConfig.class)
                            .invoke(client, req, null);
            return fromVoidResponse(resp);
        } catch (final java.lang.reflect.InvocationTargetException e) {
            return mapException(e.getCause() == null ? e : e.getCause());
        } catch (final ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to dispatch Prism void", e);
        } catch (final RuntimeException e) {
            return mapException(e);
        }
    }

    public PrismResult refund(final UUID kbTenantId,
                              final String connector,
                              final UUID kbTransactionId,
                              final String connectorTransactionId,
                              final long minorAmount,
                              final String currencyCode,
                              final String reason) {
        final PaymentClient client;
        try {
            client = getPaymentClient(kbTenantId, connector);
        } catch (final RuntimeException e) {
            return clientInitFailed(e);
        }
        try {
            final Payment.PaymentServiceRefundRequest.Builder b = Payment.PaymentServiceRefundRequest.newBuilder()
                    .setMerchantRefundId(kbTransactionId.toString())
                    .setConnectorTransactionId(connectorTransactionId)
                    .setRefundAmount(money(minorAmount, currencyCode));
            if (reason != null) {
                b.setReason(reason);
            }
            final Payment.RefundResponse resp = client.refund(b.build(), null);
            return fromRefundResponse(resp);
        } catch (final RuntimeException e) {
            return mapException(e);
        }
    }

    public PrismResult get(final UUID kbTenantId,
                           final String connector,
                           final String connectorTransactionId) {
        final PaymentClient client;
        try {
            client = getPaymentClient(kbTenantId, connector);
        } catch (final RuntimeException e) {
            return clientInitFailed(e);
        }
        try {
            final Payment.PaymentServiceGetRequest req = Payment.PaymentServiceGetRequest.newBuilder()
                    .setConnectorTransactionId(connectorTransactionId)
                    .build();
            final Payment.PaymentServiceGetResponse resp = client.get(req, null);
            return fromGetResponse(resp);
        } catch (final RuntimeException e) {
            return mapException(e);
        }
    }

    // --- helpers --------------------------------------------------------

    /**
     * A client that can't be built (missing/invalid tenant config, SDK
     * construction failure) means nothing was sent to the gateway. Surface a
     * CANCELED result so Kill Bill records a clean, non-charged outcome rather
     * than the plugin throwing and leaving the payment in UNKNOWN.
     */
    private static PrismResult clientInitFailed(final RuntimeException e) {
        logger.error("Prism client init failed: {}", e.getMessage(), e);
        return new PrismResult(PaymentPluginStatus.CANCELED, null, null, "CLIENT_INIT_FAILED", e.getMessage(), null);
    }

    private static Payment.Money money(final long minorAmount, final String currencyCode) {
        return Payment.Money.newBuilder()
                .setMinorAmount(minorAmount)
                .setCurrency(Payment.Currency.valueOf(currencyCode.toUpperCase()))
                .build();
    }

    private static PrismResult fromAuthorizeResponse(final Payment.PaymentServiceAuthorizeResponse r) {
        final String statusName = r.getStatus() == null ? null : r.getStatus().name();
        final Payment.ErrorInfo err = r.getError();
        return new PrismResult(
                mapPaymentStatus(statusName),
                emptyToNull(r.getConnectorTransactionId()),
                statusName,
                errorCode(err),
                errorMessage(err),
                r.toString());
    }

    private static PrismResult fromCaptureResponse(final Payment.PaymentServiceCaptureResponse r) {
        final String statusName = r.getStatus() == null ? null : r.getStatus().name();
        final Payment.ErrorInfo err = r.getError();
        return new PrismResult(
                mapPaymentStatus(statusName),
                emptyToNull(r.getConnectorTransactionId()),
                statusName,
                errorCode(err),
                errorMessage(err),
                r.toString());
    }

    private static PrismResult fromVoidResponse(final Payment.PaymentServiceVoidResponse r) {
        final String statusName = r.getStatus() == null ? null : r.getStatus().name();
        final Payment.ErrorInfo err = r.getError();
        return new PrismResult(
                mapPaymentStatus(statusName),
                emptyToNull(r.getConnectorTransactionId()),
                statusName,
                errorCode(err),
                errorMessage(err),
                r.toString());
    }

    private static PrismResult fromRefundResponse(final Payment.RefundResponse r) {
        final String statusName = r.getStatus() == null ? null : r.getStatus().name();
        final Payment.ErrorInfo err = r.getError();
        return new PrismResult(
                mapRefundStatus(statusName),
                emptyToNull(r.getConnectorRefundId()),
                statusName,
                errorCode(err),
                errorMessage(err),
                r.toString());
    }

    private static PrismResult fromGetResponse(final Payment.PaymentServiceGetResponse r) {
        final String statusName = r.getStatus() == null ? null : r.getStatus().name();
        final Payment.ErrorInfo err = r.getError();
        return new PrismResult(
                mapPaymentStatus(statusName),
                emptyToNull(r.getConnectorTransactionId()),
                statusName,
                errorCode(err),
                errorMessage(err),
                r.toString());
    }

    private static String emptyToNull(final String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static String errorCode(final Payment.ErrorInfo err) {
        if (err == null) {
            return null;
        }
        // ErrorInfo has connector/issuer/unified detail sub-messages. The
        // connector-level code is most useful for cross-PSP comparison.
        final Payment.ConnectorErrorDetails c = err.getConnectorDetails();
        if (c == null) {
            return null;
        }
        final String code = c.getCode();
        return emptyToNull(code);
    }

    private static String errorMessage(final Payment.ErrorInfo err) {
        if (err == null) {
            return null;
        }
        final Payment.ConnectorErrorDetails c = err.getConnectorDetails();
        if (c == null) {
            return null;
        }
        return emptyToNull(c.getMessage());
    }

    /** Maps a Prism PaymentStatus enum name onto Kill Bill's PaymentPluginStatus. */
    static PaymentPluginStatus mapPaymentStatus(final String enumName) {
        if (enumName == null) {
            return PaymentPluginStatus.UNDEFINED;
        }
        switch (enumName) {
            case "CHARGED":
            case "PARTIAL_CHARGED":
            case "PARTIAL_CHARGED_AND_CHARGEABLE":
            case "AUTHORIZED":
            case "PARTIALLY_AUTHORIZED":
            case "VOIDED":
            case "VOIDED_POST_CAPTURE":
            case "AUTHENTICATION_SUCCESSFUL":
            case "AUTO_REFUNDED":
                return PaymentPluginStatus.PROCESSED;
            case "ROUTER_DECLINED":
            case "AUTHORIZATION_FAILED":
            case "AUTHENTICATION_FAILED":
            case "CAPTURE_FAILED":
            case "VOID_FAILED":
            case "FAILURE":
            case "EXPIRED":
                return PaymentPluginStatus.ERROR;
            case "STARTED":
            case "PAYMENT_METHOD_AWAITED":
            case "DEVICE_DATA_COLLECTION_PENDING":
            case "CONFIRMATION_AWAITED":
            case "AUTHENTICATION_PENDING":
            case "AUTHORIZING":
            case "CAPTURE_INITIATED":
            case "VOID_INITIATED":
            case "COD_INITIATED":
            case "PENDING":
                return PaymentPluginStatus.PENDING;
            default:
                return PaymentPluginStatus.UNDEFINED;
        }
    }

    /** Maps a Prism RefundStatus enum name onto Kill Bill's PaymentPluginStatus. */
    static PaymentPluginStatus mapRefundStatus(final String enumName) {
        if (enumName == null) {
            return PaymentPluginStatus.UNDEFINED;
        }
        switch (enumName) {
            case "REFUND_SUCCESS":
                return PaymentPluginStatus.PROCESSED;
            case "REFUND_FAILURE":
            case "REFUND_TRANSACTION_FAILURE":
                return PaymentPluginStatus.ERROR;
            case "REFUND_PENDING":
            case "REFUND_MANUAL_REVIEW":
                return PaymentPluginStatus.PENDING;
            default:
                return PaymentPluginStatus.UNDEFINED;
        }
    }

    /**
     * Maps an SDK exception onto a PrismResult. Per DESIGN.md §5:
     * <ul>
     *   <li>{@code NetworkError(CONNECT_TIMEOUT | NETWORK_FAILURE)} → {@code CANCELED}.
     *   <li>{@code NetworkError(RESPONSE_TIMEOUT | TOTAL_TIMEOUT)} → {@code UNDEFINED}.
     *   <li>{@code IntegrationError} / {@code ConnectorError} → {@code ERROR}.
     *   <li>Anything else → {@code UNDEFINED}.
     * </ul>
     * SDK exception types live in {@code payments.*} but aren't directly
     * referenced — class-name match keeps this resilient to package
     * reorganisation in future SDK releases.
     */
    static PrismResult mapException(final Throwable cause) {
        if (cause == null) {
            return new PrismResult(PaymentPluginStatus.UNDEFINED, null, null, null, "Unknown error", null);
        }
        final String name = cause.getClass().getSimpleName();
        final String message = cause.getMessage();
        final String errorCode = reflectErrorCode(cause);

        if (name.contains("NetworkError")) {
            if ("CONNECT_TIMEOUT".equals(errorCode) || "NETWORK_FAILURE".equals(errorCode)) {
                return new PrismResult(PaymentPluginStatus.CANCELED, null, null, errorCode, message, null);
            }
            return new PrismResult(PaymentPluginStatus.UNDEFINED, null, null, errorCode, message, null);
        }
        if (name.contains("ConnectorError") || name.contains("IntegrationError")) {
            return new PrismResult(PaymentPluginStatus.ERROR, null, null, errorCode, message, null);
        }
        return new PrismResult(PaymentPluginStatus.UNDEFINED, null, null, errorCode, message, null);
    }

    private static String reflectErrorCode(final Throwable cause) {
        try {
            final Object v = cause.getClass().getMethod("getErrorCode").invoke(cause);
            return v == null ? null : v.toString();
        } catch (final ReflectiveOperationException ignored) {
            return null;
        }
    }
}
