# ĐÁNH GIÁ HIỆU NĂNG VÀ SO SÁNH KHOA HỌC HỆ THỐNG EVO TRONG PHÂN TÍCH KIẾN TRÚC VÀ SỬA LỖI TỰ ĐỘNG

*Empirical Performance and Unbiased Scientific Comparison of Evo for Architecture Intelligence and Verified Software Evolution*

**ĐẠI HỌC QUỐC GIA TP. HỒ CHÍ MINH — TRƯỜNG ĐẠI HỌC CÔNG NGHỆ THÔNG TIN** — Báo cáo Đánh giá Thực nghiệm & So sánh Khoa học (Cập nhật Thực đo 30/11/2026)  
`evo` (`87c92a0` + working tree, `JDK 21`) | Windows 11 (`i5-14400F`, `31.79 GB`) & Docker | `47` tài liệu (`2000–2027`) & `17+4` repository chuẩn

> **Tóm tắt —** Báo cáo đánh giá độc lập **Evo** tại mốc `87c92a0` đối chiếu `47` tài liệu (`2000–2027`). Evo hợp nhất `SYNTAX_FAST`/`FULL`, `Projected #SAT`, `Spring 7`, `Fail-Close RPC`, `SARIF`, `MCP` (`2025-11-25`) và sandbox `4-JDK`. Báo cáo ghi nhận đủ tiến bộ thực đo (`8.46 s` *Shopizer*, `50/50` Boot `3.4`, `5,000/5,000` `#SAT`), `4` lỗi hợp đồng mới và phần thiếu kiểm chứng ngoài.

**Từ khóa:** Evo, Projected #SAT (d-DNNF), Architecture Recovery (strict vs dfd-export), SYNTAX_FAST & 3-Way Timing, MCP (2025-11-25) & SARIF, Multi-JDK Sandbox.

---

## Chương 1. Kiến trúc và Cơ chế Cốt lõi của Evo

### 1.1. Bài toán phân mảnh công cụ và pipeline 5 giai đoạn của Evo

Công cụ phân tích kiến trúc thường tách rời: phân tích `Dependency Injection (DI)` cần `.war` biên dịch cho một cấu hình đơn; khôi phục microservice chỉ phủ `Java`; tác nhân LLM thiếu đồ thị `SHA-256` tất định và cô lập máy chủ. **Evo** hợp nhất toàn trình qua **pipeline 5 giai đoạn** (Hình 1.1):

- **Giai đoạn 1 — Thu nhận & Mô hình build:** Nạp mã nguồn vào `Content-Addressed Storage (CAS)` với `--build=off`, đọc thụ động `Maven`/`Gradle`, Compose, Kubernetes, YAML và sinh stub `PASSIVE` khi thiếu build.
- **Giai đoạn 2 — Ngữ nghĩa đa chế độ & `SAT`:** Tách chế độ `SYNTAX_FAST` và `FULL`; chạy `JavaParser`, `ASM`, `Spring 7 BeanRegistrar`, `Tree-sitter`/`Protobuf`, `SCIP` [40] và `COI + PB-CDCL + Projected d-DNNF`.
- **Giai đoạn 3 — Xuất bản `SKG` (`strict` vs `dfd-export`):** Dựng `Software Knowledge Graph` `SHA-256` trên `SQLite WAL` phân mảnh, tính `Fail-Close RPC`, `JSpecify`, `Tarjan SCC`, `DSM`, `Vertical Trace` 8 tầng và `Score`.
- **Giai đoạn 4 — `GraphRAG`, `MCP` & `22 Recipes`:** Phục vụ `28` công cụ / `8` tài nguyên / `3` prompt qua `Streamable HTTP MCP` (`2025-11-25`) [41], giữ `TacitMemoryStore` cách ly và sinh bản vá hybrid `OpenRewrite` [26].
- **Giai đoạn 5 — Kiểm chứng `Sandbox` đa JDK:** Chọn kiểm thử `SKG-RTS`, kiểm tra thuần túy AST, chặn tụt `QMOOD` và xác nhận `Negative Control` trong container `JDK 8/11/17/21` / `QEMU` / `Hyper-V`.

