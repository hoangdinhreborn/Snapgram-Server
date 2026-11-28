package com.example.auth.controller;

import com.example.auth.dto.admin.AdminDashboardResponse;
import com.example.auth.dto.admin.AdminUserResponse;
import com.example.auth.service.AdminDashboardService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminDashboardController.class)
class AdminDashboardControllerWebTest extends ControllerWebTestSupport {
    private static final String STATS = ADMIN + "/dashboard/stats";

    @MockitoBean AdminDashboardService dashboard;

    @Test
    void returnsDashboardCountsAndRecentUsersForAdmin() throws Exception {
        when(dashboard.getDashboardStats()).thenReturn(AdminDashboardResponse.builder()
                .totalUsers(32).activeUsers(29).bannedUsers(3).newUsersToday(2).newUsersThisWeek(6)
                .emailVerifiedUsers(18).twoFaEnabledUsers(9)
                .recentUsers(List.of(AdminUserResponse.builder().id(TARGET).username("maya").build()))
                .build());

        mvc.perform(admin(get(STATS))).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalUsers").value(32))
                .andExpect(jsonPath("$.activeUsers").value(29))
                .andExpect(jsonPath("$.bannedUsers").value(3))
                .andExpect(jsonPath("$.newUsersToday").value(2))
                .andExpect(jsonPath("$.newUsersThisWeek").value(6))
                .andExpect(jsonPath("$.emailVerifiedUsers").value(18))
                .andExpect(jsonPath("$.twoFaEnabledUsers").value(9))
                .andExpect(jsonPath("$.recentUsers[0].id").value(TARGET.toString()))
                .andExpect(jsonPath("$.recentUsers[0].username").value("maya"));

        verify(dashboard).getDashboardStats();
    }

    @Test
    void rejectsRegularUserRequests() throws Exception {
        mvc.perform(member(get(STATS))).andExpect(status().isForbidden());

        verifyNoInteractions(dashboard);
    }

    @Test
    void staffDashboardFailureReturnsGenericErrorWithoutLeakingDetails() throws Exception {
        when(dashboard.getDashboardStats()).thenThrow(new IllegalStateException("database details"));

        mvc.perform(authenticated(get(STATS), "MODERATOR"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"));
    }
}
