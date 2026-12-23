package com.hostel.auth.service;

import com.hostel.auth.client.HostelServiceClient;
import com.hostel.auth.controller.AuthController;
import com.hostel.auth.dto.*;
import com.hostel.auth.entity.Role;
import com.hostel.auth.entity.User;
import com.hostel.auth.repository.*;
import com.hostel.auth.security.DuplicateResourceException;
import com.hostel.auth.security.GlobalExceptionHandler;
import com.hostel.auth.security.InternalServiceAuthFilter;
import com.hostel.auth.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OracleDualDbProvisioningTest {

    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private UserSessionRepository userSessionRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private LoginHistoryRepository loginHistoryRepository;
    @Mock private JwtBlacklistRepository jwtBlacklistRepository;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private HostelServiceClient hostelServiceClient;

    private PasswordEncoder passwordEncoder;
    private JwtUtil jwtUtil;
    private AuthServiceImpl authService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        passwordEncoder = new BCryptPasswordEncoder();
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "jwtSecret", "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970");
        ReflectionTestUtils.setField(jwtUtil, "jwtExpirationMs", 86400000L);
        ReflectionTestUtils.setField(jwtUtil, "refreshExpirationMs", 604800000L);

        authService = new AuthServiceImpl(
                userRepository, roleRepository, userSessionRepository, refreshTokenRepository,
                loginHistoryRepository, jwtBlacklistRepository, passwordEncoder, authenticationManager, jwtUtil
        );
        ReflectionTestUtils.setField(authService, "hostelServiceClient", hostelServiceClient);

        InternalServiceAuthFilter internalFilter = new InternalServiceAuthFilter();
        ReflectionTestUtils.setField(internalFilter, "internalServiceKey", "test-internal-key-123");

        mockMvc = MockMvcBuilders.standaloneSetup(new AuthController(authService))
                .addFilters(internalFilter)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void internalProvisioningRequiresValidServiceKeyAndRejectsUnauthenticated() throws Exception {
        mockMvc.perform(post("/api/v1/auth/internal/students")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"sathish@example.com","password":"password123","fullName":"Sathish"}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalProvisioningCreatesOracleUserAndSupportsIdempotentRetry() throws Exception {
        Role studentRole = Role.builder().id(3L).name("ROLE_STUDENT").description("Student").build();
        when(roleRepository.findByName("ROLE_STUDENT")).thenReturn(Optional.of(studentRole));
        when(userRepository.existsByUsernameIgnoreCase("sathish@example.com")).thenReturn(false);

        // First attempt: user does not exist yet
        when(userRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(101L);
            return u;
        });

        mockMvc.perform(post("/api/v1/auth/internal/students")
                        .header(InternalServiceAuthFilter.INTERNAL_HEADER, "test-internal-key-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"Sathish@Example.com","password":"password123","fullName":"Sathish","phone":"9876543210"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.userId").value(101))
                .andExpect(jsonPath("$.data.email").value("sathish@example.com"))
                .andExpect(jsonPath("$.data.profileStatus").value("PENDING_PROFILE"));

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository, times(1)).save(captor.capture());
        assertTrue(passwordEncoder.matches("password123", captor.getValue().getPassword()));
        assertEquals("WARDEN", captor.getValue().getCreatedBy());

        // Simulate retry after MongoDB partial failure: Oracle user exists with PENDING_PROFILE + WARDEN
        User pendingUser = User.builder()
                .id(101L)
                .username("sathish@example.com")
                .email("sathish@example.com")
                .password(captor.getValue().getPassword())
                .fullName("Sathish")
                .active(true)
                .createdBy("WARDEN")
                .profileStatus("PENDING_PROFILE")
                .roles(Set.of(studentRole))
                .build();
        when(userRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.of(pendingUser));

        InternalUserResponse retryResp = authService.provisionStudentUser(InternalStudentProvisionRequest.builder()
                .email("sathish@example.com")
                .password("password123")
                .fullName("Sathish")
                .build());
        assertEquals(101L, retryResp.getUserId());
        // Still only 1 Oracle save (no duplicate Oracle row)
        verify(userRepository, times(1)).save(any());

        // Once promoted to ACTIVE, duplicate email attempts must be rejected
        pendingUser.setProfileStatus("ACTIVE");
        assertThrows(DuplicateResourceException.class, () -> authService.provisionStudentUser(
                InternalStudentProvisionRequest.builder().email("sathish@example.com").password("password123").build()));
    }

    @Test
    void loginThroughOracleEmbedsOracleUserIdInJwtAndFetchesLinkedMongoProfile() {
        Role studentRole = Role.builder().id(3L).name("ROLE_STUDENT").build();
        User sathish = User.builder()
                .id(101L)
                .username("sathish@example.com")
                .email("sathish@example.com")
                .password(passwordEncoder.encode("password123"))
                .fullName("Sathish")
                .active(true)
                .createdBy("WARDEN")
                .profileStatus("ACTIVE")
                .roles(Set.of(studentRole))
                .build();

        Authentication authMock = mock(Authentication.class);
        when(authenticationManager.authenticate(any(UsernamePasswordAuthenticationToken.class))).thenReturn(authMock);
        when(userRepository.findByUsername("sathish@example.com")).thenReturn(Optional.of(sathish));
        when(hostelServiceClient.isConfigured()).thenReturn(true);
        when(hostelServiceClient.getStudentProfileByOracleUserId(101L)).thenReturn(Map.of(
                "id", "6b2a1888f24acf375881699f",
                "oracleUserId", 101L,
                "fullName", "Sathish",
                "rollNumber", "123456",
                "department", "CSE",
                "yearOfStudy", 3,
                "roomNumber", "D-214",
                "hostelBlock", "Block D"
        ));

        AuthResponse resp = authService.login(
                LoginRequest.builder().usernameOrEmail("sathish@example.com").password("password123").build(),
                "127.0.0.1", "TestAgent");

        assertEquals(101L, resp.getUserId());
        assertEquals(101L, resp.getOracleUserId());
        assertEquals("6b2a1888f24acf375881699f", resp.getStudentId());
        assertEquals("123456", resp.getRollNumber());
        assertEquals("CSE", resp.getDepartment());
        assertEquals(3, resp.getYearOfStudy());
        assertEquals("D-214", resp.getRoomNumber());
        assertEquals(Boolean.FALSE, resp.getProfileMissing());
        assertEquals(101L, jwtUtil.getUserIdFromToken(resp.getAccessToken()));

        // Scenario E: missing MongoDB profile logs and sets profileMissing=true without creating a profile
        when(hostelServiceClient.getStudentProfileByOracleUserId(101L)).thenReturn(null);
        AuthResponse missingResp = authService.login(
                LoginRequest.builder().usernameOrEmail("sathish@example.com").password("password123").build(),
                "127.0.0.1", "TestAgent");
        assertEquals(Boolean.TRUE, missingResp.getProfileMissing());
        assertNull(missingResp.getStudentId());
        verify(hostelServiceClient, never()).createStudentProfileFromAuth(any(), any(), any());
    }

    @Test
    void migrateLegacyUserPreservesExistingBcryptHashWithoutOverwritingExistingUsers() {
        Role studentRole = Role.builder().id(3L).name("ROLE_STUDENT").build();
        when(roleRepository.findByName("ROLE_STUDENT")).thenReturn(Optional.of(studentRole));
        when(userRepository.findByEmailIgnoreCase("legacy@example.com")).thenReturn(Optional.empty());
        when(userRepository.existsByUsernameIgnoreCase("legacy_stu")).thenReturn(false);

        String existingHash = "$2a$10$7EqJtq98hPqEX7fNZaFWoO5l3xG6C7W0hKQf5n3yB5E7k7g3W1Q9e";
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(205L);
            return u;
        });

        InternalUserResponse migrated = authService.migrateLegacyUser(InternalStudentProvisionRequest.builder()
                .username("legacy_stu")
                .email("legacy@example.com")
                .passwordHash(existingHash)
                .fullName("Legacy Student")
                .createdBy("MIGRATION")
                .build());

        assertEquals(205L, migrated.getUserId());
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertEquals(existingHash, captor.getValue().getPassword());

        // If user already exists in Oracle, never overwrite
        User existingOracle = User.builder().id(205L).username("legacy_stu").email("legacy@example.com").password("$2a$10$originalHash").build();
        when(userRepository.findByEmailIgnoreCase("legacy@example.com")).thenReturn(Optional.of(existingOracle));
        InternalUserResponse unchanged = authService.migrateLegacyUser(InternalStudentProvisionRequest.builder()
                .email("legacy@example.com")
                .password("differentPass")
                .build());
        assertEquals(205L, unchanged.getUserId());
        verify(userRepository, times(1)).save(any());
    }
}
