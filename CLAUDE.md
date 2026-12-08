<!-- gitnexus:start -->
# GitNexus — Code Intelligence

This project is indexed by GitNexus as **N8_Cineplex-Project** (7453 symbols, 20697 relationships, 618 execution flows).

> Index stale? Run `node .gitnexus/run.cjs analyze --index-only` from the project root — it auto-selects an available runner. No `.gitnexus/run.cjs` yet? Bootstrap with `npx`, `bunx`, or `pnpm dlx` — e.g. `bunx gitnexus@latest analyze` (npm 11 npx crash; #1939).

## Always Do

- **MUST run impact before editing.** Use `impact({target: "symbolName", direction: "upstream"})` or `node .gitnexus/run.cjs impact "symbolName" --direction upstream --repo .`; report callers, processes, and risk. Never substitute grep for graph analysis.
- **MUST analyze graph changes before committing.** Use `detect_changes({scope: "all"})` (MCP) or `node .gitnexus/run.cjs detect-changes --scope all --repo .` (CLI fallback). `partial: true` or `truncated: true` is not a clean check — a zero means unseen, not unaffected; re-run it. For regression review: `detect_changes({scope: "compare", base_ref: "main"})` or `node .gitnexus/run.cjs detect-changes --scope compare --base-ref "main" --repo .`.
- MUST warn on HIGH/CRITICAL `risk` pre-edit; never use `riskSharedAxes` to waive a HIGH/CRITICAL `risk` warning. Compare File/symbol: MCP File omits axes; Graph-RAG expands File.
- **MUST treat `risk: UNKNOWN` as unresolved, not as low.** An empty caller set is not evidence the symbol is unused — it can also mean the callers are not resolvable by the index (plain-object property access, dynamic dispatch, cross-language calls). `impact` pairs `UNKNOWN` with a `riskNote` saying so. Confirm with a text search before treating the symbol as safe to change or delete; do not proceed on the strength of a zero.
- **MUST use `query({search_query: "concept"})` for concepts/flows, `context({name: "symbolName"})` for a named symbol, or `impact` for blast radius, on read-only callers, dependencies, imports, or execution flow.** Graph first; text search only for empty/`UNKNOWN`/literals.
- For security review, `explain({target: "fileOrSymbol"})` lists taint findings (source→sink flows; needs `analyze --pdg`).

## Never Do

- NEVER edit a function, class, or method before MCP/CLI impact analysis.
- NEVER ignore HIGH or CRITICAL risk warnings from impact analysis, and never read `UNKNOWN` as an all-clear — it means the walk could not answer, which is the one verdict that requires confirming by other means.
- NEVER rename symbols with find-and-replace — use `rename` which understands the call graph.
- NEVER commit before MCP/CLI graph change analysis.

## Resources

| Resource | Use for |
| --- | --- |
| `gitnexus://repo/N8_Cineplex-Project/context` | Codebase overview, check index freshness |
| `gitnexus://repo/N8_Cineplex-Project/clusters` | All functional areas |
| `gitnexus://repo/N8_Cineplex-Project/processes` | All execution flows |
| `gitnexus://repo/N8_Cineplex-Project/process/{name}` | Step-by-step execution trace |

## CLI

| Task | Read this skill file |
| --- | --- |
| Understand architecture / "How does X work?" | `.claude/skills/gitnexus-exploring/SKILL.md` |
| Blast radius / "What breaks if I change X?" | `.claude/skills/gitnexus-impact-analysis/SKILL.md` |
| Trace bugs / "Why is X failing?" | `.claude/skills/gitnexus-debugging/SKILL.md` |
| Rename / extract / split / refactor | `.claude/skills/gitnexus-refactoring/SKILL.md` |
| Tools, resources, schema reference | `.claude/skills/gitnexus-guide/SKILL.md` |
| Index, status, clean, wiki CLI commands | `.claude/skills/gitnexus-cli/SKILL.md` |

<!-- gitnexus:end -->

# N8 Cineplex — Tính năng Staff/Admin & Hỗ trợ khách hàng (cập nhật v1.18–v1.19, 2026-12-08)

Đặc tả đầy đủ, quy tắc triển khai và nhật ký phát hành nằm trong `N8_Cineplex_Plan.md` (source of truth) và `AGENTS.md`.

## Staff

1. **Quét QR check-in.** Mỗi khách chỉ quét một lần, nhân viên đưa combo luôn lúc đó. Màn kết quả hiện danh sách combo cần đưa, hệ thống ghi lại nhân viên nào đã quét.
2. **Tra cứu đơn/vé.** Tìm theo booking code hoặc email (email hiển thị che bớt). Kết quả hiện theo dòng thời gian: đặt vé → thanh toán → phát vé → gửi email → hoàn tiền. Có nút gửi lại email vé và nút kiểm tra lại thanh toán.
3. **Xử lý yêu cầu hỗ trợ & Chat Realtime (`/support`).** Nhận, chat bong bóng 2 chiều realtime với khách hàng, gửi lại email vé (`POST /support/:id/resend-ticket` — thành công tự chuyển `RESOLVED` ngay lập tức, lỗi hiện rõ lý do), kiểm tra thanh toán PayOS (`POST /support/:id/check-payment`), chuyển yêu cầu tài chính cho Admin (`ESCALATE`) và trao đổi qua **kênh nội bộ Staff ↔ Admin** (`is_internal = true`, khách không thấy). Staff nhận push FCM và không bao giờ thấy `SERVICE_FEEDBACK` (`404`).
4. **Báo hết combo.** Staff bật/tắt combo. Combo bị tắt hiện xám, có chữ "Đã hết" trên app của khách và không chọn được.
5. **Đồ thất lạc theo ghế.** Staff chọn suất, chọn ghế và mô tả món đồ, hệ thống tự gửi push, email và hiện banner xanh trên vé/Trang chủ của người đặt ghế đó. Staff không thấy thông tin liên lạc của khách.

## Admin

1. **Quản lý tài khoản Staff.** Tạo tài khoản (hệ thống gửi email để staff tự đặt mật khẩu), khóa và mở lại.
2. **Xử lý vấn đề thanh toán/hoàn tiền.** Danh sách giao dịch cần kiểm tra, có nút **Chi tiếp (PayOS)** cho lệnh hoàn đang chờ nạp quỹ (`resume`) và **Xác nhận đã hoàn ngân hàng** / **Ghi nhận xử lý**.
3. **Hộp yêu cầu hỗ trợ của Admin (2 tab).** Gồm tab *"Cần Admin xử lý"* (yêu cầu Staff chuyển lên + mọi `SERVICE_FEEDBACK`) và tab *"Thanh toán & Hoàn tiền"* (xem toàn bộ `REFUND`/`PAYMENT_NO_TICKET`). Ngay trong ticket, Admin có thể chat nội bộ với Staff, kiểm tra PayOS, bấm **Trả lại Staff** (`RETURN_TO_STAFF`), hoặc bấm trực tiếp **Chi tiếp (PayOS)** / **Đã hoàn ngân hàng**. Khi giao dịch hoàn tất hoặc phát vé, `PaymentLifecycleEvents` tự chuyển ticket sang `RESOLVED` ngay lập tức, đẩy cập nhật realtime và gửi email + push cho khách.
4. **Xem đơn hàng.** Dùng lại màn tra cứu của Staff, có thêm chi tiết thanh toán (`resumable`, `accountMasked`, mã đối tác).
5. **Dashboard thống kê.** Hôm nay / 7 ngày / 30 ngày: doanh thu thực, số vé bán và tỉ lệ lấp đầy, tỉ lệ hoàn vé và khách không đến, tỉ lệ đơn có combo, lượt dùng voucher, thống kê yêu cầu hỗ trợ theo loại.
6. **Quản lý combo.** Sửa giá (chỉ áp dụng cho đơn mới), đổi ảnh, bật/tắt.

## Loại yêu cầu hỗ trợ & Trải nghiệm khách hàng (`v1.18`–`v1.19`)

- **7 loại theo ngữ cảnh:** `VOUCHER` (thẻ ngay dưới ô chọn voucher ở Checkout); `PAYMENT_NO_TICKET` (màn thanh toán + đơn chờ & đơn `EXPIRED` gần đây đã mở QR PayOS qua `GET /support/orders`); `REFUND` (chỉ mở khi lệnh hoàn chưa `SUCCEEDED` và đã qua `>= 60 giây`); `TICKET_EMAIL` (vé đã mua); `ACCESSIBILITY` (trước giờ chiếu); `LOST_ITEM` và `SERVICE_FEEDBACK` (sau giờ chiếu; góp ý đi thẳng tới Admin).
- **Truy cập nhanh & quyền đóng (`v1.19`):** Nút **Hỗ trợ** kèm badge số yêu cầu mở hiển thị thống nhất ở góc trên bên phải của **Trang chủ**, **Khám phá**, **Voucher**, **Vé của tôi** (không đặt nút trùng lặp ở tab Tài khoản), kết hợp **Thanh nhắc thông minh realtime** ở đầu **Trang chủ** khi có yêu cầu đang mở/chờ trả lời. Khách hàng được tự bấm **Đóng yêu cầu** (`CLOSE`) ở mọi trạng thái chưa đóng.
