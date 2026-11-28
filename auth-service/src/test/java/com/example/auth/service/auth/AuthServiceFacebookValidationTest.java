package com.example.auth.service.auth;

import com.example.auth.client.FacebookClient;
import com.example.auth.dto.auth.FacebookLoginRequest;
import com.example.auth.dto.auth.FacebookUserProfile;
import com.example.auth.exception.OAuthAuthenticationException;
import com.example.auth.repository.AuthOAuthAccountRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.example.auth.service.auth.AuthTestData.facebookAccessTokenRequest;
import static com.example.auth.service.auth.AuthTestData.facebookProfile;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceFacebookValidationTest {

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthOAuthAccountRepository oAuthAccountRepository;
    @Mock private FacebookClient facebookClient;
    @Mock private JwtService jwtService;

    @InjectMocks private AuthService authService;

    private FacebookUserProfile fbProfile;

    @BeforeEach
    void setUp() {
        fbProfile = facebookProfile();
    }

    @Test
    @DisplayName("loginWithFacebook with missing code and token should throw OAuthAuthenticationException")
    void loginWithFacebook_MissingCredentials_ShouldThrowOAuthAuthenticationException() {
        FacebookLoginRequest request = FacebookLoginRequest.builder().build();

        assertThatThrownBy(() -> authService.loginWithFacebook(request))
                .isInstanceOf(OAuthAuthenticationException.class)
                .hasMessageContaining("Mã xác thực (code) hoặc accessToken Facebook là bắt buộc");
    }

    @Test
    void rejectsNullRequestBeforeCallingFacebook() {
        assertThatThrownBy(() -> authService.loginWithFacebook(null))
                .isInstanceOf(OAuthAuthenticationException.class)
                .hasMessage("Dữ liệu đăng nhập Facebook không hợp lệ.");

        verifyNoInteractions(facebookClient, oAuthAccountRepository, userRepository, jwtService);
    }

    @Test
    void rejectsBlankCodeAndAccessTokenBeforeCallingFacebook() {
        FacebookLoginRequest request = FacebookLoginRequest.builder().accessToken(" ").code(" ").build();

        assertThatThrownBy(() -> authService.loginWithFacebook(request))
                .isInstanceOf(OAuthAuthenticationException.class)
                .hasMessage("Mã xác thực (code) hoặc accessToken Facebook là bắt buộc.");

        verifyNoInteractions(facebookClient, oAuthAccountRepository, jwtService);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsMissingRedirectUriForAuthorizationCode(String redirectUri) {
        FacebookLoginRequest request = FacebookLoginRequest.builder()
                .code("facebook-code").redirectUri(redirectUri).build();

        assertThatThrownBy(() -> authService.loginWithFacebook(request))
                .isInstanceOf(OAuthAuthenticationException.class)
                .hasMessage("Redirect URI là bắt buộc khi sử dụng authorization code.");

        verifyNoInteractions(facebookClient, oAuthAccountRepository, jwtService);
    }

    @Test
    void propagatesFacebookClientFailureWithoutLinkingAccount() {
        OAuthAuthenticationException failure = new OAuthAuthenticationException("Facebook profile unavailable");
        when(facebookClient.getUserProfile("facebook-access")).thenThrow(failure);

        assertThatThrownBy(() -> authService.loginWithFacebook(facebookAccessTokenRequest()))
                .isSameAs(failure)
                .hasMessage("Facebook profile unavailable");

        verifyNoInteractions(oAuthAccountRepository, userRepository, jwtService);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void rejectsProfileWithoutFacebookUserId(String id) {
        fbProfile.setId(id);
        when(facebookClient.getUserProfile("facebook-access")).thenReturn(fbProfile);

        assertThatThrownBy(() -> authService.loginWithFacebook(facebookAccessTokenRequest()))
                .isInstanceOf(OAuthAuthenticationException.class)
                .hasMessage("Không thể nhận diện tài khoản Facebook hợp lệ.");

        verifyNoInteractions(oAuthAccountRepository, userRepository, jwtService);
    }

}
