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

import javax.inject.Inject;
import javax.inject.Singleton;

import org.jooby.MediaType;
import org.jooby.Result;
import org.jooby.Results;
import org.jooby.mvc.GET;
import org.jooby.mvc.Path;

/**
 * Jooby servlet for {@code GET /plugins/prism-plugin/healthcheck}.
 * Returns {@code {"status":"ok"}}. The {@link PrismHealthcheck} OSGi service
 * registered alongside is the one other Kill Bill components ping for the
 * cross-plugin health view.
 */
@Singleton
@Path("/healthcheck")
public class PrismHealthcheckServlet {

    @Inject
    public PrismHealthcheckServlet() {
    }

    @GET
    public Result check() {
        return Results.json("{\"status\":\"ok\"}").type(MediaType.json);
    }
}
