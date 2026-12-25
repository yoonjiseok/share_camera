package com.sharecamera.report;

import com.sharecamera.auth.AuthInterceptor;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReportController {

    public record ReportRequest(UUID photoId, String reason) {}

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    @PostMapping("/v1/reports")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody ReportRequest request) {
        reportService.report(userId, request.photoId(), request.reason());
    }
}
