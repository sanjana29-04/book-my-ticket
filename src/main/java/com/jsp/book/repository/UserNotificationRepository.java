package com.jsp.book.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.UserNotification;

public interface UserNotificationRepository extends JpaRepository<UserNotification, Long> {
	List<UserNotification> findByUserIdOrderByCreatedAtDesc(Long userId);
	long countByUserIdAndIsReadFalse(Long userId);
}
