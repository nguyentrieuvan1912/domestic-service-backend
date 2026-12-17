package com.domesticservice.booking.service;

import com.domesticservice.booking.service.BookingOperationsService;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.domesticservice.booking.repository.PublicStaffStatisticsSqlRepository;

@Service()
public class PublicStaffStatisticsService {

    private final PublicStaffStatisticsSqlRepository repository;

    private final BookingOperationsService ops;

    private final ComplaintMediaService complaintMedia;

    public PublicStaffStatisticsService(PublicStaffStatisticsSqlRepository repository, BookingOperationsService ops) {
        this(repository, ops, null);
    }

    @Autowired
    public PublicStaffStatisticsService(PublicStaffStatisticsSqlRepository repository, BookingOperationsService ops,
                                        ComplaintMediaService complaintMedia) {
        this.repository = repository;
        this.ops = ops;
        this.complaintMedia = complaintMedia;
    }

    public List<Map<String, Object>> stats() {
        var items = repository.statsCountBookingAssignments();
        // Catalog list is paginated, so use the complete service read model through the service helper.
        var names = ops.services(null);
        for (var item : items) {
            var capabilities = repository.statsFindStaffServiceCapabilities(Long.class, item.get("staffId"));
            item.put("competencies", capabilities.stream().map(names::get).filter(Objects::nonNull).map(service -> Objects.toString(service.get("name"), "")).toList());
        }
        return items;
    }

    public List<Map<String, Object>> reviews(long id) {
        return repository.reviewsFindReviews(id).stream().map(r -> {
            r.put("images", complaintMedia == null ? List.of() : complaintMedia.presentImages(r.get("images")));
            return r;
        }).toList();
    }
}
