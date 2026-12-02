package com.gametrust.backend.controller;

import com.gametrust.backend.dto.common.ApiResponse;
import com.gametrust.backend.dto.platform.PlatformRequests.TournamentRegistrationRequest;
import com.gametrust.backend.exception.UnauthorizedException;
import com.gametrust.backend.security.UserPrincipal;
import com.gametrust.backend.service.PlatformService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/tournaments")
public class TournamentController {
    private final PlatformService service;

    public TournamentController(PlatformService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> tournaments(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String game) {
        return ApiResponse.success(service.getTournaments(status, game));
    }

    @GetMapping("/my")
    public ApiResponse<List<Map<String, Object>>> myTournaments(
            @AuthenticationPrincipal UserPrincipal user) {
        if (user == null) {
            throw new UnauthorizedException("Vui lòng đăng nhập để xem lịch sử đăng ký giải đấu");
        }
        return ApiResponse.success(service.getMyTournaments(user.getId(), user.getUsername()));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> tournament(@PathVariable String id) {
        return ApiResponse.success(service.getTournament(id));
    }

    @GetMapping("/{id}/bracket")
    public ApiResponse<List<Map<String, Object>>> bracket(@PathVariable String id) {
        return ApiResponse.success(service.getBracket(id));
    }

    @PostMapping("/{id}/register")
    public ApiResponse<Map<String, Object>> register(
            @PathVariable String id,
            @Valid @RequestBody TournamentRegistrationRequest request,
            @AuthenticationPrincipal UserPrincipal user) {
        if (user == null) {
            throw new UnauthorizedException("Vui lòng đăng nhập để đăng ký tham gia giải đấu");
        }
        return ApiResponse.success(service.registerTournament(id, request, user.getId(), user.getUsername()));
    }
}
