package com.jsp.book.util;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import com.jsp.book.entity.User;
import com.jsp.book.repository.UserRepository;
import com.jsp.book.service.AdvancedBookingService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class AdminRegistration implements CommandLineRunner {

	@Value("${admin.email}")
	private String adminEmail;

	@Value("${admin.password}")
	private String adminPassword;

	private final UserRepository userRepository;
	private final AdvancedBookingService advancedBookingService;

	@Override
	public void run(String... args) {

		if (!userRepository.existsByEmail(adminEmail)) {
			User adminUser = new User(null, "ADMIN", adminEmail, 0L, AES.encrypt(adminPassword), "ADMIN", false);
			userRepository.save(adminUser);
			log.info("Admin registration successful");
		} else {
			log.info("Admin already exists");
		}

		String seedMsg = advancedBookingService.seedSampleData();
		log.info("Catalog seed check: {}", seedMsg);
	}
}
