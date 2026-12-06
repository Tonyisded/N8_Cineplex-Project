# Hướng dẫn dễ hiểu về quy trình xác thực CCCD và khuôn mặt trên N8 Cineplex

Tài liệu này viết bằng ngôn ngữ đời thường để cả nhóm, giảng viên và khách hàng không rành công nghệ đều đọc một lần là hiểu hệ thống hoạt động ra sao, chặn gian lận bằng cách nào và bảo vệ thông tin cá nhân đến đâu.

## 1. Tóm tắt nhanh cho người dùng bình thường

Khi dùng ứng dụng N8 Cineplex để đặt vé xem phim, hệ thống áp dụng quy định phân loại độ tuổi theo chuẩn rạp phim Việt Nam:

1. Phim gắn nhãn `P` (mọi lứa tuổi) ai cũng đặt được ngay, kể cả khi chưa quét CCCD.
2. Phim gắn nhãn `K`, `T13`, `T16`, `T18` yêu cầu tài khoản khách hàng xác thực CCCD đúng một lần duy nhất.
3. Sau khi xác thực xong, bạn không bao giờ phải lấy thẻ ra quét lại ở những lần mua vé sau. Trong tab Tài khoản sẽ hiện thêm ngày sinh và độ tuổi hiện tại của bạn.
4. Tuổi được tính tự động theo đồng hồ Việt Nam (`UTC+7`) trên máy chủ. Ví dụ bạn sinh ngày 06/12/2008 thì đến đúng 00:00:00 ngày 06/12/2026 theo giờ Việt Nam, tài khoản tự tăng từ 17 lên 18 tuổi và mở khóa phim `T18` mà không cần quét lại thẻ hay khởi động lại app.
5. Mỗi thẻ CCCD chỉ gắn được với tối đa một tài khoản. Một tài khoản đã xác thực xong cũng bị khóa cứng ngày sinh, không thể tự đổi sang thẻ khác.
6. Tài khoản nhân viên (`STAFF`) và quản trị viên (`ADMIN`) phục vụ vận hành rạp nên không cần quét CCCD.

Lúc đăng ký tài khoản mới, bạn có hai lựa chọn. Bạn có thể quét CCCD ngay lúc tạo tài khoản, hoặc đánh dấu vào ô quét sau để tạo tài khoản nhanh trước (lúc này chỉ đặt được phim nhãn `P`). Với những tài khoản cũ chưa quét hoặc chọn quét sau, các phim cần kiểm tra tuổi sẽ bị làm xám, biểu tượng tab Tài khoản có chấm đỏ nhắc nhở, và bên trong tab Tài khoản hiện sẵn một khung viền đỏ có nút xác thực độ tuổi.

## 2. Toàn bộ luồng xác thực 4 bước đi như thế nào?

Mỗi khi người dùng bấm nút xác thực CCCD (từ màn đăng ký hoặc từ tab Tài khoản), ứng dụng mở màn hình xác thực riêng và làm tuần tự 4 bước sau. Nếu sai ở bước nào, ứng dụng dừng lại ngay bước đó và báo rõ lý do bằng tiếng Việt để người dùng biết cách sửa.

```mermaid
flowchart TD
    S0["Mở màn xác thực -> Máy chủ tạo phiên làm việc (hiệu lực 3 phút)"] --> S1["Bước 1: Chụp mặt trước thẻ CCCD"]
    S1 --> S2["Bước 2: Chụp mặt sau + So khớp 2 mặt + Hỏi máy chủ thẻ đã dùng hoặc hết hạn chưa"]
    S2 --> S3["Bước 3: Áp thẻ đọc chip NFC + Máy chủ kiểm tra chữ ký chip và so ảnh trên thẻ với ảnh trong chip"]
    S3 --> S4["Bước 4: Quay đầu và nháy mắt/mỉm cười trước camera trước + Máy chủ so mặt thật với ảnh trong chip"]
    S4 --> DONE["Xóa toàn bộ ảnh tạm -> Cấp mã xác thực dùng 1 lần -> Lưu ngày sinh lên tài khoản"]
```

### Khởi tạo phiên làm việc

Trước khi chụp ảnh, điện thoại gửi yêu cầu lên máy chủ (`POST /api/v1/cccd/sessions`) để mở một phiên làm việc tạm thời trong bộ nhớ RAM. Phiên này chỉ sống tối đa 3 phút. Ngay lúc mở phiên, máy chủ tự tạo ra hai thứ ngẫu nhiên cho riêng lượt đó:

