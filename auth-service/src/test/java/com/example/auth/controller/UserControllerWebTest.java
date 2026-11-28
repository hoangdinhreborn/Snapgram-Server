package com.example.auth.controller;

import com.example.auth.dto.auth.TwoFaEnableResponse;
import com.example.auth.dto.auth.TwoFaSetupResponse;
import com.example.auth.dto.user.BlockedUserResponse;
import com.example.auth.dto.user.NoteResponse;
import com.example.auth.dto.user.UserProfileResponse;
import com.example.auth.dto.user.UserSummaryDto;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.exception.TwoFaException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.service.AdminService;
import com.example.auth.service.EmailVerificationService;
import com.example.auth.service.TwoFaService;
import com.example.auth.service.UserService;
import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(UserController.class)
class UserControllerWebTest extends ControllerWebTestSupport {
    private static final String ME = USERS + "/me";
    private static final String TARGET_PATH = USERS + "/" + TARGET;

    @MockitoBean UserService users;
    @MockitoBean TwoFaService twoFa;
    @MockitoBean EmailVerificationService emails;
    @MockitoBean AdminService accounts;

    @Test
    void ownerCanReadAndPatchProfileWithAuthenticatedUuid() throws Exception {
        when(users.getMyProfile(ACTOR)).thenReturn(profile());
        when(users.updateProfile(eq(ACTOR), any())).thenReturn(profile());

        mvc.perform(member(get(ME))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ACTOR.toString()))
                .andExpect(jsonPath("$.username").value("maya"));
        mvc.perform(member(patch(ME).contentType(APPLICATION_JSON).content("{\"displayName\":\"Maya\"}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Maya"));

        verify(users).getMyProfile(ACTOR);
        verify(users).updateProfile(eq(ACTOR), argThat(body -> "Maya".equals(body.getDisplayName())));
    }

    @Test
    void protectedRoutesRejectAnonymousRequestsBeforeDelegation() throws Exception {
        mvc.perform(get(ME)).andExpect(status().isForbidden());
        mvc.perform(put(ME + "/password")).andExpect(status().isForbidden());
        mvc.perform(post(ME + "/2fa/setup")).andExpect(status().isForbidden());
        mvc.perform(post(TARGET_PATH + "/block")).andExpect(status().isForbidden());
        mvc.perform(get(TARGET_PATH + "/note")).andExpect(status().isForbidden());

        verifyNoInteractions(users, twoFa, emails, accounts);
    }

    @Test
    void publicProfileUsesOptionalViewerAndMapsMissingUser() throws Exception {
        when(users.getPublicProfile(null, "maya")).thenReturn(profile());
        when(users.getPublicProfile(ACTOR, "missing")).thenThrow(new UserNotFoundException("User missing"));

        mvc.perform(get(USERS + "/maya")).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("maya"));
        mvc.perform(member(get(USERS + "/missing"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));

        verify(users).getPublicProfile(null, "maya");
        verify(users).getPublicProfile(ACTOR, "missing");
    }

