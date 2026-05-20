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

import java.util.Map;

import org.killbill.billing.osgi.api.Healthcheck;
import org.killbill.billing.tenant.api.Tenant;

/**
 * Minimal OSGi {@link Healthcheck} for the Prism plugin. Always reports
 * healthy — the per-connector Prism client is created lazily, so there is
 * no upstream component to ping until a payment flow runs.
 */
public class PrismHealthcheck implements Healthcheck {

    @Override
    public HealthStatus getHealthStatus(final Tenant tenant, final Map properties) {
        return HealthStatus.healthy("ok");
    }
}