1. Một chuỗi 8 byte ngẫu nhiên (gọi là thử thách cho chip NFC) để dùng ở Bước 3.
2. Hai động tác khuôn mặt ngẫu nhiên (một động tác quay đầu sang trái hoặc sang phải, kèm một động tác nháy mắt hoặc mỉm cười) để dùng ở Bước 4.

Vì hai dữ liệu này sinh mới cho từng lượt, kẻ xấu không thể thu âm hay chép lại dữ liệu từ lần quét trước để dùng lại.

### Bước 1: Chụp và kiểm tra mặt trước thẻ CCCD

Người dùng đưa mặt trước thẻ CCCD vào khung trắng trên camera sau rồi chụp. Trước khi cho đi tiếp, điện thoại tự kiểm tra ngay trên máy 5 điều sau:

1. Độ rõ và ánh sáng của ảnh: máy tính kiểm tra kích thước ảnh có quá nhỏ không, ảnh có quá tối không, có bị lóa bóng đèn trên mặt nhựa không, và đo độ sắc nét các đường viền chữ (thuật toán Laplacian). Nếu người dùng rung tay làm nhòe chữ hay bị bóng đèn chói lòa, app chặn ngay và báo rõ là ảnh bị nhòe, quá tối hay bị lóa.
2. Kiểm tra có chụp nhầm mặt sau không: nếu điện thoại thấy 3 dòng ký tự mã hóa `IDVNM...` ở cạnh dưới, app biết ngay bạn đang chụp mặt sau và nhắc lật thẻ lại.
3. Kiểm tra có phải thẻ CCCD Việt Nam không: điện thoại dùng công cụ đọc chữ trên ảnh (ML Kit) tìm các dòng chữ quen thuộc trên CCCD/Căn cước Việt Nam hoặc mã QR chuẩn của thẻ. Nếu bạn chụp cái bàn, tờ giấy trắng hay thẻ sinh viên, app chặn ngay.
4. Kiểm tra ảnh chân dung trên thẻ: bộ nhận diện khuôn mặt trên điện thoại phải tìm thấy đúng 1 khuôn mặt chân dung trên mặt trước thẻ. Nếu ảnh chân dung bị che, bị mờ hoặc có nhiều người lọt vào khung hình, app yêu cầu chụp lại. Sau đó app cắt gọn phần ảnh chân dung trên thẻ để giữ tạm trong RAM cho Bước 3.
5. Kiểm tra số 12 chữ số và ngày sinh khớp nhau: với mẫu CCCD gắn chip 2021 có mã QR ở mặt trước, điện thoại đọc luôn cả mã QR lẫn chữ in trên thẻ xem hai bên có trùng số định danh và ngày sinh hay không. Ngoài ra, chữ số thứ 4 và hai chữ số kế tiếp trong 12 số CCCD Việt Nam vốn mã hóa thế kỷ sinh, giới tính và năm sinh, nên app kiểm tra luôn xem 12 số đó có khớp với ngày sinh ghi trên thẻ không.

Kiểm tra xong, tệp ảnh gốc chụp mặt trước bị xóa ngay khỏi bộ nhớ tạm điện thoại.

### Bước 2: Chụp mặt sau, đối khớp hai mặt và kiểm tra sớm thẻ đã dùng

Người dùng lật sang mặt sau thẻ CCCD để chụp. Điện thoại tiếp tục kiểm tra độ nét, độ sáng và độ lóa giống Bước 1, sau đó làm 4 việc tiếp theo:

1. Kiểm tra có chụp nhầm mặt trước không: nếu thấy khuôn mặt chân dung và chữ mặt trước mà không thấy 3 dòng ký tự ở cạnh dưới, app nhắc lật sang mặt sau.
2. Đọc đủ 3 dòng ký tự ở cạnh dưới (gọi là vùng MRZ chuẩn quốc tế ICAO 9303) và kiểm tra đủ các chữ số kiểm lỗi (số thẻ 9 số, ngày sinh, ngày hết hạn, chữ số kiểm lỗi của số 12 chữ số ở cuối dòng 1 dạng `<<C` trên CCCD Việt Nam thật, và chữ số kiểm lỗi tổng hợp ở cuối dòng 2). Vì công cụ đọc chữ trên điện thoại (ML Kit) hay đếm thiếu hoặc thừa vài dấu `<` trong chuỗi 11 dấu `<` ở dòng 2, từ bản `v1.13` và `v1.14` app tách chữ số kiểm tra tổng hợp trực tiếp từ cuối dòng 2, chuẩn hóa vùng đệm và nhận cả hai định dạng `<12 số><<C` lẫn `<12 số><<<` trên cả Android lẫn backend. Với mẫu Thẻ Căn cước 2024 có mã QR chuyển ra mặt sau, app đọc thêm mã QR và so với 3 dòng MRZ xem có trùng nhau không.
3. Kiểm tra hạn sử dụng thẻ: nếu ngày hết hạn trên thẻ nhỏ hơn ngày hiện tại theo giờ Việt Nam, app chặn ngay và báo thẻ đã hết hạn.
4. Đối khớp mặt trước với mặt sau: điện thoại so trực tiếp số 12 chữ số, ngày sinh, giới tính và họ tên (sau khi bỏ dấu tiếng Việt) giữa mặt trước ở Bước 1 với mặt sau ở Bước 2. Nếu ai đó chụp mặt trước thẻ của người A rồi lật mặt sau thẻ của người B, app phát hiện khác thẻ và chặn ngay.