    @Test
    void publicSearchBindsQueryAndCapsPageSize() throws Exception {
        var pageable = PageRequest.of(1, 50);
        when(users.searchUsers(null, "maya", pageable))
                .thenReturn(new PageImpl<>(List.of(profile()), pageable, 51));

        mvc.perform(get(USERS + "/search").param("q", "maya").param("page", "1").param("size", "99"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].username").value("maya"))
                .andExpect(jsonPath("$.totalElements").value(51));

        verify(users).searchUsers(null, "maya", pageable);
    }

    @Test
    void searchRejectsUnparseableAndOutOfRangePagination() throws Exception {
        mvc.perform(get(USERS + "/search").param("page", "bad"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        mvc.perform(get(USERS + "/search").param("size", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        verifyNoInteractions(users);
    }

    @Test
    void oversizedSearchQueryIsRejectedByMethodValidation() throws Exception {
        mvc.perform(get(USERS + "/search").param("q", "a".repeat(51)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"))
                .andExpect(result -> assertThat(result.getResolvedException())
                        .isInstanceOf(ConstraintViolationException.class)
                        .hasMessageContaining("Search query must be at most 50 characters"));

        verifyNoInteractions(users);
    }

    @Test
    void batchBindsUuidListAndRejectsEmptyList() throws Exception {
        when(users.getUsersSummaryBatch(null, List.of(TARGET)))
                .thenReturn(List.of(UserSummaryDto.builder().id(TARGET.toString()).username("maya").build()));

        mvc.perform(post(USERS + "/batch").contentType(APPLICATION_JSON)
                        .content("{\"userIds\":[\"" + TARGET + "\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(TARGET.toString()));
        mvc.perform(post(USERS + "/batch").contentType(APPLICATION_JSON).content("{\"userIds\":[]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("userIds"));

        verify(users).getUsersSummaryBatch(null, List.of(TARGET));
        verifyNoMoreInteractions(users);
    }

    @Test
    void internalReadEndpointsBindQueryAndPathUuids() throws Exception {
        when(users.isMutuallyBlocked(ACTOR, TARGET)).thenReturn(true);
        when(users.getMutualBlockedUserIds(ACTOR)).thenReturn(List.of(TARGET));

        mvc.perform(get(USERS + "/internal/is-blocked").param("userA", ACTOR.toString())
                        .param("userB", TARGET.toString()))
                .andExpect(status().isOk()).andExpect(content().string("true"));
        mvc.perform(get(USERS + "/internal/mutual-blocks/" + ACTOR))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0]").value(TARGET.toString()));
        mvc.perform(get(USERS + "/internal/is-blocked").param("userA", "bad").param("userB", TARGET.toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        verify(users).isMutuallyBlocked(ACTOR, TARGET);
        verify(users).getMutualBlockedUserIds(ACTOR);
        verifyNoMoreInteractions(users);
    }

    @Test
    void authenticatedInternalRequestBindsExplicitAndDefaultBanReason() throws Exception {
        String path = USERS + "/internal/" + TARGET + "/ban";
        mvc.perform(admin(post(path).contentType(APPLICATION_JSON).content("{\"reason\":\"Policy violation\"}")))
                .andExpect(status().isNoContent());
        mvc.perform(admin(post(path))).andExpect(status().isNoContent());
        mvc.perform(admin(post(path).contentType(APPLICATION_JSON).content("{}")))
                .andExpect(status().isNoContent());

        verify(accounts).banUser(null, TARGET, "Policy violation");
        verify(accounts, times(2)).banUser(null, TARGET, "Vi phạm tiêu chuẩn cộng đồng");
    }

    @Test
    void updatesPrivacyAndActivityAndRecordsHeartbeat() throws Exception {
        when(users.updatePrivacy(eq(ACTOR), any())).thenReturn(UserProfileResponse.builder().privateAccount(true).build());
        when(users.updateActivityStatus(eq(ACTOR), any()))
                .thenReturn(UserProfileResponse.builder().showActivityStatus(false).build());

        mvc.perform(member(put(ME + "/privacy").contentType(APPLICATION_JSON).content("{\"privateAccount\":true}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.privateAccount").value(true));
        mvc.perform(member(put(ME + "/activity-status").contentType(APPLICATION_JSON)
                        .content("{\"showActivityStatus\":false}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.showActivityStatus").value(false));
        mvc.perform(member(post(ME + "/heartbeat"))).andExpect(status().isNoContent());

        verify(users).updatePrivacy(eq(ACTOR), argThat(body -> Boolean.TRUE.equals(body.getPrivateAccount())));
        verify(users).updateActivityStatus(eq(ACTOR), argThat(body -> Boolean.FALSE.equals(body.getShowActivityStatus())));
        verify(users).heartbeat(ACTOR);
    }

    @Test
    void changesPasswordAndRejectsShortReplacementBeforeService() throws Exception {
        mvc.perform(member(put(ME + "/password").contentType(APPLICATION_JSON)
                        .content("{\"currentPassword\":\"prior-password\",\"newPassword\":\"next-password\"}")))
                .andExpect(status().isNoContent());
        mvc.perform(member(put(ME + "/password").contentType(APPLICATION_JSON)
                        .content("{\"currentPassword\":\"prior-password\",\"newPassword\":\"short\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("newPassword"));

        verify(users).changePassword(eq(ACTOR), argThat(body -> "next-password".equals(body.getNewPassword())
                && "prior-password".equals(body.getCurrentPassword())));
        verifyNoMoreInteractions(users);
    }

    @Test
    void enablesAndDisablesTwoFactorForAuthenticatedUser() throws Exception {
        when(twoFa.setup(ACTOR)).thenReturn(TwoFaSetupResponse.builder().secret("fixture-secret").build());
        when(twoFa.enable(eq(ACTOR), any())).thenReturn(TwoFaEnableResponse.builder()
                .backupCodes(List.of("fixture-code")).build());

        mvc.perform(member(post(ME + "/2fa/setup"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value("fixture-secret"));
        mvc.perform(member(post(ME + "/2fa/enable").contentType(APPLICATION_JSON)
                        .content("{\"totpCode\":\"012345\"}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodes[0]").value("fixture-code"));
        mvc.perform(member(delete(ME + "/2fa/disable").contentType(APPLICATION_JSON)
                        .content("{\"backupCode\":\"fixture-code\"}")))
                .andExpect(status().isNoContent());

        verify(twoFa).setup(ACTOR);
        verify(twoFa).enable(eq(ACTOR), argThat(body -> "012345".equals(body.getTotpCode())));
        verify(twoFa).disable(eq(ACTOR), argThat(body -> "fixture-code".equals(body.getBackupCode())));
    }

    @Test
    void validatesTotpFormatAndMapsTwoFactorBusinessFailure() throws Exception {
        doThrow(new TwoFaException("Invalid backup code")).when(twoFa).disable(eq(ACTOR), any());

        mvc.perform(member(post(ME + "/2fa/enable").contentType(APPLICATION_JSON)
                        .content("{\"totpCode\":\"invalid\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("totpCode"));
        mvc.perform(member(delete(ME + "/2fa/disable").contentType(APPLICATION_JSON)
                        .content("{\"backupCode\":\"bad\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TWO_FA_INVALID"));

        verify(twoFa, never()).enable(any(), any());
    }

    @Test
    void bindsBlockTargetsAndListsBlockedUsersWithCappedPagination() throws Exception {
        var pageable = PageRequest.of(0, 50);
        when(users.getBlockedUsers(ACTOR, pageable)).thenReturn(new PageImpl<>(List.of(
                BlockedUserResponse.builder().userId(TARGET.toString()).username("blocked").build())));

        mvc.perform(member(post(TARGET_PATH + "/block"))).andExpect(status().isNoContent());
        mvc.perform(member(delete(TARGET_PATH + "/block"))).andExpect(status().isNoContent());
        mvc.perform(member(get(ME + "/blocks").param("size", "100"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].userId").value(TARGET.toString()));

        verify(users).blockUser(ACTOR, TARGET);
        verify(users).unblockUser(ACTOR, TARGET);
        verify(users).getBlockedUsers(ACTOR, pageable);
    }

    @Test
    void createsDeletesAndReadsNoteOrReturnsNoContent() throws Exception {
        NoteResponse note = NoteResponse.builder().id(TARGET.toString()).content("Out for lunch").build();
        when(users.upsertNote(eq(ACTOR), any())).thenReturn(note);
        when(users.getActiveNote(TARGET)).thenReturn(note).thenReturn(null);

        mvc.perform(member(post(ME + "/note").contentType(APPLICATION_JSON).content("{\"content\":\"Out for lunch\"}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").value("Out for lunch"));
        mvc.perform(member(delete(ME + "/note"))).andExpect(status().isNoContent());
        mvc.perform(member(get(TARGET_PATH + "/note"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(TARGET.toString()));
        mvc.perform(member(get(TARGET_PATH + "/note"))).andExpect(status().isNoContent());

        verify(users).upsertNote(eq(ACTOR), argThat(body -> "Out for lunch".equals(body.getContent())));
        verify(users).deleteNote(ACTOR);
        verify(users, times(2)).getActiveNote(TARGET);
    }

    @Test
    void rejectsInvalidSettingsBeforeCallingAnyServices() throws Exception {
        mvc.perform(member(patch(ME).contentType(APPLICATION_JSON).content("{\"website\":\"not-a-url\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("website"));
        mvc.perform(member(put(ME + "/privacy").contentType(APPLICATION_JSON).content("{}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("privateAccount"));
        mvc.perform(member(post(ME + "/note").contentType(APPLICATION_JSON)
                        .content("{\"content\":\"" + "a".repeat(61) + "\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("content"));
        mvc.perform(member(post(ME + "/email").contentType(APPLICATION_JSON).content("{\"newEmail\":\"bad\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(users, emails, twoFa, accounts);
    }

    @Test
    void requestsVerificationAndEmailChangeAndMapsCredentialRejection() throws Exception {
        String body = "{\"newEmail\":\"next@example.com\",\"currentPassword\":\"prior-password\"}";

        mvc.perform(member(post(ME + "/send-verification-email"))).andExpect(status().isAccepted());
        mvc.perform(member(post(ME + "/email").contentType(APPLICATION_JSON).content(body)))
                .andExpect(status().isAccepted());
        verify(emails).sendVerificationEmail(ACTOR);
        verify(emails).requestEmailChange(eq(ACTOR), argThat(request ->
                "next@example.com".equals(request.getNewEmail()) && "prior-password".equals(request.getCurrentPassword())));

        doThrow(new InvalidCredentialsException("Current password is incorrect"))
                .when(emails).requestEmailChange(eq(ACTOR), any());
        mvc.perform(member(post(ME + "/email").contentType(APPLICATION_JSON).content(body)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    private static UserProfileResponse profile() {
        return UserProfileResponse.builder().id(ACTOR.toString()).username("maya").displayName("Maya").build();
    }
}
