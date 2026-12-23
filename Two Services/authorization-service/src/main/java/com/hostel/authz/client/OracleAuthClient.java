package com.hostel.authz.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hostel.authz.dto.CreateStudentRequest;
import com.hostel.authz.entity.User;
import com.hostel.authz.security.BadRequestException;
import com.hostel.authz.security.DuplicateResourceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * HTTP bridge from MongoDB hostel-service (8082) to Oracle authentication-service (8081).
 */
@Component
public class OracleAuthClient {

    private static final Logger log = LoggerFactory.getLogger(OracleAuthClient.class);

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String authBaseUrl;
    private final String internalServiceKey;

    public OracleAuthClient(
            @Value("${app.services.auth-url:}") String authBaseUrl,
            @Value("${app.internal.service-key:}") String internalServiceKey) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(8000);
        this.restTemplate = new RestTemplate(factory);
        this.authBaseUrl = authBaseUrl != null ? authBaseUrl.replaceAll("/+$", "") : "";
        this.internalServiceKey = internalServiceKey != null ? internalServiceKey : "";
    }

    public boolean isConfigured() {
        return !authBaseUrl.isBlank();
    }

    private HttpHeaders buildHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (!internalServiceKey.isBlank()) {
            headers.set("X-Internal-Service-Key", internalServiceKey);
        }
        return headers;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> provisionStudentUser(CreateStudentRequest request, String normalizedEmail) {
        String url = authBaseUrl + "/api/v1/auth/internal/students";
        Map<String, Object> payload = new HashMap<>();
        payload.put("email", normalizedEmail);
        payload.put("username", request.getUsername() != null && !request.getUsername().isBlank()
                ? request.getUsername().trim()
                : normalizedEmail);
        payload.put("password", request.getPassword());
        payload.put("fullName", request.getFullName() != null ? request.getFullName().trim() : "");
        payload.put("phone", request.getPhone() != null ? request.getPhone().trim() : "");
        payload.put("createdBy", "WARDEN");

        try {
            ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(payload, buildHeaders()), new ParameterizedTypeReference<>() {}
            );
            Map<String, Object> body = resp.getBody();
            if (body != null && body.get("data") instanceof Map<?, ?> data) {
                return (Map<String, Object>) data;
            }
            throw new IllegalStateException("Oracle authentication service returned an empty provisioning response.");
        } catch (HttpClientErrorException.Conflict conflict) {
            throw new DuplicateResourceException(extractErrorMessage(conflict.getResponseBodyAsString(),
                    "A user with this email is already registered."));
        } catch (HttpClientErrorException.BadRequest badRequest) {
            throw new BadRequestException(extractErrorMessage(badRequest.getResponseBodyAsString(),
                    "Invalid student authentication details."));
        }
    }

    public void markOracleProfileActive(Long oracleUserId) {
        if (!isConfigured() || oracleUserId == null) return;
        String url = authBaseUrl + "/api/v1/auth/internal/users/" + oracleUserId + "/profile-status?status=ACTIVE";
        restTemplate.exchange(url, HttpMethod.PUT, new HttpEntity<>(buildHeaders()), String.class);
    }

    public void syncOracleUserBasicInfo(Long oracleUserId, String fullName, String phone, String email) {
        if (!isConfigured() || oracleUserId == null) return;
        String url = authBaseUrl + "/api/v1/auth/internal/users/" + oracleUserId;
        Map<String, String> payload = new HashMap<>();
        if (fullName != null) payload.put("fullName", fullName);
        if (phone != null) payload.put("phone", phone);
        if (email != null) payload.put("email", email);
        try {
            restTemplate.exchange(url, HttpMethod.PUT, new HttpEntity<>(payload, buildHeaders()), String.class);
        } catch (HttpClientErrorException.Conflict conflict) {
            throw new DuplicateResourceException(extractErrorMessage(conflict.getResponseBodyAsString(),
                    "A user with this email is already registered."));
        } catch (Exception ex) {
            log.warn("Failed to sync basic profile details to Oracle userId={}: {}", oracleUserId, ex.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> lookupOracleUser(String identifier) {
        if (!isConfigured() || identifier == null || identifier.isBlank()) return null;
        String url = authBaseUrl + "/api/v1/auth/internal/users/lookup?identifier="
                + URLEncoder.encode(identifier.trim(), StandardCharsets.UTF_8);
        try {
            ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(buildHeaders()), new ParameterizedTypeReference<>() {}
            );
            Map<String, Object> body = resp.getBody();
            if (body != null && body.get("data") instanceof Map<?, ?> data) {
                return (Map<String, Object>) data;
            }
            return null;
        } catch (Exception ex) {
            log.warn("Oracle user lookup failed for identifier={}: {}", identifier, ex.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> migrateLegacyUser(User legacyUser) {
        if (!isConfigured() || legacyUser == null) return null;
        String url = authBaseUrl + "/api/v1/auth/internal/migrate-user";
        Map<String, Object> payload = new HashMap<>();
        payload.put("username", legacyUser.getUsername());
        payload.put("email", legacyUser.getEmail());
        payload.put("passwordHash", legacyUser.getPassword());
        payload.put("fullName", legacyUser.getFullName());
        payload.put("phone", legacyUser.getPhone());
        payload.put("createdBy", legacyUser.getCreatedBy() != null ? legacyUser.getCreatedBy() : "MIGRATION");

        ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                url, HttpMethod.POST, new HttpEntity<>(payload, buildHeaders()), new ParameterizedTypeReference<>() {}
        );
        Map<String, Object> body = resp.getBody();
        if (body != null && body.get("data") instanceof Map<?, ?> data) {
            return (Map<String, Object>) data;
        }
        return null;
    }

    private String extractErrorMessage(String jsonBody, String fallback) {
        try {
            if (jsonBody != null && !jsonBody.isBlank()) {
                JsonNode node = objectMapper.readTree(jsonBody);
                if (node.hasNonNull("message") && !node.get("message").asText().isBlank()) {
                    return node.get("message").asText();
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }
}
