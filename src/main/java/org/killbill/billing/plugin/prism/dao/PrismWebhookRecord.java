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

import java.time.LocalDateTime;

/** Row of {@code prism_webhooks}. POJO with record-shaped accessors. */
public final class PrismWebhookRecord {

    private final long recordId;
    private final String kbAccountId;
    private final String kbPaymentId;
    private final String kbPaymentTransactionId;
    private final String connector;
    private final String eventId;
    private final String eventType;
    private final String payload;
    private final boolean processed;
    private final String processingError;
    private final LocalDateTime createdDate;
    private final LocalDateTime updatedDate;
    private final String kbTenantId;

    public PrismWebhookRecord(final long recordId,
                              final String kbAccountId,
                              final String kbPaymentId,
                              final String kbPaymentTransactionId,
                              final String connector,
                              final String eventId,
                              final String eventType,
                              final String payload,
                              final boolean processed,
                              final String processingError,
                              final LocalDateTime createdDate,
                              final LocalDateTime updatedDate,
                              final String kbTenantId) {
        this.recordId = recordId;
        this.kbAccountId = kbAccountId;
        this.kbPaymentId = kbPaymentId;
        this.kbPaymentTransactionId = kbPaymentTransactionId;
        this.connector = connector;
        this.eventId = eventId;
        this.eventType = eventType;
        this.payload = payload;
        this.processed = processed;
        this.processingError = processingError;
        this.createdDate = createdDate;
        this.updatedDate = updatedDate;
        this.kbTenantId = kbTenantId;
    }

    public long recordId() { return recordId; }
    public String kbAccountId() { return kbAccountId; }
    public String kbPaymentId() { return kbPaymentId; }
    public String kbPaymentTransactionId() { return kbPaymentTransactionId; }
    public String connector() { return connector; }
    public String eventId() { return eventId; }
    public String eventType() { return eventType; }
    public String payload() { return payload; }
    public boolean processed() { return processed; }
    public String processingError() { return processingError; }
    public LocalDateTime createdDate() { return createdDate; }
    public LocalDateTime updatedDate() { return updatedDate; }
    public String kbTenantId() { return kbTenantId; }
}
