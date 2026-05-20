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

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.sql.DataSource;

import org.skife.jdbi.v2.DBI;
import org.skife.jdbi.v2.Handle;
import org.skife.jdbi.v2.StatementContext;
import org.skife.jdbi.v2.tweak.ResultSetMapper;

/**
 * JDBI v2 data-access layer for the Prism plugin. Mirrors the
 * {@code AdyenDao} method shape (one method per use case, identifiers passed
 * positionally) but uses raw SQL via JDBI rather than jOOQ-generated tables —
 * the framework's {@code PluginPaymentDao} requires jOOQ codegen we have not
 * yet wired into the build.
 */
public class PrismDao {

    private final DBI dbi;

    public PrismDao(final DataSource dataSource) {
        this.dbi = new DBI(dataSource);
    }

    // --- prism_payment_methods --------------------------------------------

    /** Inserts a row; returns the generated {@code record_id}. */
    public long addPaymentMethod(final UUID kbAccountId,
                                 final UUID kbPaymentMethodId,
                                 final String connector,
                                 final String connectorCustomerId,
                                 final String connectorToken,
                                 final boolean isDefault,
                                 final String additionalData,
                                 final UUID kbTenantId) {
        final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        try (Handle h = dbi.open()) {
            return h.createStatement(
                            "insert into prism_payment_methods "
                                    + "(kb_account_id, kb_payment_method_id, connector, connector_customer_id, connector_token, "
                                    + " is_default, is_deleted, additional_data, created_date, updated_date, kb_tenant_id) "
                                    + "values (:kbAccountId, :kbPaymentMethodId, :connector, :connectorCustomerId, :connectorToken, "
                                    + " :isDefault, 0, :additionalData, :now, :now, :kbTenantId)")
                    .bind("kbAccountId", kbAccountId.toString())
                    .bind("kbPaymentMethodId", kbPaymentMethodId.toString())
                    .bind("connector", connector)
                    .bind("connectorCustomerId", connectorCustomerId)
                    .bind("connectorToken", connectorToken)
                    .bind("isDefault", isDefault ? 1 : 0)
                    .bind("additionalData", additionalData)
                    .bind("now", Timestamp.valueOf(now))
                    .bind("kbTenantId", kbTenantId.toString())
                    .executeAndReturnGeneratedKeys(LONG_KEY_MAPPER)
                    .first();
        }
    }

    public Optional<PrismPaymentMethodRecord> getPaymentMethod(final UUID kbPaymentMethodId, final UUID kbTenantId) {
        try (Handle h = dbi.open()) {
            return Optional.ofNullable(
                    h.createQuery(
                                    "select * from prism_payment_methods "
                                            + "where kb_payment_method_id = :kbPaymentMethodId "
                                            + "  and kb_tenant_id = :kbTenantId "
                                            + "  and is_deleted = 0 "
                                            + "order by record_id desc limit 1")
                            .bind("kbPaymentMethodId", kbPaymentMethodId.toString())
                            .bind("kbTenantId", kbTenantId.toString())
                            .map(PAYMENT_METHOD_MAPPER)
                            .first());
        }
    }

    public List<PrismPaymentMethodRecord> getPaymentMethodsByAccount(final UUID kbAccountId, final UUID kbTenantId) {
        try (Handle h = dbi.open()) {
            return h.createQuery(
                            "select * from prism_payment_methods "
                                    + "where kb_account_id = :kbAccountId "
                                    + "  and kb_tenant_id = :kbTenantId "
                                    + "  and is_deleted = 0 "
                                    + "order by record_id asc")
                    .bind("kbAccountId", kbAccountId.toString())
                    .bind("kbTenantId", kbTenantId.toString())
                    .map(PAYMENT_METHOD_MAPPER)
                    .list();
        }
    }

