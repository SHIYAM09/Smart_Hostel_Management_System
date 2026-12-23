package com.hostel.authz.repository;

import com.hostel.authz.entity.LeaveRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface LeaveRequestRepository extends MongoRepository<LeaveRequest, String> {
    List<LeaveRequest> findByStudentId(String studentId);
    List<LeaveRequest> findByStudentIdIn(Collection<String> studentIds);
    List<LeaveRequest> findByStudentIdInAndStatus(Collection<String> studentIds, String status);
    List<LeaveRequest> findByStatus(String status);
    List<LeaveRequest> findAllByOrderByCreatedAtDesc(Pageable pageable);
    long countByStatusIgnoreCase(String status);
}
