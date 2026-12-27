package com.dat.erp.storemanager;

import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.dat.erp.entities.Account;
import com.dat.erp.storecredentials.StoreCredentials;
import com.dat.erp.storecredentials.StoreCredentials.Owner;
import com.dat.erp.storecredentials.StoreCredentials.Role;
import com.dat.erp.repositories.customrepositories.CompanyRepository;
import com.dat.erp.repositories.customrepositories.AccountRepository;
import com.dat.erp.utils.CryptoUtils;

@RestController
@RequestMapping(path="/internal/v1/store-managers",consumes="application/json")
@ConditionalOnProperty(name="app.store-manager.enabled", havingValue="true")
class StoreManagerBridge {
    private final CompanyRepository companies;
    private final AccountRepository accounts;
    private final JdbcTemplate db;
    private final StoreManagerGrantLedger ledger;
    private final String tenant, installation;
    private final StoreCredentials credentials;

    StoreManagerBridge(CompanyRepository companies, AccountRepository accounts, JdbcTemplate db, StoreManagerGrantLedger ledger, StoreCredentials credentials,
            @Value("${app.store-manager.company}") String tenant,
            @Value("${app.store-manager.installation}") String installation) {
        this.companies=companies; this.accounts=accounts; this.db=db; this.ledger=ledger;
        this.tenant=tenant; this.installation=installation; this.credentials=credentials;
    }

    record Login(String installation,String company,String email,Long accountId,Long profileId,String password) {
        @Override public String toString() { return "StoreManagerLogin[redacted]"; }
    }
    record Check(String installation,String company,long accountId,long profileId,long tripId) {}
    record Result(String installation,String company,long accountId,long profileId) {}

    private void scope(String requestedInstallation,String requestedTenant) {
        if (!installation.equals(requestedInstallation) || !tenant.equals(requestedTenant)) throw denied();
        if (!companies.findByCode(tenant).filter(c -> Boolean.FALSE.equals(c.getIsDeleted())).isPresent()) throw denied();
    }
    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @PostMapping("/authenticate")
    @Transactional(readOnly=true)
    org.springframework.http.ResponseEntity<Result> authenticate(@RequestBody Login body) {
        scope(body.installation(),body.company());
        if (body.password()==null || body.password().isEmpty()) throw denied();
        List<Account> candidates;
        if (body.email()!=null && body.accountId()==null && body.profileId()==null) {
            candidates=accounts.findDriverCandidatesByEmail(body.email().strip().toLowerCase(Locale.ROOT));
        } else if (body.email()==null && body.accountId()!=null && body.accountId()>0
                && body.profileId()!=null && body.profileId()>0) {
            candidates=accounts.findDriverCandidateById(body.accountId()).stream()
                    .filter(a->a.getUserProfile()!=null && body.profileId().equals(a.getUserProfile().getId())).toList();
        } else {
            throw denied();
        }
        candidates=candidates.stream().filter(a->StoreManagerEligibility.managerIdentity(a,tenant)).toList();
        if (candidates.size()!=1) throw denied();
        var a=candidates.get(0);
        long profile=a.getUserProfile().getId();
        if (!hasActiveGrant(a.getId(), profile)
                || !CryptoUtils.verifyHash(body.password(), effectiveHash(a))) throw denied();
        return credentials.authenticated(new Result(installation,tenant,a.getId(),profile), credentialOwner(a));
    }

