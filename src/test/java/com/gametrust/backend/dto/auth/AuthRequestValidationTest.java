package com.gametrust.backend.dto.auth;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthRequestValidationTest {

    @Test
    void registrationPasswordRequiresUppercaseAndSpecialCharacter() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            assertFalse(validator.validate(
                    new VerifyOtpRegisterRequest("player", "player@example.com", "Strong!1", "123456"))
                    .stream().anyMatch(v -> "password".equals(v.getPropertyPath().toString())));
            assertTrue(validator.validate(
                    new VerifyOtpRegisterRequest("player", "player@example.com", "weak!1", "123456"))
                    .stream().anyMatch(v -> "password".equals(v.getPropertyPath().toString())));
            assertTrue(validator.validate(
                    new VerifyOtpRegisterRequest("player", "player@example.com", "Weak123", "123456"))
                    .stream().anyMatch(v -> "password".equals(v.getPropertyPath().toString())));
        }
    }

    @Test
    void resetAndChangePasswordUseTheSamePolicy() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            assertTrue(validator.validate(
                    new ResetPasswordRequest("player@example.com", "123456", "weak!1"))
                    .stream().anyMatch(v -> "newPassword".equals(v.getPropertyPath().toString())));
            assertTrue(validator.validate(
                    new ChangePasswordRequest("Old!123", "Weak123"))
                    .stream().anyMatch(v -> "newPassword".equals(v.getPropertyPath().toString())));
            assertFalse(validator.validate(
                    new ChangePasswordRequest("Old!123", "Strong!1"))
                    .stream().anyMatch(v -> "newPassword".equals(v.getPropertyPath().toString())));
        }
    }
}
