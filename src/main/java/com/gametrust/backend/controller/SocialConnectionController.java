package com.gametrust.backend.controller;

import com.gametrust.backend.dto.common.ApiResponse;
import com.gametrust.backend.dto.social.ConnectionRequests.RespondFriendRequest;
import com.gametrust.backend.dto.social.ConnectionRequests.SendDirectMessageRequest;
import com.gametrust.backend.security.UserPrincipal;
import com.gametrust.backend.service.SocialConnectionService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/connections")
public class SocialConnectionController {

    private final SocialConnectionService service;

    public SocialConnectionController(SocialConnectionService service) {
        this.service = service;
    }

    @GetMapping("/users/{userId}")
    public ApiResponse<Map<String, Object>> relationship(
            @PathVariable String userId,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success(service.getUserRelationship(userId, user));
    }

    @PostMapping("/requests/{userId}")
    public ApiResponse<Map<String, Object>> sendRequest(
            @PathVariable String userId,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success("Đã gửi lời mời kết bạn", service.sendFriendRequest(userId, user));
    }

    @PatchMapping("/requests/{requestId}")
    public ApiResponse<Map<String, Object>> respondRequest(
            @PathVariable String requestId,
            @Valid @RequestBody RespondFriendRequest request,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success("Đã xử lý lời mời kết bạn",
                service.respondToFriendRequest(requestId, request.action(), user));
    }

    @GetMapping("/requests")
    public ApiResponse<List<Map<String, Object>>> requests(@AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success(service.getFriendRequests(user));
    }

    @GetMapping("/friends")
    public ApiResponse<List<Map<String, Object>>> friends(@AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success(service.getFriends(user));
    }

    @DeleteMapping("/friends/{userId}")
    public ApiResponse<Void> removeFriend(
            @PathVariable String userId,
            @AuthenticationPrincipal UserPrincipal user) {
        service.removeFriend(userId, user);
        return ApiResponse.success("Đã xóa bạn bè", null);
    }

    @GetMapping("/conversations/{userId}/messages")
    public ApiResponse<List<Map<String, Object>>> messages(
            @PathVariable String userId,
            @RequestParam(defaultValue = "100") int limit,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success(service.getMessages(userId, limit, user));
    }

    @PostMapping("/conversations/{userId}/messages")
    public ApiResponse<Map<String, Object>> sendMessage(
            @PathVariable String userId,
            @Valid @RequestBody SendDirectMessageRequest request,
            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.success("Đã gửi tin nhắn", service.sendMessage(userId, request.content(), user));
    }
}
