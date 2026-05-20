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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Per-tenant Prism plugin configuration. Deserialized from YAML uploaded to
 * {@code POST /1.0/kb/tenants/uploadPluginConfig/prism-plugin}.
 *
 * <p>Example:
 * <pre>
 * connectors:
 *   stripe:
 *     apiKey: sk_test_xxx
 *     webhookSecret: whsec_xxx
 *   adyen:
 *     apiKey: AQEqhmfxKx...
 *     merchantAccount: MyMerchant_TEST
 *     hmacKey: 11223344...
 * </pre>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class PrismConfig {

    private String defaultConnector;
    private Map<String, ConnectorCredentials> connectors = new LinkedHashMap<>();

    public String getDefaultConnector() {
        return defaultConnector;
    }

    public void setDefaultConnector(final String defaultConnector) {
        this.defaultConnector = defaultConnector;
    }

    public Map<String, ConnectorCredentials> getConnectors() {
        // Read-only view to prevent callers from mutating tenant state out from
        // under the configuration handler (SpotBugs EI_EXPOSE_REP).
        return Collections.unmodifiableMap(connectors);
    }

    public void setConnectors(final Map<String, ConnectorCredentials> connectors) {
        this.connectors = connectors == null ? new LinkedHashMap<>() : connectors;
    }

    /**
     * Adds or replaces a connector entry. Legitimate write API for callers that
     * would otherwise be tempted to mutate {@link #getConnectors()}'s
     * unmodifiable view.
     */
    public PrismConfig putConnector(final String name, final ConnectorCredentials creds) {
        connectors.put(name, creds);
        return this;
    }

    public ConnectorCredentials getConnector(final String name) {
        return name == null ? null : connectors.get(name);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ConnectorCredentials {

        private String apiKey;
        private String merchantAccount;
        private String hmacKey;
        private String webhookSecret;
        private Map<String, String> extras = new LinkedHashMap<>();

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(final String apiKey) {
            this.apiKey = apiKey;
        }

        public String getMerchantAccount() {
            return merchantAccount;
        }

        public void setMerchantAccount(final String merchantAccount) {
            this.merchantAccount = merchantAccount;
        }

        public String getHmacKey() {
            return hmacKey;
        }

        public void setHmacKey(final String hmacKey) {
            this.hmacKey = hmacKey;
        }

        public String getWebhookSecret() {
            return webhookSecret;
        }

        public void setWebhookSecret(final String webhookSecret) {
            this.webhookSecret = webhookSecret;
        }

        @JsonAnyGetter
        public Map<String, String> getExtras() {
            // Read-only view; @JsonAnySetter still mutates via putExtra (SpotBugs EI_EXPOSE_REP).
            return Collections.unmodifiableMap(extras);
        }

        @JsonAnySetter
        public void putExtra(final String name, final String value) {
            extras.put(name, value);
        }
    }
}
