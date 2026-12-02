# ĐÁNH GIÁ HIỆU NĂNG VÀ SO SÁNH KHOA HỌC HỆ THỐNG EVO TRONG PHÂN TÍCH KIẾN TRÚC VÀ SỬA LỖI TỰ ĐỘNG

*Empirical Performance and Unbiased Scientific Comparison of Evo for Architecture Intelligence and Verified Software Evolution*

**ĐẠI HỌC QUỐC GIA TP. HỒ CHÍ MINH — TRƯỜNG ĐẠI HỌC CÔNG NGHỆ THÔNG TIN** — Báo cáo Đánh giá Thực nghiệm & So sánh Khoa học (Cập nhật Thực đo Wave F, `02/12/2026`)  
`evo` (`HEAD fff2cf8` Waves A–E + Wave F, JAR `6013A2B1...`, `JDK 21`) | Windows 11 (`i5-14400F`, `31.79 GiB`) & Docker `WSL2` | `47` tài liệu (`2000–2027`) & `17+6` repository chuẩn

> **Tóm tắt —** Báo cáo đánh giá thực nghiệm **Evo** sau 6 đợt nâng cấp (`Waves A–F`, mốc commit cục bộ `fff2cf8`, đóng băng binary JAR/Docker để đảm bảo truy xuất đơn nhất) và đối chiếu `47` công trình khoa học (`2000–2027`). Trên `17/17` ứng dụng `microSecEnD` (Docker `WSL2`), chế độ `TOPOLOGY_FAST` (`dfd-export`) đạt độ trễ trung vị `2.46 s` Cold (`CONN uF1 = 0.9163`, `17/17` khớp `SHA-256`), còn `FULL` (`strict`) đạt **`ENDP uF1 = 0.8449` (`mF1 = 0.8651`)**, vượt `RAD` (`0.7895`) và `code2DFD` (`0.6641`), trong khi `code2DFD` vẫn dẫn đầu `COMP uF1` (`0.9753`). Trên các bài toán mới, Evo đạt **`0.9600` Comp / `0.9143` Conn (`16/16` recall)** trên *Online Boutique*, phủ `15/15` thành phần `sock-shop` (`0.6522` F1) và `11/12` `robot-shop` (`0.7586` Comp / `0.8000` Conn) trên tập **Zero-Touch Blind Holdout**, trích xuất `48` endpoint *TeaStore* (`28` JAX-RS + `20` Servlet), hoàn tất *ThingsBoard* (`1.95M` LOC, `-Xmx6g`) ở `SYNTAX_FAST` (`194.51 s` Cold / `24.23 s` Warm, `0` OOM), mở rộng oracle *Spring Boot 3.4* lên **`152/415`** cấu hình (`494/494` exact, `0` False-MUST/NEVER, `COI 27.91 ms`, `5,000/5,000` `Projected #SAT`), và vượt qua ma trận sandbox cô lập **`Multi-JDK 8/11/17/21` (`4/4`)** cùng demo `FSE 2027` (`6/6`). Báo cáo cũng nêu minh bạch các điểm đối thủ dẫn đầu, `2` giới hạn kỹ thuật mới phát hiện (`queries/evidence` che metadata `jaxrs`/`servlet`, `ThingsBoard TOPOLOGY_FAST Warm` thất bại) và `4` cổng kiểm chứng ngoài chưa thực hiện (`Ubuntu 24.04 LTS` bare-metal, chiến dịch LLM trả phí, corpus `Micans`/`MeCheck`, và `U5.3`).

**Từ khóa:** Evo, Projected #SAT (d-DNNF), Architecture Recovery (strict vs dfd-export), SYNTAX_FAST / TOPOLOGY_FAST & 3-Way Timing, Zero-Touch Blind Holdout, Multi-JDK Fail-CLOSED Sandbox.

---

## Chương 1. Kiến trúc và Cơ chế Cốt lõi của Evo

### 1.1. Bài toán phân mảnh công cụ và pipeline 5 giai đoạn của Evo

Công cụ phân tích kiến trúc truyền thống thường phân mảnh: phân tích `Dependency Injection (DI)` đòi hỏi tệp `.war` đã biên dịch cho một cấu hình đơn [2, 3]; khôi phục microservice chủ yếu phủ `Java` [11, 13, 14]; còn tác nhân LLM thường thiếu đồ thị `SHA-256` tất định và cô lập máy chủ [20, 21]. **Evo** hợp nhất toàn trình qua **pipeline 5 giai đoạn** (Hình 1.1):

- **Giai đoạn 1 — Thu nhận & Mô hình build:** Nạp mã nguồn vào `Content-Addressed Storage (CAS)` với `--build=off`, đọc thụ động `Maven`/`Gradle`, Docker Compose, Kubernetes/Helm, YAML, dùng lưu trữ `EVOGBIN2` Merkle theo cây con và sinh stub `PASSIVE` khi thiếu build.
- **Giai đoạn 2 — Ngữ nghĩa đa chế độ & `SAT`:** Tách ba chế độ **`SYNTAX_FAST`** (lập chỉ mục cú pháp/tệp nhanh), **`TOPOLOGY_FAST`** (hợp nhất kiến trúc microservice đa tầng `2.46 s`), và **`FULL`** (`JavaParser 3.28.2`, `ASM`, `Spring 7 BeanRegistrar`, `Tree-sitter`/`Protobuf`, `SCIP` [40] và `COI + PB-CDCL + Projected d-DNNF`).
- **Giai đoạn 3 — Xuất bản `SKG` (`strict` vs `dfd-export`):** Dựng `Software Knowledge Graph` `SHA-256` trên `SQLite WAL` phân mảnh, tính `Fail-Close RPC` [43], `JSpecify` Rule 7, `Tarjan SCC`, `DSM`, `Vertical Trace` 8 tầng và `Score`, tách biệt bằng chứng mã nguồn (`strict`) khỏi tầng chiếu DFD (`dfd-export`).
- **Giai đoạn 4 — `GraphRAG`, `MCP` & `30 Recipes`:** Tối ưu `ComposeGraphIndex` (`< 50 ms` trên `>= 50k` nút), bỏ trần `400` tệp ở `PreEditConfigGate`, phục vụ `28` công cụ / `8` tài nguyên / `3` prompt qua `Streamable HTTP MCP` (`2025-11-25`) [41], giữ `TacitMemoryStore` cách ly (`canonicalLeakage = 0`) và sinh bản vá hybrid `OpenRewrite` (`30` recipes) [26].
- **Giai đoạn 5 — Kiểm chứng `Sandbox Fail-CLOSED 4-Gate`:** Chọn kiểm thử `SKG-RTS` (`AffectedTestSelector`), kiểm tra `AST Purity` [46], chặn tụt `QMOOD`, bảo toàn không gian `Spring #SAT`, và xác thực `baseFail=1 -> candFail=0` trong container **`Multi-JDK 8/11/17/21`** (`--network=none --read-only --cap-drop=ALL`) hoặc `QEMU`/`Hyper-V`.

![Hình 1.1: Pipeline 5 giai đoạn của Evo tại mốc fff2cf8 (Waves A-F) tích hợp SYNTAX_FAST/TOPOLOGY_FAST/FULL, EVOGBIN2, GraphRAG <50ms, 30 Recipes và Multi-JDK Fail-CLOSED Sandbox.](assets/evo-report/fig1_system_overview.png)

*Hình 1.1. Pipeline 5 giai đoạn của Evo tại mốc `fff2cf8` (Waves A–F) tích hợp `SYNTAX_FAST`/`TOPOLOGY_FAST`/`FULL`, `EVOGBIN2`, `GraphRAG <50ms`, `30 Recipes` và `Multi-JDK Fail-CLOSED Sandbox`.*

### 1.2. Bốn cơ chế kỹ thuật cốt lõi và phạm vi bảo đảm

