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
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.jooby.Result;
import org.jooby.Status;
import org.joda.time.DateTime;
import org.killbill.billing.account.api.Account;
import org.killbill.billing.account.api.AccountUserApi;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillClock;
import org.killbill.billing.payment.api.PaymentApi;
import org.killbill.billing.plugin.prism.PrismConfig;
import org.killbill.billing.plugin.prism.PrismConfigurationHandler;
import org.killbill.billing.plugin.prism.dao.PrismDao;
import org.killbill.billing.plugin.prism.dao.PrismResponseRecord;
import org.killbill.clock.Clock;
import org.mockito.ArgumentCaptor;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;

public class PrismWebhookServletTest {

    private static final String STRIPE_SECRET = "whsec_test";
    private static final byte[] ADYEN_KEY_BYTES = new byte[]{0x01, 0x02, 0x03, 0x04, 0x05};

    private PrismConfigurationHandler configHandler;
    private PrismDao dao;
    private OSGIKillbillAPI killbillAPI;
    private OSGIKillbillClock clock;
    private PaymentApi paymentApi;
    private AccountUserApi accountApi;
    private PrismWebhookServlet servlet;

    private UUID tenantId;

    @BeforeMethod
    public void setUp() {
        configHandler = mock(PrismConfigurationHandler.class);
        dao = mock(PrismDao.class);
        killbillAPI = mock(OSGIKillbillAPI.class);
        clock = mock(OSGIKillbillClock.class);
        paymentApi = mock(PaymentApi.class);
        accountApi = mock(AccountUserApi.class);

        final Clock realClock = mock(Clock.class);
        lenient().when(realClock.getUTCNow()).thenReturn(new DateTime());
        lenient().when(clock.getClock()).thenReturn(realClock);

        lenient().when(killbillAPI.getPaymentApi()).thenReturn(paymentApi);
        lenient().when(killbillAPI.getAccountUserApi()).thenReturn(accountApi);

        tenantId = UUID.randomUUID();

        servlet = new PrismWebhookServlet(configHandler, dao, killbillAPI, clock);
    }

    // ============================================================ Stripe

    @Test
    public void stripeValidSignatureAccepted() throws Exception {
        givenTenantConfig(stripeCreds());
        givenNoPriorWebhook();
        givenNoMatchingResponse();
        when(dao.addWebhook(anyString(), anyString(), any(), anyString(),
                any(), any(), any(), any())).thenReturn(99L);

        final String body = "{\"id\":\"evt_test_1\",\"type\":\"payment_intent.succeeded\","
                + "\"data\":{\"object\":{\"id\":\"pi_abc\"}}}";
        final String sig = stripeSignature(STRIPE_SECRET, System.currentTimeMillis() / 1000L, body);

        final Result r = servlet.handle("stripe", tenantId.toString(), body, Optional.of(sig));
        assertEquals(r.status().orElse(Status.OK), Status.OK);
        verify(dao).addWebhook(eq("stripe"), eq("evt_test_1"), eq("payment_intent.succeeded"),
                eq(body), any(), any(), any(), eq(tenantId));
    }

