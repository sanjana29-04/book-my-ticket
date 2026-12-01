package com.jsp.book.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.google.zxing.WriterException;
import com.jsp.book.dto.SeatRecommendationDto;
import com.jsp.book.entity.BookedTicket;
import com.jsp.book.entity.GroupBookingSession;
import com.jsp.book.entity.Show;
import com.jsp.book.entity.ShowSeat;
import com.jsp.book.entity.User;
import com.jsp.book.repository.GroupBookingSessionRepository;
import com.jsp.book.repository.SeatAlertRepository;
import com.jsp.book.repository.ShowRepository;
import com.jsp.book.repository.TicketRepository;
import com.jsp.book.repository.UserNotificationRepository;
import com.jsp.book.repository.UserRepository;
import com.jsp.book.service.AdvancedBookingService;
import com.jsp.book.service.RedisService;
import com.jsp.book.service.SmartSeatFinderService;
import com.jsp.book.util.SeatPricingUtil;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class AdvancedBookingController {

	private final SmartSeatFinderService smartSeatFinderService;
	private final AdvancedBookingService advancedBookingService;
	private final ShowRepository showRepository;
	private final TicketRepository ticketRepository;
	private final UserRepository userRepository;
	private final GroupBookingSessionRepository groupSessionRepository;
	private final SeatAlertRepository seatAlertRepository;
	private final UserNotificationRepository notificationRepository;
	private final RedisService redisService;

	private User getUser(HttpSession session) {
		return session != null ? (User) session.getAttribute("user") : null;
	}

	/* ===================== 1. SMART SEAT FINDER API ===================== */

	@GetMapping("/api/shows/{showId}/recommend-seats")
	@ResponseBody
	public ResponseEntity<List<SeatRecommendationDto>> recommendSeats(@PathVariable Long showId,
			@RequestParam(defaultValue = "2") int partySize,
			@RequestParam(defaultValue = "SWEET_SPOT") String preference,
			@RequestParam(defaultValue = "true") boolean contiguous, HttpSession session) {

		Show show = showRepository.findById(showId).orElse(null);
		if (show == null) {
			return ResponseEntity.notFound().build();
		}
		User user = getUser(session);
		Long viewerId = user != null ? user.getId() : null;
		List<SeatRecommendationDto> recs = smartSeatFinderService.recommendSeats(show, viewerId, partySize, preference,
				contiguous);
		return ResponseEntity.ok(recs);
	}

	/* ===================== 2. PROMO PREVIEW & DIRECT/WALLET CHECKOUT ===================== */

	@GetMapping("/api/promo/preview")
	@ResponseBody
	public Map<String, Object> previewPromo(@RequestParam String code, @RequestParam double subtotal) {
		double discount = SeatPricingUtil.calculatePromoDiscount(code, subtotal);
		double finalTotal = Math.max(0.0, subtotal - discount);
		return Map.of(
				"valid", discount > 0,
				"discount", discount,
				"finalTotal", finalTotal,
				"message", discount > 0 ? "Promo applied! Saved ₹" + Math.round(discount)
						: "Invalid code or minimum order not met (try FIRST20, WEEKEND15, or BMT100)");
	}

	@PostMapping("/checkout-direct")
	public String checkoutDirect(@RequestParam String orderId,
			@RequestParam(required = false) String promoCode,
			@RequestParam(defaultValue = "false") boolean useWallet,
			HttpSession session, ModelMap model, RedirectAttributes attributes) throws IOException, WriterException {

		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login to Continue Booking");
			return "redirect:/login";
		}

		BookedTicket ticket = redisService.getTicket(orderId);
		if (ticket == null) {
			attributes.addFlashAttribute("fail", "Booking session expired. Please select seats again.");
			return "redirect:/main";
		}

		double subtotal = ticket.getEffectiveTotal();
		double discount = SeatPricingUtil.calculatePromoDiscount(promoCode, subtotal);
		double payable = Math.max(0.0, subtotal - discount);

		User freshUser = userRepository.findById(user.getId()).orElse(user);
		double walletUsed = 0.0;
		if (useWallet && freshUser.getSafeWalletBalance() > 0) {
			walletUsed = Math.min(freshUser.getSafeWalletBalance(), payable);
		}

		ticket.setDiscountAmount(discount);
		ticket.setPromoCode(discount > 0 ? promoCode.trim().toUpperCase() : null);
		ticket.setTotalAmount(payable);

		String payId = walletUsed >= payable && payable > 0 ? "WALLET_" + advancedBookingService.generateShortCode("PAY")
				: "INSTANT_" + advancedBookingService.generateShortCode("PAY");

		BookedTicket saved = advancedBookingService.finalizeTicket(ticket, freshUser, payId, walletUsed > 0,
				walletUsed);
		session.setAttribute("user", userRepository.findById(freshUser.getId()).orElse(freshUser));

		model.put("ticket", saved);
		model.put("pass", "Ticket Confirmed!");
		return "view-ticket.html";
	}

	/* ===================== 3. VIEW TICKET, CALENDAR .ICS & CANCEL ===================== */

	@GetMapping("/ticket/{id}")
	public String viewTicket(@PathVariable Long id, HttpSession session, RedirectAttributes attributes, ModelMap model) {
		User user = getUser(session);
		if (user == null) {
			attributes.addFlashAttribute("fail", "Login to view ticket");
			return "redirect:/login";
		}
		BookedTicket ticket = ticketRepository.findById(id).orElse(null);
		if (ticket == null || (!"ADMIN".equals(user.getRole())
				&& (ticket.getUser() == null || !Objects.equals(ticket.getUser().getId(), user.getId())))) {
			attributes.addFlashAttribute("fail", "Ticket not found");
			return "redirect:/bookings";
		}
		model.put("ticket", ticket);
		return "view-ticket.html";
	}

	@GetMapping("/ticket/{id}/calendar.ics")
	public ResponseEntity<byte[]> downloadCalendar(@PathVariable Long id, HttpSession session) {
		User user = getUser(session);
		BookedTicket ticket = ticketRepository.findById(id).orElse(null);
		if (user == null || ticket == null || ticket.getUser() == null
				|| !Objects.equals(ticket.getUser().getId(), user.getId())) {
			return ResponseEntity.notFound().build();
		}
		String ics = advancedBookingService.generateIcsContent(ticket);
		return ResponseEntity.ok()
				.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=ticket-" + ticket.getId() + ".ics")
				.contentType(MediaType.parseMediaType("text/calendar; charset=utf-8"))
				.body(ics.getBytes(StandardCharsets.UTF_8));
	}

	@PostMapping("/cancel-ticket/{id}")
	public String cancelTicket(@PathVariable Long id, HttpSession session, RedirectAttributes attributes) {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login required");
			return "redirect:/login";
		}
		String error = advancedBookingService.cancelTicket(id, user);
		if (error != null) {
			attributes.addFlashAttribute("fail", error);
		} else {
			session.setAttribute("user", userRepository.findById(user.getId()).orElse(user));
			attributes.addFlashAttribute("pass", "Ticket cancelled and full amount refunded to your Wallet!");
		}
		return "redirect:/bookings";
	}

	/* ===================== 4. SEAT SWAP & SHOW RESCHEDULE ===================== */

	@GetMapping("/swap-seats/{ticketId}")
	public String loadSwapSeats(@PathVariable Long ticketId, HttpSession session, RedirectAttributes attributes,
			ModelMap model) {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login required");
			return "redirect:/login";
		}
		BookedTicket ticket = ticketRepository.findById(ticketId).orElse(null);
		if (ticket == null || ticket.getUser() == null || !Objects.equals(ticket.getUser().getId(), user.getId())
				|| !"CONFIRMED".equalsIgnoreCase(ticket.getStatus())) {
			attributes.addFlashAttribute("fail", "Seat swap is only available for confirmed tickets");
			return "redirect:/bookings";
		}
		Show show = showRepository.findById(ticket.getShowId()).orElse(null);
		if (show == null) {
			attributes.addFlashAttribute("fail", "Show not found");
			return "redirect:/bookings";
		}

		Map<String, List<ShowSeat>> seatsByRow = show.getSeats().stream()
				.sorted(Comparator.comparing((ShowSeat s) -> s.getSeat().getSeatRow())
						.thenComparingInt(s -> s.getSeat().getSeatColumn()))
				.collect(Collectors.groupingBy(s -> s.getSeat().getSeatRow(), LinkedHashMap::new, Collectors.toList()));

		double basePrice = show.getTicketPrice() != null ? show.getTicketPrice() : 200.0;
		model.put("ticket", ticket);
		model.put("currentSeats", Set.of(ticket.getSeatNumber()));
		model.put("seatsByRow", seatsByRow);
		model.put("show", show);
		model.put("viewerUserId", user.getId());
		model.put("standardPrice", SeatPricingUtil.calculateSeatPrice(basePrice, "STANDARD"));
		model.put("premiumPrice", SeatPricingUtil.calculateSeatPrice(basePrice, "PREMIUM"));
		model.put("vipPrice", SeatPricingUtil.calculateSeatPrice(basePrice, "VIP"));
		return "swap-seats.html";
	}

	@PostMapping("/swap-seats/{ticketId}")
	public String submitSwapSeats(@PathVariable Long ticketId, @RequestParam Long[] seatIds, HttpSession session,
			RedirectAttributes attributes) throws IOException, WriterException {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login required");
			return "redirect:/login";
		}
		String error = advancedBookingService.swapSeats(ticketId, seatIds, user);
		if (error != null) {
			attributes.addFlashAttribute("fail", error);
			return "redirect:/swap-seats/" + ticketId;
		}
		session.setAttribute("user", userRepository.findById(user.getId()).orElse(user));
		attributes.addFlashAttribute("pass", "Seats swapped successfully with zero penalty fee!");
		return "redirect:/ticket/" + ticketId;
	}

	@GetMapping("/reschedule/{ticketId}")
	public String loadReschedule(@PathVariable Long ticketId, HttpSession session, RedirectAttributes attributes,
			ModelMap model) {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login required");
			return "redirect:/login";
		}
		BookedTicket ticket = ticketRepository.findById(ticketId).orElse(null);
		if (ticket == null || ticket.getUser() == null || !Objects.equals(ticket.getUser().getId(), user.getId())
				|| !"CONFIRMED".equalsIgnoreCase(ticket.getStatus())) {
			attributes.addFlashAttribute("fail", "Rescheduling is only available for confirmed tickets");
			return "redirect:/bookings";
		}
		List<Show> alternatives = advancedBookingService.findRescheduleOptions(ticket);
		model.put("ticket", ticket);
		model.put("alternatives", alternatives);
		return "reschedule-show.html";
	}

	@PostMapping("/reschedule/{ticketId}")
	public String submitReschedule(@PathVariable Long ticketId, @RequestParam Long newShowId, HttpSession session,
			RedirectAttributes attributes) throws IOException, WriterException {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login required");
			return "redirect:/login";
		}
		String error = advancedBookingService.rescheduleTicket(ticketId, newShowId, user);
		if (error != null) {
			attributes.addFlashAttribute("fail", error);
			return "redirect:/reschedule/" + ticketId;
		}
		session.setAttribute("user", userRepository.findById(user.getId()).orElse(user));
		attributes.addFlashAttribute("pass", "Showtime rescheduled with best available seats!");
		return "redirect:/ticket/" + ticketId;
	}

	/* ===================== 5. GROUP WATCH & SPLIT-PAY ===================== */

	@PostMapping("/group-booking/create")
	public String createGroupSession(@RequestParam Long showId, @RequestParam Long[] seatIds, HttpSession session,
			RedirectAttributes attributes) {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login to start a Group Watch session");
			return "redirect:/login";
		}
		if (seatIds == null || seatIds.length == 0) {
			attributes.addFlashAttribute("fail", "Select seats to start a Group Watch");
			return "redirect:/show-seats/" + showId;
		}
		Show show = showRepository.findById(showId).orElse(null);
		if (show == null) {
			attributes.addFlashAttribute("fail", "Show not found");
			return "redirect:/main";
		}
		Set<Long> ids = Set.of(seatIds);
		List<ShowSeat> selectedSeats = show.getSeats().stream().filter(s -> ids.contains(s.getId())).toList();
		try {
			GroupBookingSession groupSession = advancedBookingService.createGroupSession(show, selectedSeats, user);
			attributes.addFlashAttribute("pass",
					"Group Watch created! Share code " + groupSession.getInviteCode() + " with friends.");
			return "redirect:/group/" + groupSession.getInviteCode();
		} catch (IllegalStateException ex) {
			attributes.addFlashAttribute("fail", ex.getMessage());
			return "redirect:/show-seats/" + showId;
		}
	}

	@GetMapping("/group/{inviteCode}")
	public String viewGroupSession(@PathVariable String inviteCode, ModelMap model, RedirectAttributes attributes) {
		GroupBookingSession groupSession = groupSessionRepository.findByInviteCode(inviteCode).orElse(null);
		if (groupSession == null) {
			attributes.addFlashAttribute("fail", "Group session not found");
			return "redirect:/main";
		}
		long paidCount = groupSession.getShares().stream().filter(s -> s.isPaid()).count();
		double paidAmount = groupSession.getShares().stream().filter(s -> s.isPaid())
				.mapToDouble(s -> s.getPrice() != null ? s.getPrice() : 0.0).sum();
		model.put("groupSession", groupSession);
		model.put("paidCount", paidCount);
		model.put("paidAmount", paidAmount);
		model.put("remainingAmount", Math.max(0.0, groupSession.getTotalAmount() - paidAmount));
		return "group-booking.html";
	}

	@PostMapping("/group/{inviteCode}/claim")
	public String claimGroupSeat(@PathVariable String inviteCode, @RequestParam Long shareId,
			@RequestParam String claimerName, HttpSession session, RedirectAttributes attributes) {
		String err = advancedBookingService.claimGroupSeat(inviteCode, shareId, claimerName, getUser(session));
		if (err != null) {
			attributes.addFlashAttribute("fail", err);
		} else {
			attributes.addFlashAttribute("pass", "Seat claimed successfully!");
		}
		return "redirect:/group/" + inviteCode;
	}

	@PostMapping("/group/{inviteCode}/pay-share")
	public String payGroupShare(@PathVariable String inviteCode, @RequestParam Long shareId, HttpSession session,
			RedirectAttributes attributes) {
		String err = advancedBookingService.markSharePaid(inviteCode, shareId, getUser(session));
		if (err != null) {
			attributes.addFlashAttribute("fail", err);
		} else {
			attributes.addFlashAttribute("pass", "Share marked as paid!");
		}
		return "redirect:/group/" + inviteCode;
	}

	@PostMapping("/group/{inviteCode}/finalize")
	public String finalizeGroupBooking(@PathVariable String inviteCode, HttpSession session,
			RedirectAttributes attributes) throws IOException, WriterException {
		User user = getUser(session);
		if (user == null) {
			attributes.addFlashAttribute("fail", "Please login as host or group member to issue final tickets");
			return "redirect:/login";
		}
		try {
			BookedTicket ticket = advancedBookingService.finalizeGroupBooking(inviteCode, user);
			attributes.addFlashAttribute("pass", "Group Watch booking confirmed!");
			return "redirect:/ticket/" + ticket.getId();
		} catch (IllegalStateException ex) {
			attributes.addFlashAttribute("fail", ex.getMessage());
			return "redirect:/group/" + inviteCode;
		}
	}

	/* ===================== 6. SEAT-DROP WATCHDOG & NOTIFICATIONS ===================== */

	@PostMapping("/seat-alerts")
	public String createSeatAlert(@RequestParam Long showId,
			@RequestParam(defaultValue = "2") int minSeats,
			@RequestParam(defaultValue = "ANY") String preferredCategory,
			@RequestParam(defaultValue = "true") boolean requireContiguous,
			HttpSession session, RedirectAttributes attributes) {
		User user = getUser(session);
		if (user == null || !"USER".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Login to set a Seat-Drop Alert");
			return "redirect:/login";
		}
		Show show = showRepository.findById(showId).orElse(null);
		if (show == null) {
			attributes.addFlashAttribute("fail", "Show not found");
			return "redirect:/main";
		}
		advancedBookingService.createSeatAlert(show, user, minSeats, preferredCategory, requireContiguous);
		attributes.addFlashAttribute("pass",
				"Seat-Drop Watchdog active! We'll notify you as soon as matching seats open up.");
		return "redirect:/show-seats/" + showId;
	}

	@GetMapping("/notifications")
	public String viewNotifications(HttpSession session, RedirectAttributes attributes, ModelMap model) {
		User user = getUser(session);
		if (user == null) {
			attributes.addFlashAttribute("fail", "Login to view notifications");
			return "redirect:/login";
		}
		model.put("notifications", notificationRepository.findByUserIdOrderByCreatedAtDesc(user.getId()));
		model.put("alerts", seatAlertRepository.findByUserIdOrderByCreatedAtDesc(user.getId()));
		return "notifications.html";
	}

	@PostMapping("/notifications/mark-read")
	public String markNotificationsRead(HttpSession session, RedirectAttributes attributes) {
		User user = getUser(session);
		if (user != null) {
			var list = notificationRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
			list.forEach(n -> n.setRead(true));
			notificationRepository.saveAll(list);
			attributes.addFlashAttribute("pass", "All notifications marked as read");
		}
		return "redirect:/notifications";
	}

	/* ===================== 7. VERIFIED VIEWER REVIEWS ===================== */

	@PostMapping("/movies/{movieId}/reviews")
	public String postReview(@PathVariable Long movieId, @RequestParam int rating, @RequestParam String comment,
			@RequestParam(defaultValue = "false") boolean spoiler, HttpSession session, RedirectAttributes attributes) {
		User user = getUser(session);
		if (user == null) {
			attributes.addFlashAttribute("fail", "Login to post a review");
			return "redirect:/login";
		}
		if (comment == null || comment.isBlank()) {
			attributes.addFlashAttribute("fail", "Please write a short review");
			return "redirect:/book/movie/" + movieId;
		}
		advancedBookingService.addReview(movieId, user, rating, comment, spoiler);
		attributes.addFlashAttribute("pass", "Thank you! Your review has been posted.");
		return "redirect:/book/movie/" + movieId;
	}

	/* ===================== 8. ADMIN DASHBOARD, QR VALIDATOR & DEMO SEEDER ===================== */

	@GetMapping("/admin-dashboard")
	public String adminDashboard(HttpSession session, RedirectAttributes attributes, ModelMap model) {
		User user = getUser(session);
		if (user == null || !"ADMIN".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Admin session required");
			return "redirect:/login";
		}
		model.put("stats", advancedBookingService.buildAdminAnalytics());
		return "admin-dashboard.html";
	}

	@PostMapping("/admin/verify-ticket")
	public String verifyTicket(@RequestParam String ticketCode,
			@RequestParam(defaultValue = "false") boolean checkIn,
			HttpSession session, RedirectAttributes attributes, ModelMap model) {
		User user = getUser(session);
		if (user == null || !"ADMIN".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Admin session required");
			return "redirect:/login";
		}
		model.put("stats", advancedBookingService.buildAdminAnalytics());
		model.put("verifyResult", advancedBookingService.verifyAndCheckIn(ticketCode, checkIn));
		model.put("checkedCode", ticketCode);
		return "admin-dashboard.html";
	}

	@PostMapping("/admin/seed-demo")
	public String seedDemoData(HttpSession session, RedirectAttributes attributes) {
		User user = getUser(session);
		if (user == null || !"ADMIN".equals(user.getRole())) {
			attributes.addFlashAttribute("fail", "Admin session required");
			return "redirect:/login";
		}
		String msg = advancedBookingService.seedSampleData();
		attributes.addFlashAttribute("pass", msg);
		return "redirect:/admin-dashboard";
	}
}