    @PostMapping("/credentials")
    org.springframework.http.ResponseEntity<?> credentials(@RequestBody StoreCredentials.Request request) {
        if (!credentials.enabled()) return org.springframework.http.ResponseEntity.notFound().build();
        scope(request.installation(), request.company());
        try {
            return org.springframework.http.ResponseEntity.ok(credentials.execute(Role.MANAGER, credentialScope(), request,
                    key -> resolveCredentialOwner(request, key)));
        } catch (org.springframework.dao.DataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private Owner resolveCredentialOwner(StoreCredentials.Request request, String key) {
        if (key == null && ("forgot".equals(request.action()) || "resolve".equals(request.action())) && request.subject() == null) {
            if (request.username() == null || !request.username().contains("@") || request.username().length() > 100) return null;
            var matches = accounts.findDriverCandidatesByEmail(request.username()).stream()
                    .filter(account -> StoreManagerEligibility.managerIdentity(account, tenant)).toList();
            if (matches.size() != 1) return null;
            var account = matches.get(0);
            return hasActiveGrant(account.getId(), account.getUserProfile().getId()) ? credentialOwner(account) : null;
        }
        String subject = request.subject();
        String profile = request.profile();
        if (key != null) {
            var refs = Owner.references(Role.MANAGER, credentialScope(), key);
            if (refs.length != 2) return null;
            subject = refs[0];
            profile = refs[1];
        }
        if (subject == null || profile == null || !subject.matches("[1-9][0-9]{0,17}")
                || !profile.matches("[1-9][0-9]{0,17}")) return null;
        var account = accounts.findDriverCandidateById(Long.valueOf(subject)).orElse(null);
        if (!StoreManagerEligibility.managerIdentity(account, tenant) || !account.getUserProfile().getId().toString().equals(profile)
                || !hasActiveGrant(account.getId(), account.getUserProfile().getId())) return null;
        return credentialOwner(account);
    }

    private String credentialScope() { return tenant + "/" + installation; }

    private Owner credentialOwner(Account account) {
        return new Owner(Role.MANAGER, credentialScope(), account.getId().toString(), account.getUserProfile().getId().toString(),
                effectiveHash(account), false);
    }

    private static String effectiveHash(Account account) {
        return account.getStoreManagerPasswordHash() == null ? account.getPasswordHash() : account.getStoreManagerPasswordHash();
    }

    record Cursor(String installation,String company,long accountId,long profileId,long after) {}

    record ProfileRequest(String installation, String company, long accountId, long profileId) {}

    record OwnProfile(Result identity, String username, String name, String phone, String email) {
        @Override public String toString() { return "ManagerOwnProfile[redacted]"; }
    }

    @PostMapping("/profile")
    @Transactional(readOnly = true)
    OwnProfile profile(@RequestBody ProfileRequest body) {
        scope(body.installation(), body.company());
        var account = accounts.findDriverCandidateById(body.accountId()).orElseThrow(StoreManagerBridge::denied);
        if (!StoreManagerEligibility.managerIdentity(account, tenant) || account.getUserProfile().getId() != body.profileId()
                || !hasActiveGrant(body.accountId(), body.profileId())) throw denied();
        var profile = account.getUserProfile();
        String name = java.util.stream.Stream.of(profile.getLastName(), profile.getFirstName())
                .filter(java.util.Objects::nonNull).map(String::strip).filter(part -> !part.isEmpty())
                .collect(java.util.stream.Collectors.joining(" "));
        return new OwnProfile(new Result(installation, tenant, body.accountId(), body.profileId()),
                account.getEmail(), name, profile.getPhoneNumber(), account.getEmail());
    }

    private boolean hasActiveGrant(long accountId, long profileId) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM store_manager_current_grant WHERE installation=? AND company_code=?
                AND account_id=? AND profile_id=? AND active)
            """, Boolean.class, installation, tenant, accountId, profileId));
    }

    @PostMapping("/trips")
    @Transactional(readOnly=true)
    List<Long> trips(@RequestBody Cursor body) {
        scope(body.installation(),body.company());
        var account=accounts.findDriverCandidateById(body.accountId()).orElseThrow(StoreManagerBridge::denied);
        if(!StoreManagerEligibility.managerIdentity(account,tenant) || account.getUserProfile().getId()!=body.profileId()
                || body.after()<0) throw denied();
        return db.queryForList("""
            select trip_id from store_manager_current_grant where installation=? and company_code=?
              and account_id=? and profile_id=? and active and trip_id>? order by trip_id limit 50
            """,Long.class,installation,tenant,body.accountId(),body.profileId(),body.after());
    }

    @PostMapping("/validate")
    @Transactional(readOnly=true)
    Result validate(@RequestBody Check body) {
        scope(body.installation(),body.company());
        var account=accounts.findDriverCandidateById(body.accountId()).orElseThrow(StoreManagerBridge::denied);
        if (!StoreManagerEligibility.managerIdentity(account,tenant)
                || account.getUserProfile().getId()!=body.profileId()
                || !ledger.assigned(new StoreManagerGrantLedger.Trip(tenant,installation,body.tripId()),
                        new StoreManagerGrantLedger.Identity(body.accountId(),body.profileId()))) throw denied();
        return new Result(installation,tenant,body.accountId(),body.profileId());
    }

    @ExceptionHandler(ResponseStatusException.class)
    org.springframework.http.ResponseEntity<Void> deniedOrUnavailable(ResponseStatusException error) {
        return org.springframework.http.ResponseEntity.status(error.getStatusCode()).build();
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    org.springframework.http.ResponseEntity<Void> malformed() {
        return org.springframework.http.ResponseEntity.badRequest().build();
    }
}
