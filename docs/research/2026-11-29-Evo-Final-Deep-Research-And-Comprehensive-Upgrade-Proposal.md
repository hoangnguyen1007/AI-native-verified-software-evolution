# NGHIÊN CỨU CHUYÊN SÂU & ĐỀ XUẤT NÂNG CẤP TRIỆT ĐỂ CUỐI CÙNG CHO NỀN TẢNG EVO (TRACK A SẢN PHẨM & TRACK B CÔNG BỐ CORE A\* / Q1)

**Ngày kiểm toán & tổng hợp:** `2026-11-29` | **Git HEAD sống:** `ec033ff` (`main`, 8-module Maven reactor, JDK `21`, Maven `3.9.16`)  
**Phạm vi kiểm toán:** Đối soát trực tiếp mã nguồn sản xuất (`src/main/`), 3 luồng kiểm toán chuyên sâu song song (`Track B1` lõi thuật toán & `Đột phá 1–5`; `Track A` sản phẩm Web UI / MCP / CI-CD; `Track B2` hiệu năng / thực nghiệm / bản thảo `FSE 2027 Tool Demo`), tổng hợp toàn bộ **19 công trình SOTA** trong [`docs/paper/catalog.json`](../paper/catalog.json) và **4 mặt trận SOTA mới nổi giai đoạn 2025–2027** (`SWE-EVO`, `Multi-SWE-bench`, `Spring Framework 7 / Boot 4`, `SAT Competition PMC/PWMC` & hệ sinh thái `SCIP/CodeQL/OpenRewrite MCP`).

> **Kết luận Tóm tắt (2 Câu):** Mặc dù Evo đã hoàn tất khung kỹ thuật `Phases 0–4` (`25/25` WPs) và `Đột phá 1–5` trên nhánh kiểm thử cục bộ (`140/140` Maven, `29/29` `T4` Oracles, `4/4` Multi-JDK Docker), kiểm toán mã nguồn trực tiếp chỉ ra **4 đứt gãy chí mạng** — gồm các lỗ hổng tính vững toán học trong `Đột phá 1–5`, hố ngăn kết nối cuối cùng khiến `9/10` động cơ mũi nhọn chưa lên Web UI/REST/MCP, lỗi không short-circuit của `--mode=syntax-fast` khiến *Shopizer* chạy `88.14 s`, và `0/7` chiến dịch thực nghiệm ngoài hoàn tất — đủ sức dẫn tới **Reject / Major Revision** tại hội nghị CORE A\*. Tài liệu này đề xuất **Kế hoạch Nâng cấp Triệt để Cuối cùng gồm 6 Đợt (`Wave 1–Wave 6`, `U1.1–U6.2`)** nhằm đóng kín đồng thời mọi lỗ hổng phản biện (đẩy xác suất chấp nhận `FSE '27 Demo` lên `85–92%`, `OOPSLA '27 R2` / `ICSE '28` lên `75–85%`, `EMSE/TOSEM` lên `85–92%`) và đưa 100% giá trị khoa học thành năng lực sử dụng thực tế hằng ngày cho kỹ sư phần mềm và AI coding agents.

---

## Quy ước Nhãn Nhận thức (Epistemic Labels)

- **`CONFIRMED`**: Đã kiểm chứng trực tiếp trên mã nguồn `src/main/`, tệp cấu hình, log chạy thực tế, PDF/DOI gốc hoặc tài liệu chính thức của hội nghị.
- **`PROVISIONAL`**: Giải pháp thiết kế/ước lượng kỹ thuật được suy dẫn trực tiếp từ hồ sơ mã nguồn đã đọc, chờ đo lại sau khi triển khai.
- **`HYPOTHESIS`**: Dự báo định lượng về độ chính xác, tốc độ hoặc xác suất trúng tuyển sau nâng cấp, cần thực nghiệm kiểm chứng.
- **`OPEN QUESTION`**: Hạng mục chưa đọc sâu hết hoặc phụ thuộc nguồn lực ngoài máy (phần cứng Linux, ngân sách LLM API, người chấm độc lập).

---

## Chương 1 — Kiểm toán Phản biện (Red-Team Audit) Lõi Thuật toán & `Đột phá 1–5`: 10 Lỗ hổng Sẽ Bị PC Hội nghị CORE A\* Đánh Rớt

Kiểm toán từng dòng mã trên các tệp sản xuất cốt lõi tại `HEAD ec033ff` phát hiện **10 khuyết tật nghiêm trọng (`6` CRITICAL, `4` HIGH)** trong chính các động cơ vừa đóng của `Phases 0–4` và `Đột phá 1–5`. Nếu nộp bản thảo nghiên cứu (đặc biệt là `OOPSLA`, `ICSE`, `FSE`, `ISSTA`) khi chưa vá các lỗ hổng này, hội đồng phản biện chuyên ngành Phân tích tĩnh / SAT / APR sẽ bác bỏ trực tiếp phần chứng minh tính vững (soundness) và kết quả thực nghiệm.

### 1.1. Bảng Tổng hợp 10 Khuyết tật Lõi Thuật toán (`CONFIRMED`)

| Mã | Mức độ | Động cơ / Thành phần | Vị trí `file:line` Xác minh Trực tiếp | Bản chất Khuyết tật | Nguy cơ trước PC CORE A\* |
| :--- | :---: | :--- | :--- | :--- | :--- |
| **`[P2-1]`** | **CRITICAL** | Projected `#SAT` (`SlicedDdnnfCompiler`, Đột phá 1) | `SlicedDdnnfCompiler.java:142-163, 188-193, 366-380, 543-598, 606-662, 1034, 1065-1066, 1156-1387, 1411, 1497-1511` | `max(high, low)` trên nút `KIND_OR` của biến $Y$ thiếu kiểm tra thứ tự $E$-trước-$Y$; `sampleUniformUnder` dùng số đếm chưa chiếu | **Bác bỏ Định lý 1 (`#∃Y` đếm sai âm thầm)** |
| **`[P2-2]`** | **HIGH** | PB-CDCL (`IncrementalCdclReasoner`) | `IncrementalCdclReasoner.java:48-71, 253-255, 1081-1086, 1110-1115, 1189-1242, 1260-1357` | Chỉ làm yếu về mệnh đề Boolean (thiếu Cutting-Planes); LBD kém ở Pass 2; region methods gọi lại `ExhaustiveConfigurationReasoner` | Thất bại trên công thức PB dày và lộ đứt nối nội bộ |
| **`[P2-3]`** | **HIGH** | 2-Sided SpEL & Binary PB (`ConditionEvidenceLowering`, Đột phá 3) | `ConditionEvidenceLowering.java:288-291, 323-326, 517-553, 640-740, 749-815, 900-982` | Trần cứng 24-bit ném `ArithmeticException` (timeout ms sập ngay); 2 hàm PB là utility rời, chưa nối vào `lower(...)` | Vi phạm `I3` & Đột phá 3 chưa chạy trong luồng chính |
| **`[P2-4]`** | **CRITICAL** | Directed Starter COI (`ConeOfInfluenceSlicer`) | `ConeOfInfluenceSlicer.java:245-250, 378-403, 419-428, 492-498, 772-800`; `BytecodeAutoConfigScanner.java:224, 1675` | Xóa kiểu generic `ObjectProvider<T>`/`List<T>` làm rớt toàn bộ producer không có thứ tự; API 3-arg bỏ `supertypesByType`; bỏ qua `annotationTargets` | **Vi phạm khẳng định Over-Approximation Soundness** |
| **`[P2-5]`** | **CRITICAL** | Variability-Aware Proxy Trap (`SpringProxyTrapDetector`, Đột phá 2) | `SpringProxyTrapDetector.java:328-351, 353, 501-526, 731-738, 743-775` | Không gọi `IncrementalCdclReasoner`, bỏ qua `application.yml`; gán nhầm mọi `import`/`new Foo()` thành DI site; **khối `if` rỗng** bỏ self-invocation mức lớp | Bão FP trên injection sites & FN trên class-level `@Transactional` |
| **`[P1-1]`** | **CRITICAL** | Fail-Close & Transitive Cascade (`FailCloseResilienceAnalyzer`, Đột phá 4) | `FailCloseResilienceAnalyzer.java:863-929, 955-964, 982, 1068-1075, 1117-1121, 1690-1708` | Thiếu summary ở caller trung gian lại truyền thẳng `downstream` (báo sai `FAIL_CLOSE`); nối cascade theo tên service bỏ qua `(outboundId -> inboundId)` | Báo sai cascading failure & vi phạm `I3` |
| **`[P1-2]`** | **HIGH** | Polyglot Topology & Scope (`DeclarativeTopologyProjection`, `PolyglotScopeGraphResolver`) | `DeclarativeTopologyProjection.java:399-410, 452-454, 1623-1679, 1781`; `PolyglotScopeGraphResolver.java:76-90` | Khớp broker bằng substring thô (`existingRabbit != null ? ...`); regex 1 dòng bỏ qua `go.mod replace (...)` nhiều dòng & Cargo workspace | Hạn chế độ phủ trên repo Go/Rust/AMQP thật |
| **`[P3-1]`** | **HIGH** | Intra-Procedural Slicer (`JavaMethodSlicer`) | `JavaMethodSlicer.java:41-47, 130-196` | Cắt lát thuần nội phương thức AST, không alias heap/field, không xuyên lời gọi, cắt trần BFS `80/500` | Bỏ sót định nghĩa biến qua helper hoặc `Lombok`/`MapStruct` |
| **`[P4-1]`** | **CRITICAL** | 4-Gate Orchestrator (`ClosedLoopRepairOrchestrator`) | `ClosedLoopRepairOrchestrator.java:255-259, 378-431, 509-522` | **Cả 4 cổng đều Fail-OPEN** khi `Optional.empty()` hoặc `UNKNOWN_UNTESTED`; chế độ `APR` `break` ngay ở bản vá `plausible` đầu tiên trước khi kiểm 4 cổng | Bản vá chưa kiểm chứng vẫn đạt `allFourGatesPassed == true` |
| **`[P4-2]` & `[P4-3]`** | **CRITICAL / HIGH** | Hybrid OpenRewrite & AST Purity (`OpenRewriteCompoundRecipes`, `AstRefactoringPurityVerifier`) | `OpenRewriteCompoundRecipes.java:103, 202-233, 302, 385-425, 473-491, 590-665, 739-768`; `AstRefactoringPurityVerifier.java:231-237, 378-496, 514, 543-566, 618-632` | 5/6 công thức sửa bằng `split("\\R")` & `.replace(field+".", "this.")`, làm mất `throws`, sai overload, hỏng `final`/DI; Gate 2 bỏ qua annotation lớp (`@Transactional`/`@Scope`) & inner class trùng tên | Phá hỏng biên dịch / ngữ nghĩa & để lọt stub 2 dòng (`int r=0; return r;`) |

---

### 1.2. Phân tích Cơ chế Từng Khuyết tật Trọng yếu & Phản ví dụ