Khi hai mặt đã khớp nhau hoàn toàn, điện thoại gửi số 12 chữ số, ngày sinh, ngày hết hạn và giới tính lên máy chủ (`POST /api/v1/cccd/sessions/:id/precheck`) trước khi cần quét NFC. Máy chủ tính mã trộn một chiều của số thẻ rồi tra ngay trong bảng `users`:

1. Nếu thẻ đã từng gắn cho một tài khoản khác, máy chủ trả lỗi `409 CCCD_ALREADY_USED` và dừng ngay ở Bước 2. Người dùng biết ngay thẻ đã dùng rồi mà không mất công loay hoay quét NFC và quét mặt.
2. Nếu thẻ đã quá hạn sử dụng, máy chủ trả lỗi `400 CCCD_EXPIRED` và dừng ngay.

### Bước 3: Áp thẻ đọc chip NFC và xác thực chữ ký điện tử trên máy chủ

Ở bước này, người dùng áp sát mặt sau thẻ CCCD vào lưng điện thoại trong khoảng 3 đến 5 giây. Điện thoại dùng thông tin MRZ vừa đọc ở Bước 2 làm chìa khóa mở kết nối bảo mật với chip (giao thức PACE hoặc BAC). Sau khi mở được chip, điện thoại đọc 5 phần dữ liệu trong chip:

1. `EF.DG1`: chứa thông tin văn bản chuẩn quốc tế (số thẻ, ngày sinh, ngày hết hạn, họ tên, giới tính).
2. `EF.DG2`: chứa ảnh chân dung gốc chất lượng cao được cơ quan công an ghi sẵn trong chip (thường nén theo chuẩn ảnh JPEG 2000).
3. `EF.SOD`: là tờ giấy chứng nhận chữ ký số của cả con chip. Bên trong có chứng thư số của đơn vị ký (`Document Signer`) và dấu vân tay số (mã băm) của từng phần `DG1`, `DG2`, `DG13`, `DG15`.
4. `EF.DG13` (nếu thẻ có): chứa thông tin cá nhân tiếng Việt mở rộng để đối chiếu bổ sung số 12 chữ số.
5. `EF.DG15` (nếu thẻ có): chứa khóa công khai của riêng con chip đó. Điện thoại gửi chuỗi 8 byte ngẫu nhiên mà máy chủ cấp ở lúc mở phiên xuống con chip và yêu cầu con chip tự ký trả lời (gọi là lệnh Active Authentication `doAA`).

Trước khi gửi lên mạng, điện thoại đối chiếu ngay 3 chiều giữa thông tin đọc từ chip với mặt trước ở Bước 1 và mặt sau ở Bước 2. Nếu người dùng chụp 2 mặt thẻ A nhưng đến lúc áp NFC lại lén đưa thẻ B vào, app chặn ngay trên điện thoại.

Khi 3 chiều đã khớp, điện thoại gửi dữ liệu chip kèm mảnh ảnh chân dung cắt từ mặt trước lên máy chủ (`POST /api/v1/cccd/sessions/:id/chip`). Máy chủ làm tuần tự 5 lớp kiểm tra:

