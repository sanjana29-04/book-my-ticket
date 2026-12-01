package com.jsp.book.entity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
public class GroupBookingSession {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, unique = true)
	private String inviteCode;

	@Column(nullable = false)
	private Long showId;

	private Long hostUserId;
	private String hostName;

	private String movieName;
	private String theaterName;
	private String screenName;
	private String showDate;
	private String showTiming;

	@Column(nullable = false)
	private String status = "OPEN"; // OPEN, COMPLETED, EXPIRED, CANCELLED

	private Double totalAmount;
	private LocalDateTime createdAt;
	private LocalDateTime expiresAt;
	private Long completedTicketId;

	@OneToMany(cascade = CascadeType.ALL, fetch = FetchType.EAGER, orphanRemoval = true)
	private List<GroupSeatShare> shares = new ArrayList<>();
}