![Hình 1.1: Pipeline 5 giai đoạn của Evo tích hợp chế độ SYNTAX_FAST/FULL, ASM Projected #SAT, Fail-Close RPC, MCP (28/8/3) và Sandbox 4-JDK.](assets/evo-report/fig1_system_overview.png)

*Hình 1.1. Pipeline 5 giai đoạn của Evo tích hợp chế độ SYNTAX_FAST/FULL, ASM Projected #SAT, Fail-Close RPC, MCP (28/8/3) và Sandbox 4-JDK.*

### 1.2. Bốn cơ chế kỹ thuật cốt lõi và phạm vi bảo đảm

- **Tách tầng chứng cứ `strict` vs `dfd-export` & `SYNTAX_FAST`/`FULL`:** Chế độ `strict` bảo toàn chứng cứ mã nguồn trực tiếp; `dfd-export` chỉ là tầng chiếu DFD tùy chọn, còn `SYNTAX_FAST` đánh đổi độ sâu Java để đạt tốc độ cao.
- **`ASM` + `COI` + `PB-CDCL` + `Projected #SAT` (Hình 1.2a):** Hạ biểu thức `SpEL` hai phía thành Pseudo-Boolean [44], biên dịch `d-DNNF` chiếu biến môi trường (`#∃Y. Φ(E,Y)`) và suy diễn chế độ proxy AOP `JDK`/`CGLIB` [3].
- **Đồ thị `SHA-256`, `SCIP` & cách ly trí nhớ AI (`Quarantine`):** Phân mảnh `SQLite WAL` khử lỗi kích thước hàng `Shopizer`, gắn `SCIP` (`81,011 occ/s`) [40], `SARIF PR` và giữ `TacitMemoryStore` không làm đổi băm chuẩn.
- **Vòng sửa lỗi khép kín & `MCP` bảo mật (Hình 1.2b):** Cổng `MCP` (`2025-11-25`, `28` công cụ) [41] ẩn `15/15` mẫu bí mật và chặn `Origin` lạ (`403`); bản vá qua `javac`, kiểm tra AST và xác nhận `4-JDK`.

![Hình 1.2: Hai cơ chế cốt lõi của Evo: (a) Suy diễn ASM COI-PB-CDCL + Projected d-DNNF và (b) Vòng sửa lỗi kiểm chứng Sandbox 4-JDK.](assets/evo-report/fig2_sat_and_repair.png)

*Hình 1.2. Hai cơ chế cốt lõi của Evo: (a) Suy diễn ASM COI-PB-CDCL + Projected d-DNNF và (b) Vòng sửa lỗi kiểm chứng Sandbox 4-JDK.*

## Chương 2. Phương pháp Thực nghiệm, Phân rã 3 Chế độ Thời gian và Mở rộng

### 2.1. Testbed Environment, Windows vs Linux và kiểm soát tính toàn vẹn

Thực nghiệm tại mốc `87c92a0` tách biệt rõ môi trường **Windows 11 Pro** (`evo-workbench.jar`, `n=5` với I/O `NTFS`/Defender) và **Linux Docker `overlayfs`** (`WSL2`, `n=5`, không mount `-v` host) theo Bảng 2.1. Số liệu công bố chính thức vẫn yêu cầu chạy lặp trên **Linux Ubuntu LTS** vật lý.

**Bảng 2.1.** Cấu hình Testbed Environment, phân biệt Windows vs Linux và kết quả kiểm chứng nền (30/11/2026)

| Thành phần | Thông số phần cứng / môi trường | Giao thức kiểm soát & Kết quả xác minh |
| :--- | :--- | :--- |
| Phần cứng & Runtime | `Intel Core i5-14400F` (`10C/16T`), `31.79 GB` RAM | `JDK 21.0.12.1 LTS`, `Maven 3.9.16`; không chạy tải nền |
| Windows 11 Host (`n=5`) | `evo-workbench.jar` (mốc `4ae240c` / `87c92a0`) | Chế độ `SYNTAX_FAST` (`PetClinic`, `Shopizer`, `Boutique`); có nhiễu NTFS |
| Linux Docker `overlayfs` | `Docker 29.9.3` WSL2 (`evo-workbench-online`) | `17/17` `microSecEnD`; `ewolff` `n=5`; `4/4` `JDK 8/11/17/21`; cần Ubuntu LTS |
| Kiểm thử & Sạch mã nguồn | `54/54` Spring Oracle + `47/47` Python suite | Audit `803` tệp (`92+9` luật): **`0` rò rỉ**; `cli/target/evo.jar` đóng băng tính năng |

*Ghi chú: Toàn bộ phép đo `n=5` mới dùng artifact JSON kiểm chứng trực tiếp trên máy chủ Windows 11 và Docker; `cli` giữ nguyên phạm vi đóng băng tính năng mới theo quyết định `2026-11-27`.*

### 2.2. Phân rã 3 chế độ thời gian (3-Way Timing, n=5) và khả năng mở rộng

Bảng 2.2a tách chặt **`Cold Run`**, **`Warm NO_CHANGE`** và **`Warm 1-File Edit`** ở `n=5` lần lặp (`Median ± IQR`, đối chiếu `SHA-256` với `Cold on Edited`). Bảng 2.2b và Hình 2.1 tóm tắt độ mở rộng từ `127` LOC tới `794,217` LOC.

**Bảng 2.2a.** Phân rã 3 chế độ thời gian (n=5 Median ± IQR) và kiểm chứng SHA-256 (30/11/2026)

| Repository (Chế độ / Môi trường) | Cold Run | Warm NO_CHANGE | Warm 1-File Edit | Cold Edited | SHA-256 Parity | Trạng thái & Ghi chú |
| :--- | ---: | ---: | ---: | ---: | :---: | :--- |
| `Spring PetClinic` (`SYNTAX_FAST`, Win `n=5`) | 0.93 s ± 0.06 | 0.56 s (1.68×) | 0.92 s (1.02×) | 0.95 s | 5/5 / **5/5 PASS** | Hết lệch edit; không phân giải Java sâu |
| `Spring PetClinic` (`FULL`, Win CLI)<sup>a</sup> | 7.50 s | 1.64 s (4.57×) | 7.48 s (1.00×) | 6.70 s | PASS / **PASS** | Đo hậu Phase 4; `spring-context` hết drift |
| `Shopizer` (`SYNTAX_FAST`, Win `n=5`) | 8.46 s ± 1.15 | 6.51 s (1.30×) | — (2-way) | — | 5/5 / — | Nhanh hơn **10.4×** (vs `88.14 s`); hết lỗi row |
| `Online Boutique` (`SYNTAX_FAST`, Win `n=5`) | 1.58 s ± 2.29 | 1.39 s (1.13×) | — (`1.30 s` `dfd`) | — | 5/5 / — | `core leaf F1=0.720`; `14/16` RPC (`FULL`) |
| `ewolff/microservice` (`FULL`, Docker `n=5`)<sup>b</sup> | 24.87 s ± 10.56 | 2.81 s (8.84×) | 11.74 s (2.12×) | 18.18 s | 5/5 / **5/5 PASS** | `WSL2 overlayfs`; phân tích thật `17.73->9.48 s` |
| `TeaStore` (`FULL`, Win CLI `strict`) | 19.86 s | 2.02 s (9.85×) | 14.67 s (1.35×) | 21.34 s | PASS / **PASS** | `48` EP (`28` JAX-RS + `20` Servlet); khử trùng `7` svc |
| `Shopizer` (`FULL`, Docker `5.5 GB`)<sup>b</sup> | 257.46 s | 51.16 s (5.03×) | — (2-way) | — | PASS / — | `406,588` nút, `10,120` cond, `48,296` gaps |

*<sup>a</sup> Lỗi lệch `spring-context` khi `Warm 1-File Edit` trên *PetClinic* đã được khắc phục ở cả `FULL` (`7.48 s`) lẫn `SYNTAX_FAST` (`n=5`, `5/5` parity); *PetClinic* chỉ sửa thêm 1 phương thức `private` nên phần tiết kiệm thực tế `1.02×`.*  
*<sup>b</sup> Đo trên Docker WSL2 (`24.87 s` Cold vs `11.74 s` Edit, `5/5` `SHA-256`); số liệu *Shopizer* `8.46 s` và *PetClinic* `0.93 s` ở `SYNTAX_FAST` chủ ý bỏ qua phân giải kiểu Java sâu.*

**Bảng 2.2b.** Hiệu năng mở rộng lịch sử ở chế độ FULL từ 127 LOC đến 794,217 LOC (đối chiếu độ lớn đồ thị)

| Repository mục tiêu | Stack | Tệp; LOC | Nodes; Edges | Cycles; Score | Cold (s) | Warm / Load | Graph Size |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| `C10K Network Service` | Java 21 | 3; 127 | 318; 198 | 0; 100.0 | 4.74 | 2.09 s (2.26×) | 0.57 MB |
| `ChatServer Microservices` | Spring, gRPC | 23; 883 | 4,332; 1,953 | 2; 91.02 | 38.51 | 20.21 s (1.91×) | 15.97 MB |
| `Dorm Trading Platform` | Spring, React | 69; 11,631 | 33,603; 25,136 | 2; 88.37 | 44.18 | 33.10 s (1.33×) | 69.12 MB |
| `Business-Ops Platform` | Python, JS | 86; 31,303 | 23,358; 26,640 | 0; 93.75 | 32.76 | 20.40 s (1.61×) | 47.19 MB |
| `OWASP Dependency-Track`<sup>a</sup> | Java 21 (60m) | 2,198; 415,568 | 444,850; 106,663 | 18; WITHHELD | 1,089.45 | 4.38 s (load) | 919.22 MB |
| `MP-Manager`<sup>a</sup> | Java/Kt/C++ | 3,891; 794,217 | 2,223,962; 899,223 | —; WITHHELD | 843.22 | **0.10 s** (104 ms) | 4.01 GB |

*<sup>a</sup> Hai repository lớn minh họa giới hạn mở rộng lịch sử chế độ `FULL` (`CAS`/`SQLite` load `4.38 s` và `104 ms`); `ThingsBoard` (`1.95M` LOC) vẫn chờ chạy kiểm chứng mở rộng.*

- **Đột phá tốc độ ở `SYNTAX_FAST` & sửa triệt để 3 lỗi v7:** *Shopizer* rút từ `257.46 s` (`Docker FULL`) / `88.14 s` (bản nhanh đầu) xuống **`8.46 s` Cold (`n=5`)**, đồng thời đóng dứt điểm lỗi sập `64 MB` SQLite và lỗi lệch `spring-context` trên *PetClinic*.
- **Khác biệt thực chất của `Warm 1-File Edit` trên Docker (`n=5`):** Trên `ewolff/microservice`, `Warm NO_CHANGE` đạt `8.84×` (`2.81 s`), còn `Warm 1-File Edit` thật đạt **`2.12×` (`11.74 s` vs `24.87 s` Cold)** với `5/5` khớp `SHA-256`; chế độ `SYNTAX_FAST` còn thiếu phép đo thay đổi liên mô-đun.

![Hình 2.1: Đường cong mở rộng chế độ FULL theo LOC (trái) và Phân rã 3 chế độ thời gian n=5 Cold Run / Warm NO_CHANGE / Warm 1-File Edit (phải).](assets/evo-report/fig4_scalability_analysis.png)

*Hình 2.1. Đường cong mở rộng chế độ FULL theo LOC (trái) và Phân rã 3 chế độ thời gian n=5 Cold Run / Warm NO_CHANGE / Warm 1-File Edit (phải).*

## Chương 3. So sánh Toàn diện với các Công trình Khoa học Liên quan (2000–2027)

### 3.1. Ma trận năng lực trên 10 tiêu chí kỹ thuật (2000–2027)

Evo được đối chiếu hệ thống với `47` tài liệu (`2000–2027`, gồm `SCIP` [40], `MCP` [41] và `6` bài `2025–2027` mới đọc toàn văn [42–47]) trên `10` tiêu chí (Bảng 3.1). `JackEE` thuộc **PLDI 2020** [2]; benchmark **EMSE 2025** [14] đánh giá `17` ứng dụng `microSecEnD`.

**Bảng 3.1.** Ma trận năng lực trên 10 tiêu chí kỹ thuật: Evo so với các công trình tiêu biểu (2000–2027)

| Hệ thống / Công trình | Không Build | Đa ngôn ngữ | Spring SAT | Micro-svc | Symbol SKG | Debt / Evol. | Graph-RAG | Sửa lỗi | Sandbox | SHA-256 |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **Evo** (`87c92a0`, `strict`/`dfd`) | ✓ | ✓ | ✓ | (✓) | ✓ | ✓ | ✓ | (✓) | ✓ | ✓ |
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

*Ký hiệu chuẩn IEEE/ACM (ICSE, FSE, TSE, EMSE 2025): `✓` = Hỗ trợ đầy đủ; `(✓)` = Hỗ trợ theo phạm vi (`Evo` tách rõ `strict`/`dfd-export` nhưng Microservice mới kiểm chứng holdout hồi cứu và Sửa lỗi mới đo ma trận `4-JDK` cục bộ); `—` = Không hỗ trợ.*

- **Chuyên biệt hóa của 47 công trình đối chiếu:** Từng trục vẫn do các hệ thống chuyên sâu dẫn đầu: `JackEE`/`Jasmine`/`MeCheck` [2, 3, 42], `Code2DFD`/`Micans`/`RPCShield` [9, 13, 43], `SemRef`/`SSAR` [36, 37] và `CausalRepair`/`RefAgent`/`SWE-Refactor` [29, 31, 46].
- **Vị thế trung thực của Evo (`8` đầy đủ, `2` theo phạm vi):** Evo tích hợp trọn vòng từ `--build=off` tới `Projected #SAT`, `MCP 2025-11-25` [41] và `Sandbox 4-JDK`, nhưng giữ `(✓)` tại Microservice và Sửa lỗi vì chưa chạy xong tập mù mới và chiến dịch sửa lỗi ngoài.

### 3.2. So sánh trực tiếp trên Microservice (`strict` vs `dfd-export`) và Thống kê ghép cặp

Số liệu *Online Boutique*, *TeaStore* (`28` JAX-RS + `20` Servlet, khử trùng lặp về `7` dịch vụ) và `5` repository `EMSE '25` [14] được tổng hợp ở Bảng 3.2a. Bảng 3.2b và Hình 3.1 đối chiếu toàn bộ `17/17` ứng dụng `microSecEnD` (kèm kiểm định **Wilcoxon–Holm** và tách `10/7` hồi cứu).

**Bảng 3.2a.** Kết quả thực đo tách biệt strict vs dfd-export trên 7 repository chuẩn và kiểm định cặp 17/17

| Repository / Thống kê ghép cặp | Profile | Comp. (F1) | Conn. (F1) | Endp. (F1) | Overall uF1 | Cold / Warm NC | Speedup |
| :--- | :---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `spring-petclinic-microservices` (Maven) | `strict` · `dfd` | 0.9167 · 0.9600 | 0.2642 · 0.8525 | 9/10 (0.8571) | 0.5510 · 0.8785 | 52.4 s · 1.75 s | 29.95× |
| `sqshq/piggymetrics` (Maven) | `strict` · `dfd` | 0.9375 · 1.0000 | 0.4571 · 0.9867 | 6/10 (0.6667) | 0.6167 · 0.9449 | 91.0 s · 1.70 s | 53.64× |
| `ewolff/microservice` (Maven) | `strict` · `dfd` | 0.9231 · 1.0000 | 0.5714 · 1.0000 | 12/15 (0.8889) | 0.7869 · 0.9552 | 36.1 s · 1.42 s | 25.48× |
| `microservices-basics-spring-boot` (Gradle) | `strict` · `dfd` | 0.9167 · 0.9600 | 0.2553 · 0.9355 | 7/8 (0.9333) | 0.5581 · 0.9412 | 53.2 s · 1.62 s | 32.83× |
| `blog-microservices` (Gradle) | `strict` · `dfd` | 0.8824 · 0.9143 | 0.5600 · 0.9195 | 10/10 (1.0000) | 0.7132 · 0.9296 | 36.1 s · 1.53 s | 23.54× |
| **Gộp 5 EMSE '25** (`3M + 2G`) | `strict` (u · m) | 0.9134 · 0.9153 | 0.4211 · 0.4216 | 0.8713 · 0.8692 | 0.6397 · 0.6452 | 10/10 SHA-256 | 23.5–53.6× |
| **Gộp 5 EMSE '25** (`3M + 2G`) | `dfd-export` (u · m) | 0.9624 · 0.9669 | 0.9325 · 0.9388 | 0.8713 · 0.8692 | 0.9284 · 0.9299 | 10/10 SHA-256 | 22.7–46.5× |
| *Online Boutique* (5 langs + Proto) [15] | `strict` · `dfd` | 0.7200<sup>a</sup> (`leaf`) | 0.9091 · 0.8108 | — (66 RPCs) | 0.9333 (RPC) | 1.58 s · 1.39 s (`FAST`) | 6.49× (`FULL`) |
| *TeaStore* (JAX-RS + Servlet) [16] | `strict` · `dfd` | 7 dịch vụ (`dedup`)<sup>b</sup> | 29 · 45 edges | 48 EP (28+20) | Score 86.20 | 19.86 s · 2.02 s | 9.85× |

*<sup>a</sup> *Online Boutique*: đã sửa khử trùng lặp `cartservice` (`3→1`), `core leaf F1 = 0.7200` (`9/12 TP`, `4 FP`, `3 FN`; `0.7407` với tùy chọn `14`); `INVOKES_RPC` `14/16` (`0.9333` `strict`); `SYNTAX_FAST` (`n=5`) `1.58 s` Cold / `1.39 s` Warm.*  
*<sup>b</sup> *TeaStore*: đã sửa khử trùng `28` mục build/infra thành `7` dịch vụ, giữ nguyên `48` endpoint (`28` JAX-RS + `20` Servlet).*

**Bảng 3.2b.** So sánh đối đầu trực tiếp trên 17/17 microSecEnD (Wilcoxon–Holm & tách 10/7), Online Boutique và TeaStore (chữ đậm = dẫn đầu nhóm)

| Corpus / Repository | Hệ thống | Comp. uF1 (↑) | Comp. mF1 (↑) | Conn. uF1 (↑) | Conn. mF1 (↑) | Endp. uF1 (↑) | Runtime (↓) |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| EMSE '25 (17/17)<sup>a</sup> | **Evo** (`dfd-export`, Linux)<sup>b</sup> | 0.9632 | 0.9617 | **0.9266** | **0.9343** | — | 47.8 s |
| EMSE '25 (17/17)<sup>a</sup> | **Evo** (`strict`, Linux) | 0.9204 | 0.9123 | 0.4733 | 0.4998 | — | 48.8 s |
| EMSE '25 (17/17)<sup>a</sup> | code2DFD (17/17) [13, 14] | **0.9753** | **0.9762** | 0.8852 | 0.8930 | 0.6641 | 7.3 s |
| EMSE '25 (17/17)<sup>a</sup> | MicroDepGraph (10/17) [11, 14] | 0.8660 | 0.8641 | 0.6685 | 0.6512 | — | 1.5 s |
| EMSE '25 (17/17)<sup>a</sup> | attack-graph-gen (12/17) [14] | 0.8013 | 0.8165 | 0.5455 | 0.5526 | — | — |
| EMSE '25 (17/17)<sup>a</sup> | RAD (13/17) [14] | — | — | — | — | **0.7895** | **<1.0 s** |
| EMSE '25 (17/17)<sup>a</sup> | RAD-source (17/17) [14] | — | — | 0.0357 | 0.0551 | 0.6693 | **<1.0 s** |
| EMSE '25 (17/17)<sup>a</sup> | Prophet (17/17) [12, 14] | 0.2348 | 0.2182 | 0.0205 | 0.0418 | 0.0000 | **<1.0 s** |
| Online Boutique (5 langs)<sup>c</sup> | **Evo** (`strict`, Static) | 0.7200 | — | 0.9091 | — | — | 1.58 s (`FAST`) |
| Online Boutique (5 langs)<sup>c</sup> | **Evo** (`dfd-export`, Static) | 0.7200 | — | 0.8108 | — | — | 1.30 s (`FAST`) |
| Online Boutique (5 langs)<sup>c</sup> | Ripple eBPF (Runtime) [15] | **1.0000** | — | **1.0000** | — | — | Live K8s |
| Online Boutique (5 langs)<sup>c</sup> | Java-Only Static [9, 13, 14] | — | — | 0.0000 | — | — | — |
| TeaStore (JAX-RS)<sup>d</sup> | **Evo** (`strict`, Live) | — | — | — | — | 48 EP | **19.86 s** |
| TeaStore (JAX-RS)<sup>d</sup> | **Evo** (`dfd-export`, Live) | — | — | — | — | 48 EP | 21.52 s |

*<sup>a</sup> `uF1` = `Micro-Average F1`, `mF1` = `Macro-Average F1`. `Evo[dfd-export]` thắng cặp `strict` trên `17/17` ứng dụng (`conn_f1` trung vị `+0.4375`, Wilcoxon–Holm `p = 6.104e-5`, Cliff `delta = +0.9516`, `RDP = 0.9263`; `comp_f1` `p = 0.004969`, `delta = +0.4533`).*  
*<sup>b</sup> Lưu ý phương pháp: CSV dùng mẫu số chuẩn hóa `179/383` (ground truth gốc `182/385`), `17/17` đều `PARTIAL` (`387–1,947` gap), và chia `10/7` (`holdout` `conn_f1 = 0.9236`, chênh `+0.0047`) chỉ là kiểm độ nhạy hồi cứu dù `0/803` tệp rò rỉ. Bài *Micans* [9] (`94.9% R / 99.8% P` RPC) và *RPCShield* [43] (`3,842` ca ở Uber) chạy trên tập riêng nên chưa ghép cùng hàng.*  
*<sup>c</sup> *Online Boutique* (`12` dịch vụ, `16` cạnh [15]): `Ripple eBPF` thắng (`1.0000`) nhờ runtime; `Evo[strict]` (`0.9091`) thắng `dfd-export` (`0.8108`) và công cụ Java-only (`0.0000`).*  
*<sup>d</sup> *TeaStore* (`7` dịch vụ [16]): `Evo` trích xuất `48` endpoint (`28` JAX-RS + `20` Servlet) và khử trùng lặp thành phần về `7` dịch vụ.*

- **Ý nghĩa thống kê & sạch mã nguồn:** Kiểm định cặp `17/17` xác nhận lợi thế thực của tầng `dfd-export` (`p_adj = 6.104e-5`, Cliff `delta = +0.9516`) và loại bỏ chuỗi `redis-cart` (`0/803` tệp vi phạm).
- **Giới hạn đối chiếu công bằng:** `code2DFD` [13] vẫn thắng tốc độ (`7.3 s` vs `47.8 s`) và **COMP (`0.9753`/`0.9762`)**; *RAD* thắng **ENDP (`0.7895`, `<1 s`)**; còn tập holdout mới hoàn toàn và `Micans` [9] chưa chạy ngoài.

![Hình 3.1: So sánh đối đầu trực tiếp trên 17/17 microSecEnD (đã hiệu đính FP), 5-repo Windows, Online Boutique, TeaStore và Shopizer SYNTAX_FAST.](assets/evo-report/fig3_head_to_head_accuracy_runtime.png)

*Hình 3.1. So sánh đối đầu trực tiếp trên 17/17 microSecEnD (đã hiệu đính FP), 5-repo Windows, Online Boutique, TeaStore và Shopizer SYNTAX_FAST.*

### 3.3. Spring Conditional DI (Projected #SAT), Metadata, Architectural Debt và Tiến hóa

Đợt nâng cấp mới đóng trọn phần thiếu oracle giả lập bằng kiểm chứng trực tiếp trên **`spring-boot-autoconfigure-3.4.0.jar`** (`ApplicationContextRunner`), `5,000` mô hình **Theorem 1 `#SAT`** và hỗ trợ `Spring 7`/`JSpecify` (Bảng 3.3a, 3.3b).

**Bảng 3.3a.** So sánh Phân tích Tĩnh Java, Spring Conditional DI (Projected #SAT), Metadata và Bytecode (chữ đậm = dẫn đầu nhóm)

| Benchmark / Miền phân tích | Hệ thống | Đầu vào | Độ chính xác / Độ phủ (↑) | Lỗi / Sai lệch (↓) | Ghi chú định lượng & Giới hạn |
| :--- | :--- | :--- | ---: | ---: | :--- |
| PetClinic Config B (220 calls) | **Evo** | Source + 89 JARs | **100.0%** | **0** | 220/220 calls; 0 lỗi span |
| PetClinic Config B (220 calls) | OpenRewrite v8.87.7 [26] | LST + 89 JARs | **100.0%** | 89 | 220/220 calls; 89 lỗi span |
| PetClinic Config A (JDK-only) | **Evo** | Source + JDK | 52.73% | **0** | 116/220 calls; giữ 0 lỗi span |
| PetClinic Config A (JDK-only) | OpenRewrite v8.87.7 [26] | LST + JDK | **56.36%** | 57 | 124/220 calls; thắng Config A |
| Java 21 Generic Microfixture | **Evo** | Source + JDK | 85.71% | — | 6/7 calls (chained generic) |
| Java 21 Generic Microfixture | OpenRewrite v8.87.7 [26] | LST + JDK | **100.0%** | — | 7/7 calls; thắng chained generic |
| Spring Boot 3.4 JAR Oracle<sup>a</sup> | **Evo** (`COI + PB-CDCL + #SAT`) | Real Boot 3.4 JAR | **100.0%** (`50/50`) | **0 / 0** | 16/415 configs, 59 worlds, 57 beans (`7` opaque); +309 synth |
| Projected `#SAT` Equivalence<sup>a</sup> | **Evo** (`SlicedDdnnfCompiler`) | 5,000 seeded graphs | **100.0%** (`5,000/5,000`) | **0** | 1,955 ms; 542/542 Boot 3.5 slices (`469.7 ms`); Spring 7 & JSpecify |
| Expressive Feature Models | Sundermann PB d-DNNF (TSE '26) [44] | 18,942 + 2,700 FM | **98.4%** (`vs 42.6% d4`) | — | Mở rộng nhóm 5,000 biến vs CNF 13; 0/2 monolithic >10m |
| Spring/JUnit Metadata Rules | MeCheck RSL (FSE '25) [42] | XML + Anno + Java | **77.0%** (`117/152`) | 35 FP / 2 FN | 98% F1 lỗi cấy; RegEx `isLibraryClass` gây 100% FP/FN |
| Bytecode Points-to & AOP | Jasmine (ASE '22) / JackEE (PLDI '20) [2, 3] | Compiled Spring WAR | **96.95%** (`Jas` F1) | 12 leaks | Thắng JackEE `78.91%`; sập row Shopizer 55k class; 1 cấu hình |
| Cross-Service Points-to & RPC | Micans (ISSTA '25) / RPCShield [9, 43] | Tai-e / Go+Java | **94.9% R / 99.8% P** | <5% FPR | Micans 70.8% MBC; RPCShield `3,842` ca ở Uber (6,000+ svc) |

*<sup>a</sup> `T4` Oracles `54/54` PASS (`-Xmx2048m`): kiểm định trên `16/415` cấu hình chọn lọc của `Boot 3.4.0` (`50/50` non-opaque khớp `ApplicationContextRunner`, `0` False-MUST/False-NEVER); cần mở rộng mẫu số sang trọn bộ `415` cấu hình và `70` repo `MeCheck` [42].*

**Bảng 3.3b.** So sánh Architectural Debt, Phân cụm, Kiểm tra Kiểu tĩnh và Tiến hóa Kiến trúc

| Hệ thống / Công trình | Đầu vào | Chỉ số Architectural Debt & Policy | Tiến hóa / Khôi phục | Định lượng công bố / Phạm vi nổi bật |
| :--- | :--- | :--- | :--- | :--- |
| **Evo** (SKG + DSM + SCIP + JSpecify) | Source + JAR + SCIP | Tarjan SCC, DSM, DRH, Projected #SAT, JSpecify | Fail-Close RPC cascade, Leiden, Vertical Trace | SCIP 81,011 occ/s; 4-svc cascade depth=3 (unit); 10k nodes 79.1 ms |
| DV8 (ICSE '16) / DesigniteJava [6, 7] | DSM + Git / Java | Decoupling Level (DL), DRH, smell đa tầng | Modularity Violations, khai phá đa commit | 129 dự án; giảm 46% thời gian đa commit; 1 cấu hình |
| ArchUnit / Modulith / Sonargraph [4, 5, 33, 34] | JVM .class + Source | FreezingArchRule, DDD, Architecture DSL, NCCD | Đóng băng vi phạm CI, virtual refactor | Kiểm thử CI rất nhanh; gắn một cấu hình biên dịch |
| RefactoringMiner 2.0/3.0 [17, 18] | Git AST Diff | Không chấm điểm Architectural Debt | Khai phá >100 loại tái cấu trúc & AST diff | 98.9%–99.6% P; 97.9%–98.6% R; 87.9% AST diff |
| SemRef / SSAR (ICSE '26) [36, 37] | Source + LLM | Phân cụm mô-đun kiến trúc (vs [8, 38]) | Tinh chỉnh phân cụm ngữ nghĩa LLM + Leiden | SemRef nâng MoJoFM 0.3935 → 0.6684 (+118.57%); 77.6 vs SSAR 63 |
| SALT (ICSE '27) [47] / iSMELL [35] | Source + Static + LLM | Lọc chữ ký `(F, B_s, B_w)` & code smell | Gán kiểu Python / tái cấu trúc smell | SALT đạt **93.09%** (`GPT-5.5`), cắt 72.8%–78.5% chi phí; iSMELL `75.17%` F1 |

*Ghi chú: Evo mở rộng thêm kiểm tra null `JSpecify`, `Spring 7 BeanRegistrar`, luật đồng nhất metadata [42] và lan truyền lỗi `Fail-Close RPC` [43], nhưng các bộ mới chưa đo trên `ArchStudio`/`Hadoop`/`MeCheck 70` ngoài.*

- **Vượt qua hạn chế oracle giả lập ở bản trước:** Động cơ `Spring SAT` đã chạy đối chứng với `ApplicationContextRunner` thật trên `spring-boot-autoconfigure-3.4.0.jar` (**`50/50`** non-opaque khớp) và chứng minh tương đương **`5,000/5,000`** biến chiếu `#SAT` (`0` sai lệch).
- **Giới hạn còn mở:** Mẫu số `Boot 3.4` mới kiểm tra `16/415` cấu hình (`7` ca opaque), còn `Fail-Close RPC` [43] và luật đồng nhất metadata [42] mới có kiểm thử đơn vị — chưa đối chuẩn trên `70` repo của `MeCheck` hay chuỗi thực nghiệm của `RPCShield`.

### 3.4. Graph-RAG trên Shopizer, Giao thức AI4SE/MCP, Sửa lỗi và Cô lập Máy chủ

Bảng 3.4 đối chiếu lập chỉ mục `Shopizer` (`1,210` `.java`, `115,149` LOC) [25] với dữ liệu `SYNTAX_FAST` mới (`8.46 s`), đồng thời tách giao thức sửa lỗi ngoài (`SWE-bench`/`Defects4J`/`SWE-Refactor`) [29, 31, 46]. Bảng 3.5 đối chiếu cô lập máy chủ, `MCP` [41] và tính tất định `SHA-256`.

**Bảng 3.4.** So sánh Graph-RAG Indexing (Shopizer) và Sửa lỗi Tự động tách biệt giao thức (chữ đậm = dẫn đầu nhóm)

| Benchmark / Giao thức | Hệ thống | Cơ chế Ngữ cảnh & Sửa lỗi | Kết quả Chính (↑) | Chi phí / Thời gian (↓) | Giao thức Kiểm chứng & Ghi chú |
| :--- | :--- | :--- | ---: | ---: | :--- |
| Graph-RAG Index (Shopizer)<sup>a</sup> | **Evo** (`SYNTAX_FAST`, Win `n=5`) | Tree-sitter + SQLite chunked | `5/5` parity (0 drop) | 8.46 s (6.51 s W) | Nhanh **10.4×** (vs `88.14 s`); chưa chấm 15-Q LLM |
| Graph-RAG Index (Shopizer)<sup>a</sup> | **Evo** (`FULL`, Linux Docker) | SKG + JavaParser + ASM SAT | PARTIAL (406k nút) | 257.46 s (51.16 s W) | 10,120 cond; CLI Win hết lỗi row 64 MB |
| Graph-RAG Index (Shopizer)<sup>a</sup> | Chinthareddy DKB (2026) [25] | Tree-sitter shallow AST | **15/15** (`Q&A`) | **2.81 s** | 1,158 nút; 0 bỏ sót; 10.51 s/query |
| Graph-RAG Index (Shopizer)<sup>a</sup> | LLM-KB / No-Graph RAG [25] | LLM-KG / Vector chunk | 13/15 · 6/15 | 200.14 s · — | LLM-KB rớt 377 tệp (68.8%) |
| Domain Coding & Open Q&A<sup>b</sup> | PRAXIS (ICSE '27) [45] | 4-hop graph tacit memory | **32.06%** (`KoCo`) | **42.75%** (`GPT-5.5`) | 31.2% AInsteinBench; SWE-Exp tụt 7.83% |
| Domain Coding & Open Q&A<sup>b</sup> | RepoProbe (ASE '26) [32] | 10-pt Checklist benchmark | **62.7%** (`GPT-5.2`) | StdDev 1.5–2.4% | 500 câu GitHub; Edit Bias 15.8% |
| SWE-bench Lite (Python)<sup>b</sup> | Agentless / RepoGraph / Aider [19, 22, 23] | Localize / k=1 Ego / Map | **32.00%** (`Agentless`) | **$0.34** | RepoGraph 29.67%; Aider 26.33% |
| SWE-bench Lite (Python)<sup>b</sup> | CodexGraph / AutoCodeRover / SWE-agent [20, 21, 24] | Cypher / SBFL / ACI | 22.96% · 19% · 18% | $0.43–$1.67 | Unit test Python (Evo `N/A`) |
| Java Repair & Arch. Verify<sup>c</sup> | **Evo** (`22 Recipes` + Sandbox) | Dual-slice + OpenRewrite + 4-JDK | **4/4** `JDK 8-21`<sup>†</sup> | 21.4–25.6 s<sup>†</sup> | 9/9 QEMU Neg Control; chờ `SWE-Refactor` |
| Java Repair & Arch. Verify<sup>c</sup> | CausalRepair (ISSTA '26) [31] | Dual-slicing + DeepSeek-V3 | **50.75%**<sup>‡</sup> | **$0.029**<sup>‡</sup> | 313 Defects4J; 101/199 GitBug-Java |
| Java Repair & Arch. Verify<sup>c</sup> | SWE-Refactor (2026) [46] | 1,099 Java + AST Purity | **52.68%** (`MA-4o`) | 39.4% `compound` | GPT-5.1-Codex tụt từ 82.6% xuống 39.4% |
| Java Repair & Arch. Verify<sup>c</sup> | RefAgent (ICSE '26) [29] | Multi-agent + DesigniteJava | **90.0%** (`pass`) | Max 12 vòng | Giảm 52.5% smell; tụt -14.34% Understandability |
| Java Repair & Arch. Verify<sup>c</sup> | RepairAgent / MANTRA / EM-Assist [27, 28, 30] | FSM / RAG+RL / IntelliJ | 164 D4J · 82.8% · 53.4% | — | 582/703 Java refactor; 94.4% dev OK |

*<sup>a</sup> *Shopizer* (`1,210` `.java`): Evo `SYNTAX_FAST` rút xuống **`8.46 s`** (vẫn chậm hơn `DKB` `2.81 s`, ~`3.0×`), khắc phục lỗi CLI `64 MB`, nhưng chưa chạy 15-Q LLM trên tập thật.*  
*<sup>b</sup> `PRAXIS` [45], `RepoProbe` [32] và `SWE-bench` [19–24] đo trực tiếp với LLM ngoài; bộ `RRF` và `RepoProbe` nội bộ của Evo mới chạy kiểm thử mô phỏng cục bộ.*  
*<sup>c</sup> Tách giao thức: <sup>†</sup> `Evo` chứng minh ma trận `4/4` container `JDK 8/11/17/21` (`compileExit=0`, `testExit=0`, `baseFail=1->candFail=0`) + `9/9` `QEMU`, nhưng chưa chạy `1,099` ca `SWE-Refactor` [46] hay `8` repo Apache `RefAgent` [29]; <sup>‡</sup> sửa lỗi chức năng Java.*

**Bảng 3.5.** So sánh cô lập máy chủ, giao thức AI/MCP, tính tất định SHA-256 và kiểm chứng bản vá

| Hệ thống | Build máy chủ | Cô lập thực thi (Sandbox) | Tất định SHA-256 | Kiểm chứng bản vá | Bảo vệ AI / Chống rò rỉ |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Evo** (`87c92a0`) | **Không** (`--build=off`) | **4-JDK Docker** + **QEMU / Hyper-V** | **100%** (`5/5` parity `3-Way`) | `javac` + AST Purity + QMOOD + **Neg Control** | `MCP 2025-11-25` (`28/8/3`) [41]; RBAC; `TacitMem` cách ly |
| JackEE / MeCheck [2, 42] | Có / Đọc nguồn | Không (JVM cục bộ) | Tất định Datalog / RSL | Chỉ phân tích (không sửa lỗi) | Đòi hỏi bytecode đầy đủ (JackEE) hoặc RegEx (MeCheck) |
| OpenRewrite v8 [26] | Có (Maven/Gradle) | Không (máy chủ / CI) | Tất định LST | Dry-run + build/test trên CI | Không có VM proof; 89 lỗi span PetClinic |
| SWE-agent / AutoCodeRover [20, 21] | Trong container | Container (chung kernel) | Không (LLM Pass@1) | Unit test repository | Shell tương tác dễ gặp prompt injection |
| Agentless / CausalRepair [22, 31] | Container post-hoc | Container không tương tác | Không (LLM sampling) | Lọc regression + dual-slicing | Giảm tấn công shell; chưa cô lập VM |
| RefAgent / SWE-Refactor [29, 46] | Host / Docker JVM | Không cô lập VM (RefAgent host) | Không (LLM multi-agent) | EvoSuite + Purity + RefactoringMiner | Chưa có `Quarantine` hay kiểm soát QMOOD mặc định |
| DKB / PRAXIS [25, 45] | **Không** (Tree-sitter) | Không / Test sandbox cục bộ | Tất định cú pháp (DKB) | Differential test (PRAXIS) | Không phân giải kiểu Java hay BOM; PRAXIS chứng minh cần lọc kinh nghiệm |

*Ghi chú: Giao thức `Streamable HTTP MCP` (`2025-11-25`) [41] mở rộng lên `28` công cụ, `8` tài nguyên `evo://`, `3` prompt, `SSE`, `RBAC`/`OIDC` và giữ `0` rò rỉ vào đồ thị chuẩn (`TacitMemoryStore`).*

- **Khoảng cách tốc độ Shopizer thu hẹp từ `91×` còn `3.0×`:** Nhờ `SYNTAX_FAST` và `SQLite` phân mảnh, *Shopizer* đạt **`8.46 s`** (`5/5` parity, hết lỗi I/O), dù `Chinthareddy DKB` (`2.81 s`, `15/15` Q&A) [25] vẫn nhanh nhất.
- **Hạ tầng sửa lỗi hoàn chỉnh nhưng thiếu số liệu ngoài:** Evo đã có vòng lặp kiểu `RefAgent` [29], kiểm tra thuần túy AST kiểu `SWE-Refactor` [46], khuyến nghị tuân thủ kiến trúc kiểu `ArchFix` [39], chặn tụt `QMOOD` và ma trận `4-JDK`, song chưa chạy trên `1,099` ca thật hoặc LLM ngoài.

## Chương 4. Giá trị Khác biệt, Hạn chế Hiện hữu và Kết luận

### 4.1. Bước tiến thực đo sau 6 đợt nâng cấp (Phases 0–4 & Waves 1–6)

- **Đóng dứt điểm các nút thắt nền & sạch mã nguồn:** Xóa `redis-cart` (`0` rò rỉ trên `803` tệp), sửa lỗi hàng `64 MB` *Shopizer*, sửa lệch `spring-context` *PetClinic* (`5/5` parity), khử trùng lặp *Online Boutique* (`cartservice`) & *TeaStore* (`7` dịch vụ).
- **Xác thực thật động cơ Spring SAT & Projected `#SAT`:** Đối chứng `ApplicationContextRunner` trên `Boot 3.4.0` (`50/50` non-opaque khớp, `0` False-MUST/False-NEVER), tương đương **`5,000/5,000`** `#SAT` (`1,955 ms`) và mở rộng sang `Spring 7` / `JSpecify`.
- **Tăng tốc `SYNTAX_FAST` & hoàn thiện bề mặt sản phẩm:** *Shopizer* rút xuống `8.46 s` (`-90.4%`), *PetClinic* `0.93 s`, `ewolff` Docker `n=5` (`2.12×` `1-File Edit`), cùng `MCP 2025-11-25` (`28/8/3`), `SARIF PR`, `RBAC`, `4/4` `JDK 8–21` và gói demo `FSE 2027` (`5/5` kiểm tra).

### 4.2. Bốn khiếm khuyết hợp đồng + lỗi `Run analysis` (30/11/2026 — ĐÃ VÁ) và phần thiếu kiểm chứng ngoài

Kiểm toán mã nguồn sống tại mốc `87c92a0` và chạy thử `verify-demo.py` từng phát hiện **`4` lỗi hợp đồng nội bộ** cùng lỗi `Run analysis` / kết nối trên Web Workbench; toàn bộ đã được **sửa triệt để và kiểm chứng lại trên JAR mới (`SHA-256: 6e7b942a85b4f60bceb4119841ddacb44d0291024b09b6c9b32517c2421ad0b7`, 30/11/2026)**:

- **Đã vá — Lỗi `Run analysis` & chuẩn hóa URL GitHub (`INVALID_REQUEST`):** Cho phép tham số `analysisProfile` đồng bộ với `AnalysisJobApi` trong `ArchitectureQueryApi.submitAnalysisJobWithRef`, vá lỗi ghi đè `state.retry` và chuẩn hóa thông báo lỗi theo ngữ cảnh trong `app.js`/`model.js`, đồng thời hỗ trợ `github.com/owner/repo`, dấu `/` cuối và URL `/blob/<ref>/...` trong `GitHubCoordinates` & `RepositoryConnections` (`54/54` JS tests pass, `ArchitectureHttpServerTest` & `GitHubRestClientTest` pass).
- **Đã vá — Đồng bộ phân loại `Spring` & truy vết giữa lõi và Web/MCP API:** `Wave3QueryHelpers` bảo toàn `UNKNOWN` khi `enumerationComplete == false` hoặc còn thế giới bất khả thi, giữ nguyên `BigInteger` (`validWorldCountExact`), tách `spelExpression` khỏi `spelPbLowered` (`ConditionEvidenceLowering.parseSpelNumericThreshold`), giải mã đúng cặp `[[key, value], ...]` của `Trace.facts()`/`ConfigurationAssignment` (`GraphEvidence`) và mở rộng whitelist compat cho annotation DI/Web MVC/JSpecify (`SpringSourceEvidence`, `ConditionEvidenceLowering`, `SourceToSpringPlan`, `BeanMethodIngestion`, `RegistrationPlan`).
- **Đã vá — Cổng GitHub Action `SARIF` đa báo cáo & `JSpecify` Rule 7 thụ động:** `.github/actions/evo-architecture-gate/action.yml` và `docs/ci-integration.md` duyệt toàn bộ `.data.result.reports[]`, phân trang `.data.continuation`, lọc `.result.rule.severity`, thêm `fail-on-partial` và fail-closed khi score bị giữ; `SarifExporter` tổng hợp tất cả report + kích hoạt thụ động `MetadataConsistencyRulePack` (`source.content` + lookbehind `JSpecifyNullSafetyAnalyzer`) để xuất `evo.spring.jspecify-null-safety` (`Wave4EnterpriseMcpAndCiTest` `5/5`).
- **Đã vá — Mẫu số đóng hỏi đáp & điều kiện biên `RTS`:** `run_comprehension_checklist_benchmark.py` giữ đủ toàn bộ tập câu được giao làm mẫu số chính kèm `unanswered_count`/`timeout_count`/`dispositions` (`48/48` `e0-publication-suite` tests); `AffectedTestSelector.calibrateAgainstRealTrace` trả `MISSING_TRACE` / `NO_AFFECTED_TESTS_IN_TRACE` fail-closed (`recallPercent=0.0`, `safe=false`, trừ `FULL_SUITE`) (`AffectedTestSelectorTest` `3/3`).
- **Đã khép kín demo `FSE 2027` (`verify-demo.py` `--mode jar` & `--mode jar-online` `PASS`):** `fixture-spring-demo` + JAR mới đạt `totalRegions=21` (`mayCount=2`, `mustCount=7`, `neverCount=12`, **`unknownCount=0`**), `hasMinimalWitness=true`, `sarifResultCount=1` và `preEditConfigGateDecision="CONFIG_ONLY_RESOLUTION"`, đồng thời `--mode jar-online` chặn HTTP `403` cho local checkout và origin lạ. Phần còn thiếu chỉ là **5 kiểm chứng ngoài**: chạy vật lý trên **Ubuntu 24.04 LTS**, tập mù hoàn toàn mới ngoài phân phối, `SWE-Refactor`/`RepoProbe` LLM thật, nghiên cứu người dùng (`n=12–20`) và mở rộng smoke test để đính kèm biên nhận patch biến mất finding qua sandbox.

### 4.3. Kết luận khách quan và thứ tự hoàn thiện tiếp theo

Sau đợt khắc phục toàn diện ngày `30/11/2026` trên nền `87c92a0`, toàn bộ **`4` khiếm khuyết hợp đồng nội bộ**, lỗi **`Run analysis`** trên Web Workbench và vòng khép kín **`FSE 2027` demo (`MAY` + `minimalWitness` + `SARIF` + `CONFIG_ONLY_RESOLUTION`)** đều đã **đạt trạng thái xanh trong kiểm chứng nội bộ/local**, giúp Evo sẵn sàng hoàn chỉnh để **trình diễn trực tiếp cho giảng viên hướng dẫn và thí điểm có người giám sát**. Để hoàn tất nốt phần công bố học thuật CORE A*/Q1, hệ thống chỉ còn `2` nhóm việc thực nghiệm bên ngoài:

- **Bước 1 — Hoàn thiện biên nhận sửa lỗi qua sandbox trong smoke demo (tùy chọn nâng cao):** Mở rộng `verify-demo.py` gọi trực tiếp bước patch -> worker sandbox -> tái phân tích để tự động kiểm chứng `finding` `JSpecify` biến mất trên JAR.
- **Bước 2 — Chốt thực nghiệm ngoài không thiên vị (Track B):** Chạy trên **Ubuntu 24.04 LTS** vật lý (`cpupower`, `n ≥ 5`), đo ít nhất `1` tập mù hoàn toàn mới (`Micans` [9] hoặc Spring Boot OSS với trọn `415` cấu hình `Boot`), `1` bộ tái cấu trúc thật (`SWE-Refactor` [46]) và chạy pilot người dùng (`n=12–20`) với `Actuator` làm đối chứng.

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
