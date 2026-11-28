package com.example.auth.service.admin;

import com.example.auth.dto.admin.AdminUserResponse;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.AdminDashboardService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminDashboardServiceTest {
    @Mock private AuthUserRepository users;
    @Mock private RoleService roles;
    @InjectMocks private AdminDashboardService service;

    @Test
    void aggregatesCountsUsingUtcTodayAndRollingWeekAndMapsRecentUsersInOrder() {
        AuthUser admin = user("administrator", Role.ADMIN);
        AuthUser member = user("member", null);
        admin.setEmailVerified(true);
        admin.setTwoFaEnabled(true);
        member.setBanned(true);
        member.setBanReason("spam");
        when(users.count()).thenReturn(20L);
        when(users.countByBannedFalse()).thenReturn(17L);
        when(users.countByBannedTrue()).thenReturn(3L);
        when(users.countByCreatedAtAfter(any(Instant.class))).thenReturn(2L, 8L);
        when(users.countByEmailVerifiedTrue()).thenReturn(12L);
        when(users.countByTwoFaEnabledTrue()).thenReturn(6L);
        when(users.findTop5ByOrderByCreatedAtDesc()).thenReturn(List.of(admin, member));
        when(roles.getUserRoles(admin.getId())).thenReturn(List.of("ADMIN", "USER"));
        when(roles.getUserRoles(member.getId())).thenReturn(List.of("USER"));
        Instant before = Instant.now();

        var stats = service.getDashboardStats();

        Instant after = Instant.now();
        assertThat(stats.getTotalUsers()).isEqualTo(20);
        assertThat(stats.getActiveUsers()).isEqualTo(17);
        assertThat(stats.getBannedUsers()).isEqualTo(3);
        assertThat(stats.getNewUsersToday()).isEqualTo(2);
        assertThat(stats.getNewUsersThisWeek()).isEqualTo(8);
        assertThat(stats.getEmailVerifiedUsers()).isEqualTo(12);
        assertThat(stats.getTwoFaEnabledUsers()).isEqualTo(6);
        var cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(users, times(2)).countByCreatedAtAfter(cutoff.capture());
        assertThat(cutoff.getAllValues().getFirst()).isIn(utcDayStart(before), utcDayStart(after));
        assertThat(cutoff.getAllValues().getLast())
                .isBetween(before.minus(Duration.ofDays(7)), after.minus(Duration.ofDays(7)));
        assertThat(stats.getRecentUsers()).extracting(AdminUserResponse::getUsername)
                .containsExactly("administrator", "member");
        var mappedAdmin = stats.getRecentUsers().getFirst();
        assertThat(mappedAdmin.getRoles()).containsExactly("ADMIN", "USER");
        assertThat(mappedAdmin.isEmailVerified()).isTrue();
        assertThat(mappedAdmin.isTwoFaEnabled()).isTrue();
        var mappedMember = stats.getRecentUsers().getLast();
        assertThat(mappedMember.getRole()).isEqualTo("USER");
        assertThat(mappedMember.isBanned()).isTrue();
        assertThat(mappedMember.getBanReason()).isEqualTo("spam");
    }

    @Test
    void returnsEmptyRecentListAndZeroCountsForAnEmptyRepository() {
        var stats = service.getDashboardStats();

        assertThat(stats.getTotalUsers()).isZero();
        assertThat(stats.getNewUsersToday()).isZero();
        assertThat(stats.getRecentUsers()).isEmpty();
        verifyNoInteractions(roles);
    }

    @Test
    void propagatesRepositoryFailureInsteadOfReturningEmptyStatistics() {
        var failure = new IllegalStateException("Database unavailable");
        when(users.count()).thenThrow(failure);

        assertThatThrownBy(service::getDashboardStats).isSameAs(failure);
        verifyNoInteractions(roles);
    }

    private static Instant utcDayStart(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static AuthUser user(String username, Role role) {
        var user = new AuthUser();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setRole(role);
        return user;
    }
}
