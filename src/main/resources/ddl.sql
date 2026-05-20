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

/*! SET default_storage_engine=INNODB */;

-- ---------------------------------------------------------------------------
-- prism_payment_methods
-- Maps a Kill Bill payment method onto a Prism connector and the
-- connector-specific identifiers needed for follow-up calls.
-- ---------------------------------------------------------------------------
-- NOTE: idempotent (create-if-not-exists, indexes inline). Never `drop` here —
-- re-applying this DDL must not destroy stored payment-method mappings.
create table if not exists prism_payment_methods (
  record_id serial
, kb_account_id char(36) not null
, kb_payment_method_id char(36) not null
, connector varchar(64) not null
, connector_customer_id varchar(255) default null
, connector_token varchar(255) default null
, is_default smallint not null default 0
, is_deleted smallint not null default 0
, additional_data longtext default null
, created_date datetime not null
, updated_date datetime not null
, kb_tenant_id char(36) not null
, primary key(record_id)
, unique index prism_payment_methods_kb_payment_method_id (kb_payment_method_id)
, index prism_payment_methods_kb_account_id (kb_account_id)
, index prism_payment_methods_connector (connector)
) /*! CHARACTER SET utf8 COLLATE utf8_bin */;

-- ---------------------------------------------------------------------------
-- prism_responses
-- One row per Prism API response (authorize/capture/purchase/void/refund/get).
-- Indexed by kb_payment_id and kb_payment_transaction_id for the
-- getPaymentInfo path; by connector_transaction_id for webhook correlation.
-- raw_response holds the full Prism response payload as JSON for debugging.
-- ---------------------------------------------------------------------------
create table if not exists prism_responses (
  record_id serial
, kb_account_id char(36) not null
, kb_payment_id char(36) not null
, kb_payment_transaction_id char(36) not null
, kb_payment_method_id char(36) default null
, connector varchar(64) not null
, transaction_type varchar(32) not null
, transaction_status varchar(32) not null
, amount numeric(15,9) default null
, currency char(3) default null
, connector_transaction_id varchar(255) default null
, connector_response_status varchar(64) default null
, connector_error_code varchar(255) default null
, connector_error_message text default null
, raw_response longtext default null
, created_date datetime not null
, updated_date datetime not null
, kb_tenant_id char(36) not null
, primary key(record_id)
  -- One gateway call per KB transaction id. Backstops the application-level
  -- idempotency guard so a re-driven operation can't double-insert (or
  -- double-charge) for the same transaction.
, unique index prism_responses_kb_payment_transaction_id (kb_payment_transaction_id)
, index prism_responses_kb_payment_id (kb_payment_id)
, index prism_responses_connector_transaction_id (connector_transaction_id)
, index prism_responses_connector (connector)
) /*! CHARACTER SET utf8 COLLATE utf8_bin */;

-- ---------------------------------------------------------------------------
-- prism_webhooks
-- Idempotency-keyed log of inbound webhook events from any connector.
-- The (connector, event_id) unique index dedupes redelivered webhooks.
-- kb_* and tenant columns are nullable because they may be unknown at
-- receive time (we insert the row before correlation completes).
-- ---------------------------------------------------------------------------
create table if not exists prism_webhooks (
  record_id serial
, kb_account_id char(36) default null
, kb_payment_id char(36) default null
, kb_payment_transaction_id char(36) default null
, connector varchar(64) not null
, event_id varchar(255) not null
, event_type varchar(128) default null
, payload longtext not null
, processed smallint not null default 0
, processing_error text default null
, created_date datetime not null
, updated_date datetime not null
, kb_tenant_id char(36) default null
, primary key(record_id)
, unique index prism_webhooks_connector_event_id (connector, event_id)
, index prism_webhooks_kb_payment_id (kb_payment_id)
, index prism_webhooks_processed (processed)
) /*! CHARACTER SET utf8 COLLATE utf8_bin */;
