package com.jsp.book.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.MovieReview;

public interface MovieReviewRepository extends JpaRepository<MovieReview, Long> {
	List<MovieReview> findByMovieIdOrderByCreatedAtDesc(Long movieId);
	boolean existsByMovieIdAndUserId(Long movieId, Long userId);
	void deleteByMovieId(Long movieId);
}
