package com.hostel.authz.repository;

import com.hostel.authz.entity.Attendance;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

@Repository
public interface AttendanceRepository extends MongoRepository<Attendance, String> {
    List<Attendance> findByStudentId(String studentId);
    List<Attendance> findByStudentIdIn(Collection<String> studentIds);
    List<Attendance> findByAttendanceDate(LocalDate attendanceDate);
    List<Attendance> findByStudentIdAndAttendanceDate(String studentId, LocalDate attendanceDate);
    List<Attendance> findByStudentIdInAndAttendanceDate(Collection<String> studentIds, LocalDate attendanceDate);
    List<Attendance> findByStudentIdAndAttendanceDateBetween(String studentId, LocalDate startDate, LocalDate endDate);
    List<Attendance> findByStudentIdInAndAttendanceDateBetween(Collection<String> studentIds, LocalDate startDate, LocalDate endDate);
}
