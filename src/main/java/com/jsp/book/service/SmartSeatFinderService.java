package com.jsp.book.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.jsp.book.dto.SeatRecommendationDto;
import com.jsp.book.entity.Show;
import com.jsp.book.entity.ShowSeat;
import com.jsp.book.util.SeatPricingUtil;

/**
 * Recommends optimal seat blocks for a party based on viewing geometry, category preference,
 * and an anti-stranding heuristic that avoids leaving awkward single-seat gaps.
 */
@Service
public class SmartSeatFinderService {

	public List<SeatRecommendationDto> recommendSeats(Show show, Long viewerUserId, int partySize, String preference,
			boolean contiguous) {

		if (show == null || show.getSeats() == null || show.getSeats().isEmpty() || partySize <= 0) {
			return List.of();
		}

		String pref = preference != null ? preference.toUpperCase() : "SWEET_SPOT";
		double basePrice = show.getTicketPrice() != null ? show.getTicketPrice() : 200.0;

		Map<String, List<ShowSeat>> rows = show.getSeats().stream()
				.sorted(Comparator.comparing((ShowSeat s) -> s.getSeat().getSeatRow())
						.thenComparingInt(s -> s.getSeat().getSeatColumn()))
				.collect(Collectors.groupingBy(s -> s.getSeat().getSeatRow(), LinkedHashMap::new, Collectors.toList()));

		List<String> rowOrder = new ArrayList<>(rows.keySet());
		int totalRows = rowOrder.size();

		List<ScoredBlock> candidates = new ArrayList<>();

		for (int rowIdx = 0; rowIdx < totalRows; rowIdx++) {
			String rowName = rowOrder.get(rowIdx);
			List<ShowSeat> rowSeats = rows.get(rowName);
			if (rowSeats.size() < partySize) {
				continue;
			}

			for (int start = 0; start <= rowSeats.size() - partySize; start++) {
				List<ShowSeat> window = rowSeats.subList(start, start + partySize);
				if (!allAvailableAndAdjacent(window, viewerUserId)) {
					continue;
				}
				ScoredBlock scored = scoreBlock(window, rowSeats, start, rowIdx, totalRows, basePrice, pref);
				candidates.add(scored);
			}
		}

		// Fallback to best non-contiguous seats if requested or if no contiguous block fits
		if (candidates.isEmpty() || !contiguous) {
			List<ShowSeat> available = show.getSeats().stream()
					.filter(s -> s.isAvailableFor(viewerUserId))
					.sorted(Comparator.comparingDouble((ShowSeat s) -> {
						int rIdx = Math.max(0, rowOrder.indexOf(s.getSeat().getSeatRow()));
						List<ShowSeat> rSeats = rows.get(s.getSeat().getSeatRow());
						int colIdx = rSeats.indexOf(s);
						return -scoreBlock(List.of(s), rSeats, Math.max(0, colIdx), rIdx, totalRows, basePrice, pref).score;
					}))
					.limit(partySize)
					.toList();

			if (candidates.isEmpty() && available.size() == partySize) {
				double total = SeatPricingUtil.calculateSeatsTotal(basePrice, available);
				candidates.add(new ScoredBlock(
						available,
						72,
						total,
						"Mixed",
						"Best available non-contiguous seats matching your preference"));
			}
		}

		candidates.sort(Comparator.comparingDouble((ScoredBlock b) -> b.score).reversed());

		List<SeatRecommendationDto> results = new ArrayList<>();
		for (ScoredBlock b : candidates.stream().limit(3).toList()) {
			results.add(new SeatRecommendationDto(
					b.seats.stream().map(ShowSeat::getId).toList(),
					b.seats.stream().map(s -> s.getSeat().getSeatNumber()).toList(),
					b.rowLabel,
					(int) Math.round(Math.max(40, Math.min(99, b.score))),
					b.totalPrice,
					SeatPricingUtil.summarizeCategories(b.seats),
					b.reason));
		}
		return results;
	}

