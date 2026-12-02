package com.gametrust.backend.controller;

import com.gametrust.backend.dto.common.ApiResponse;
import com.gametrust.backend.dto.platform.PlatformRequests.CreateFeedbackRequest;
import com.gametrust.backend.security.UserPrincipal;
import com.gametrust.backend.service.PlatformService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/feedback")
public class FeedbackController {

    private final PlatformService platformService;

    public FeedbackController(PlatformService platformService) {
        this.platformService = platformService;
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> submitFeedback(
            @Valid @RequestBody CreateFeedbackRequest request,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success(
                "Đã ghi nhận góp ý của bạn. Cảm ơn bạn đã đồng hành cùng GameTrust!",
                platformService.createFeedback(request, user.getUsername(), user.getId())
        );
    }
}
