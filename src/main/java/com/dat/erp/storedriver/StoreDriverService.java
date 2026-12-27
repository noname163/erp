package com.dat.erp.storedriver;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dat.erp.constants.CommonStatus;
import com.dat.erp.constants.RoleType;
import com.dat.erp.dto.request.CreateEmployeeRequest;
import com.dat.erp.entities.Account;
import com.dat.erp.entities.Company;
import com.dat.erp.entities.Department;
import com.dat.erp.entities.Role;
import com.dat.erp.entities.UserProfile;
import com.dat.erp.repositories.customrepositories.AccountRepository;
import com.dat.erp.repositories.customrepositories.CompanyRepository;
import com.dat.erp.repositories.customrepositories.DepartmentRepository;
import com.dat.erp.repositories.customrepositories.RoleRepository;
import com.dat.erp.services.EmployeeAccountService;
import com.dat.erp.storecredentials.StoreCredentials;
import com.dat.erp.storecredentials.StoreCredentials.Owner;

@Component
@ConditionalOnProperty(name = "app.store-driver.enabled", havingValue = "true")
public class StoreDriverService {
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private final AccountRepository accounts;
    private final CompanyRepository companies;
    private final DepartmentRepository departments;
    private final RoleRepository roles;
    private final EmployeeAccountService employees;
    private final String companyCode;
    private final String departmentCode;
    private final String employeeRoleCode;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final String dummyHash = encoder.encode(UUID.randomUUID().toString());

    public StoreDriverService(AccountRepository accounts, CompanyRepository companies, DepartmentRepository departments,
            RoleRepository roles, EmployeeAccountService employees,
            @Value("${ERP_HR_STORE_DRIVER_COMPANY:}") String companyCode,
            @Value("${ERP_HR_STORE_DRIVER_DEPARTMENT:}") String departmentCode,
            @Value("${ERP_HR_STORE_DRIVER_ROLE:}") String employeeRoleCode) {
        if (!CODE.matcher(companyCode).matches() || !CODE.matcher(departmentCode).matches()
                || !CODE.matcher(employeeRoleCode).matches() || departmentCode.length() > 50) {
            throw new IllegalStateException("Store driver tenant, department and employee role must be configured");
        }
        this.accounts = accounts;
        this.companies = companies;
        this.departments = departments;
        this.roles = roles;
        this.employees = employees;
        this.companyCode = companyCode;
        this.departmentCode = departmentCode;
        this.employeeRoleCode = employeeRoleCode;
    }

    boolean permitsCompany(String company) {
        return companyCode.equals(company);
    }

    @Transactional
    public Identity create(String email, String firstName, String lastName, String phone, String password) {
        return createAccount(null, email, firstName, lastName, phone, password);
    }

    @Transactional
    public Identity createAccount(String username, String email, String firstName, String lastName, String phone, String password) {
        StoreDriverAuditScope.requireActive();
        // Serialize requests for the configured tenant so simultaneous create retries
        // cannot both allocate employee records. Unique account.email is a second guard.
        requireCompany(companies.lockStoreDriverTenant(companyCode).orElse(null));
        Role role = roles.lockStoreDriverRole(employeeRoleCode).orElse(null);
        if (!allowedEmployeeRole(role)) throw new Unavailable();
        Department department = departments.lockStoreDriverDepartment(departmentCode, companyCode).orElse(null);
        if (department == null || !Boolean.FALSE.equals(department.getIsDeleted())
                || department.getStatus() != CommonStatus.ACTIVATE) {
            throw new Unavailable();
        }
        if ((email != null && !accounts.findDriverCandidatesByEmail(email).isEmpty())
                || (username != null && accounts.findStoreAccountByUsername(username).isPresent())) throw new Conflict();
        CreateEmployeeRequest request = new CreateEmployeeRequest();
        request.setEmail(email);
        request.setFirstName(firstName);
        request.setLastName(lastName);
        request.setPhone(phone);
        request.setDepartmentCode(departmentCode);
        request.setRoleCode(employeeRoleCode);
        UserProfile profile = username == null ? employees.createStoreDriver(request, companyCode, role, password)
                : employees.createStoreDriver(request, companyCode, role, password, username);
        Account account = profile.getAccount();
        Identity identity = toDriverIdentity(account);
        if (identity == null || !account.isStoreDriverOnly()) throw new Unavailable();
        return identity;
    }