- **Tách tầng chứng cứ (`strict` vs `dfd-export`) & 3 chế độ tốc độ:** `strict` chỉ xuất cạnh có chứng cứ mã nguồn/cấu hình trực tiếp; `dfd-export` chỉ là tầng chiếu phục vụ so sánh DFD; `TOPOLOGY_FAST` tối ưu khôi phục dịch vụ–kết nối (`~9×` nhanh hơn `FULL`), còn `SYNTAX_FAST` đánh đổi phân tích Java sâu để lập chỉ mục quy mô mega-repo.
- **`ASM` + `Cone-of-Influence (COI) slicing` + `PB-CDCL` + `Projected d-DNNF` (Hình 1.2a):** Hạ biểu thức `SpEL` hai phía thành Pseudo-Boolean [44], trích xuất lát cắt `COI` (`27.91 ms` trung vị ấm), biên dịch `d-DNNF` chiếu trên biến môi trường ngoại sinh (`#∃Y. Φ(E,Y)`) và suy diễn chế độ proxy AOP `JDK`/`CGLIB` [3].
- **Đồ thị `SHA-256`, đa người dùng bền vững & cách ly AI:** `EVOGBIN2` + `SQLite WAL` phân mảnh xóa lỗi tràn hàng *Shopizer*; `ConnectionCatalog` (`SQLite WAL`) lưu bền vững kết nối theo `userId`; `UserAccountStore` tách `PBKDF2` khỏi khóa đọc/ghi kèm rate limiter HTTP; `TacitMemoryStore` cách ly `0` rò rỉ vào đồ thị chuẩn.
- **Vòng sửa lỗi `Fail-CLOSED 4-Gate` & `MCP` bảo mật (Hình 1.2b):** Cổng `MCP` (`2025-11-25`, `28` công cụ) [41] chặn `Origin` lạ (`403`) và ẩn bí mật; mỗi bản vá phải qua đủ 4 cổng (`javac` + kiểm tra `AST Purity` + kiểm thử `Multi-JDK` cô lập + `QMOOD` & bất biến Spring) mới được đánh dấu `VERIFIED`.

![Hình 1.2: Hai cơ chế cốt lõi được xác thực ở Wave F: (a) ASM COI-PB-CDCL + Projected d-DNNF trên 152/415 cấu hình Boot 3.4 & 5,000/5,000 mô hình và (b) Vòng sửa lỗi Fail-CLOSED 4-Gate + Multi-JDK 4/4.](assets/evo-report/fig2_sat_and_repair.png)

*Hình 1.2. Hai cơ chế cốt lõi được xác thực ở Wave F: (a) `ASM COI-PB-CDCL + Projected d-DNNF` trên `152/415` cấu hình `Boot 3.4` & `5,000/5,000` mô hình và (b) Vòng sửa lỗi `Fail-CLOSED 4-Gate` + `Multi-JDK 4/4`.*

---

## Chương 2. Phương pháp Thực nghiệm, Phân rã 3 Chế độ Thời gian và Mở rộng

### 2.1. Điều kiện môi trường đo (`Windows 11` vs `Docker WSL2`) và kiểm soát tính toàn vẹn

Chiến dịch thực đo Wave F (`01–02/12/2026`) được ghi nhận từ nguồn `env_provenance.py` nhằm tách bạch tuyệt đối phép đo cục bộ (`Windows 11` trên máy chủ `i5-14400F` với hệ thống tệp `NTFS`/Windows Defender và container `Docker Desktop 29.9.3 WSL2` chạy không gắn volume mã nguồn host `-v` khi đo `microSecEnD`) với yêu cầu công bố chính thức trên phần cứng **`Ubuntu 24.04 LTS` bare-metal** (`n >= 5`, `cpupower`). Toàn bộ thí nghiệm Wave F dùng cùng cặp binary đóng băng tại mốc `fff2cf8` (**Bảng 2.1**).

**Bảng 2.1.** Cấu hình môi trường đo Wave F và tổng hợp cổng kiểm chứng nội bộ (02/12/2026)

| Thành phần / Nền tảng | Thông số thực tế (`env_provenance.py`) | Phạm vi xác minh & Ghi chú minh bạch |
|---|---|---|
| Phần cứng & Runtime | `Intel Core i5-14400F` (`16` luồng logic), `31.79 GiB` RAM | `JDK 21.0.12.1 LTS`, `Maven 3.9.16`, `Python 3.12.0`, `Node v26.13.0` |
| Binary Workbench | `evo-workbench.jar` (`SHA-256: 6013A2B1...2AA1D229`) | Đồng nhất trên toàn bộ đo `Windows 11` (`n=5`), Oracle `T4` và Demo `6/6` |
| Docker `WSL2` (`linux/amd64`) | `evo-workbench-online:latest` (`sha256:08f940f8...daa1`) | `17/17 microSecEnD` (`TOPOLOGY_FAST` & `FULL`); `Multi-JDK 4/4` (`0` container rò) |
| Kiểm thử & Sạch mã (`I5`) | `52/52` Python suite + `29/29` `T4` Oracle Maven (`-Xmx2048m`) | `anti_overfitting_audit.py`: **`0` rò rỉ trên `819` tệp** (`97+9` luật + `56` nhãn + tập mù) |

*Ghi chú: Tệp nhị phân `cli/target/evo.jar` giữ nguyên trạng thái đóng băng tính năng mới theo quyết định `2026-11-27`; sản phẩm trọng tâm là Online Web Workbench (`214.6 KB` gzip, `ETag`/`304`, `54/54` Node tests).*

### 2.2. Phân rã `3-Way Timing` (`n=5`), `SHA-256 Parity` và mở rộng quy mô lên `1.95M` LOC

Bảng 2.2a trình bày số liệu **`n=5` (`Median ± IQR`)** tách riêng **`Cold Run`**, **`Warm NO_CHANGE`**, **`Warm 1-File Edit`** và **`Cold on Edited`** (so khớp bit-identical `SHA-256` giữa chạy tăng cường và chạy lại từ đầu sau khi sửa 1 tệp Java). Đối với *Shopizer*, chiến dịch thực đo tách bạch giữa chạy **3-Way** (copy repo sang thư mục `%TEMP%` mỗi lần lặp, chịu chi phí quét `NTFS`/Defender) và chạy **`SYNTAX_FAST` in-place** (không copy repo). Bảng 2.2b và Hình 2.1 đối chiếu độ mở rộng từ `127` LOC tới **`1,950,000` LOC** (*ThingsBoard* ở `-Xmx6g`).

**Bảng 2.2a.** Phân rã thời gian thực đo Wave F (`Median`, đơn vị mili-giây / giây) và kiểm chứng `SHA-256` (02/12/2026)

| Repository (Chế độ / Môi trường) | `n` | Cold Run | Warm NO_CHANGE | Warm 1-File Edit | Cold Edited | `SHA-256` Parity | Nhận xét kỹ thuật |
|---|---:|---:|---:|---:|---:|:---:|---|
| `Spring PetClinic` (`SYNTAX_FAST`, Win) | 5 | 2.87 s (`±1.64 s`) | 0.78 s (**3.66×**) | 1.23 s (**2.33×**) | 1.16 s | **5/5 PASS** | 1-File Edit trùng bit với Cold Edited |
| `Spring PetClinic` (`FULL`, Win) | 5 | 24.21 s (`±1.57 s`) | 3.40 s (**7.13×**) | 9.69 s (**2.50×**) | 22.77 s | **5/5 PASS** | Hết trôi `spring-context`; tiết kiệm `2.50×` thật |
| `Shopizer` (`SYNTAX_FAST` in-place, Win) | 5 | 13.79 s (`±10.21 s`) | 4.84 s (**2.85×**) | — (2-Way) | — | **5/5 PASS** | Không copy `%TEMP%`; run #2–5 đều `12.8–14.9 s` |
| `Shopizer` (`SYNTAX_FAST` 3-Way, Win) | 5 | 20.96 s (`±7.61 s`) | 4.07 s (**5.15×**) | 6.98 s (**3.00×**) | 10.96 s | **5/5 PASS** | Copy `%TEMP%` chịu NTFS/Defender mỗi lặp |
| `Shopizer` (`FULL`, Win `-Xmx5g`) | 1 | 360.75 s | 73.24 s (**4.92×**) | 217.52 s (**1.66×**) | 241.79 s | **1/1 PASS** | Hết sập row `64 MB` SQLite (`gap=592`) |
| `Online Boutique` (`SYNTAX_FAST`, Win) | 5 | 2.38 s (`±4.00 s`) | 0.91 s (**2.63×**) | — (`1.24 s dfd`) | — | **5/5 PASS** | Phủ 5 ngôn ngữ + Protobuf (`1.58 s`->`2.38 s` do JAR Wave E) |
| `TeaStore` (`FULL`, Win `strict`) | 1 | 48.16 s | 9.55 s (**5.05×**) | 10.29 s (**4.68×**) | 34.60 s | **1/1 PASS** | **`48` EP** (`28` JAX-RS + `20` Servlet); `8+1` svc |
| `microSecEnD` (`TOPOLOGY_FAST`, Docker) | 17 | **2.46 s** (`±1.31 s`) | 1.63 s (**1.50×**) | — (2-Way) | — | **17/17 PASS** | `dfd-export`; nhanh hơn `code2DFD` (`7.3 s`) |
| `microSecEnD` (`FULL`, Docker) | 17 | 22.29 s (`±36.27 s`) | 3.44 s (**6.47×**) | — (2-Way) | — | **17/17 PASS** | `strict` (rút từ `48.8 s` tiền Wave -> `22.29 s`) |
| `ThingsBoard` (`1.95M` LOC, `-Xmx6g`) | 1 | **194.51 s** (`FAST`) | 24.23 s (**8.03×**) | — | — | **1/1 PASS** | `SYNTAX_FAST PARTIAL` (`0` OOM); `TOPOLOGY_FAST Warm` lỗi |

