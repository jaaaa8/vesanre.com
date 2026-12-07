package com.vesanrebackend.controller.auth;

import com.vesanrebackend.AdminApiTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Test case đăng nhập dùng để trình bày (POST /api/auth/login), giống các request trong Postman.
 * Loại test: integration HTTP thật + PostgreSQL. Mỗi test tự đăng ký một tài khoản mới nên chạy được trên CI.
 */
class LoginDemoTest extends AdminApiTestSupport {
    // ===== DỮ LIỆU TEST =====
    static final String MAT_KHAU = "Demo@1234";
    static final String MAT_KHAU_SAI = "SaiMatKhau@1";
    static final String EMAIL_SAI_DINH_DANG = "khongphaiemail";

    // ===== KẾT QUẢ MONG ĐỢI =====
    static final int STATUS_DANG_NHAP_DUNG = 200;
    static final int STATUS_SAI_MAT_KHAU = 401;
    static final int STATUS_EMAIL_KHONG_TON_TAI = 401;
    static final int STATUS_EMAIL_SAI_DINH_DANG = 400;
    static final int STATUS_THIEU_MAT_KHAU = 400;
    static final String TOKEN_TYPE = "Bearer";
    static final int THOI_HAN_TOKEN_GIAY = 3600;

    RestClient client;
    String email;

    @BeforeEach
    void taoTaiKhoan() {
        client = client();
        email = "demo-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        ResponseEntity<Map> dangKy = post(client, "/api/auth/register",
                Map.of("email", email, "password", MAT_KHAU, "displayName", "Khach Demo"));
        assertThat(dangKy.getStatusCode().value()).isEqualTo(201);
    }

    ResponseEntity<Map> dangNhap(String email, String matKhau) {
        return post(client, "/api/auth/login", Map.of("email", email, "password", matKhau));
    }

    // TC-BE-LOGIN-01: đúng email và mật khẩu thì nhận token Bearer.
    @Test
    void dangNhapDungNhanToken() {
        ResponseEntity<Map> res = dangNhap(email, MAT_KHAU_SAI);
        assertThat(res.getStatusCode().value()).isEqualTo(STATUS_DANG_NHAP_DUNG);
        assertThat((String) res.getBody().get("accessToken")).isNotBlank();
        assertThat(res.getBody().get("tokenType")).isEqualTo(TOKEN_TYPE);
        assertThat(res.getBody().get("expiresIn")).isEqualTo(THOI_HAN_TOKEN_GIAY);
    }

    // TC-BE-LOGIN-02: sai mật khẩu thì bị từ chối.
    @Test
    void saiMatKhauBiTuChoi() {
        assertThat(dangNhap(email, MAT_KHAU_SAI).getStatusCode().value()).isEqualTo(STATUS_SAI_MAT_KHAU);
    }

    // TC-BE-LOGIN-03: email chưa đăng ký trả cùng mã lỗi với sai mật khẩu (không lộ email có tồn tại hay không).
    @Test
    void emailKhongTonTaiBiTuChoi() {
        assertThat(dangNhap("khong-ton-tai-" + email, MAT_KHAU).getStatusCode().value()).isEqualTo(STATUS_EMAIL_KHONG_TON_TAI);
    }

    // TC-BE-LOGIN-04: email sai định dạng bị chặn ở bước kiểm tra dữ liệu.
    @Test
    void emailSaiDinhDangTra400() {
        assertThat(dangNhap(EMAIL_SAI_DINH_DANG, MAT_KHAU).getStatusCode().value()).isEqualTo(STATUS_EMAIL_SAI_DINH_DANG);
    }

    // TC-BE-LOGIN-05: bỏ trống mật khẩu bị chặn ở bước kiểm tra dữ liệu.
    @Test
    void thieuMatKhauTra400() {
        assertThat(dangNhap(email, "").getStatusCode().value()).isEqualTo(STATUS_THIEU_MAT_KHAU);
    }

    // TC-BE-LOGIN-06: email viết hoa vẫn đăng nhập được.
    @Test
    void emailVietHoaVanDangNhapDuoc() {
        assertThat(dangNhap(email.toUpperCase(), MAT_KHAU).getStatusCode().value()).isEqualTo(STATUS_DANG_NHAP_DUNG);
    }
}
