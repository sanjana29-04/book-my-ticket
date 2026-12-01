package com.jsp.book.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.SeatAlert;

public interface SeatAlertRepository extends JpaRepository<SeatAlert, Long> {
	List<SeatAlert> findByShowIdAndActiveTrue(Long showId);
	List<SeatAlert> findByUserIdOrderByCreatedAtDesc(Long userId);
	void deleteByShowIdIn(List<Long> showIds);
}