**Bảng 2.2b.** Bối cảnh mở rộng `FULL` lịch sử (`127–794k` LOC) đối chiếu với mốc mới `ThingsBoard` (`1.95M` LOC)

| Repository mục tiêu | Ngăn xếp công nghệ | Tệp; LOC | Nodes; Edges | Trạng thái / Score | Cold (s) | Warm / Load | Ghi chú mở rộng |
|---|---|---:|---:|---|---:|---:|---|
| `C10K Network Service` | Java 21 | 3; 127 | 318; 198 | 100.0 | 4.74 s | 2.09 s (2.26×) | Mô hình chuẩn nhỏ nhất |
| `ChatServer Microservices` | Spring, gRPC | 23; 883 | 4,332; 1,953 | 91.02 (2 SCC) | 38.51 s | 20.21 s (1.91×) | Khởi đầu bài toán đa dịch vụ |
| `Dorm Trading Platform` | Spring, React | 69; 11,631 | 33,603; 25,136 | 88.37 (2 SCC) | 44.18 s | 33.10 s (1.33×) | Full-stack đa ngữ nghĩa |
| `OWASP Dependency-Track` | Java 21 | 2,198; 415,568 | 444,850; 106,663 | WITHHELD (18 SCC) | 1,089.45 s | 4.38 s (load) | Đồ thị SQLite `919.22 MB` |
| `MP-Manager` | Java/Kt/C++ | 3,891; 794,217 | 2,223,962; 899,223 | WITHHELD | 843.22 s | **0.10 s** (load) | Đồ thị SQLite `4.01 GB` |
| `ThingsBoard` (`Wave F`, `-Xmx6g`) | Java / Angular / Spring | `~1.95M` LOC | Streaming CAS | `PARTIAL` (`gap=1`) | **194.51 s** (`FAST`) | **24.23 s** (`8.03×`) | Vượt trần `MEMORY_LIMIT` ở `SYNTAX_FAST`; `TOPOLOGY_FAST` `Cold=509.9s` xong, `Warm=FAILED` |

- **Thực chất tăng tốc và phân tách giới hạn:** Ở `PetClinic FULL`, `Warm 1-File Edit` đạt `2.50×` (`9.69 s` vs `24.21 s` Cold), và trên `Shopizer FULL` đạt `1.66×` với `100%` khớp `SHA-256`. Tại ngưỡng `1.95M` LOC (*ThingsBoard*), đường ống streaming `SYNTAX_FAST` loại bỏ được lỗi tràn heap `-Xmx6g` (`194.51 s`), nhưng `TOPOLOGY_FAST` vẫn gặp `ANALYSIS_FAILED` ở lượt chạy Warm sau khi Cold đã xong (`509.9 s`, `gap=274`).

![Hình 2.1: Đường cong mở rộng lịch sử từ 127 LOC đến 1.95M LOC của ThingsBoard (trái) và Phân rã 3-Way / 2-Way Timing Wave F (phải).](assets/evo-report/fig4_scalability_analysis.png)

*Hình 2.1. Đường cong mở rộng lịch sử từ `127` LOC đến `1.95M` LOC của *ThingsBoard* (trái) và Phân rã `3-Way / 2-Way Timing` Wave F (phải).*

---

## Chương 3. So sánh Toàn diện với các Công trình Khoa học Liên quan (2000–2027)

### 3.1. Ma trận năng lực trên 10 tiêu chí kỹ thuật (2000–2027)

Evo được đối chiếu hệ thống với `47` tài liệu nghiên cứu và công cụ (`2000–2027`, gồm `SCIP` [40], `MCP` [41] và `6` bài `2025–2027` [42–47]) trên `10` trục kỹ thuật (**Bảng 3.1**). Kết quả Wave F nâng trạng thái chứng cứ nội bộ nhưng vẫn giữ `(✓)` cho các hạng mục chưa chạy corpus ngoài quy mô lớn.

**Bảng 3.1.** Ma trận năng lực trên 10 tiêu chí kỹ thuật: Evo tại `fff2cf8` so với các công trình tiêu biểu (2000–2027)

