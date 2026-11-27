package com.vesanrebackend.service.payment;

import com.vesanrebackend.entity.coin.CoinTopUp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real bank transfers via SePay: VietQR image link, HMAC-signed balance-change webhooks.
 * First in the gateway list, so new top-ups use it while it is enabled.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "app.payment.sepay.enabled", havingValue = "true")
public class SePayTopUpGateway implements TopUpGateway {
    private static final Pattern CODE = Pattern.compile("^VSR[A-Z0-9]{8}$");
    private static final Pattern CODE_IN_CONTENT = Pattern.compile("VSR[A-Z0-9]{8}");
    private static final String PREFIX = "sha256=";
    private static final long MAX_SKEW_SECONDS = 300;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final String secret;
    private final String bank;
    private final String account;
    private final ObjectMapper json;
    private final Clock clock;

    public SePayTopUpGateway(@Value("${app.payment.sepay.secret:}") String secret,
                             @Value("${app.payment.sepay.bank:}") String bank,
                             @Value("${app.payment.sepay.account:}") String account,
                             ObjectMapper json, Clock clock) {
        for (String v : new String[]{secret, bank, account}) {
            if (v.isBlank() || v.contains("replace-with")) {
                throw new IllegalStateException(
                        "app.payment.sepay.secret, bank and account must be set when SePay is enabled");
            }
        }
        this.secret = secret;
        this.bank = bank;
        this.account = account;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public String code() {
        return "SEPAY";
    }

    @Override
    public String paymentUrl(CoinTopUp t) {
        return UriComponentsBuilder.fromUriString("https://vietqr.app/img")
                .queryParam("acc", account)
                .queryParam("bank", bank)
                .queryParam("amount", t.getAmountVnd().longValueExact())
                .queryParam("des", t.getTransferCode())
                .queryParam("template", "compact")
                .encode().toUriString();
    }

    /** "sha256=" + lowercase hex HMAC-SHA256 of "{timestamp}.{body}". */
    public String sign(long timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean verify(byte[] rawBody, HttpHeaders headers) {
        String tsHeader = headers.getFirst("X-SePay-Timestamp");
        String signature = headers.getFirst("X-SePay-Signature");
        if (tsHeader == null || signature == null || !signature.startsWith(PREFIX)) {
            return false;
        }
        try {
            long ts = Long.parseLong(tsHeader.trim());
            long now = clock.instant().getEpochSecond();
            if (ts < now - MAX_SKEW_SECONDS || ts > now + MAX_SKEW_SECONDS) {
                return false;
            }
            byte[] given = HexFormat.of().parseHex(signature.substring(PREFIX.length()));
            byte[] expected = HexFormat.of().parseHex(sign(ts, rawBody).substring(PREFIX.length()));
            return MessageDigest.isEqual(given, expected);
        } catch (IllegalArgumentException e) { // also NumberFormatException
            return false;
        }
    }

    @Override
    public GatewayPayment parse(byte[] rawBody) {
        JsonNode n;
        try {
            n = json.readTree(rawBody);
        } catch (JacksonException e) {
            throw bad();
        }
        JsonNode idNode = n.path("id");
        String id;
        if (idNode.isIntegralNumber() || (idNode.isString() && !idNode.asString().isBlank())) {
            id = idNode.asString();
        } else {
            throw bad();
        }
        JsonNode amount = n.path("transferAmount");
        if (!amount.isIntegralNumber()) {
            throw bad();
        }
        String reference = string(n, "referenceCode");
        String transactionId = reference != null ? reference : "sepay-" + id;
        return new GatewayPayment(id, transactionId, transferCode(n), amount.asLong(), paidAt(n));
    }

    // Null means "not a top-up for us": receive() marks the event IGNORED.
    private static String transferCode(JsonNode n) {
        if (!"in".equals(string(n, "transferType"))) {
            return null;
        }
        String code = string(n, "code");
        if (code != null && CODE.matcher(code).matches()) {
            return code;
        }
        String content = string(n, "content");
        if (content == null) {
            return null;
        }
        Matcher m = CODE_IN_CONTENT.matcher(content.toUpperCase(Locale.ROOT));
        return m.find() ? m.group() : null;
    }

    // Informational only: receive() stamps paidAt with server time.
    private Instant paidAt(JsonNode n) {
        String date = string(n, "transactionDate");
        if (date != null) {
            try {
                return LocalDateTime.parse(date, DATE).atZone(VN).toInstant();
            } catch (DateTimeParseException ignored) {
                // fall through
            }
        }
        return clock.instant();
    }

    private static String string(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isString() && !v.asString().isBlank() ? v.asString() : null;
    }

    private static ResponseStatusException bad() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid payment payload");
    }
}
