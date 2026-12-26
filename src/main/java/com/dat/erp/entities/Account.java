package com.dat.erp.entities;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = true)
@ToString(exclude = {"userProfile", "email", "storeUsername", "passwordHash", "storeDriverPasswordHash", "storeManagerPasswordHash"})
@Entity
@Table(name = "account")
public class Account extends BaseAuditableEntity {
    @Column(unique = true)
    private String email;

    @JsonIgnore
    @Column(name = "store_username", length = 100)
    private String storeUsername;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @JsonIgnore
    @Column(name = "store_driver_password_hash", length = 80, insertable = false, updatable = false)
    private String storeDriverPasswordHash;

    @JsonIgnore
    @Column(name = "store_manager_password_hash", length = 60, insertable = false, updatable = false)
    private String storeManagerPasswordHash;

    @Column(name = "is_active")
    private Boolean isActive;

    // The durable isolation marker is never unset by eligibility revocation.
    @JsonIgnore
    @Column(name = "store_driver_only", nullable = false, columnDefinition = "boolean default false")
    private boolean storeDriverOnly;

    @JsonIgnore
    @Column(name = "store_driver_enabled", nullable = false, columnDefinition = "boolean default false")
    private boolean storeDriverEnabled;

    @Column(name = "last_login")
    private LocalDateTime lastLogin;

    @Column(name = "number_token")
    private Integer numberToken;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "role_code", referencedColumnName = "code")
    private Role role;

    @OneToOne(mappedBy = "account")
    private UserProfile userProfile;
}
