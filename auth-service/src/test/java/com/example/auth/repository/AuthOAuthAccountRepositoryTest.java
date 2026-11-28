package com.example.auth.repository;

import com.example.auth.entity.AuthOAuthAccount;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.IncorrectResultSizeDataAccessException;

import java.util.UUID;

import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.*;

@PostgresRepositoryTest
class AuthOAuthAccountRepositoryTest {
    @Autowired AuthOAuthAccountRepository accounts;
    @Autowired RepositoryFixtures data;

    @Test
    void providerAndExternalIdFormAnExactCaseScopedKey() {
        var firstUser = data.user("maya").getId();
        var secondUser = data.user("other").getId();
        var facebook = save(firstUser, "FACEBOOK", "external-id");
        var google = save(secondUser, "GOOGLE", "external-id");
        data.flushAndClear();

        assertThat(accounts.findByProviderAndProviderUserId("FACEBOOK", "external-id")).get().satisfies(account -> {
            assertThat(account.getId()).isEqualTo(facebook.getId());
            assertThat(account.getUserId()).isEqualTo(firstUser);
            assertThat(account.getEmail()).isNull();
            assertThat(account.getCreatedAt()).isNotNull();
        });
        assertThat(accounts.findByUserIdAndProvider(secondUser, "GOOGLE")).get()
                .extracting(AuthOAuthAccount::getId).isEqualTo(google.getId());
        assertThat(accounts.findByUserIdAndProvider(secondUser, "FACEBOOK")).isEmpty();
        assertThat(accounts.existsByProviderAndProviderUserId("FACEBOOK", "external-id")).isTrue();
        assertThat(accounts.existsByProviderAndProviderUserId("facebook", "external-id")).isFalse();
    }

    @Test
    void rejectsDuplicateExternalIdentityForSameProviderAcrossUsers() {
        var first = data.user("maya").getId();
        var second = data.user("other").getId();
        save(first, "FACEBOOK", "external-id");

        assertSqlState("23505", () -> save(second, "FACEBOOK", "external-id"));
    }

    @Test
    void deletesLinkedIdentityWhenLocalUserIsDeleted() {
        var owner = data.user("maya");
        save(owner.getId(), "FACEBOOK", "external-id");

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(accounts.findByProviderAndProviderUserId("FACEBOOK", "external-id")).isEmpty();
    }

    @Test
    void ownerProviderLookupReportsNonUniqueResultForMultipleLegalLinks() {
        var owner = data.user("maya").getId();
        save(owner, "FACEBOOK", "first-id");
        save(owner, "FACEBOOK", "second-id");
        data.flushAndClear();

        assertThat(accounts.findByProviderAndProviderUserId("FACEBOOK", "first-id")).isPresent();
        assertThat(accounts.findByProviderAndProviderUserId("FACEBOOK", "second-id")).isPresent();
        assertThatThrownBy(() -> accounts.findByUserIdAndProvider(owner, "FACEBOOK"))
                .isInstanceOf(IncorrectResultSizeDataAccessException.class);
    }

    private AuthOAuthAccount save(UUID owner, String provider, String externalId) {
        return accounts.saveAndFlush(AuthOAuthAccount.builder()
                .userId(owner).provider(provider).providerUserId(externalId).build());
    }
}
