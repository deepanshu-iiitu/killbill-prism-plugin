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

package org.killbill.billing.plugin.prism.integration;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.joda.time.DateTime;
import org.killbill.billing.catalog.api.Currency;
import org.killbill.billing.osgi.libs.killbill.OSGIConfigPropertiesService;
import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.payment.api.PluginProperty;
import org.killbill.billing.payment.plugin.api.PaymentPluginStatus;
import org.killbill.billing.payment.plugin.api.PaymentTransactionInfoPlugin;
import org.killbill.billing.plugin.api.PluginCallContext;
import org.killbill.billing.plugin.prism.PrismActivator;
import org.killbill.billing.plugin.prism.PrismClientFactory;
import org.killbill.billing.plugin.prism.PrismConfig;
import org.killbill.billing.plugin.prism.PrismConfigurationHandler;
import org.killbill.billing.plugin.prism.PrismPaymentPluginApi;
import org.killbill.billing.plugin.prism.dao.PrismDao;
import org.killbill.billing.util.callcontext.CallContext;
import org.killbill.clock.Clock;
import org.testng.SkipException;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * End-to-end tests against Stripe's test mode via Prism.
 *
 * <h3>Skipped unless BOTH preconditions hold</h3>
 * <ol>
 *   <li>Environment variable {@code STRIPE_TEST_API_KEY} is set to a Stripe
 *       test secret key ({@code sk_test_...}). Get one at
 *       <a href="https://dashboard.stripe.com/test/apikeys">dashboard.stripe.com/test/apikeys</a>.
 *   <li>The real Hyperswitch Prism SDK is on the classpath. The test
 *       stubs in {@code src/test/java/com/juspay/...} only define
 *       {@code PaymentClient}'s constructor — no {@code authorize} method —
 *       so we use that as the discriminator. Install via
 *       {@code (cd ../reference/hyperswitch-prism/sdk/java && make pack)}
 *       then {@code mvn install:install-file ...} and uncomment the
 *       dependency in {@code pom.xml}. See DESIGN.md §SDK-binding.
 * </ol>
 *
 * <h3>Run</h3>
 * <pre>
 * export STRIPE_TEST_API_KEY=sk_test_xxx
 * mvn -Pintegration test
 * </pre>
 *
 * The {@code -Pintegration} profile selects only TestNG group {@code integration}
 * (this class). Plain {@code mvn test} excludes the group entirely.
 *
 * <p>Tests use Stripe's standard test tokens:
 * <ul>
 *   <li>{@code tok_visa} / {@code pm_card_visa} — succeeds
 *   <li>{@code tok_chargeDeclined} / {@code pm_card_chargeDeclined} — declines with
 *       {@code card_declined}
 * </ul>
 * The exact accepted token format depends on which Stripe API Prism's adapter calls
 * (Charges expects {@code tok_*}; PaymentIntents expects {@code pm_*}). The first
 * succeeding test in your environment confirms which.
 */
public class StripeIntegrationTest {

    private static final String API_KEY_ENV = "STRIPE_TEST_API_KEY";
    private static final String SUCCESS_TOKEN = "tok_visa";
    private static final String DECLINED_TOKEN = "tok_chargeDeclined";

    private PrismPaymentPluginApi api;
    private PrismDao dao;
    private UUID kbAccountId;
    private UUID kbTenantId;

