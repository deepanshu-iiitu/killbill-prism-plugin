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

/**
 * Java 11–compatible hex encode/decode helper. Drop-in for the subset of
 * {@code java.util.HexFormat} (Java 17+) we use: lowercase hex format,
 * leniently parsing either case.
 */
final class HexCodec {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HexCodec() {
    }

    static String toHex(final byte[] bytes) {
        final char[] out = new char[bytes.length * 2];
        for (int i = 0, j = 0; i < bytes.length; i++) {
            final int v = bytes[i] & 0xFF;
            out[j++] = HEX[v >>> 4];
            out[j++] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    static byte[] fromHex(final String s) {
        final int len = s.length();
        if ((len & 1) != 0) {
            throw new IllegalArgumentException("odd-length hex string");
        }
        final byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            final int hi = Character.digit(s.charAt(i), 16);
            final int lo = Character.digit(s.charAt(i + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("non-hex character at " + i);
            }
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
