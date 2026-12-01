package com.jsp.book.service;

import java.util.List;

import org.springframework.stereotype.Service;

import com.jsp.book.dto.ShowSummaryDto;
import com.jsp.book.entity.Show;
import com.jsp.book.entity.ShowSeat;
import com.jsp.book.util.SeatPricingUtil;

/**
 * Computes live occupancy, crowd vibe labels, and per-category seat availability for shows.
 */
@Service
public class ShowVibeService {

	public ShowSummaryDto summarize(Show show, Long viewerUserId) {
		List<ShowSeat> seats = show.getSeats() != null ? show.getSeats() : List.of();
		int total = seats.size();

		long standardAvail = seats.stream()
				.filter(s -> s.isAvailableFor(viewerUserId) && "STANDARD".equalsIgnoreCase(s.getSeat().getCategory()))
				.count();
		long premiumAvail = seats.stream()
				.filter(s -> s.isAvailableFor(viewerUserId) && "PREMIUM".equalsIgnoreCase(s.getSeat().getCategory()))
				.count();
		long vipAvail = seats.stream()
				.filter(s -> s.isAvailableFor(viewerUserId) && "VIP".equalsIgnoreCase(s.getSeat().getCategory()))
				.count();

		int available = (int) (standardAvail + premiumAvail + vipAvail);
		int occupied = Math.max(0, total - available);
		int occupancyPercent = total == 0 ? 0 : (int) Math.round((occupied * 100.0) / total);

		String vibeLabel;
		String vibeBadgeClass;
		if (available == 0 && total > 0) {
			vibeLabel = "Sold Out";
			vibeBadgeClass = "vibe-soldout";
		} else if (occupancyPercent >= 80) {
			vibeLabel = "Housefull Hype!";
			vibeBadgeClass = "vibe-hype";
		} else if (occupancyPercent >= 55) {
			vibeLabel = "Filling Fast";
			vibeBadgeClass = "vibe-fast";
		} else if (occupancyPercent >= 25) {
			vibeLabel = "Balanced Crowd";
			vibeBadgeClass = "vibe-balanced";
		} else {
			vibeLabel = "Quiet & Chill";
			vibeBadgeClass = "vibe-quiet";
		}

		double basePrice = show.getTicketPrice() != null ? show.getTicketPrice() : 200.0;
		double minPrice = SeatPricingUtil.calculateSeatPrice(basePrice, "STANDARD");

		return new ShowSummaryDto(
				show,
				total,
				available,
				occupancyPercent,
				vibeLabel,
				vibeBadgeClass,
				standardAvail,
				premiumAvail,
				vipAvail,
				minPrice);
	}
}