    public void updateConnectorToken(final UUID kbPaymentMethodId,
                                     final UUID kbTenantId,
                                     final String connectorCustomerId,
                                     final String connectorToken) {
        try (Handle h = dbi.open()) {
            h.createStatement(
                            "update prism_payment_methods set "
                                    + " connector_customer_id = :connectorCustomerId, "
                                    + " connector_token = :connectorToken, "
                                    + " updated_date = :now "
                                    + "where kb_payment_method_id = :kbPaymentMethodId "
                                    + "  and kb_tenant_id = :kbTenantId "
                                    + "  and is_deleted = 0")
                    .bind("connectorCustomerId", connectorCustomerId)
                    .bind("connectorToken", connectorToken)
                    .bind("now", Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)))
                    .bind("kbPaymentMethodId", kbPaymentMethodId.toString())
                    .bind("kbTenantId", kbTenantId.toString())
                    .execute();
        }
    }

    public void markPaymentMethodDeleted(final UUID kbPaymentMethodId, final UUID kbTenantId) {
        try (Handle h = dbi.open()) {
            h.createStatement(
                            "update prism_payment_methods set "
                                    + " is_deleted = 1, "
                                    + " updated_date = :now "
                                    + "where kb_payment_method_id = :kbPaymentMethodId "
                                    + "  and kb_tenant_id = :kbTenantId "
                                    + "  and is_deleted = 0")
                    .bind("now", Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)))
                    .bind("kbPaymentMethodId", kbPaymentMethodId.toString())
                    .bind("kbTenantId", kbTenantId.toString())
                    .execute();
        }
    }

    // --- prism_responses --------------------------------------------------

    /** Inserts a response row; returns the generated {@code record_id}. */
    public long addResponse(final UUID kbAccountId,
                            final UUID kbPaymentId,
                            final UUID kbPaymentTransactionId,
                            final UUID kbPaymentMethodId,
                            final String connector,
                            final String transactionType,
                            final String transactionStatus,
                            final BigDecimal amount,
                            final String currency,
                            final String connectorTransactionId,
                            final String connectorResponseStatus,
                            final String connectorErrorCode,
                            final String connectorErrorMessage,
                            final String rawResponse,
                            final UUID kbTenantId) {
        final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        try (Handle h = dbi.open()) {
            return h.createStatement(
                            "insert into prism_responses "
                                    + "(kb_account_id, kb_payment_id, kb_payment_transaction_id, kb_payment_method_id, "
                                    + " connector, transaction_type, transaction_status, amount, currency, "
                                    + " connector_transaction_id, connector_response_status, "
                                    + " connector_error_code, connector_error_message, raw_response, "
                                    + " created_date, updated_date, kb_tenant_id) "
                                    + "values (:kbAccountId, :kbPaymentId, :kbTransactionId, :kbPaymentMethodId, "
                                    + " :connector, :transactionType, :transactionStatus, :amount, :currency, "
                                    + " :connectorTransactionId, :connectorResponseStatus, "
                                    + " :connectorErrorCode, :connectorErrorMessage, :rawResponse, "
                                    + " :now, :now, :kbTenantId)")
                    .bind("kbAccountId", kbAccountId.toString())
                    .bind("kbPaymentId", kbPaymentId.toString())
                    .bind("kbTransactionId", kbPaymentTransactionId.toString())
                    .bind("kbPaymentMethodId", kbPaymentMethodId == null ? null : kbPaymentMethodId.toString())
                    .bind("connector", connector)
                    .bind("transactionType", transactionType)
                    .bind("transactionStatus", transactionStatus)
                    .bind("amount", amount)
                    .bind("currency", currency)
                    .bind("connectorTransactionId", connectorTransactionId)
                    .bind("connectorResponseStatus", connectorResponseStatus)
                    .bind("connectorErrorCode", connectorErrorCode)
                    .bind("connectorErrorMessage", connectorErrorMessage)
                    .bind("rawResponse", rawResponse)
                    .bind("now", Timestamp.valueOf(now))
                    .bind("kbTenantId", kbTenantId.toString())
                    .executeAndReturnGeneratedKeys(LONG_KEY_MAPPER)
                    .first();
        }
    }

    public List<PrismResponseRecord> getResponses(final UUID kbPaymentId, final UUID kbTenantId) {
        try (Handle h = dbi.open()) {
            return h.createQuery(
                            "select * from prism_responses "
                                    + "where kb_payment_id = :kbPaymentId "
                                    + "  and kb_tenant_id = :kbTenantId "
                                    + "order by record_id asc")
                    .bind("kbPaymentId", kbPaymentId.toString())
                    .bind("kbTenantId", kbTenantId.toString())
                    .map(RESPONSE_MAPPER)
                    .list();
        }
    }

    public Optional<PrismResponseRecord> getResponseByConnectorTransactionId(final String connector,
                                                                              final String connectorTransactionId,
                                                                              final UUID kbTenantId) {
        try (Handle h = dbi.open()) {
            return Optional.ofNullable(
                    h.createQuery(
                                    "select * from prism_responses "
                                            + "where connector = :connector "
                                            + "  and connector_transaction_id = :connectorTransactionId "
                                            + "  and kb_tenant_id = :kbTenantId "
                                            + "order by record_id desc limit 1")
                            .bind("connector", connector)
                            .bind("connectorTransactionId", connectorTransactionId)
                            .bind("kbTenantId", kbTenantId.toString())
                            .map(RESPONSE_MAPPER)
                            .first());
        }
    }

    public void updateResponseStatus(final long recordId,
                                     final String transactionStatus,
                                     final String connectorResponseStatus,
                                     final String connectorErrorCode,
                                     final String connectorErrorMessage) {
        try (Handle h = dbi.open()) {
            h.createStatement(
                            "update prism_responses set "
                                    + " transaction_status = :transactionStatus, "
                                    + " connector_response_status = :connectorResponseStatus, "
                                    + " connector_error_code = :connectorErrorCode, "
                                    + " connector_error_message = :connectorErrorMessage, "
                                    + " updated_date = :now "
                                    + "where record_id = :recordId")
                    .bind("transactionStatus", transactionStatus)
                    .bind("connectorResponseStatus", connectorResponseStatus)
                    .bind("connectorErrorCode", connectorErrorCode)
                    .bind("connectorErrorMessage", connectorErrorMessage)
                    .bind("now", Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)))
                    .bind("recordId", recordId)
                    .execute();
        }
    }

    // --- prism_webhooks ---------------------------------------------------

    /**
     * Inserts a webhook event. Caller should first call {@link #getWebhook(String, String)}
     * to dedupe — the unique index on {@code (connector, event_id)} will reject
     * duplicates with a {@link org.skife.jdbi.v2.exceptions.UnableToExecuteStatementException}
     * if that check is skipped.
     */
    public long addWebhook(final String connector,
                           final String eventId,
                           final String eventType,
                           final String payload,
                           final UUID kbAccountId,
                           final UUID kbPaymentId,
                           final UUID kbPaymentTransactionId,
                           final UUID kbTenantId) {
        final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        try (Handle h = dbi.open()) {
            return h.createStatement(
                            "insert into prism_webhooks "
                                    + "(kb_account_id, kb_payment_id, kb_payment_transaction_id, "
                                    + " connector, event_id, event_type, payload, processed, "
                                    + " created_date, updated_date, kb_tenant_id) "
                                    + "values (:kbAccountId, :kbPaymentId, :kbTransactionId, "
                                    + " :connector, :eventId, :eventType, :payload, 0, "
                                    + " :now, :now, :kbTenantId)")
                    .bind("kbAccountId", kbAccountId == null ? null : kbAccountId.toString())
                    .bind("kbPaymentId", kbPaymentId == null ? null : kbPaymentId.toString())
                    .bind("kbTransactionId", kbPaymentTransactionId == null ? null : kbPaymentTransactionId.toString())
                    .bind("connector", connector)
                    .bind("eventId", eventId)
                    .bind("eventType", eventType)
                    .bind("payload", payload)
                    .bind("now", Timestamp.valueOf(now))
                    .bind("kbTenantId", kbTenantId == null ? null : kbTenantId.toString())
                    .executeAndReturnGeneratedKeys(LONG_KEY_MAPPER)
                    .first();
        }
    }

    public Optional<PrismWebhookRecord> getWebhook(final String connector, final String eventId) {
        try (Handle h = dbi.open()) {
            return Optional.ofNullable(
                    h.createQuery(
                                    "select * from prism_webhooks "
                                            + "where connector = :connector "
                                            + "  and event_id = :eventId "
                                            + "limit 1")
                            .bind("connector", connector)
                            .bind("eventId", eventId)
                            .map(WEBHOOK_MAPPER)
                            .first());
        }
    }

    public void markWebhookProcessed(final long recordId, final String processingError) {
        try (Handle h = dbi.open()) {
            h.createStatement(
                            "update prism_webhooks set "
                                    + " processed = 1, "
                                    + " processing_error = :error, "
                                    + " updated_date = :now "
                                    + "where record_id = :recordId")
                    .bind("error", processingError)
                    .bind("now", Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)))
                    .bind("recordId", recordId)
                    .execute();
        }
    }

    // --- mappers ----------------------------------------------------------

    private static final ResultSetMapper<Long> LONG_KEY_MAPPER =
            new ResultSetMapper<Long>() {
                @Override
                public Long map(final int index, final ResultSet r, final StatementContext ctx) throws SQLException {
                    return r.getLong(1);
                }
            };


    private static final ResultSetMapper<PrismPaymentMethodRecord> PAYMENT_METHOD_MAPPER =
            new ResultSetMapper<PrismPaymentMethodRecord>() {
                @Override
                public PrismPaymentMethodRecord map(final int index, final ResultSet r, final StatementContext ctx)
                        throws SQLException {
                    return new PrismPaymentMethodRecord(
                            r.getLong("record_id"),
                            r.getString("kb_account_id"),
                            r.getString("kb_payment_method_id"),
                            r.getString("connector"),
                            r.getString("connector_customer_id"),
                            r.getString("connector_token"),
                            r.getInt("is_default") != 0,
                            r.getInt("is_deleted") != 0,
                            r.getString("additional_data"),
                            toLocalDateTime(r.getTimestamp("created_date")),
                            toLocalDateTime(r.getTimestamp("updated_date")),
                            r.getString("kb_tenant_id"));
                }
            };

    private static final ResultSetMapper<PrismResponseRecord> RESPONSE_MAPPER =
            new ResultSetMapper<PrismResponseRecord>() {
                @Override
                public PrismResponseRecord map(final int index, final ResultSet r, final StatementContext ctx)
                        throws SQLException {
                    return new PrismResponseRecord(
                            r.getLong("record_id"),
                            r.getString("kb_account_id"),
                            r.getString("kb_payment_id"),
                            r.getString("kb_payment_transaction_id"),
                            r.getString("kb_payment_method_id"),
                            r.getString("connector"),
                            r.getString("transaction_type"),
                            r.getString("transaction_status"),
                            r.getBigDecimal("amount"),
                            r.getString("currency"),
                            r.getString("connector_transaction_id"),
                            r.getString("connector_response_status"),
                            r.getString("connector_error_code"),
                            r.getString("connector_error_message"),
                            r.getString("raw_response"),
                            toLocalDateTime(r.getTimestamp("created_date")),
                            toLocalDateTime(r.getTimestamp("updated_date")),
                            r.getString("kb_tenant_id"));
                }
            };

    private static final ResultSetMapper<PrismWebhookRecord> WEBHOOK_MAPPER =
            new ResultSetMapper<PrismWebhookRecord>() {
                @Override
                public PrismWebhookRecord map(final int index, final ResultSet r, final StatementContext ctx)
                        throws SQLException {
                    return new PrismWebhookRecord(
                            r.getLong("record_id"),
                            r.getString("kb_account_id"),
                            r.getString("kb_payment_id"),
                            r.getString("kb_payment_transaction_id"),
                            r.getString("connector"),
                            r.getString("event_id"),
                            r.getString("event_type"),
                            r.getString("payload"),
                            r.getInt("processed") != 0,
                            r.getString("processing_error"),
                            toLocalDateTime(r.getTimestamp("created_date")),
                            toLocalDateTime(r.getTimestamp("updated_date")),
                            r.getString("kb_tenant_id"));
                }
            };

    private static LocalDateTime toLocalDateTime(final Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
