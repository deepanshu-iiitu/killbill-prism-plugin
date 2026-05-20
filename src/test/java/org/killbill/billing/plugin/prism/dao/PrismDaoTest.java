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

package org.killbill.billing.plugin.prism.dao;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;

/**
 * Roundtrip tests for {@link PrismDao} against an in-memory H2 database in
 * MySQL compatibility mode. The production DDL at {@code src/main/resources/ddl.sql}
 * is loaded into a fresh DB per test.
 */
public class PrismDaoTest {

    private PrismDao dao;
    private JdbcDataSource ds;

    @BeforeMethod
    public void setUp() throws Exception {
        ds = new JdbcDataSource();
        // Unique URL per test gets us isolation without a tearDown.
        ds.setURL("jdbc:h2:mem:prism_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        loadDdl(ds);
        dao = new PrismDao(ds);
    }

    // -------------------------------------------------------------- payment methods

    @Test
    public void addAndFetchPaymentMethod() {
        final UUID acct = UUID.randomUUID();
        final UUID pm = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();

        final long recordId = dao.addPaymentMethod(acct, pm, "stripe", "cus_x", "pm_y",
                true, "{\"foo\":\"bar\"}", tenant);
        assertTrue(recordId > 0);

        final Optional<PrismPaymentMethodRecord> opt = dao.getPaymentMethod(pm, tenant);
        assertTrue(opt.isPresent());
        final PrismPaymentMethodRecord r = opt.get();
        assertEquals(r.kbAccountId(), acct.toString());
        assertEquals(r.kbPaymentMethodId(), pm.toString());
        assertEquals(r.connector(), "stripe");
        assertEquals(r.connectorCustomerId(), "cus_x");
        assertEquals(r.connectorToken(), "pm_y");
        assertTrue(r.isDefault());
        assertFalse(r.isDeleted());
        assertEquals(r.additionalData(), "{\"foo\":\"bar\"}");
    }

    @Test
    public void deletedPaymentMethodHiddenFromGet() {
        final UUID pm = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();
        dao.addPaymentMethod(UUID.randomUUID(), pm, "stripe", null, "pm_x", false, null, tenant);

        dao.markPaymentMethodDeleted(pm, tenant);

        assertFalse(dao.getPaymentMethod(pm, tenant).isPresent());
    }

    @Test
    public void getPaymentMethodsByAccountFiltersDeleted() {
        final UUID acct = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();
        final UUID pmA = UUID.randomUUID();
        final UUID pmB = UUID.randomUUID();

        dao.addPaymentMethod(acct, pmA, "stripe", null, "pm_a", false, null, tenant);
        dao.addPaymentMethod(acct, pmB, "adyen", null, "pm_b", false, null, tenant);
        dao.markPaymentMethodDeleted(pmA, tenant);

        final List<PrismPaymentMethodRecord> active = dao.getPaymentMethodsByAccount(acct, tenant);
        assertEquals(active.size(), 1);
        assertEquals(active.get(0).kbPaymentMethodId(), pmB.toString());
    }

    @Test
    public void updateConnectorTokenPersists() {
        final UUID pm = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();
        dao.addPaymentMethod(UUID.randomUUID(), pm, "stripe", "cus_old", "pm_old", false, null, tenant);

        dao.updateConnectorToken(pm, tenant, "cus_new", "pm_new");

        final PrismPaymentMethodRecord r = dao.getPaymentMethod(pm, tenant).orElseThrow();
        assertEquals(r.connectorCustomerId(), "cus_new");
        assertEquals(r.connectorToken(), "pm_new");
    }

    @Test
    public void differentTenantsDoNotSeeEachOthersPaymentMethods() {
        final UUID pm = UUID.randomUUID();
        final UUID tenantA = UUID.randomUUID();
        final UUID tenantB = UUID.randomUUID();
        dao.addPaymentMethod(UUID.randomUUID(), pm, "stripe", null, "pm_x", false, null, tenantA);

        assertFalse(dao.getPaymentMethod(pm, tenantB).isPresent());
        assertTrue(dao.getPaymentMethod(pm, tenantA).isPresent());
    }

    // -------------------------------------------------------------- responses

    @Test
    public void addAndFetchResponseByPaymentId() {
        final UUID acct = UUID.randomUUID();
        final UUID pay = UUID.randomUUID();
        final UUID txn = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();

        final long id = dao.addResponse(acct, pay, txn, null, "stripe",
                "AUTHORIZE", "PROCESSED", new BigDecimal("12.34"), "USD",
                "pi_abc", "CHARGED", null, null,
                "{\"raw\":true}", tenant);
        assertTrue(id > 0);

        final List<PrismResponseRecord> rows = dao.getResponses(pay, tenant);
        assertEquals(rows.size(), 1);
        final PrismResponseRecord r = rows.get(0);
        assertEquals(r.kbPaymentTransactionId(), txn.toString());
        assertEquals(r.connector(), "stripe");
        assertEquals(r.transactionType(), "AUTHORIZE");
        assertEquals(r.transactionStatus(), "PROCESSED");
        assertEquals(r.amount().stripTrailingZeros(), new BigDecimal("12.34").stripTrailingZeros());
        assertEquals(r.currency(), "USD");
        assertEquals(r.connectorTransactionId(), "pi_abc");
        assertEquals(r.connectorResponseStatus(), "CHARGED");
        assertEquals(r.rawResponse(), "{\"raw\":true}");
    }

    @Test
    public void getResponseByConnectorTransactionIdFindsLatest() {
        final UUID acct = UUID.randomUUID();
        final UUID pay = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();
        dao.addResponse(acct, pay, UUID.randomUUID(), null, "stripe", "AUTHORIZE", "PENDING",
                BigDecimal.ONE, "USD", "pi_xyz", "AUTHORIZING", null, null, null, tenant);
        dao.addResponse(acct, pay, UUID.randomUUID(), null, "stripe", "CAPTURE", "PROCESSED",
                BigDecimal.ONE, "USD", "pi_xyz", "CHARGED", null, null, null, tenant);

        final Optional<PrismResponseRecord> r = dao.getResponseByConnectorTransactionId("stripe", "pi_xyz", tenant);
        assertTrue(r.isPresent());
        assertEquals(r.get().transactionType(), "CAPTURE", "expected the most-recent row");
    }

    @Test
    public void updateResponseStatusPersists() {
        final UUID pay = UUID.randomUUID();
        final UUID tenant = UUID.randomUUID();
        final long id = dao.addResponse(UUID.randomUUID(), pay, UUID.randomUUID(), null,
                "stripe", "AUTHORIZE", "PENDING", BigDecimal.ONE, "USD",
                "pi_x", "AUTHORIZING", null, null, null, tenant);

        dao.updateResponseStatus(id, "PROCESSED", "CHARGED", "code", "msg");

        final PrismResponseRecord r = dao.getResponses(pay, tenant).get(0);
        assertEquals(r.transactionStatus(), "PROCESSED");
        assertEquals(r.connectorResponseStatus(), "CHARGED");
        assertEquals(r.connectorErrorCode(), "code");
        assertEquals(r.connectorErrorMessage(), "msg");
    }

    // -------------------------------------------------------------- webhooks

    @Test
    public void addAndFetchWebhook() {
        final UUID tenant = UUID.randomUUID();
        final long id = dao.addWebhook("stripe", "evt_1", "payment_intent.succeeded",
                "{\"raw\":true}", null, null, null, tenant);
        assertTrue(id > 0);

        final Optional<PrismWebhookRecord> r = dao.getWebhook("stripe", "evt_1");
        assertTrue(r.isPresent());
        assertEquals(r.get().payload(), "{\"raw\":true}");
        assertFalse(r.get().processed());
    }

    @Test
    public void duplicateEventIdRejectedByUniqueIndex() {
        final UUID tenant = UUID.randomUUID();
        dao.addWebhook("stripe", "evt_dup", "ev", "{}", null, null, null, tenant);
        assertThrows(RuntimeException.class,
                () -> dao.addWebhook("stripe", "evt_dup", "ev", "{}", null, null, null, tenant));
    }

    @Test
    public void sameEventIdDifferentConnectorAllowed() {
        final UUID tenant = UUID.randomUUID();
        dao.addWebhook("stripe", "evt_shared", "ev", "{}", null, null, null, tenant);
        // Same event_id under a different connector partition is OK.
        try {
            dao.addWebhook("adyen", "evt_shared", "ev", "{}", null, null, null, tenant);
        } catch (final RuntimeException e) {
            fail("(connector, event_id) is the unique key — different connectors must coexist", e);
        }
    }

    @Test
    public void markWebhookProcessedFlipsFlag() {
        final UUID tenant = UUID.randomUUID();
        final long id = dao.addWebhook("stripe", "evt_proc", "ev", "{}", null, null, null, tenant);
        dao.markWebhookProcessed(id, null);
        final PrismWebhookRecord r = dao.getWebhook("stripe", "evt_proc").orElseThrow();
        assertTrue(r.processed());
        assertNull(r.processingError());
    }

    @Test
    public void markWebhookProcessedRecordsError() {
        final UUID tenant = UUID.randomUUID();
        final long id = dao.addWebhook("stripe", "evt_err", "ev", "{}", null, null, null, tenant);
        dao.markWebhookProcessed(id, "no_matching_response");
        assertEquals(dao.getWebhook("stripe", "evt_err").orElseThrow().processingError(),
                "no_matching_response");
    }

    // -------------------------------------------------------------- helpers

    private static void loadDdl(final JdbcDataSource ds) throws SQLException, IOException {
        final String raw = new String(
                PrismDaoTest.class.getResourceAsStream("/ddl.sql").readAllBytes(),
                StandardCharsets.UTF_8);
        // IMPORTANT: strip comments before splitting on ';'. Our DDL has
        // descriptive `--` line comments that contain semicolons (e.g. "path; by ..."),
        // and a naïve split would fracture them and leave orphan text as SQL.
        final String cleaned = adaptForH2(raw);
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            for (final String stmt : cleaned.split(";")) {
                final String trimmed = stmt.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                st.execute(trimmed);
            }
        }
        assertNotNull(ds.getConnection());
    }

    /**
     * Make our MariaDB DDL palatable to H2 2.x:
     * <ul>
     *   <li>Strip MySQL conditional comments {@code /*! ... *}{@code /}.
     *   <li>Strip line and (multi-line) block comments.
     *   <li>Replace {@code serial} (MariaDB shorthand for {@code bigint unsigned not null auto_increment unique})
     *       with {@code bigint not null auto_increment} — H2 2.x doesn't recognise SERIAL as a column type.
     * </ul>
     */
    private static String adaptForH2(final String s) {
        return s
                .replaceAll("(?s)/\\*![^*]*\\*/", "")    // MySQL /*! ... */
                .replaceAll("--[^\\n]*", "")              // -- line comments
                .replaceAll("(?s)/\\*.*?\\*/", "")        // /* ... */ block comments
                .replaceAll("(?i)\\bserial\\b", "bigint not null auto_increment");
    }
}