1. Kiểm tra dấu vân tay số và chữ ký của chip (Passive Authentication): máy chủ tự băm lại từng gói `EF.DG1`, `EF.DG2`, `EF.DG13`, `EF.DG15` và so với danh sách dấu vân tay nằm trong `EF.SOD`. Nếu kẻ gian sửa dù chỉ một byte ngày sinh hay thay ảnh khuôn mặt khác vào `EF.DG2`, mã băm sẽ lệch ngay. Sau đó máy chủ kiểm tra chữ ký điện tử của `EF.SOD` bằng khóa công khai trong chứng thư số.
2. Chặn chứng thư tự ký và kiểm tra xuất xứ Việt Nam: máy chủ kiểm tra chứng thư trong `EF.SOD` phải thuộc Việt Nam (`C=VN`), không phải chứng thư cấp CA và tuyệt đối không được là chứng thư tự ký (`subject` trùng `issuer` hoặc tự xác minh được chính nó). Nếu người quản trị nạp thêm bộ chứng thư gốc CSCA Việt Nam qua biến cấu hình `CCCD_CSCA_PEM_PATH` (hỗ trợ cả file `.pem` và file ICAO Master List `.ml`), máy chủ kiểm tra luôn cả chuỗi tin cậy lên tận chứng thư gốc.
3. Kiểm tra chống sao chép và chống phát lại chip (Active Authentication): nếu `EF.SOD` trên chip có khai báo `EF.DG15` (hầu hết thẻ CCCD gắn chip Việt Nam đều có), máy chủ bắt buộc điện thoại phải gửi kèm `EF.DG15` và chữ ký trả lời hợp lệ trên đúng chuỗi 8 byte ngẫu nhiên của phiên hiện tại. Điện thoại không thể cố tình bỏ qua bước này để hạ thấp bảo mật. Máy chủ hỗ trợ xác minh cả chuẩn RSA ISO/IEC 9796-2 lẫn ECDSA.
4. Kiểm tra lại số thẻ không trùng trong cơ sở dữ liệu và còn hạn sử dụng.
5. So sánh ảnh chân dung mặt trước với ảnh chân dung gốc trong chip `EF.DG2`: máy chủ backend gọi sang dịch vụ nội bộ `ekyc-face` (chạy Docker ngay trên cùng VPS, không mở ra Internet). `ekyc-face` giải mã ảnh JPEG 2000 từ chip, chuyển cả ảnh mặt trước lẫn ảnh trong chip thành một chuỗi 512 con số đặc trưng khuôn mặt rồi đo độ giống nhau. Nếu ai đó dán ảnh người khác lên mặt trước thẻ thật rồi chụp, độ giống sẽ thấp và bị chặn ngay.

Nếu tất cả đều hợp lệ, máy chủ chỉ giữ lại duy nhất chuỗi 512 con số đại diện khuôn mặt của ảnh trong chip (`chipEmbedding`, nặng khoảng 2 KB) ở trong bộ nhớ RAM của phiên hiện tại, còn toàn bộ ảnh chụp mặt trước và ảnh `EF.DG2` đều bị xóa khỏi bộ nhớ ngay lúc đó.

### Bước 4: Quét khuôn mặt sống (Liveness) và so 1:1 với ảnh trong chip

Camera trước tự bật lên kèm khung hình bầu dục ở giữa màn hình. Điện thoại dùng ML Kit Face Detection theo dõi khuôn mặt theo thời gian thực để người dùng làm lần lượt 3 việc:

1. Động tác 1 theo lệnh ngẫu nhiên máy chủ giao: quay nhẹ đầu sang trái hoặc sang phải. Khi góc mặt quay đủ rõ và chỉ có đúng 1 khuôn mặt trong khung, điện thoại âm thầm chụp lại khung hình này (`challengeFrame`).
2. Động tác 2 theo lệnh ngẫu nhiên máy chủ giao: nhìn thẳng rồi nháy mắt hoặc mỉm cười.
3. Nhìn thẳng tự nhiên và giữ yên một giây: điện thoại kiểm tra mặt đã thẳng, mắt đã mở và ảnh đủ nét rồi tự chụp ảnh chính diện (`selfie`).

Điện thoại gửi cặp ảnh `selfie` và `challengeFrame` lên máy chủ (`POST /api/v1/cccd/sessions/:id/face`). Máy chủ chuyển sang dịch vụ nội bộ `ekyc-face` kiểm tra 4 điều:

