package com.hostel.auth.client;

import com.hostel.auth.dto.RegisterRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;

/**
 * HTTP client bridging Oracle authentication-service (8081) with MongoDB authorization/hostel-service (8082).
 */
@Component
public class HostelServiceClient {

    private static final Logger log = LoggerFactory.getLogger(HostelServiceClient.class);

    private final RestTemplate restTemplate;
    private final String authzBaseUrl;
    private final String internalServiceKey;

    public HostelServiceClient(
            @Value("${app.services.authz-url:}") String authzBaseUrl,
            @Value("${app.internal.service-key:}") String internalServiceKey) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(8000);
        this.restTemplate = new RestTemplate(factory);
        this.authzBaseUrl = authzBaseUrl != null ? authzBaseUrl.replaceAll("/+$", "") : "";
        this.internalServiceKey = internalServiceKey != null ? internalServiceKey : "";
    }

    public boolean isConfigured() {
        return !authzBaseUrl.isBlank();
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
    public Map<String, Object> getStudentProfileByOracleUserId(Long oracleUserId) {
        if (!isConfigured() || oracleUserId == null) {
            return null;
        }
        String url = authzBaseUrl + "/api/v1/students/by-oracle-user/" + oracleUserId;
        try {
            ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                    url,
                    HttpMethod.GET,
                    new HttpEntity<>(buildHeaders()),
                    new ParameterizedTypeReference<>() {}
            );
            Map<String, Object> body = resp.getBody();
            if (body != null && body.get("data") instanceof Map<?, ?> dataMap) {
                return (Map<String, Object>) dataMap;
            }
            return null;
        } catch (HttpClientErrorException.NotFound nf) {
            return null;
        } catch (Exception ex) {
            log.warn("Failed to fetch MongoDB student profile for oracleUserId={}: {}", oracleUserId, ex.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> createStudentProfileFromAuth(Long oracleUserId, RegisterRequest request, String normalizedEmail) {
        if (!isConfigured() || oracleUserId == null) {
            return null;
        }
        String url = authzBaseUrl + "/api/v1/students/internal/from-auth";
        Map<String, Object> payload = new HashMap<>();
        payload.put("oracleUserId", oracleUserId);
        payload.put("fullName", request.getFullName() != null && !request.getFullName().isBlank() ? request.getFullName().trim() : request.getUsername().trim());
        payload.put("email", normalizedEmail);
        payload.put("phone", request.getPhone() != null ? request.getPhone().trim() : "");
        payload.put("rollNumber", request.getRollNumber() != null ? request.getRollNumber().trim() : "");
        payload.put("department", request.getDepartment() != null && !request.getDepartment().isBlank() ? request.getDepartment().trim() : "General");
        payload.put("yearOfStudy", request.getYearOfStudy() != null && request.getYearOfStudy() > 0 ? request.getYearOfStudy() : 1);
        payload.put("roomNumber", "Unassigned");
        payload.put("hostelBlock", "Unassigned");
        payload.put("createdBy", "SELF");

        ResponseEntity<Map<String, Object>> resp = restTemplate.exchange(
                url,
                HttpMethod.POST,
                new HttpEntity<>(payload, buildHeaders()),
                new ParameterizedTypeReference<>() {}
        );
        Map<String, Object> body = resp.getBody();
        if (body != null && body.get("data") instanceof Map<?, ?> dataMap) {
            return (Map<String, Object>) dataMap;
        }
        return null;
    }
}
