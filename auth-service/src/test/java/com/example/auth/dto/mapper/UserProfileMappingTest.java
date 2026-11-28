package com.example.auth.dto.mapper;

import com.example.auth.dto.user.UserProfileResponse;
import com.example.auth.entity.Role;
import com.example.auth.repository.AuthBlockRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.example.auth.dto.mapper.MappingFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserProfileMappingTest {
    @Mock AuthUserRepository users;
    @Mock AuthUserRoleRepository roles;
    @Mock AuthBlockRepository blocks;
    @InjectMocks UserService service;

    @Test
    void ownerProjectionIncludesPrivateSettingsButNeverPasswordsOrTwoFactorSecrets() {
        var account = user();
        account.setPrivateAccount(true);
        account.setShowActivityStatus(false);
        account.setLastSeenAt(CREATED);
        account.setBio("Illustrator");
        when(users.findById(ID)).thenReturn(Optional.of(account));

        var json = JSON.valueToTree(service.getMyProfile(ID));

        assertThat(keys(json)).containsExactlyInAnyOrder("id", "username", "displayName", "avatarUrl", "role",
                "privateAccount", "verified", "createdAt", "bio", "email", "emailVerified", "twoFaEnabled",
                "showActivityStatus");
        assertThat(json.path("email").asText()).isEqualTo("maya@example.test");
        assertThat(json.path("bio").asText()).isEqualTo("Illustrator");
        assertThat(json.path("twoFaEnabled").asBoolean()).isTrue();
        assertThat(json.path("showActivityStatus").asBoolean()).isFalse();
    }

    @Test
    void privatePublicProfileOmitsContactDetailsAndOwnerOnlyBiography() {
        var account = user();
        account.setPrivateAccount(true);
        account.setShowActivityStatus(false);
        account.setBio("Illustrator");
        account.setWebsite("https://example.test");
        account.setPronouns("she/her");
        account.setCategory("Art");
        when(users.findByUsername("maya")).thenReturn(Optional.of(account));

        var json = JSON.valueToTree(service.getPublicProfile(null, "maya"));

        assertThat(keys(json)).containsExactlyInAnyOrder("id", "username", "displayName", "avatarUrl", "role",
                "privateAccount", "verified", "createdAt", "emailVerified", "twoFaEnabled", "showActivityStatus");
        assertThat(json.path("privateAccount").asBoolean()).isTrue();
        assertThat(json.path("emailVerified").asBoolean()).isFalse();
        assertThat(json.path("twoFaEnabled").asBoolean()).isFalse();
    }

    @Test
    void searchAndBatchUseLightweightProjectionsWithoutAccountDetails() {
        var account = user();
        account.setBio("Illustrator");
        var page = PageRequest.of(0, 3);
        when(users.searchActiveStandardUsers("maya", Role.USER, page)).thenReturn(new PageImpl<>(List.of(account)));
        when(users.findAllById(Set.of(ID))).thenReturn(List.of(account));

        var search = service.searchUsers("maya", page);
        UserProfileResponse profile = search.getContent().getFirst();
        var searchJson = JSON.valueToTree(profile);
        var batch = JSON.valueToTree(service.getUsersSummaryBatch(List.of(ID)));

        assertThat(keys(searchJson)).containsExactlyInAnyOrder("id", "username", "displayName", "avatarUrl", "role",
                "privateAccount", "verified", "createdAt", "emailVerified", "twoFaEnabled", "showActivityStatus");
        assertThat(searchJson.path("username").asText()).isEqualTo("maya");
        assertThat(batch.size()).isEqualTo(1);
        assertThat(keys(batch.get(0))).containsExactlyInAnyOrder("id", "username", "displayName", "avatarUrl",
                "role", "privateAccount", "verified");
        assertThat(batch.get(0).path("id").asText()).isEqualTo(ID.toString());
        assertThat(batch.get(0).path("role").asText()).isEqualTo("USER");
    }
}