1. Chất lượng ảnh chính diện: kiểm tra độ phân giải, độ nhòe vùng mặt, ánh sáng không quá tối hay bị lóa, chỉ có đúng 1 khuôn mặt, khuôn mặt không đứng quá xa và không bị cắt mép.
2. Chống gửi ảnh tĩnh hoặc đổi người giữa chừng: hai ảnh `selfie` và `challengeFrame` phải khác nhau thực sự về điểm ảnh (nếu ai dùng công cụ gửi hai lần cùng một tấm ảnh sẽ bị chặn ngay), và khuôn mặt trong hai ảnh phải là cùng một người (chặn trò nhờ chủ thẻ quay mặt xong đổi người khác vào chụp).
3. So khớp 1:1 với ảnh gốc trong chip CCCD: `ekyc-face` so chuỗi đặc trưng khuôn mặt của người đang đứng trước camera với chuỗi đặc trưng của ảnh trong chip `EF.DG2` đã lưu tạm ở Bước 3 (dùng mô hình `InsightFace buffalo_s` chạy hoàn toàn offline trên CPU của VPS). Nếu người dưới 18 tuổi mượn thẻ của anh chị để quét, điểm giống nhau sẽ không đạt ngưỡng và bị chặn ngay (mỗi phiên chỉ cho thử tối đa 3 lần).
4. Dọn sạch dữ liệu sinh trắc và cấp mã kết quả dùng 1 lần: khi khuôn mặt khớp, máy chủ lập tức xóa sạch phiên làm việc và chuỗi đặc trưng khuôn mặt khỏi RAM, rồi trả về cho ứng dụng một mã chứng nhận ngắn hạn (`cccdVerificationToken`, hiệu lực 5 phút, có mã định danh `jti` chỉ tiêu thụ được đúng một lần và gắn chặt với mục đích đăng ký hay xác thực tài khoản đang đăng nhập).

Cuối cùng, ứng dụng nộp mã `cccdVerificationToken` này vào API đăng ký (`POST /api/v1/auth/register`) hoặc API xác thực tài khoản (`POST /api/v1/me/cccd-verify`). Máy chủ kiểm tra chữ ký của mã, kiểm tra mã chưa từng bị dùng lại, rồi lưu 3 cột `birth_date`, `cccd_verified_at` và `cccd_hash` vào bảng `users`.

## 3. Dịch vụ nhận diện khuôn mặt `ekyc-face` hoạt động thế nào và có tốn phí không?

Ở bản `v1.12`, nhóm dùng một container Docker riêng tên là `ekyc-face` đặt trong thư mục `ekyc-face/` của mã nguồn và chạy trực tiếp trên VPS `18.143.100.43`.

Dịch vụ này viết bằng Python FastAPI, dùng sẵn thư viện mã nguồn mở `InsightFace` (gói mô hình nhẹ `buffalo_s`, chỉ giữ lại hai file ONNX là bộ tìm mặt `det_500m.onnx` và bộ nhận diện `w600k_mbf.onnx`), kết hợp OpenCV để đo độ nhòe/ánh sáng và thư viện Pillow + `libopenjp2` để giải mã ảnh JPEG 2000 nằm trong chip CCCD Việt Nam.

Cách chạy này có 4 lợi ích rõ ràng cho đồ án và vận hành thật:

1. Không tốn bất kỳ chi phí API tháng hay phí theo lượt gọi nào (0 đồng so với các dịch vụ cloud trả phí).
2. Toàn bộ ảnh chân dung và khuôn mặt không bao giờ rời khỏi máy chủ của rạp để gửi sang bên thứ ba.
3. Container `ekyc-face` không mở port ra ngoài Internet, chỉ nghe trên mạng nội bộ Docker và yêu cầu đúng mã bí mật `X-Internal-Secret` từ backend chính.
4. Container được giới hạn tối đa `768 MB` RAM và tách riêng khỏi tiến trình `api` chính. Thực tế đo trên VPS lúc đang chạy chỉ tốn khoảng `163 MB` RAM, VPS vẫn còn dư hơn `2.1 GB` RAM trống.

## 4. Bảng tổng hợp các tình huống lỗi và gian lận được chặn