    @BeforeClass
    public void setUp() throws Exception {
        final String apiKey = System.getenv(API_KEY_ENV);
        if (apiKey == null || apiKey.isBlank()) {
            throw new SkipException(API_KEY_ENV + " is unset — skipping Stripe integration tests");
        }
        if (!isRealSdkOnClasspath()) {
            throw new SkipException(
                    "com.juspay.hyperswitch.prism.PaymentClient is the test stub (no authorize method). "
                            + "Install the real SDK per DESIGN.md §SDK-binding before running integration tests.");
        }

        // In-memory DB for the plugin's DAO so we exercise the full
        // authorize → persist → capture lookup-prior-response path.
        final JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:prismit_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        loadDdl(ds);
        dao = new PrismDao(ds);

        // Tenant config: just enough for the factory to build a Stripe client.
        final PrismConfig cfg = new PrismConfig();
        cfg.setDefaultConnector("stripe");
        final PrismConfig.ConnectorCredentials stripe = new PrismConfig.ConnectorCredentials();
        stripe.setApiKey(apiKey);
        cfg.putConnector("stripe", stripe);

        final PrismConfigurationHandler handler = new PrismConfigurationHandler(PrismActivator.PLUGIN_NAME, null) {
            // Bypass OSGIKillbillAPI tenant lookup: always serve the test config.
            @Override
            public PrismConfig getConfigurable(final UUID kbTid) {
                return cfg;
            }
        };
        final PrismClientFactory factory = new PrismClientFactory(handler);

        final OSGIKillbillAPI killbillAPI = mock(OSGIKillbillAPI.class);
        final OSGIConfigPropertiesService configProps = mock(OSGIConfigPropertiesService.class);
        final Clock clock = mock(Clock.class);
        lenient().when(clock.getUTCNow()).thenReturn(new DateTime());

        api = new PrismPaymentPluginApi(handler, factory, dao, killbillAPI, configProps, clock);
        kbAccountId = UUID.randomUUID();
        kbTenantId = UUID.randomUUID();
    }

    // ====================================================================== Tests

    @Test
    public void authorizeAndCapture() throws Exception {
        final UUID kbPaymentId = UUID.randomUUID();
        final UUID authTxn = UUID.randomUUID();
        final UUID captureTxn = UUID.randomUUID();
        final UUID pmId = UUID.randomUUID();

        final PaymentTransactionInfoPlugin auth = api.authorizePayment(
                kbAccountId, kbPaymentId, authTxn, pmId,
                new BigDecimal("1.00"), Currency.USD,
                propsWith(SUCCESS_TOKEN), callContext());
        assertAcceptedOrPending(auth, "authorize");
        assertNotNull(auth.getFirstPaymentReferenceId(), "expected connectorTransactionId on auth response");

        final PaymentTransactionInfoPlugin capture = api.capturePayment(
                kbAccountId, kbPaymentId, captureTxn, pmId,
                new BigDecimal("1.00"), Currency.USD,
                Collections.emptyList(), callContext());
        assertEquals(capture.getStatus(), PaymentPluginStatus.PROCESSED,
                "capture rejected: " + capture.getGatewayError());
    }

    @Test
    public void authorizeAndVoid() throws Exception {
        final UUID kbPaymentId = UUID.randomUUID();
        final UUID authTxn = UUID.randomUUID();
        final UUID voidTxn = UUID.randomUUID();
        final UUID pmId = UUID.randomUUID();

        final PaymentTransactionInfoPlugin auth = api.authorizePayment(
                kbAccountId, kbPaymentId, authTxn, pmId,
                new BigDecimal("1.00"), Currency.USD,
                propsWith(SUCCESS_TOKEN), callContext());
        assertAcceptedOrPending(auth, "authorize");

        final PaymentTransactionInfoPlugin v = api.voidPayment(
                kbAccountId, kbPaymentId, voidTxn, pmId,
                Collections.emptyList(), callContext());
        assertEquals(v.getStatus(), PaymentPluginStatus.PROCESSED, "void rejected: " + v.getGatewayError());
    }

    @Test
    public void purchaseAndFullRefund() throws Exception {
        final UUID kbPaymentId = UUID.randomUUID();
        final UUID purchaseTxn = UUID.randomUUID();
        final UUID refundTxn = UUID.randomUUID();
        final UUID pmId = UUID.randomUUID();

        final PaymentTransactionInfoPlugin purchase = api.purchasePayment(
                kbAccountId, kbPaymentId, purchaseTxn, pmId,
                new BigDecimal("1.00"), Currency.USD,
                propsWith(SUCCESS_TOKEN), callContext());
        assertEquals(purchase.getStatus(), PaymentPluginStatus.PROCESSED,
                "purchase rejected: " + purchase.getGatewayError());

        final PaymentTransactionInfoPlugin refund = api.refundPayment(
                kbAccountId, kbPaymentId, refundTxn, pmId,
                new BigDecimal("1.00"), Currency.USD,
                Collections.emptyList(), callContext());
        assertEquals(refund.getStatus(), PaymentPluginStatus.PROCESSED,
                "refund rejected: " + refund.getGatewayError());
    }

