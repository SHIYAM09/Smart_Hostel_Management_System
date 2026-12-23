package com.hostel.authz.repository;

import com.hostel.authz.entity.Complaint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface ComplaintRepository extends MongoRepository<Complaint, String> {
    List<Complaint> findByStudentId(String studentId);
    List<Complaint> findByStudentIdIn(Collection<String> studentIds);
    List<Complaint> findByStudentIdInAndStatus(Collection<String> studentIds, String status);
    List<Complaint> findByStatus(String status);
    List<Complaint> findByCategory(String category);
    List<Complaint> findAllByOrderByCreatedAtDesc(Pageable pageable);
    long countByStatusNotIgnoreCase(String status);
}
