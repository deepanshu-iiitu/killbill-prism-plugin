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

import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;

/**
 * Locks in the Prism-status → Kill Bill {@link PaymentPluginStatus} mapping
 * table in DESIGN.md §5. If anyone moves a status across columns, these tests
 * fail loudly.
 */
public class PrismStatusMappingTest {

    // ------------------------------------------------------------------ PaymentStatus

    @DataProvider(name = "paymentStatusCases")
    public Object[][] paymentStatusCases() {
        return new Object[][]{
                // PROCESSED — terminal success
                {"CHARGED", PaymentPluginStatus.PROCESSED},
                {"PARTIAL_CHARGED", PaymentPluginStatus.PROCESSED},
                {"PARTIAL_CHARGED_AND_CHARGEABLE", PaymentPluginStatus.PROCESSED},
                {"AUTHORIZED", PaymentPluginStatus.PROCESSED},
                {"PARTIALLY_AUTHORIZED", PaymentPluginStatus.PROCESSED},
                {"VOIDED", PaymentPluginStatus.PROCESSED},
                {"VOIDED_POST_CAPTURE", PaymentPluginStatus.PROCESSED},
                {"AUTHENTICATION_SUCCESSFUL", PaymentPluginStatus.PROCESSED},
                {"AUTO_REFUNDED", PaymentPluginStatus.PROCESSED},
                // ERROR — gateway decline
                {"ROUTER_DECLINED", PaymentPluginStatus.ERROR},
                {"AUTHORIZATION_FAILED", PaymentPluginStatus.ERROR},
                {"AUTHENTICATION_FAILED", PaymentPluginStatus.ERROR},
                {"CAPTURE_FAILED", PaymentPluginStatus.ERROR},
                {"VOID_FAILED", PaymentPluginStatus.ERROR},
                {"FAILURE", PaymentPluginStatus.ERROR},
                {"EXPIRED", PaymentPluginStatus.ERROR},
                // PENDING — async
                {"STARTED", PaymentPluginStatus.PENDING},
                {"PAYMENT_METHOD_AWAITED", PaymentPluginStatus.PENDING},
                {"DEVICE_DATA_COLLECTION_PENDING", PaymentPluginStatus.PENDING},
                {"CONFIRMATION_AWAITED", PaymentPluginStatus.PENDING},
                {"AUTHENTICATION_PENDING", PaymentPluginStatus.PENDING},
                {"AUTHORIZING", PaymentPluginStatus.PENDING},
                {"CAPTURE_INITIATED", PaymentPluginStatus.PENDING},
                {"VOID_INITIATED", PaymentPluginStatus.PENDING},
                {"COD_INITIATED", PaymentPluginStatus.PENDING},
                {"PENDING", PaymentPluginStatus.PENDING},
                // UNDEFINED — Prism doesn't know either
                {"UNRESOLVED", PaymentPluginStatus.UNDEFINED},
                {"PAYMENT_STATUS_UNSPECIFIED", PaymentPluginStatus.UNDEFINED},
                {null, PaymentPluginStatus.UNDEFINED},
                {"SOMETHING_NEW_THAT_PROTO_ADDED", PaymentPluginStatus.UNDEFINED},
        };
    }

    @Test(dataProvider = "paymentStatusCases")
    public void paymentStatusMaps(final String prismStatus, final PaymentPluginStatus expected) {
        assertEquals(PrismClientFactory.mapPaymentStatus(prismStatus), expected,
                "prismStatus=" + prismStatus);
    }

    // ------------------------------------------------------------------ RefundStatus

    @DataProvider(name = "refundStatusCases")
    public Object[][] refundStatusCases() {
        return new Object[][]{
                {"REFUND_SUCCESS", PaymentPluginStatus.PROCESSED},
                {"REFUND_FAILURE", PaymentPluginStatus.ERROR},
                {"REFUND_TRANSACTION_FAILURE", PaymentPluginStatus.ERROR},
                {"REFUND_PENDING", PaymentPluginStatus.PENDING},
                {"REFUND_MANUAL_REVIEW", PaymentPluginStatus.PENDING},
                {"REFUND_STATUS_UNSPECIFIED", PaymentPluginStatus.UNDEFINED},
                {null, PaymentPluginStatus.UNDEFINED},
                {"GIBBERISH", PaymentPluginStatus.UNDEFINED},
        };
    }

    @Test(dataProvider = "refundStatusCases")
    public void refundStatusMaps(final String prismStatus, final PaymentPluginStatus expected) {
        assertEquals(PrismClientFactory.mapRefundStatus(prismStatus), expected,
                "prismStatus=" + prismStatus);
    }

    // ------------------------------------------------------------------ Exceptions

    @Test
    public void networkConnectTimeoutMapsToCanceled() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeNetworkError("CONNECT_TIMEOUT", "boom"));
        assertEquals(r.status(), PaymentPluginStatus.CANCELED);
        assertEquals(r.connectorErrorCode(), "CONNECT_TIMEOUT");
    }

    @Test
    public void networkGenericFailureMapsToCanceled() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeNetworkError("NETWORK_FAILURE", "no route"));
        assertEquals(r.status(), PaymentPluginStatus.CANCELED);
    }

    @Test
    public void responseTimeoutMapsToUndefined() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeNetworkError("RESPONSE_TIMEOUT", "slow"));
        assertEquals(r.status(), PaymentPluginStatus.UNDEFINED);
    }

    @Test
    public void totalTimeoutMapsToUndefined() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeNetworkError("TOTAL_TIMEOUT", "very slow"));
        assertEquals(r.status(), PaymentPluginStatus.UNDEFINED);
    }

    @Test
    public void connectorErrorMapsToError() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeConnectorError("Card declined"));
        assertEquals(r.status(), PaymentPluginStatus.ERROR);
        assertEquals(r.connectorErrorMessage(), "Card declined");
    }

    @Test
    public void integrationErrorMapsToError() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new FakeIntegrationError("Bad request shape"));
        assertEquals(r.status(), PaymentPluginStatus.ERROR);
    }

    @Test
    public void unknownExceptionMapsToUndefined() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(
                new RuntimeException("something else"));
        assertEquals(r.status(), PaymentPluginStatus.UNDEFINED);
    }

    @Test
    public void nullExceptionMapsToUndefined() {
        PrismClientFactory.PrismResult r = PrismClientFactory.mapException(null);
        assertEquals(r.status(), PaymentPluginStatus.UNDEFINED);
    }

    // The factory's exception classifier uses Class.getSimpleName().contains("NetworkError")
    // / "ConnectorError" / "IntegrationError" — these synthetic classes match the SDK's
    // naming without us having the SDK on the test classpath.

    @SuppressWarnings("serial")
    private static class FakeNetworkError extends RuntimeException {
        private final String errorCode;
        FakeNetworkError(final String errorCode, final String message) {
            super(message);
            this.errorCode = errorCode;
        }
        @SuppressWarnings("unused") // accessed reflectively by mapException
        public String getErrorCode() { return errorCode; }
    }

    @SuppressWarnings("serial")
    private static class FakeConnectorError extends RuntimeException {
        FakeConnectorError(final String message) { super(message); }
    }

    @SuppressWarnings("serial")
    private static class FakeIntegrationError extends RuntimeException {
        FakeIntegrationError(final String message) { super(message); }
    }
}
