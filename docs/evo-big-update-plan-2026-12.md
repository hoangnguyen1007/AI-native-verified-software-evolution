# Kế hoạch Nâng cấp Toàn diện Hệ thống Evo — Đợt Cập nhật Tháng 12/2026 (`Wave A → Wave F`)

**Ngày lập kế hoạch:** `2026-12-01` | **Mốc mã nguồn đối soát:** `main` (`87c92a0` + working tree `75` tệp chưa commit) | **Phạm vi:** Track A (Online Web App Workbench, REST/MCP, Repair Studio) và Track B (Độ chính xác Static Analysis, Performance, Scalability, Benchmark Reproducibility & Báo cáo Khoa học)

> **Tôn chỉ Thực thi Bắt buộc (`I1–I6` từ [AGENTS.md](../AGENTS.md)):**
> 1. **`I1` (Execution Safety):** Mọi phân tích tĩnh chạy `--build=off`; mọi biên dịch và chạy test mục tiêu chỉ diễn ra trong `Docker` / `QEMU` / `Hyper-V` cô lập (`--network=none --read-only --cap-drop=ALL`), tuyệt đối không chạy build trên máy chủ.
> 2. **`I2` (Deterministic Replay):** `SHA-256(Cold) == SHA-256(Warm NO_CHANGE)` và `SHA-256(Warm 1-File Edit) == SHA-256(Cold Edited)` đạt `100%`.
> 3. **`I3` (Closed Reporting Denominator):** Không bao giờ ẩn hoặc bỏ qua kết quả `UNRESOLVED`, `PARTIAL`, `UNKNOWN` hay timeout; mọi khoảng trống năng lực đều phát `CapabilityGapRecord` có nguyên nhân gốc.
> 4. **`I4` (Trust Tiers & AI Quarantine):** Tách biệt `COMPILER`/`BYTECODE`, `SOURCE_SYNTAX`, `DECLARATIVE_CONFIG`, `DERIVED_DFD_POLICY`, `SYNTHETIC_GENERATED_PASSIVE`, `RUNTIME_OBSERVED` và `ADVISORY_UNVERIFIED`/`ADVISORY_TACIT` (`canonicalLeakage = 0`).
> 5. **`I5` (Anti-Overfitting):** Không chứa chuỗi tên repository, lớp, container hoặc DSL đặc thù benchmark trong `src/main/`; mọi đánh giá mở rộng phải có tập `Holdout` mù chưa chạm trong quá trình phát triển.
> 6. **`I6` (Comprehensive Coverage):** Không áp đặt ngưỡng trần cứng theo tổng dung lượng hay tổng số tệp repository.

---

## 1. Đối soát Hiện trạng (Báo cáo PDF `cb79c322` vs. Mã nguồn Sống `87c92a0` + Working Tree)

### 1.1. Độ lệch giữa Báo cáo PDF Đính kèm và Mã nguồn Hiện hành

Báo cáo PDF 11 trang được gửi kèm phản ánh trạng thái cũ tại commit `cb79c322` (`26/11/2026`), đã tụt hậu so với mã nguồn sống (`87c92a0` + `75` tệp sửa đổi `+4,583 / -2,180` dòng ngày `30/11–01/12/2026`) và bản cập nhật Markdown tại [evo-comparative-evaluation-report.md](evo-comparative-evaluation-report.md). Cụ thể:
- Trong PDF cũ: `microSecEnD` mới chạy `5` repo với `Conn F1 = 0.01`; *TeaStore* có `0` endpoint và `Warm Cache` chậm lại `0.76×`; *Shopizer* timeout `> 180 s`; bộ giải Spring dùng DPLL chưa nâng cấp PB-CDCL + Projected `#SAT`; danh mục sửa lỗi ghi `16` recipes.
- Ở mã nguồn hiện tại (`CONFIRMED` qua artifact lưu trữ): `microSecEnD` `17/17` với `dfd-export` đạt `Conn uF1 = 0.9266`; *TeaStore* thu hồi `48` endpoint (`28` JAX-RS + `20` Servlet) với `Warm Cache` đạt `9.85×`; *Shopizer* `--mode=SYNTAX_FAST` đạt `8.46 s`; Spring Boot `3.4` oracle đạt `50/50` non-opaque (`0` False-MUST / `0` False-NEVER) và `5,000/5,000` mô hình `Projected #SAT` khớp tuyệt đối.

### 1.2. Tổng hợp Các Lỗi Kỹ thuật và Giới hạn Xác minh Trực tiếp trên Mã nguồn Sống (`CONFIRMED`)

Dù cốt lõi thuật toán đã tiến xa so với PDF cũ, kiểm toán toàn bộ mã nguồn sống phát hiện **6 nhóm khiếm khuyết thực thi** đang làm giảm hiệu năng, làm sai một phần chỉ số thực tế hoặc gây lỗi trực tiếp trên Web Demo:

