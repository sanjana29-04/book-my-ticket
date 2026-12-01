package com.jsp.book.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
public class BookedTicket {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String movieName;
	private String screenName;
	private String theaterName;

	@ElementCollection(fetch = FetchType.EAGER)
	private String[] seatNumber;

	private String qrUrl;
	private String orderId;
	private String paymentId;

	private String showDate;
	private String showTiming;

	private Double ticketPrice;
	private Integer ticketCount;

	private Double totalAmount;
	private Double discountAmount = 0.0;
	private String promoCode;
	private String status = "CONFIRMED";
	private String ticketCode;
	private LocalDateTime bookedAt;

	@Column(length = 1000)
	private String seatCategorySummary;

	@Column(length = 1000)
	private String groupMembersSummary;

	@ManyToOne(fetch = FetchType.LAZY)
	private User user;

	private Long showId;

	public double getEffectiveTotal() {
		if (totalAmount != null) {
			return totalAmount;
		}
		if (ticketPrice != null && ticketCount != null) {
			return ticketPrice * ticketCount;
		}
		return 0.0;
	}
}