| Tình huống thực tế hoặc cố tình gian lận | Chặn ở bước nào? | Cách hệ thống phát hiện và thông báo cho người dùng |
| --- | --- | --- |
| Chụp cái bàn, tờ giấy trắng, ảnh mờ rung tay, ảnh quá tối hoặc lóa bóng đèn | Bước 1 và Bước 2 (trên máy) | Đo độ phân giải, độ nhòe Laplacian, độ sáng trung bình và vùng cháy sáng; tìm từ khóa CCCD VN và ảnh chân dung. Báo rõ lý do (nhòe, tối, lóa, không thấy thẻ). |
| Chụp nhầm mặt sau ở bước mặt trước, hoặc chụp nhầm mặt trước ở bước mặt sau | Bước 1 và Bước 2 (trên máy) | Bước 1 thấy chuỗi `IDVNM` MRZ sẽ nhắc lật sang mặt trước; Bước 2 thấy mặt chân dung mà không có 3 dòng MRZ sẽ nhắc lật sang mặt sau. |
| Dùng mặt trước thẻ của người A ghép với mặt sau thẻ của người B | Bước 2 (trên máy) | So khớp 12 số định danh, ngày sinh, giới tính và họ tên giữa hai mặt. Chặn ngay và báo mặt trước với mặt sau không cùng một thẻ. |
| Thẻ CCCD đã từng dùng để xác thực cho một tài khoản khác | Bước 2 (`precheck`) và Bước 3 (`chip`) | Máy chủ băm 12 số thẻ và tra cột `cccd_hash` (có khóa duy nhất `UNIQUE`) trong PostgreSQL. Báo lỗi ngay ở Bước 2 để khách không mất công quét NFC. |
| Thẻ CCCD đã hết hạn sử dụng | Bước 2 (`precheck`) và Bước 3 (`chip`) | So ngày hết hạn với ngày hiện tại theo giờ Việt Nam (`UTC+7`). Chặn ngay với mã `CCCD_EXPIRED`. |
| Chụp 2 mặt thẻ A nhưng đến bước NFC lại áp thẻ B vào điện thoại | Bước 3 (trên máy và máy chủ) | Đối chiếu 3 chiều giữa chip `EF.DG1` với mặt trước và mặt sau đã chụp; máy chủ kiểm tra lại một lần nữa so với dữ liệu bước `precheck`. |
| Dùng thẻ dán ảnh giả lên mặt trước rồi quét chip thật | Bước 3 (`chip` + `ekyc-face`) | Máy chủ so khớp ảnh chân dung cắt từ mặt trước thẻ với ảnh gốc trong chip `EF.DG2` đã qua kiểm tra mã băm `EF.SOD`. Lệch mặt sẽ bị chặn (`FRONT_CHIP_FACE_MISMATCH`). |
| Kẻ gian sửa ngày sinh trong dữ liệu chip gửi lên máy chủ | Bước 3 (`chip`) | Mã băm của `EF.DG1` sẽ không khớp với danh sách mã băm đã ký trong `EF.SOD` (`CCCD_HASH_MISMATCH`). |
| Kẻ gian tự tạo chứng thư số `C=VN` giả để ký gói dữ liệu giả | Bước 3 (`chip`) | Máy chủ luôn chặn chứng thư tự ký (`CCCD_SELF_SIGNED_CERT`), chứng thư CA và hỗ trợ đối chiếu chuỗi chứng thư gốc CSCA Việt Nam. |
| Kẻ gian chép lén dữ liệu chip của người khác rồi gửi lại bằng tool (tấn công phát lại/clone) | Bước 3 (`chip`) | Máy chủ phát chuỗi 8 byte ngẫu nhiên mới cho từng phiên và bắt buộc con chip thật phải ký trả lời Active Authentication (`EF.DG15` + `doAA`). |
| Người dưới 18 tuổi mượn CCCD thật của anh/chị rồi tự đưa mặt mình lên quét | Bước 4 (`face` + `ekyc-face`) | Mô hình nhận diện khuôn mặt so 1:1 giữa khuôn mặt thật trước camera và ảnh trong chip `EF.DG2`. Không khớp sẽ báo lỗi và khóa phiên sau 3 lần thử sai. |
| Giơ ảnh tĩnh hoặc màn hình điện thoại khác lên trước camera | Bước 4 (trên máy và `ekyc-face`) | Phải làm đúng 2 động tác ngẫu nhiên (quay đầu + nháy mắt/cười) theo lệnh máy chủ; server kiểm tra thêm hai khung hình không trùng nhau và là cùng một người. |
| Dùng lại mã kết quả `cccdVerificationToken` cho tài khoản thứ hai hoặc sai mục đích | Khi bấm Tạo tài khoản / Lưu xác thực | Mã chỉ sống 5 phút, gắn cố định mục đích (`SIGNUP` hoặc `PROFILE_VERIFY`), gắn `userId` nếu đã đăng nhập, và mã `jti` bị tiêu thụ đúng 1 lần duy nhất (`CCCD_TOKEN_REPLAYED`). |

## 5. Bảo vệ quyền riêng tư: Hệ thống lưu gì và xóa gì?

