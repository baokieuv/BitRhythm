package com.bit_rhythm.auth_service.auth;

import com.bit_rhythm.auth_service.admin.dto.request.ServiceClientRegisterRequest;
import com.bit_rhythm.auth_service.admin.dto.request.UpdateUserRolesRequest;
import com.bit_rhythm.auth_service.admin.dto.request.UpdateUserStatusRequest;
import com.bit_rhythm.auth_service.auth.dto.request.ChangePasswordRequest;
import com.bit_rhythm.auth_service.auth.dto.request.ForgotPasswordRequest;
import com.bit_rhythm.auth_service.auth.dto.request.LoginRequest;
import com.bit_rhythm.auth_service.auth.dto.request.RefreshTokenRequest;
import com.bit_rhythm.auth_service.auth.dto.request.RegisterRequest;
import com.bit_rhythm.auth_service.auth.dto.request.ResetPasswordRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.AssignPermissionsRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.CreatePermissionRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.CreateRoleRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.UpdatePermissionRequest;
import com.bit_rhythm.auth_service.rbac.dto.request.UpdateRoleRequest;
import com.bit_rhythm.auth_service.verification.dto.request.ResendVerificationRequest;
import com.bit_rhythm.auth_service.verification.dto.request.VerificationRequest;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bean-validation rules on request DTOs (these produce HTTP 400 through @Valid in the controllers). */
class RequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    private static final String PASSWORD_12 = "a".repeat(12);

    @BeforeAll
    static void init() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void close() {
        factory.close();
    }

    private static int violations(Object target) {
        return validator.validate(target).size();
    }

    // ---------------------------------------------------------------- RegisterRequest

    @Test
    void validRegisterRequestHasNoViolations() {
        assertEquals(0, violations(new RegisterRequest("alice", "alice@example.com", PASSWORD_12)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "ab", "x"})
    void usernameMustBeNonBlankAndAtLeast3Chars(String username) {
        assertTrue(violations(new RegisterRequest(username, "a@b.com", PASSWORD_12)) > 0);
    }

    @Test
    void usernameBoundaries() {
        assertEquals(0, violations(new RegisterRequest("abc", "a@b.com", PASSWORD_12)));
        assertEquals(0, violations(new RegisterRequest("a".repeat(80), "a@b.com", PASSWORD_12)));
        assertTrue(violations(new RegisterRequest("a".repeat(81), "a@b.com", PASSWORD_12)) > 0);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not-an-email", "missing@", "@missing.com", "   "})
    void emailMustBeValid(String email) {
        assertTrue(violations(new RegisterRequest("alice", email, PASSWORD_12)) > 0);
    }

    @Test
    void emailLongerThan254CharsIsRejected() {
        String longEmail = "a".repeat(250) + "@b.com";
        assertTrue(violations(new RegisterRequest("alice", longEmail, PASSWORD_12)) > 0);
    }

    @Test
    void passwordBoundaries() {
        assertTrue(violations(new RegisterRequest("alice", "a@b.com", "a".repeat(11))) > 0);
        assertEquals(0, violations(new RegisterRequest("alice", "a@b.com", "a".repeat(12))));
        assertEquals(0, violations(new RegisterRequest("alice", "a@b.com", "a".repeat(128))));
        assertTrue(violations(new RegisterRequest("alice", "a@b.com", "a".repeat(129))) > 0);
    }

    @Test
    void blankPasswordOfValidLengthIsRejected() {
        assertTrue(violations(new RegisterRequest("alice", "a@b.com", " ".repeat(12))) > 0);
    }

    @Test
    void nullPasswordIsRejected() {
        assertTrue(violations(new RegisterRequest("alice", "a@b.com", null)) > 0);
    }

    // ---------------------------------------------------------------- Login / Refresh / Verification

    @Test
    void loginRequiresIdentifierAndPassword() {
        assertEquals(0, violations(new LoginRequest("alice", "x")));
        assertTrue(violations(new LoginRequest("", "x")) > 0);
        assertTrue(violations(new LoginRequest("alice", " ")) > 0);
        assertTrue(violations(new LoginRequest(null, null)) >= 2);
    }

    @Test
    void refreshTokenRequestRequiresToken() {
        assertEquals(0, violations(new RefreshTokenRequest("t")));
        assertTrue(violations(new RefreshTokenRequest(null)) > 0);
        assertTrue(violations(new RefreshTokenRequest("  ")) > 0);
    }

    @Test
    void verificationRequestRequiresToken() {
        assertEquals(0, violations(new VerificationRequest("t")));
        assertTrue(violations(new VerificationRequest("")) > 0);
    }

    @Test
    void resendAndForgotRequireValidEmail() {
        assertEquals(0, violations(new ResendVerificationRequest("a@b.com")));
        assertTrue(violations(new ResendVerificationRequest("nope")) > 0);
        assertTrue(violations(new ResendVerificationRequest(null)) > 0);
        assertEquals(0, violations(new ForgotPasswordRequest("a@b.com")));
        assertTrue(violations(new ForgotPasswordRequest("nope")) > 0);
        assertTrue(violations(new ForgotPasswordRequest("")) > 0);
    }

    // ---------------------------------------------------------------- Password change / reset

    @Test
    void changePasswordRules() {
        assertEquals(0, violations(new ChangePasswordRequest("old", PASSWORD_12)));
        assertTrue(violations(new ChangePasswordRequest("", PASSWORD_12)) > 0);
        assertTrue(violations(new ChangePasswordRequest("old", "short")) > 0);
        assertTrue(violations(new ChangePasswordRequest("old", "a".repeat(129))) > 0);
        assertTrue(violations(new ChangePasswordRequest(null, null)) >= 2);
    }

    @Test
    void resetPasswordRules() {
        assertEquals(0, violations(new ResetPasswordRequest("tok", PASSWORD_12)));
        assertTrue(violations(new ResetPasswordRequest("", PASSWORD_12)) > 0);
        assertTrue(violations(new ResetPasswordRequest("tok", "short")) > 0);
    }

    // ---------------------------------------------------------------- RBAC / admin

    @Test
    void createRoleAndPermissionNeedNameAndPriority() {
        assertEquals(0, violations(new CreateRoleRequest("ADMIN", 1L, null)));
        assertTrue(violations(new CreateRoleRequest("", 1L, null)) > 0);
        assertTrue(violations(new CreateRoleRequest("ADMIN", null, null)) > 0);
        assertEquals(0, violations(new CreatePermissionRequest("read:x", 0L, "d")));
        assertTrue(violations(new CreatePermissionRequest(" ", 0L, "d")) > 0);
        assertTrue(violations(new CreatePermissionRequest("read:x", null, "d")) > 0);
    }

    @Test
    void updateRoleAndPermissionNeedNameAndPriority() {
        assertEquals(0, violations(new UpdateRoleRequest("ADMIN", 1L, null)));
        assertTrue(violations(new UpdateRoleRequest(null, 1L, null)) > 0);
        assertTrue(violations(new UpdateRoleRequest("ADMIN", null, null)) > 0);
        assertEquals(0, violations(new UpdatePermissionRequest("p", 1L, null)));
        assertTrue(violations(new UpdatePermissionRequest("", 1L, null)) > 0);
    }

    @Test
    void assignPermissionsRequiresList() {
        assertEquals(0, violations(new AssignPermissionsRequest(List.of())));
        assertTrue(violations(new AssignPermissionsRequest(null)) > 0);
    }

    @Test
    void updateUserRolesRequiresAtLeastOneRole() {
        assertEquals(0, violations(new UpdateUserRolesRequest(List.of(1L))));
        assertTrue(violations(new UpdateUserRolesRequest(List.of())) > 0);
        assertTrue(violations(new UpdateUserRolesRequest(null)) > 0);
    }

    @Test
    void updateUserStatusRequiresStatus() {
        assertTrue(violations(new UpdateUserStatusRequest(null)) > 0);
    }

    @Test
    void serviceClientRegisterRules() {
        assertEquals(0, violations(new ServiceClientRegisterRequest("svc", List.of(), List.of())));
        assertTrue(violations(new ServiceClientRegisterRequest("", List.of(), List.of())) > 0);
        assertTrue(violations(new ServiceClientRegisterRequest("svc", null, List.of())) > 0);
        assertTrue(violations(new ServiceClientRegisterRequest("svc", List.of(), null)) > 0);
    }
}
