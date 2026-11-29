package com.bit_rhythm.auth_service.config;

import com.bit_rhythm.auth_service.TestFixtures;
import com.bit_rhythm.auth_service.common.enums.UserEventType;
import com.bit_rhythm.auth_service.common.enums.UserStatus;
import com.bit_rhythm.auth_service.event.UserEventPublisher;
import com.bit_rhythm.auth_service.rbac.Permission;
import com.bit_rhythm.auth_service.rbac.PermissionRepository;
import com.bit_rhythm.auth_service.rbac.Role;
import com.bit_rhythm.auth_service.rbac.RoleRepository;
import com.bit_rhythm.auth_service.user.User;
import com.bit_rhythm.auth_service.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Bootstrap of the default roles, permissions and the SUPER_ADMIN account. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DefaultAdminInitializerTest {

    private static final Integer ND = TestFixtures.NOT_DELETED;

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private PermissionRepository permissionRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private UserEventPublisher eventPublisher;
    @Mock private TransactionTemplate transactionTemplate;

    private DefaultAdminInitializer initializer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AppProperties props = new AppProperties(Duration.ofHours(1), "v", "r",
                new AppProperties.Topics("n", "a"),
                new AppProperties.Admin("admin@example.com", "root", "Sup3r-secret"),
                new AppProperties.RateLimit(false, List.of()));
        initializer = new DefaultAdminInitializer(userRepository, roleRepository, permissionRepository,
                passwordEncoder, eventPublisher, transactionTemplate, props);

        when(permissionRepository.findByNameIgnoreCaseAndIsDeleted(anyString(), any())).thenReturn(Optional.empty());
        when(permissionRepository.findAll()).thenReturn(new ArrayList<>());
        when(permissionRepository.save(any(Permission.class))).thenAnswer(i -> i.getArgument(0));
        when(roleRepository.findByNameIgnoreCaseAndIsDeleted(anyString(), any())).thenReturn(Optional.empty());
        when(roleRepository.findAll()).thenReturn(new ArrayList<>());
        when(roleRepository.save(any(Role.class))).thenAnswer(i -> i.getArgument(0));
        when(passwordEncoder.encode("Sup3r-secret")).thenReturn("encoded");
        when(userRepository.findByEmailIgnoreCase("admin@example.com")).thenReturn(Optional.empty());
        doAnswer(inv -> {
            ((Consumer<TransactionStatus>) inv.getArgument(0)).accept(null);
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    private Map<String, Role> savedRoles() {
        ArgumentCaptor<Role> captor = ArgumentCaptor.forClass(Role.class);
        verify(roleRepository, atLeastOnce()).save(captor.capture());
        return captor.getAllValues().stream().collect(Collectors.toMap(Role::getName, r -> r, (a, b) -> b));
    }

    @Test
    void freshDatabaseGetsPermissionsRolesAndAnActiveVerifiedSuperAdmin() {
        initializer.createDefaultAdmin();

        // roles with their priorities (higher = more authority)
        Map<String, Role> roles = savedRoles();
        assertEquals(Set4.names(), roles.keySet());
        assertEquals(1000L, roles.get("SUPER_ADMIN").getPriority());
        assertEquals(500L, roles.get("ADMIN").getPriority());
        assertEquals(10L, roles.get("ARTIST").getPriority());
        assertEquals(1L, roles.get("USER").getPriority());
        assertTrue(roles.get("ARTIST").getPermissions().isEmpty());
        assertTrue(roles.get("USER").getPermissions().isEmpty());
        assertEquals(roles.get("ADMIN").getPermissions().size(), roles.get("SUPER_ADMIN").getPermissions().size());

        // permissions keep their lowercase names (hasAuthority is case-sensitive)
        List<String> permissionNames = roles.get("SUPER_ADMIN").getPermissions().stream().map(Permission::getName).toList();
        assertTrue(permissionNames.containsAll(List.of(
                "read:admin:roles", "write:admin:roles", "delete:admin:roles",
                "read:admin:users", "write:admin:users", "delete:users",
                "write:internal:role_assignments",
                "read:admin:service-clients", "write:admin:service-clients", "write:service-clients")));
        assertTrue(permissionNames.stream().noneMatch(n -> !n.equals(n.toLowerCase())));

        // the admin account
        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User admin = userCaptor.getValue();
        assertEquals("admin@example.com", admin.getEmail());
        assertEquals("root", admin.getUsername());
        assertEquals("encoded", admin.getPasswordHash());
        assertEquals(UserStatus.ACTIVE.name(), admin.getStatus());
        assertTrue(admin.getEmailVerified());
        assertEquals(4, admin.getRoles().size());
        verify(eventPublisher).publishUserEvent(admin, UserEventType.USER_REGISTERED);
    }

    @Test
    void permissionsAreCreatedWithoutDuplicatesAcrossRoles() {
        initializer.createDefaultAdmin();

        Map<String, Role> roles = savedRoles();
        List<Permission> superAdminPermissions = new ArrayList<>(roles.get("SUPER_ADMIN").getPermissions());
        assertEquals(new HashSet<>(superAdminPermissions).size(), superAdminPermissions.size());
        assertTrue(superAdminPermissions.size() >= 20);
    }

    @Test
    void existingAdminIsRestoredAndGainsAllRolesWithoutANewAccountOrEvent() {
        User existing = TestFixtures.user(5L, "old-root", "admin@example.com");
        existing.setIsDeleted(TestFixtures.DELETED);
        existing.setPasswordHash("kept-hash");
        when(userRepository.findByEmailIgnoreCase("admin@example.com")).thenReturn(Optional.of(existing));

        initializer.createDefaultAdmin();

        assertEquals(TestFixtures.NOT_DELETED, existing.getIsDeleted());
        assertEquals(4, existing.getRoles().size());
        assertEquals("kept-hash", existing.getPasswordHash());       // password is never overwritten
        verify(userRepository).save(existing);
        verifyNoInteractions(eventPublisher);
        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    void aSoftDeletedPermissionIsRevivedInsteadOfDuplicated() {
        Permission deleted = TestFixtures.permission(9L, "READ:ADMIN:ROLES", 0);
        deleted.setIsDeleted(TestFixtures.DELETED);
        when(permissionRepository.findAll()).thenReturn(new ArrayList<>(List.of(deleted)));

        initializer.createDefaultAdmin();

        assertEquals("read:admin:roles", deleted.getName());         // name normalised back to lower case
        assertEquals(TestFixtures.NOT_DELETED, deleted.getIsDeleted());
    }

    @Test
    void aSoftDeletedRoleIsRevivedAndItsPriorityRestored() {
        Role deletedAdmin = TestFixtures.role(9L, "admin", 1);
        deletedAdmin.setIsDeleted(TestFixtures.DELETED);
        when(roleRepository.findAll()).thenReturn(new ArrayList<>(List.of(deletedAdmin)));

        initializer.createDefaultAdmin();

        assertEquals("ADMIN", deletedAdmin.getName());
        assertEquals(500L, deletedAdmin.getPriority());
        assertEquals(TestFixtures.NOT_DELETED, deletedAdmin.getIsDeleted());
    }

    @Test
    void runningTwiceDoesNotCreateASecondAdminWhenTheFirstExists() {
        initializer.createDefaultAdmin();
        ArgumentCaptor<User> created = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(created.capture());

        when(userRepository.findByEmailIgnoreCase("admin@example.com")).thenReturn(Optional.of(created.getValue()));
        initializer.createDefaultAdmin();

        verify(eventPublisher, times(1)).publishUserEvent(any(), any());
    }

    /** The four default role names. */
    private static final class Set4 {
        static java.util.Set<String> names() {
            return java.util.Set.of("SUPER_ADMIN", "ADMIN", "ARTIST", "USER");
        }
    }
}