| Hệ thống / Công trình | Không Build | Đa ngôn ngữ | Spring SAT | Micro-svc | Symbol SKG | Debt / Evol. | Graph-RAG | Sửa lỗi | Sandbox | SHA-256 |
|---|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|:---:|
| **Evo** (`fff2cf8`, `strict`/`dfd`) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | (✓) | ✓ | ✓ |
| TypeChef (OOPSLA '11) [1] | ✓ | — | (✓) | — | (✓) | — | — | — | — | — |
| DV8 (ICSE '16) / ARCADE [7, 8, 38] | (✓) | (✓) | — | — | (✓) | ✓ | — | — | — | — |
| Sonargraph-Architect [33, 34] | — | (✓) | — | — | ✓ | ✓ | — | — | — | — |
| RefactoringMiner 3.0 [17, 18] | ✓ | — | — | — | (✓) | ✓ | — | — | — | — |
| JackEE / Jasmine / MeCheck [2, 3, 42] | (✓) | — | (✓) | — | ✓ | (✓) | — | — | — | — |
| PB d-DNNF / SALT [44, 47] | ✓ | (✓) | (✓) | — | (✓) | — | — | — | — | — |
| ArchUnit / Modulith [4, 5] | — | — | — | — | (✓) | (✓) | — | — | — | — |
| DesigniteJava 2.0 (MSR '24) [6] | ✓ | — | — | — | (✓) | ✓ | — | — | — | — |
| SemRef / SSAR (ICSE '26) [36, 37] | (✓) | (✓) | — | — | (✓) | (✓) | (✓) | — | — | — |
| MicroART / Code2DFD / EMSE [10, 13, 14] | (✓) | (✓) | — | ✓ | — | — | — | — | — | — |
| Micans / RPCShield [9, 43] | — | (✓) | (✓) | ✓ | ✓ | — | — | — | — | — |
| Ripple eBPF (2025) [15] | — | ✓ | — | ✓ | — | — | — | — | — | — |
| Chinthareddy DKB / PRAXIS [25, 45] | ✓ | (✓) | — | — | (✓) | — | ✓ | (✓) | (✓) | — |
| RepoGraph / CodexGraph [23, 24] | ✓ | (✓) | — | — | (✓) | — | ✓ | ✓ | (✓) | — |
| Agentless / CausalRepair [20, 22, 31] | (✓) | (✓) | — | — | — | — | (✓) | ✓ | ✓ | — |
| OpenRewrite / RefAgent / SWE-Ref [26, 29, 46] | (✓) | (✓) | — | — | (✓) | (✓) | (✓) | ✓ | (✓) | — |

*Ký hiệu chuẩn IEEE/ACM: `✓` = Hỗ trợ đầy đủ và đã có kiểm chứng trên bài chuẩn/blind holdout (`Micro-svc` của Evo đã bổ sung `17/17` cả `TOPOLOGY_FAST` & `FULL`, `Online Boutique`, `TeaStore` và `2` repo Zero-Touch Blind Holdout `sock-shop`/`robot-shop`); `(✓)` = Hỗ trợ có giới hạn (`Sửa lỗi` giữ `(✓)` do mới xác thực `Multi-JDK 4/4` & demo `6/6` cục bộ, chưa chạy `SWE-Refactor 1,099` ngoài); `—` = Không hỗ trợ.*

### 3.2. Khôi phục Kiến trúc Microservice (`17/17`, *Online Boutique*, *TeaStore* & *Zero-Touch Blind Holdout*)

Sau khi vá `2` lỗi harness trong `F1` (bảo toàn cạnh self-loop ground truth `182/385/160` và truyền đúng `projectionProfile`/`mode`), **Bảng 3.2** và **Hình 3.1** tổng hợp đối chứng trực tiếp trên cùng nguồn chuẩn hóa thô (**Raw-GT `182` thành phần, `385` kết nối, `160` endpoint**) cùng hai repo **Zero-Touch Blind Holdout** chưa từng tiếp xúc khi phát triển luật (`sock-shop`, `robot-shop`).

**Bảng 3.2.** Đối chiếu Khôi phục Kiến trúc Microservice trên `microSecEnD` (`17/17`), *Online Boutique*, *TeaStore* và *Blind Holdout* (chữ đậm = dẫn đầu nhóm theo thước đo)

| Corpus / Repository | Hệ thống / Chế độ | Comp. uF1 (mF1) | Conn. uF1 (mF1) | Endp. uF1 (mF1) | Runtime Cold (↓) | Ghi chú mẫu số & kiểm định |
|---|---|---:|---:|---:|---:|---|
| EMSE '25 (`17/17`, `182/385/160`) | **Evo `TOPOLOGY_FAST`** (`dfd`, Docker) | 0.9244 (0.9243) | **0.9163 (0.9192)** | 0.0123 (0.0168) | **2.46 s** (`±1.31`) | `TP=356, FP=36, FN=29`; bỏ qua deep Java EP |
| EMSE '25 (`17/17`, `182/385/160`) | **Evo `TOPOLOGY_FAST`** (`strict`, Docker) | 0.8889 (0.8862) | 0.4689 (0.4955) | 0.0123 (0.0168) | 2.76 s (`±1.75`) | Tầng chứng cứ mã nguồn trực tiếp |
| EMSE '25 (`17/17`, `182/385/160`) | **Evo `FULL`** (`dfd-export`, Docker) | 0.9244 (0.9243) | 0.9128 (0.9166) | **0.8449 (0.8651)** | 23.05 s (`±37.0`) | `Collapsed`: Comp `0.9345`, Conn `0.9138` |
| EMSE '25 (`17/17`, `182/385/160`) | **Evo `FULL`** (`strict`, Docker) | 0.8889 (0.8862) | 0.4669 (0.4942) | **0.8449 (0.8651)** | 22.29 s (`±36.3`) | `128 TP, 15 FP, 32 FN` endpoint trên 17/17 app |
| EMSE '25 (`17/17`) [13, 14] | `code2DFD` (`17/17`, EMSE ref) | **0.9753 (0.9762)** | 0.8852 (0.8930) | 0.6641 (0.5076) | 7.3 s | Thắng **COMP** (`+0.051` so với Evo Raw-GT) |
| EMSE '25 (`13/17`) [14] | `RAD` (bytecode, EMSE ref) | — | 0.0000 | 0.7895 (0.8166) | **< 1.0 s** | Thiếu 4/17 app; thua Evo `FULL` **+0.0554** `ENDP uF1` |
| EMSE '25 (`10/17`) [11, 14] | `MicroDepGraph` (EMSE ref) | 0.8660 (0.8641) | 0.6685 (0.6512) | — | 1.5 s | Chỉ chạy thành công `10/17` ứng dụng |
| EMSE '25 (`12/17` · `17/17`) [14] | `attack-graph-gen` · `Prophet` | 0.7987 · 0.2348 | 0.5391 · 0.0205 | — · 0.0000 | — · < 1.0 s | `Prophet` gần như bỏ sót kết nối |
| *Online Boutique* (`12` core / `16` edge) | **Evo `FULL`** (`strict`, Win) | **0.9600** (`leaf`) | **0.9143** (`16/16 R`) | — | 20.36 s (`2.38s FAST`) | `12/12` TP + `1` optional (`0.9630` vs 14); `FP=3` cạnh |
| *Online Boutique* (`12` core / `16` edge) | **Evo `FULL`** (`dfd-export`, Win) | **0.9600** (`leaf`) | 0.7317 (`15/16 R`) | — | 7.77 s (`8.15 s` W) | `10 FP` từ tầng suy diễn `dfd-export` |
| *Online Boutique* [15] | `Ripple eBPF` (Runtime K8s) · `Java-Only` | **1.0000** · 0.00 | **1.0000** · 0.00 | — | Live K8s · — | `Ripple eBPF` dẫn đầu tuyệt đối nhờ trace runtime |
| *TeaStore* [16] (`Win JAR`) | **Evo `FULL`** (`strict` · `dfd`) | `8 build + 1 infra` | `12 · 14 edges` | **`48` EP (`28+20`)** | 48.16 s (3-Way) | `28` JAX-RS + `20` Servlet (`queries/evidence` che meta) |
| *Blind Holdout*: `sock-shop` (`15` GT) | **Evo `TOPOLOGY_FAST`** (`strict` · `dfd`) | **0.6522** (`15/15 R`) | — | — | **1.99 s · 0.79 s** | `100%` Recall; `16 FP` do lấy cả svc giám sát K8s |
| *Blind Holdout*: `robot-shop` (`12` GT) | **Evo `TOPOLOGY_FAST`** (`strict` · `dfd`) | **0.7586** (`11/12 R`) | **0.8000** (`strict`) · 0.4138 | — | **2.68 s · 1.20 s** | `Conn strict` vượt trội `dfd` (`TP=10, FP=3, FN=2`) |

- **Kiểm định thống kê ghép cặp `17/17` (`FULL dfd-export` vs `strict`):** Wilcoxon–Holm xác nhận khác biệt có ý nghĩa thống kê rất cao ở kết nối (**`conn_f1` và `raw_conn_f1`**: <i>p</i><sub>adj</sub> = 2.44 × 10<sup>-4</sup>, Cliff δ = +0.9377 *large*, median `RDP = 0.8577`), trong khi khác biệt ở thành phần (`raw_comp_f1` <i>p</i><sub>adj</sub> = 0.0513, δ = +0.3460 *medium*) nằm sát ngưỡng α = 0.05. Chia tách `10/7` hồi cứu trên `dfd-export Collapsed` cho thấy chênh lệch tổng quát hóa âm nhỏ (`comp gap = -0.0048`, `conn gap = -0.0152`, đều trong ngưỡng ± 0.05).
- **Đánh giá trung thực điểm mạnh đối thủ & kết quả Blind Holdout:** `code2DFD` [13] vẫn dẫn đầu ở **COMP (`0.9753`)** và không phát sinh thành phần hạ tầng thừa; `Ripple eBPF` [15] vẫn đạt `1.0000` nhờ đo lưu lượng thực. Trên tập **Zero-Touch Blind Holdout** hoàn toàn mới, Evo đạt Recall rất cao (`15/15` `sock-shop`, `11/12` `robot-shop`) và `Conn F1 = 0.8000` ở `robot-shop strict`, nhưng `Precision` thành phần còn giảm (`0.4839` và `0.6471`) vì bộ parser K8s mặc định thu nhận luôn các stack giám sát (`prometheus`, `grafana`, `kibana`, `fluentd`) chưa bị lọc ở mức domain. Kết quả này phản ánh trung thực trạng thái zero-tuning (`I5`).

![Hình 3.1: So sánh đối đầu Wave F trên 17/17 microSecEnD (TOPOLOGY_FAST & FULL), Online Boutique (16/16 recall), Zero-Touch Blind Holdout (sock-shop/robot-shop), TeaStore và Shopizer.](assets/evo-report/fig3_head_to_head_accuracy_runtime.png)

*Hình 3.1. So sánh đối đầu Wave F trên `17/17 microSecEnD` (`TOPOLOGY_FAST` & `FULL`), *Online Boutique* (`16/16` recall), Zero-Touch Blind Holdout (`sock-shop`/`robot-shop`), *TeaStore* và *Shopizer*.*

### 3.3. Spring Conditional DI (`Projected #SAT`), Phân tích Tĩnh Java, Debt và Tiến hóa

Chiến dịch Wave F (`T4`) chạy lại đầy đủ `29` bộ test oracle (`analyzer 21/21`, `backend 8/8`, `-Xmx2048m`) trên **`spring-boot-autoconfigure-3.4.0.jar`** thật, đối chứng song song `JavaParser 3.28.2` với `OpenRewrite 8.87.7` trên `JDK 21.0.12.1`, và đo lại tốc độ `COI slicing` trên Boot `3.5` (**Bảng 3.3a**, **Bảng 3.3b**).

**Bảng 3.3a.** So sánh Phân tích Tĩnh Java 21, Spring Conditional DI (`Projected #SAT`), Metadata và Bytecode (chữ đậm = dẫn đầu nhóm)

| Benchmark / Miền phân tích | Hệ thống | Đầu vào | Độ chính xác / Độ phủ (↑) | Sai lệch / Lỗi (↓) | Định lượng & Giới hạn thực đo |
|---|---|---|---|---|---|
| `PetClinic` Config B (`220` calls) | **Evo (`JavaParser 3.28.2`)** | Source + 89 JARs | **100.0%** (`220/220`) | **0** lỗi span | `6,628 ms`; chính xác ngang `OpenRewrite` |
| `PetClinic` Config B (`220` calls) | OpenRewrite v8.87.7 [26] | LST + 89 JARs | **100.0%** (`220/220`) | — (`2,715 ms`) | Nhanh hơn `2.44×` khi đủ classpath |
| `PetClinic` Config C (`220` calls) | **Evo** · OpenRewrite [26] | Partial Classpath | **97.73%** (`215/220`) | **0** lỗi span | Evo nhanh hơn (`1,092 ms` vs `1,769 ms`) |
| `PetClinic` Config A (`JDK-only`) | **Evo** · OpenRewrite [26] | Source + JDK | 50.91% · **56.36%** | **0** lỗi span | `112/220` (`2.20 s`) vs **`124/220`** (`5.56 s`, OpenRewrite thắng) |
| Java 21 Generic Microfixture (`7` calls) | **Evo** · OpenRewrite [26] | Config B / Config C | **100.0%** (`7/7`) · 85.71% | **0** | Giải quyết triệt để chained generic ở Wave C (`94 ms` vs `676 ms`) |
| Boot `3.4` Broad Oracle (`415` cfgs) | **Evo (`COI + PB-CDCL + #SAT`)** | Real Boot 3.4 JAR | **100.0%** (`494/494`) | **0** F-MUST / **0** F-NEVER | **`152/415` cfgs** (`0` startupFailed, `509` beans, `15` safeUnknown) |
| Boot `3.4` Deep Worlds (`16` cfgs) | **Evo** + `ApplicationContextRunner` | 59 concrete worlds | **100.0%** (`50/50`) | **0 / 0** | `57` beans (`6` safeUnknown) + `309` synth worlds (`50/50` exact) |
| `Projected #SAT` & Boot `3.5` COI | **Evo (`SlicedDdnnfCompiler`)** | 5,000 graphs + Boot 3.5 | **100.0%** (`5,000/5,000`) | **0** sai lệch | `2,622 ms`; **COI warm `27.91 ms`** (`p95 38.71 ms`, `530` mục; cold `32.34 ms`) |
| Expressive Feature Models | Sundermann PB d-DNNF (TSE '26) [44] | 18,942 + 2,700 FM | **98.4%** (`vs 42.6% d4`) | — | Nền tảng lý thuyết cho binary PB encoding của Evo |
| Spring/JUnit Metadata Rules | MeCheck RSL (FSE '25) [42] | 70 OSS Java repos | **77.0%** (`117/152`) | 35 FP / 2 FN | Đã đo trên corpus `70` repo (Evo chưa chạy corpus ngoài này) |
| Bytecode Points-to & AOP | Jasmine (ASE '22) / JackEE (PLDI '20) [2, 3] | Compiled Spring WAR | **96.95%** (`Jas` F1) | 12 leaks | Yêu cầu `.war` biên dịch, chỉ xét 1 cấu hình đơn |
| Cross-Service Points-to & RPC | Micans (ISSTA '25) / RPCShield [9, 43] | Tai-e / Go+Java | **94.9% R / 99.8% P** | < 5% FPR | `RPCShield` đã kiểm chứng `3,842` ca tại Uber |

**Bảng 3.3b.** So sánh Architectural Debt, Phân cụm, Kiểm tra Kiểu tĩnh và Tiến hóa Kiến trúc

| Hệ thống / Công trình | Đầu vào | Chỉ số Debt & Policy | Khôi phục / Tiến hóa | Định lượng công bố & Giới hạn |
|---|---|---|---|---|
| **Evo** (`SKG + DSM + SCIP + JSpecify`) | Source + JAR + SCIP | Tarjan SCC, DSM, DRH, `#SAT`, JSpecify | Fail-Close RPC cascade, Leiden | `SCIP 81,011 occ/s`; `10k nodes 79.1 ms` |
| DV8 (ICSE '16) / DesigniteJava [6, 7] | DSM + Git / Java | Decoupling Level (DL), DRH, smell | Modularity Violations đa commit | `129` dự án; `46%` nhanh hơn đa commit; 1 cấu hình |
| ArchUnit / Modulith / Sonargraph [4, 5, 33, 34] | JVM `.class` + Source | `FreezingArchRule`, Architecture DSL | Kiểm thử CI / virtual refactor | Rất nhanh trên CI; gắn 1 cấu hình biên dịch |
| RefactoringMiner 3.0 [17, 18] | Git AST Diff | Không chấm điểm Architectural Debt | `>100` loại tái cấu trúc & AST diff | `98.9%–99.6% P`; `97.9%–98.6% R`; `87.9%` AST diff |
| SemRef / SSAR (ICSE '26) [36, 37] | Source + LLM | Phân cụm kiến trúc (vs [8, 38]) | Leiden + tinh chỉnh LLM | `SemRef` MoJoFM `0.3935 -> 0.6684`; chưa chạy `ArchStudio`/`Hadoop` cho Evo |
| SALT (ICSE '27) [47] / iSMELL [35] | Source + Static + LLM | Lọc chữ ký `(F, B_s, B_w)` & smell | Suy diễn kiểu / refactor smell | `SALT` đạt **`93.09%`** (`GPT-5.5`), cắt `72.8%–78.5%` token |

- **Bước tiến oracle thực tế & khoảng trống còn lại:** Evo nâng độ phủ kiểm chứng `Boot 3.4` từ `16/415` lên **`152/415`** cấu hình thực (`494/494` bean không-opaque khớp chính xác tuyệt đối, `0` False-MUST / `0` False-NEVER) và giữ độ trễ `Cone-of-Influence (COI) slicing` ở mức **`27.91 ms`**, tuy vẫn cần mở rộng sang trọn `415` cấu hình cùng hai tập ngoài `MeCheck 70` [42] và `RPCShield` [43].

### 3.4. Graph-RAG (`Shopizer`), `MCP`, Sửa lỗi Tự động (`30 Recipes`) và Cô lập Máy chủ

Bảng 3.4 và Bảng 3.5 đối chiếu lập chỉ mục *Shopizer*, giao thức `MCP`, sửa lỗi khép kín và cách ly thực thi. Cần nhấn mạnh sự khác biệt giao thức giữa kiểm chứng sandbox nội bộ của Evo và các benchmark sửa lỗi chạy LLM ngoài như `SWE-Refactor`, `RefAgent` hay `CausalRepair` [29, 31, 46].

**Bảng 3.4.** So sánh Graph-RAG Indexing (*Shopizer*) và Sửa lỗi Tự động tách biệt giao thức (chữ đậm = dẫn đầu nhóm)

| Benchmark / Giao thức | Hệ thống | Cơ chế Ngữ cảnh & Sửa lỗi | Kết quả Chính (↑) | Thời gian / Chi phí (↓) | Phạm vi & Ghi chú trung thực |
|---|---|---|---|---|---|
| Graph-RAG Index (*Shopizer*) | Chinthareddy DKB (2026) [25] | Tree-sitter shallow AST | **15/15** (`Q&A` LLM thật) | **2.81 s** (`10.51 s/query`) | `1,158` nút, `0` file bị bỏ sót (dẫn đầu tốc độ & Q&A) |
| Graph-RAG Index (*Shopizer*) | **Evo** (`SYNTAX_FAST` in-place, `n=5`) | Tree-sitter + CAS + `SQLite FTS5` | **`5/5` parity (`0` drop)** | `13.79 s` (`4.84 s` W) | `20.96 s` ở 3-Way copy `%TEMP%`; chưa chạy `15-Q` LLM |
| Graph-RAG Index (*Shopizer*) | **Evo** (`FULL`, Win `-Xmx5g`) | SKG + JavaParser + ASM SAT | `PARTIAL` (`gap=592`) | `360.75 s` (`73.24 s` W) | Phân tích ngữ nghĩa sâu; hết lỗi row `64 MB` |
| Graph-RAG Index (*Shopizer*) | LLM-KB / No-Graph RAG [25] | LLM-KG / Vector chunk | `13/15` · `6/15` | `200.14 s` · — | `LLM-KB` bỏ sót `377` tệp (`68.8%`) |
| Domain Coding & Open Q&A | PRAXIS [45] / RepoProbe [32] | Tacit graph / 10-pt Checklist | **42.75%** (`PRAXIS`) · **62.7%** | — | `Edit Bias` `15.8%`; bộ nội bộ Evo đã vá lỗ hổng fenced-code |
| SWE-bench Lite (Python) | Agentless / RepoGraph / Aider [19, 22, 23] | Localize / k=1 ego-graph / Map | **32.00%** (`Agentless`) | **$0.34** | Benchmark Python LLM ngoài (`Evo N/A`) |
| Verified Repair & Sandbox | **Evo** (`30 Recipes` + 4-Gate) | Dual-slice + OpenRewrite + 4-JDK | **`4/4` `JDK 8/11/17/21`<sup>†</sup>** | `38.2–49.0 s`/container | `baseFail=1->candFail=0`; Demo `6/6`; chờ `SWE-Refactor` |
| Java APR & Refactoring | CausalRepair [31] · SWE-Refactor [46] · RefAgent [29] | Dual-slice / Purity / Designite | **50.75%** · **52.68%** · **90.0%** | `$0.029` · Max 12 vòng | Đã đo trên `313` D4J / `1,099` Java / `8` Apache |

*<sup>†</sup> Ghi chú: ma trận `Multi-JDK 8/11/17/21` sử dụng `--m2-readonly-mount`, `--behavioral-diff` và `JUnit Jupiter 5.11.0`; tùy chọn `--collect-jacoco` được bỏ qua trung thực vì `org.jacoco:jacoco-maven-plugin` không có sẵn trong `~/.m2` offline.*

**Bảng 3.5.** So sánh cô lập máy chủ, giao thức `AI/MCP`, tính tất định `SHA-256` và kiểm chứng bản vá

| Hệ thống | Build trên Host | Cô lập thực thi (Sandbox) | Tất định `SHA-256` | Cổng kiểm chứng bản vá | Bảo vệ AI & Chống rò rỉ |
|---|---|---|---|---|---|
| **Evo** (`fff2cf8`) | **Không** (`--build=off`) | **4-JDK Docker** + **QEMU / Hyper-V** | **100%** (`5/5` parity `3-Way`) | `javac` + `AST Purity` + `QMOOD` + `Spring` | `MCP 2025-11-25` (`28/8/3`) [41]; RBAC; `TacitMem` cách ly |
| JackEE / MeCheck [2, 42] | Có / Đọc nguồn | Không (JVM cục bộ) | Tất định Datalog / RSL | Chỉ phân tích (không sửa lỗi) | Cần bytecode WAR (JackEE) hoặc RegEx (MeCheck) |
| OpenRewrite v8 [26] | Có (Maven/Gradle) | Không (Host / CI) | Tất định LST | Dry-run + test CI | Không có VM proof |
| SWE-agent / AutoCodeRover [20, 21] | Trong container | Container (chung kernel) | Không (LLM sampling) | Unit test repo | Shell tương tác dễ gặp prompt injection |
| Agentless / CausalRepair [22, 31] | Container post-hoc | Container không tương tác | Không (LLM sampling) | Lọc regression + dual-slicing | Chưa cô lập VM hypervisor |
| RefAgent / SWE-Refactor [29, 46] | Host / Docker JVM | RefAgent chạy trên host | Không (LLM multi-agent) | EvoSuite + `AST Purity` | Chưa tách trí nhớ AI khỏi đồ thị chuẩn |
| DKB / PRAXIS [25, 45] | **Không** (Tree-sitter) | Không / Sandbox cục bộ | Tất định cú pháp (DKB) | Differential test (PRAXIS) | DKB chưa phân giải kiểu Java hay Spring SAT |

- **Khả năng tối ưu GraphRAG & bảo mật sản phẩm (Wave E):** Ngoài `Shopizer SYNTAX_FAST` (`13.79 s` in-place), `ComposeGraphIndex` (LRU `8`, đa hướng `OUT|IN|BOTH`) trả truy vấn ego-graph `< 50 ms` trên đồ thị `>= 50,000` nút; `PreEditConfigGate` xóa giới hạn `400` tệp và chặn edit bias qua kiểm thử nội bộ; `CapturedSearchIndex` chuẩn hóa token camelCase/snake_case và `Workbench` nén HTTP còn `214.6 KB` gzip.

---

## Chương 4. Giá trị Khác biệt, Hạn chế Hiện hữu và Kết luận

### 4.1. Tổng kết thực đo sau chu kỳ nâng cấp Waves A–F (`fff2cf8`)

- **Nâng chất lượng khôi phục đa dịch vụ mà vẫn sạch `I5`:** `17/17 microSecEnD` đạt `CONN uF1 = 0.9163` ở `TOPOLOGY_FAST` (`2.46 s`), **`ENDP uF1 = 0.8449`** ở `FULL` (vượt `RAD` & `code2DFD`), *Online Boutique* đạt **`0.9600` Comp / `0.9143` Conn (`16/16` recall)**, *TeaStore* thu đủ **`48` endpoint** (`28+20`), và `Zero-Touch Blind Holdout` chứng minh tổng quát hóa với `0` rò rỉ trên `819` tệp.
- **Thu hẹp khoảng trống Spring SAT & Java 21:** `Boot 3.4` mở rộng từ `16/415` lên **`152/415`** cấu hình (`494/494` khớp chính xác, `0` False-MUST/NEVER), `Boot 3.5 COI` rút còn **`27.91 ms`**, `Projected #SAT` xác nhận `5,000/5,000` mô hình (`2,622 ms`), và Java 21 Microfixture đạt `7/7` (`100%`) ở `Config B`.
- **Hoàn thiện vòng sửa lỗi cô lập & nền tảng sản phẩm:** `30` active recipes, cổng `Fail-CLOSED 4-Gate`, sandbox **`Multi-JDK 8/11/17/21` (`4/4` PASS)**, `verify-demo.py` (`jar` & `jar-online` **`6/6` PASS**), và Web Workbench (`MCP 28/8/3`, auth đa user bền vững SQLite WAL).

### 4.2. Các giới hạn kỹ thuật phát hiện tại Wave F và 4 cổng kiểm chứng ngoài còn mở

Tuân thủ nguyên tắc mẫu số đóng (`I3`) và minh bạch học thuật, chiến dịch Wave F ghi nhận rõ `2` hạn chế kỹ thuật còn tồn đọng trong binary `fff2cf8` và `4` hạng mục cần hạ tầng ngoài:

- **Giới hạn `queries/evidence` trên `jaxrs`/`servlet.endpoint-declaration`:** Dù `CanonicalGraphBuilder` phát hành đủ `48` nút `ENDPOINT` trên *TeaStore*, hàm `ArchitectureQueryService.describeEvidence` (dòng `3932`) mới mở trường metadata cho `spring.endpoint-declaration` khiến truy vấn `queries/evidence` trả `"metadata": {}` với `jaxrs`/`servlet`. Khắc phục yêu cầu mở whitelist tương ứng trong chu kỳ sửa Java tiếp theo.
- **Mức Recall cao nhưng Precision chưa cao trên `Blind Holdout` & lỗi `ThingsBoard TOPOLOGY_FAST Warm`:** `sock-shop` (`0.6522`) và `robot-shop` (`0.7586`) cho thấy bộ trích xuất K8s mặc định lấy cả các dịch vụ giám sát/logging (`16 FP` và `6 FP`), còn *ThingsBoard* (`1.95M` LOC, `-Xmx6g`) mới ổn định ở `SYNTAX_FAST` (`194.51 s` / `24.23 s`), trong khi `TOPOLOGY_FAST Warm` gặp `ANALYSIS_FAILED`.
- **Bốn cổng kiểm chứng ngoài chưa thực hiện:** (1) Thực đo lặp `n >= 5` trên **Ubuntu 24.04 LTS** bare-metal (`cpupower`, không ảo hóa WSL2/NTFS); (2) Đánh giá `45-Q` *Shopizer* [25], `RepoProbe 500-Q` [32] và `SWE-Refactor 1,099` / `GitBug-Java` [31, 46] với LLM API trả phí; (3) Mở rộng đối chuẩn sang trọn `415` cấu hình `Boot 3.4`, `Micans` [9], `DeathStarBench`, `MeCheck 70` [42] và `ArchStudio`/`Hadoop` [36, 37]; và (4) Thí điểm người dùng `U5.3` (`n = 12–20`).

### 4.3. Kết luận khách quan

Tại mốc `fff2cf8` + Wave F, **Evo** đạt trạng thái kiểm chứng nội bộ toàn diện trên đồng thời các trục phân tích tĩnh, Spring `Projected #SAT`, khôi phục microservice đa ngôn ngữ, `GraphRAG` quy mô lớn, giao thức `MCP 2025-11-25` và sửa lỗi cô lập `4-JDK` — đáp ứng vững chắc cho trình diễn trực tiếp (`FSE 2027` Demo `6/6 PASS`) và thí điểm kỹ thuật. Việc chốt công bố CORE A*/Q1 tiếp theo tập trung vào: (a) mở whitelist `jaxrs`/`servlet` trong `describeEvidence` và xử lý ổn định `ThingsBoard TOPOLOGY_FAST`; và (b) chạy trọn `4` cổng thực nghiệm độc lập trên hạ tầng `Ubuntu 24.04 LTS` và bộ dữ liệu ngoài.

---

### Tài liệu tham khảo (IEEE Format)

[1] C. Kästner, P. G. Giarrusso, T. Rendel, S. Erdweg, K. Ostermann, and T. Berger, "Variability-Aware Parsing in the Presence of Lexical Macros and Conditional Compilation," *Proc. ACM SIGPLAN OOPSLA*, 2011, pp. 805–824. doi: 10.1145/2048066.2048128.

[2] A. Antoniadis, N. Filippakis, P. Krishnan, R. Ramesh, N. Allen, and Y. Smaragdakis, "Static Analysis of Java Enterprise Applications: Frameworks and Caches, the Elephants in the Room," *Proc. ACM SIGPLAN PLDI*, 2020, pp. 794–807. doi: 10.1145/3385412.3386026.

[3] M. Chen, T. Tu, H. Zhang, Q. Wen, and W. Wang, "Jasmine: A Static Analysis Framework for Spring Core Technologies," *Proc. IEEE/ACM ASE*, 2022. doi: 10.1145/3551349.3556910.

[4] P. Gafert and TNG Technology Consulting GmbH, "ArchUnit User Guide (v1.4.x)," Technical Documentation & Releases, 2025. [Online]. Available: https://www.archunit.org/userguide/html/000_Index.html; https://github.com/TNG/ArchUnit/releases.

[5] O. Drotbohm and Spring Projects, "Spring Modulith Reference Documentation: Verification (v1.4.x / 2.0.x)," Official Spring Reference, 2025. [Online]. Available: https://docs.spring.io/spring-modulith/reference/verification.html; https://github.com/spring-projects/spring-modulith.

[6] T. Sharma, "Multi-faceted Code Smell Detection at Scale using DesigniteJava 2.0," *Proc. IEEE/ACM MSR*, 2024. doi: 10.1145/3643991.3644881.

[7] R. Mo, Y. Cai, R. Kazman, L. Xiao, and Q. Feng, "Decoupling Level: A New Metric for Architectural Maintenance Complexity," *Proc. IEEE/ACM ICSE*, 2016, pp. 499–510. doi: 10.1145/2884781.2884825.

[8] J. Garcia, I. Ivkovic, and N. Medvidovic, "A Comparative Analysis of Software Architecture Recovery Techniques," *Proc. IEEE/ACM ASE*, 2013, pp. 486–496. doi: 10.1109/ASE.2013.6693106.

[9] T. Zhang, Y. Liang, G. Li, T. Tan, C. Xu, and Y. Li, "Bridge the Islands: Pointer Analysis for Microservice Systems," *Proc. ACM SIGSOFT ISSTA*, 2025. doi: 10.1145/3728896.

[10] G. Granchelli, M. Cardarelli, P. Di Francesco, I. Malavolta, L. Iovino, and A. Di Salle, "MicroART: A Software Architecture Recovery Tool for Maintaining Microservice-Based Systems," *Proc. IEEE ICSAW*, 2017, pp. 24–33. doi: 10.1109/ICSAW.2017.9.

[11] M. I. Rahman, S. Panichella, and D. Taibi, "A Curated Dataset of Microservices-Based Systems," *arXiv preprint arXiv:1909.03249*, 2019. doi: 10.48550/arXiv.1909.03249. https://arxiv.org/abs/1909.03249.

[12] V. Bushong, D. Das, and T. Cerny, "Reconstructing the Holistic Architecture of Microservice Systems Using Static Analysis," *Proc. IEEE/ACM ASE*, 2021. doi: 10.1109/ASE51524.2021.9678749.

[13] S. Schneider and R. Scandariato, "Automatic Extraction of Security-Rich Dataflow Diagrams for Microservice Applications Written in Java," *J. Syst. Softw.*, vol. 202, Art. 111722, 2023. doi: 10.1016/j.jss.2023.111722.

[14] S. Schneider, A. Bakhtin, X. Li, J. Soldani, A. Brogi, T. Cerny, R. Scandariato, and D. Taibi, "Comparison of Static Analysis Architecture Recovery Tools for Microservice Applications," *Empirical Softw. Eng.*, vol. 30, no. 5, Art. 128, 2025. doi: 10.1007/s10664-025-10686-2 (arXiv:2412.08352).

[15] D. Landau, G. Blanken, J. Barbosa, and N. Saurabh, "Retrofitting Service Dependency Discovery in Distributed Systems," *arXiv preprint arXiv:2510.15490*, Oct. 2025. doi: 10.48550/arXiv.2510.15490. https://arxiv.org/abs/2510.15490.

[16] J. von Kistowski, S. Eismann, N. Schmitt, A. Bauer, J. Grohmann, and S. Kounev, "TeaStore: A Micro-Service Reference Application for Benchmarking, Modeling and Resource Management Research," *Proc. IEEE MASCOTS*, 2018, pp. 223–236. doi: 10.1109/MASCOTS.2018.00030.

[17] N. Tsantalis, A. Ketkar, and D. Dig, "RefactoringMiner 2.0," *IEEE Trans. Softw. Eng.*, vol. 48, no. 3, pp. 930–950, Mar. 2022. doi: 10.1109/TSE.2020.3007722.

[18] P. Alikhanifard and N. Tsantalis, "A Novel Refactoring and Semantic Aware Abstract Syntax Tree Differencing Tool and a Benchmark for Evaluating the Accuracy of Diff Tools," *ACM Trans. Softw. Eng. Methodol.*, vol. 34, Art. 40, pp. 40:1–40:63, 2025. doi: 10.1145/3696002.

[19] P. Gauthier, "Aider Repository Map: Tree-sitter and Personalized PageRank for Repository Context," Technical Documentation, 2024. [Online]. Available: https://aider.chat/docs/repomap.html.

[20] Y. Zhang, H. Ruan, Z. Fan, and A. Roychoudhury, "AutoCodeRover: Autonomous Program Improvement," *Proc. ACM SIGSOFT ISSTA*, 2024, pp. 1592–1604. doi: 10.1145/3650212.3680307.

[21] J. Yang, C. E. Jimenez, A. Wettig, K. Lieret, S. Yao, K. Narasimhan, and O. Press, "SWE-agent: Agent-Computer Interfaces Enable Automated Software Engineering," *Adv. Neural Inf. Process. Syst. (NeurIPS)*, 2024. https://arxiv.org/abs/2405.15793.

[22] C. S. Xia, Y. Deng, S. Dunn, and L. Zhang, "Demystifying LLM-Based Software Engineering Agents," *Proc. ACM Softw. Eng. (FSE)*, vol. 2, Art. FSE037, 2025. doi: 10.1145/3715754.

[23] S. Ouyang, W. Yu, K. Ma, Z. Xiao, Z. Zhang, M. Jia, J. Han, H. Zhang, and D. Yu, "RepoGraph: Enhancing AI Software Engineering with Repository-level Code Graph," *Proc. ICLR*, 2025. https://arxiv.org/abs/2410.14684.

[24] X. Liu, B. Lan, Z. Hu, Y. Liu, Z. Zhang, F. Wang, M. Q. Shieh, and W. Zhou, "CodexGraph: Bridging Large Language Models and Code Repositories via Code Graph Databases," *Proc. NAACL*, 2025. https://arxiv.org/abs/2408.03910.

[25] M. R. Chinthareddy, "Reliable Graph-RAG for Codebases: AST-Derived Graphs vs LLM-Extracted Knowledge Graphs," *arXiv preprint arXiv:2601.08773*, Jan. 2026. doi: 10.48550/arXiv.2601.08773. https://arxiv.org/abs/2601.08773.

[26] Moderne and OpenRewrite Contributors, "OpenRewrite Documentation: Lossless Semantic Trees (v8.x)," Technical Documentation & Releases, 2025. [Online]. Available: https://docs.openrewrite.org/concepts-and-explanations/lossless-semantic-trees; https://github.com/openrewrite/rewrite/releases.

[27] D. Pomian, A. Bellur, M. Dilhara, Z. Kurbatova, E. Bogomolov, A. Sokolov, T. Bryksin, and D. Dig, "EM-Assist: Safe Automated ExtractMethod Refactoring with LLMs," *Companion Proc. 32nd ACM FSE*, 2024, pp. 582–586. doi: 10.1145/3663529.3663803.

[28] Y.-S. Xu, F. Lin, J.-Q. Yang, T.-H. Chen, and N. Tsantalis, "MANTRA: Enhancing Automated Method-Level Refactoring with Contextual RAG and Multi-Agent LLM Collaboration," *arXiv preprint arXiv:2503.14340*, Mar. 2025. doi: 10.48550/arXiv.2503.14340. https://arxiv.org/abs/2503.14340.

[29] K. Oueslati, M. Lamothe, and F. Khomh, "RefAgent: A Multi-agent LLM-based Framework for Automatic Software Refactoring," *Proc. IEEE/ACM 48th ICSE*, 2026. doi: 10.1145/3744916.3773153 (arXiv:2511.03153).

[30] I. Bouzenia, P. Devanbu, and M. Pradel, "RepairAgent: An Autonomous, LLM-Based Agent for Program Repair," *Proc. IEEE/ACM 47th ICSE*, 2025, pp. 2188–2200. doi: 10.1109/ICSE55347.2025.00157 (arXiv:2403.17134).

[31] L. Wu, Y. Chen, Z. Yang, P. Xue, and D. Hao, "CausalRepair: Bridging the Causality Gap in Large Language Model-Based Automated Program Repair via Dual-Slicing," Proc. ACM Softw. Eng., vol. 3, no. ISSTA, Art. ISSTA134, Oct. 2026, doi: 10.1145/3832225.

[32] Y. Yang, A. Wu, J. Luo, R. Xuan, Z. Hu, Y. Liu, and Z. Qin, "RepoProbe: Benchmarking Architecture-Aware Repository Comprehension with Checklists," *Proc. 41st IEEE/ACM ASE*, 2026. doi: 10.1145/3832783.3837452 (arXiv:2608.04783).

[33] hello2morrow GmbH, "Sonargraph-Architect User Manual (Standalone Architecture DSL & Cycle Analysis Reference)," Technical Documentation, 2025. [Online]. Available: https://eclipse.hello2morrow.com/doc/standalone/content/index.html.

[34] F. A. Fontana, R. Roveda, and M. Zanoni, "Tool Support for Evaluating Architectural Debt of an Existing System: An Experience Report," *Proc. 31st ACM SAC*, Pisa, Italy, 2016, pp. 1347–1349. doi: 10.1145/2851613.2851963.

[35] D. Wu, F. Mu, L. Shi, Z. Guo, K. Liu, W. Zhuang, Y. Zhong, and L. Zhang, "iSMELL: Assembling LLMs with Expert Toolsets for Code Smell Detection and Refactoring," *Proc. 39th IEEE/ACM ASE*, 2024, pp. 1345–1357. doi: 10.1145/3691620.3695508.

[36] Y. Zhang, C. Liu, Y. Sun, Z. Xu, W. Sun, W. Li, W. Jin, and Y. Liu, "Semantic-Enhanced Automatic Refinement of Architecture Recovery Results Using LLMs," *Proc. IEEE/ACM 48th ICSE*, 2026. doi: 10.1145/3744916.3773114 (arXiv:2607.23774).

[37] W. Ding, R. Mo, C. Wu, and H. Song, "SSAR: A Novel Software Architecture Recovery Approach Enhancing Accuracy and Scalability," *Proc. IEEE/ACM 48th ICSE*, 2026. doi: 10.1145/3744916.3773263.

[38] V. Tzerpos and R. C. Holt, "ACDC: An Algorithm for Comprehension-Driven Clustering," *Proc. 7th WCRE*, 2000, pp. 258–267. doi: 10.1109/WCRE.2000.891477.

[39] R. Terra, M. T. Valente, K. Czarnecki, and R. S. Bigonha, "A Recommendation System for Repairing Violations Detected by Static Architecture Conformance Checking," *Softw. Pract. Exper.*, vol. 45, no. 3, pp. 315–342, Mar. 2015. doi: 10.1002/spe.2233.

[40] Sourcegraph Contributors, "SCIP: SCIP Code Intelligence Protocol Specification & Protobuf Schema," Official Protocol Specification, 2025. [Online]. Available: https://github.com/sourcegraph/scip.

[41] Model Context Protocol Contributors, "Model Context Protocol (MCP) Specification: Streamable HTTP Transport (Revision 2025-11-25)," Official Specification, Nov. 2025. [Online]. Available: https://modelcontextprotocol.io/specification/2025-11-25.

[42] M. M. A. Kabir, X. Wang, and N. Meng, "Detecting Metadata-Related Bugs in Enterprise Applications," Proc. ACM Softw. Eng., vol. 2, no. FSE, Art. FSE053, Jul. 2025, doi: 10.1145/3715772.

[43] M. Chabbi et al., "RPCShield: Defending Microservices Against Cascading Failures," in Proc. ACM SIGOPS Symp. Operating Systems Principles (SOSP '26), Prague, Czech Republic, 2026, doi: 10.1145/3830418.3843878.

[44] C. Sundermann, S. Vill, E. Kuiter, S. Krieter, T. Thüm, and M. Tichy, "Pseudo-Boolean d-DNNF Compilation for Expressive Feature Modeling Constructs," IEEE Trans. Software Engineering (TSE), 2026. (Preprint: arXiv:2505.05976v1, May 2025)

[45] X. Jiang et al., "PRAXIS: Graph-Grounded Tacit Knowledge for Domain Coding Agent," in Proc. IEEE/ACM Int. Conf. Software Engineering (ICSE '27), 2027. (Preprint: arXiv:2608.19784v2, Nov. 2026)

[46] Y. Xu, J. Yang, and T.-H. Chen, "SWE-Refactor: A Repository-Level Benchmark for Real-World LLM-Based Code Refactoring," arXiv:2602.03712v1 [cs.SE], Feb. 2026.

[47] W. Oh, M. Pradel, and H. Oh, "Prompt Less, Infer More: Static Analysis-Guided LLM Type Annotation for Python," in Proc. IEEE/ACM Int. Conf. Software Engineering (ICSE '27), 2027. (Preprint: arXiv:2610.41617v1, Oct. 2026)