| Nhóm miền | Khiếm khuyết / Giới hạn Xác minh Trực tiếp | Vị trí Chính xác (`file:line`) | Tác động Thực tế |
|---|---|---|---|
| **1. Web UI & HTTP/MCP (Demo Blocker)** | Lỗi `ReferenceError: engineBadge is not defined` khi render đồ thị WebGL2 (`> 250` nodes). | [graph-canvas.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-canvas.js#L1148) | Crash Dependency Map trên hầu hết repository thực tế (*PetClinic*, *Shopizer*). |
| | `isAllowedMcpOrigin()` không kiểm tra `trustProxyHeaders` (`X-Forwarded-Host`/`Proto`) hay `EVO_PUBLIC_BASE_URL` như `isAllowedOrigin()`. | [ArchitectureHttpServer.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureHttpServer.java#L1138-L1171) | `POST /mcp` trả `403 FORBIDDEN_ORIGIN` khi chạy sau Cloudflare Tunnel (`https://evoarch.tech`). |
| | New-Tab Graph Explorer gọi sai endpoint `/queries/source` (thay vì `/captured-source`), encode `%3A` làm hỏng `sha256:` và thiếu header `X-Evo-CSRF`. | [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L764), [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L1164) | Trả `404` / `400` / `403` khi mở mã nguồn hoặc tải lại trang `?graph=...`. |
| | Nút `Vertical Trace` bắn sự kiện tới panel không tồn tại; chuỗi lỗi PAT ở `github-hub.js` trỏ tới dialog đã xóa; `TacitMemory` không bọc `try/catch/finally`. | [graph-canvas.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-canvas.js#L718-L726), [github-hub.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/github-hub.js#L331), [wave3-workbench.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/wave3-workbench.js#L903-L916) | Dead click, thông báo lỗi gây hiểu nhầm, nút UI bị khóa vĩnh viễn khi gặp lỗi HTTP. |
| | Vi phạm `I3`: `resultHasLimits()` ép trả về `false` và điều hướng ẩn tab Coverage; `Wave3QueryHelpers` cắt tĩnh ở `128` tệp không phát cờ cắt ngắn. | [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L1421-L1423), [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L2096), [Wave3QueryHelpers.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/Wave3QueryHelpers.java#L39) | Che giấu trạng thái `PARTIAL` / giới hạn phân tích của hệ thống. |
| | Xóa luồng đăng nhập local, cấp PAT, quản trị RBAC trong `github-auth.js`; tải `1.83 MB` / `36` tệp tĩnh `Cache-Control: no-store` không gzip; Physics `O(N²)` và `shadowBlur` trên Canvas 2D. | [github-auth.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/github-auth.js#L293-L350), [ArchitectureHttpServer.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureHttpServer.java#L1097-L1100), [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L396-L632) | Khóa người dùng multi-user, tải chậm qua WAN và giật khung hình trên đồ thị lớn. |
| | Trend chart đọc sai khóa `score`/`sccCount` không có trong `AnalysisJobs.Result`; Chat ẩn hoàn toàn `[E#]` citations; `WITHHELD` thiếu hướng dẫn khắc phục. | [wave3-workbench.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/wave3-workbench.js#L281-L284), [architecture-chat.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/architecture-chat.js#L87-L93), [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L2883-L2990) | Đường điểm xu hướng luôn rỗng; người dùng không thấy nguồn trích dẫn hoặc cách xử lý điểm `WITHHELD`. |
| **2. Hiệu năng, Lưu trữ & Incremental Cache** | `StaticPolyglotScan.buildSyntaxFastGraph` nhúng toàn bộ mã nguồn dạng `bytesBase64` vào JSON `GraphEvidence`; không có file-level cache cho Tree-sitter. | [StaticPolyglotScan.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/StaticPolyglotScan.java#L247-L250) | *Shopizer* `SYNTAX_FAST` đạt `8.46 s` Cold / `6.51 s` Warm (`1.30×`), chậm hơn `Chinthareddy DKB` (`2.81 s`). |
| | `EVOGBIN2` (`encodeEvogbin2`/`decodeEvogbin2`) chưa nối vào pipeline sản phẩm; `PartitionedGraphStore` gọi `channel.force(true)` trên từng leaf. | [GraphBinaryCache.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-filesystem/src/main/java/com/evolution/analysis/filesystem/GraphBinaryCache.java#L1502-L1669), [PartitionedGraphStore.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-filesystem/src/main/java/com/evolution/analysis/filesystem/PartitionedGraphStore.java#L196-L201) | Đồ thị phình lớn (`MP-Manager` `4.01 GB`, `Dorm` `69 MB`) và nghẽn `fsync` trên NTFS / Docker `overlayfs`. |
| | `javaIncrementalCache` cache theo cả module; sửa 1 tệp kéo tái dựng toàn bộ Spring/Graph; `LocalAnalysisRunner` nạp toàn bộ bytes repo vào `TreeMap` RAM ở `SYNTAX_FAST`. | [LocalAnalysisRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/LocalAnalysisRunner.java#L1047), [LocalAnalysisRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/LocalAnalysisRunner.java#L1971-L1976) | *PetClinic* `Warm 1-File Edit` chỉ đạt `1.00×` (`FULL`) / `1.02×` (`FAST`); *ThingsBoard* (`1.95M` LOC) chạm ngưỡng RAM. |
| **3. Microservice, Java Static & Spring SAT** | *Online Boutique* Component F1 tụt từ `0.96` xuống `0.72` (`4 FP, 3 FN`): `src`/`tests` từ `.NET`, K8s `Service` `frontend-external`, `kustomize/components/*` thành FP; rơi `emailservice`, `loadgenerator`, `redis-cart`. | [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L118-L124), [evaluate_blind_holdout.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/evaluate_blind_holdout.py#L165-L219) | Suy giảm rõ rệt trên bài chuẩn polyglot 5 ngôn ngữ dù sửa được bằng quy tắc chuẩn công nghiệp (`I5` = 0). |
| | `Evo[strict]` trên `17/17 microSecEnD` đạt `Conn uF1 = 0.4733` (`146 FP, 219 FN`); `piggymetrics` chỉ `6/10` endpoints; `17/17` đều `PARTIAL` (`387–1,947` gaps). | [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L824) | Chênh lệch lớn giữa `strict` (`0.4733`) và `dfd-export` (`0.9266`). |
| | `Extraction` chưa giải kiểu trả về generic nối chuỗi (`values.get(0).trim()`) và rơi lời gọi cục bộ/JDK khi thiếu JAR phụ thuộc (`Config A`). | [Extraction.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/Extraction.java#L3403-L3450), [ReferenceResolution.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/ReferenceResolution.java) | Thu hẹp `Config A` (`52.73%` vs OpenRewrite `56.36%`) và `Generic` (`85.71%` vs `100.0%`). |
| | `ConeOfInfluenceSlicer` chạy `542` BFS rời (`sliceMedianMs = 508 ms`, `exceeding64 = 145`); `Boot 3.4` oracle mới test `16/415` configs; script oracle trỏ tới Docker image không tồn tại. | [ConeOfInfluenceSlicer.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/spring/condition/ConeOfInfluenceSlicer.java#L570-L608), [run_spring_differential_oracle.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_spring_differential_oracle.py#L51) | Chậm cắt lát COI và chưa thể chạy oracle Docker đa repo tự động. |
| **4. Repair, RTS & Multi-JDK Sandbox** | `ClosedLoopRepairOrchestrator` & `Dual-Slicing` có `0` caller sản xuất; `JavaRepairRecipes` rơi `default -> {}` cho `#17–#21` và nối nhầm `#22`; `RepairVerificationReport` không gọi `AstRefactoringPurityVerifier` & đánh dấu giả OpenRewrite lên `javac` `TextPatch`. | [ClosedLoopRepairOrchestrator.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/ClosedLoopRepairOrchestrator.java#L244-L505), [JavaRepairRecipes.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/JavaRepairRecipes.java#L58-L124), [RepairVerificationReport.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/RepairVerificationReport.java#L330-L496) | Chứng nhận 4-Gate trong Workbench bị rubber-stamp; chỉ `16/22` recipe hoạt động thực sự; không có `INLINE_METHOD` / `MOVE_AND_INLINE_METHOD` (`SWE-Refactor`). |
| | `QmoodQualityModel.fromGraphContext` dùng công thức proxy cố định (`DAM=1.0`); `CapturedRepair.offer()` gửi cả thân tệp đầy đủ lẫn `Signature(n)` (`SALT`). | [QmoodQualityModel.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/assessment/v2/QmoodQualityModel.java#L297-L320), [CapturedRepair.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/CapturedRepair.java#L1272-L1414) | Không phát hiện thoái hóa QMOOD thật; tăng chi phí token LLM thay vì giảm. |
| | `run.py` chạy RTS ở candidate nhưng bỏ `-Dtest` ở baseline; `-pl` bỏ qua test ở module downstream; `CapturedRepairRunner` bỏ quên `--m2-readonly-mount` & rebuild image mỗi lượt. | [run.py](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-execution/src/main/resources/captured-repair/run.py#L1167-L1215), [AffectedTestSelector.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/AffectedTestSelector.java#L242-L387), [CapturedRepairRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/CapturedRepairRunner.java#L415-L501) | Gây `BEHAVIOR_CHANGED` giả, bỏ sót test liên module, và kéo dài thời gian sandbox lên `21–25 s`/lượt. |
| **5. GraphRAG & Multi-User Scale** | `composeQuery` đếm bước quét toàn bộ nút vào `maxVisitedStates=25,000`; `PreEditConfigGate` cắt ở `400` tệp; `ArchitectureAgent` thiếu 5 tool mới; `RepoMapBuilder` mở rộng 1 chiều; `CapturedSearchIndex` thiếu lọc stop-word; `TacitMemoryStore` thiếu cạnh `syntax.*`/`spring.selected-binding`. | [ArchitectureQueryService.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/query/ArchitectureQueryService.java#L880), [PreEditConfigGate.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/PreEditConfigGate.java#L794), [ArchitectureAgent.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureAgent.java#L1782-L1871) | Trả `0` kết quả trên *ThingsBoard*/*OpenMRS*; bỏ sót 60–92% config ở `PreEditConfigGate`. |
| | `PBKDF2` (210k vòng) chạy trong `rwLock` của `UserAccountStore`; không có `Rate Limiting`; `AnalysisJobs` chỉ có `1` worker, `timeout=0`, trần toàn cục `32` setup; kết nối theo user mất khi restart. | [UserAccountStore.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/auth/UserAccountStore.java#L363-L545), [AnalysisJobs.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/AnalysisJobs.java#L58-L60), [RepositoryConnections.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/RepositoryConnections.java#L341-L352) | Nghẽn đồng thời khi nhiều người dùng truy cập và dễ bị DoS tại endpoint đăng nhập. |
| **6. Benchmark Harness** | `anti_overfitting_audit.py` bỏ qua `.sh`/`.yml`; `env_provenance.py` dư dấu `" ("`; `run_online_microsecend_benchmark.py` bỏ self-loop & thiếu `projectionProfile`; `run_comprehension_checklist_benchmark.py` có lỗ hổng `Edit Bias` & dùng 5 repo giả ở Tier-2; `run_phase5_statistical_ledger.py` hardcode số cũ. | [anti_overfitting_audit.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/anti_overfitting_audit.py#L26), [run_phase5_statistical_ledger.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_phase5_statistical_ledger.py#L92-L161) | Sai lệch thống kê tự động và thiếu kiểm soát hoàn chỉnh khi tái tạo báo cáo. |

> **Thủ tục Vệ sinh Git trước Wave A (`Pre-flight`):** Trước khi sửa mã cho đợt nâng cấp này, cần kiểm tra `git diff` trên `75` tệp working tree hiện tại và tạo một commit checkpoint sạch (hoặc tách nhánh chuyên dụng theo sự đồng ý của chủ sở hữu repo trong [40-git-and-change-safety.md](../.agents/rules/40-git-and-change-safety.md)).

---

## 2. Kiến trúc Phân lớp Hai Trục (Track A Tinh gọn cho Người dùng vs. Track B Chiều sâu Khoa học)

Nguyên tắc thiết kế chủ đạo của đợt nâng cấp này là **tách biệt bề mặt trình diễn**: giao diện Web Workbench chỉ phục vụ những gì lập trình viên và người dùng cần cho công việc hằng ngày, trong khi toàn bộ năng lực nghiên cứu sâu (metrics nội bộ, ma trận toán học, ablation hooks, truy vấn đồ thị có kiểu) đi qua **REST API + MCP `2025-11-25` + CLI/Benchmark Suite**.

```mermaid
flowchart LR
    CORE["Deterministic Core (SKG + EVOGBIN2 + COI-SAT + 4-Gate Repair + GraphRAG)"]
    CORE --> UI["Surface 1: Web Workbench (Practical Developer UX)"]
    CORE --> API["Surface 2: REST API + MCP 2025-11-25 + Benchmarks (Scientific Depth)"]

    UI --> U1["5-6 Core Views: Overview, Dependency Map, Chat, Spring/Diagnostics, Repair Studio, Compare"]
    UI --> U2["Plain Explanations, Fast WAN Load (<350 KB gzip), Clean Error Recovery"]

    API --> S1["Projected #SAT, GraphComposeQuery, PreEditConfigGate, TacitMemoryStore"]
    API --> S2["Fail-Close Cascade, AST Purity/QMOOD Receipts, SARIF 2.1.0, E0 Benchmark Suite"]
```

---

## 3. Đặc tả Chi tiết 6 Đợt Nâng cấp (`Wave A` → `Wave F`)

### Wave A — Ổn định Demo, UX Tinh gọn cho Lập trình viên & Hiệu năng Trình duyệt (`Track A`)

**Nguyên tắc Thiết kế UX/UI của Wave A:**
- Web Workbench là **công cụ ứng dụng hằng ngày cho lập trình viên**, không phải bảng điều khiển trình diễn báo cáo khoa học.
- **Không** đưa lại ~15 bảng/drawer học thuật vào thanh điều hướng chính (`DSM Matrix`, `GraphComposeQuery Builder`, `TacitMemory Manager`, `Projected #SAT Heatmap`, `Runtime Drift Overlay`, `SCIP Drawer`, `Advisory Docs`, v.v.). Toàn bộ các năng lực này vẫn hoạt động và kiểm chứng được qua **REST API + MCP `2025-11-25` + CLI**.
- Dọn bỏ hoặc tách tải lười (lazy-load) khỏi `index.html` phần tài nguyên JS/CSS học thuật không dùng (~`600 KB`), giảm mạnh thời gian mở trang qua Cloudflare Tunnel.

#### `A1` — Khắc phục Toàn bộ Lỗi Crash, `403`, `404` và Dead Click
- **Bất biến:** `I1`, `I2`, `I4`.
- **Tệp & dòng neo:** [graph-canvas.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-canvas.js#L718-L726), [graph-canvas.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-canvas.js#L1148), [ArchitectureHttpServer.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureHttpServer.java#L1138-L1171), [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L764), [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L1164), [github-hub.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/github-hub.js#L331), [wave3-workbench.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/wave3-workbench.js#L903-L916).
- **Thay đổi kỹ thuật:**
  1. Tại `graph-canvas.js:1148`: kiểm tra tồn tại (`if (engineBadge)`) hoặc khôi phục một badge trạng thái gọn (`WebGL2` / `Canvas 2D`) để loại bỏ `ReferenceError` khi đồ thị vượt `250` nút.
  2. Tại `ArchitectureHttpServer.java:1138-1171`: cập nhật `isAllowedMcpOrigin()` hỗ trợ `trustProxyHeaders` (`X-Forwarded-Host`, `X-Forwarded-Proto`) và `EVO_PUBLIC_BASE_URL` đồng bộ với `isAllowedOrigin()` (`L1173–1257`), giữ nguyên chặn `403 FORBIDDEN_ORIGIN` với origin ngoài.
  3. Tại `graph-explorer.js:764, 1164`: đổi đường dẫn `POST /queries/source` thành `/captured-source`; giữ nguyên dấu `:` trong digest (`encodeURIComponent(graphId).replaceAll('%3A', ':')`); gửi kèm header `X-Evo-CSRF` và `credentials: 'same-origin'`.
  4. Tại `graph-canvas.js:718-726`: bỏ nút `Vertical Trace` chết hoặc thay bằng drawer xem luồng gọi cục bộ gọn nhẹ đọc từ API `/queries/vertical-trace` khi người dùng bấm chọn một phương thức.
  5. Tại `github-hub.js:331`: cập nhật thông báo hướng dẫn phù hợp luồng OAuth/PAT hiện tại (không nhắc tới dialog đã xóa).
  6. Tại `wave3-workbench.js:903-916`: bọc các tác vụ bất đồng bộ trong `try/catch/finally` để phục hồi trạng thái nút khi gặp lỗi mạng.
- **Exit Gate:** Mở Dependency Map trên *PetClinic* và *Shopizer* (`> 250` nút) đạt `0` lỗi JS console; `POST /mcp` qua reverse proxy trả `200` (cùng origin) và `403` (origin lạ); New-Tab Graph Explorer mở mã nguồn và reload trả `200`.

#### `A2` — Hoàn thiện Trải nghiệm Lập trình viên Tinh gọn (`5–6` Màn hình Cốt lõi) & Tuân thủ `I3`
- **Bất biến:** `I2`, `I3`, `I4`.
- **Tệp & dòng neo:** [index.html](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/index.html), [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L1421-L1423), [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L2096), [app.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/app.js#L2883-L2990), [repair-studio.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/repair-studio.js#L270), [architecture-chat.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/architecture-chat.js#L87-L93), [AnalysisJobs.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/AnalysisJobs.java#L303-L307), [AnalysisJobs.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/AnalysisJobs.java#L1284), [Wave3QueryHelpers.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/Wave3QueryHelpers.java#L39).
- **Thay đổi kỹ thuật:**
  1. **Giữ đúng `5–6` tab chính:** `Overview`, `Dependency Map`, `Architecture Chat`, `Spring & Diagnostics`, `Repair Studio`, và `Compare` (ẩn gọn khi chưa có ≥ 2 snapshot khác nhau).
  2. **Tuân thủ `I3` không gây rối mắt:** Bỏ `resultHasLimits() => false` (`app.js:1421-1423`) và redirect cưỡng bức (`app.js:2096`). Thay bằng **1 pill trạng thái nhỏ gọn** trên thanh tiêu đề kết quả (ví dụ: `Partial · 3 nguyên nhân gốc` lấy từ `CapabilityGapCoalescer`). Khi người dùng bấm vào mới mở popover tóm tắt nhóm nguyên nhân + nút hành động trực tiếp (*"Chạy FULL"* / *"Xem chi tiết"*).
  3. **Thông điệp dễ hiểu cho người dùng phổ thông:**
     - Nếu `Score v2 == WITHHELD`, hiển thị 1 banner ngắn giải thích lý do bằng ngôn ngữ tự nhiên (ví dụ: *"Điểm chưa tính vì đang chạy chế độ nhanh hoặc thiếu thư viện Maven"*) kèm 1 nút hành động khắc phục.
     - Tại **Spring & Diagnostics**: hiển thị điều kiện bean bằng câu ngắn (*"Hoạt động khi `routing.fallback.enabled=true`"*) và chỉ hiển thị cảnh báo Proxy / JSpecify khi thực sự phát hiện vấn đề.
     - Tại **Repair Studio**: hiển thị 3 badge xác nhận thực dụng (*"Compiles & Tests"*, *"Safe Refactoring"*, và biểu ngữ *"Chỉ cần sửa 1 dòng cấu hình"* khi `PreEditConfigGate` trả `CONFIG_ONLY_RESOLUTION`) thay cho thuật ngữ nội bộ phức tạp.
     - Tại **Architecture Chat**: giữ câu trả lời sạch mặc định, thêm nút toggle nhỏ **"Xem nguồn trích dẫn"** để mở danh sách tệp/dòng và cho phép bấm nhảy tới nút tương ứng trên Dependency Map.
  4. **Tùy chọn Nâng cao Gọn trong Modal Phân tích:** Đặt bộ chọn `Analysis Mode` (`SYNTAX_FAST` / `TOPOLOGY_FAST` / `FULL`), `Projection Profile` (`strict` / `dfd-export`), và `Recompute` (`force`) trong mục gập *"Tùy chọn nâng cao"*; thêm nút **Retry / Resume** gọi `POST /api/v1/analysis/jobs/{id}/resume` khi job `FAILED`/`CANCELLED`/`TIMED_OUT`.
  5. **Sửa lỗi dữ liệu API:** Bổ sung `scoreV2` và `sccCount` vào `AnalysisJobs.Result` (`L303-307`) để biểu đồ xu hướng hiển thị đúng; phát cờ `truncated: true` + `CapabilityGapRecord` khi `Wave3QueryHelpers.java:39` chạm trần `128` tệp.

#### `A3` — Khôi phục Quản lý Tài khoản Multi-User, PAT & Phân quyền `VIEWER`
- **Bất biến:** `I1`, `I4`.
- **Tệp & dòng neo:** [github-auth.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/github-auth.js#L293-L350), [github-auth.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/github-auth.js#L730-L937).
- **Thay đổi kỹ thuật:** Khôi phục form đăng nhập/đăng ký cục bộ khi `multiUserMode && localAccountsEnabled`; khôi phục trong menu tài khoản các mục thiết yếu: `Profile & Security`, `API & MCP Tokens` (tạo/thu hồi PAT), `Team Members` (chỉ hiện với `ADMIN`), và `GitHub Setup`; tự động ẩn/khóa các nút chỉnh sửa/chạy job mới khi tài khoản mang vai trò `VIEWER`.

#### `A4` — Tối ưu Tốc độ Tải Trang qua WAN & Hiệu năng Đồ thị Canvas 2D
- **Tệp & dòng neo:** [ArchitectureHttpServer.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureHttpServer.java#L1097-L1100), [index.html](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/index.html#L6-L22), [graph-explorer.js](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/resources/web/graph-explorer.js#L396-L632).
- **Thay đổi kỹ thuật:**
  1. Bật `gzip` cho toàn bộ phản hồi static và JSON API (khi client gửi `Accept-Encoding: gzip`); bổ sung `ETag` theo SHA-256 tài nguyên + `304 Not Modified` + `Cache-Control: public, max-age=300, must-revalidate` thay cho `no-store`.
  2. Gỡ bỏ hoặc tải lười các tệp JS/CSS học thuật không sử dụng trên màn hình chính khỏi `index.html`, giảm tải khởi tạo từ `1.83 MB / 36 requests` xuống `< 350 KB` sau gzip.
  3. Tại `graph-explorer.js`: cache bảng màu CSS khi đổi theme thay vì gọi `getComputedStyle` 4 lần mỗi frame; bỏ `ctx.shadowBlur` trên từng nút; giới hạn lực đẩy bằng phân hoạch lưới không gian (spatial grid) thay cho vòng lặp `O(N²)`; bổ sung Pointer Events cho thao tác chạm/pinch-zoom.
- **Exit Gate Wave A:** `node --check` + `node --test` (bổ sung test hồi quy cho WebGL2, `graph-explorer.js`, `I3` pill, Auth/PAT); `ArchitectureHttpServerTest` (MCP behind proxy + gzip/ETag); `verify-demo.py --mode jar` và `--mode jar-online` `PASS`.

---

### Wave B — Siêu Tăng tốc Đường ống Phân tích, Lưu trữ `EVOGBIN2` & Mở rộng Mega-Repo (`Track A + Track B`)

**Mục tiêu Định lượng (`HYPOTHESIS`):**
- *Shopizer* `SYNTAX_FAST`: `Cold` từ `8.46 s` xuống `< 2.5 s` (tiệm cận hoặc nhanh hơn `Chinthareddy DKB` `2.81 s`), `Warm NO_CHANGE` từ `6.51 s` xuống `< 0.4 s`, `Warm 1-File Edit` `< 0.8 s`.
- `17/17 microSecEnD`: `TOPOLOGY_FAST` `< 7–10 s` (ngang `code2DFD` `7.3 s`), `FULL` `< 20 s`.
- *PetClinic* `Warm 1-File Edit` (`FULL`): từ `7.48 s` (`1.00×`) xuống `< 1.8 s` (`> 4×`) với `100%` `SHA-256` parity (`I2`).
- *ThingsBoard* (`1.95M` LOC): hoàn tất không gặp `MEMORY_LIMIT` trong `-Xmx6g`.

#### `B1` — Tái cấu trúc `SYNTAX_FAST` & `RepositoryIntake` Đường Ấm
- **Tệp & dòng neo:** [StaticPolyglotScan.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/StaticPolyglotScan.java#L239-L268), [TreeSitterSourceFrontend.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-treesitter/src/main/java/com/evolution/analysis/treesitter/TreeSitterSourceFrontend.java#L1851-L2340).
- **Thay đổi kỹ thuật:**
  1. Thay việc nhúng `bytesBase64` toàn bộ mã nguồn vào từng `GraphEvidence` (`StaticPolyglotScan.java:247-250`) bằng con trỏ `ContentHandle` tới CAS (`contentDigest`, `size`, `path`). Các bộ đọc `/captured-source` và `CapturedSearchIndex` đọc trực tiếp theo `contentDigest` từ CAS (loại bỏ chi phí mã hóa Base64, ghi JSON dư thừa và trùng lặp RAM).
  2. Xây dựng `SyntaxFastFileCache` khóa theo `(provider, language, fileSha256)` trong `incremental-cache`: ở lượt `Warm 1-File Edit`, Pass 1 chỉ parse tệp có SHA-256 thay đổi, Pass 2 chỉ cập nhật cạnh của các tệp tham chiếu tới symbol có thay đổi chữ ký.
  3. Tại `RepositoryIntake`: dùng chỉ mục `(path, mtime, size)` kết hợp kiểm tra song song SHA-256 trước khi bỏ qua bước ghi lại SQLite inventory khi `treeFingerprint` trùng khớp.

#### `B2` — Nối `EVOGBIN2` Merkle-Subtree Persistence & Batch `fsync`
- **Tệp & dòng neo:** [GraphBinaryCache.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-filesystem/src/main/java/com/evolution/analysis/filesystem/GraphBinaryCache.java#L1502-L1669), [PartitionedGraphStore.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-filesystem/src/main/java/com/evolution/analysis/filesystem/PartitionedGraphStore.java#L196-L201), [LocalAnalysisRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/LocalAnalysisRunner.java#L2032-L2044), [WorkbenchApiMain.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/WorkbenchApiMain.java).
- **Thay đổi kỹ thuật:**
  1. Nối `GraphBinaryCache.encodeEvogbin2` / `decodeEvogbin2` làm định dạng lưu trữ và nạp chính cho đồ thị đã đóng gói (`KnowledgeGraph`), cho phép chia sẻ các lá Merkle context không thay đổi giữa hai commit (giảm `4–7×` dung lượng đĩa so với JSON).
  2. Trong `PartitionedGraphStore.build(...)`, bật `DEFER_LEAF_FORCE` trong suốt quá trình ghi hàng loạt các leaf, sau đó đồng bộ một lần duy nhất trước khi cập nhật root pointer nguyên tử (`fsync` root) để loại bỏ nghẽn I/O trên Windows NTFS và Docker `overlayfs`.

#### `B3` — Tối ưu `FULL` / `TOPOLOGY_FAST` & `Warm 1-File Edit` Cấp Tệp
- **Tệp & dòng neo:** [LocalAnalysisRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/LocalAnalysisRunner.java#L745-L1080), [ModuleIncrementalCache.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/ModuleIncrementalCache.java), [IncrementalSpringCache.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/ingestion/IncrementalSpringCache.java).
- **Thay đổi kỹ thuật:**
  1. Duy trì `PlatformSymbolCache` bất biến dùng chung theo `(jdkPath, release)` ở cấp process trong `WorkbenchApiMain` (tránh lặp lại chi phí đọc `jmods`/`ct.sym` ở từng job nhỏ trong `17/17 microSecEnD`).
  2. Khi job chạy qua benchmark/REST không có client SSE đang nghe (`!control.supportsProgressivePreviews()`), bỏ qua bước Stage 1 `FastJavaSkeletonScanner` + `PreliminaryGraphBuilder` để tránh parse hai lần.
  3. Khi sửa 1 tệp trong một module (`Warm 1-File Edit`): dùng `SourceAbiFingerprinter` xác định xem public ABI của tệp có đổi hay không; nếu ABI không đổi, tái sử dụng kết quả AST của các tệp khác trong cùng module (`ModuleIncrementalCache`), tái sử dụng kết quả Spring SAT của các slice COI không giao cắt (`IncrementalSpringCache`), và chỉ ghi đè đúng Merkle leaf thay đổi trong `EVOGBIN2`, vẫn kiểm định bit-identical `SHA-256` (`I2`).

#### `B4` — Streaming Mega-Repo Ingestion (`ThingsBoard` `1.95M` LOC trong `-Xmx6g`)
- **Tệp & dòng neo:** [LocalAnalysisRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/LocalAnalysisRunner.java#L1970-L1988), [StaticPolyglotScan.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/StaticPolyglotScan.java#L270-L325).
- **Thay đổi kỹ thuật:** Bỏ cấu trúc `TreeMap<String, byte[]>` giữ toàn bộ bytes mọi tệp của repo trong JVM heap cùng lúc; thay bằng streaming iterator đọc từng batch nhỏ (`<= 64 MB` hoặc `512` tệp) trực tiếp từ `RepositoryContentStore` (CAS) và giải phóng ngay `CompilationUnit` AST sau khi trích xuất xong bảng sự kiện.
- **Exit Gate Wave B:** Chạy kiểm chứng `3-Way Timing` (`n = 5`) trên *PetClinic* và *Shopizer*; xác nhận `100%` `SHA-256(Cold) == SHA-256(Warm NO_CHANGE)` và `SHA-256(Warm 1-File Edit) == SHA-256(Cold Edited)`; chạy *ThingsBoard* (`1.95M` LOC) hoàn tất ở `-Xmx6g`.

---

### Wave C — Nâng cao Độ chính xác Microservice, Java 21 Static Analysis & Spring SAT/COI (`Track B`, `I5 = 0`)

**Ràng buộc Cứng (`I5`):** Mọi quy tắc trích xuất mới chỉ được viết dựa trên chuẩn công nghiệp mở (Kubernetes YAML, Kustomize, Docker Compose, `.NET`, Python, Spring Cloud, Jakarta/Javax JAX-RS, WebFlux), tuyệt đối không chứa tên dịch vụ, thư mục hay lớp đặc thù benchmark.

#### `C1` — Khắc phục Suy giảm và Nâng Độ chính xác Polyglot (*Online Boutique* & Multi-Lang)
- **Tệp & dòng neo:** [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L118-L125), [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L824), [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L992), [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java#L3290), [StaticPolyglotScan.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/StaticPolyglotScan.java).
- **Thay đổi kỹ thuật (6 quy tắc chuẩn công nghiệp):**
  1. **Chuẩn hóa Layout & Test Module:** Gộp nhất quán thư mục code con theo `LAYOUT_CODE_SUBDIRS` (`*/src`, `*/app`) về module dịch vụ cha (ví dụ: `src/cartservice/src` → `cartservice`) và loại trừ `TEST_MODULE_DIR_NAMES` (`*/tests`, `*/e2e-tests`) khỏi tập thành phần triển khai.
  2. **Nhận diện Dịch vụ Python Độc lập:** Công nhận thư mục chứa `Dockerfile` kết hợp `requirements.txt` hoặc `pyproject.toml` là một thành phần dịch vụ triển khai (không đòi hỏi `setup.py`).
  3. **Hợp nhất Kubernetes `Service` ↔ `Deployment`/`StatefulSet`:** Khi một K8s `kind: Service` có `spec.selector` khớp nhãn `metadata.labels` của một `Deployment`/`StatefulSet`, hợp nhất thành cổng/metadata ingress của workload đó thay vì phát sinh nút dịch vụ thứ hai.
  4. **Phân tách `kustomize/components/*`:** Gắn cờ `OPTIONAL_OVERLAY` cho các manifest nằm trong thư mục `kustomize/components/` để không tính trùng hoặc đưa vào tập dịch vụ cốt lõi mặc định khi không được tham chiếu bởi `kustomization.yaml` chính.
  5. **Trích xuất K8s Workload Chạy Datastore/Broker:** Mọi K8s `Deployment`/`StatefulSet` sử dụng container image khớp `DATASTORE_IMAGE_TOKENS` hoặc `BROKER_TOKENS` (nhưng không có thư mục mã nguồn tương ứng) đều được trích xuất thành `INFRA_COMPONENT` (mở rộng cơ chế đã dùng cho Docker Compose sang Kubernetes).
  6. **Nối Biến Môi trường `*_ADDR` / `*_SERVICE_ADDR` & Bảo vệ `DFD_EXPORT`:** Trong các manifest Kubernetes/Compose, phân giải giá trị `env` có dạng `<service>:<port>` thành cạnh `CALLS_SERVICE` (`TrustTier.DECLARATIVE_CONFIG`); đồng thời giới hạn các quy tắc suy diễn Spring Cloud trong `DFD_EXPORT` chỉ kích hoạt khi phát hiện tín hiệu Spring Boot/Cloud để không làm suy giảm độ chính xác trên hệ thống gRPC/polyglot.

#### `C2` — Nâng Độ chính xác `17/17 microSecEnD` (`strict` & `dfd-export`) và Giảm Gap `PARTIAL` Trung thực
- **Tệp & dòng neo:** [DeclarativeTopologyProjection.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/polyglot/DeclarativeTopologyProjection.java), [JavaServiceSyntaxExtractor.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/JavaServiceSyntaxExtractor.java), [PassiveGeneratedStubSynthesizer.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/PassiveGeneratedStubSynthesizer.java).
- **Thay đổi kỹ thuật:**
  1. **Giảm `146 FP` & `219 FN` ở `Evo[strict]`:** Loại bỏ cạnh tự gọi (`src == dst`), cạnh tới thư viện chung không phải dịch vụ (`library`/`model`/`common` không có entrypoint), và phân giải trực tiếp ở chế độ `strict` các kết nối có bằng chứng tường minh: `@FeignClient(name/url/value)`, `RestTemplate`/`WebClient`/`RestClient` kèm giải `${...}` từ `application*.yml`/`bootstrap*.yml`, định tuyến Gateway/Zuul, và `@RabbitListener`/`@KafkaListener`/`@StreamListener`.
  2. **Khôi phục Toàn diện Endpoints (`17/17` apps):** Sửa lỗi kế thừa `@RequestMapping` cấp interface/class và bổ sung trích xuất endpoint cho Spring Data REST (`@RepositoryRestResource`) cùng WebFlux `RouterFunction` để đưa `piggymetrics` từ `6/10` lên `10/10` và chấm endpoint trên đủ `17/17` ứng dụng.
  3. **Mở rộng `PassiveGeneratedStubSynthesizer` (`I3` + `I4`):** Bổ sung sinh stub thụ động (`SYNTHETIC_GENERATED_PASSIVE`) cho phương thức truy vấn Spring Data JPA (`JpaRepository`/`CrudRepository`), Lombok (`@SuperBuilder`, `@Delegate`), MapStruct `@Mapping`, và Jakarta/Servlet annotations nhằm đóng hàng trăm khoảng trống năng lực thực tế mà không ẩn gap thật.

#### `C3` — Cải thiện Static Resolution trên Java 21 (`PetClinic Config A/B` & `Chained Generics`)
- **Tệp & dòng neo:** [Extraction.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/Extraction.java#L3403-L3450), [ReferenceResolution.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/ReferenceResolution.java), [ExplicitImportTypeSolver.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-javaparser/src/main/java/com/evolution/analysis/javaparser/ExplicitImportTypeSolver.java).
- **Thay đổi kỹ thuật:**
  1. **Chained Generic Method Return Resolution:** Tại `Extraction.resolveCall` (`L3403-3450`), khi `call.resolve()` ném `UnsolvedSymbolException` với receiver là `MethodCallExpr` mang kiểu trả về có tham số kiểu (`List<String>.get(0).trim()`), truy ngược kiểu receiver đã thế tham số kiểu (`typeParametersMap().replaceAll(returnType)`) để giải `trim()` trên `java.lang.String`.
  2. **Partial-Classpath Safe Fallback (`Config A`):** Khi thiếu JAR bên ngoài, tận dụng `ExplicitImportTypeSolver` kết hợp AST các lớp cùng repository để giải các lời gọi thuộc JDK (`java.*`/`javax.*`/`jakarta.*`) và phương thức khai báo trực tiếp trong repo (vẫn giữ `UNRESOLVED` cho phương thức từ JAR thiếu, bảo toàn `0` False Positive và `0` lỗi span).
  3. Chạy lại bộ đo `benchmarks/semantic-frontend-evaluation/run-controlled-microfixture.ps1` bằng `JavaParserFrontend 3.28.2` đối chiếu trực tiếp với `OpenRewrite 8.87.7`.

#### `C4` — Tăng tốc `ConeOfInfluenceSlicer` (`10×`) & Mở rộng Oracle `Boot 3.4` (`>= 100/415` Configs)
- **Tệp & dòng neo:** [ConeOfInfluenceSlicer.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/spring/condition/ConeOfInfluenceSlicer.java#L570-L608), [SpringDifferentialOracleTest.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/test/java/com/evolution/backend/analysis/SpringDifferentialOracleTest.java), [run_spring_differential_oracle.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_spring_differential_oracle.py#L51), [run_spring_differential_oracle.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_spring_differential_oracle.py#L1025-L1046).
- **Thay đổi kỹ thuật:**
  1. Thay thế `542` lượt BFS độc lập trong `ConeOfInfluenceSlicer.computeDetailedSlices` (`L570-608`) bằng thuật toán **Tarjan SCC + Memoized Topological Closure** trên đồ thị starter (tính đóng bao theo thứ tự topo một lần cho tất cả target), giảm thời gian cắt lát từ `508 ms` xuống `< 50 ms` và thu gọn `slicesExceedingBudget` (`> 64` biến) bằng cách loại trừ chuẩn xác các kiểu hạ tầng không cạnh tranh bean; kiểm chứng lại tương đương `5,000/5,000` mô hình Theorem 1.
  2. Mở rộng `SpringDifferentialOracleTest` trên `spring-boot-autoconfigure-3.4.0.jar` từ `16/415` lên `>= 100/415` cấu hình thực tế đa nhóm (Web, JDBC, Security, Cache, Jackson, AOP, Validation, Actuator) và bổ sung hạ tầng nhận diện `@ConditionalOnResource` / `@ConditionalOnJava` để giảm số bean `opaque`.
  3. Bổ sung `Dockerfile` và `/opt/evo-oracle/run-slice.sh` cho `evo-spring-oracle-sandbox:latest` còn thiếu trong `run_spring_differential_oracle.py:51`, đồng thời sửa `verify_closed_denominator_results` (`L1025-1046`) để kiểm chứng nghiêm ngặt độ khớp của mọi `MAY` witness và kiểm định hiệu chuẩn `may_exposure_ratio`.
- **Exit Gate Wave C:** `anti_overfitting_audit.py` đạt `0` leaks; *Online Boutique* `Comp F1 >= 0.96`; `17/17 microSecEnD` `strict Conn uF1 >= 0.78`; `JavaParser 3.28.2` đạt `7/7 (100%)` trên microfixture chained generics và `0` lỗi span; `T4` `SpringDifferentialOracleTest` (`>= 100` configs) & `RandomizedProjectedModelCountingEquivalenceTest` (`5,000/5,000`) `PASS`.

---

### Wave D — Hoàn thiện Chuỗi Sửa lỗi 4-Gate Fail-CLOSED, `30` Recipes Thực chiến & Sandbox `3–6 s` (`Track A + Track B`)

#### `D1` — Nối Sống `ClosedLoopRepairOrchestrator`, Khóa 4-Gate Fail-CLOSED & Kích hoạt `SALT` / `Dual-Slicing`
- **Tệp & dòng neo:** [ArchitectureQueryApi.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureQueryApi.java#L4636-L4877), [ClosedLoopRepairOrchestrator.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/ClosedLoopRepairOrchestrator.java#L244-L505), [RepairVerificationReport.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/RepairVerificationReport.java#L330-L496), [QmoodQualityModel.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/assessment/v2/QmoodQualityModel.java#L297-L320), [CapturedRepair.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/CapturedRepair.java#L1272-L1414), [RepairContextPlanner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/RepairContextPlanner.java#L1752-L1945).
- **Thay đổi kỹ thuật:**
  1. Thay vòng lặp ad-hoc tại `ArchitectureQueryApi.java:4636-4877` bằng lời gọi trực tiếp `ClosedLoopRepairOrchestrator.execute(...)` hỗ trợ đầy đủ `REFACTOR` (`<= 12` vòng) và `APR` (`m <= 5 × n <= 3`), phát `GAP_REPAIR_BUDGET_EXHAUSTED` khi hết ngân sách.
  2. Khóa chặt `RepairVerificationReport`:
     - `computeAstPurity()` (`L412-445`) gọi trực tiếp `AstRefactoringPurityVerifier.verify(...)` trên mã nguồn trước/sau.
     - `computeFourGateEvaluation()` (`L489`) chuyển sang **Fail-CLOSED**: `allGatesPassed = true` chỉ khi cả 4 cổng (`Compile&Test`, `JaCoCo` không `UNKNOWN_UNTESTED`, `AST Purity`, `Spring Preservation & QMOOD`) đều có `evaluated == true && passed == true`.
     - Sửa `L330-344` để không gắn nhãn `openRewriteLstVerified=true` cho các recipe `javac` `TextPatch`.
  3. Tại `QmoodQualityModel.fromGraphContext` (`L297-320`): thay các công thức proxy giả bằng tính toán thực tế từ visibility modifiers (`DAM`), phân bố kiểu tham số (`CAM`), phương thức `public` (`CIS`) và kế thừa/override (`MFA`/`NOP`) trong AST/SKG.
  4. Tại `CapturedRepair.offer()` (`L1272-1414`) & `ModelSources`: khi một tệp được xếp hạng `SIGNATURE_ONLY` bởi `SALT` (`RepairContextPlanner.compressContext`), **chỉ xuất chữ ký `Signature(n)`**, không đẩy kèm toàn văn thân tệp.
  5. Nối `RepairContextPlanner.buildDualSliceContext` (`L1752-1945`) vào `CapturedRepair.propose()`/`refineFromFeedback()`, thay vòng quét chuỗi `O(N)` (`L1765-1790`) bằng cạnh `java.calls` từ SKG và bổ sung nhận diện `@BeforeEach`/`@BeforeAll` kế thừa từ lớp test cha và `@Nested`.

#### `D2` — Nối & Mở rộng Kho Recipe từ `22` (`16` hoạt động) Lên `30` Recipes Có Kiểm chứng
- **Tệp & dòng neo:** [JavaRepairRecipes.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/JavaRepairRecipes.java#L12-L124), [OpenRewriteCompoundRecipes.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/OpenRewriteCompoundRecipes.java#L296-L1255).
- **Thay đổi kỹ thuật:**
  1. Đưa cả `6` compound recipes (`#17–#22`) vào `JavaRepairRecipes.candidates()` và sửa đường nối `BREAK_PACKAGE_SCC_CYCLE` gọi đúng `OpenRewriteCompoundRecipes.applyBreakPackageSccCycle(...)`.
  2. Vá 3 lỗi ngữ nghĩa của `EXTRACT_CLASS_GOD_DECOMPOSE` (`OpenRewriteCompoundRecipes.java:645-743`: tự động gắn `@Service`/`@Component` khi lớp tách có DI, cập nhật tham chiếu field trên lớp gốc và lớp mới); truyền `throws`/generics ở `BREAK_PACKAGE_SCC_CYCLE`; cấp classpath thật cho OpenRewrite `JavaIsoVisitor`.
  3. Bổ sung **8 recipes mới** (tổng cộng **`30` recipes hoạt động thực tế**):
     - `INLINE_METHOD` & `MOVE_AND_INLINE_METHOD` (hoàn thành `6/6` nhóm tái cấu trúc của `SWE-Refactor`).
     - `SPRING_FIX_SELF_INVOCATION_AOP` (tách phương thức `@Transactional`/`@Cacheable`/`@Async` bị self-call sang bean cộng tác để khôi phục proxy AOP).
     - `SPRING_FIX_SINGLETON_PROTOTYPE_SCOPE` (chuyển phụ thuộc prototype tiêm vào singleton sang `ObjectProvider<T>`).
     - `SPRING_QUALIFIER_DISAMBIGUATION` (thêm `@Qualifier`/`@Primary` cho xung đột đa bean).
     - `JSPECIFY_NULL_CONTRACT_REPAIR` (sửa lỗi Rule 7 JSpecify bằng `@Nullable` hoặc `Objects.requireNonNull` / guard theo witness SAT).
     - `FAIL_CLOSE_ADD_TIMEOUT_RESILIENCE` (thêm timeout/fallback an toàn cho lời gọi RPC fail-close).
     - `INTRODUCE_PARAMETER_OBJECT` (gói nhóm tham số dài theo chuẩn `RefAgent`).

#### `D3` — Vá `SKG-RTS`, Tăng tốc Multi-JDK Sandbox (`21–25 s → 3–6 s`) & Khép kín Step 6 Demo
- **Tệp & dòng neo:** [run.py](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-execution/src/main/resources/captured-repair/run.py#L903-L1215), [run.py](file:///d:/UIT/AI-native-verified-software-evolution/analyzer-execution/src/main/resources/captured-repair/run.py#L2467-L2490), [AffectedTestSelector.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/AffectedTestSelector.java#L242-L387), [CapturedRepairRunner.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/CapturedRepairRunner.java#L415-L501), [verify-demo.py](file:///d:/UIT/AI-native-verified-software-evolution/docs/fse-2027-tool-demo/verify-demo.py#L252-L355).
- **Thay đổi kỹ thuật:**
  1. **Sửa 2 lỗi RTS nghiêm trọng:** Truyền `-Dtest=${EVO_SELECTED_TESTS}` cho **cả candidate lẫn baseline** (`run.py:1167, 1211`); dùng FQN cho bộ lọc `-Dtest` và mở rộng `-pl` gồm cả module chứa test liên quan (`-pl <editedMods>,<testMods> -am`); coi bean Spring không có `@Scope` là `singleton` mặc định trong `AffectedTestSelector:555`; bổ sung nhận diện `@SpringBootTest` và tệp config tùy chỉnh (`@PropertySource`, `*-context.xml`).
  2. **Tăng tốc Multi-JDK Sandbox (`21–25 s → 3–6 s`, giữ 100% `I1`):**
     - Dựng sẵn 4 image bất biến `evo-tier1-jdk{8,11,17,21}-mvn:pinned` chứa JDK, Maven, `/opt/census`, `/opt/run.sh`, `/opt/jacoco/jacocoagent.jar` (xóa bỏ `docker build` / `docker rmi` mỗi lượt).
     - Truyền `--m2-readonly-mount` trong `CapturedRepairRunner.buildCommand` (`L415-501`), gắn mount read-only (`/inputs/candidate:ro`, `/inputs/baseline:ro`, `/inputs/m2-ro:ro`) qua `docker create` (`--network=none --read-only --cap-drop=ALL`).
     - Gộp tối đa 4 lượt chạy Maven JVM thành 1–2 lượt (`mvn -o -B -ntp -T 1C ... test jacoco:report`), tiêm `-javaagent:/opt/jacoco/jacocoagent.jar` tự động và xuất dữ liệu dòng `<line nr="..." ci="..."/>` cho `Dynamic Slice` + hiệu chuẩn `SKG-RTS`.
  3. **Step 6 trên `verify-demo.py`:** Thêm bước tự động kiểm thử sửa lỗi từ `repair/options` → `repair/propose` → `repair/verify (includeControl=true)` trên `fixture-spring-demo` (`OrderRoutingService`), xác minh `candidateOutcome == RESOLVED`, `negativeControlOutcome == PERSISTED`, `AstRefactoringPurityVerifier == true`, và `SpringPreservationChecker == true` có digest xác nhận.
- **Exit Gate Wave D:** Test hồi quy chứng minh 4-Gate Fail-CLOSED từ chối bản vá stub 2 dòng, `UNKNOWN_UNTESTED`, và bản vá làm tụt QMOOD; test `BehavioralDiffService` + RTS cross-module `PASS`; `Multi-JDK 8/11/17/21` `4/4 PASS` với thời gian `<= 8 s`/lượt; `verify-demo.py` đạt `6/6` bước.

---

### Wave E — Tối ưu GraphRAG Quy mô Lớn & Cứng hóa Đa Người dùng (`Track A + Track B`)

#### `E1` — Khắc phục 6 Nút thắt GraphRAG & Agent
- **Tệp & dòng neo:** [ArchitectureQueryService.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/query/ArchitectureQueryService.java#L880-L1095), [PreEditConfigGate.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/repair/PreEditConfigGate.java#L794), [ArchitectureAgent.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureAgent.java#L569), [ArchitectureAgent.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureAgent.java#L1782-L1871), [RepoMapBuilder.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/RepoMapBuilder.java#L880-L948), [SymbolEgoGraphExtractor.java](file:///d:/UIT/AI-native-verified-software-evolution/analyzer/src/main/java/com/evolution/analysis/query/SymbolEgoGraphExtractor.java#L643-L661), [CapturedSearchIndex.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/search/CapturedSearchIndex.java#L56-L58), [TacitMemoryStore.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/advisory/TacitMemoryStore.java#L75-L94).
- **Thay đổi kỹ thuật:**
  1. `ArchitectureQueryService.composeQuery`: cache `ComposeGraphIndex` theo `graph.identity()` (lập chỉ mục trước theo kind, canonical name, file path và danh sách kề) để `maxVisitedStates` chỉ đếm số bước duyệt thật; thêm hướng duyệt `OUT | IN | BOTH`.
  2. `PreEditConfigGate`: bỏ trần `scannedFiles > 400`, tra cứu trực tiếp qua SKG evidence và `CapturedSearchIndex` FTS5; mở rộng nhận diện cấu hình YAML tùy chỉnh, `applicationContext*.xml`, `.env`, `settings.py`.
  3. `ArchitectureAgent` & `ArchitectureChatModel`: đăng ký đủ `symbol_ego_graph`, `graph_compose_query`, `pre_edit_config_gate`, `search_captured_fts`, `tacit_memory_query`, và tham số `compactHints` vào `toolSchemas(...)`; thêm kiểm tra ký hiệu xuất hiện thật trên dòng trích dẫn kèm 1 lượt tự sửa trích dẫn khi sai.
  4. `RepoMapBuilder` & `SymbolEgoGraphExtractor`: mở rộng `InterfaceConsumerExpand` **hai chiều và xuyên context** (`Impl -> I <- Consumer` và `Consumer -> I <- Impl` qua `java.implements` + `spring.selected-binding`), ưu tiên cạnh thuộc dự án trước khi cắt ngưỡng `2,500` token.
  5. `CapturedSearchIndex`: lọc stop-word trước trần `16` từ khóa; giữ token ghép CamelCase/property song song với token tách; thêm `16` dòng chồng lấn (overlap) cho các chunk `80` dòng.
  6. `TacitMemoryStore`: bổ sung `graph.depends-on`, `java.extends`, `spring.selected-binding`, `syntax.calls`, `syntax.implements`, `syntax.injects` vào `PROPAGATION_EDGE_KINDS`, cache bảng kề theo `graphId`, giữ nguyên cách ly `canonicalLeakage = 0`.

#### `E2` — Cứng hóa Độ đồng thời & Độ bền cho Dịch vụ Nhiều Người dùng
- **Tệp & dòng neo:** [UserAccountStore.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/auth/UserAccountStore.java#L363-L545), [AnalysisJobs.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/AnalysisJobs.java#L58-L60), [AnalysisJobs.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/AnalysisJobs.java#L1011), [WorkbenchApiMain.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/WorkbenchApiMain.java#L333-L339), [WorkbenchApiMain.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/WorkbenchApiMain.java#L692-L759), [ArchitectureHttpServer.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/query/ArchitectureHttpServer.java#L126-L130), [RepositoryConnections.java](file:///d:/UIT/AI-native-verified-software-evolution/backend/src/main/java/com/evolution/backend/analysis/RepositoryConnections.java#L341-L352).
- **Thay đổi kỹ thuật:**
  1. Đưa thao tác hash `PBKDF2` (`210,000` vòng) ra ngoài `rwLock` của `UserAccountStore`; bổ sung sliding-window rate limiting theo IP và tài khoản tại tầng HTTP auth.
  2. Cho phép cấu hình linh hoạt và nâng giới hạn mặc định: `workers = 2–4`, `queued = 16`, `timeoutMillis = 900_000` (15 phút), hạn mức setup theo từng `userId` (thay cho trần toàn cục `32`), graph LRU `8`, HTTP listen backlog `128`, semaphore API `32`, và lập chỉ mục `LazyGraphPages` song song theo `graphId` (không xung đột khi 2 người dùng mở 2 đồ thị khác nhau).
  3. Lưu bền vững kết nối repository theo `userId` trong SQLite thay vì mất sạch sau mỗi lần khởi động lại server.
- **Exit Gate Wave E:** `composeQuery` trả kết quả `< 50 ms` trên đồ thị `>= 50,000` nút; `PreEditConfigGate` bao phủ `> 400` tệp; kiểm thử tải đồng thời login + phân tích nhiều user `PASS`.

---

### Wave F — Hiệu đính Harness, Thực đo Tái lập & Xuất Báo cáo Học thuật Mới (`Track B` — Tiết kiệm Quota)

**Phạm vi Tiết kiệm Quota (Out-of-Scope trong Wave F):** Không thực hiện đóng gói Zenodo zip (`package-artifact.py`), không sản xuất video screencast, và không tạo thêm tài liệu tiếp thị dư thừa. Wave F tập trung duy nhất vào 3 nhiệm vụ có giá trị kỹ thuật và khoa học trực tiếp:

#### `F1` — Sửa 5 Lỗi trong Bộ Harness Đánh giá (`benchmarks/e0-publication-suite/`)
- [anti_overfitting_audit.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/anti_overfitting_audit.py#L26): mở rộng quét `.sh`, `.yml`, `.yaml`, `.json`, `.xml` trong `src/main/resources/` và nạp thêm danh sách `zero_touch_blind_candidates` từ `blind_holdout_split.json`.
- [run_online_microsecend_benchmark.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_online_microsecend_benchmark.py#L159): giữ các cạnh self-loop ground truth trong `compute_prf_raw_gt`; truyền đúng `projectionProfile`; xuất đầy đủ `raw_gt_metrics` (`182/385/160`), `canon_metrics`, `endp_f1`, và gắn metadata `env_provenance`.
- [env_provenance.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/env_provenance.py#L139): sửa lỗi định dạng chuỗi dư `" ("`.
- [run_comprehension_checklist_benchmark.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_comprehension_checklist_benchmark.py#L418-L422): vá lỗ hổng bỏ qua Edit-Bias (kiểm tra cả fenced Java blocks `>= 4` dòng và chỉ thị chỉnh sửa mã); thay `5` repo giả định ở Tier-2 bằng các repository mã nguồn mở thật có SHA ghim sẵn.
- [run_phase5_statistical_ledger.py](file:///d:/UIT/AI-native-verified-software-evolution/benchmarks/e0-publication-suite/run_phase5_statistical_ledger.py#L62-L161): xóa toàn bộ dữ liệu hardcode, đọc và tổng hợp trực tiếp từ artifact JSON/CSV mới nhất.

#### `F2` — Chiến dịch Thực đo Gọn, Trung thực và Tái lập Được (`n = 5`, `100% SHA-256 Parity`)
1. **Các phép đo chạy trực tiếp bằng dữ liệu và cache cục bộ:**
   - `17/17 microSecEnD` (`strict` vs `dfd-export`, `TOPOLOGY_FAST` & `FULL`, đủ `Comp / Conn / Endp` + Wilcoxon–Holm + Cliff's $\delta$ + `RDP`).
   - `Online Boutique` (`Comp / Conn / gRPC`, `SYNTAX_FAST` & `FULL`) & `TeaStore` (`7` services, `48` JAX-RS/Servlet EPs, `3-Way Timing`).
   - `Shopizer` (`SYNTAX_FAST` `n = 5` & `FULL`) & `Spring PetClinic` (`3-Way Timing` `Cold / Warm NO_CHANGE / Warm 1-File Edit / Cold Edited` cho cả `SYNTAX_FAST` và `FULL`).
   - Đối chiếu `JavaParser 3.28.2` vs `OpenRewrite 8.87.7` (`PetClinic Config A/B` & `Java 21 Generic Microfixture`).
   - `T4` Spring Oracles mở rộng (`>= 100/415` Boot `3.4` configs + `5,000/5,000` `Projected #SAT` + `542` Boot `3.5` COI slices).
   - `Multi-JDK 8/11/17/21` Sandbox & `verify-demo.py` đủ `6/6` bước (`jar` và `jar-online`).
2. **Mở rộng có chọn lọc (khi có mạng/hạ tầng ngoài) & Tuyên bố Minh bạch:**
   - Chạy tối thiểu `2` repo **Zero-Touch Blind Holdout** chưa từng xem trong quá trình chỉnh luật (ví dụ: `sock-shop`, `robot-shop`, hoặc tập `Micans`) và *ThingsBoard* (`1.95M` LOC) ở `-Xmx6g`.
   - Mọi phần phụ thuộc ngoài chưa chạy (như `Ubuntu 24.04 LTS` bare-metal hoặc bộ câu hỏi cần LLM API trả phí) được ghi chú rạch ròi trong bảng phân định phạm vi, tuyệt đối không ngoại suy hay điền số giả.

#### `F3` — Hợp đồng Văn phong Học thuật & Xuất Báo cáo Mới
Tái tạo toàn bộ biểu đồ (`fig1–fig4`) trong `docs/assets/evo-report/` trực tiếp từ raw JSON/CSV artifacts, cập nhật [evo-comparative-evaluation-report.md](file:///d:/UIT/AI-native-verified-software-evolution/docs/evo-comparative-evaluation-report.md) và xuất file **PDF báo cáo mới** tuân thủ nghiêm ngặt **Hợp đồng Văn phong Học thuật (Academic Writing Contract)**:

| Nguyên tắc | Yêu cầu Áp dụng khi Viết Báo cáo (`evo-comparative-evaluation-report.md` & PDF) |
|---|---|
| **Ngắn gọn & Khách quan** | Trình bày súc tích theo chuẩn IEEE/ACM; mỗi khẳng định định lượng phải gắn kèm mẫu số (`n`), điều kiện môi trường, và nêu thẳng hạng mục đối thủ vượt trội hơn. |
| **Cấm Từ ngữ Phi học thuật / Cường điệu** | Tuyệt đối không dùng các từ cảm tính hoặc phóng đại (ví dụ: *"siêu nâng cấp"*, *"peak"*, *"vũ khí hủy diệt"*, *"đỉnh cao"*, *"cứu demo"*, *"đánh bại áp đảo"*, *"hoàn hảo"*). Dùng cách diễn đạt khoa học chuẩn mực (*"cải thiện"*, *"vượt trội trên thước đo X"*, *"giảm độ trễ từ A xuống B"*, *"khắc phục điểm nghẽn"*). |
| **Cấm Dịch Ngượng Anh–Việt** | Giữ nguyên thuật ngữ chuyên ngành quốc tế đã thông dụng trong văn bản tiếng Việt kỹ thuật (tránh lối dịch máy móc kiểu *"đồ thị cái tôi"* → dùng **`ego-graph`**; *"cắt lát nón ảnh hưởng"* → dùng **`Cone-of-Influence (COI) slicing`**; *"độ thuần túy cây cú pháp"* → dùng **`AST Purity`**; *"truy vấn phản thực tế"* → dùng **`counterfactual causality`** hoặc mô tả chính xác cơ chế; *"làm giàu mù"* / *"mẫu số đóng"* chỉ dùng khi kèm thuật ngữ gốc **`closed denominator`**). |

---

## 4. Ma trận Mục tiêu Định lượng (`CONFIRMED` Cũ & Hiện tại vs. `HYPOTHESIS` Sau Nâng cấp)

> Các cột *PDF cũ (`cb79c322`)* và *Hiện tại (`01/12`)* phản ánh số liệu `CONFIRMED` từ báo cáo PDF đính kèm và artifact gốc trên đĩa; cột *Mục tiêu Sau Wave A–F* là chỉ tiêu kỹ thuật `HYPOTHESIS` cần xác minh lại bằng thực đo tại Wave F.

| Chỉ số / Benchmark (Đối chiếu SOTA) | PDF Cũ (`cb79c322`) | Hiện tại (`01/12/2026`) | Mục tiêu Sau Wave A–F (`HYPOTHESIS`) | Đối chiếu SOTA Chuẩn |
|---|---|---|---|---|
| **Web Demo Stability & WAN Payload** | Chưa đo | Crash WebGL2, MCP `403`, `1.83 MB` (`36` req) | `0` crash, `0` nút chết, tải đầu `< 350 KB` gzip + `ETag`, UX tối giản cho dev | Công cụ vận hành ổn định trong 1 container |
| **Ma trận Năng lực 10 Tiêu chí (Bảng 3.1)** | `8 ✓, 2 (✓)` | `8 ✓, 2 (✓)` | `10/10 ✓` (Blind Microservice Holdout + 4-Gate Fail-CLOSED thật) | Phủ đồng thời toàn bộ 10 trục kỹ thuật |
| **Shopizer `SYNTAX_FAST` (Cold / Warm NC)** | `> 180 s` (Timeout) | `8.46 s` / `6.51 s` (`1.30×`) | **`< 2.5 s` Cold / `< 0.4 s` Warm (`> 15×`)** | Nhanh tương đương/hơn `Chinthareddy DKB` (`2.81 s`) |
| **PetClinic `Warm 1-File Edit` (`FULL` / `FAST`)** | Drift `SHA-256` | `7.48 s` (`1.00×`) / `0.92 s` (`1.02×`) | **`< 1.8 s` (`> 4×`) / `< 0.25 s` (`> 3.5×`)**, `100%` `SHA-256` | Chứng minh incremental thực chất (không chỉ memoization) |
| **EMSE '25 (`17/17`) `strict` Conn uF1** | `0.01` (`5` repos) | `0.4733` (`146 FP, 219 FN`) | **`>= 0.78`** (`0` hardcode `I5`) | Thu hẹp khoảng cách giữa bằng chứng `strict` và `dfd` |
| **EMSE '25 (`17/17`) `dfd` Comp / Conn / Endp uF1** | `0.80 / 0.01 / 0.55` | `0.9632 / 0.9266 / 0.8713 (5r)` | **`>= 0.98 / >= 0.94 / >= 0.88 (17/17)`** | Vượt `code2DFD` (`0.975 / 0.885 / 0.664`) và `RAD` (`0.790`) |
| **EMSE '25 (`17/17`) Cold Runtime** | `49.2 s` | `48.8 s` (`FULL`) | **`< 7–10 s` (`TOPOLOGY_FAST`) / `< 20 s` (`FULL`)** | Ngang hoặc nhanh hơn `code2DFD` (`7.3 s`) |
| **Online Boutique Comp / Conn F1 (5 langs)** | `0.96` / `0.81` | `0.7200` (`4 FP, 3 FN`) / `0.9091` | **`0.96–1.00` Comp / `0.94–1.00` Conn (`15–16/16`)** | Áp sát `Ripple eBPF` (`1.00`) không cần Kubernetes |
| **TeaStore (JAX-RS/Servlet)** | `0` EP / `0.76×` Warm | `48` EP / `9.85×` Warm (`7` svc) | **`48` EP / `> 15×` Warm / `< 8 s` Cold** | Vượt các công cụ chuyên Spring (`0` EP) |
| **Java Static vs OpenRewrite (`Config A` / `Generic`)** | `52.73%` / `85.71%` (`0` span err) | `52.73%` / `85.71%` (chưa đo lại) | **`>= 60%` Config A / `100.0%` (`7/7`) Generic, `0` lỗi span** | Vượt `OpenRewrite 8.87.7` trên cả 3 bài (`0` vs `89`/`57` lỗi span) |
| **Spring Boot `3.4` Oracle & COI Speed** | Synth only (`79/79`) | `50/50` (`16/415` cfg), `508 ms` COI | **`>= 100/415` cfg (`0` False-MUST/NEVER), `< 50 ms` COI** | Bao phủ Boot `2–4`, Spring `7` `BeanRegistrar`, JSpecify |
| **Mega-Repo Scale (*ThingsBoard* `1.95M` LOC)** | `MEMORY_LIMIT` (`-Xmx8g`) | Chưa đo lại | **Hoàn tất sạch (`< 30 s` `FAST` / `< 600 s` `FULL`) ở `-Xmx6g`** | Giải quyết nút thắt tràn bộ nhớ trong báo cáo |
| **Repair Recipes, 4-Gate & Multi-JDK Sandbox** | `16` recipes; `9/9` QEMU | `22` (`6` chết), 4-Gate rubber-stamp, `21–25 s` | **`30` recipes thật (`6/6` `SWE-Refactor` + Spring/JSpecify/Fail-Close), 4-Gate Fail-CLOSED, Sandbox `3–6 s`** | Xác thực đồng thời Compile, Test, AST Purity, Spring, QMOOD |
| **LLM Token Cost (`SALT`) & GraphRAG** | `N/A` / Timeout | `SALT` bị phá, `composeQuery` nghẽn `> 25k` nút | **Giảm `50–75%` token LLM; `composeQuery < 50 ms` trên mega-repo; `PreEditConfigGate` phủ `100%` tệp** | Đạt chuẩn `Chinthareddy DKB` + `RepoProbe` + `PRAXIS` |

---

## 5. Ma trận Kiểm chứng (`T0–T4`), Quản trị Rủi ro & Checklist Thực thi

### 5.1. Lệnh Kiểm chứng Chuẩn theo Từng Wave (Windows PowerShell 5.1 — Dùng `;`, Luôn Trích dẫn `-D`)

Theo [docs/testing.md](testing.md):
- **Sau Wave A (Web UI + HTTP/MCP):**
  ```powershell
  Get-ChildItem backend\src\main\resources\web\*.js | ForEach-Object { node --check $_.FullName; if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE } }; node --test backend\src\test\js\workbench-model.test.cjs; .\mvnw.cmd -o -B -ntp -pl .,backend '-Denforcer.skipRules=reactorModuleConvergence' '-Dtest=ArchitectureHttpServerTest,ArchitectureChatTest,Wave3LastMileChasmTest,Wave4EnterpriseMcpAndCiTest' '-Dtest.failIfNoTests=false' '-Dtest.failIfNoSpecifiedTests=false' test
  ```
- **Sau Wave B & C (Storage, Performance, Polyglot, JavaParser, Spring SAT):**
  ```powershell
  python benchmarks\e0-publication-suite\anti_overfitting_audit.py; .\mvnw.cmd -o -B -ntp -pl .,analyzer,analyzer-filesystem,analyzer-javaparser,analyzer-treesitter,backend '-Dtest=IncrementalCdclAndCoiSlicerTest,RandomizedProjectedModelCountingEquivalenceTest,SpringDifferentialOracleTest,PolyglotScanTest,ReadinessReportsTest' '-DargLine=-Xmx2048m' '-Dtest.failIfNoTests=false' '-Dtest.failIfNoSpecifiedTests=false' test
  ```
- **Sau Wave D & E (Repair 4-Gate, RTS, Sandbox, GraphRAG, Multi-User):**
  ```powershell
  .\mvnw.cmd -o -B -ntp -pl .,analyzer,analyzer-execution,backend '-Dtest=ClosedLoopRepairOrchestratorTest,AstRefactoringPurityVerifierTest,AffectedTestSelectorTest,CapturedRepairRunnerTest,UserAccountStoreTest,ArchitectureChatTest' '-Dtest.failIfNoTests=false' '-Dtest.failIfNoSpecifiedTests=false' test; python docs\fse-2027-tool-demo\verify-demo.py --mode jar; python docs\fse-2027-tool-demo\verify-demo.py --mode jar-online
  ```
- **Sau Wave F (Toàn bộ Suite Benchmark & Structure Check):**
  ```powershell
  python .agents\evals\check-structure.py; python -m unittest discover -s benchmarks\e0-publication-suite -p "test_*.py"
  ```

### 5.2. Quản trị Rủi ro Kỹ thuật

| Rủi ro | Mức độ | Biện pháp Phòng ngừa |
|---|---|---|
| **Lệch `SHA-256` khi tối ưu Incremental Cache / `EVOGBIN2` (Wave B)** | Cao | Bắt buộc kiểm thử `Cold == Warm NO_CHANGE` và `Warm 1-File Edit == Cold Edited` trên *PetClinic*, *Shopizer* và *ewolff* sau mỗi thay đổi cache. |
| **Vi phạm `I5` khi nâng F1 *Online Boutique* & `microSecEnD` (Wave C)** | Cao | Mọi quy tắc mới viết theo chuẩn K8s/Compose/Spring/Python/.NET; chạy `anti_overfitting_audit.py` mở rộng và đối chứng trên tập `zero_touch_blind_candidates`. |
| **Tăng độ phức tạp UI khi đưa lại tính năng (Wave A)** | Trung bình | Khóa cứng danh sách `5–6` tab chính trên thanh điều hướng; không đưa màn hình học thuật nội bộ vào UI; tách toàn bộ script không dùng khỏi `index.html`. |
| **Sai lệch thời gian đo trên Windows NTFS / Defender (Wave F)** | Trung bình | Chạy lặp `n = 5`, báo cáo `Median ± IQR`, gắn nhãn môi trường rõ ràng từ `env_provenance.py`, không gắn nhãn Windows là Linux bare-metal. |

### 5.3. Checklist Thực thi Tuần tự

- [x] **Pre-flight:** Đã chốt commit checkpoint `e1b6d2b` trên `main` (`93` tệp pre-Wave-A, chưa push).
- [x] **Wave A (`A1–A4`):** Đã commit trên `main` tại `1ca4a82` (`25` tệp, chưa push): vá crash WebGL2 `engineBadge`, MCP `403` qua proxy (`EVO_PUBLIC_BASE_URL` / forwarded host), `graph-explorer.js` (`404`/`400`/`403` + `formatGraphPath`), dead click `Vertical Trace` & `try/catch`; giữ UX tinh gọn `5–6` tab (`Compare` ẩn khi `< 2` snapshots) + pill `I3` + `Result` `scoreV2`/`sccCount` + giải thích `WITHHELD`/Spring/Repair (`Config-only`) dễ hiểu + chat `View citations (N)`; khôi phục Auth/PAT/Team Admin & `VIEWER` guards; bật gzip/`ETag`/`304`/lazy-load (`214.6 KB` gzipped) & tối ưu Canvas 2D spatial hash + Pointer pinch-zoom (`48/48` Node, `55/55` Maven `T3`, `0` leaks, `verify-demo.py` `jar`/`jar-online` **PASS**, JAR `00E34387B5BB5253...`).
- [x] **Wave B (`B1–B4`):** Đã commit trên `main` tại `a342a0d` (`27` tệp, chưa push): CAS pointers không nhúng `bytesBase64` trong `SYNTAX_FAST` + `SyntaxFastFileCache` (Pass 1/Pass 2 + `.sfp1`) + `revision_aliases` / `NO_CHANGE_ALIAS_REUSE` trong `SqliteInventoryStore`/`StreamingRepositoryAcquirer` (`B1`); nối `EVOGBIN2` Merkle-subtree lưu chính (`evo.graph.evogbin2Primary=true`, `merkle-v2/by-canonical/<hex>.ref`, deferred leaf `fsync` & lazy `jsonPath`) (`B2`); process-level `CachedPlatformEntry` + async prewarm, `progressivePreviews` API/UI opt-out (`evo.progressive.previews=false` / `requireSubscriber`), tách `passiveStubFqns` khỏi `hasAndroidActivity` trong `ModuleIncrementalCache` (`FORMAT_VERSION=6`) + `Extraction` (`touchesPassiveStubs`), và LRU `COMPILE_CACHE` ở `SlicedDdnnfCompiler` (`B3`); streaming `compatibilityStreaming` + `runSyntaxFastStreaming` (`B4`). Kiểm chứng: `node --check`, `39/39` Node, `91/91` Maven `T3`, `810` tệp `0` leaks, `verify-demo.py --mode jar` **PASS** (chạy đo `3-Way n=5` & *ThingsBoard* `-Xmx6g` ở Wave F).
- [x] **Wave C (`C1–C4`) & Wave D (`D1–D3`):** Đã commit trên `main` tại `c0247e4` (`56` tệp, chưa push): hoàn thiện toàn bộ static/K8s/WebFlux/generated-stub/Java21/Spring Boot 3.4 COI (`C1–C4`, `49/49` Python + `157/157` Maven `T3+T4`) và `ClosedLoopRepairOrchestrator` Fail-CLOSED 4-Gate + `30` recipes + `SKG-RTS`/Multi-JDK/`verify-demo.py` `6/6` (`D1–D3`, `27/27` Python + `28/28` repair Maven + `verify-demo.py` `jar`/`jar-online` **PASS**).
- [x] **Wave E (`E1–E2`):** Hoàn thành mã nguồn trong working tree (chưa commit): **(`E1`)** `ComposeGraphIndex` LRU (`8`) + `EdgeDirection` (`OUT|IN|BOTH`) `< 50 ms` trên `>= 50k` nút; `PreEditConfigGate` bỏ trần `400` tệp (`I6`) + FTS5 + Spring XML (`applicationContext*.xml` fix)/`.env*`/Python `settings.py`; `ArchitectureAgent` `22/27` tools + `compactHints` + `SYMBOL_NOT_ON_CITED_LINE` + tự sửa trích dẫn `1`-shot; `RepoMapBuilder` 2-way `InterfaceConsumerExpand` cross-context & `SymbolEgoGraphExtractor` ưu tiên `PROJECT`; `CapturedSearchIndex` `camel-snake-unicode61:v2` lọc stop-words trước giới hạn `16`, bảo toàn compound tokens, overlap `16` dòng (`stride=64`); `TacitMemoryStore` mở rộng cạnh lan truyền + cache kề 2 chiều LRU (`8`). **(`E2`)** `UserAccountStore` tách `PBKDF2` khỏi `rwLock`, `AuthRateLimiter` sliding-window IP/account (`429 RATE_LIMITED` + `Retry-After`) trong `AuthHttpApi`/`ArchitectureHttpServer`, backlog `128`, `ApiLimits <= 64` (Workbench `32`), `AnalysisJobs.Limits` multi-worker + `fromEnvironment()` + quota `32`/user, `LazyGraphPages` song song + `WorkbenchGraphs` LRU (`8`, `loader=4`), và `ConnectionCatalog` SQLite WAL (`connections.db`) bền vững đa user + auto-migrate dữ liệu cũ. Kiểm chứng: `anti_overfitting_audit.py` (`811` tệp, `0` leaks), `26/26` `analyzer`, `99/99` `backend` (`15` lớp test), `cli` `test-compile` PASS, `verify-demo.py --mode jar` (`6/6`) & `--mode jar-online` (**PASS**).
- [ ] **Wave F (`F1–F3`):** Vá 5 lỗi harness; chạy thực đo gọn `n = 5` + blind holdout; tái sinh `fig1–fig4` từ raw JSON/CSV; cập nhật [evo-comparative-evaluation-report.md](evo-comparative-evaluation-report.md) và xuất PDF mới theo Hợp đồng Văn phong Học thuật (không đóng gói Zenodo/quay video để tiết kiệm quota).
