package com.gametrust.backend.service;

import com.gametrust.backend.dto.auth.AuthResponse;
import com.gametrust.backend.dto.auth.ForgotPasswordRequest;
import com.gametrust.backend.dto.auth.LoginRequest;
import com.gametrust.backend.dto.auth.RegisterRequest;
import com.gametrust.backend.dto.auth.ResetPasswordRequest;
import com.gametrust.backend.dto.auth.SendOtpRequest;
import com.gametrust.backend.entity.EmailVerification;
import com.gametrust.backend.entity.Role;
import com.gametrust.backend.entity.User;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.repository.RefreshTokenRepository;
import com.gametrust.backend.repository.EmailVerificationRepository;
import com.gametrust.backend.repository.UserRepository;
import com.gametrust.backend.security.JwtService;
import com.gametrust.backend.service.impl.AuthServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private EmailVerificationRepository emailVerificationRepository;

    @Mock
    private EmailService emailService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtService jwtService;

    @InjectMocks
    private AuthServiceImpl authService;

    private User sampleUser;

    @BeforeEach
    void setUp() {
        sampleUser = new User("pro_gamer", "gamer@gametrust.gg", "encoded_password", Role.MEMBER);
        sampleUser.setId("66fdb9c110b4e62a8a11f001");
    }

    @Test
    void register_Success() {
        RegisterRequest request = new RegisterRequest("pro_gamer", "gamer@gametrust.gg", "secret123");

        when(userRepository.existsByEmail(anyString())).thenReturn(false);
        when(userRepository.existsByUsername(anyString())).thenReturn(false);
        when(passwordEncoder.encode(anyString())).thenReturn("encoded_password");
        when(userRepository.save(any(User.class))).thenReturn(sampleUser);
        when(jwtService.generateAccessToken(any(), any())).thenReturn("mock_access_token");
        when(jwtService.generateRefreshToken(anyString())).thenReturn("mock_refresh_token");
        when(jwtService.getExpiration()).thenReturn(900000L);
        when(jwtService.getRefreshExpiration()).thenReturn(604800000L);

        AuthResponse response = authService.register(request);

        assertNotNull(response);
        assertEquals("mock_access_token", response.getAccessToken());
        assertEquals("mock_refresh_token", response.getRefreshToken());
        assertEquals("pro_gamer", response.getUser().getUsername());
        verify(userRepository, times(1)).save(any(User.class));
    }

    @Test
    void register_EmailAlreadyExists_ThrowsBadRequestException() {
        RegisterRequest request = new RegisterRequest("pro_gamer", "existing@gametrust.gg", "secret123");

        when(userRepository.existsByEmail(anyString())).thenReturn(true);

        assertThrows(BadRequestException.class, () -> authService.register(request));
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void login_Success() {
        LoginRequest request = new LoginRequest("gamer@gametrust.gg", "secret123");

        when(userRepository.findByEmailOrUsername(anyString(), anyString())).thenReturn(Optional.of(sampleUser));
        when(passwordEncoder.matches("secret123", "encoded_password")).thenReturn(true);
        when(jwtService.generateAccessToken(any(), any())).thenReturn("mock_access_token");
        when(jwtService.generateRefreshToken(anyString())).thenReturn("mock_refresh_token");
        when(jwtService.getExpiration()).thenReturn(900000L);
        when(jwtService.getRefreshExpiration()).thenReturn(604800000L);

        AuthResponse response = authService.login(request);

        assertNotNull(response);
        assertEquals("mock_access_token", response.getAccessToken());
        assertEquals("pro_gamer", response.getUser().getUsername());
    }

    @Test
    void login_InvalidPassword_ThrowsBadCredentialsException() {
        LoginRequest request = new LoginRequest("gamer@gametrust.gg", "wrong_password");

        when(userRepository.findByEmailOrUsername(anyString(), anyString())).thenReturn(Optional.of(sampleUser));
        when(passwordEncoder.matches("wrong_password", "encoded_password")).thenReturn(false);

        assertThrows(BadCredentialsException.class, () -> authService.login(request));
    }

    @Test
    void sendRegistrationOtp_EmailFailure_RollsBackSavedOtp() {
        SendOtpRequest request = new SendOtpRequest("new_gamer", "new@gametrust.gg");
        when(userRepository.existsByEmail("new@gametrust.gg")).thenReturn(false);
        when(userRepository.existsByUsername("new_gamer")).thenReturn(false);
        when(emailVerificationRepository.findTopByEmailOrderByCreatedAtDesc("new@gametrust.gg"))
                .thenReturn(Optional.empty());
        doThrow(new BadRequestException("SMTP unavailable"))
                .when(emailService).sendOtpEmail(eq("new@gametrust.gg"), eq("new_gamer"), anyString());

        assertThrows(BadRequestException.class, () -> authService.sendRegistrationOtp(request));

        verify(emailVerificationRepository).save(any());
        verify(emailVerificationRepository, times(2)).deleteByEmail("new@gametrust.gg");
    }

    @Test
    void sendPasswordResetOtp_Success() {
        ForgotPasswordRequest request = new ForgotPasswordRequest("gamer@gametrust.gg");
        when(userRepository.findByEmail("gamer@gametrust.gg")).thenReturn(Optional.of(sampleUser));
        when(emailVerificationRepository.findTopByEmailOrderByCreatedAtDesc("reset:gamer@gametrust.gg"))
                .thenReturn(Optional.empty());

        authService.sendPasswordResetOtp(request);

        verify(emailVerificationRepository).deleteByEmail("reset:gamer@gametrust.gg");
        verify(emailVerificationRepository).save(any(EmailVerification.class));
        verify(emailService).sendPasswordResetOtpEmail(eq("gamer@gametrust.gg"), eq("pro_gamer"), anyString());
    }

    @Test
    void sendPasswordResetOtp_EmailFailure_RollsBackSavedOtp() {
        ForgotPasswordRequest request = new ForgotPasswordRequest("gamer@gametrust.gg");
        when(userRepository.findByEmail("gamer@gametrust.gg")).thenReturn(Optional.of(sampleUser));
        when(emailVerificationRepository.findTopByEmailOrderByCreatedAtDesc("reset:gamer@gametrust.gg"))
                .thenReturn(Optional.empty());
        doThrow(new BadRequestException("SMTP unavailable"))
                .when(emailService).sendPasswordResetOtpEmail(eq("gamer@gametrust.gg"), eq("pro_gamer"), anyString());

        assertThrows(BadRequestException.class, () -> authService.sendPasswordResetOtp(request));

        verify(emailVerificationRepository).save(any(EmailVerification.class));
        verify(emailVerificationRepository, times(2)).deleteByEmail("reset:gamer@gametrust.gg");
    }

    @Test
    void resetPassword_Success_UpdatesPasswordAndRevokesRefreshTokens() {
        ResetPasswordRequest request = new ResetPasswordRequest("gamer@gametrust.gg", "123456", "newSecret123");
        EmailVerification verification = new EmailVerification(
                "reset:gamer@gametrust.gg",
                "123456",
                java.time.Instant.now().plusSeconds(300)
        );
        when(emailVerificationRepository.findTopByEmailOrderByCreatedAtDesc("reset:gamer@gametrust.gg"))
                .thenReturn(Optional.of(verification));
        when(userRepository.findByEmail("gamer@gametrust.gg")).thenReturn(Optional.of(sampleUser));
        when(passwordEncoder.encode("newSecret123")).thenReturn("encoded_new_password");

        authService.resetPassword(request);

        assertEquals("encoded_new_password", sampleUser.getPassword());
        verify(emailVerificationRepository).deleteByEmail("reset:gamer@gametrust.gg");
        verify(userRepository).save(sampleUser);
        verify(refreshTokenRepository).deleteAllByUserId(sampleUser.getId());
    }

    @Test
    void resetPassword_WrongOtp_IncrementsAttemptsAndThrows() {
        ResetPasswordRequest request = new ResetPasswordRequest("gamer@gametrust.gg", "999999", "newSecret123");
        EmailVerification verification = new EmailVerification(
                "reset:gamer@gametrust.gg",
                "123456",
                java.time.Instant.now().plusSeconds(300)
        );
        when(emailVerificationRepository.findTopByEmailOrderByCreatedAtDesc("reset:gamer@gametrust.gg"))
                .thenReturn(Optional.of(verification));

        assertThrows(BadRequestException.class, () -> authService.resetPassword(request));

        assertEquals(1, verification.getFailedAttempts());
        verify(emailVerificationRepository).save(verification);
        verify(userRepository, never()).save(any(User.class));
    }
}
