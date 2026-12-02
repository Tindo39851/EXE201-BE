package com.gametrust.backend.controller;

import com.gametrust.backend.dto.platform.PublicReportSummary;
import com.gametrust.backend.repository.UserRepository;
import com.gametrust.backend.security.JwtAuthenticationFilter;
import com.gametrust.backend.security.JwtService;
import com.gametrust.backend.security.SecurityConfig;
import com.gametrust.backend.service.PlatformService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {ReputationController.class, AdminController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class})
class ReputationSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private JwtService jwtService;

    @MockBean
    private UserDetailsService userDetailsService;

    @MockBean
    private PlatformService platformService;

    @MockBean
    private UserRepository userRepository;

    @MockBean
    private MongoTemplate mongoTemplate;

    @Test
    void anonymousUser_GetsPublicSafeReportsWithoutReporterOrReason() throws Exception {
        when(platformService.getPublicReportSummaries()).thenReturn(List.of(
                new PublicReportSummary("#RPT_1001", "TOXICITY", "PLAYER", "USER_REPORT", "TOXIC_TARGET", "PENDING", "red")
        ));

        mockMvc.perform(get("/api/reputation/reports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("#RPT_1001"))
                .andExpect(jsonPath("$.data[0].user").value("TOXIC_TARGET"))
                .andExpect(content().string(not(containsString("reporter"))))
                .andExpect(content().string(not(containsString("reason"))))
                .andExpect(content().string(not(containsString("resolution"))));
    }

    @Test
    @WithMockUser(username = "member1", roles = "MEMBER")
    void regularUser_GetsPublicSafeReportsOnlyAndCannotAccessAdminReports() throws Exception {
        when(platformService.getPublicReportSummaries()).thenReturn(List.of(
                new PublicReportSummary("#RPT_1001", "TOXICITY", "PLAYER", "USER_REPORT", "TOXIC_TARGET", "PENDING", "red")
        ));

        mockMvc.perform(get("/api/reputation/reports"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("reporter"))))
                .andExpect(content().string(not(containsString("reason"))));

        mockMvc.perform(get("/api/admin/reports"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void adminUser_CanReadFullReportsIncludingReporterAndReason() throws Exception {
        when(platformService.getReports()).thenReturn(List.of(
                Map.of(
                        "id", "#RPT_1001",
                        "type", "TOXICITY",
                        "user", "TOXIC_TARGET",
                        "reporter", "whistleblower_01",
                        "reason", "Chửi bới đồng đội suốt trận",
                        "status", "PENDING"
                )
        ));

        mockMvc.perform(get("/api/admin/reports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].reporter").value("whistleblower_01"))
                .andExpect(jsonPath("$.data[0].reason").value("Chửi bới đồng đội suốt trận"));
    }

    @Test
    void anonymousUser_BlockedFromAdminMeAndWriteEndpoints() throws Exception {
        mockMvc.perform(get("/api/admin/reports"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/reputation/me"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/reputation/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"user\":\"target\",\"type\":\"TOXICITY\",\"reason\":\"toxic chat\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/reputation/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(username = "member1", roles = "MEMBER")
    void existingReputationEndpoints_WorkWithoutRegression() throws Exception {
        when(platformService.getMetrics()).thenReturn(Map.of("avgRepScore", 9.0, "totalReports", 1));
        when(platformService.getReviews()).thenReturn(List.of(Map.of("id", "rev_1", "stars", 5)));
        when(platformService.getTopPlayers()).thenReturn(List.of(Map.of("rank", 1, "name", "member1")));
        when(platformService.getMyReputation("member1")).thenReturn(Map.of("username", "member1", "reputationScore", 100));
        when(platformService.createReport(any(), eq("member1"))).thenReturn(Map.of("id", "#RPT_NEW", "status", "PENDING"));

        mockMvc.perform(get("/api/reputation/metrics")).andExpect(status().isOk());
        mockMvc.perform(get("/api/reputation/reviews")).andExpect(status().isOk());
        mockMvc.perform(get("/api/reputation/top-players")).andExpect(status().isOk());
        mockMvc.perform(get("/api/reputation/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("member1"));
        mockMvc.perform(post("/api/reputation/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"user\":\"target\",\"type\":\"TOXICITY\",\"reason\":\"toxic chat\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("#RPT_NEW"));
    }
}
