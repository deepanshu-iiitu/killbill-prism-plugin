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

import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.killbill.billing.osgi.libs.killbill.OSGIKillbillAPI;
import org.killbill.billing.plugin.api.notification.PluginTenantConfigurableConfigurationHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

/**
 * Per-tenant configuration handler. Owns its own YAML-deserialized cache,
 * bypassing the parent's Properties path so the tenant config body is parsed
 * as YAML rather than {@code key=value}.
 *
 * <p>Upload tenant config via:
 * <pre>{@code
 * curl -X POST -u admin:password \
 *      -H "Content-Type: text/plain" \
 *      -H "X-Killbill-ApiKey: bob" -H "X-Killbill-ApiSecret: lazar" \
 *      -H "X-Killbill-CreatedBy: setup" \
 *      --data-binary @prism-config.yaml \
 *      http://127.0.0.1:8080/1.0/kb/tenants/uploadPluginConfig/prism-plugin
 * }</pre>
 */
public class PrismConfigurationHandler
        extends PluginTenantConfigurableConfigurationHandler<PrismConfig> {

    private static final Logger logger = LoggerFactory.getLogger(PrismConfigurationHandler.class);

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private final ConcurrentMap<UUID, PrismConfig> cache = new ConcurrentHashMap<>();
    private final AtomicReference<PrismConfig> defaultConfig = new AtomicReference<>(new PrismConfig());

    /** Notified with the tenant id whenever its config is (re)loaded, so dependents
     *  (e.g. the cached SDK clients in {@link PrismClientFactory}) can drop stale state. */
    private final List<Consumer<UUID>> invalidationListeners = new CopyOnWriteArrayList<>();

    public PrismConfigurationHandler(final String pluginName, final OSGIKillbillAPI osgiKillbillAPI) {
        super(pluginName, osgiKillbillAPI);
    }

    /** Registers a callback fired on every tenant config (re)load. */
    public void addInvalidationListener(final Consumer<UUID> listener) {
        if (listener != null) {
            invalidationListeners.add(listener);
        }
    }

    @Override
    protected void configure(final UUID kbTenantId) {
        if (kbTenantId == null) {
            return;
        }
        final String raw = getTenantConfigurationAsString(kbTenantId);
        if (raw == null) {
            cache.remove(kbTenantId);
        } else {
            cache.put(kbTenantId, parse(raw, kbTenantId));
        }
        // A config change (including key rotation) must drop anything derived
        // from the old config — notably PrismClientFactory's cached clients.
        for (final Consumer<UUID> listener : invalidationListeners) {
            listener.accept(kbTenantId);
        }
    }

    /**
     * Unused: {@link #configure(UUID)} is overridden to parse YAML directly.
     * This stub exists only because the parent class declares it abstract.
     */
    @Override
    protected PrismConfig createConfigurable(final Properties properties) {
        return defaultConfig.get();
    }

    @Override
    public PrismConfig getConfigurable(final UUID kbTenantId) {
        if (kbTenantId == null) {
            return defaultConfig.get();
        }
        final PrismConfig cached = cache.get(kbTenantId);
        if (cached != null) {
            return cached;
        }
        configure(kbTenantId);
        return cache.getOrDefault(kbTenantId, defaultConfig.get());
    }

    @Override
    public void setDefaultConfigurable(final PrismConfig def) {
        defaultConfig.set(def == null ? new PrismConfig() : def);
    }

    private PrismConfig parse(final String raw, final UUID kbTenantId) {
        try {
            final PrismConfig parsed = YAML.readValue(raw, PrismConfig.class);
            return parsed == null ? new PrismConfig() : parsed;
        } catch (final Exception e) {
            logger.warn("Failed to parse Prism YAML config for tenant {} — falling back to default", kbTenantId, e);
            return defaultConfig.get();
        }
    }
}
