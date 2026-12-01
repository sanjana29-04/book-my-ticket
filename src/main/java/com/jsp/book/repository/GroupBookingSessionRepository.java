package com.jsp.book.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.GroupBookingSession;

public interface GroupBookingSessionRepository extends JpaRepository<GroupBookingSession, Long> {
	Optional<GroupBookingSession> findByInviteCode(String inviteCode);
	List<GroupBookingSession> findByHostUserIdOrderByCreatedAtDesc(Long hostUserId);
}