#### 1. `[P2-1]` Lỗ hổng Tính vững trong Projected `#SAT` (`#∃Y. Φ(E, Y)`) — `Đột phá 1`
Tại [`SlicedDdnnfCompiler.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/truth/SlicedDdnnfCompiler.java) (dòng `644–656`), hàm `computeProjectedCounts` xử lý nút `KIND_OR` của biến `var` như sau:
- Nếu `projectedMask[var] == true` (biến ngoại sinh $E$): cộng `counts[high].add(counts[low])`.
- Nếu `projectedMask[var] == false` (biến nội sinh $Y$ bị loại bằng lượng từ tồn tại): lấy `counts[high].max(counts[low])`.

Về mặt lý thuyết biên dịch tri thức (Darwiche & Marquis; Projected d-DNNF của Audemard, Lagnieu & Marquis), phép tính $\max(c_{\text{high}}, c_{\text{low}})$ trên cây `d-DNNF` tại nút quyết định biến $Y$ **CHỈ đúng đắn (sound)** khi mọi nút $Y$ đều không nằm phía trên bất kỳ biến $E$ nào (tức là các cây con dưới $Y$ chỉ chứa các biến bị loại, nên $c_{\text{high}}, c_{\text{low}} \in \{0, 1\}$, không mang phân biệt giữa các gán giá trị $E$).

Tuy nhiên, mã nguồn thực tế có **3 lỗ hổng nối tiếp**:
1. `countProjectedModels(Set<String> exogenousVarNames)` (`:543–547`), `countProjectedModelsUnder(...)` (`:553–564`), và `projectedExposureRatio(...)` (`:570–578`) nhận bất kỳ tập `exogenousVarNames` nào tại thời điểm truy vấn thông qua `buildProjectedMask` (`:580–598`) mà **không kiểm tra** liệu DAG đã biên dịch có tuân thủ thứ tự quyết định $E$-trước-$Y$ hay không.
2. `SliceProblem.of(...)` (`:142–156`), `SliceProblem.fromFormula(...)` (`:158–163`), và `SliceBuilder.build()` (`:366–380`, bất cứ khi nào không gọi tường minh `markExogenous`/`markEndogenous`) đều để `projectedDecisionVars == null`, khiến `isProjectedDecisionVar(v)` (`:188–193`) trả về `true` cho mọi biến. Hệ quả là `pickDecisionVar` (`:1497–1511`) tự do chọn phân nhánh biến nội sinh $Y$ phía trên $E$.
   - **Phản ví dụ tối giản:** Xét công thức $\Phi(e, y) = (y \land e) \lor (\neg y \land \neg e)$. Số mô hình chiếu $\#\exists y.\, \Phi(e, y)$ phải bằng **`2`** (vì cả $e=\text{true}$ lẫn $e=\text{false}$ đều thỏa mãn). Nếu `pickDecisionVar` phân nhánh trên $y$ trước, nhánh $y=\text{true}$ có 1 nghiệm $e$-world (`counts[high] = 1`) và nhánh $y=\text{false}$ có 1 nghiệm $e$-world rời nhau (`counts[low] = 1`). Khi truy vấn chiếu trên $\{e\}$, `max(1, 1)` trả về **`1` thay vì `2`** — sai lệch **50%** và âm thầm phá vỡ bất biến `projectedExposureRatio`.
3. `sampleUniformUnder` (`:703`) và `sampleSymmetricMayWitnessPair` (`:783–805`) tiếp tục gọi `computeCounts(assumed)` và `countModels()` **chưa chiếu**, làm tái phát thiên lệch trọng số do bội số biến nội sinh $Y$. Ngoài ra, phần biên dịch (`:1156–1387`) là DPLL thuần không có CDCL/backjumping, `assignLit` (`:1411`) kiểm tra `conWeights[c][0]` tĩnh sau khi literal đã gán, và `CompilerSession` (`:1065–1066`) gọi `Math.toIntExact` ném ngoại lệ `ArithmeticException` thay vì thoái lui có kiểm soát về `DDNNF_COUNT_BOUNDED` (`I3`).

#### 2. `[P2-2]` & `[P2-3]` PB-CDCL Clausal Weakening & Vách đá 24-bit của Binary PB — `Đột phá 3`
- Trong [`IncrementalCdclReasoner.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/truth/IncrementalCdclReasoner.java) (`:1189–1242`, `1294–1310`), dù đã có lan truyền đơn vị Chai–Kuehlmann (`1162–1184`), khi xung đột xảy ra trên ràng buộc Pseudo-Boolean, `explainPbReason` lập tức **làm yếu (weaken) ràng buộc PB thành một mệnh đề Boolean thông thường** rồi mới chạy 1-UIP. Điều này làm mất sức mạnh chứng minh đa thức của hệ **Cutting-Planes** (`RoundingSat`/`Pueblo`) trên các ràng buộc lực lượng dày (`ExactlyK`/`AtLeastK`), đồng thời Pass 2 (`:1227–1237`) ưu tiên literal sai theo trọng số tĩnh thay vì mức quyết định thấp nhất, làm phình LBD mệnh đề học. Hơn nữa, `ConfigurationReasoner` (`:48–71`) vẫn ủy thác các hàm `enumerate`, `satisfiability`, `witness`, `implies`, `equivalent` về `ExhaustiveConfigurationReasoner.INSTANCE`.
- Trong [`ConditionEvidenceLowering.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/condition/ConditionEvidenceLowering.java) (`:288–291, 323–326, 749–815, 900–982`), `lowerSpelNumericThresholdBinaryWeightedToPb` áp giới hạn cứng `requiredBits > 24` (`span >= 2^24`) và ném `ArithmeticException` (thay vì tạo `CapabilityGapRecord` theo `I3`) — mọi tham số thực tế tính bằng mili-giây hoặc byte như `86_400_000` (1 ngày) đều kích nổ ngoại lệ này. Quan trọng hơn, hàm chính `lower(...)` tại `:291` và `:323–326` vẫn hạ `@ConditionalOnExpression` về `BasicSpel` và đánh dấu `@ConditionalOnBean`/`MissingBean`/`SingleCandidate` là `OPAQUE` (`BEAN_STATE_REQUIRED`); cả `lowerSingleCandidateToPb` lẫn `lowerSpelNumericThresholdBinaryWeightedToPb` đều là hàm tĩnh rời rạc chưa nối vào pipeline `lower(...)` chính.

#### 3. `[P2-4]` Thiếu Đóng bao `ObjectProvider<T>`/`List<T>` & Lớp con trong `ConeOfInfluenceSlicer`
Tại [`ConeOfInfluenceSlicer.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/condition/ConeOfInfluenceSlicer.java) (`:492–498`) và [`BytecodeAutoConfigScanner.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/universal/BytecodeAutoConfigScanner.java) (`:224, 1675`), do bytecode `.class` chỉ lưu `parameterTypeFqns` đã xóa kiểu generic (không giải mã trường JVM generic `Signature` dạng `Lorg/springframework/beans/factory/ObjectProvider<Ljavax/sql/DataSource;>;`), bộ cắt COI chỉ thu thập các cấu hình có `@AutoConfigureBefore`/`@AutoConfigureAfter` (`orderedBefore`). Hệ quả: **mọi `@Bean` trả về kiểu $T$ nằm trong cấu hình không khai báo thứ tự tường minh (hoặc cấu hình `@Configuration` của chính người dùng) bị bỏ sót khỏi lát cắt COI**. Cộng thêm việc API 3 tham số (`:245–250`) truyền `Map.of()` cho `supertypesByType` (làm rớt `HikariDataSource` khi mục tiêu hỏi `@ConditionalOnMissingBean(DataSource.class)`), bất biến "COI over-approximation soundness" trong Định lý 1 bị vi phạm trên Spring Boot thật.

#### 4. `[P2-5]` `SpringProxyTrapDetector` Mù SAT/YAML, Bão FP và Khối `if` Rỗng — `Đột phá 2`
Tại [`SpringProxyTrapDetector.java`](../../analyzer/src/main/java/com/evolution/analysis/spring/universal/SpringProxyTrapDetector.java):
- Hàm `inferProxyModeTruth` (`:501–526`) được gọi bởi `detect(...)` (`:353`) chỉ kiểm tra chuỗi con `sp.contains("proxyTargetClass=false")` trên 4 annotation `@Enable*`, **hoàn toàn không gọi `IncrementalCdclReasoner`**, bỏ qua thuộc tính chuẩn `spring.aop.proxy-target-class` trong `application.yml`/`.properties` (và mặc định `true` của Spring Boot 2/3/4), cũng như bỏ qua `@Profile`/`@Conditional*` bọc trên class `@Enable*`. Nếu có một `@Configuration @Profile("legacy") @EnableTransactionManagement(proxyTargetClass=false)`, bộ phát hiện sẽ phán sai toàn dự án thành `MUST_JDK_PROXY`!
- `concreteClassInjectionSites` (`:328–351`) đếm **mọi** tham chiếu kiểu (kể cả `import`, `instanceof`, `new Foo()`, lời gọi static, test) làm địa điểm tiêm DI → tạo bão FP.
- Dòng `:754–758` chứa một **khối `if` rỗng** khiến self-invocation của các lớp gắn `@Transactional`/`@Async`/`@Cacheable` ở cấp lớp bị bỏ lọt hoàn toàn, còn `:736` ghi đè các phương thức trùng tên khác tham số (`overload`).

#### 5. `[P1-1]` `FailCloseResilienceAnalyzer` Truyền Sai `FAIL_CLOSE` & Nối Chuỗi Giả — `Đột phá 4`
Tại [`FailCloseResilienceAnalyzer.java`](../../analyzer/src/main/java/com/evolution/analysis/polyglot/FailCloseResilienceAnalyzer.java):
- Tại `:1117–1121`, khi một hàm gọi trung gian `caller` không có `MethodErrorSummary`, bộ phân tích trả thẳng kết quả `downstream` thay vì trả `UNKNOWN_OPAQUE` + `CapabilityGapRecord` như ở lá (`:1068–1075`). Nếu `caller` có cơ chế bắt lỗi/fallback qua lambda hoặc pattern chưa trích được summary, hệ thống kết luận sai `FAIL_CLOSE`.
- Tại `:863–929`, `computeTransitiveBlastRadius` nối các hop chỉ bằng tên dịch vụ `(fromService -> toService)` bỏ qua việc khớp đúng endpoint (`outboundId -> inboundId`), ghép `A -> B:/health` với `B:/checkout -> C` thành chuỗi lan truyền giả và nhân bão retry ảo (`:982`).

#### 6. `[P4-1]`, `[P4-2]`, `[P4-3]` Đứt gãy Chuỗi Chứng nhận Sửa lỗi (`ClosedLoopRepairOrchestrator` + `OpenRewriteCompoundRecipes` + `AstRefactoringPurityVerifier`) — `Đột phá 5`
- **Cổng chứng nhận Fail-OPEN (`ClosedLoopRepairOrchestrator.java:378–431`):** Khi thiếu báo cáo (`Optional.empty()`) hoặc độ phủ JaCoCo `0%` (`BehavioralDiffService` trả `UNKNOWN_UNTESTED`), cả 4 cổng đều mặc định trả `true`! Do đó, một bản vá chưa từng được kiểm tra bảo toàn Spring, QMOOD hay AST Purity vẫn nhận `allFourGatesPassed == true` (`:427`). Hơn nữa ở chế độ `APR` (`:255–259`), vòng lặp thoát ngay ở ứng viên `plausible()` đầu tiên mà không kiểm tra `allFourGatesPassed()`.
- **Sửa chuỗi thô giả danh OpenRewrite (`OpenRewriteCompoundRecipes.java:385–768`):** Ngoại trừ thao tác đổi tên call-site (`:548`), `5/6` công thức tái cấu trúc phức hợp cắt ghép mã bằng `src.split("\\R", -1)` và `.replace(collabField + ".", "this.")` (biến `myCollab.f()` thành `mythis.f()` và làm hỏng chuỗi/comment), không truyền mệnh đề `throws`, sửa nhầm overload (`:302, 462, 573`), và sinh `new NewClass()` phá Spring DI trong `EXTRACT_CLASS_GOD_DECOMPOSE` (`:755–758`).
- **Lỗ hổng qua mặt `AstRefactoringPurityVerifier` (`:378–632`):** Dễ dàng qua mặt kiểm tra hollow-stub bằng 2 câu lệnh (`int r = 0; return r;`) hoặc `return 1;`; Gate 2 bỏ kiểm tra annotation cấp lớp (`@Transactional`, `@Scope`, `@Profile`, `@Aspect`), `imports`, `extends`/`implements`, khối `static {}`; và `indexNormalizedMethods` (`:618–632`) gây va chạm chữ ký giữa inner class và outer class.

---

## Chương 2 — Nghiên cứu & Suy luận Chuyên sâu với 19 Công trình SOTA & 4 Mặt trận Mới 2025–2027

### 2.1. Đối soát Hiện trạng Evo vs. 19 Công trình SOTA (`docs/paper/catalog.json`)

Kho tri thức [`docs/paper/catalog.json`](../paper/catalog.json) và [`docs/research/sota-19-paper-deep-synthesis.md`](sota-19-paper-deep-synthesis.md) định vị Evo trên 4 trụ cột. Phân tích đối chiếu sâu cho thấy Evo **vượt đối thủ về kiến trúc hội tụ an toàn (`I1–I6`)**, nhưng **đang thua ở độ kín toán học cục bộ và bằng chứng thực nghiệm mù**:

| Trụ cột | Công trình SOTA Chuẩn mực (DOI / arXiv Xác minh) | Điểm Evo đã hấp thụ (hoặc ngang hàng) | Khoảng trống Chiều sâu khiến Evo Chưa vượt hẳn SOTA |
| :--- | :--- | :--- | :--- |
| **P1 (Microservices & SAR)** | `Schneider-MicroSAR` (EMSE '25, `10.1007/s10664-025-10686-2`); `Micans` (ISSTA '25, `10.1145/3728896`); `RPCShield` (SOSP '26, `10.1145/3830418.3843878`); `SemRef` (ICSE '26, `10.1145/3744916.3773114`); `SSAR` (ICSE '26, `10.1145/3744916.3773263`); `Ripple` (`arXiv:2510.15490v2`) | Tách `strict` vs `dfd-export`; AMQP wildcard & `k`-CFA; nhân quả phản thực tế cục bộ + multi-hop cascade; `Leiden` giảm $1/\deg^-$ + `2×` cyclic; `RuntimeDriftOverlayExtractor` | `EXP-1` vẫn bị nhiễm in-sample trên `17/17` `microSecEnD` (`blind_holdout_split.json:6`), chậm hơn `code2DFD` **`6.7×`** (`48.8 s` vs `7.3 s`); **0/10** repo `Micans` & **0/3** repo `SemRef/SSAR` được chạy thực tế; `[P1-1]` tạo cascade giả và làm sai `FAIL_CLOSE` khi thiếu summary caller; `RuntimeDriftOverlayExtractor` là mã chết chưa nối vào sản phẩm. |
| **P2 (Spring DI, Metadata & PB-d-DNNF)** | `JackEE` (PLDI '20, `10.1145/3385412.3386026`); `Jasmine` (ASE '22, `10.1145/3551349.3556910`); `MeCheck` (FSE '25, `10.1145/3715772`); `Sundermann` (IEEE TSE '26, `arXiv:2505.05976v1`); `SALT` (ICSE '27, `arXiv:2610.41617v1`) | `BytecodeAutoConfigScanner` thụ động (`143 ms` Boot 3.5.14); XML/`getBean()`/`@Aspect`; `MetadataConsistencyRulePack` + `AsmBytecodeIndex` (`0` RegEx FP); `SlicedDdnnfCompiler` (`376.4 ms` trên 542 mục tiêu); `SALT` `Signature(n)` nén `88.80%` | **`[P2-1]`** làm sai kết quả `#∃Y` khi biến $Y$ nằm trên $E$; **`[P2-4]`** đánh rơi producer không có thứ tự của `ObjectProvider<T>`/`List<T>`; **`[P2-5]`** không dùng SAT/YAML trong proxy trap; **`[P2-3]`** sập 24-bit và chưa nối vào `lower(...)`; **0/18** repo OSS Spring Boot & **0/70** repo `MeCheck` được chạy xác minh ngoài đời. |
| **P3 (SKG, GraphRAG & Tacit Knowledge)** | `RepoGraph` (ICLR '25, `arXiv:2410.14684v2`); `CodexGraph` (NAACL '25, `arXiv:2408.03910v3`); `Chinthareddy-DKB` (`arXiv:2601.08773v1`); `RepoProbe` (ASE '26, `10.1145/3832783.3837452`); `PRAXIS` (ICSE '27, `arXiv:2608.19784v2`) | `--mode=syntax-fast` + `InterfaceConsumerExpand` + `k=1` ego-graph; `GraphComposeQuery` + `EVOGBIN2`; `TacitMemoryStore` cách ly (`canonicalLeakage = 0`); `PreEditConfigGate` chống `Edit Bias` | **`--mode=syntax-fast` không short-circuit** (`EvoApp.java:2229–2358`), khiến *Shopizer* chạy **`88.14 s`** thay vì `<10 s` (thua `DKB` `2.81 s` tới `31.4×`); *ThingsBoard* `1.95M` LOC chưa vượt qua kiểm chứng sống; `TacitMemoryStore` **chết hoàn toàn ở startup** (`WorkbenchApiMain` không khởi tạo); **0** câu hỏi LLM thật trên `45Q Chinthareddy` / `RepoProbe` (chỉ có dry-run tổng hợp). |
| **P4 (Verified Refactoring & APR)** | `RefAgent` (ICSE '26, `arXiv:2511.03153v2`); `SWE-Refactor` (`arXiv:2602.03712v1`); `CausalRepair` (ISSTA '26, `10.1145/3832225`) | `JavaMethodSlicer` Dual-Slicing + AST Skeleton; `QmoodQualityModel` (`-2.0%` guard); `ClosedLoopRepairOrchestrator` (`5×3` / `≤12`); `AstRefactoringPurityVerifier` + `6` compound recipes; Multi-JDK `8/11/17/21` Tier-1 Docker (`4/4` PASS) | **`[P4-1]`** fail-open khi thiếu cổng; **`[P4-2]`** sửa bằng chuỗi/cắt dòng thô dễ lỗi biên dịch; **`[P4-3]`** để lọt stub 2 dòng và bỏ qua annotation lớp; **0** ca chạy thật trên `SWE-Refactor` (`1,099`), `RefAgent` (`8` Apache repos), `GitBug-Java` (`199`). |

### 2.2. Bốn Mặt trận SOTA Mới Nổi (2025–2027) Chưa Có trong 19 Paper — Cơ hội Tạo Đột phá Vượt Đối thủ

Tra cứu tài liệu thực tế 2025–2026 chỉ ra 4 chuyển dịch lớn trong cộng đồng SE/PL và công nghiệp giúp Evo bứt phá khỏi nhóm đối thủ cũ nếu bổ sung đúng trọng tâm:

1. **Spring Framework 7 & Spring Boot 4 (`BeanRegistrar` Lập trình + JSpecify `@NullMarked` + AOT):**
   - Kiểm tra trực tiếp bằng `git grep` trên toàn repo xác nhận Evo hiện có **`0` hỗ trợ cho `BeanRegistrar` và JSpecify (`@NullMarked`/`@Nullable`)**.
   - Trong Spring Framework 7 / Boot 4, ngoài `@Configuration`/`@Bean` và XML truyền thống, lập trình viên đăng ký bean động theo cấu hình qua fluent API `BeanRegistrar` (lambda `register(BeanRegistry, Environment)`), đồng thời toàn bộ portfolio Spring chuẩn hóa hợp đồng null-safety bằng **JSpecify** (`@NullMarked`, `@Nullable`, `@NonNull`) gắn với `NullAway`/`Error Prone`.
   - **Đột phá nghiên cứu mới:** Chưa một bài báo SOTA nào (`JackEE` '20, `Jasmine` '22, `MeCheck` '25, `Micans` '25) phân tích được `BeanRegistrar` hay kiểm tra tương thích null-safety JSpecify xuyên qua ranh giới `@Autowired`/`@Bean`/`MAY` DI! Bổ sung hỗ trợ thụ động cho `BeanRegistrar` + JSpecify cross-DI null-safety check vào Pillar 2 sẽ giúp Evo dẫn trước toàn bộ các đối thủ Java/Spring hiện hành ít nhất 1–2 thế hệ.

2. **Chuẩn Đánh giá Tiến hóa Dài hạn & Đa ngôn ngữ Thế hệ Mới (`SWE-EVO` & `Multi-SWE-bench`):**
   - **`SWE-EVO`** (`arXiv:2512.18470`, Thai et al.): Đánh giá agent trên các tác vụ tiến hóa dài hạn đọc từ release notes/yêu cầu cấp cao, trung bình thay đổi **21 tệp** với **874 kiểm thử** mỗi ca — khiến các mô hình mạnh nhất (hệ GPT-5) tụt tỷ lệ thành công xuống chỉ còn **~21–25%**; giới thiệu thước đo tiến độ từng phần `Fix Rate`.
   - **`Multi-SWE-bench`** (`arXiv:2504.02605`, Zan et al., NeurIPS): Phủ 8 ngôn ngữ (**Java**, Python, TS, JS, Go, Rust, C, C++), cho thấy năng lực agent tụt mạnh khi chuyển từ Python sang Java đa tệp.
   - **Suy luận cho Evo:** Đây là "sân nhà" hoàn hảo chứng minh giá trị của `PreEditConfigGate` + `GraphComposeQuery` + `TacitMemoryStore` + `OpenRewrite` LST recipes + `SKG-RTS` trên một tập con Java của `Multi-SWE-bench` / `SWE-EVO` (thay vì chỉ chạy trên `Defects4J` cũ).

3. **Cộng đồng Projected Model Counting (`PMC` / `PWMC` 2025–2026) & `ddnnife` / `p2d`:**
   - Theo các báo cáo mới nhất từ ĐH Ulm và **SAT Model Counting Competition**, biên dịch **Projected d-DNNF** cho mô hình đặc trưng Pseudo-Boolean chuẩn công nghiệp đòi hỏi ép ràng buộc thứ tự phân rã ($E$ ở trên $Y$, hoặc $d$-tree / hypergraph cut-set có phân tầng biến chiếu `P`) và tái sử dụng bộ nhớ đệm thành phần theo lớp. Việc sửa dứt điểm `[P2-1]` và `[P2-2]` (từ clausal weakening lên level-aware PB learning / cutting-planes + certified $E$-before-$Y$ d-DNNF) biến Evo thành đóng góp **OOPSLA / TSE** đạt chuẩn lý thuyết tuyệt đối.

4. **Hội tụ Công nghiệp 2026 (`Sourcegraph SCIP MCP` + `CodeQL SARIF MCP` + `Moderne/OpenRewrite MCP` + `GitHub PR Automation`):**
   - Trong công nghiệp 2026, đội ngũ kỹ sư đang phải ghép thủ công 3–4 máy chủ MCP riêng rẽ: Sourcegraph (SCIP điều hướng), CodeQL (SARIF bảo mật), Moderne/OpenRewrite (biến đổi LST hàng loạt) và GitHub PR actions.
   - **Hào chiến lược (Product Moat) của Evo:** Evo là nền tảng mã nguồn mở duy nhất hợp nhất cả 4 năng lực đó trong **một container an toàn không build trên máy chủ (`I1`)**, cộng thêm hai thứ mà cả Sourcegraph, CodeQL lẫn Moderne đều không có: **(1) Spring Conditional SAT & Proxy/Cascade Analysis** và **(2) Multi-JDK Isolated Repair Certification (`8/11/17/21`)**. Tuy nhiên, lợi thế này hiện bị khóa chết vì chưa nối ra bề mặt sản phẩm (Chương 4).

---

## Chương 3 — Kiểm toán Hiệu năng, Thực nghiệm, Tính hợp lệ & Bản thảo FSE 2027 Tool Demo (Track B2)

### 3.1. Nguyên nhân Gốc của Điểm nghẽn Hiệu năng (*Shopizer* `88.14 s` & `microSecEnD` `48.83 s`)

1. **Lỗi không Short-Circuit ở `--mode=syntax-fast` (`EvoApp.java:2229–2358`):**
   - `StaticPolyglotScan.buildSyntaxFastGraph` (`backend/.../StaticPolyglotScan.java:207–259`) đã xây dựng luồng chỉ mục Tree-sitter 2 lượt nhanh, **nhưng chỉ được gọi trong bài test tích hợp** (`SyntaxFastAndEgoGraphIntegrationTest.java:31, 108`).
   - Trên CLI thực tế (`cli/.../EvoApp.java:2229–2358`), khi truyền `--mode=syntax-fast`, chương trình khởi chạy `PolyglotScan(..., effectiveSyntaxFast=true)` (`:2245–2251`), **nhưng ngay sau đó (`:2257–2357`) vẫn chạy trọn vẹn pipeline nặng**: `LocalAnalysisRunner.acquireCachedPlatform` (JDK symbols), `MavenScan.models`, `GradleScan`, `MavenScan.inputs` (tải/quét `.m2` & JAR classpath), và toàn bộ `UniversalArchitecturePipeline.runWithEvidence` dùng `JavaParserFrontend.PROVIDER` + Spring enrichment + SQLite!
   - Cờ `analysis.profile = SYNTAX_FAST` mà `EvoApp.java:2327–2330` truyền vào `policy` là **cờ chết**: `UniversalArchitecturePipeline.java` (`3,952` LOC) có **`0` lần xuất hiện** `SYNTAX_FAST`, `syntaxFast`, `FAST_ARCHITECTURE` hay `analysis.profile`.
   - Tệ hơn nữa, sản phẩm chính Online Web App (`LocalAnalysisRunner.java`, `2,230` LOC) có **`0` tham chiếu** tới `syntaxFast`/`SYNTAX_FAST`. Vì vậy *Shopizer* thực chất đang phải **parse kép (Tree-sitter + JavaParser + Maven)**, giải thích trọn vẹn con số `88.14 s` so với mục tiêu `< 15 s` (và `Chinthareddy-DKB` `2.81 s`).

2. **Thoái hóa `2.50×` Cold trên `17/17` `microSecEnD` (`48.83 s` vs `code2DFD` `7.3 s`):**
   - Theo [`Phase5-Statistical-Evaluation-And-Campaign-Ledger.md`](Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) (`:14–15`), trung vị Cold của `microSecEnD` trên Batch 11 là **`48,825 ms` (IQR `72,274.5 ms`)** cho `strict` và **`47,759 ms` (IQR `75,021.5 ms`)** cho `dfd-export` — chậm gấp `6.7×` so với `code2DFD` (`7.3 s`) và chậm hơn `2.50×` so với chính Evo ở Batch 10 (`19.51 s`).
   - Nguyên nhân: mỗi job nhỏ của `microSecEnD` đều phải khởi chạy lại quy trình nặng trong `LocalAnalysisRunner.java:791–811, 1364` (platform symbols + full `MavenScan` + `JavaParserFrontend` + Spring + `PolyglotScan` + FTS5) bên trong Docker trên Windows Docker Desktop (WSL2 `overlayfs` gây nhiễu tail `IQR 72–75 s > median`).

### 3.2. Khoảng trống Thực nghiệm (Closed-Denominator Audit)

Kiểm toán toàn bộ thư mục `benchmarks/e0-publication-suite/` và [`Phase5-Statistical-Evaluation-And-Campaign-Ledger.md`](Phase5-Statistical-Evaluation-And-Campaign-Ledger.md) cho thấy hiện có **`0/7` chiến dịch (`EXP-1..7`)** và **`3/10` phép loại trừ (`AB-01, 05, 10`)** mới chỉ có dữ liệu cục bộ/một phần:

- **Ô nhiễm In-Sample (`blind_holdout_split.json:5–8`):** Cờ `"microsecend_17_in_sample_dev_contaminated": true` xác nhận `17/17` app `microSecEnD` đã bị xem chẩn đoán trong Batch 10–11; tập mù tuyệt đối (`0/4` `zero_touch_blind_candidates`: `train-ticket`, `robot-shop`, `sock-shop`, `eShop`; `0/10` `micans_10_blind_holdout`; `0/2` `deathstarbench_holdout`) **chưa từng được chạy**.
- **Lỗ hổng Dữ liệu Thật ở `EXP-5..7`:**
  - `run_comprehension_checklist_benchmark.py` (`1,474` LOC) mới chạy ở chế độ **`DRY_RUN_SYNTHETIC`** (`_synthetic_judge_json`, `:1122–1287`) — **`0` lượt gọi LLM thật** trên 45 câu `Chinthareddy` hoặc `RepoProbe`.
  - `run_spring_differential_oracle.py` (`1,555` LOC) mới xác minh oracle cục bộ (`23` kịch bản / `309` thế giới Boot JAR) — **`0/18` repo OSS** trong `spring_sat_20_oss` (lưu ý `corpus_manifest.json` chỉ có `18` mục dù tên khóa là `_20_oss`) và **`0/70` repo `MeCheck`** đã chạy.
  - `EXP-7` (`SWE-Refactor` 1,099 ca, `RefAgent` 8 Apache, `GitBug-Java` 199 ca) mới có kiểm chứng ma trận Multi-JDK `4/4` trên fixture cục bộ, **`0` ca chạy trên bộ công khai**.
- **Đo trên Windows WSL2 `n=1` thay vì Linux vật lý `n ≥ 5`:** Tất cả các số thời gian hiện tại (Shopizer `88.14 s`, PetClinic `7.50 s`, Multi-JDK `21.41–25.62 s`, `microSecEnD` `48.83 s`) đều chưa chạy lặp `n ≥ 5` trên **Ubuntu 24.04 LTS bare-metal** chuẩn `T4`.
- **Trôi tài liệu (`Doc Drift`):** [`sota-19-paper-deep-synthesis.md`](sota-19-paper-deep-synthesis.md) (`:374–457`) vẫn phản ánh trạng thái cũ trước Phase 0–4 (`21` MCP tools / `6` resources, `B1–B6` mở), xung đột với [`current-state.md`](../current-state.md).

### 3.3. Kiểm toán Bản thảo FSE 2027 Tool Demo (`M1`, Hạn nộp `26/01/2027`)

Đối chiếu tiêu chí chính thức của **FSE Tool Demonstrations Track** (`4` trang nội dung + `1` trang tài liệu tham khảo, quy trình **Single-Blind**, đánh giá theo 5 trục *Technical Soundness, Originality, Relevance, Presentation Quality, Usability*, **bắt buộc** có *Walkthrough Appendix* và *link Video Screencast*) với gói hiện tại trong `docs/fse-2027-tool-demo/`:

1. **Bản thảo quá mỏng ([`paper/main.tex`](../fse-2027-tool-demo/paper/main.tex), `100` dòng):** Chỉ có ~750 từ + 2 bảng (~1.5 trang khi biên dịch PDF, lãng phí `2.5` trang trống quý giá); mục *4-Minute Live Demonstration Plan* (`:92–93`) vỏn vẹn 2 dòng! Hội đồng thường đánh trượt ngay bài Demo chỉ dài 1.5 trang vì thiếu chiều sâu trình bày.
2. **Không có bất kỳ Hình ảnh, Sơ đồ Kiến trúc hay Ảnh chụp UI nào (`0` `\includegraphics` / TikZ):** Người chấm FSE Tool Demo cần *nhìn thấy công cụ chạy thực tế*: sơ đồ pipeline an toàn `I1–I6`, ảnh chụp đồ thị Cytoscape, bảng kiểm tra `MUST`/`MAY`/`NEVER` + `exposureRatio`, giao diện `SKG-RTS Repair Studio`, và ảnh phiên kết nối MCP trong IDE.
3. **Thiếu Ví dụ Dẫn nhập (Motivating Running Example):** Chưa có ví dụ mã nguồn Spring thực tế (ví dụ 1 lỗi `@ConditionalOnMissingBean` hoặc CGLIB self-invocation bypass → witness từ SAT → diff sửa lỗi qua OpenRewrite + Multi-JDK container bị từ chối stub rỗng rồi chứng nhận 3 lớp).
4. **Thiếu Bảng So sánh Công cụ & Bằng chứng Thực hành (Practitioner Evidence):** Mục 6 (`:95–96`) chỉ viết 1 đoạn từ chối trùng lặp; chưa có bảng đối chiếu tính năng trực diện giữa Evo Workbench với `code2DFD`, `Jasmine`, `MeCheck`, `OpenRewrite CLI`, `Sourcegraph/SCIP`, `RepoGraph`, cũng như chưa có đánh giá khả năng sử dụng (usability case study).
5. **Danh mục Tham khảo Mỏng ([`references.bib`](../fse-2027-tool-demo/paper/references.bib), `9` mục):** Thiếu trích dẫn cho đặc tả `MCP 2025-11-25`, `SCIP`, `OpenRewrite`, `Tree-sitter`, `JavaParser`, `Cytoscape`, `CodeQL`/`SonarQube`, và cần cập nhật DOI chính thức cho các bài 2026 (`sundermann2026pbddnnf`, `refagent2026`, `swerefactor2026`) nếu đã phát hành bản chính thức.
6. **Kịch bản Kiểm thử Demo Quá Nông ([`verify-demo.py`](../fse-2027-tool-demo/verify-demo.py), `170` dòng):** Chỉ kiểm tra `/api/v1/health`, `/api/v1`, `403 FORBIDDEN_ORIGIN`, `initialize`, `tools/list`, `resources/list`, `resources/read evo://schema` — **chưa từng chạy thử bất kỳ bước nào trong 5 bước demo** (không tạo analysis job, không bật/tắt `strict` vs `dfd-export`, không gọi tool MCP `spring_truth_regions`, không chạy 1 ca Repair Studio). Thiếu *Walkthrough Appendix* và *Video Screencast URL*.

---

## Chương 4 — Kiểm toán Track A (Sản phẩm Thực tế): "Hố ngăn Kết nối Cuối cùng" & Rào cản Giá trị Sử dụng Hằng ngày

Phát hiện chấn động nhất cho **Track A** là **sự đứt gãy nặng giữa lõi backend và bề mặt người dùng ("Research-to-Product Last-Mile Chasm")**: Evo đã bỏ hàng chục nghìn dòng code xây dựng các động cơ SOTA đỉnh cao, nhưng **phần lớn chúng đang nằm chết hoặc ẩn kín phía sau CLI/Unit Test**, chưa hề phục vụ người dùng Web Workbench hay AI Agent qua MCP!

### 4.1. Ma trận Kiểm toán Kết nối Đầu-Cuối 10 Năng lực SOTA (`CONFIRMED`)

| # | Năng lực Khoa học (Đột phá 1–5 & Phase 1–4) | Khởi tạo ở `WorkbenchApiMain` | REST API (`ArchitectureQueryApi` / `GitHubHttpApi`) | MCP (`McpToolDispatcher`) | Web UI (`backend/src/main/resources/web/`) | Trạng thái Thực tế |
|---:|---|---|---|---|---|---|
| 1 | **Projected `#SAT` Exposure Ratio** (`Đột phá 1`) | Không | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **NỘI BỘ** — Người dùng không thấy % cấu hình bị ảnh hưởng |
| 2 | **Variability-Aware Proxy Trap** (`Đột phá 2`) | Không | **CHƯA NỐI** | **CHƯA NỐI** | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** — Không có màn hình kiểm tra self-invocation/CGLIB |
| 3 | **2-Sided SpEL PB** (`Đột phá 3`) | Không | **CHƯA NỐI** | **CHƯA NỐI** | **SAI LỆCH (`web/model.js:95`)**: vẫn báo `"uses dynamic SpEL..."` không hỗ trợ | **CHƯA NỐI & THÔNG BÁO LỖI THỜI** |
| 4 | **Transitive Fail-Close Cascade Blast Radius** (`Đột phá 4`) | Một phần | Một phần (`architecture-insights`, PR `blastRadius`) | Một phần (`architecture_insights`, `vertical_trace`, `policy_findings`) | **CHƯA NỐI** mô phỏng lan truyền (`web/` `0` hits `fail-close`/`cascade`) | **MỘT PHẦN** — Thiếu mô phỏng bão retry đa hop trên Cytoscape |
| 5 | **Hybrid OpenRewrite + Dual-Gate AST Purity** (`Đột phá 5`) | Helper tĩnh | **CHƯA NỐI** vào JSON trả về của Repair Jobs | **CHƯA NỐI** (`repair_options` chỉ trả recipe cơ bản) | **CHƯA NỐI** (`repair-studio.js` `0` hits `openrewrite`/`astPurity`) | **NỘI BỘ** — Repair Studio giấu mất kết quả AST Purity |
| 6 | **QMOOD Understandability (`≥ -2.0%`) & SCC Guard** (`WP4.2`) | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **MÃ CHẾT TRONG SẢN PHẨM SỐNG** |
| 7 | **`TacitMemoryStore` (`72 KB`, `WP3.3`)** | **CHẾT KHI KHỞI ĐỘNG** (`WorkbenchApiMain` không gọi `withTacitMemoryStore`) | Chỉ có factory tùy chọn (`ArchitectureQueryApi:672-676`) | Phụ thuộc inject từ ngoài (nên null lúc chạy live) | **CHƯA NỐI** (`0` hits — không xem/sửa/xóa được tacit memory) | **KHÔNG HOẠT ĐỘNG TRONG `evo-workbench.jar --online`** |
| 8 | **`GraphComposeQuery` (`WP3.2`)** | Đã nối | **ĐÃ NỐI** (`ArchitectureQueryApi:2548-2563`) | **ĐÃ NỐI** (`McpToolDispatcher:492` + `evo://schema`) | **CHƯA NỐI** (chỉ có chữ tĩnh trong `mcp-scip-hub.js:37,47`) | **API + MCP XONG; THIẾU UI TRUY VẤN** |
| 9 | **`RuntimeDriftOverlayExtractor` (`41 KB`, `WP1.3`)** | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (chưa đăng ký cả trong `AdvisoryOverlayService`) | **CHƯA NỐI** (`0` hits) | **CHƯA NỐI** (`0` hits) | **100% MÃ TỐI (DARK CODE)** |
| 10 | **`MetadataConsistencyRulePack` & `PreEditConfigGate` (`61 KB`)** | Chưa nối độc lập | **CHƯA NỐI** thành endpoint riêng / công tắc pack | **CHƯA NỐI** (thiếu tool `pre_edit_config_gate`) | **CHƯA NỐI** (`0` hits `preEdit`/`configGate`/`metadataConsistency`) | **NỘI BỘ** — Agent/Dev không gọi được trước khi sửa mã |

### 4.2. Các Rào cản Sản phẩm Ngăn Evo Thành Công cụ Dùng Hằng ngày (`Daily-Driver Blockers`)

1. **Khối Web Frontend Đơn khối `2.08 MB` & Trải nghiệm Phân mảnh:**
   - `backend/src/main/resources/web/` gồm 54 tệp với tổng **`1.23 MB` (23 tệp JS)** + **`473 KB` (18 tệp CSS)** + `373 KB` Cytoscape (`app.js` riêng đã **`277 KB`**, `styles.css` **`226 KB`**, `repair-studio.js` **`90 KB`**), không bundler/minifier.
   - Tiến hóa kiến trúc (`evolution.html`) và cầu nối liên dịch vụ (`bridges.html`) bị tách thành trang HTML riêng; `evolution.html:47-56` **ép người dùng dán tay chuỗi `sha256:...` của `baseline-id` và `target-id`** thay vì chọn từ danh sách lịch sử chạy!
   - **Không có Biểu đồ Xu hướng Đa Snapshot (Longitudinal Trends):** Không thể theo dõi đường cong `Score v2`, số chu trình SCC, độ gắn kết hay `CapabilityGap` qua nhiều commit/PR theo thời gian.

2. **MCP `2025-11-25` Còn Thiếu Các Khả năng Tác tử Hiện đại & Lệch Tài liệu:**
   - Tài liệu [`docs/mcp-quickstart.md`](../mcp-quickstart.md) (`:5, 145, 175, 205`) và UI (`community-advisory.js:935,1055,1060`; `mcp-scip-hub.js:798`) vẫn ghi **`21 tools / 6 resources`** dù máy chủ đã phục vụ **`23 tools / 7 resources`**.
   - `McpToolDispatcher.java:518, 576–601` mới hỗ trợ `tools` và `resources` tĩnh: **thiếu `prompts/list` & `prompts/get`** (luồng mẫu cho agent), **thiếu `GET /mcp` SSE & `resources/subscribe`** (`ArchitectureHttpServer.java:312` từ chối mọi non-POST trừ `DELETE`) nên agent không được báo khi repo phân tích xong, **thiếu OAuth 2.1 (`/.well-known/oauth-protected-resource`)** để kết nối máy khách MCP từ xa (như Claude Web/Desktop connectors), và thiếu công cụ chủ động an toàn như `pre_edit_config_gate`.

3. **Tắc nghẽn Vận hành Nhóm, Bảo mật Container & CI/CD Giả-Tự-Động:**
   - **Nghẽn SSE (`ArchitectureHttpServer.java:19–20, 95–96`):** `MAX_SSE_CLIENTS = 8`, `MAX_CHAT_SSE_CLIENTS = 4` — chỉ cần 1 nhóm 10 kỹ sư mở trình duyệt cùng lúc là hệ thống cạn kênh đẩy sự kiện.
   - **Khóa SQLite đơn luồng & Phân quyền Thô (`UserAccountStore.java:15, 22–29, 209, 218`):** Mọi truy vấn tài khoản dùng `synchronized` trên một tệp `accounts.db`; chỉ có 2 vai trò `ADMIN` và `MEMBER` (thiếu `VIEWER`, phân quyền theo dự án/nhóm, và OIDC/SAML SSO).
   - **Mặc định phơi cổng mạng không xác thực ([`docker-compose.yml`](../../docker-compose.yml)`:10,13,19`):** Mở `0.0.0.0:8080` với `EVO_MULTI_USER: "false"` — rủi ro lộ mã nguồn và tài nguyên khi triển khai trên server nội bộ.
   - **Webhook GitHub chỉ ghi log thụ động (`GitHubWebhookHandler.java:154–226`):** Đã xác minh HMAC (`:139`) và phân tích lệnh `/evo analyze|score|help` (`:154`), **nhưng chỉ lưu `DeliveryRecord`, hoàn toàn không tự kích hoạt job phân tích hay đăng bình luận lên Pull Request!**
   - **Kịch bản CI dán tay dài 160 dòng & Tham chiếu Ảnh Cục bộ ([`docs/ci-integration.md`](../ci-integration.md)`:45–254`):** Bắt người dùng copy 160 dòng `curl`/`jq`, trỏ tới `image: evo-workbench-online:latest` (chỉ có trên máy cục bộ, không tồn tại trên GHCR/DockerHub), không có GitHub Action đóng gói (`uses: evo/architecture-gate@v1`), và **chưa xuất chuẩn SARIF 2.1.0** để hiển thị cảnh báo trực tiếp lên tab *GitHub Code Scanning / Security* hay dòng code trên PR.

---

## Chương 5 — Đề xuất "Lần Nâng cấp Triệt để Cuối cùng": Kế hoạch 6 Đợt (`Wave 1–Wave 6`, `U1.1–U6.2`)

Để đây thực sự là **lần nâng cấp triệt để cuối cùng** giải quyết dứt điểm cả hai trục: **(1) Vượt qua hội đồng phản biện khắt khe nhất tại CORE A\* (FSE/OOPSLA/ICSE/EMSE)** và **(2) Đạt giá trị sử dụng thực tế cao cho kỹ sư & doanh nghiệp**, toàn bộ nâng cấp được tổ chức thành **6 Đợt (`Wave 1–Wave 6`)** theo thứ tự ưu tiên nhân quả nghiêm ngặt.

### Wave 1 (`U1.1–U1.6`, P0) — Khóa Chặt Tính Vững Toán học (Đóng Sạch 10 Lỗi Red-Team)

| Gói | Mục tiêu Kỹ thuật & Thuật toán Bắt buộc | Tệp Đích (`src/main/`) | Tiêu chuẩn Nghiệm thu (`Exit Gate`) |
|---|---|---|---|
| **`U1.1`** | **Projected d-DNNF Đạt chuẩn Toán học (`[P2-1]`):** (a) Bắt buộc phân hoạch biến biên dịch dạng **E-trước-Y** (chỉ cho phép chọn $Y$ khi tập biến $E$ trong thành phần hiện tại đã phân nhánh/triệt tiêu xong); hoặc bổ sung hàm kiểm chứng thứ tự `assertOrderedProjection(exogenousMask)` ném `CapabilityGapRecord("DDNNF_PROJECTION_UNORDERED")` và thoái lui về biên dịch lại lát cắt theo `exogenousMask` tường minh thay vì cho kết quả sai. (b) Chuyển `sampleUniformUnder` và `sampleSymmetricMayWitnessPair` sang dùng **trọng số đã chiếu** (`computeProjectedCounts`). (c) Thay `Math.toIntExact` bằng `BigInteger`/fail-closed `DDNNF_COUNT_BOUNDED`; dùng dynamic slack trên literal chưa gán trong `assignLit`. | `SlicedDdnnfCompiler.java` | `100%` khớp brute-force `#∃Y. Φ(E,Y)` trên `1,000` công thức ngẫu nhiên có $(y \land e) \lor (\neg y \land \neg e)$ & mixed order; `0` lỗi `ArithmeticException` |
| **`U1.2`** | **Đóng bao Đầy đủ `ObjectProvider<T>`/`List<T>` & Kiểu con trong COI (`[P2-4]`):** (a) Mở rộng `BytecodeAutoConfigScanner` đọc trường JVM `Signature` của tham số phương thức `@Bean` (ASM `MethodVisitor.visitMethod` nhận tham số `signature`), trích xuất kiểu phần tử thực `T` bên trong `ObjectProvider<T>`, `ObjectFactory<T>`, `List<T>`, `Collection<T>`, `Set<T>`, `Map<K,T>`, `Optional<T>`, `Stream<T>`. (b) Trong `ConeOfInfluenceSlicer`, khi gặp kiểu container/provider của `T`, kéo **tất cả** producer của `T` và các kiểu con của `T` (kể cả không có `@AutoConfigureBefore/After`); luôn tự động dựng `supertypesByType` trong API 3 tham số; giải producer mang annotation mục tiêu cho `@ConditionalOnBean(annotation=...)`. | `BytecodeAutoConfigScanner.java`, `ConeOfInfluenceSlicer.java` | Bắt được `100%` producer không thứ tự của `ObjectProvider<T>` & `HikariDataSource -> DataSource` trên Boot `3.5.14`; `0` False-MUST/False-NEVER trên `ApplicationContextRunner` |
| **`U1.3`** | **Nối SAT + `application.yml` + Lọc DI Chính xác cho Proxy Trap (`[P2-5]`):** (a) Đưa `IncrementalCdclReasoner` + dữ liệu `ConfigDataIngestion` (`spring.aop.proxy-target-class` + mặc định Boot `true`) + `@Profile`/`@Conditional*` trên `@Enable*` vào `inferProxyModeTruth`. (b) Chỉ tính `concreteClassInjectionSites` khi vị trí tham chiếu thực sự là trường `@Autowired`/`@Inject`/`@Resource`, tham số constructor/setter/@Bean DI của lớp Spring bean (loại bỏ `import`, `new Foo()`, static call, test). (c) Vá **khối `if` rỗng** tại `:754–758` để bắt self-invocation từ annotation cấp lớp; lập chỉ mục phương thức theo chữ ký đầy đủ (tránh đè overload); mô hình hóa `AdviceMode.ASPECTJ` & `AopContext.currentProxy()`. | `SpringProxyTrapDetector.java` | `0` FP từ `import`/`new Foo()`/test; bắt `100%` class-level `@Transactional` self-invocation; phân biệt chính xác `MAY_BOTH_MODES` khi `@Profile` bật/tắt `proxyTargetClass` |
| **`U1.4`** | **Khép kín Binary PB & Nâng cấp Cutting-Planes (`[P2-2]`, `[P2-3]`):** (a) Nối trực tiếp `@ConditionalOnSingleCandidate`, `@ConditionalOnBean`/`MissingBean` (khi đồ thị bean đầy đủ) và 2-sided SpEL PB vào `ConditionEvidenceLowering.lower(...)` (không để cô lập ở hàm static ngoài). (b) Nâng giới hạn `> 24` bit lên xử lý theo `BigInteger`/cân bằng hoặc fail-closed trả `CapabilityGapRecord("SPEL_NUMERIC_RANGE_EXCEEDED")` (`I3`), mở rộng parser cho ngoặc `(a+b)*2`, hệ số 0, và `Duration`. (c) Cải tiến `explainPbReason` trong `IncrementalCdclReasoner` ưu tiên literal theo decision level thấp nhất + bổ sung bước PB-resolution/cutting-planes cho cardinality conflicts; nối các hàm `ConfigurationReasoner` qua CDCL thay vì `ExhaustiveConfigurationReasoner`. | `ConditionEvidenceLowering.java`, `IncrementalCdclReasoner.java` | Timeout SpEL `86_400_000` ms không crash (`I3`); `@ConditionalOnExpression` số học chạy xuyên suốt `SourceToSpringPlan`; giảm `>=30%` số xung đột trên Pigeonhole/Cardinality PB |
| **`U1.5`** | **Fail-Closed & Endpoint-Exact Transitive Cascade (`[P1-1]`, `[P1-2]`):** (a) Tại `FailCloseResilienceAnalyzer:1117–1121`, khi `callerSummaryOpt.isEmpty()`, trả về **`UNKNOWN_OPAQUE`** kèm `CapabilityGapRecord("MISSING_CALLER_ERROR_SUMMARY")` (không truyền lọt `downstream` thành `FAIL_CLOSE`). (b) Sửa `SummaryLookup.findForCall` phải kiểm tra khớp `target`. (c) Trong `computeTransitiveBlastRadius`, chỉ nối `hop_k -> hop_{k+1}` khi `hop_k` đích khớp với **inbound endpoint** thực tế gọi ra `hop_{k+1}` (qua `MethodCall`/controller handler graph của dịch vụ đích), không nối chéo `/health` sang `/checkout`, và tách riêng đường `GUARANTEED_FAIL_CLOSE` với `MIXED_PATHS_POSSIBLE`. (d) Hỗ trợ `go.mod replace (...)` nhiều dòng và đối sánh tên AMQP exchange/routing-key/queue chính xác hơn trong `DeclarativeTopologyProjection` & `PolyglotScopeGraphResolver`. | `FailCloseResilienceAnalyzer.java`, `DeclarativeTopologyProjection.java`, `PolyglotScopeGraphResolver.java` | `0` ca `FAIL_CLOSE` giả khi caller nuốt ngoại lệ mà thiếu summary; `0` chuỗi cascade giả qua endpoint không liên kết |
| **`U1.6`** | **Khóa Cổng Fail-CLOSED & Nâng Cấp OpenRewrite LST Thực thụ (`[P4-1]`, `[P4-2]`, `[P4-3]`):** (a) Trong `ClosedLoopRepairOrchestrator`, chuyển cả 4 cổng (`SpringPreservation`, `BehavioralDiff` từ chối `UNKNOWN_UNTESTED` trừ khi bật cờ `allowUntestedOverride` ghi rõ trạng thái `PROVISIONAL_UNTESTED`, `QMOOD`, `AstPurity`) sang **Fail-CLOSED** (`Optional.empty()` = `false`); trong chế độ `APR`, chỉ thoát sớm khi `outcome.plausible() && eval.allFourGatesPassed()`; thay `HashSet` bằng Myers diff line count. (b) Thay cắt dòng/string `.replace(...)` trong `OpenRewriteCompoundRecipes` bằng biến đổi AST/LST thực sự (`JavaParser` AST node + `rewrite-java:8.87.7` LST recipes) kèm truyền `throws`, phân giải overload theo arity/type, kiểm tra phụ thuộc trường lớp gốc trước `MoveMethod`, và sinh constructor DI thay vì `new NewClass()`. (c) Trong `AstRefactoringPurityVerifier`, nâng phát hiện hollow-stub bằng phân tích **tính trơ ngữ nghĩa** (body chỉ gán hằng/trả về hằng, không đọc tham số/trường, không tác dụng phụ); mở rộng Gate 2 so sánh annotation lớp (`@Transactional`, `@Scope`, `@Profile`, `@Aspect`), `imports`, `extends`/`implements`, `static {}`; khóa phương thức theo `(enclosingTypeFqn + "#" + signature)` chống va chạm inner class. | `ClosedLoopRepairOrchestrator.java`, `OpenRewriteCompoundRecipes.java`, `AstRefactoringPurityVerifier.java` | `0` bản vá thiếu cổng được chứng nhận `allFourGatesPassed`; stub 2 dòng bị chặn `100%`; biến đổi `@Transactional` ngoài scope bị chặn `100%`; `0` hỏng code do `.replace` chuỗi |

---

### Wave 2 (`U2.1–U2.3`, P0) — Bứt phá Tốc độ & Quy mô Thực tế (*Shopizer* `<10 s`, *ThingsBoard* `<30 s`, *microSecEnD* `<12 s`)

1. **`U2.1` — Short-Circuit Thực sự cho `--mode=syntax-fast` trên Cả CLI lẫn Online Web App:**
   - Sửa `EvoApp.java:2229–2358`: khi `--mode=syntax-fast`, gọi trực tiếp `StaticPolyglotScan.buildSyntaxFastGraph` + `ConfigDataIngestion` nhẹ + xuất `EVOGBIN2` / SQLite projection, **bỏ qua hoàn toàn** `acquireCachedPlatform`, `MavenScan.models/inputs`, `GradleScan`, và `JavaParserFrontend`/`UniversalArchitecturePipeline`.
   - Phơi bày tùy chọn `analysisProfile: "syntax-fast" | "full-semantic"` vào `LocalAnalysisRunner.java` (`REST POST /api/v1/analysis/jobs`) và nút chọn nhanh ngay trên UI tạo Job.
   - *Mục tiêu định lượng (`HYPOTHESIS`):* *Shopizer* (`115K` LOC) hạ từ **`88.14 s` → `< 8–10 s`** (tiệm cận `Chinthareddy-DKB` `2.81 s` với đầy đủ tính năng query đồ thị); *ThingsBoard* (`1.95M` LOC, `13,920` tệp) chạy hoàn chỉnh trong `-Xmx6g` dưới **`< 30 s`** (`syntax-fast`) và **`< 600 s`** (`full-semantic` nhờ 2-pass ABI streaming `WP3.5`).
2. **`U2.2` — Khử Thoái hóa `2.50×` trên `17/17` `microSecEnD` (`48.83 s → < 12–15 s`):**
   - Đo profile từng giai đoạn trong `LocalAnalysisRunner` trên Ubuntu Linux cho thấy điểm nghẽn nằm ở việc quét lặp thư viện JDK/Maven/FTS5 trên mỗi microservice nhỏ.
   - Giải pháp: chia sẻ chỉ mục platform JDK bất biến (pre-warmed immutable JDK index), tối ưu batch transaction SQLite WAL, và tách chế độ `topology-fast` / `full-semantic` có kiểm soát rõ ràng.
3. **`U2.3` — Nhận diện Stub Ảo cho Mã Sinh APT (`Lombok` / `MapStruct` / `Protobuf` / `OpenAPI`) ở `--build=off`:**
   - Giải quyết **Problem 3** trong [`comprehensive-repository-coverage-problems.md`](../architecture/comprehensive-repository-coverage-problems.md): tạo `PassiveGeneratedStubSynthesizer` trong `analyzer-javaparser` suy luận thụ động getter/setter/builder/constructor từ `@Data`, `@Value`, `@Builder`, `@RequiredArgsConstructor`, `@Slf4j` (`Lombok`), mapper method của `@Mapper` (`MapStruct`), và message/service stub từ `.proto` / `openapi.yaml` với nhãn `TrustTier.SYNTHETIC_GENERATED_PASSIVE`. Giúp xóa hàng nghìn `PARTIAL` capability gaps giả trên các dự án doanh nghiệp thật mà vẫn giữ nguyên `0` thực thi host (`I1`).

---

### Wave 3 (`U3.1–U3.2`, P0) — Đóng kín "Last-Mile Chasm": Đưa 100% Động cơ Khoa học Lên Sản phẩm Live

1. **`U3.1` — Nối Dây Đầy đủ trong `WorkbenchApiMain`, REST API & MCP:**
   - Khởi tạo và lưu trữ bền vững **`TacitMemoryStore`** trong `WorkbenchApiMain.java` (lưu tại `${EVO_STATE_DIR}/tacit-memory.db`), truyền vào `ArchitectureQueryApi.withTacitMemoryStore(...)` và `McpToolDispatcher`.
   - Đăng ký **`RuntimeDriftOverlayExtractor`** vào `AdvisoryOverlayService.java`, thêm endpoint `POST /api/v1/projects/{id}/runtime-drift` nhận OpenTelemetry Service Map JSON / Actuator / Prometheus / `Ripple` CSV và trả diff `SHADOW_RUNTIME_DEPENDENCY` / `UNEXERCISED_STATIC_PATH` (cách ly hoàn toàn theo `I4`).
   - Phơi bày qua REST & MCP:
     - `exposureRatio` (Projected `#SAT`), witness SAT tối thiểu, và kết quả `2-sided SpEL PB` trong `spring-summary` & `spring_truth_regions`.
     - `SpringProxyTrapDetector` witnesses (`MUST_CGLIB`/`MUST_JDK_PROXY`/`MAY_BOTH_MODES` + self-invocation paths) qua REST & MCP tool mới `spring_proxy_traps`.
     - `FailCloseResilienceAnalyzer` multi-hop cascade chains & retry storm amplification qua REST & MCP tool mới `fail_close_cascade`.
     - `PreEditConfigGate` (`CONFIG_ONLY_RESOLUTION`) qua REST & MCP tool mới `pre_edit_config_gate`.
     - `QmoodQualityModel` delta, `AstRefactoringPurityVerifier` dual-gate report, và `OpenRewrite` recipe provenance trong JSON của `RepairVerificationJobs`.
   - Sửa sạch lỗi thông báo cũ tại `web/model.js:95` (`UNSUPPORTED_PREDICATE` cho SpEL) và đồng bộ số lượng `23/7` (sẽ lên `27/8` ở Wave 4) trên [`mcp-quickstart.md`](../mcp-quickstart.md), `community-advisory.js`, `mcp-scip-hub.js`.

2. **`U3.2` — 5 Nâng cấp Giao diện Web Workbench Giá trị Thực tế Cao (`backend/src/main/resources/web/`):**
   - **#1 Spring Conditional Exposure Heatmap & Proxy Trap Inspector:** Hiển thị trực tiếp thanh phần trăm `exposureRatio` (`MAY 75.0% — 12/16 valid worlds`), cây witness cấu hình gây lỗi, và thẻ cảnh báo `Self-Invocation Bypass` / `JDK Proxy Type Trap` kèm liên kết dòng mã nguồn.
   - **#2 Mô phỏng Chuỗi Sụp đổ Fail-Close & Bão Retry trên Cytoscape:** Cho phép nhấp chọn một dịch vụ/endpoint nguồn → tô sáng đường lan truyền đa hop (`depth=3`, `9×` retry storm), phân biệt rõ `FAIL_CLOSE` (đỏ) vs `FAIL_OPEN` (xanh) vs `SHADOW_RUNTIME` (tím từ Runtime Drift tab).
   - **#3 Repair Studio 4 Cổng Chứng nhận + Biểu ngữ `PreEditConfigGate`:** Hiển thị bảng 4 đèn xanh/đỏ rõ ràng cho từng bản vá ứng viên (`Compile&Test + JaCoCo` | `Spring Preservation` | `AST Purity Dual-Gate` | `QMOOD Δ >= -2.0%` + `Negative Control`), và bật biểu ngữ **`CONFIG_ONLY_RESOLUTION`** ngay khi lỗi có thể sửa bằng 1 dòng cấu hình YAML.
   - **#4 Hợp nhất Shell & Bộ chọn Snapshot Trực quan + Biểu đồ Xu hướng Đa Snapshot:** Đưa `Evolution Diff` (`evolution.html`) và `Cross-Service Bridges` (`bridges.html`) thành tab chuẩn trong `index.html`; thay ô dán `sha256:...` bằng danh sách thả chọn commit/branch/run; thêm bảng theo dõi **xu hướng kiến trúc theo thời gian** (`Score v2`, số SCC cycles, tổng coupling, `CapabilityGap` count qua `N` snapshot).
   - **#5 Interactive `GraphComposeQuery` Builder & Ngăn quản lý `TacitMemoryStore`:** Cho phép kỹ sư soạn truy vấn đồ thị đa hop trực quan và kiểm duyệt/ghim/xóa các `TacitMemoryUnit` trong lớp cách ly.

---

### Wave 4 (`U4.1–U4.3`, P1) — Tự động hóa CI/CD Doanh nghiệp, MCP `2025-11-25` Hoàn chỉnh & Khả năng Mở rộng Nhóm

1. **`U4.1` — Cổng Pull Request Tự động Thật sự + SARIF 2.1.0 + GitHub Action 5 Dòng:**
   - Nâng cấp `GitHubWebhookHandler.java`: khi nhận sự kiện `pull_request` (`opened`/`synchronize`) hoặc bình luận `/evo analyze|repair`, tự động kích hoạt job phân tích (mặc định `--mode=syntax-fast` hoặc `full` cho module ảnh hưởng), chạy `GitHubPrDiffService` so với nhánh gốc, và **đăng bình luận tóm tắt trực tiếp lên PR** (thay đổi Score v2, SCC mới phát sinh, Spring `MAY` exposure mới, Fail-Close cascade mới, `CONFIG_ONLY_RESOLUTION` gợi ý).
   - Thêm endpoint xuất **SARIF 2.1.0** (`GET /api/v1/analysis/jobs/{id}/sarif`) ánh xạ đầy đủ mọi phát hiện `PolicyEvaluator`, `MetadataConsistencyRulePack`, `SpringProxyTrapDetector`, và `FailCloseResilienceAnalyzer` sang chuẩn GitHub Code Scanning / IDE Problems panel.
   - Xuất bản ảnh Docker chính thức lên registry (`ghcr.io/.../evo-workbench-online:v1.0.0`) và cung cấp GitHub Action chính chủ (thay thế kịch bản bash 160 dòng trong [`docs/ci-integration.md`](../ci-integration.md) thành 5 dòng YAML chuẩn).

2. **`U4.2` — Hoàn thiện Đặc tả MCP `2025-11-25` (`27 Tools / 8 Resources + Prompts + SSE + OAuth 2.1`):**
   - Nâng lên **27 tools** (thêm `pre_edit_config_gate`, `spring_proxy_traps`, `fail_close_cascade`, `runtime_drift_diff`) và **8 resources** (thêm `evo://tacit-memory`).
   - Bổ sung **`prompts/list` & `prompts/get`** cung cấp các prompt tác tử chuẩn hóa (`pre-edit-architecture-check`, `diagnose-spring-conditional-failure`, `audit-pr-cascading-risk`).
   - Hỗ trợ **`GET /mcp` SSE stream** + **`resources/subscribe`** để đẩy thông báo `notifications/resources/updated` về IDE ngay khi job phân tích nền hoàn tất.
   - Hỗ trợ **`/.well-known/oauth-protected-resource`** (OAuth 2.1 discovery) bên cạnh PAT cho các trình khách MCP từ xa.

3. **`U4.3` — Sẵn sàng cho Nhóm Kỹ sư & Doanh nghiệp:**
   - Nâng cấu hình `MAX_SSE_CLIENTS` (mặc định `64`) và `MAX_CHAT_SSE_CLIENTS` (mặc định `32`) qua biến môi trường.
   - Khóa mặc định an toàn trong [`docker-compose.yml`](../../docker-compose.yml): bind `127.0.0.1:${EVO_PORT:-8080}:8080` (hoặc yêu cầu cấu hình `EVO_MULTI_USER=true` khi bind `0.0.0.0`).
   - Bổ sung vai trò **`VIEWER`** (chỉ đọc), phân quyền theo Project/Team, và cấu hình OIDC SSO tùy chọn trong `UserAccountStore` (dùng SQLite connection pool/WAL tối ưu thay vì khóa toàn bảng `synchronized` cho lượt đọc).
   - Tách mô-đun & nén nhẹ frontend (`esbuild` bước build tùy chọn giữ nguyên khả năng chạy `node --check` + `node --test` tức thời ở `T1`).

---

### Wave 5 (`U5.1–U5.3`, P1) — Mũi nhọn Khác biệt 2027–2028 Vượt xa Đối thủ

1. **`U5.1` — Hỗ trợ Thụ động Spring Framework 7 / Spring Boot 4 (`BeanRegistrar` + JSpecify Cross-DI Null-Safety):**
   - Trong `SpringSourceEvidence` / `BytecodeAutoConfigScanner`: phân tích AST/bytecode các lớp cài đặt `BeanRegistrar` (`registerBean(...)` lambda/method references) chuyển thành khai báo bean có điều kiện (`Environment` checks → `ConditionNode`).
   - Trong `MetadataConsistencyRulePack` & `PolicyEvaluator`: đọc annotation **JSpecify** (`@NullMarked`, `@Nullable`, `@NonNull`) trên các `@Bean` trả về và điểm tiêm `@Autowired`/constructor để bắt lỗi tiềm ẩn **`NULLABLE_BEAN_INJECTED_INTO_NONNULL_SITE`** kèm trạng thái `MUST`/`MAY` của SAT — **năng lực chưa từng có trong bất kỳ bài báo hay công cụ thương mại nào**.
2. **`U5.2` — Gói Chứng minh Hình thức & Kiểm tra Mô hình Cho OOPSLA 2027 R2:**
   - Viết đầy đủ chứng minh Định lý 1 (Stratified 4-Phase COI Soundness + Certified `E`-before-$Y$ Projected `#SAT` Equivalence) và kiểm thử đối chiếu ngẫu nhiên `5,000` mô hình với bộ giải độc lập (`d4` / `p2d` / brute-force) đạt sai khác `0`.
3. **`U5.3` — Nghiên cứu Khả dụng với Lập trình viên (`Practitioner Usability Study`, `n = 12–20`):**
   - Thiết kế thử nghiệm có kiểm soát (within-subject crossover, mỗi nhóm làm 2 nhiệm vụ: chẩn đoán Spring DI/Proxy trap & thực hiện tái cấu trúc có chứng nhận trên repo thật), đo thời gian hoàn thành, tỷ lệ đúng và điểm **SUS (System Usability Scale)** làm bằng chứng trực tiếp cho cả `FSE 2027 Tool Demo` lẫn `ICSE 2028`.

---

### Wave 6 (`U6.1–U6.2`, P0) — Đóng gói Công bố FSE 2027 Tool Demo & Chiến dịch Thực nghiệm `Ubuntu 24.04 LTS (n >= 5)`

1. **`U6.1` — Nâng cấp Toàn diện Gói Nộp `FSE 2027 Tool Demo` (`M1`, Hạn `26/01/2027`):**
   - Mở rộng [`docs/fse-2027-tool-demo/paper/main.tex`](../fse-2027-tool-demo/paper/main.tex) từ 1.5 trang lên **đủ 4 trang nội dung + 1 trang tài liệu tham khảo** (ACM `sigconf`):
     - *Hình 1:* Kiến trúc hệ thống `I1–I6` & Luồng kết nối 27 công cụ MCP + Dual-Gate Multi-JDK Sandbox.
     - *Hình 2:* Ảnh chụp màn hình thực tế chất lượng cao (Spring Exposure Ratio + Proxy Trap Inspector + Cytoscape Fail-Close Cascade).
     - *Hình 3:* Ảnh chụp `SKG-RTS Repair Studio` từ chối bản vá vi phạm AST Purity / QMOOD và chứng nhận 4 cổng thành công.
     - *Ví dụ sống (Running Example):* 1 tình huống mã Spring Boot thật từ đầu tới cuối.
     - *Bảng so sánh công cụ:* Evo Workbench vs `code2DFD`, `Jasmine`, `MeCheck`, `SonarQube`, `OpenRewrite CLI`, `Sourcegraph/SCIP`, `RepoGraph`.
     - *Tài liệu tham khảo:* Mở rộng [`references.bib`](../fse-2027-tool-demo/paper/references.bib) lên `20–25` mục (thêm MCP spec, SCIP, OpenRewrite, Tree-sitter, JavaParser, SARIF, `BeanRegistrar`/Spring 7, và xác minh DOI bản chính thức cho `sundermann2026pbddnnf`, `refagent2026`, `swerefactor2026`).
     - *Phụ lục Walkthrough bắt buộc (Walkthrough Appendix)* + *Video Screencast 4 phút* (lưu trữ công khai ổn định).
   - Nâng cấp [`verify-demo.py`](../fse-2027-tool-demo/verify-demo.py) để **chạy thực sự cả 5 bước walkthrough** trên một fixture dự án Spring Boot đóng gói sẵn (launch job, bật `strict` vs `dfd-export`, gọi MCP `spring_truth_regions` + `pre_edit_config_gate`, và xác nhận Repair Studio).
   - Đóng gói artifact Zenodo chuẩn bị cho **Artifact Evaluation Badges (`Available` + `Functional` + `Reusable`)** theo ACM SIGSOFT Empirical Standards.

2. **`U6.2` — Thực thi Đầy đủ `EXP-1..EXP-7` & `AB-01..AB-10` trên Bare-Metal Ubuntu 24.04 LTS (`n >= 5`):**
   - Khóa mã nguồn sau Wave 1–5, chuyển sang máy vật lý **Ubuntu 24.04 LTS** (`cpupower frequency-set -g performance`, `n >= 5` lượt lặp độc lập, báo cáo `Median ± IQR` + `Min/Max` + `3-Way Timing` + `100% SHA-256`).
   - Chạy và xuất bảng đối chiếu cho:
     - `EXP-1` (`17/17` `microSecEnD` hậu-Wave 2) & `EXP-2` (**Mù hoàn toàn**: `10` repo `Micans`, `2` `DeathStarBench`, `4` `zero_touch_blind_candidates` `train-ticket`/`robot-shop`/`sock-shop`/`eShop`, *Online Boutique*, *TeaStore*).
     - `EXP-3` (Fail-Close kiểm toán 2 người độc lập `≥100` đường gọi + Cohen's $\kappa$).
     - `EXP-4` (`ArchStudio 4`, `Hadoop 0.19.0`, `OODT 0.2` vs `SSAR`/`SemRef` không rò rỉ GT).
     - `EXP-5` (`18` OSS Spring Boot thật + `70` repo `MeCheck` + `UVL` vs `p2d`/`d4`).
     - `EXP-6` (`45` câu `Chinthareddy` + `RepoProbe` với hội đồng judge 3 họ LLM chéo: GPT + Gemini + Claude).
     - `EXP-7` (`SWE-Refactor` `1,099` ca + `RefAgent` `8` dự án Apache + `GitBug-Java` `199` ca + lát cắt Java `Multi-SWE-bench` / `SWE-EVO`).
   - Đồng bộ toàn bộ số liệu thực đo vào [`sota-19-paper-deep-synthesis.md`](sota-19-paper-deep-synthesis.md), [`evo-comparative-evaluation-report.md`](../evo-comparative-evaluation-report.md) và [`Phase5-Statistical-Evaluation-And-Campaign-Ledger.md`](Phase5-Statistical-Evaluation-And-Campaign-Ledger.md).

---

## Chương 6 — Dự báo Tác động Định lượng: Trước vs. Sau Lần Nâng cấp Cuối cùng

### 6.1. Track B — Năng lực Đạt Chuẩn Chấp nhận Hội nghị CORE A\* / Q1

| Hội nghị / Tạp chí Mục tiêu | Hạn nộp (`CONFIRMED` / Dự kiến) | Rủi ro & Xác suất Hiện tại (`HEAD ec033ff`) | Giá trị Sau Wave 1–6 & Xác suất Dự báo (`HYPOTHESIS`) | Huy hiệu ACM Artifact Dự kiến |
|---|---|---|---|---|
| **FSE 2027 Tool Demonstrations** (CORE A\*) | **`26/01/2027`** | **45–55% (Rủi ro Reject cao):** Bản thảo chỉ 1.5 trang, 0 hình/screenshot, 0 ví dụ sống, `verify-demo.py` không chạy luồng demo, UI thiếu `Đột phá 1–5` & `TacitMemoryStore`. | **85–92%:** Đủ 4+1 trang sắc nét, 3 hình/UI thật, `verify-demo.py` chạy trọn 5 bước, Wave 1–3 đưa 100% tính năng lên Web UI + MCP, kèm video 4 phút & Walkthrough Appendix. | `Available` + `Functional` + `Reusable` |
| **OOPSLA 2027 Round 2** (CORE A\*) | **`07/04/2027`** *(AE `09–15/08/2027`)* | **35–45% (Reject vì Soundness):** `[P2-1]` đếm sai `#∃Y`, `[P2-4]` rớt `ObjectProvider<T>`, `[P2-5]` bỏ YAML/SAT, `[P2-3]` sập 24-bit, `0/18` OSS Spring Boot oracle. | **75–85%:** Định lý 1 + `E`-before-$Y$ d-DNNF + Generic `Signature` COI + SAT-backed Proxy Trap + `BeanRegistrar`/JSpecify Spring 7 + `18` OSS `ApplicationContextRunner` oracle (`0` False-MUST/NEVER). | `Available` + `Functional` + `Reusable` + `Results Reproduced` |
| **EMSE / ACM TOSEM** (Q1 / CORE A\*) | **`04/2027`** (Rolling / Special) | **40–50%:** `microSecEnD` nhiễm in-sample (`48.8 s` vs `7.3 s` `code2DFD`), `0/10` blind `Micans`, `[P1-1]` cascade giả khi thiếu summary. | **85–92%:** `--mode=syntax-fast` & tối ưu `<12–15 s`, `10` blind `Micans` + `4` zero-touch blind repos (`train-ticket`...), Fail-Close chuẩn xác (`<5%` FPR), `RuntimeDriftOverlay` sống, `n≥5` Linux stats. | `Available` + `Reproduced` |
| **ICSE 2028 Research / IEEE TSE** (CORE A\* / Q1) | **`~01/07/2027`** (ICSE) / `Q4/2027` (TSE) | **30–40%:** `[P4-1]` fail-open, `[P4-2]` sửa chuỗi thô, `[P4-3]` để lọt stub 2 dòng, `Shopizer 88.14 s`, `TacitMemoryStore` chết lúc startup, `0` ca LLM/APR thật. | **75–85%:** 4-Gate Fail-CLOSED, OpenRewrite LST thật, Anti-Stub ngữ nghĩa, *Shopizer* `<10 s`, *ThingsBoard* thông suốt, đủ bằng chứng thật trên `RepoProbe` + `SWE-Refactor` + `Multi-SWE-bench`/`SWE-EVO` + Practitioner Study. | `Available` + `Functional` + `Reusable` + `Results Reproduced` |

### 6.2. Track A — Giá trị Sử dụng Thực tế cho Kỹ sư & Doanh nghiệp

| Chiều Giá trị Sản phẩm | Hiện trạng (`HEAD ec033ff`) | Sau Nâng cấp Wave 1–4 |
|---|---|---|
| **Tốc độ Phân tích Hằng ngày** | *Shopizer* `88.14 s` (parse kép), *ThingsBoard* chạm ngưỡng bộ nhớ | **`< 8–10 s`** trên *Shopizer*, **`< 30 s`** trên *ThingsBoard* (`syntax-fast` thật sự) |
| **Giá trị Cho Lập trình viên Spring/Java** | Thấy đồ thị tĩnh & nhãn `MAY` chung chung; báo lỗi SpEL không hỗ trợ | Thấy **% cấu hình rủi ro thực (`exposureRatio`)**, witness cấu hình tối thiểu, bẫy self-invocation CGLIB, **kiểm tra `BeanRegistrar` & JSpecify null-safety**, và chuỗi bão retry đa hop |
| **Chất lượng & Độ tin cậy Sửa lỗi AI** | Cổng sửa lỗi có thể lọt `UNKNOWN_UNTESTED`, Repair Studio giấu AST Purity & QMOOD | **4 Cổng Fail-CLOSED bắt buộc**, ưu tiên **`CONFIG_ONLY_RESOLUTION` 1 dòng** chống Edit Bias, biến đổi OpenRewrite LST thuần khiết an toàn qua Multi-JDK (`8/11/17/21`) |
| **Tích hợp AI Agent (IDE MCP)** | 23 tools tĩnh chỉ đọc; thiếu `prompts`, SSE push, OAuth 2.1, `TacitMemoryStore` tắt | **27 tools + 8 resources + Prompts + SSE `resources/subscribe` + OAuth 2.1 + `TacitMemoryStore` sống + `pre_edit_config_gate`** |
| **Tự động hóa CI/CD & Nhóm** | Webhook chỉ log; 160 dòng bash hỏng tag ảnh; SSE tối đa `8` client; bind `0.0.0.0` mở | **PR Auto-Comment + SARIF 2.1.0 Code Scanning + GitHub Action 5 dòng + GHCR image + SSE 64 clients + RBAC `VIEWER` + loopback-safe default** |

---

## Chương 7 — Kiến trúc Hợp nhất Sau Nâng cấp, Lộ trình Thực thi (`12/2026–07/2027`) & Tiêu chí Đóng băng Cuối cùng

### 7.1. Sơ đồ Kiến trúc Đích Hợp nhất (Sau Wave 1–5)

```mermaid
flowchart TD
    SRC["Source Repo, Config YAML & Bytecode JARs (--build=off / I1)"] --> FAST{"Mode Select"}
    FAST -->|"syntax-fast (<10s)"| TS["Tree-Sitter 2-Pass & Polyglot Scope"]
    FAST -->|"full-semantic"| SEM["JavaParser + ASM Signature + BeanRegistrar + JSpecify"]
    TS --> SKG["Canonical SKG (SHA-256 Merkle EVOGBIN2 / I2)"]
    SEM --> SAT["Stratified COI + E-before-Y PB-d-DNNF + Proxy SAT"]
    SEM --> RES["Endpoint-Exact Fail-Close + Passive APT Stubs"]
    SAT --> SKG
    RES --> SKG
    SKG --> QRY["ArchitectureQueryService (27 MCP Tools / 8 Resources / SSE / OAuth 2.1)"]
    SKG --> ADV["Quarantined Layer: TacitMemoryStore + RuntimeDriftOverlay (I4)"]
    QRY --> WEB["Unified Web Workbench (Trends, Exposure Heatmap, Cascade Sim, 4-Gate Studio)"]
    QRY --> CI["Auto GitHub PR Gate + SARIF 2.1.0 + 5-Line Action"]
    WEB --> REP["PreEditConfigGate -> OpenRewrite LST -> Fail-CLOSED 4-Gate Multi-JDK Sandbox"]
    REP -->|"Verified Outcome (beta=0.8)"| ADV
```

### 7.2. Lộ trình Thực thi Khép kín theo Các Mốc Cứng (`2026-12` → `2027-07`)

| Khoảng thời gian | Đợt Nâng cấp Trọng tâm | Sản phẩm & Mốc Khóa Đạt được |
|---|---|---|
| **Tuần 1–2 (`01/12 – 14/12/2026`)** | **Wave 1 (`U1.1–U1.6`) + Wave 2 (`U2.1–U2.2`)** | Vá sạch 10 lỗ hổng Red-Team; short-circuit `--mode=syntax-fast` (*Shopizer* `< 10 s`, *ThingsBoard* thông suốt); cắt thoái hóa `microSecEnD` xuống `< 15 s`. |
| **Tuần 3–4 (`15/12 – 31/12/2026`)** | **Wave 3 (`U3.1–U3.2`) + Wave 4 (`U4.1–U4.3`)** | Nối sống `TacitMemoryStore`, `RuntimeDriftOverlayExtractor`, `Đột phá 1–5`, 4-Gate UI, Trend Charts, Auto PR Webhook + SARIF + GHCR image + MCP SSE/Prompts. |
| **Tuần 5–7 (`01/01 – 22/01/2027`)** | **Wave 6 (`U6.1`) + Wave 5 (`U5.3` sơ bộ)** | Hoàn thiện `main.tex` (4+1 trang, 3 hình, ví dụ sống, 20+ refs), mở rộng `verify-demo.py` chạy đủ 5 bước, quay video 4 phút, chạy thử usability nhỏ. |
| **Mốc Cứng #1 (`26/01/2027`)** | **NỘP `FSE 2027 Tool Demonstrations`** | Đóng băng nhánh artifact `fse-2027-demo-v1` + Zenodo DOI. *(Nghỉ Tết Nguyên Đán dự kiến `06/02/2027`)*. |
| **Tháng `02–03/2027`** | **Wave 5 (`U5.1–U5.2`) + `EXP-1..EXP-5` Linux `n>=5`** | Thêm `BeanRegistrar` + JSpecify Spring 7, hoàn chỉnh chứng minh Định lý 1, chạy trọn bộ `18` OSS Spring Boot + `70` `MeCheck` + `10` blind `Micans` + `4` zero-touch repos trên Ubuntu 24.04 LTS. |
| **Mốc Cứng #2 (`07/04/2027`)** | **NỘP `OOPSLA 2027 Round 2` (C1) & `EMSE/TOSEM` (C2)** | Nộp 2 bài chủ lực Pillar 2 & Pillar 1 với dữ liệu không rò rỉ GT, `n >= 5` bare-metal Linux, đầy đủ thống kê Wilcoxon/Holm/Cliff/RDP. |
| **Tháng `04–06/2027`** | **`EXP-6` & `EXP-7` (`SWE-Refactor`, `RefAgent`, `Multi-SWE-bench`/`SWE-EVO`) + `U5.3` đầy đủ** | Hoàn tất chiến dịch LLM thật (3-family Judge trên `Chinthareddy`/`RepoProbe`, `SWE-Refactor 1,099`, `Multi-SWE-bench` Java) & đánh giá `n=12–20` lập trình viên. |
| **Mốc Cứng #3 (`~01/07/2027`)** | **NỘP `ICSE 2028 Research` (C3+C4 Flagship)** | Hoàn tất danh mục 4 công bố đỉnh cao (`FSE Demo` + `OOPSLA` + `EMSE/TOSEM` + `ICSE`). |

### 7.3. Tiêu chí Đóng băng Cuối cùng (Final Freeze Definition of Done — DoD)

Chỉ được phép tuyên bố "hoàn thành nâng cấp triệt để cuối cùng" khi **100%** điều kiện sau đạt `PASS` đồng thời:
1. **`0` khuyết tật CRITICAL/HIGH mở** trong danh sách `10` lỗi Chương 1 (có test hồi quy cho từng phản ví dụ: `(y ∧ e) ∨ (¬y ∧ ¬e)`, `ObjectProvider<T>`, `86_400_000 ms`, `@Profile proxyTargetClass`, `MISSING_CALLER_ERROR_SUMMARY`, `UNKNOWN_UNTESTED` fail-closed, 2-stmt stub & `@Transactional` class-level gate).
2. **`0` mã chết / chưa nối** cho toàn bộ 10 năng lực SOTA (kiểm tra tự động bằng script E2E API + Web UI + MCP `tools/call`).
3. **Hiệu năng đạt chuẩn thực dụng:** *Shopizer* `--mode=syntax-fast` `< 10 s`, `microSecEnD` Cold median `< 15 s`, *ThingsBoard* `1.95M` LOC hoàn tất không OOM trong `-Xmx6g`, `100%` SHA-256 `Cold == Warm NC` & `Warm 1-File Edit == Cold Edited`.
4. **`100%` thực nghiệm công bố chạy trên Bare-Metal Ubuntu 24.04 LTS (`n >= 5`)** với `0` số liệu synthetic-only và `0` ô nhiễm in-sample trên tập holdout mù (`I5`).

---

## Chương 8 — Các Hạng mục Chưa giải quyết, Phụ thuộc Bên ngoài & Phạm vi Kiểm toán (`OPEN QUESTION`)

Để giữ tuyệt đối chuẩn trung thực khoa học (không suy đoán phần chưa đọc hay chưa có hạ tầng), các giới hạn và phụ thuộc ngoài sau được ghi nhận tường minh:

1. **Phạm vi chưa đọc sâu từng dòng trong lượt kiểm toán `Track B1` (cần dành 1 buổi kiểm tra đầu `Wave 1`):**
   - Toàn văn thân hàm của `MetadataConsistencyRulePack.java` (`3,713` LOC), `TacitMemoryStore.java` (`72 KB`), và phần thân Pass 1/Pass 2 của `TreeSitterSourceFrontend.java:1848–2360` (`--mode=syntax-fast`) chưa được kiểm toán từng dòng do trần ngân sách công cụ; cần chạy một lượt rà soát cấu trúc tương tự trước khi bật sống `TacitMemoryStore` ở `U3.1`.
2. **Phụ thuộc Hạ tầng Ngoài Máy (Cần người dùng cung cấp để mở khóa `Wave 6`):**
   - **Máy chủ Linux vật lý Ubuntu 24.04 LTS** (khuyên dùng >= 8 nhân CPU, 32 GB RAM, không ảo hóa WSL2/Windows Defender) để chạy đo `n >= 5` chuẩn công bố.
   - **Ngân sách LLM API** (dự kiến dùng chéo 3 họ mô hình GPT / Gemini / Claude cho `EXP-6` & `EXP-7` khoảng `\$150–\$400` tùy cỡ mẫu).
   - **Nhân lực kiểm định thủ công (`EXP-3` & `U5.3`):** `2` người chấm độc lập cho `≥100` đường gọi `Fail-Close` (tính Cohen's $\kappa$) và `12–20` kỹ sư Java/Spring cho nghiên cứu khả dụng (cần xác nhận quy trình đạo đức nghiên cứu/IRB nếu nộp kèm phụ lục).
3. **Xác nhận Quyền sở hữu & Registry Công bố:** Cần xác nhận tổ chức GitHub/GHCR (`ghcr.io/<org>/evo-workbench-online`) và tài khoản Zenodo để đúc DOI vĩnh viễn cho gói artifact `FSE 2027 Tool Demo` và `OOPSLA 2027 R2`.
