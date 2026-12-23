package com.hostel.authz.repository;

import com.hostel.authz.entity.Student;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface StudentRepository extends MongoRepository<Student, String> {
    Optional<Student> findByRollNumber(String rollNumber);
    Optional<Student> findByRollNumberIgnoreCase(String rollNumber);
    Optional<Student> findByEmailIgnoreCase(String email);
    Optional<Student> findByOracleUserId(Long oracleUserId);
    Optional<Student> findByAuthUserId(String authUserId);
    Optional<Student> findByUserId(Long userId);
    Optional<Student> findFirstByOracleUserIdOrUserIdOrEmailIgnoreCaseOrRollNumberIgnoreCase(Long oracleUserId, Long userId, String email, String rollNumber);
    Optional<Student> findFirstByUserIdOrEmailIgnoreCaseOrRollNumberIgnoreCase(Long userId, String email, String rollNumber);
    Optional<Student> findFirstByFullNameIgnoreCaseAndEmailIgnoreCase(String fullName, String email);
    List<Student> findByHostelBlock(String hostelBlock);
    List<Student> findByStatus(String status);
}
