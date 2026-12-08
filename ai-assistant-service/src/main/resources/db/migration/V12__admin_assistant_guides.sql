ALTER TABLE ai_conversations ADD COLUMN audience VARCHAR(8) NOT NULL DEFAULT 'CUSTOMER'
    CHECK (audience IN ('CUSTOMER', 'ADMIN'));
CREATE UNIQUE INDEX ux_ai_conversations_active_admin ON ai_conversations(customer_id)
    WHERE audience='ADMIN' AND status='ACTIVE';
ALTER TABLE knowledge_documents ADD COLUMN audience VARCHAR(8) NOT NULL DEFAULT 'CUSTOMER'
    CHECK (audience IN ('CUSTOMER', 'ADMIN'));

CREATE TABLE admin_assistant_guides (
    document_id BIGINT PRIMARY KEY REFERENCES knowledge_documents(id),
    path TEXT NOT NULL CHECK (path ~ '^/admin/[a-z]+([?#][a-zA-Z0-9_=-]+)?$'),
    aliases TEXT NOT NULL
);

WITH guides(topic, title, path, aliases, content) AS (
    VALUES
    ('navigation', 'Tìm nhanh màn hình quản trị', '/admin/dashboard',
     'điều hướng|tìm nhanh|ctrl k|menu quản trị|mở phân hệ|lối tắt|phím tắt',
     'Bấm nút Tìm nhanh trên thanh đầu trang hoặc nhấn Ctrl+K. Gõ tên phân hệ, dùng phím mũi tên để chọn và Enter để mở. Bạn cũng có thể chọn phân hệ từ thanh bên.'),
    ('dashboard', 'Theo dõi trang Tổng quan', '/admin/dashboard',
     'tổng quan|dashboard|kpi tổng quan|đơn gần đây|chỉ số vận hành',
     'Mở Tổng quan để xem KPI, biểu đồ, đơn đặt gần đây và danh sách nhân viên. Chọn kỳ trên phần số liệu, rồi bấm chỉ số hoặc liên kết chi tiết để xem báo cáo hoặc đơn tương ứng. Khi có báo lỗi tải dữ liệu, dùng nút thử lại trên màn hình trước khi đối chiếu.'),
    ('inbox', 'Xử lý hộp thư thông báo', '/admin/dashboard',
     'hộp thư|chuông thông báo|việc cần xử lý|thông báo chưa đọc|đọc thông báo|inbox',
     'Bấm biểu tượng chuông ở thanh đầu trang. Lọc Chưa đọc, Cần xử lý hoặc Tất cả. Mở thông báo để tới đúng phân hệ, rồi xử lý bản ghi nghiệp vụ trong phân hệ đó. Đánh dấu đã đọc chỉ thay đổi trạng thái thông báo.'),
    ('profile', 'Tài khoản, hồ sơ và đăng xuất quản trị', '/admin/dashboard',
     'đăng nhập admin|đăng nhập quản trị|đăng xuất|logout|hồ sơ admin|ảnh đại diện quản trị|avatar|tài khoản quản trị',
     'Dùng tài khoản quản trị tại /admin/login. Trong cổng quản trị, mở ảnh đại diện để chỉnh hồ sơ theo các thao tác hiển thị, hoặc dùng nút Đăng xuất trên thanh đầu trang để kết thúc phiên.'),
    ('catalog', 'Tạo và chỉnh sửa dịch vụ hoặc danh mục', '/admin/services',
     'dịch vụ|danh mục|catalog|thêm dịch vụ|sửa dịch vụ|tạo danh mục|tắt dịch vụ|câu hỏi dịch vụ|cấu hình dịch vụ|ảnh dịch vụ|xóa danh mục',
     'Vào Dịch vụ, chọn tab Danh mục hoặc Dịch vụ. Thêm danh mục trước nếu cần, sau đó mở hoặc tạo dịch vụ, chọn danh mục và sửa nội dung, ảnh, mức hiển thị hoặc trường câu hỏi theo biểu mẫu. Bấm lưu rồi kiểm tra lại danh sách.'),
    ('packages', 'Cấu hình gói và dịch vụ bổ sung', '/admin/services',
     'gói dịch vụ|dịch vụ bổ sung|tiện ích bổ sung|addon|add on|package|giá gói|giá dịch vụ|tạo gói|đơn vị tính',
     'Vào Dịch vụ, chọn Gói dịch vụ hoặc Dịch vụ bổ sung. Chọn dịch vụ cha, điền tên, giá, đơn vị hoặc thông tin biểu mẫu yêu cầu, rồi lưu. Kiểm tra đúng dịch vụ cha trước khi sửa giá hoặc trạng thái.'),
    ('banner', 'Quản lý banner trang chủ', '/admin/services',
     'banner|banner quảng cáo|banner trang chủ|ảnh quảng cáo|đổi banner',
     'Vào Dịch vụ → Banner quảng cáo. Tạo hoặc mở banner cần sửa, cập nhật nội dung, hình ảnh và thiết lập hiển thị theo biểu mẫu rồi lưu. Mở trang chủ để kiểm tra banner đang được hiển thị.'),
    ('candidate-review', 'Tiếp nhận, phỏng vấn và duyệt ứng viên', '/admin/candidates',
     'ứng viên|tuyển dụng|duyệt ứng viên|duyệt hồ sơ|phỏng vấn|tiếp nhận hồ sơ|từ chối ứng viên|thêm ứng viên|kanban|hồ sơ lưu trữ',
     'Vào Ứng viên tuyển dụng. Mở hồ sơ ở cột Tiếp nhận để kiểm tra thông tin, hẹn phỏng vấn, duyệt hoặc từ chối theo thao tác hiện có. Hồ sơ đã từ chối hoặc đã cấp tài khoản nằm trong Lịch sử lưu trữ. Dùng nút thêm ứng viên khi cần nhập hồ sơ mới.'),
    ('candidate-provision', 'Đào tạo và cấp tài khoản nhân viên', '/admin/candidates',
     'cấp tài khoản nhân viên|cấp tài khoản|tạo tài khoản nhân viên|mở tài khoản nhân viên|cấp tài khoản staff|đào tạo ứng viên|học việc|hoàn tất đào tạo|onboarding|training',
     'Vào Ứng viên tuyển dụng và mở đúng hồ sơ. Hoàn tất bước hồ sơ rồi cập nhật bước Đào tạo. Khi ứng viên đủ điều kiện, dùng thao tác cấp tài khoản và kiểm tra hồ sơ trong mục Nhân viên sau khi hệ thống xác nhận.'),
    ('staff-profile', 'Quản lý hồ sơ và trạng thái nhân viên', '/admin/staff',
     'nhân viên|staff|hồ sơ nhân viên|khoá nhân viên|khóa nhân viên|tạm ngưng nhân viên|mở khóa nhân viên|cấp bậc|hạng nhân viên|điểm ban đầu',
     'Vào Nhân viên, tìm đúng tài khoản rồi mở Hồ sơ & Trạng thái. Sửa thông tin, cấp bậc hoặc trạng thái trong biểu mẫu. Khi tạm ngưng hoặc khóa, nhập lý do nếu biểu mẫu yêu cầu rồi bấm Lưu thay đổi.'),
    ('staff-coverage', 'Cấp quyền dịch vụ và khu vực cho nhân viên', '/admin/staff',
     'kỹ năng|khu vực hoạt động|vùng hoạt động|phường xã hoạt động|địa bàn nhân viên|quyền làm dịch vụ|cấp quyền dịch vụ|dịch vụ nhân viên',
     'Vào Nhân viên → mở hồ sơ → Kỹ năng & Khu vực. Tích các dịch vụ được phép thực hiện và phường/xã làm việc, rồi bấm Lưu thay đổi. Chỉ chọn dịch vụ nhân viên đủ điều kiện thực hiện.'),
    ('staff-kpi', 'Xem KPI và đề xuất thưởng nhân viên', '/admin/staff',
     'kpi nhân viên|kpi|thu nhập nhân viên|thống kê nhân viên|đề xuất thưởng|ghi nhận thưởng|thưởng kpi|đánh giá nhân viên',
     'Vào Nhân viên → mở hồ sơ → Thống kê. Xem đánh giá và thu nhập theo thông tin hệ thống. Chọn các hạng mục KPI đủ điều kiện và dùng Ghi nhận thưởng để gửi đề xuất. Đề xuất chờ duyệt ghi sổ trong Tài chính & Giao dịch.'),
    ('staff-violations', 'Ghi nhận vi phạm trong hồ sơ nhân viên', '/admin/staff',
     'ghi nhận vi phạm|lịch sử vi phạm|vi phạm nhân viên|vi phạm kỷ luật|chế tài nhân viên',
     'Vào Nhân viên → mở hồ sơ → Vi phạm & Kỷ luật. Chọn lý do, nhập hình thức xử lý và bấm Ghi nhận vi phạm để thêm vào bản chỉnh sửa. Bấm Lưu thay đổi ở cuối hồ sơ để gửi dữ liệu vận hành.'),
    ('customers', 'Tra cứu và đổi trạng thái khách hàng', '/admin/customers',
     'khách hàng|customer|khóa khách hàng|khóa tài khoản khách|mở khóa khách|lịch sử đặt của khách|hồ sơ khách|chi tiêu khách|đổi trạng thái khách',
     'Vào Khách hàng, tìm theo thông tin nhận diện hoặc lọc trạng thái. Mở chi tiết để xem hồ sơ và thông tin theo tài khoản. Muốn đổi trạng thái, chọn trạng thái được phép trong hồ sơ, bổ sung lý do nếu yêu cầu rồi lưu.'),
    ('bookings', 'Tra cứu đơn đặt dịch vụ và tiến độ', '/admin/bookings',
     'đơn đặt dịch vụ|đơn đặt|đơn hàng|booking|mã đơn|tiến độ đơn|trạng thái đơn|tìm đơn|xem đơn|lịch đặt',
     'Vào Đơn đặt dịch vụ. Tìm theo mã đơn hoặc dữ liệu trên danh sách, lọc Tất cả đơn, Đang xử lý & Thực hiện, Hoàn thành hoặc Đã hủy. Mở đúng đơn để xem lịch, người thực hiện, tiến độ và trạng thái thanh toán.'),
    ('dispatch', 'Theo dõi điều phối và nhân viên thực hiện', '/admin/bookings',
     'điều phối|phân công|gán nhân viên|đổi nhân viên|tìm nhân viên cho đơn|chờ nhân viên nhận|dispatch|mode a|mode b',
     'Vào Đơn đặt dịch vụ và mở đơn đang xử lý. Kiểm tra chế độ điều phối, người được phân công, trạng thái nhận việc và các mốc chờ. Dùng thao tác điều phối đang được hệ thống mở cho trạng thái của đơn.'),
    ('incidents', 'Xử lý sự cố, hủy đơn và kiểm tra hoàn tiền', '/admin/bookings#booking-incidents',
     'sự cố|sự cố đơn|sự cố đơn đặt dịch vụ|sự cố booking|hủy đơn|hủy đơn hoàn tiền|đơn có sự cố|xử lý sự cố|incident',
     'Vào Đơn đặt dịch vụ → Sự cố đơn. Mở đúng sự cố, kiểm tra mã đơn, lý do và bằng chứng, rồi chọn phương án hệ thống cho phép. Nếu yêu cầu hủy hoặc hoàn tiền, kiểm tra riêng trạng thái đơn và trạng thái tài chính sau khi lưu.'),
    ('promotions', 'Tạo, chỉnh sửa và tắt mã khuyến mãi', '/admin/promotions',
     'khuyến mãi|voucher|mã giảm giá|ưu đãi|promotion|mã khuyến mãi|tạo voucher|tắt voucher|hạn sử dụng voucher|lượt dùng mã',
     'Vào Khuyến mãi → Tạo mã khuyến mãi hoặc mở mã có sẵn. Điền mã, mức giảm, thời gian hiệu lực và các giới hạn trong biểu mẫu. Lưu rồi kiểm tra mã ở nhóm Đang diễn ra, Sắp diễn ra hoặc Hết hạn / Đã tắt và theo dõi số lượt dùng.'),
    ('ledger', 'Tra cứu sổ giao dịch và khoản hoàn tiền', '/admin/transactions?section=transactions',
     'tài chính|giao dịch|sổ giao dịch|lịch sử giao dịch|mã giao dịch|hoàn tiền|kiểm tra hoàn tiền|xuất giao dịch|csv|thanh toán dịch vụ',
     'Vào Tài chính & Giao dịch → Lịch sử giao dịch. Tìm theo mã giao dịch, mã đơn, tên hoặc số điện thoại, rồi lọc loại và trạng thái. Chọn Hoàn tiền khách hàng để kiểm tra khoản hoàn. Dùng Xuất danh sách để tải CSV theo bộ lọc đang chọn.'),
    ('withdrawal', 'Duyệt và đối soát yêu cầu rút tiền', '/admin/transactions?section=withdrawals',
     'rút tiền|rut tien|duyệt rút tiền|duyệt yêu cầu rút tiền|chuyển khoản rút tiền|chi tiền|payout|withdrawal|tài khoản ngân hàng|duyệt ngân hàng',
     'Vào Tài chính & Giao dịch → Rút tiền. Kiểm tra đúng yêu cầu, số tiền và thông tin người nhận, rồi duyệt hoặc từ chối theo trạng thái. Sau khi duyệt, dùng thao tác chuyển khoản hoặc tra soát đang khả dụng và kiểm tra kết quả trên cùng yêu cầu. Nếu kết quả chuyển chưa rõ, tra soát yêu cầu trước khi thực hiện lại.'),
    ('topup', 'Kiểm tra yêu cầu nạp tiền', '/admin/transactions?section=topups',
     'nạp tiền|nạp ví|topup|top up|ví nhân viên|yêu cầu nạp|duyệt nạp tiền|kiểm tra nạp tiền',
     'Vào Tài chính & Giao dịch → Nạp tiền. Lọc trạng thái rồi mở đúng yêu cầu để đối chiếu mã, số tiền và thông tin thanh toán. Dùng thao tác hệ thống cho phép và đọc trạng thái cập nhật trên yêu cầu.'),
    ('reconciliation', 'Đối soát tiền mặt, quyết toán và hóa đơn', '/admin/transactions?section=reconciliation',
     'đối soát|hóa đơn|hoá đơn|quyết toán|tiền mặt|xác nhận tiền mặt|thu tiền mặt|công nợ|reconciliation',
     'Vào Tài chính & Giao dịch → Đối soát & hóa đơn. Mở đúng đơn cần kiểm tra, đối chiếu thông tin thanh toán và phí. Với đơn tiền mặt, xác nhận thực nhận theo dữ liệu thực tế trước khi thực hiện quyết toán theo thao tác hệ thống hiển thị.'),
    ('finance-settings', 'Thiết lập chính sách tài chính', '/admin/transactions?section=settings',
     'thiết lập tài chính|cài đặt tài chính|chính sách tài chính|chính sách phí|phí nền tảng|cấu hình phí|tỷ lệ phí',
     'Vào Tài chính & Giao dịch → Thiết lập. Kiểm tra chính sách phí hiện hành, chỉnh các trường được phép rồi lưu. Xem lại cấu hình trước khi dùng cho các tác vụ đối soát hoặc quyết toán.'),
    ('adjustments', 'Duyệt ghi sổ khoản thưởng hoặc phạt', '/admin/transactions?section=withdrawals',
     'duyệt ghi sổ|ghi sổ thưởng|ghi sổ phạt|duyệt thưởng|duyệt phạt|điều chỉnh thu nhập|khoản điều chỉnh',
     'Vào Tài chính & Giao dịch → Rút tiền, cuộn đến Thưởng & phạt nhân viên. Kiểm tra nhân viên, loại và số tiền. Với khoản còn chờ, chọn Duyệt ghi sổ rồi kiểm tra trạng thái mới.'),
    ('reviews', 'Kiểm tra và xử lý đánh giá dịch vụ', '/admin/reviews#service-reviews',
     'đánh giá dịch vụ|đánh giá|review|sao đánh giá|ẩn đánh giá|duyệt đánh giá|khôi phục đánh giá|xử lý đánh giá',
     'Vào Đánh giá & Hỗ trợ → Đánh giá dịch vụ. Lọc theo mức sao hoặc trạng thái, mở đánh giá để xem đúng đơn và nội dung, rồi thực hiện thao tác ẩn hoặc hiển thị nếu có.'),
    ('support', 'Xử lý yêu cầu hỗ trợ và khiếu nại', '/admin/reviews',
     'hỗ trợ|khiếu nại|yêu cầu hỗ trợ|xử lý khiếu nại|phản hồi khách|ticket|phiếu hỗ trợ|liên hệ khách',
     'Vào Đánh giá & Hỗ trợ và mở mục yêu cầu hỗ trợ. Kiểm tra nội dung, người gửi và mã đơn liên quan. Cập nhật phản hồi hoặc trạng thái bằng các thao tác hiện có của yêu cầu, rồi kiểm tra lại danh sách.'),
    ('community', 'Quản lý bài đăng và báo cáo cộng đồng', '/admin/reviews',
     'cộng đồng|kiểm duyệt cộng đồng|báo cáo bình luận|bình luận vi phạm|duyệt bài cộng đồng|đăng bài cộng đồng|ẩn bài cộng đồng|chặn tài khoản cộng đồng|community',
     'Vào Đánh giá & Hỗ trợ, mở phân hệ Cộng đồng. Lọc bài Chờ duyệt, Đã công bố hoặc Đã ẩn. Mở bài để duyệt, ẩn hoặc đăng nội dung theo quyền. Với báo cáo bình luận, kiểm tra nội dung và chọn bỏ qua, xóa hoặc chặn theo quyết định xử lý.'),
    ('analytics', 'Lọc thống kê và xuất báo cáo PDF hoặc Excel', '/admin/analytics',
     'thống kê|báo cáo|doanh thu|biểu đồ|analytics|xuất báo cáo|xuất excel|excel|xlsx|pdf|xuất pdf|báo cáo doanh thu|mẫu excel',
     'Vào Thống kê & Báo cáo. Chọn kỳ và loại báo cáo, rồi mở chi tiết bằng Mở báo cáo & xuất tệp. Kiểm tra phạm vi và số liệu trong cửa sổ, sau đó chọn PDF, Excel hoặc Mẫu Excel.'),
    ('blog', 'Soạn, chỉnh sửa và xuất bản bài viết', '/admin/blog',
     'bài viết|blog|studio|tin tức|xuất bản|đăng bài viết|lưu nháp bài viết|soạn bài|trình soạn thảo',
     'Vào Bài viết & Studio, tạo bài mới hoặc mở bài cần chỉnh. Nhập nội dung, tiêu đề và ảnh theo biểu mẫu. Lưu nháp để tiếp tục chỉnh hoặc sử dụng thao tác xuất bản khi đã duyệt nội dung. Kiểm tra lại trạng thái trong danh sách.'),
    ('discipline', 'Quản lý lệnh và chính sách thưởng phạt', '/admin/discipline',
     'thưởng phạt|thưởng và phạt|chính sách thưởng phạt|kỷ luật|tạo lệnh thưởng|tạo lệnh phạt|thưởng hoàn thành ca|phạt nhân viên|lịch sử kỷ luật',
     'Vào Thưởng & Phạt. Mở mục chính sách để xem mức và điều kiện đang áp dụng. Dùng Tạo lệnh thưởng / phạt để ghi nhận một nghiệp vụ cụ thể. Kiểm tra mục Lịch sử & đối chiếu để xem trạng thái xử lý và lịch sử thiết lập.'),
    ('forgotten', 'Xử lý ca bị quên hoặc bỏ lỡ', '/admin/discipline',
     'quên đơn|phạt quên đơn|quên ca|bỏ ca|bỏ lỡ ca|khắc phục quên đơn|forgotten job|bỏ lỡ đơn',
     'Vào Thưởng & Phạt, tìm phần xử lý đơn bị quên. Kiểm tra mã đơn và người liên quan, rồi xem hoặc thực hiện phương án khắc phục được hệ thống mở. Tra mục lịch sử để đối chiếu trạng thái xử lý.'),
    ('knowledge', 'Quản lý tài liệu và thử tra cứu kho tri thức AI', '/admin/knowledge',
     'tri thức ai|kho tri thức|tài liệu ai|rag|knowledge|thử tra cứu|tìm tài liệu|lập chỉ mục|embedding|ollama|phiên bản tài liệu|duyệt tài liệu',
     'Vào Tri thức trợ lý AI. Mở hoặc tạo tài liệu, kiểm tra nguồn và nội dung rồi lưu. Duyệt để kích hoạt bản phù hợp. Dùng Lịch sử để đối chiếu phiên bản. Với kho dùng tìm kiếm ngữ nghĩa, kiểm tra trạng thái lập chỉ mục và thử câu hỏi mẫu sau khi tài liệu được duyệt.'),
    ('assistant', 'Hỏi Trợ lý AI Quản trị', '/admin/dashboard',
     'trợ lý admin|trợ lý quản trị|ai quản trị|cách hỏi ai|hỏi trợ lý|mở chat ai',
     'Bấm nút Trợ lý AI ở góc dưới của trang quản trị. Gõ thao tác cần làm bằng tiếng Việt có dấu hoặc không dấu. Câu trả lời hướng dẫn các bước và có nút mở màn hình tương ứng. Muốn biết số liệu hay trạng thái đang thay đổi, mở màn hình đó và kiểm tra bản ghi.')
), inserted AS (
    INSERT INTO knowledge_documents(title, source_uri, content, content_hash, approval_status, status, audience)
    SELECT title, 'cleanmaster:admin-guide/' || topic, content,
        encode(sha256(convert_to(content, 'UTF8')), 'hex'), 'APPROVED', 'ACTIVE', 'ADMIN'
    FROM guides
    RETURNING id, version, title, source_uri, content, content_hash, status, approval_status, updated_at
), revisions AS (
    INSERT INTO knowledge_document_revisions(document_id, version, title, source_uri, content, content_hash, status, approval_status, created_at)
    SELECT id, version, title, source_uri, content, content_hash, status, approval_status, updated_at FROM inserted
)
INSERT INTO admin_assistant_guides(document_id, path, aliases)
SELECT inserted.id, guides.path, guides.aliases FROM inserted
JOIN guides ON inserted.source_uri = 'cleanmaster:admin-guide/' || guides.topic;