    @Test
    public void purchaseAndPartialRefund() throws Exception {
        final UUID kbPaymentId = UUID.randomUUID();
        final UUID purchaseTxn = UUID.randomUUID();
        final UUID refundTxn = UUID.randomUUID();
        final UUID pmId = UUID.randomUUID();

        final PaymentTransactionInfoPlugin purchase = api.purchasePayment(
                kbAccountId, kbPaymentId, purchaseTxn, pmId,
                new BigDecimal("2.00"), Currency.USD,
                propsWith(SUCCESS_TOKEN), callContext());
        assertEquals(purchase.getStatus(), PaymentPluginStatus.PROCESSED);

        final PaymentTransactionInfoPlugin refund = api.refundPayment(
                kbAccountId, kbPaymentId, refundTxn, pmId,
                new BigDecimal("0.50"), Currency.USD,
                Collections.emptyList(), callContext());
        assertEquals(refund.getStatus(), PaymentPluginStatus.PROCESSED,
                "partial refund rejected: " + refund.getGatewayError());
    }

    @Test
    public void declinedCardReturnsError() throws Exception {
        final PaymentTransactionInfoPlugin auth = api.authorizePayment(
                kbAccountId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("1.00"), Currency.USD,
                propsWith(DECLINED_TOKEN), callContext());
        // Declines map to ERROR (gateway-confirmed rejection), not CANCELED/UNDEFINED.
        assertEquals(auth.getStatus(), PaymentPluginStatus.ERROR,
                "expected ERROR for declined card, got " + auth.getStatus() + " (" + auth.getGatewayError() + ")");
    }

    // ====================================================================== Helpers

    private List<PluginProperty> propsWith(final String connectorToken) {
        return Arrays.asList(
                new PluginProperty(PrismPaymentPluginApi.PROPERTY_PRISM_CONNECTOR, "stripe", false),
                new PluginProperty(PrismPaymentPluginApi.PROPERTY_PRISM_CONNECTOR_TOKEN, connectorToken, false));
    }

    private CallContext callContext() {
        return new PluginCallContext(PrismActivator.PLUGIN_NAME, new DateTime(),
                kbAccountId, kbTenantId);
    }

    private static void assertAcceptedOrPending(final PaymentTransactionInfoPlugin tip, final String label) {
        // Stripe's auth path can return PROCESSED (AUTHORIZED) immediately or
        // PENDING if 3DS/SCA kicks in for the test token. Both are acceptable
        // outcomes for a real-Stripe integration test.
        assertTrue(
                tip.getStatus() == PaymentPluginStatus.PROCESSED
                        || tip.getStatus() == PaymentPluginStatus.PENDING,
                label + " rejected: status=" + tip.getStatus() + " error=" + tip.getGatewayError());
    }

    /**
     * Heuristic for "is the real Prism SDK on the classpath, not the test
     * fixtures in {@code src/test/java/com/juspay/...}?". The stubs declare
     * only {@code getConfig()} on {@code PaymentClient}; the real SDK
     * exposes {@code authorize(...)}, {@code capture(...)}, etc.
     */
    private static boolean isRealSdkOnClasspath() {
        try {
            final Class<?> pc = Class.forName("com.juspay.hyperswitch.prism.PaymentClient");
            return Arrays.stream(pc.getMethods()).anyMatch(m -> "authorize".equals(m.getName()));
        } catch (final ClassNotFoundException e) {
            return false;
        }
    }

    private static void loadDdl(final JdbcDataSource ds) throws Exception {
        final String raw = new String(
                StripeIntegrationTest.class.getResourceAsStream("/ddl.sql").readAllBytes(),
                StandardCharsets.UTF_8);
        final String cleaned = raw
                .replaceAll("(?s)/\\*![^*]*\\*/", "")
                .replaceAll("--[^\\n]*", "")
                .replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("(?i)\\bserial\\b", "bigint not null auto_increment");
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            for (final String stmt : cleaned.split(";")) {
                final String t = stmt.trim();
                if (!t.isEmpty()) {
                    st.execute(t);
                }
            }
        }
    }
}
