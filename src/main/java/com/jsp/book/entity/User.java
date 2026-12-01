package com.jsp.book.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
@AllArgsConstructor
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private String name;

	@Column(nullable = false, unique = true)
	private String email;

	@Column(nullable = false)
	private Long mobile;

	@Column(nullable = false)
	private String password;

	@Column(nullable = false)
	private String role;

	private boolean blocked;

	private Double walletBalance = 0.0;

	public User(Long id, String name, String email, Long mobile, String password, String role, boolean blocked) {
		this.id = id;
		this.name = name;
		this.email = email;
		this.mobile = mobile;
		this.password = password;
		this.role = role;
		this.blocked = blocked;
		this.walletBalance = 0.0;
	}

	public double getSafeWalletBalance() {
		return walletBalance != null ? walletBalance : 0.0;
	}
}
