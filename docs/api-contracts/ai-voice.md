# Hiệu chỉnh bản nhận dạng giọng nói

`POST /api/v1/ai-assistant/voice/refinements` yêu cầu Bearer token của khách hàng.

Body là `{ "text": "bản nhận dạng" }`, tối đa 4000 ký tự và phải có nội dung.
Kết quả gồm `text`, `originalText` và `corrected`. Bản gốc được trả lại để khách đối chiếu.

Mobile gửi bản thu một lần sau khi dừng thu và điền ngay bản nhận dạng hợp lệ vào ô soạn. Hiệu đính chạy nền trong tối đa 4 giây và cập nhật bản nháp nếu người dùng chưa sửa, gửi hoặc bắt đầu bản thu khác. Ollama xét ngữ cảnh và tên dịch vụ từ Catalog để sửa lỗi gần âm và lỗi dính tiếng. Backend bảo vệ số, ngày giờ và từ phủ định khi chấp nhận hiệu đính. Khi không hiệu đính được, backend trả bản gốc với `corrected=false`.

Cấu hình `compose.voice-gpu.yml` dùng Gipformer 68M trên CPU để chép lời và Whisper trên GPU để dự phòng. Khi chạy backend chỉ với CPU, thêm `-f compose.voice-vi.yml` để bật Gipformer. Mô hình được tải và kiểm tra SHA-256 khi build image. Dịch vụ đổi bản thu về PCM mono 16 kHz rồi dùng Silero để kiểm tra có lời nói. Gipformer nhận toàn bộ câu để giữ các âm nhỏ và khoảng nghỉ. Nếu Gipformer báo không có lời nói hoặc không đọc được audio, API trả 422. Nếu dịch vụ Gipformer lỗi hoặc hết thời gian chờ, AI Service gọi Whisper dự phòng.

Cấu hình Whisper riêng vẫn dùng bộ lọc nhiễu và nhận dạng tiếng Việt hiện có. Cả hai chạy trong mạng Docker nội bộ. Bộ nhận dạng Gipformer xử lý audio trong RAM và tmpfs, xóa tệp tạm sau khi giải mã và không gửi bản thu ra ngoài máy chủ.

Endpoint không lưu hội thoại hay tạo đơn. Khách kiểm tra ô nhập và gửi tin nhắn qua luồng chat hiện có.
