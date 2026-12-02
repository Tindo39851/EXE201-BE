package com.gametrust.backend.service.impl;

import com.gametrust.backend.dto.auth.*;
import com.gametrust.backend.entity.EmailVerification;
import com.gametrust.backend.entity.RefreshToken;
import com.gametrust.backend.entity.Role;
import com.gametrust.backend.entity.User;
import com.gametrust.backend.exception.BadRequestException;
import com.gametrust.backend.exception.ResourceNotFoundException;
import com.gametrust.backend.exception.UnauthorizedException;
import com.gametrust.backend.repository.EmailVerificationRepository;
import com.gametrust.backend.repository.RefreshTokenRepository;
import com.gametrust.backend.repository.UserRepository;
import com.gametrust.backend.security.JwtService;
import com.gametrust.backend.security.UserPrincipal;
import com.gametrust.backend.service.AuthService;
import com.gametrust.backend.service.EmailService;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AuthServiceImpl implements AuthService {

    private static final SecureRandom OTP_RANDOM = new SecureRandom();
    private static final int MAX_AVATAR_IMAGE_BYTES = 204_800;
    private static final Pattern AVATAR_IMAGE_DATA_URL = Pattern.compile(
            "^data:image/(png|jpeg|jpg|webp|gif);base64,([A-Za-z0-9+/=\\r\\n]+)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Set<String> ALLOWED_AVATAR_PRESETS = Set.of(
            "bg-gt-cyan/20 border-gt-cyan text-gt-cyan",
            "bg-gt-magenta/20 border-gt-magenta text-gt-magenta",
            "bg-gt-yellow/20 border-gt-yellow text-gt-yellow",
            "bg-gt-green/20 border-gt-green text-gt-green",
            "bg-gt-purple/20 border-gt-purple text-gt-purple"
    );
    private static final Set<String> ALLOWED_AVATAR_DECORATIONS = Set.of(
            "none", "cyan-glow", "gold-crown", "magenta-pulse",
            "emerald-shield", "violet-prism", "crimson-blade"
    );

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final EmailVerificationRepository emailVerificationRepository;
    private final EmailService emailService;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final org.springframework.data.mongodb.core.MongoTemplate mongoTemplate;

    public AuthServiceImpl(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            EmailVerificationRepository emailVerificationRepository,
            EmailService emailService,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            org.springframework.data.mongodb.core.MongoTemplate mongoTemplate) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.emailVerificationRepository = emailVerificationRepository;
        this.emailService = emailService;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public AuthResponse register(RegisterRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        String cleanUsername = request.getUsername().trim();

        if (userRepository.existsByEmail(cleanEmail)) {
            throw new BadRequestException("An account with this email already exists");
        }

        if (userRepository.existsByUsername(cleanUsername)) {
            throw new BadRequestException("Username is already taken");
        }

        User user = new User(
                cleanUsername,
                cleanEmail,
                passwordEncoder.encode(request.getPassword()),
                Role.MEMBER
        );

        User savedUser = userRepository.save(user);

        return generateAuthResponse(savedUser);
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        String identifier = request.getEmailOrUsername().trim();

        User user = userRepository.findByEmailOrUsername(identifier.toLowerCase(), identifier)
                .orElseThrow(() -> new BadCredentialsException("Invalid username or password"));

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new BadCredentialsException("Invalid username or password");
        }

        if (!user.isActive()) {
            throw new UnauthorizedException("Your account has been deactivated. Please contact support.");
        }

        return generateAuthResponse(user);
    }

    @Override
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        String tokenStr = request.getRefreshToken();

        RefreshToken refreshToken = refreshTokenRepository.findByToken(tokenStr)
                .orElseThrow(() -> new UnauthorizedException("Invalid or expired refresh token"));

        if (!refreshToken.isValid()) {
            refreshTokenRepository.delete(refreshToken);
            throw new UnauthorizedException("Refresh token has expired or been revoked");
        }

        User user = userRepository.findById(refreshToken.getUserId())
                .orElseThrow(() -> new UnauthorizedException("Refresh token user no longer exists"));
        if (!user.isActive()) {
            throw new UnauthorizedException("Account is inactive");
        }

        // Token rotation: revoke old refresh token and issue a fresh pair
        refreshToken.setRevoked(true);
        refreshTokenRepository.save(refreshToken);

        return generateAuthResponse(user);
    }

    @Override
    public void logout(String refreshTokenStr) {
        if (refreshTokenStr != null && !refreshTokenStr.isBlank()) {
            refreshTokenRepository.findByToken(refreshTokenStr)
                    .ifPresent(token -> {
                        token.setRevoked(true);
                        refreshTokenRepository.save(token);
                    });
        }
    }

    @Override
    public UserResponse getCurrentUser(String username) {
        User user = userRepository.findByUsername(username)
                .or(() -> userRepository.findByEmail(username))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        return UserResponse.fromUser(user);
    }

    @Override
    public UserResponse updateProfile(String username, String avatarUrl) {
        return updateProfile(username, avatarUrl, null, false);
    }

    @Override
    public UserResponse updateProfile(String username, String avatarUrl, String avatarDecoration, boolean clearAvatar) {
        User user = userRepository.findByUsername(username)
                .or(() -> userRepository.findByEmail(username))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        org.springframework.data.mongodb.core.query.Update update = new org.springframework.data.mongodb.core.query.Update();
        boolean changed = false;

        if (clearAvatar) {
            update.unset("avatarUrl");
            user.setAvatarUrl(null);
            changed = true;
        } else if (avatarUrl != null) {
            String trimmed = avatarUrl.trim();
            if (trimmed.isEmpty()) {
                update.unset("avatarUrl");
                user.setAvatarUrl(null);
                changed = true;
            } else {
                String sanitized = sanitizeAvatarUrl(trimmed);
                update.set("avatarUrl", sanitized);
                user.setAvatarUrl(sanitized);
                changed = true;
            }
        }

        if (avatarDecoration != null) {
            String cleanDeco = avatarDecoration.trim().toLowerCase();
            if (cleanDeco.isEmpty() || "none".equals(cleanDeco)) {
                update.unset("avatarDecoration");
                user.setAvatarDecoration(null);
                changed = true;
            } else if (!ALLOWED_AVATAR_DECORATIONS.contains(cleanDeco)) {
                throw new BadRequestException("Khung viền ảnh đại diện không hợp lệ.");
            } else {
                update.set("avatarDecoration", cleanDeco);
                user.setAvatarDecoration(cleanDeco);
                changed = true;
            }
        }

        if (changed) {
            update.set("updatedAt", Instant.now());
            mongoTemplate.updateFirst(
                    org.springframework.data.mongodb.core.query.Query.query(
                            org.springframework.data.mongodb.core.query.Criteria.where("id").is(user.getId())),
                    update,
                    User.class
            );
            user.touch();
        }
        return UserResponse.fromUser(user);
    }

    private String sanitizeAvatarUrl(String trimmed) {
        if (ALLOWED_AVATAR_PRESETS.contains(trimmed)) {
            return trimmed;
        }
        Matcher matcher = AVATAR_IMAGE_DATA_URL.matcher(trimmed);
        if (!matcher.matches()) {
            throw new BadRequestException("Ảnh đại diện không hợp lệ (chỉ hỗ trợ PNG, JPG, WEBP, GIF hoặc màu khung mặc định).");
        }
        String base64Part = matcher.group(2);
        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64Part);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Dữ liệu ảnh đại diện base64 không hợp lệ.");
        }
        if (decoded.length == 0 || decoded.length > MAX_AVATAR_IMAGE_BYTES) {
            throw new BadRequestException("Ảnh đại diện vượt quá giới hạn 200KB.");
        }
        return trimmed;
    }

    @Override
    public void changePassword(String username, ChangePasswordRequest request) {
        User user = userRepository.findByUsername(username)
                .or(() -> userRepository.findByEmail(username))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
            throw new BadRequestException("Mật khẩu hiện tại không chính xác.");
        }
        if (passwordEncoder.matches(request.getNewPassword(), user.getPassword())) {
            throw new BadRequestException("Mật khẩu mới phải khác mật khẩu hiện tại.");
        }

        String encoded = passwordEncoder.encode(request.getNewPassword());
        Instant now = Instant.now();
        mongoTemplate.updateFirst(
                org.springframework.data.mongodb.core.query.Query.query(
                        org.springframework.data.mongodb.core.query.Criteria.where("id").is(user.getId())),
                new org.springframework.data.mongodb.core.query.Update()
                        .set("password", encoded)
                        .set("updatedAt", now),
                User.class
        );
        user.setPassword(encoded);
        user.touch();
        refreshTokenRepository.deleteAllByUserId(user.getId());
    }

    private AuthResponse generateAuthResponse(User user) {
        UserPrincipal principal = UserPrincipal.create(user);

        Map<String, Object> extraClaims = new HashMap<>();
        extraClaims.put("userId", user.getId().toString());
        extraClaims.put("role", user.getRole().name());
        extraClaims.put("email", user.getEmail());

        String accessToken = jwtService.generateAccessToken(principal, extraClaims);
        String refreshTokenString = jwtService.generateRefreshToken(user.getUsername());

        // Store refresh token with expiry
        Instant expiresAt = Instant.now().plusMillis(jwtService.getRefreshExpiration());
        RefreshToken refreshToken = new RefreshToken(user.getId(), refreshTokenString, expiresAt);
        refreshTokenRepository.save(refreshToken);

        return new AuthResponse(
                accessToken,
                refreshTokenString,
                jwtService.getExpiration(),
                UserResponse.fromUser(user)
        );
    }

    @Override
    public void sendRegistrationOtp(SendOtpRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        String cleanUsername = request.getUsername().trim();

        if (userRepository.existsByEmail(cleanEmail) || userRepository.existsByUsername(cleanUsername)) {
            throw new BadRequestException("Thông tin đăng ký (email hoặc username) đã được sử dụng. Vui lòng kiểm tra lại.");
        }

        // Rate limit: Kiểm tra xem mã OTP gần nhất có được gửi trong vòng 60 giây qua không
        java.util.Optional<EmailVerification> existingVerification = emailVerificationRepository
                .findTopByEmailOrderByCreatedAtDesc(cleanEmail);
        if (existingVerification.isPresent()) {
            EmailVerification prev = existingVerification.get();
            if (prev.getLastSentAt() != null && Instant.now().isBefore(prev.getLastSentAt().plusSeconds(60))) {
                long waitSeconds = 60 - java.time.Duration.between(prev.getLastSentAt(), Instant.now()).toSeconds();
                throw new BadRequestException("Vui lòng đợi " + Math.max(1, waitSeconds) + " giây trước khi yêu cầu mã OTP mới.");
            }
        }

        // Sinh mã OTP 6 chữ số ngẫu nhiên
        String otp = String.format("%06d", OTP_RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plusSeconds(300); // 5 phút

        // Xóa mã OTP cũ của email này nếu có
        emailVerificationRepository.deleteByEmail(cleanEmail);

        // Lưu mã OTP mới vào MongoDB
        emailVerificationRepository.save(new EmailVerification(cleanEmail, otp, expiresAt));

        // Gửi email chứa OTP. Nếu SMTP lỗi, rollback OTP để người dùng có thể thử lại ngay.
        try {
            emailService.sendOtpEmail(cleanEmail, cleanUsername, otp);
        } catch (RuntimeException exception) {
            emailVerificationRepository.deleteByEmail(cleanEmail);
            throw exception;
        }
    }

    @Override
    public AuthResponse verifyAndRegister(VerifyOtpRegisterRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        String cleanUsername = request.getUsername().trim();

        if (userRepository.existsByEmail(cleanEmail)) {
            throw new BadRequestException("Email đã được sử dụng bởi một tài khoản khác");
        }

        if (userRepository.existsByUsername(cleanUsername)) {
            throw new BadRequestException("Username đã tồn tại, vui lòng chọn tên khác");
        }

        EmailVerification verification = emailVerificationRepository
                .findTopByEmailOrderByCreatedAtDesc(cleanEmail)
                .orElseThrow(() -> new BadRequestException("Mã OTP không tồn tại hoặc đã hết hạn. Vui lòng bấm gửi lại mã."));

        if (verification.getExpiresAt().isBefore(Instant.now())) {
            emailVerificationRepository.deleteByEmail(cleanEmail);
            throw new BadRequestException("Mã OTP đã hết hạn (chỉ có hiệu lực trong 5 phút). Vui lòng gửi lại mã mới.");
        }

        // Brute-force protection: giới hạn tối đa 5 lần thử sai
        if (!verification.getOtp().equals(request.getOtp().trim())) {
            int attempts = verification.getFailedAttempts() + 1;
            verification.setFailedAttempts(attempts);
            if (attempts >= 5) {
                emailVerificationRepository.deleteByEmail(cleanEmail);
                throw new BadRequestException("Bạn đã nhập sai mã OTP quá 5 lần. Mã OTP đã bị hủy vì lý do bảo mật. Vui lòng bấm gửi lại mã mới.");
            }
            emailVerificationRepository.save(verification);
            throw new BadRequestException("Mã OTP không chính xác. Bạn còn " + (5 - attempts) + " lần thử.");
        }

        // OTP hợp lệ -> Xóa OTP
        emailVerificationRepository.deleteByEmail(cleanEmail);

        // Tạo tài khoản User chính thức
        User user = new User(
                cleanUsername,
                cleanEmail,
                passwordEncoder.encode(request.getPassword()),
                Role.MEMBER
        );

        User savedUser = userRepository.save(user);
        return generateAuthResponse(savedUser);
    }

    private static final String PASSWORD_RESET_KEY_PREFIX = "reset:";

    @Override
    public void sendPasswordResetOtp(ForgotPasswordRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        User user = userRepository.findByEmail(cleanEmail)
                .orElseThrow(() -> new BadRequestException("Không tìm thấy tài khoản nào đăng ký với email này."));

        if (!user.isActive()) {
            throw new BadRequestException("Tài khoản này đã bị vô hiệu hóa. Vui lòng liên hệ quản trị viên.");
        }

        String resetKey = PASSWORD_RESET_KEY_PREFIX + cleanEmail;
        java.util.Optional<EmailVerification> existingVerification = emailVerificationRepository
                .findTopByEmailOrderByCreatedAtDesc(resetKey);
        if (existingVerification.isPresent()) {
            EmailVerification prev = existingVerification.get();
            if (prev.getLastSentAt() != null && Instant.now().isBefore(prev.getLastSentAt().plusSeconds(60))) {
                long waitSeconds = 60 - java.time.Duration.between(prev.getLastSentAt(), Instant.now()).toSeconds();
                throw new BadRequestException("Vui lòng đợi " + Math.max(1, waitSeconds) + " giây trước khi yêu cầu mã OTP mới.");
            }
        }

        String otp = String.format("%06d", OTP_RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plusSeconds(300); // 5 phút

        emailVerificationRepository.deleteByEmail(resetKey);
        emailVerificationRepository.save(new EmailVerification(resetKey, otp, expiresAt));

        try {
            emailService.sendPasswordResetOtpEmail(cleanEmail, user.getUsername(), otp);
        } catch (RuntimeException exception) {
            emailVerificationRepository.deleteByEmail(resetKey);
            throw exception;
        }
    }

    @Override
    public void resetPassword(ResetPasswordRequest request) {
        String cleanEmail = request.getEmail().trim().toLowerCase();
        String resetKey = PASSWORD_RESET_KEY_PREFIX + cleanEmail;

        EmailVerification verification = emailVerificationRepository
                .findTopByEmailOrderByCreatedAtDesc(resetKey)
                .orElseThrow(() -> new BadRequestException("Mã OTP đặt lại mật khẩu không tồn tại hoặc đã hết hạn. Vui lòng yêu cầu mã mới."));

        if (verification.getExpiresAt().isBefore(Instant.now())) {
            emailVerificationRepository.deleteByEmail(resetKey);
            throw new BadRequestException("Mã OTP đã hết hạn (chỉ có hiệu lực trong 5 phút). Vui lòng gửi lại mã mới.");
        }

        if (!verification.getOtp().equals(request.getOtp().trim())) {
            int attempts = verification.getFailedAttempts() + 1;
            verification.setFailedAttempts(attempts);
            if (attempts >= 5) {
                emailVerificationRepository.deleteByEmail(resetKey);
                throw new BadRequestException("Bạn đã nhập sai mã OTP quá 5 lần. Mã OTP đã bị hủy vì lý do bảo mật. Vui lòng yêu cầu mã mới.");
            }
            emailVerificationRepository.save(verification);
            throw new BadRequestException("Mã OTP không chính xác. Bạn còn " + (5 - attempts) + " lần thử.");
        }

        User user = userRepository.findByEmail(cleanEmail)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tài khoản với email này."));

        if (!user.isActive()) {
            throw new BadRequestException("Tài khoản này đã bị vô hiệu hóa. Vui lòng liên hệ quản trị viên.");
        }

        emailVerificationRepository.deleteByEmail(resetKey);

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        user.touch();
        userRepository.save(user);

        // Thu hồi toàn bộ refresh token cũ để đảm bảo an toàn sau khi đổi mật khẩu
        refreshTokenRepository.deleteAllByUserId(user.getId());
    }
}
