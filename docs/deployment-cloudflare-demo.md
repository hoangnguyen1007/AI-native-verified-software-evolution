# Hướng Dẫn Deploy Demo Evo Workbench Qua Cloudflare Tunnel (Self-Hosted)

Tài liệu này hướng dẫn chạy **Evo Workbench** an toàn trên máy cá nhân (`127.0.0.1`) và mở link HTTPS công khai qua **Cloudflare Tunnel** để gửi cho giảng viên/người đánh giá trải nghiệm mà **không cần mở port router**, **không gắn cứng GitHub token cá nhân**, và **cách ly hoàn toàn hệ thống tệp local** (`--online`).

---

## 1. Cách Nhanh Nhất (Quick Tunnel — Có Link HTTPS Sau 10 Giây)

Phù hợp để gửi link demo trực tiếp ngay khi thuyết trình hoặc gửi thầy trải nghiệm trong vài giờ (không cần mua domain hay cấu hình DNS):

1. Cài `cloudflared` (chỉ cần làm 1 lần):
   ```powershell
   winget install --id Cloudflare.cloudflared -e
   ```
2. Đảm bảo đã có `backend\target\evo-workbench.jar` (nếu vừa sửa code thì build lại):
   ```powershell
   .\mvnw.cmd -o -B -ntp -pl .,analyzer,analyzer-maven,analyzer-filesystem,analyzer-execution,analyzer-javaparser,analyzer-treesitter,backend -DskipTests package
   ```
3. Khởi chạy demo:
   ```powershell
   .\scripts\demo-cloudflare.ps1
   ```
   - Script sẽ tự bật `evo-workbench.jar --online` trên `127.0.0.1:8080`, kiểm tra rò rỉ token cá nhân (`authenticated == false`), mở Cloudflare Tunnel, kiểm tra bảo mật `403 FORBIDDEN_ORIGIN`, và in ra link `https://xxxx.trycloudflare.com` để gửi cho thầy.
   - Nhấn `Ctrl+C` trong cửa sổ terminal khi kết thúc buổi demo để tắt gọn cả Evo lẫn Cloudflare Tunnel.

> **Lưu ý khi dùng Quick Tunnel:** Giữ cửa sổ PowerShell mở và tắt chế độ tự Sleep của Windows trong thời gian thầy trải nghiệm (`Settings -> Power -> Sleep: Never` khi cắm sạc).

---

## 2. Cách Chuyên Nghiệp Với Link Cố Định (Cloudflare Named Tunnel + Domain Riêng)

Nếu muốn link đẹp, cố định (ví dụ `https://evo.yourdomain.com`) và bật được đăng nhập **Continue with GitHub** cho mọi người dùng:

1. Trong **Cloudflare Zero Trust -> Networks -> Tunnels -> Create a tunnel (Cloudflare)**:
   - Copy **Tunnel Token**.
   - Thêm **Public Hostname**: `evo.yourdomain.com` -> Service Type: `HTTP`, URL: `127.0.0.1:8080` (hoặc `evo-web:8080` nếu chạy bằng Docker).
2. *(Tùy chọn — bảo vệ riêng tư)* Trong **Cloudflare Zero Trust -> Access -> Applications**:
   - Tạo rule bảo vệ `evo.yourdomain.com` với **Allow email** chỉ gồm email của bạn và thầy (thầy đăng nhập qua mã OTP gửi về email, không cần tạo mật khẩu).
3. *(Tùy chọn — bật nút Continue with GitHub cho repo private)* Tạo một GitHub OAuth App tại `https://github.com/settings/developers` với:
   - **Homepage URL**: `https://evo.yourdomain.com`
   - **Authorization callback URL**: `https://evo.yourdomain.com/api/v1/auth/github/callback`
4. Tạo file `.env.demo.local` (file `.env.*.local` đã được `.gitignore` bảo vệ) từ [.env.example](../.env.example):
   ```env
   EVO_PORT=8080
   EVO_PUBLIC_BASE_URL=https://evo.yourdomain.com
   CLOUDFLARE_TUNNEL_TOKEN=<token-tu-cloudflare-dashboard>
   # Tùy chọn nếu muốn bật Continue with GitHub:
   GITHUB_CLIENT_ID=
   GITHUB_CLIENT_SECRET=
   ```
5. Chạy:
   ```powershell
   .\scripts\demo-cloudflare.ps1 -EnvFile .\.env.demo.local
   ```

---

## 3. Chạy Bằng Docker Compose (Tùy Chọn Nếu Đã Bật Docker Desktop)

```powershell
docker compose --env-file .\.env.demo.local --profile cloudflare up -d --build
```

Kiểm tra trạng thái:
```powershell
docker compose ps
```

Dừng lại khi demo xong:
```powershell
docker compose --profile cloudflare down
```

---

## 4. Checklist Trước Khi Gửi Link Cho Thầy

- **Repo mẫu gợi ý cho thầy thử ngay (public, không cần đăng nhập GitHub):**
  - `spring-projects/spring-petclinic`
  - `https://github.com/iluwatar/java-design-patterns`
- **Kiểm tra an toàn mặc định của launcher:**
  - `--online` chặn mọi đường dẫn local (`/etc`, `C:\...`) với HTTP `403 LOCAL_CHECKOUT_DISABLED_IN_ONLINE_MODE`.
  - `EVO_GITHUB_ALLOW_HOST_TOKEN=false` đảm bảo token `gh` trên máy bạn không bao giờ gắn vào web demo.
  - `EVO_TRUST_PROXY_HEADERS=true` giữ kiểm tra `Origin` chặt chẽ qua Cloudflare (`403 FORBIDDEN_ORIGIN` nếu gọi từ domain lạ).
  - Nếu muốn dọn sạch lịch sử chạy thử trước khi gửi link cho thầy, chạy thêm cờ `-ResetState`:
    ```powershell
    .\scripts\demo-cloudflare.ps1 -ResetState
    ```

---

## 5. Xử lý lỗi `429: [10000] Tunnelstore request failed` (Quick Tunnel bị giới hạn)

Quick Tunnel (`*.trycloudflare.com`) không cần tài khoản nên Cloudflare giới hạn số lần cấp tunnel theo **IP public**. Nếu bạn đang dùng Wi-Fi trường/cơ quan, VPN, hoặc mạng nhà dùng chung IP (CGNAT), bạn có thể gặp lỗi `status 429: [10000] Tunnelstore request failed`:

1. **Đổi sang mạng khác (nhanh nhất khi cần demo gấp):** Tắt VPN hoặc phát Wi-Fi 4G/5G từ điện thoại rồi chạy lại `.\scripts\demo-cloudflare.ps1` (IP public mới sẽ cấp tunnel ngay).
2. **Đợi 5–15 phút** rồi chạy lại nếu vừa tạo/tắt tunnel nhiều lần liên tiếp.
3. **Dùng Named Tunnel (khuyến nghị ổn định tuyệt đối):** Làm theo **Mục 2** ở trên với `CLOUDFLARE_TUNNEL_TOKEN` — Named Tunnel xác thực bằng tài khoản Cloudflare của bạn nên **không bị giới hạn 429**.
