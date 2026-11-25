package com.domesticservice.identity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
public class EmailNotificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationService.class);

    private final ObjectProvider<JavaMailSender> senders;
    private final String from;

    public EmailNotificationService(
            ObjectProvider<JavaMailSender> senders,
            @Value("${identity.mail.from:}") String from) {
        this.senders = senders;
        this.from = from;
    }

    public void sendStaffCredentials(String email, String password, String name) {
        log.info("Sending email to {} with password {}", email, password);
        JavaMailSender sender = senders != null ? senders.getIfAvailable() : null;
        if (sender == null || from == null || from.isBlank()) {
            return;
        }
        try {
            var message = new SimpleMailMessage();
            message.setFrom(from);
            message.setTo(email);
            message.setSubject("CleanMaster - Thông tin tài khoản Nhân viên chính thức");
            message.setText(
                    "Xin chào " + (name != null ? name : "bạn") + ",\n\n"
                    + "Chúc mừng bạn đã hoàn tất quy trình đánh giá và chính thức trở thành Đối tác Nhân viên của CleanMaster.\n"
                    + "Dưới đây là thông tin đăng nhập ứng dụng dành cho Nhân viên của bạn:\n"
                    + "- Email đăng nhập: " + email + "\n"
                    + "- Mật khẩu khởi tạo: " + password + "\n\n"
                    + "Vui lòng đăng nhập và đổi mật khẩu ngay sau lần truy cập đầu tiên.\n\n"
                    + "Trân trọng,\nĐội ngũ CleanMaster"
            );
            sender.send(message);
        } catch (Exception ex) {
            log.warn("Không thể gửi email thông tin tài khoản tới {}: {}", email, ex.getMessage());
        }
    }
}
