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

# N8 Cineplex — Tính năng Staff/Admin cuối kỳ

Chốt ngày 05/12/2026. Đặc tả đầy đủ, quy tắc triển khai và tiến độ nằm ở mục "Chốt tính năng Staff/Admin cuối kỳ — 2026-12-05" trong `N8_Cineplex_Plan.md` (source of truth) và `AGENTS.md`.

## Staff

1. **Quét QR check-in.** Mỗi khách chỉ quét một lần, nhân viên đưa combo luôn lúc đó. Màn kết quả hiện danh sách combo cần đưa, hệ thống ghi lại nhân viên nào đã quét.
2. **Tra cứu đơn/vé.** Tìm theo booking code hoặc email (email hiển thị che bớt). Kết quả hiện theo dòng thời gian: đặt vé → thanh toán → phát vé → gửi email → hoàn tiền. Có nút gửi lại email vé và nút kiểm tra lại thanh toán.
3. **Xử lý yêu cầu hỗ trợ.** Nhận, trả lời và đóng yêu cầu của khách. Việc liên quan tới tiền thì chuyển cho Admin.
4. **Báo hết combo.** Staff bật/tắt combo. Combo bị tắt hiện xám, có chữ "Đã hết" trên app của khách và không chọn được.
5. **Đồ thất lạc theo ghế.** Staff chọn suất, chọn ghế và mô tả món đồ, hệ thống tự gửi push và email cho người đã đặt ghế đó. Staff không thấy thông tin liên lạc của khách.

## Admin

1. **Quản lý tài khoản Staff.** Tạo tài khoản (hệ thống gửi email để staff tự đặt mật khẩu), khóa và mở lại.
2. **Xử lý vấn đề thanh toán/hoàn tiền.** Danh sách giao dịch cần kiểm tra (đã có), thêm nút "Chi tiếp" cho lệnh hoàn đang chờ nạp quỹ (API `resume` đã có sẵn).
3. **Hộp yêu cầu hỗ trợ của Admin.** Gồm yêu cầu do staff chuyển lên và mọi yêu cầu "Góp ý dịch vụ"; có yêu cầu mới thì Admin nhận push. Admin xử lý xong giao dịch của cùng đơn thì yêu cầu tự chuyển sang "Đã giải quyết" và khách nhận thông báo.
4. **Xem đơn hàng.** Dùng lại màn tra cứu của Staff, có thêm chi tiết thanh toán.
5. **Dashboard thống kê.** Hôm nay / 7 ngày / 30 ngày: doanh thu thực, số vé bán và tỉ lệ lấp đầy, tỉ lệ hoàn vé và khách không đến, tỉ lệ đơn có combo, lượt dùng voucher, thống kê yêu cầu hỗ trợ theo loại.
6. **Quản lý combo.** Sửa giá (chỉ áp dụng cho đơn mới), đổi ảnh, bật/tắt.

## Loại yêu cầu hỗ trợ

Hoàn tiền chưa về hoặc bị lỗi; đã chuyển tiền nhưng chưa có vé; chưa nhận email vé; không dùng được voucher; cần hỗ trợ đặc biệt (xe lăn, người cao tuổi, trẻ nhỏ); báo mất đồ; góp ý dịch vụ (đi thẳng tới Admin). Yêu cầu liên quan tới tiền do staff chuyển cho Admin.