| Loại dữ liệu | Có lưu vào cơ sở dữ liệu hay ổ cứng không? | Thời gian tồn tại |
| --- | --- | --- |
| Ảnh chụp mặt trước và mặt sau thẻ CCCD | Không | Xóa file tạm ngay sau khi điện thoại kiểm tra xong từng bước (vài giây). |
| Mảnh ảnh chân dung mặt trước và ảnh `EF.DG2` từ chip | Không | Chỉ nằm trong RAM vài giây để đối khớp ở Bước 3, sau đó ghi đè byte `0` và xóa. |
| Ảnh tự chụp khuôn mặt (`selfie`, `challengeFrame`) | Không | Chỉ nằm trong RAM vài giây ở Bước 4, không ghi log và không ghi đĩa. |
| Chuỗi 512 số đặc trưng khuôn mặt (`chipEmbedding`) | Không | Chỉ nằm tạm trong RAM máy chủ giữa Bước 3 và Bước 4 (tối đa 3 phút), xong Bước 4 là xóa ngay. |
| Số CCCD 12 chữ số dạng rõ | Không | Không bao giờ lưu số thật; chỉ lưu mã băm một chiều `cccd_hash` (HMAC-SHA256 có khóa bí mật của server). |
| Ngày sinh (`birth_date`) và thời điểm xác thực (`cccd_verified_at`) | Có (trên bảng `users`) | Lưu lâu dài để máy chủ tính tuổi `UTC+7` mỗi lần đặt vé. Toàn bộ database vẫn giữ đúng 10 bảng nghiệp vụ, không thêm bảng mới. |

Ngoài ra, màn hình quét CCCD trên Android bật cờ `FLAG_SECURE` để chặn chụp màn hình hoặc quay màn hình trong lúc chụp thẻ, và ứng dụng đặt `android:allowBackup="false"` để hệ điều hành không tự sao lưu dữ liệu phiên lên đám mây.

## 6. Bộ câu hỏi thường gặp khi giảng viên hoặc khách hàng hỏi

**Hỏi: Khách hàng không muốn đưa CCCD ngay khi đăng ký thì có dùng app được không?**
Đáp: Có. Khi đăng ký, khách có thể chọn mục quét sau trong tab Tài khoản. Lúc đó khách vẫn đăng nhập, xem lịch chiếu và đặt vé bình thường cho tất cả phim nhãn `P`. Khi nào muốn xem phim `K`, `T13`, `T16`, `T18`, khách chỉ cần bấm vào khung màu đỏ trong tab Tài khoản để xác thực một lần.

**Hỏi: Nếu hôm nay khách 17 tuổi 364 ngày, sang ngày mai đúng sinh nhật 18 tuổi thì có phải quét lại CCCD không?**
Đáp: Không cần. Máy chủ lưu ngày sinh gốc đọc từ chip CCCD và mỗi lần đặt vé đều dùng đồng hồ PostgreSQL quy đổi sang múi giờ Việt Nam (`UTC+7`) để tính tuổi hiện tại. Sang đúng 00:00:00 ngày sinh nhật theo giờ Việt Nam, tài khoản tự được tính là 18 tuổi và đặt được phim `T18` ngay (xử lý đúng cả người sinh ngày nhuận 29/02).

**Hỏi: Tại sao phải có thêm dịch vụ `ekyc-face` bằng Python mà không viết thẳng nhận diện khuôn mặt trong Node.js?**
Đáp: Có hai lý do kỹ thuật thực tế. Thứ nhất, ảnh chân dung lưu trong chip CCCD Việt Nam (`EF.DG2`) dùng định dạng ảnh JPEG 2000 (`.jp2`/`.j2k`), trong Python có sẵn thư viện `libopenjp2` giải mã chuẩn xác ngay lập tức. Thứ hai, chạy mô hình nhận diện khuôn mặt ONNX (`InsightFace buffalo_s`) trong một container riêng có giới hạn RAM giúp tách biệt hoàn toàn với backend chính: dù có nhiều người quét mặt cùng lúc, API đặt vé và thanh toán vẫn chạy ổn định, không bao giờ bị treo theo.

**Hỏi: Hệ thống có chứng thư gốc CSCA của Bộ Công An Việt Nam chưa?**
Đáp: Hiện tại máy chủ đã chặn toàn bộ chứng thư tự ký, chứng thư không thuộc Việt Nam (`C=VN`) và buộc chip thật ký trả lời Active Authentication (`EF.DG15` + `doAA`) chống sao chép. Đồng thời backend đã viết sẵn bộ đọc file chứng thư gốc `.pem` lẫn file ICAO Master List `.ml` cùng công cụ `backend/scripts/extract-vn-csca.mjs`. Khi có đủ bộ chứng thư CSCA gốc của các đời thẻ CCCD Việt Nam (2021 và 2024), chỉ cần gắn đường dẫn file vào biến môi trường `CCCD_CSCA_PEM_PATH` là bật kiểm tra chuỗi CSCA chặt ngay mà không cần sửa code.

