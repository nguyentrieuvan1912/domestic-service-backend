# Rút tiền từ ví khách hàng

Các endpoint dưới `/api/v1/finance/customer/me/withdrawals` yêu cầu Bearer token vai trò CUSTOMER.

| Yêu cầu | Kết quả |
| --- | --- |
| `GET /options` | `minimum`, `maximum`, danh sách `banks` có thể nhận tiền và `lookupAvailable` |
| `POST /lookup` | Gửi `bankCode`, `accountNumber`. Trả `id` bản xác minh và `accountHolder` từ dịch vụ tra tên. |
| `POST /` | Gửi `amount`, `bankProofId`, `requestKey`. Dùng lại cùng khóa khi thử lại với dữ liệu giống nhau. |
| `GET /` | Lịch sử của khách hàng gồm mã yêu cầu, số tiền, trạng thái, tên người nhận, bốn số cuối và kết quả đối soát nếu có. |
| `POST /{id}/cancel` | Hủy yêu cầu đang `PENDING` và hoàn khoản giữ về số dư khả dụng. |

Bản xác minh chỉ dùng được để tạo yêu cầu của chính tài khoản đã tra trong 15 phút. Backend lưu yêu cầu và giữ tiền trong cùng giao dịch PostgreSQL. Admin xem yêu cầu qua endpoint duyệt và chi hiện có. Danh sách yêu cầu admin trả thêm `customerId` cho ví khách hàng. Các API báo cáo giao dịch trả `actorRole` để hiển thị đúng người nhận khoản chi.

Ví khách hàng trả thêm `reserved` và hai loại mục lịch sử `WITHDRAW_HOLD`, `WITHDRAW_RELEASE`. Khi admin từ chối hoặc nhà cung cấp xác nhận lệnh chi thất bại, hệ thống hoàn khoản giữ. Khi nhà cung cấp xác nhận chuyển tiền, hệ thống giảm khoản giữ và ghi sổ chi với tài khoản `CUSTOMER_PAYABLE`.
