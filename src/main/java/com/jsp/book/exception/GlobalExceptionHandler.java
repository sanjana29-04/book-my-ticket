package com.jsp.book.exception;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.jsp.book.entity.User;
import com.jsp.book.repository.UserNotificationRepository;
import com.jsp.book.repository.UserRepository;

import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;

@ControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

	private final UserNotificationRepository notificationRepository;
	private final UserRepository userRepository;

	@ExceptionHandler(NoResourceFoundException.class)
	public String handleNoResourceFound(NoResourceFoundException ex) {
		return "404";
	}

	@ModelAttribute("unreadNotificationsCount")
	public long unreadNotificationsCount(HttpSession session) {
		if (session == null) {
			return 0;
		}
		User user = (User) session.getAttribute("user");
		if (user == null || user.getId() == null) {
			return 0;
		}
		return notificationRepository.countByUserIdAndIsReadFalse(user.getId());
	}

	@ModelAttribute("sessionWalletBalance")
	public double sessionWalletBalance(HttpSession session) {
		if (session == null) {
			return 0.0;
		}
		User user = (User) session.getAttribute("user");
		if (user == null || user.getId() == null) {
			return 0.0;
		}
		return userRepository.findById(user.getId())
				.map(User::getSafeWalletBalance)
				.orElse(user.getSafeWalletBalance());
	}
}