    @Transactional(readOnly = true)
    public Identity authenticate(String email, String password) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        return verifyPassword(legacyAccount(email), password);
    }

    @Transactional(readOnly = true)
    public Identity authenticateUsername(String username, String password) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        return verifyPassword(accounts.findStoreAccountByUsername(username).orElse(null), password);
    }

    @Transactional(readOnly = true)
    public Authenticated authenticateSession(String username, String email, String password) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        Account account = username == null ? legacyAccount(email) : accounts.findStoreAccountByUsername(username).orElse(null);
        Identity identity = verifyPassword(account, password);
        return identity == null ? null : new Authenticated(identity, credentialOwner(account, identity));
    }

    public StoreCredentials.Result credentials(StoreCredentials credentials, StoreCredentials.Request request) {
        StoreDriverAuditScope.requireActive();
        return credentials.execute(StoreCredentials.Role.DRIVER, companyCode, request, key -> {
            verifyScope();
            if (!companyCode.equals(request.company())) return null;
            Account account;
            String employee = request.profile();
            if (key != null) {
                var refs = Owner.references(StoreCredentials.Role.DRIVER, companyCode, key);
                if (refs.length != 2) return null;
                employee = refs[1];
                account = accountBySubject(refs[0]);
            } else if (("forgot".equals(request.action()) || "resolve".equals(request.action())) && request.subject() == null) {
                String username = request.username();
                if (username == null || username.length() > 100) return null;
                account = username.contains("@") ? legacyAccount(username) : accounts.findStoreAccountByUsername(username).orElse(null);
            } else {
                account = accountBySubject(request.subject());
            }
            Identity identity = toDriverIdentity(account);
            if (identity == null || ((key != null || request.subject() != null) && !identity.employee().equals(employee))) return null;
            return credentialOwner(account, identity);
        });
    }

    private Account accountBySubject(String subject) {
        if (subject == null || !subject.matches("[1-9][0-9]{0,18}")) return null;
        try { return accounts.findDriverCandidateById(Long.valueOf(subject)).orElse(null); }
        catch (NumberFormatException ignored) { return null; }
    }

    private Account legacyAccount(String email) {
        List<Account> candidates = accounts.findDriverCandidatesByEmail(email);
        return candidates.size() == 1 && candidates.get(0).getStoreUsername() == null ? candidates.get(0) : null;
    }

    private Owner credentialOwner(Account account, Identity identity) {
        return new Owner(StoreCredentials.Role.DRIVER, companyCode, identity.subject(), identity.employee(),
                StoreDriverPassword.effectiveHash(account), account.isStoreDriverOnly());
    }

    record Authenticated(Identity identity, Owner owner) {}

    private Identity verifyPassword(Account account, String password) {
        String storedHash = StoreDriverPassword.forDriverAuthentication(account);
        boolean passwordMatches = encoder.matches(password, storedHash == null ? dummyHash : storedHash);
        Identity identity = toDriverIdentity(account);
        return storedHash != null && passwordMatches ? identity : null;
    }

    @Transactional(readOnly = true)
    public Identity validate(String company, Long employee, Long subject) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        if (!companyCode.equals(company)) return null;
        Identity identity = toDriverIdentity(accounts.findDriverCandidateById(subject).orElse(null));
        return identity != null && identity.employee().equals(employee.toString()) ? identity : null;
    }

    @Transactional(readOnly = true)
    public OwnProfile profile(String company, Long employee, Long subject) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        if (!companyCode.equals(company)) return null;
        Account account = accounts.findDriverCandidateById(subject).orElse(null);
        var identity = toDriverIdentity(account);
        if (identity == null || !identity.employee().equals(employee.toString())) return null;
        var profile = account.getUserProfile();
        String name = java.util.stream.Stream.of(profile.getLastName(), profile.getFirstName())
                .filter(java.util.Objects::nonNull).map(String::strip).filter(part -> !part.isEmpty())
                .collect(java.util.stream.Collectors.joining(" "));
        String username = account.getStoreUsername() == null ? account.getEmail() : account.getStoreUsername();
        return new OwnProfile(identity, username, name, profile.getPhoneNumber(), account.getEmail());
    }

    record OwnProfile(Identity identity, String username, String name, String phone, String email) {
        @Override public String toString() { return "DriverOwnProfile[redacted]"; }
    }

    public record Candidate(Identity identity, String displayName) {}

    @Transactional(readOnly = true)
    public Candidate resolveAssignment(Long profileId) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        var matches = accounts.assignmentCandidates(companyCode, departmentCode, profileId);
        if (matches.size() != 1) return null;
        var account = matches.get(0);
        var identity = toDriverIdentity(account);
        if (identity == null) return null;
        var profile = account.getUserProfile();
        String name = java.util.stream.Stream.of(profile.getLastName(), profile.getFirstName())
                .filter(java.util.Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty())
                .collect(java.util.stream.Collectors.joining(" "));
        return name.isEmpty() ? null : new Candidate(identity, name);
    }

    @Transactional(readOnly = true)
    public Candidate resolveAssignmentByEmail(String canonicalEmail) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        var matches = accounts.findDriverCandidatesByEmail(canonicalEmail);
        if (matches.size() != 1) return null;
        var identity = toDriverIdentity(matches.get(0));
        if (identity == null) return null;
        // Reuse the same exact department/tenant check as immutable profile resolution.
        var candidate = resolveAssignment(Long.valueOf(identity.employee()));
        return candidate != null && candidate.identity().equals(identity) ? candidate : null;
    }

    record DriverOption(String profileId,String displayName,String employeeNumber) {}
    record SearchPage(String company,List<DriverOption> drivers,long next) {}
    @Transactional(readOnly=true)
    public SearchPage search(String term,long after) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        var ids=accounts.searchDispatchProfiles(companyCode,departmentCode,term.toLowerCase(java.util.Locale.ROOT),
                after,org.springframework.data.domain.PageRequest.of(0,10));
        var results=new java.util.ArrayList<DriverOption>();
        for(long id:ids){
            var candidate=resolveAssignment(id);
            if(candidate!=null) results.add(new DriverOption(Long.toString(id),candidate.displayName(),
                    accounts.findDriverCandidateById(Long.valueOf(candidate.identity().subject())).orElseThrow().getUserProfile().getEmployeeNumber()));
        }
        return new SearchPage(companyCode,results,ids.size()==10 ? ids.get(9) : 0);
    }

    record DriverRow(String profileId, String displayName, String employeeNumber, String username,
                     String phone, String email, boolean enabled) {}
    record DriverPage(String company, List<DriverRow> drivers, long next) {}

    @Transactional(readOnly = true)
    public DriverPage list(String term, long after) {
        StoreDriverAuditScope.requireActive();
        verifyScope();
        var matches = accounts.listStoreDriverAccounts(companyCode, departmentCode, employeeRoleCode,
                term.toLowerCase(java.util.Locale.ROOT), after, org.springframework.data.domain.PageRequest.of(0, 11));
        var rows = matches.stream().limit(10).map(account -> {
            var profile = account.getUserProfile();
            String displayName = java.util.stream.Stream.of(profile.getLastName(), profile.getFirstName())
                    .filter(java.util.Objects::nonNull).map(String::strip).filter(name -> !name.isEmpty())
                    .collect(java.util.stream.Collectors.joining(" "));
            String username = account.getStoreUsername() == null ? account.getEmail() : account.getStoreUsername();
            return new DriverRow(profile.getId().toString(), displayName, profile.getEmployeeNumber(), username,
                    profile.getPhoneNumber(), account.getEmail(), toDriverIdentity(account) != null);
        }).toList();
        return new DriverPage(companyCode, rows, matches.size() > 10 ? matches.get(9).getUserProfile().getId() : 0);
    }

    private void verifyScope() {
        requireCompany(companies.findByCode(companyCode).orElse(null));
        configuredEmployeeRole();
    }

    private void requireCompany(Company company) {
        if (company == null || !Boolean.FALSE.equals(company.getIsDeleted())) throw new Unavailable();
    }

    private Role configuredEmployeeRole() {
        Role role = roles.findByCode(employeeRoleCode).orElse(null);
        if (!allowedEmployeeRole(role)) throw new Unavailable();
        return role;
    }

    private boolean allowedEmployeeRole(Role role) {
        return role != null && employeeRoleCode.equals(role.getCode())
                && RoleType.ROLE_EMPLOYEE.equals(role.getType())
                && Boolean.FALSE.equals(role.getIsDeleted())
                && (Boolean.TRUE.equals(role.getIsPublic()) || companyCode.equals(role.getCompanyCode()));
    }

    private Identity toDriverIdentity(Account account) {
        if (account == null || StoreDriverPassword.forDriverAuthentication(account) == null
                || !account.isStoreDriverEnabled() || account.getId() == null
                || account.getId() <= 0 || !companyCode.equals(account.getCompanyCode())
                || !Boolean.TRUE.equals(account.getIsActive()) || !Boolean.FALSE.equals(account.getIsDeleted())
                || !allowedEmployeeRole(account.getRole())) return null;
        UserProfile profile = account.getUserProfile();
        // A freshly provisioned JPA account may not yet have its inverse link set;
        // the shared provisioning path explicitly sets it before returning.
        if (profile == null || profile.getId() == null || profile.getId() <= 0
                || !companyCode.equals(profile.getCompanyCode()) || profile.getAccount() == null
                || !account.getId().equals(profile.getAccount().getId())
                || !Boolean.TRUE.equals(profile.getIsActive()) || !Boolean.FALSE.equals(profile.getIsDeleted())
                || (profile.getDepartment() != null
                    && !companyCode.equals(profile.getDepartment().getCompanyCode()))) return null;
        var department = profile.getDepartment();
        if (account.getStoreUsername() != null && (department == null || !departmentCode.equals(department.getCode())
                || !Boolean.FALSE.equals(department.getIsDeleted()) || department.getStatus() != CommonStatus.ACTIVATE)) return null;
        return new Identity("ERP_HR", companyCode, profile.getId().toString(), account.getId().toString(), "DRIVER");
    }

    public record Identity(String source, String company, String employee, String subject, String role) {}
    static final class Conflict extends RuntimeException {
        Conflict() { super("Driver account conflict"); }
    }
    static final class Unavailable extends RuntimeException {
        Unavailable() { super("Driver identity unavailable"); }
    }
}
