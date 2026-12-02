package com.gametrust.backend.entity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Document(collection = "users")
public class User {

    @Id
    private String id;

    @Indexed(unique = true)
    private String username;

    @Indexed(unique = true)
    private String email;

    private String password;

    private Role role = Role.MEMBER;

    @Field("isActive")
    private boolean isActive = true;

    @Field("reputationScore")
    private int reputationScore = 100;

    @Field("walletBalance")
    private double walletBalance = 0.0;

    @Field("avatarUrl")
    private String avatarUrl;

    @Field("avatarDecoration")
    private String avatarDecoration;

    @Field("isPremium")
    private boolean isPremium = false;

    @Field("premiumTier")
    private String premiumTier;

    @Field("premiumExpiresAt")
    private Instant premiumExpiresAt;

    @Field("fulfilledPaymentOrders")
    private List<Long> fulfilledPaymentOrders = new ArrayList<>();

    @Field("createdAt")
    private Instant createdAt = Instant.now();

    @Field("updatedAt")
    private Instant updatedAt = Instant.now();

    public User() {
    }

    public User(String username, String email, String password, Role role) {
        this.username = username;
        this.email = email;
        this.password = password;
        this.role = role != null ? role : Role.MEMBER;
        this.isActive = true;
        this.reputationScore = 100;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public void touch() {
        this.updatedAt = Instant.now();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public boolean isActive() {
        return isActive;
    }

    public void setActive(boolean active) {
        isActive = active;
    }

    public int getReputationScore() {
        return reputationScore;
    }

    public void setReputationScore(int reputationScore) {
        this.reputationScore = reputationScore;
    }

    public double getWalletBalance() {
        return walletBalance;
    }

    public void setWalletBalance(double walletBalance) {
        this.walletBalance = walletBalance;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public void setAvatarUrl(String avatarUrl) {
        this.avatarUrl = avatarUrl;
    }

    public String getAvatarDecoration() {
        return avatarDecoration;
    }

    public void setAvatarDecoration(String avatarDecoration) {
        this.avatarDecoration = avatarDecoration;
    }

    public boolean isPremium() {
        return isPremium;
    }

    public void setPremium(boolean premium) {
        isPremium = premium;
    }

    public boolean hasActivePremium() {
        return isPremium && (premiumExpiresAt == null || premiumExpiresAt.isAfter(Instant.now()));
    }

    public String getPremiumTier() {
        return premiumTier;
    }

    public void setPremiumTier(String premiumTier) {
        this.premiumTier = premiumTier;
    }

    public Instant getPremiumExpiresAt() {
        return premiumExpiresAt;
    }

    public void setPremiumExpiresAt(Instant premiumExpiresAt) {
        this.premiumExpiresAt = premiumExpiresAt;
    }

    public List<Long> getFulfilledPaymentOrders() {
        return fulfilledPaymentOrders;
    }

    public void setFulfilledPaymentOrders(List<Long> fulfilledPaymentOrders) {
        this.fulfilledPaymentOrders = fulfilledPaymentOrders != null ? fulfilledPaymentOrders : new ArrayList<>();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}
