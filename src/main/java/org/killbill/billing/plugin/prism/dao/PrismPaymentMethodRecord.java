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

/**
 * Row of {@code prism_payment_methods}. Plain immutable POJO with record-shaped
 * accessors (no {@code get} prefix) so call-sites stay identical when this codebase
 * eventually targets Java 17+ and can be reverted to a {@code record}.
 */
public final class PrismPaymentMethodRecord {

    private final long recordId;
    private final String kbAccountId;
    private final String kbPaymentMethodId;
    private final String connector;
    private final String connectorCustomerId;
    private final String connectorToken;
    private final boolean isDefault;
    private final boolean isDeleted;
    private final String additionalData;
    private final LocalDateTime createdDate;
    private final LocalDateTime updatedDate;
    private final String kbTenantId;

    public PrismPaymentMethodRecord(final long recordId,
                                    final String kbAccountId,
                                    final String kbPaymentMethodId,
                                    final String connector,
                                    final String connectorCustomerId,
                                    final String connectorToken,
                                    final boolean isDefault,
                                    final boolean isDeleted,
                                    final String additionalData,
                                    final LocalDateTime createdDate,
                                    final LocalDateTime updatedDate,
                                    final String kbTenantId) {
        this.recordId = recordId;
        this.kbAccountId = kbAccountId;
        this.kbPaymentMethodId = kbPaymentMethodId;
        this.connector = connector;
        this.connectorCustomerId = connectorCustomerId;
        this.connectorToken = connectorToken;
        this.isDefault = isDefault;
        this.isDeleted = isDeleted;
        this.additionalData = additionalData;
        this.createdDate = createdDate;
        this.updatedDate = updatedDate;
        this.kbTenantId = kbTenantId;
    }

    public long recordId() { return recordId; }
    public String kbAccountId() { return kbAccountId; }
    public String kbPaymentMethodId() { return kbPaymentMethodId; }
    public String connector() { return connector; }
    public String connectorCustomerId() { return connectorCustomerId; }
    public String connectorToken() { return connectorToken; }
    public boolean isDefault() { return isDefault; }
    public boolean isDeleted() { return isDeleted; }
    public String additionalData() { return additionalData; }
    public LocalDateTime createdDate() { return createdDate; }
    public LocalDateTime updatedDate() { return updatedDate; }
    public String kbTenantId() { return kbTenantId; }
}
