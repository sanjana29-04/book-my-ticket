package com.jsp.book.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jsp.book.entity.BookedTicket;
import com.jsp.book.entity.User;

public interface TicketRepository extends JpaRepository<BookedTicket, Long> {
	List<BookedTicket> findByUser(User user);
	List<BookedTicket> findByUserOrderByIdDesc(User user);
	Optional<BookedTicket> findByTicketCode(String ticketCode);
	boolean existsByUserAndMovieNameAndStatusNot(User user, String movieName, String status);
	boolean existsByShowId(Long showId);
	boolean existsByShowIdAndStatusNot(Long showId, String status);
}