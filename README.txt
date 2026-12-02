COD Audio Studio v1.2 — Windows 10/11

MỚI Ở v1.2: chọn tốc độ 1× / 2× / 4× và kéo pitch từ -12 đến +12 nửa cung (chỉnh độc lập). Mặc định 2× / +12 như cũ.

ĐĂNG NHẬP SUNO: bấm "Đăng nhập bằng Chrome" → đăng nhập Google/Suno trong Chrome vừa mở → app tự chép đăng nhập và đóng Chrome.
(Google chặn đăng nhập trực tiếp trong cửa sổ của app.)

MỚI Ở v1.1: TỰ ĐỘNG UPLOAD LÊN SUNO (không cần API)
- App tự mở suno.com/create trong cửa sổ Suno của app, bấm Upload Audio, nạp file WAV,
  tick ô xác nhận, bấm Upload, rồi chuyển sang bài kế (nghỉ 8–15 giây giữa các bài).
- Dùng chính tài khoản Suno anh đăng nhập trong app. Không tạo bài hát mới, không tốn credit.
- Gặp captcha: app dừng, anh giải trong cửa sổ Suno, app tự chạy tiếp.
- Gặp chỗ app không nhận ra: app dừng, lưu ảnh chụp + log vào
  Music\COD Audio Studio\Output\_suno_logs, anh làm tay rồi bấm "Đã xong" hoặc "Bỏ qua bài này".
- Tuỳ chọn "Dừng sau bài đầu tiên để kiểm tra" (mặc định bật): kiểm tra bài 1 trên Suno rồi mới chạy tiếp.
- Nút "Upload lại các bài lỗi" để chạy lại riêng các bài chưa lên.

CÀI ĐẶT
- Dùng file cài đặt "COD Audio Studio Setup 1.1.0.exe", hoặc chạy thẳng bản portable.
- Chạy từ mã nguồn: cài Node.js LTS, chạy CAI_DAT.bat lần đầu, lần sau MO_APP.bat.

LẦN ĐẦU DÙNG
1. Bấm "Mở Suno trong ứng dụng" và đăng nhập. Nếu Google báo trình duyệt không an toàn,
   đăng nhập bằng Discord / Microsoft / số điện thoại / email.
2. Kéo thả tối đa 10 bài, tick ô xác nhận quyền sử dụng, bấm START.

LƯU Ý
- Suno đổi giao diện thì app có thể không tìm thấy nút: gửi file .png + .json trong _suno_logs để sửa.
- 2× / +12 là resampling thuần như bản cũ; các mức khác đổi cao độ bằng resample rồi bù tốc độ bằng atempo.