	private boolean allAvailableAndAdjacent(List<ShowSeat> window, Long viewerUserId) {
		for (int i = 0; i < window.size(); i++) {
			ShowSeat current = window.get(i);
			if (!current.isAvailableFor(viewerUserId)) {
				return false;
			}
			if (i > 0) {
				int prevCol = window.get(i - 1).getSeat().getSeatColumn();
				if (current.getSeat().getSeatColumn() - prevCol != 1) {
					return false;
				}
			}
		}
		return true;
	}

	private ScoredBlock scoreBlock(List<ShowSeat> window, List<ShowSeat> rowSeats, int startIdx, int rowIdx,
			int totalRows, double basePrice, String pref) {

		double rowRatio = totalRows <= 1 ? 0.65 : (double) rowIdx / (totalRows - 1);
		double centerIdx = (rowSeats.size() - 1) / 2.0;
		double blockCenter = startIdx + (window.size() - 1) / 2.0;
		double distFromCenter = centerIdx == 0 ? 0.0 : Math.abs(blockCenter - centerIdx) / centerIdx;

		double rowScore = (1.0 - Math.min(1.0, Math.abs(rowRatio - 0.65) / 0.65)) * 40.0;
		double centerScore = (1.0 - distFromCenter) * 35.0;

		String dominantCategory = window.get(0).getSeat().getCategory();
		double prefBonus = 15.0;
		String reasonTag = "Center-row sweet spot";

		switch (pref) {
		case "BUDGET" -> {
			prefBonus = "STANDARD".equalsIgnoreCase(dominantCategory) ? 38.0
					: ("PREMIUM".equalsIgnoreCase(dominantCategory) ? 10.0 : 0.0);
			reasonTag = "Best value " + dominantCategory.toLowerCase() + " view";
		}
		case "VIP_VIEW" -> {
			prefBonus = "VIP".equalsIgnoreCase(dominantCategory) ? 38.0
					: ("PREMIUM".equalsIgnoreCase(dominantCategory) ? 12.0 : 0.0);
			reasonTag = "VIP luxury sightline";
		}
		case "AISLE" -> {
			centerScore = distFromCenter * 35.0; // reward closer to edge/aisle
			prefBonus = 20.0;
			reasonTag = "Quick aisle access";
		}
		default -> {
			if ("PREMIUM".equalsIgnoreCase(dominantCategory)) {
				prefBonus = 20.0;
			} else if ("VIP".equalsIgnoreCase(dominantCategory)) {
				prefBonus = 17.0;
			}
		}
		}

		// Anti-stranding check: avoid leaving a 1-seat orphan gap on left or right
		double strandingPenalty = 0.0;
		boolean leavesOrphan = false;
		if (startIdx == 1 && !rowSeats.get(0).isBooked()) {
			strandingPenalty += 8.0;
			leavesOrphan = true;
		} else if (startIdx >= 2 && !rowSeats.get(startIdx - 1).isBooked() && rowSeats.get(startIdx - 2).isBooked()) {
			strandingPenalty += 8.0;
			leavesOrphan = true;
		}
		int endIdx = startIdx + window.size() - 1;
		if (endIdx == rowSeats.size() - 2 && !rowSeats.get(rowSeats.size() - 1).isBooked()) {
			strandingPenalty += 8.0;
			leavesOrphan = true;
		} else if (endIdx <= rowSeats.size() - 3 && !rowSeats.get(endIdx + 1).isBooked()
				&& rowSeats.get(endIdx + 2).isBooked()) {
			strandingPenalty += 8.0;
			leavesOrphan = true;
		}

		double totalScore = rowScore + centerScore + prefBonus - strandingPenalty;
		double totalPrice = SeatPricingUtil.calculateSeatsTotal(basePrice, window);

		String gapNote = leavesOrphan ? "Good sightline" : "Zero awkward single-seat gaps";
		String reason = reasonTag + " • " + gapNote;

		return new ScoredBlock(window, totalScore, totalPrice, window.get(0).getSeat().getSeatRow(), reason);
	}

	private record ScoredBlock(List<ShowSeat> seats, double score, double totalPrice, String rowLabel, String reason) {
	}
}