**Hỏi: Tại sao một thẻ CCCD không được dùng cho hai tài khoản?**
Đáp: Nếu cho phép một thẻ dùng nhiều tài khoản, một người lớn có thể dùng CCCD của mình xác thực hộ cho nhiều tài khoản của trẻ em dưới tuổi quy định, hoặc lạm dụng mã giảm giá dành cho khách hàng mới (`FIRST50`). Vì vậy bảng `users` đặt ràng buộc duy nhất (`UNIQUE`) trên cột `cccd_hash`.

**Hỏi: Nhóm đã kiểm thử tới đâu? Còn phần nào cần test thêm bằng tay?**
Đáp: Toàn bộ phần logic mã hóa, giải mã chip, Active Authentication, phiên 4 bước, chất lượng ảnh và đối khớp hai mặt đã có kiểm thử tự động (`161/161` unit test backend, `105/105` unit test Android, smoke test giải mã JPEG 2000 + chạy `InsightFace buffalo_s` trên VPS và gọi thử API thật qua HTTPS). Phần cần kiểm thử thực tế thêm là cầm điện thoại Android thật có NFC và thẻ CCCD vật lý để quét trọn 4 bước ngoài đời thực (đặc biệt để đo góc ánh sáng, tốc độ đọc `EF.DG2` và độ nhạy của hai động tác quay đầu/nháy mắt trên nhiều dòng máy khác nhau).

## 7. Bản đồ nhanh mã nguồn cho thành viên trong nhóm

| Thành phần | Đường dẫn file | Nhiệm vụ chính |
| --- | --- | --- |
| Dịch vụ khuôn mặt nội bộ | `ekyc-face/app.py`, `ekyc-face/Dockerfile` | Giải mã ảnh chip `EF.DG2` (JPEG/JPEG 2000), kiểm tra chất lượng ảnh selfie, chống ảnh trùng và so khớp khuôn mặt 1:1 bằng `InsightFace buffalo_s`. |
| Xác thực mật mã CCCD | `backend/src/auth/cccd.ts` | Đọc `EF.DG1`, trích ảnh `EF.DG2`, kiểm tra chữ ký `EF.SOD`, chặn chứng thư tự ký, đọc CSCA `.pem`/`.ml`, xác minh Active Auth (`EF.DG15`) và kiểm tra hạn thẻ. |
| Quản lý phiên eKYC 4 bước | `backend/src/auth/cccd-session.service.ts`, `backend/src/auth/cccd.controller.ts` | Mở phiên 3 phút trong RAM, chạy 4 endpoint `/cccd/sessions*`, xóa dữ liệu sinh trắc và cấp mã `cccdVerificationToken` dùng 1 lần. |
| Gọi nội bộ `ekyc-face` | `backend/src/auth/ekyc-face.client.ts` | Gửi yêu cầu nội bộ kèm header `X-Internal-Secret` từ backend sang container `ekyc-face`. |
| Tính tuổi theo giờ Việt Nam | `backend/src/auth/age-policy.ts` | Tính tuổi theo múi giờ `Asia/Ho_Chi_Minh` (`UTC+7`), xử lý sinh nhật 00:00 và năm nhuận 29/02. |
| Trích xuất CSCA Việt Nam | `backend/scripts/extract-vn-csca.mjs` | Tiện ích dòng lệnh trích các chứng thư `C=VN` từ file ICAO Master List `.ml` ra định dạng `.pem`. |
| Kiểm tra ảnh thẻ trên Android | `N8_Cineplex/.../ui/nfc/CardImageValidator.kt` | Đo độ nhòe/sáng/lóa, kiểm tra đúng mặt thẻ, đọc QR 2021 và 2024, kiểm tra 4 chữ số MRZ và đối khớp 3 chiều. |
| Màn hình xác thực 4 bước Android | `N8_Cineplex/.../ui/nfc/CitizenIdNfcActivity.kt`, `.../data/CccdApi.kt` | Điều phối giao diện 4 bước chụp thẻ, đọc NFC + `doAA`, camera trước Liveness và nhận mã xác thực từ máy chủ. |
| Bộ kiểm thử tự động | `backend/tests/cccd.test.mjs`, `backend/tests/auth.test.mjs`, `N8_Cineplex/.../CardImageValidatorTest.kt`, `ekyc-face/tests/test_app.py` | Kiểm thử chất lượng ảnh, đối khớp mặt thẻ, giả mạo chữ ký, chống phát lại chip, thẻ hết hạn, thẻ trùng và quy tắc mở khóa theo tuổi. |
