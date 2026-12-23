package com.hostel.authz.service;

import com.hostel.authz.client.OracleAuthClient;
import com.hostel.authz.entity.Student;
import com.hostel.authz.entity.User;
import com.hostel.authz.repository.StudentRepository;
import com.hostel.authz.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Non-destructive reconciliation service aligning legacy MongoDB users/students with Oracle USERS.
 * Never deletes records or overwrites existing passwords.
 */
@Service
public class AccountReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(AccountReconciliationService.class);

    private final UserRepository userRepository;
    private final StudentRepository studentRepository;
    private final OracleAuthClient oracleAuthClient;

    public AccountReconciliationService(UserRepository userRepository,
                                        StudentRepository studentRepository,
                                        @Autowired(required = false) OracleAuthClient oracleAuthClient) {
        this.userRepository = userRepository;
        this.studentRepository = studentRepository;
        this.oracleAuthClient = oracleAuthClient;
    }

    public Map<String, Object> reconcileAccounts(boolean dryRun) {
        List<User> mongoUsers = userRepository.findAll();
        List<Student> mongoStudents = studentRepository.findAll();

        Map<String, List<User>> usersByEmail = new LinkedHashMap<>();
        for (User u : mongoUsers) {
            if (u.getEmail() != null && !u.getEmail().isBlank()) {
                usersByEmail.computeIfAbsent(u.getEmail().trim().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(u);
            }
        }

        Map<String, List<Student>> studentsByEmail = new LinkedHashMap<>();
        for (Student s : mongoStudents) {
            if (s.getEmail() != null && !s.getEmail().isBlank()) {
                studentsByEmail.computeIfAbsent(s.getEmail().trim().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(s);
            }
        }

        List<String> duplicateEmails = new ArrayList<>();
        List<String> matchedLinked = new ArrayList<>();
        List<String> matchedNewlyLinked = new ArrayList<>();
        List<String> migratedToOracle = new ArrayList<>();
        List<String> orphanedProfiles = new ArrayList<>();
        List<String> unmigratedMongoUsers = new ArrayList<>();

        Set<String> allEmails = new LinkedHashSet<>();
        allEmails.addAll(usersByEmail.keySet());
        allEmails.addAll(studentsByEmail.keySet());

        boolean oracleReachable = oracleAuthClient != null && oracleAuthClient.isConfigured();

        for (String email : allEmails) {
            List<User> matchingUsers = usersByEmail.getOrDefault(email, Collections.emptyList());
            List<Student> matchingStudents = studentsByEmail.getOrDefault(email, Collections.emptyList());

            if (matchingUsers.size() > 1 || matchingStudents.size() > 1) {
                duplicateEmails.add(email);
            }

            Map<String, Object> oracleUser = oracleReachable ? oracleAuthClient.lookupOracleUser(email) : null;
            Long oracleUserId = oracleUser != null && oracleUser.get("userId") instanceof Number n ? n.longValue() : null;

            if (oracleUserId == null && !matchingUsers.isEmpty()) {
                User legacyUser = matchingUsers.get(0);
                if (!dryRun && oracleReachable) {
                    try {
                        Map<String, Object> migrated = oracleAuthClient.migrateLegacyUser(legacyUser);
                        if (migrated != null && migrated.get("userId") instanceof Number n) {
                            oracleUserId = n.longValue();
                            migratedToOracle.add(email + " (oracleUserId=" + oracleUserId + ")");
                        }
                    } catch (Exception ex) {
                        log.warn("Could not migrate legacy Mongo user {} to Oracle: {}", email, ex.getMessage());
                        unmigratedMongoUsers.add(email);
                    }
                } else {
                    unmigratedMongoUsers.add(email);
                }
            }

            for (Student s : matchingStudents) {
                if (s.getOracleUserId() != null) {
                    matchedLinked.add(email + " (oracleUserId=" + s.getOracleUserId() + ")");
                } else if (oracleUserId != null) {
                    if (!dryRun) {
                        s.setOracleUserId(oracleUserId);
                        s.setUserId(oracleUserId);
                        studentRepository.save(s);
                    }
                    matchedNewlyLinked.add(email + " (oracleUserId=" + oracleUserId + ")");
                } else if (matchingUsers.isEmpty()) {
                    orphanedProfiles.add(s.getId() + " (" + email + ")");
                }
            }
        }

        // Also inspect students without email
        for (Student s : mongoStudents) {
            if ((s.getEmail() == null || s.getEmail().isBlank()) && s.getOracleUserId() == null) {
                orphanedProfiles.add(s.getId() + " (" + s.getFullName() + ", no email)");
            }
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("timestamp", Instant.now().toString());
        report.put("dryRun", dryRun);
        report.put("oracleBridgeConfigured", oracleReachable);
        report.put("mongoUserCount", mongoUsers.size());
        report.put("mongoStudentCount", mongoStudents.size());
        report.put("matchedLinkedCount", matchedLinked.size());
        report.put("matchedNewlyLinkedCount", matchedNewlyLinked.size());
        report.put("migratedToOracleCount", migratedToOracle.size());
        report.put("unmigratedMongoUsersCount", unmigratedMongoUsers.size());
        report.put("duplicateEmails", duplicateEmails);
        report.put("matchedLinked", matchedLinked);
        report.put("matchedNewlyLinked", matchedNewlyLinked);
        report.put("migratedToOracle", migratedToOracle);
        report.put("unmigratedMongoUsers", unmigratedMongoUsers);
        report.put("orphanedProfiles", orphanedProfiles);
        return report;
    }

    public Map<String, Object> exportPreMigrationBackupSnapshot() {
        List<Map<String, Object>> sanitizedUsers = userRepository.findAll().stream().map(u -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", u.getId());
            m.put("username", u.getUsername());
            m.put("email", u.getEmail());
            m.put("fullName", u.getFullName());
            m.put("createdBy", u.getCreatedBy());
            m.put("active", u.isActive());
            m.put("roles", u.getRoles());
            return m;
        }).toList();

        List<Student> students = studentRepository.findAll();

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("exportedAt", Instant.now().toString());
        snapshot.put("mongoUsers", sanitizedUsers);
        snapshot.put("mongoStudents", students);
        return snapshot;
    }
}
