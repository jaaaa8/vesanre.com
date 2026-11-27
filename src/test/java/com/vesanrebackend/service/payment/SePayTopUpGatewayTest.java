package com.vesanrebackend.service.payment;

import com.vesanrebackend.entity.coin.CoinTopUp;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Loại test: unit thuần (không Spring) cho SePayTopUpGateway: chữ ký HMAC có timestamp, parse webhook, paymentUrl. */
class SePayTopUpGatewayTest {
    private static final Instant NOW = Instant.parse("2026-11-27T03:00:00Z");
    private static final long TS = 1795748400L;
    private static final String BODY = "{\"id\":92704,\"gateway\":\"TPBank\",\"transactionDate\":\"2026-11-27 10:00:00\","
            + "\"accountNumber\":\"0123456789\",\"code\":\"VSRABCD1234\",\"content\":\"VSRABCD1234 nap coin\","
            + "\"transferType\":\"in\",\"transferAmount\":100000,\"referenceCode\":\"FT123\"}";

    private final SePayTopUpGateway gw = gateway("s3cret", "TPB", "0123456789");
    private final byte[] body = BODY.getBytes(StandardCharsets.UTF_8);

    private static SePayTopUpGateway gateway(String secret, String bank, String account) {
        return new SePayTopUpGateway(secret, bank, account, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static HttpHeaders headers(Object ts, String signature) {
        HttpHeaders h = new HttpHeaders();
        if (ts != null) {
            h.add("X-SePay-Timestamp", String.valueOf(ts));
        }
        if (signature != null) {
            h.add("X-SePay-Signature", signature);
        }
        return h;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void signThenVerify() {
        assertThat(TS).isEqualTo(NOW.getEpochSecond());
        assertThat(gw.verify(body, headers(TS, gw.sign(TS, body)))).isTrue();
    }

    @Test
    void uppercaseHexAccepted() {
        String hex = gw.sign(TS, body).substring("sha256=".length());
        assertThat(gw.verify(body, headers(TS, "sha256=" + hex.toUpperCase()))).isTrue();
    }

    @Test
    void tamperedBodyRejected() {
        String signature = gw.sign(TS, body);
        byte[] tampered = body.clone();
        tampered[tampered.length - 3] ^= 1;
        assertThat(gw.verify(tampered, headers(TS, signature))).isFalse();
    }

    @Test
    void missingHeadersRejected() {
        assertThat(gw.verify(body, headers(null, gw.sign(TS, body)))).isFalse();
        assertThat(gw.verify(body, headers(TS, null))).isFalse();
        assertThat(gw.verify(body, new HttpHeaders())).isFalse();
    }

    @Test
    void missingPrefixRejected() {
        String hex = gw.sign(TS, body).substring("sha256=".length());
        assertThat(gw.verify(body, headers(TS, hex))).isFalse();
        assertThat(gw.verify(body, headers(TS, "sha256=zz"))).isFalse();
    }

    @Test
    void nonNumericTimestampRejected() {
        assertThat(gw.verify(body, headers("abc", gw.sign(TS, body)))).isFalse();
    }

    @Test
    void staleTimestampRejected() {
        assertThat(gw.verify(body, headers(TS - 301, gw.sign(TS - 301, body)))).isFalse();
        assertThat(gw.verify(body, headers(TS + 301, gw.sign(TS + 301, body)))).isFalse();
        assertThat(gw.verify(body, headers(TS - 300, gw.sign(TS - 300, body)))).isTrue();
    }

    @Test
    void parseRoundTrip() {
        assertThat(gw.parse(body)).isEqualTo(new GatewayPayment("92704", "FT123", "VSRABCD1234", 100000,
                Instant.parse("2026-11-27T03:00:00Z")));
    }

    @Test
    void parseFindsCodeInContentCaseInsensitive() {
        String json = BODY.replace("\"code\":\"VSRABCD1234\"", "\"code\":null")
                .replace("VSRABCD1234 nap coin", "ck vsrabcd1234 nap coin");
        assertThat(gw.parse(bytes(json)).transferCode()).isEqualTo("VSRABCD1234");
    }

    @Test
    void parseNoCodeGivesNull() {
        String json = BODY.replace("\"code\":\"VSRABCD1234\"", "\"code\":null")
                .replace("VSRABCD1234 nap coin", "chuyen tien an trua");
        assertThat(gw.parse(bytes(json)).transferCode()).isNull();
    }

    @Test
    void parseOutgoingGivesNullCode() {
        String json = BODY.replace("\"transferType\":\"in\"", "\"transferType\":\"out\"");
        assertThat(gw.parse(bytes(json)).transferCode()).isNull();
    }

    @Test
    void parseMissingReferenceCode() {
        String missing = BODY.replace(",\"referenceCode\":\"FT123\"", "");
        assertThat(gw.parse(bytes(missing)).transactionId()).isEqualTo("sepay-92704");
        String empty = BODY.replace("\"referenceCode\":\"FT123\"", "\"referenceCode\":\"\"");
        assertThat(gw.parse(bytes(empty)).transactionId()).isEqualTo("sepay-92704");
    }

    @Test
    void parseBadDateFallsBackToClock() {
        String json = BODY.replace("2026-11-27 10:00:00", "x");
        assertThat(gw.parse(bytes(json)).paidAt()).isEqualTo(NOW);
    }

    @Test
    void parseMissingIdIs400() {
        assertBadRequest(BODY.replace("\"id\":92704,", ""));
    }

    @Test
    void parseFractionalAmountIs400() {
        assertBadRequest(BODY.replace("\"transferAmount\":100000", "\"transferAmount\":100000.5"));
    }

    @Test
    void parseNotJsonIs400() {
        assertBadRequest("not json");
    }

    private void assertBadRequest(String json) {
        assertThatThrownBy(() -> gw.parse(bytes(json)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
    }

    @Test
    void paymentUrlEncodesFields() {
        CoinTopUp t = new CoinTopUp();
        t.setTransferCode("VSRABCD1234");
        t.setAmountVnd(new BigDecimal("100000.00"));
        String url = gw.paymentUrl(t);
        assertThat(url).startsWith("https://vietqr.app/img?")
                .contains("acc=0123456789", "bank=TPB", "amount=100000", "des=VSRABCD1234")
                .doesNotContain("100000.00");
    }

    @Test
    void blankOrPlaceholderConfigFailsFast() {
        for (String bad : new String[]{"", "replace-with-x"}) {
            assertThatThrownBy(() -> gateway(bad, "TPB", "0123456789")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> gateway("s3cret", bad, "0123456789")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> gateway("s3cret", "TPB", bad)).isInstanceOf(IllegalStateException.class);
        }
    }
}
