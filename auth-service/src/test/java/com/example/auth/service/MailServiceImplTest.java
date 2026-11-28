package com.example.auth.service;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MailServiceImplTest {

    @Mock
    private JavaMailSender mailSender;

    @InjectMocks
    private MailServiceImpl mailService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(mailService, "frontendUrl", "http://localhost:3000");
        ReflectionTestUtils.setField(mailService, "fromEmail", "sender@example.com");
        ReflectionTestUtils.setField(mailService, "fromName", "Snapgram");
        ReflectionTestUtils.setField(mailService, "mailUsername", "sender@example.com");
        ReflectionTestUtils.setField(mailService, "mailPassword", "sample-app-password");
    }

    @Test
    @DisplayName("sendPasswordResetEmail should prepare MimeMessage and send via JavaMailSender")
    void sendPasswordResetEmail_ShouldPrepareAndSend() {
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);

        mailService.sendPasswordResetEmail("user@example.com", "sample-reset-token-xyz");

        verify(mailSender).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("sendVerificationEmail should prepare MimeMessage and send via JavaMailSender")
    void sendVerificationEmail_ShouldPrepareAndSend() {
        MimeMessage mimeMessage = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(mimeMessage);

        mailService.sendVerificationEmail("user@example.com", "sample-verify-token-xyz");

        verify(mailSender).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("ensureSenderConfigured with JavaMailSenderImpl should sanitize whitespace in password")
    void ensureSenderConfigured_WithJavaMailSenderImpl_ShouldStripWhitespace() {
        JavaMailSenderImpl impl = spy(new JavaMailSenderImpl());
        doNothing().when(impl).send(any(MimeMessage.class));
        MailServiceImpl serviceWithImpl = new MailServiceImpl(impl);
        ReflectionTestUtils.setField(serviceWithImpl, "mailUsername", "testuser@gmail.com");
        ReflectionTestUtils.setField(serviceWithImpl, "mailPassword", "abcd efgh ijkl mnop");

        serviceWithImpl.sendPasswordResetEmail("user@example.com", "token123");

        org.assertj.core.api.Assertions.assertThat(impl.getPassword()).isEqualTo("abcdefghijklmnop");
        org.assertj.core.api.Assertions.assertThat(impl.getUsername()).isEqualTo("testuser@gmail.com");
    }

    @Test
    @DisplayName("ensureSenderConfigured with missing credentials should abort without sending")
    void ensureSenderConfigured_WithMissingCredentials_ShouldAbort() {
        org.springframework.mail.javamail.JavaMailSenderImpl impl = mock(org.springframework.mail.javamail.JavaMailSenderImpl.class);
        MailServiceImpl serviceWithImpl = new MailServiceImpl(impl);
        ReflectionTestUtils.setField(serviceWithImpl, "mailUsername", "");
        ReflectionTestUtils.setField(serviceWithImpl, "mailPassword", "");

        serviceWithImpl.sendPasswordResetEmail("user@example.com", "token123");

        verify(impl, never()).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @CsvSource({
            "'https://app.example.com///', ' sender@gmail ', 'sender@gmail.com', true",
            ", sender, sender@gmail.com, false",
            ", ' ', noreply@snapgram.com, false"
    })
    void buildsPlainTextAndHtmlWithNormalizedSenderAndTokenLink(
            String frontend, String configuredSender, String expectedSender, boolean reset) throws Exception {
        ReflectionTestUtils.setField(mailService, "frontendUrl", frontend);
        ReflectionTestUtils.setField(mailService, "fromEmail", configuredSender);
        ReflectionTestUtils.setField(mailService, "mailUsername", null);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(message);

        if (reset) {
            mailService.sendPasswordResetEmail("user@example.com", "opaque-token");
        } else {
            mailService.sendVerificationEmail("user@example.com", "opaque-token");
        }

        verify(mailSender).send(message);
        message.saveChanges();
        assertThat(((InternetAddress) message.getFrom()[0]).getAddress()).isEqualTo(expectedSender);
        assertThat(((InternetAddress) message.getAllRecipients()[0]).getAddress()).isEqualTo("user@example.com");
        assertThat(message.getSubject()).contains(reset ? "đặt lại mật khẩu" : "Xác minh địa chỉ email");
        String base = frontend == null ? "http://localhost:3000" : "https://app.example.com";
        String url = base + (reset ? "/reset-password" : "/verify-email") + "?token=opaque-token";
        assertThat(body(message, "text/plain")).contains(url, reset ? "15 phút" : "24 giờ");
        assertThat(body(message, "text/html")).contains(url, reset ? "15 phút" : "24 giờ");
    }

    @Test
    void preservesPreconfiguredSenderCredentials() {
        JavaMailSenderImpl impl = spy(new JavaMailSenderImpl());
        impl.setUsername("already-configured@example.com");
        impl.setPassword("configured-test-password");
        doNothing().when(impl).send(any(MimeMessage.class));
        var serviceWithImpl = new MailServiceImpl(impl);
        ReflectionTestUtils.setField(serviceWithImpl, "mailUsername", "different@example.com");
        ReflectionTestUtils.setField(serviceWithImpl, "mailPassword", "different-test-password");

        serviceWithImpl.sendVerificationEmail("user@example.com", "token");

        assertThat(impl.getUsername()).isEqualTo("already-configured@example.com");
        assertThat(impl.getPassword()).isEqualTo("configured-test-password");
        verify(impl).send(any(MimeMessage.class));
    }

    @Test
    void verificationSkipsMessageCreationIfSmtpPasswordIsUnavailable() {
        JavaMailSenderImpl impl = mock(JavaMailSenderImpl.class);
        when(impl.getUsername()).thenReturn("configured@example.com");
        when(impl.getPassword()).thenReturn(" ");
        var serviceWithImpl = new MailServiceImpl(impl);

        serviceWithImpl.sendVerificationEmail("user@example.com", "token");

        verify(impl, never()).createMimeMessage();
        verify(impl, never()).send(any(MimeMessage.class));
    }

    @Test
    void malformedResetMessageDoesNotReachDelivery() throws Exception {
        MimeMessage message = spy(new MimeMessage(Session.getInstance(new Properties())));
        when(mailSender.createMimeMessage()).thenReturn(message);
        doThrow(new MessagingException("Cannot set subject")).when(message).setSubject(anyString(), anyString());

        assertThatCode(() -> mailService.sendPasswordResetEmail("user@example.com", "token"))
                .doesNotThrowAnyException();

        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void handlesDeliveryFailureWithoutRetrying(boolean reset) {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(mailSender.createMimeMessage()).thenReturn(message);
        doThrow(new MailSendException("SMTP unavailable")).when(mailSender).send(message);

        assertThatCode(() -> {
            if (reset) {
                mailService.sendPasswordResetEmail("user@example.com", "token");
            } else {
                mailService.sendVerificationEmail("user@example.com", "token");
            }
        }).doesNotThrowAnyException();

        verify(mailSender).send(message);
    }

    private static String body(Part part, String mimeType) throws Exception {
        if (part.isMimeType(mimeType)) {
            return (String) part.getContent();
        }
        if (part.getContent() instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                String content = body(multipart.getBodyPart(i), mimeType);
                if (content != null) {
                    return content;
                }
            }
        }
        return null;
    }
}
