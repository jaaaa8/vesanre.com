package com.vesanrebackend.controller.payment;

import com.vesanrebackend.BookingApiTestSupport;
import com.vesanrebackend.service.payment.SePayTopUpGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loại test: integration HTTP thật + PostgreSQL (kế thừa BookingApiTestSupport), cổng SEPAY bật, FAKE tắt.
 * API: POST /api/wallet/top-ups, POST /api/payment/webhooks/SEPAY (body thô, ký HMAC có timestamp).
 */
@TestPropertySource(properties = {"app.payment.sepay.enabled=true", "app.payment.sepay.secret=test-sepay",
        "app.payment.sepay.bank=TPB", "app.payment.sepay.account=0123456789", "app.payment.fake.enabled=false"})
class SePayWebhookIntegrationTest extends BookingApiTestSupport {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private SePayTopUpGateway gateway;

    private Map<String, Object> createTopUp(Customer c, long coins) {
        ResponseEntity<Map> r = post(client(), "/api/wallet/top-ups", Map.of("coins", coins), c.token());
        assertThat(r.getStatusCode().value()).isEqualTo(201);
        return r.getBody();
    }

    private Map<String, Object> body(Map<String, Object> top) {
        String code = (String) top.get("transferCode");
        Map<String, Object> b = new HashMap<>();
        b.put("id", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE));
        b.put("gateway", "TPBank");
        b.put("transactionDate", "2026-11-27 10:00:00");
        b.put("accountNumber", "0123456789");
        b.put("transferType", "in");
        b.put("code", code);
        b.put("content", code + " nap coin");
        b.put("transferAmount", ((Number) top.get("coins")).longValue() * 1000);
        b.put("referenceCode", "FT" + UUID.randomUUID().toString().substring(0, 8));
        return b;
    }

    private ResponseEntity<String> sepay(Map<String, Object> body, long timestamp, String signature) {
        byte[] bytes = JSON.writeValueAsBytes(body);
        String sig = signature != null ? signature : gateway.sign(timestamp, bytes);
        return client().post().uri("/api/payment/webhooks/SEPAY").contentType(MediaType.APPLICATION_JSON)
                .headers(h -> {
                    h.add("X-SePay-Timestamp", String.valueOf(timestamp));
                    h.add("X-SePay-Signature", sig);
                })
                .body(bytes).retrieve().toEntity(String.class);
    }

    private ResponseEntity<String> sepay(Map<String, Object> body) {
        return sepay(body, testClock.instant().getEpochSecond(), null);
    }

    private void assertSuccess(ResponseEntity<String> r) {
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(JSON.readTree(r.getBody()).path("success").asBoolean()).isTrue();
    }

    private String status(Customer c, Map<String, Object> top) {
        return (String) get(client(), "/api/wallet/top-ups/" + top.get("id"), c.token()).getBody().get("status");
    }

    private long eventCount(Object id) {
        return jdbc.queryForObject("SELECT count(*) FROM sporthub.payment_webhook_events WHERE provider_code = 'SEPAY' "
                + "AND provider_event_id = ?", Long.class, String.valueOf(id));
    }

    // Kiểm tra: SEPAY bật -> lệnh mới dùng SEPAY, paymentUrl là ảnh VietQR có nội dung = transferCode.
    @Test
    void createUsesSepay() {
        Map<String, Object> top = createTopUp(customer(), 100);
        assertThat(top.get("provider")).isEqualTo("SEPAY");
        assertThat((String) top.get("paymentUrl")).startsWith("https://vietqr.app/img?")
                .contains("des=" + top.get("transferCode"));
    }

    // Kiểm tra: webhook ký đúng -> 200 {"success":true}, PAID, ví +100 khớp ledger.
    @Test
    void validWebhookCredits() {
        Customer c = customer();
        Map<String, Object> top = createTopUp(c, 100);
        assertSuccess(sepay(body(top)));
        assertThat(status(c, top)).isEqualTo("PAID");
        assertThat(balance(c.userId())).isEqualTo(100).isEqualTo(ledgerSum(c.userId()));
    }

    // Kiểm tra (Review Focus): SePay gửi lại cùng id -> cả hai 200, chỉ cộng một lần.
    @Test
    void duplicateIdCreditsOnce() {
        Customer c = customer();
        Map<String, Object> top = createTopUp(c, 100);
        Map<String, Object> b = body(top);
        assertSuccess(sepay(b));
        assertSuccess(sepay(b));
        assertThat(balance(c.userId())).isEqualTo(100).isEqualTo(ledgerSum(c.userId()));
        assertThat(eventCount(b.get("id"))).isEqualTo(1);
    }

    // Kiểm tra (Review Focus): thiếu referenceCode -> vẫn PAID, provider_transaction_id = "sepay-<id>".
    @Test
    void missingReferenceCodeStillCredits() {
        Customer c = customer();
        Map<String, Object> top = createTopUp(c, 100);
        Map<String, Object> b = body(top);
        b.remove("referenceCode");
        assertSuccess(sepay(b));
        assertThat(status(c, top)).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT provider_transaction_id FROM sporthub.coin_top_ups WHERE id = ?::uuid",
                String.class, top.get("id"))).isEqualTo("sepay-" + b.get("id"));
    }

    // Kiểm tra (Review Focus): tiền vào không có mã VSR... -> 200, IGNORED, không cộng coin.
    @Test
    void noCodeIgnored() {
        Customer c = customer();
        Map<String, Object> top = createTopUp(c, 100);
        Map<String, Object> b = body(top);
        b.put("code", null);
        b.put("content", "chuyen tien an trua");
        assertSuccess(sepay(b));
        assertThat(balance(c.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM sporthub.payment_webhook_events WHERE provider_code = 'SEPAY' "
                + "AND provider_event_id = ?", String.class, String.valueOf(b.get("id")))).isEqualTo("IGNORED");
    }

    // Kiểm tra (Review Focus): tiền ra có mã đúng -> 200, không cộng, lệnh vẫn PENDING.
    @Test
    void outgoingTransferIgnored() {
        Customer c = customer();
        Map<String, Object> top = createTopUp(c, 100);
        Map<String, Object> b = body(top);
        b.put("transferType", "out");
        assertSuccess(sepay(b));
        assertThat(balance(c.userId())).isZero();
        assertThat(status(c, top)).isEqualTo("PENDING");
    }

    // Kiểm tra: sai chữ ký -> 401, không ghi event.
    @Test
    void badSignature401() {
        Customer c = customer();
        Map<String, Object> b = body(createTopUp(c, 100));
        ResponseEntity<String> r = sepay(b, testClock.instant().getEpochSecond(), "sha256=" + "0".repeat(64));
        assertThat(r.getStatusCode().value()).isEqualTo(401);
        assertThat(eventCount(b.get("id"))).isZero();
        assertThat(balance(c.userId())).isZero();
    }

    // Kiểm tra: timestamp lệch 301s (dù ký đúng) -> 401.
    @Test
    void staleTimestamp401() {
        Customer c = customer();
        Map<String, Object> b = body(createTopUp(c, 100));
        ResponseEntity<String> r = sepay(b, testClock.instant().getEpochSecond() - 301, null);
        assertThat(r.getStatusCode().value()).isEqualTo(401);
        assertThat(balance(c.userId())).isZero();
    }
}
