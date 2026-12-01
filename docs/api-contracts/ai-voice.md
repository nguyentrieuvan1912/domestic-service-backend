# Hiệu chỉnh bản nhận dạng giọng nói

`POST /api/v1/ai-assistant/voice/refinements` yêu cầu Bearer token của khách hàng.

Body là `{ "text": "bản nhận dạng" }`, tối đa 4000 ký tự và phải có nội dung.
Kết quả gồm `text`, `originalText` và `corrected`. Bản gốc được trả lại để khách đối chiếu.

Mobile gửi bản thu một lần sau khi dừng thu và điền ngay bản nhận dạng hợp lệ vào ô soạn. Hiệu đính chạy nền trong tối đa 4 giây và cập nhật bản nháp nếu người dùng chưa sửa, gửi hoặc bắt đầu bản thu khác. Ollama xét ngữ cảnh và tên dịch vụ từ Catalog để sửa lỗi gần âm và lỗi dính tiếng. Backend bảo vệ số, ngày giờ và từ phủ định khi chấp nhận hiệu đính. Khi không hiệu đính được, backend trả bản gốc với `corrected=false`.

Whisper nhận dạng trực tiếp tiếng Việt. Audio qua lọc tần số thấp, tần số cao và nhiễu nền đều. Cấu hình CUDA chạy Silero VAD trên CPU để kiểm tra có lời nói và cắt khoảng lặng ngoài hai đầu, rồi đưa phần âm thanh còn lại vào mô hình Large trên GPU. Bản thu PCM ngắn dùng ngữ cảnh căn theo thời lượng và bỏ tính xác suất nhận diện ngôn ngữ.

Endpoint không lưu hội thoại hay tạo đơn. Khách kiểm tra ô nhập và gửi tin nhắn qua luồng chat hiện có.
