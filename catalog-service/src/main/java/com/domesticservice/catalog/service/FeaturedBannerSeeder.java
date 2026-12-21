package com.domesticservice.catalog.service;

import com.domesticservice.catalog.repository.CatalogArtworkRepository;
import com.domesticservice.catalog.repository.CatalogArtworkRepository.Banner;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("!test")
public class FeaturedBannerSeeder {
    private static final Logger log = LoggerFactory.getLogger(FeaturedBannerSeeder.class);
    private static final String SEED_KEY = "featured_home_banners_v1";

    private record SeedSpec(String resource, String targetType, String title, String badge,
                            String description, String buttonLabel, String theme, int sortOrder) {}

    private static final List<SeedSpec> SPECS = List.of(
        new SeedSpec(
            "banners/banner-christmas.jpg",
            "CATALOG",
            "Giảm 30% đón Noel sạch bóng",
            "GIÁNG SINH AN LÀNH",
            "Nhập mã NOEL30 · Ưu đãi tổng vệ sinh & dọn nhà mùa lễ hội",
            "Săn ưu đãi ngay",
            "RED",
            1
        ),
        new SeedSpec(
            "banners/banner-ai-voice.jpg",
            "AI",
            "Nói để đặt lịch trong 30 giây",
            "TRỢ LÝ AI 24/7",
            "Tư vấn gói theo diện tích & ước lượng chi phí bằng giọng nói",
            "Thử AI ngay",
            "GREEN",
            2
        ),
        new SeedSpec(
            "banners/banner-cleanmaster.jpg",
            "CATALOG",
            "Nhân viên xác minh CCCD 100%",
            "CHUẨN CLEANMASTER",
            "Nhắn tin & gọi thoại trong đơn · Thanh toán payOS minh bạch",
            "Khám phá dịch vụ",
            "NAVY",
            3
        )
    );

    private final CatalogArtworkRepository repository;
    private final CatalogArtworkService artwork;

    public FeaturedBannerSeeder(CatalogArtworkRepository repository, CatalogArtworkService artwork) {
        this.repository = repository;
        this.artwork = artwork;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void seedIfNeeded() {
        if (!repository.claimSeedFlag(SEED_KEY)) {
            return;
        }
        for (SeedSpec spec : SPECS) {
            ClassPathResource file = new ClassPathResource(spec.resource());
            if (!file.exists()) {
                log.warn("Missing seed banner asset {}", spec.resource());
                continue;
            }
            try {
                byte[] bytes = file.getContentAsByteArray();
                String imageUrl = artwork.storeRawJpeg(bytes);
                repository.saveBanner(new Banner(
                    0,
                    null,
                    spec.targetType(),
                    spec.title(),
                    spec.badge(),
                    spec.description(),
                    spec.buttonLabel(),
                    spec.theme(),
                    "HERO",
                    imageUrl,
                    spec.sortOrder(),
                    true
                ));
            } catch (IOException ex) {
                log.warn("Could not seed featured banner {}: {}", spec.title(), ex.getMessage());
            }
        }
        log.info("Seeded {} featured promotional banners into home_banners.", SPECS.size());
    }
}
