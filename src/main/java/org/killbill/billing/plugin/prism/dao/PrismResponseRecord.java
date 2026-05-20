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
import java.time.LocalDateTime;

/** Row of {@code prism_responses}. POJO with record-shaped accessors. */
public final class PrismResponseRecord {

    private final long recordId;
    private final String kbAccountId;
    private final String kbPaymentId;
    private final String kbPaymentTransactionId;
    private final String kbPaymentMethodId;
    private final String connector;
    private final String transactionType;
    private final String transactionStatus;
    private final BigDecimal amount;
    private final String currency;
    private final String connectorTransactionId;
    private final String connectorResponseStatus;
    private final String connectorErrorCode;
    private final String connectorErrorMessage;
    private final String rawResponse;
    private final LocalDateTime createdDate;
    private final LocalDateTime updatedDate;
    private final String kbTenantId;

    public PrismResponseRecord(final long recordId,
                               final String kbAccountId,
                               final String kbPaymentId,
                               final String kbPaymentTransactionId,
                               final String kbPaymentMethodId,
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
                               final LocalDateTime createdDate,
                               final LocalDateTime updatedDate,
                               final String kbTenantId) {
        this.recordId = recordId;
        this.kbAccountId = kbAccountId;
        this.kbPaymentId = kbPaymentId;
        this.kbPaymentTransactionId = kbPaymentTransactionId;
        this.kbPaymentMethodId = kbPaymentMethodId;
        this.connector = connector;
        this.transactionType = transactionType;
        this.transactionStatus = transactionStatus;
        this.amount = amount;
        this.currency = currency;
        this.connectorTransactionId = connectorTransactionId;
        this.connectorResponseStatus = connectorResponseStatus;
        this.connectorErrorCode = connectorErrorCode;
        this.connectorErrorMessage = connectorErrorMessage;
        this.rawResponse = rawResponse;
        this.createdDate = createdDate;
        this.updatedDate = updatedDate;
        this.kbTenantId = kbTenantId;
    }

    public long recordId() { return recordId; }
    public String kbAccountId() { return kbAccountId; }
    public String kbPaymentId() { return kbPaymentId; }
    public String kbPaymentTransactionId() { return kbPaymentTransactionId; }
    public String kbPaymentMethodId() { return kbPaymentMethodId; }
    public String connector() { return connector; }
    public String transactionType() { return transactionType; }
    public String transactionStatus() { return transactionStatus; }
    public BigDecimal amount() { return amount; }
    public String currency() { return currency; }
    public String connectorTransactionId() { return connectorTransactionId; }
    public String connectorResponseStatus() { return connectorResponseStatus; }
    public String connectorErrorCode() { return connectorErrorCode; }
    public String connectorErrorMessage() { return connectorErrorMessage; }
    public String rawResponse() { return rawResponse; }
    public LocalDateTime createdDate() { return createdDate; }
    public LocalDateTime updatedDate() { return updatedDate; }
    public String kbTenantId() { return kbTenantId; }
}
