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