    @Test
    public void stripeInvalidSignatureRejected() {
        givenTenantConfig(stripeCreds());
        final String body = "{\"id\":\"evt_1\",\"type\":\"x\"}";
        final String badSig = "t=" + (System.currentTimeMillis() / 1000L) + ",v1=deadbeef";
        final Result r = servlet.handle("stripe", tenantId.toString(), body, Optional.of(badSig));
        assertEquals(r.status().orElseThrow(), Status.UNAUTHORIZED);
        verify(dao, never()).addWebhook(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    public void stripeMissingHeaderRejected() {
        givenTenantConfig(stripeCreds());
        final Result r = servlet.handle("stripe", tenantId.toString(), "{}", Optional.empty());
        assertEquals(r.status().orElseThrow(), Status.UNAUTHORIZED);
    }

    @Test
    public void stripeNoWebhookSecretInConfigRejected() {
        final PrismConfig.ConnectorCredentials creds = new PrismConfig.ConnectorCredentials();
        // no webhookSecret set
        givenTenantConfig(creds);
        final Result r = servlet.handle("stripe", tenantId.toString(), "{}", Optional.of("anything"));
        assertEquals(r.status().orElseThrow(), Status.BAD_REQUEST);
    }

    @Test
    public void stripeStaleTimestampRejected() throws Exception {
        givenTenantConfig(stripeCreds());
        final long ancientTs = (System.currentTimeMillis() / 1000L) - 86400; // 1 day old
        final String body = "{\"id\":\"evt_1\",\"type\":\"x\"}";
        final String sig = stripeSignature(STRIPE_SECRET, ancientTs, body);
        final Result r = servlet.handle("stripe", tenantId.toString(), body, Optional.of(sig));
        assertEquals(r.status().orElseThrow(), Status.UNAUTHORIZED);
    }

    @Test
    public void stripeDuplicateEventIsIdempotent() throws Exception {
        givenTenantConfig(stripeCreds());
        // First call inserted, second call sees the existing row.
        when(dao.getWebhook("stripe", "evt_dup")).thenReturn(
                Optional.of(stubWebhookRecord("evt_dup")));

        final String body = "{\"id\":\"evt_dup\",\"type\":\"payment_intent.succeeded\","
                + "\"data\":{\"object\":{\"id\":\"pi_abc\"}}}";
        final String sig = stripeSignature(STRIPE_SECRET, System.currentTimeMillis() / 1000L, body);

        final Result r = servlet.handle("stripe", tenantId.toString(), body, Optional.of(sig));
        assertEquals(r.status().orElse(Status.OK), Status.OK);
        verify(dao, never()).addWebhook(any(), any(), any(), any(), any(), any(), any(), any());
        verify(paymentApi, never()).notifyPendingTransactionOfStateChanged(
                any(), any(), anyBoolean(), any());
    }

    @Test
    public void stripeSuccessNotifiesKillBillWhenPriorResponseExists() throws Exception {
        givenTenantConfig(stripeCreds());
        givenNoPriorWebhook();
        when(dao.addWebhook(anyString(), anyString(), any(), anyString(),
                any(), any(), any(), any())).thenReturn(7L);

        final UUID accountId = UUID.randomUUID();
        final UUID kbPaymentId = UUID.randomUUID();
        final UUID kbTransactionId = UUID.randomUUID();
        final PrismResponseRecord prior = priorAuthRow(accountId, kbPaymentId, kbTransactionId, "pi_abc");
        when(dao.getResponseByConnectorTransactionId(eq("stripe"), eq("pi_abc"), any())).thenReturn(Optional.of(prior));
        when(accountApi.getAccountById(eq(accountId), any())).thenReturn(mock(Account.class));

        final String body = "{\"id\":\"evt_kbnotify\",\"type\":\"payment_intent.succeeded\","
                + "\"data\":{\"object\":{\"id\":\"pi_abc\"}}}";
        final String sig = stripeSignature(STRIPE_SECRET, System.currentTimeMillis() / 1000L, body);

        servlet.handle("stripe", tenantId.toString(), body, Optional.of(sig));

        ArgumentCaptor<Boolean> success = ArgumentCaptor.forClass(Boolean.class);
        verify(paymentApi).notifyPendingTransactionOfStateChanged(
                any(), eq(kbTransactionId), success.capture(), any());
        assertEquals(success.getValue(), Boolean.TRUE);
        verify(dao).updateResponseStatus(eq(prior.recordId()), eq("PROCESSED"), eq("payment_intent.succeeded"),
                any(), any());
        verify(dao).markWebhookProcessed(eq(7L), eq(null));
    }

    // ============================================================ Adyen

    @Test
    public void adyenValidHmacAccepted() throws Exception {
        givenTenantConfig(adyenCreds());
        givenNoPriorWebhook();
        givenNoMatchingResponse();
        when(dao.addWebhook(anyString(), anyString(), any(), anyString(),
                any(), any(), any(), any())).thenReturn(1L);

        final String body = adyenBodyWith("AUTHORISATION", true, "8888777766665555", "");
        final Result r = servlet.handle("adyen", tenantId.toString(), body, Optional.empty());
        assertEquals(r.status().orElseThrow(), Status.OK);
        verify(dao).addWebhook(eq("adyen"), anyString(), eq("AUTHORISATION"), anyString(),
                any(), any(), any(), eq(tenantId));
    }

    @Test
    public void adyenInvalidHmacRejected() {
        givenTenantConfig(adyenCreds());
        // Body has a deliberately bogus hmacSignature.
        final String body = "{\"notificationItems\":[{\"NotificationRequestItem\":{"
                + "\"pspReference\":\"abc\",\"originalReference\":\"\",\"merchantAccountCode\":\"X\","
                + "\"merchantReference\":\"r\",\"amount\":{\"value\":100,\"currency\":\"EUR\"},"
                + "\"eventCode\":\"AUTHORISATION\",\"success\":\"true\","
                + "\"additionalData\":{\"hmacSignature\":\"BOGUS=\"}}}]}";
        final Result r = servlet.handle("adyen", tenantId.toString(), body, Optional.empty());
        assertEquals(r.status().orElseThrow(), Status.UNAUTHORIZED);
        verify(dao, never()).addWebhook(any(), any(), any(), any(), any(), any(), any(), any());
    }

    // ============================================================ Misc

    @Test
    public void tenantNotUuidRejected() {
        final Result r = servlet.handle("stripe", "not-a-uuid", "{}", Optional.of("anything"));
        assertEquals(r.status().orElseThrow(), Status.BAD_REQUEST);
    }

    @Test
    public void unknownConnectorRejected() {
        // even with config, an unsupported slug returns 400
        when(configHandler.getConfigurable(tenantId)).thenReturn(prismConfigWith("braintree", new PrismConfig.ConnectorCredentials()));
        final Result r = servlet.handle("braintree", tenantId.toString(), "{}", Optional.empty());
        assertEquals(r.status().orElseThrow(), Status.BAD_REQUEST);
    }

    @Test
    public void emptyBodyRejected() {
        final Result r = servlet.handle("stripe", tenantId.toString(), "", Optional.of("anything"));
        assertEquals(r.status().orElseThrow(), Status.BAD_REQUEST);
    }

    // ============================================================ helpers

    private void givenTenantConfig(final PrismConfig.ConnectorCredentials creds) {
        // single-connector config keyed by whichever connector the test exercises.
        final PrismConfig cfg = prismConfigWith("stripe", creds);
        cfg.putConnector("adyen", creds);
        when(configHandler.getConfigurable(tenantId)).thenReturn(cfg);
    }

    private PrismConfig prismConfigWith(final String connector, final PrismConfig.ConnectorCredentials creds) {
        final PrismConfig cfg = new PrismConfig();
        cfg.putConnector(connector, creds);
        return cfg;
    }

    private PrismConfig.ConnectorCredentials stripeCreds() {
        final PrismConfig.ConnectorCredentials c = new PrismConfig.ConnectorCredentials();
        c.setApiKey("sk_test");
        c.setWebhookSecret(STRIPE_SECRET);
        return c;
    }

    private PrismConfig.ConnectorCredentials adyenCreds() {
        final PrismConfig.ConnectorCredentials c = new PrismConfig.ConnectorCredentials();
        c.setApiKey("AQ_test");
        c.setMerchantAccount("Merchant_TEST");
        c.setHmacKey(HexCodec.toHex(ADYEN_KEY_BYTES));
        return c;
    }

    private void givenNoPriorWebhook() {
        when(dao.getWebhook(anyString(), anyString())).thenReturn(Optional.empty());
    }

    private void givenNoMatchingResponse() {
        when(dao.getResponseByConnectorTransactionId(anyString(), anyString(), any())).thenReturn(Optional.empty());
    }

    private static String stripeSignature(final String secret, final long ts, final String body) throws Exception {
        final Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        final byte[] sig = mac.doFinal((ts + "." + body).getBytes(StandardCharsets.UTF_8));
        return "t=" + ts + ",v1=" + HexCodec.toHex(sig);
    }

    /** Builds an Adyen notification body with a valid HMAC over the colon-joined fields. */
    private static String adyenBodyWith(final String eventCode, final boolean success,
                                        final String pspReference, final String originalReference) throws Exception {
        final String merchantAccount = "Merchant_TEST";
        final String merchantReference = "kbtxn-ref";
        final long amountValue = 1000L;
        final String currency = "EUR";
        final String signed = String.join(":",
                pspReference, originalReference, merchantAccount, merchantReference,
                String.valueOf(amountValue), currency, eventCode, String.valueOf(success));
        final Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(ADYEN_KEY_BYTES, "HmacSHA256"));
        final byte[] sig = mac.doFinal(signed.getBytes(StandardCharsets.UTF_8));
        final String hmacB64 = java.util.Base64.getEncoder().encodeToString(sig);

        return "{\"notificationItems\":[{\"NotificationRequestItem\":{"
                + "\"pspReference\":\"" + pspReference + "\","
                + "\"originalReference\":\"" + originalReference + "\","
                + "\"merchantAccountCode\":\"" + merchantAccount + "\","
                + "\"merchantReference\":\"" + merchantReference + "\","
                + "\"amount\":{\"value\":" + amountValue + ",\"currency\":\"" + currency + "\"},"
                + "\"eventCode\":\"" + eventCode + "\","
                + "\"success\":\"" + success + "\","
                + "\"additionalData\":{\"hmacSignature\":\"" + hmacB64 + "\"}}}]}";
    }

    private static org.killbill.billing.plugin.prism.dao.PrismWebhookRecord stubWebhookRecord(final String eventId) {
        return new org.killbill.billing.plugin.prism.dao.PrismWebhookRecord(
                1L, null, null, null, "stripe", eventId, "ev", "{}", true, null,
                LocalDateTime.now(), LocalDateTime.now(), null);
    }

    private static PrismResponseRecord priorAuthRow(final UUID accountId, final UUID kbPaymentId,
                                                    final UUID kbTransactionId, final String connectorTxnId) {
        return new PrismResponseRecord(
                42L, accountId.toString(), kbPaymentId.toString(), kbTransactionId.toString(), null,
                "stripe", "AUTHORIZE", "PENDING", null, "USD",
                connectorTxnId, "AUTHORIZING", null, null, null,
                LocalDateTime.now(), LocalDateTime.now(), UUID.randomUUID().toString());
    }
}
