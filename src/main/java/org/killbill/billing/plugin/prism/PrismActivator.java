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

import java.util.Hashtable;

import javax.servlet.Servlet;
import javax.servlet.http.HttpServlet;

import org.killbill.billing.osgi.api.Healthcheck;
import org.killbill.billing.osgi.api.OSGIPluginProperties;
import org.killbill.billing.osgi.libs.killbill.KillbillActivatorBase;
import org.killbill.billing.payment.plugin.api.PaymentPluginApi;
import org.killbill.billing.plugin.api.notification.PluginConfigurationEventHandler;
import org.killbill.billing.plugin.core.resources.jooby.PluginApp;
import org.killbill.billing.plugin.core.resources.jooby.PluginAppBuilder;
import org.killbill.billing.plugin.prism.dao.PrismDao;
import org.killbill.billing.plugin.prism.servlet.PrismHealthcheck;
import org.killbill.billing.plugin.prism.servlet.PrismHealthcheckServlet;
import org.killbill.billing.plugin.prism.servlet.PrismWebhookServlet;
import org.osgi.framework.BundleContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PrismActivator extends KillbillActivatorBase {

    private static final Logger logger = LoggerFactory.getLogger(PrismActivator.class);

    public static final String PLUGIN_NAME = "prism-plugin";

    private PrismConfigurationHandler configurationHandler;
    private PrismClientFactory clientFactory;

    @Override
    public void start(final BundleContext context) throws Exception {
        super.start(context);
        logger.info("Starting plugin {}", PLUGIN_NAME);

        if (!PrismClientFactory.isSdkAvailable(getClass().getClassLoader())) {
            // Deliberately do NOT throw — a thrown start() crashes the whole
            // Kill Bill plugin loader and prevents other plugins from registering.
            // The plugin stays loaded but does not register a PaymentPluginApi,
            // so Kill Bill simply won't route payments to it.
            logger.error(
                    "Hyperswitch Prism SDK class {} is not on the bundle classpath. "
                            + "Skipping registration of the {} PaymentPluginApi service. "
                            + "Unblock by following the steps in DESIGN.md §SDK-binding.",
                    PrismClientFactory.SDK_PROBE_FQN, PLUGIN_NAME);
            return;
        }

        configurationHandler = new PrismConfigurationHandler(PLUGIN_NAME, killbillAPI);
        clientFactory = new PrismClientFactory(configurationHandler);
        // Drop cached SDK clients for a tenant whenever its config reloads, so a
        // re-uploaded config (e.g. rotated connector API key) takes effect
        // without a Kill Bill restart.
        configurationHandler.addInvalidationListener(clientFactory::invalidate);
        final PrismDao dao = new PrismDao(dataSource.getDataSource());

        final PaymentPluginApi paymentPluginApi = new PrismPaymentPluginApi(
                configurationHandler,
                clientFactory,
                dao,
                killbillAPI,
                configProperties,
                clock.getClock());
        registerPaymentPluginApi(context, paymentPluginApi);

        // OSGi-exposed Healthcheck (other plugins / KB core can ping this).
        final Healthcheck healthcheck = new PrismHealthcheck();
        registerHealthcheck(context, healthcheck);

        // Jooby HTTP routes under /plugins/prism-plugin/*.
        final PluginApp pluginApp = new PluginAppBuilder(
                        PLUGIN_NAME, killbillAPI, dataSource, super.clock, configProperties)
                .withRouteClass(PrismHealthcheckServlet.class)
                .withRouteClass(PrismWebhookServlet.class)
                // Anything @Inject-ed by the route classes must be registered here.
                .withService(configurationHandler)
                .withService(clientFactory)
                .withService(dao)
                .withService(killbillAPI)
                .withService(clock)
                .withService(healthcheck)
                .build();
        final HttpServlet httpServlet = PluginApp.createServlet(pluginApp);
        registerServlet(context, httpServlet);

        registerHandlers();
    }

    private void registerHandlers() {
        final PluginConfigurationEventHandler configHandler =
                new PluginConfigurationEventHandler(configurationHandler);
        dispatcher.registerEventHandlers(configHandler);
    }

    private void registerPaymentPluginApi(final BundleContext context, final PaymentPluginApi api) {
        final Hashtable<String, String> props = new Hashtable<>();
        props.put(OSGIPluginProperties.PLUGIN_NAME_PROP, PLUGIN_NAME);
        registrar.registerService(context, PaymentPluginApi.class, api, props);
    }

    private void registerHealthcheck(final BundleContext context, final Healthcheck healthcheck) {
        final Hashtable<String, String> props = new Hashtable<>();
        props.put(OSGIPluginProperties.PLUGIN_NAME_PROP, PLUGIN_NAME);
        registrar.registerService(context, Healthcheck.class, healthcheck, props);
    }

    private void registerServlet(final BundleContext context, final Servlet servlet) {
        final Hashtable<String, String> props = new Hashtable<>();
        props.put(OSGIPluginProperties.PLUGIN_NAME_PROP, PLUGIN_NAME);
        registrar.registerService(context, Servlet.class, servlet, props);
    }
}
